package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.CasIndex
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyBuilder
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyComponents
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.CasStore
import com.rotalex.videostudio.core.engine.engine2.cas.ChunkKind
import com.rotalex.videostudio.core.engine.engine2.cas.GarbageCollector
import com.rotalex.videostudio.core.engine.engine2.cas.GcReport
import com.rotalex.videostudio.core.engine.engine2.cas.GcRoot
import com.rotalex.videostudio.core.engine.engine2.cas.GcTrigger
import com.rotalex.videostudio.core.engine.engine2.cas.LegacyGate
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.cas.RenderManifest
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.encode.EncodePool
import com.rotalex.videostudio.core.engine.engine2.encode.EncodeProfile
import com.rotalex.videostudio.core.engine.engine2.encode.EncodeSegment
import com.rotalex.videostudio.core.engine.engine2.encode.SegmentPlanner
import com.rotalex.videostudio.core.engine.engine2.scheduler.CanonicalSplitter
import com.rotalex.videostudio.core.engine.engine2.scheduler.FairnessTracker
import com.rotalex.videostudio.core.engine.engine2.scheduler.JobPriority
import com.rotalex.videostudio.core.engine.engine2.scheduler.JobSpec
import com.rotalex.videostudio.core.engine.engine2.scheduler.ReservationLedger
import com.rotalex.videostudio.core.engine.engine2.scheduler.ResourceVector
import com.rotalex.videostudio.core.engine.engine2.scheduler.Scheduler

/**
 * The strict-engine pipeline: how the residue fixes compose.
 *
 * Render flow for one job:
 *  1. identity template -> CAS coverage check (account+density exact);
 *  2. only missing frame ranges are split (canonically) and scheduled;
 *  3. dispatch requires a reservation; encode segments go to the pool;
 *  4. finished chunks are stored under their v2 key and pinned by the
 *     render manifest, which becomes a GC root;
 *  5. GC runs when its trigger fires — wired, not remembered.
 *
 * Legacy keys never enter: every external key passes the [LegacyGate].
 */

data class RenderRequest(
    val account: AccountId,
    val project: ProjectId,
    val template: CasKeyComponents,
    val range: FrameRange,
    val priority: JobPriority = JobPriority.NORMAL,
    val profile: EncodeProfile = EncodeProfile.H264_REEL,
    val label: String = "",
) {
    init {
        require(template.account == account) { "template account mismatch" }
        require(template.project == project) { "template project mismatch" }
        require(range.start >= 0 && !range.isEmpty)
    }
}

data class RenderPlan(
    val request: RenderRequest,
    val coveredRanges: List<FrameRange>,
    val missingRanges: List<FrameRange>,
    val chunksToRender: Int,
    val framesToRender: Long,
    val framesReused: Long,
    val segments: List<EncodeSegment>,
) {
    val reuseFraction: Double
        get() {
            val total = framesToRender + framesReused
            return if (total == 0L) 1.0 else framesReused.toDouble() / total.toDouble()
        }
    val fullyCached: Boolean get() = missingRanges.isEmpty()

    fun render(): String =
        buildString {
            appendLine("render plan account=${request.account} project=${request.project} label=${request.label}")
            appendLine(
                "frames total=${request.range.length} reuse=$framesReused render=$framesToRender " +
                    "(${"%.1f".format(reuseFraction * 100)}% reused) chunks=$chunksToRender segments=${segments.size}",
            )
            for (range in missingRanges) appendLine("  missing [${range.start},${range.endExclusive})")
        }
}

class EnginePipeline(
    val config: EngineConfig,
    private val store: CasStore,
) {
    val ledger =
        ReservationLedger(
            capacity = config.capacity,
            defaultAccountQuota = config.defaultAccountQuota,
        )
    val fairness = FairnessTracker()
    val scheduler = Scheduler(ledger, fairness, config.schedulerConfig)
    val encodePool = EncodePool(config.encodePoolConfig)
    val legacyGate = LegacyGate()
    private val garbageCollector = GarbageCollector(config.gcPolicy)
    private val gcTrigger =
        GcTrigger(
            intervalMillis = config.gcIntervalMillis,
            byteThreshold = config.gcByteThreshold,
            entryThreshold = config.gcEntryThreshold,
        )
    private val manifests = LinkedHashMap<String, RenderManifest>()

    init {
        val problems = config.validate()
        require(problems.isEmpty()) { "invalid engine config: ${problems.joinToString("; ")}" }
    }

    /** Plan a render against current CAS coverage. Pure read; no scheduling. */
    fun plan(request: RenderRequest): RenderPlan {
        val index = CasIndex(store.list())
        val coverage = index.frameCoverage(request.template, request.range.start, request.range.endExclusive)
        val chunks = CanonicalSplitter.splitMissing(coverage.missing, config.splitPolicy)
        val segments =
            SegmentPlanner.plan(
                total = request.range,
                profile = request.profile,
                canvas = request.template.canvas,
                density = request.template.density,
                frameRate = request.template.frameRate,
                targetSegmentFrames = config.splitPolicy.targetChunkFrames * 2,
            )
        return RenderPlan(
            request = request,
            coveredRanges = coverage.covered,
            missingRanges = coverage.missing,
            chunksToRender = chunks.size,
            framesToRender = coverage.missingFrames,
            framesReused = coverage.coveredFrames,
            segments = segments,
        )
    }

    /**
     * Submit the missing work of a plan as scheduler jobs (one per missing
     * range, so canonical chunk boundaries match the plan). Returns job ids.
     */
    fun submit(
        plan: RenderPlan,
        now: LogicalTime,
    ): Outcome<List<String>> {
        val jobIds = mutableListOf<String>()
        for (range in plan.missingRanges) {
            val spec =
                JobSpec(
                    account = plan.request.account,
                    project = plan.request.project,
                    range = range,
                    priority = plan.request.priority,
                    resourcesPerChunk =
                        ResourceVector(
                            cpuSlots = 1,
                            memoryBytes = 256L * 1024 * 1024,
                            encodeSlots = 1,
                        ),
                    label = plan.request.label,
                )
            when (val outcome = scheduler.submit(spec, now)) {
                is Outcome.Ok -> jobIds += outcome.value.id
                is Outcome.Err -> return Outcome.err(outcome.error)
            }
        }
        return Outcome.ok(jobIds)
    }

    /** CAS key for one finished chunk of a request. */
    fun chunkKey(
        request: RenderRequest,
        chunkRange: FrameRange,
    ): CasKeyV2 = CasKeyV2(request.template.withFrameRange(chunkRange.start, chunkRange.endExclusive))

    /** Store a finished chunk and return its key. */
    fun storeChunk(
        request: RenderRequest,
        chunkRange: FrameRange,
        bytes: ByteArray,
        now: LogicalTime,
    ): Outcome<CasKeyV2> {
        val key = chunkKey(request, chunkRange)
        return store
            .put(key, bytes, now, tags = setOf("render:${request.label}"))
            .map { key }
    }

    /**
     * Register the manifest for a finished render: its chunks become GC
     * roots. Chunks must already be in the store.
     */
    fun registerManifest(
        id: String,
        request: RenderRequest,
        chunkRanges: List<FrameRange>,
        now: LogicalTime,
    ): Outcome<RenderManifest> {
        val keys = chunkRanges.map { chunkKey(request, it) }
        for (key in keys) {
            if (!store.contains(key)) {
                return Outcome.err(
                    com.rotalex.videostudio.core.engine.engine2.core
                        .CasMiss(key.shortRef()),
                )
            }
        }
        val manifest = RenderManifest.fromKeys(id, keys, now)
        manifests[id] = manifest
        return Outcome.ok(manifest)
    }

    fun manifest(id: String): RenderManifest? = manifests[id]

    fun manifests(): List<RenderManifest> = manifests.values.sortedBy { it.id }

    fun gcRoots(): List<GcRoot> = manifests.values.map { it.toRoot() }

    /**
     * Run GC if the trigger fires (or [force]). This is the wiring that
     * phase 4 lacked: callers invoke it every engine tick and the trigger
     * decides.
     */
    fun maybeCollectGarbage(
        now: LogicalTime,
        dryRun: Boolean,
        force: Boolean = false,
    ): GcReport? {
        val stats = store.stats()
        val reason =
            gcTrigger.shouldRun(now, stats.totalBytes, stats.entries, manual = force)
                ?: return null
        val report = garbageCollector.run(store, gcRoots(), now, dryRun)
        if (!dryRun) gcTrigger.recordRun(now)
        return report
    }

    /** Exact stored chunk ranges matching a request identity template. */
    fun storedChunkRanges(request: RenderRequest): List<FrameRange> {
        val template = request.template
        return store
            .list()
            .filter { meta ->
                val c = meta.key.components
                c.account == template.account &&
                    c.project == template.project &&
                    c.kind == template.kind &&
                    c.density == template.density &&
                    c.canvas == template.canvas &&
                    c.frameRate == template.frameRate &&
                    c.colorSpace == template.colorSpace &&
                    c.alpha == template.alpha &&
                    c.presetId == template.presetId &&
                    c.presetVersion == template.presetVersion &&
                    c.paramsDigest == template.paramsDigest &&
                    c.assetsDigest == template.assetsDigest &&
                    c.engineVersion == template.engineVersion &&
                    c.encoderProfile == template.encoderProfile &&
                    c.frameStart >= request.range.start &&
                    c.frameEndExclusive <= request.range.endExclusive
            }.map { FrameRange(it.key.components.frameStart, it.key.components.frameEndExclusive) }
            .sortedBy { it.start }
    }

    /** Admit an external key string through the legacy gate. */
    fun admitExternalKey(
        raw: String,
        producer: String,
        now: LogicalTime,
    ): Outcome<CasKeyV2> = legacyGate.admit(raw, producer, now)

    /**
     * Drive the scheduler one tick: reap expired leases, dispatch runnable
     * tasks. Returns dispatched task ids; execution is the caller's job.
     */
    fun tick(
        now: LogicalTime,
        maxDispatch: Int,
    ): List<String> {
        scheduler.reapExpiredLeases(now)
        return scheduler.dispatch(maxDispatch, now).map { it.task.id }
    }

    fun completeTask(
        taskId: String,
        now: LogicalTime,
    ): Outcome<Unit> = scheduler.completeTask(taskId, now).map { }

    fun failTask(
        taskId: String,
        error: String,
        now: LogicalTime,
    ): Outcome<Unit> = scheduler.failTask(taskId, error, now).map { }

    fun jobProgress(jobId: String): Double? {
        val job = scheduler.job(jobId) ?: return null
        return job.progress(scheduler.tasksOf(jobId))
    }

    fun renderStatus(now: LogicalTime): String =
        buildString {
            appendLine("engine ${config.engineVersion} manifests=${manifests.size}")
            append(scheduler.render(now))
            append(encodePool.render())
            val stats = store.stats()
            appendLine("cas entries=${stats.entries} bytes=${stats.totalBytes} byAccount=${stats.byAccount}")
            append(legacyGate.render())
        }

    companion object {
        /** Build a template key component set with mandatory account/density. */
        fun template(
            account: AccountId,
            project: ProjectId,
            density: com.rotalex.videostudio.core.engine.engine2.cas.Density,
            presetId: String,
            presetVersion: Int,
            paramsDigest: String,
            assetsDigest: String,
            engineVersion: String,
            profile: EncodeProfile,
            canvas: com.rotalex.videostudio.core.engine.engine2.cas.Canvas =
                com.rotalex.videostudio.core.engine.engine2.cas.Canvas.VERTICAL_1080,
            frameRate: com.rotalex.videostudio.core.engine.engine2.cas.FrameRate =
                com.rotalex.videostudio.core.engine.engine2.cas.FrameRate.FPS_30,
        ): Outcome<CasKeyComponents> =
            CasKeyBuilder()
                .account(account)
                .project(project)
                .density(density)
                .kind(ChunkKind.FRAMES)
                .canvas(canvas)
                .frames(0, 1)
                .frameRate(frameRate)
                .preset(presetId, presetVersion)
                .paramsDigest(paramsDigest)
                .assetsDigest(assetsDigest)
                .engineVersion(engineVersion)
                .encoderProfile(profile.identity())
                .build()
                .map { it.components }
    }
}
