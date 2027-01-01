package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.CardParamValue
import com.rotalex.videostudio.core.domain.FrameChunk
import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.domain.FrameSpec
import com.rotalex.videostudio.core.engine.audio.sha256Hex
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Version factors of the chunk content key (strict-engine Phase 3; Phase 6 governs ABI formally). */
object ChunkCacheVersions {
    const val ENGINE: String = "strict-engine-1"
    const val PRESET_ABI: Int = 1
    const val SEED: String = "frame-deterministic"
    const val PIXEL_FORMAT: String = "png-rgba"
}

/** One frame's pixel-relevant spec inside the canonical chunk IR. */
@Serializable
data class ChunkIrFrame(
    val beatId: String,
    val onScreen: String?,
    val onText: String,
    val stack: List<String>,
    val cardParams: Map<String, CardParamValue>,
    val cueStartFrame: Int,
    val cueEndFrame: Int,
    val continuityKey: String?,
)

/**
 * Canonical IR of one chunk range: the frames it renders plus
 * every cue descriptor the renderer can consult for those
 * frames. The generated sources embed the full-scene cue list,
 * and `SceneRenderer` reads, per frame: the active cue, the
 * previous cue (exit crossfade while the active cue is younger
 * than the previous card's exit window, plus `previousCardId`),
 * the next cue (`nextCardId`), and the whole continuity group
 * of same-key cues (continuity phase spans the group). A chunk
 * that starts inside a crossfade window or inside a continuity
 * group therefore depends on cues far from its edges; the
 * context list is exactly those cues, in plan order.
 */
@Serializable
data class ChunkIr(
    val startFrame: Int,
    val endExclusive: Int,
    val frames: List<ChunkIrFrame>,
    val contextCues: List<ChunkIrFrame>,
)

object ChunkIrBuilder {
    fun irFor(
        plan: FramePlan,
        chunk: FrameChunk,
    ): ChunkIr {
        val endExclusive = chunk.startFrame + chunk.frameCount
        val cues = cueRuns(plan.frames)
        val overlapping =
            cues.indices.filter { index ->
                val cue = cues[index]
                cue.cueStartFrame < endExclusive && cue.cueEndFrame >= chunk.startFrame
            }
        val contextIndices = sortedSetOf<Int>()
        for (index in overlapping) {
            if (index > 0) contextIndices += index - 1
            if (index < cues.lastIndex) contextIndices += index + 1
            val key = cues[index].continuityKey
            if (key != null) {
                var first = index
                while (first > 0 && cues[first - 1].continuityKey == key) first--
                var last = index
                while (last < cues.lastIndex && cues[last + 1].continuityKey == key) last++
                contextIndices += first..last
            }
        }
        contextIndices -= overlapping.toSet()
        return ChunkIr(
            startFrame = chunk.startFrame,
            endExclusive = endExclusive,
            frames = plan.frames.filter { it.index in chunk.startFrame until endExclusive }.map { spec(it) },
            contextCues = contextIndices.map { spec(cues[it]) },
        )
    }

    /** One descriptor per cue run, mirroring the generated scene cue list. */
    private fun cueRuns(frames: List<FrameSpec>): List<FrameSpec> {
        val runs = mutableListOf<FrameSpec>()
        for (frame in frames) {
            val last = runs.lastOrNull()
            val startsNewRun =
                last == null || last.beatId != frame.beatId || last.cueStartFrame != frame.cueStartFrame
            if (startsNewRun) runs += frame
        }
        return runs
    }

    private fun spec(frame: FrameSpec): ChunkIrFrame =
        ChunkIrFrame(
            beatId = frame.beatId,
            onScreen = frame.onScreen,
            onText = frame.onText,
            stack = frame.stack,
            cardParams = frame.cardParams.toSortedMap(),
            cueStartFrame = frame.cueStartFrame,
            cueEndFrame = frame.cueEndFrame,
            continuityKey = frame.continuityKey,
        )

    fun sha256(ir: ChunkIr): String {
        val canonical =
            Json {
                encodeDefaults = true
                prettyPrint = false
            }.encodeToString(ir)
        return sha256Hex(canonical.encodeToByteArray())
    }
}

/**
 * Every factor that can change a chunk's pixels. The key is the
 * sha256 of these factors in fixed order — a missing factor is
 * a silent wrong-frames bug, so each one is named here and
 * pinned by a test.
 */
data class ChunkKeyInputs(
    val irSha256: String,
    val themeSha256: String,
    val cardSourcesSha256: String,
    val binarySha256: String,
    val fontsSha256: String,
    val account: String,
    val themeAccount: String,
    val slug: String,
    val density: Int,
    val size: String,
    val width: Int,
    val height: Int,
    val fpsRational: String,
    val pixelFormat: String = ChunkCacheVersions.PIXEL_FORMAT,
    val seed: String = ChunkCacheVersions.SEED,
    val engineVersion: String = ChunkCacheVersions.ENGINE,
    val presetAbiVersion: Int = ChunkCacheVersions.PRESET_ABI,
    val encoderConfig: String? = null,
)

/** Builds the CAS manifest stored for one rendered chunk. */
internal fun chunkManifest(
    key: String,
    inputs: ChunkKeyInputs,
    factors: ResumeKeyFactors,
    pngs: List<ResumePngEntry>,
): ChunkCacheManifest =
    ChunkCacheManifest(
        key = key,
        irSha256 = inputs.irSha256,
        themeSha256 = inputs.themeSha256,
        account = inputs.account,
        themeAccount = inputs.themeAccount,
        slug = inputs.slug,
        framesSha256 = factors.framesSha256,
        density = factors.density,
        size = factors.size,
        width = factors.width,
        height = factors.height,
        cardSourcesSha256 = factors.cardSourcesSha256,
        binarySha256 = factors.binarySha256,
        fontsSha256 = factors.fontsSha256,
        encoderConfig = inputs.encoderConfig,
        pngs = pngs,
    )

object ChunkKeys {
    fun compute(inputs: ChunkKeyInputs): String {
        val lines =
            listOf(
                "v2",
                "ir=${inputs.irSha256}",
                "theme=${inputs.themeSha256}",
                "cards=${inputs.cardSourcesSha256}",
                "binary=${inputs.binarySha256}",
                "fonts=${inputs.fontsSha256}",
                "account=${inputs.account}",
                "themeAccount=${inputs.themeAccount}",
                "slug=${inputs.slug}",
                "density=${inputs.density}",
                "size=${inputs.size}",
                "res=${inputs.width}x${inputs.height}",
                "fps=${inputs.fpsRational}",
                "px=${inputs.pixelFormat}",
                "seed=${inputs.seed}",
                "engine=${inputs.engineVersion}",
                "abi=${inputs.presetAbiVersion}",
                "encoder=${inputs.encoderConfig ?: "png"}",
            )
        return sha256Hex(lines.joinToString("\n").encodeToByteArray())
    }
}

/** CAS chunk manifest: key factors plus the recorded PNG blobs it references. */
@Serializable
data class ChunkCacheManifest(
    val schemaVersion: Int = SCHEMA_VERSION,
    val key: String,
    val irSha256: String,
    val themeSha256: String,
    val account: String = "",
    val themeAccount: String = "",
    val slug: String = "",
    val framesSha256: String,
    val density: Int,
    val size: String,
    val width: Int,
    val height: Int,
    val cardSourcesSha256: String,
    val binarySha256: String,
    val fontsSha256: String,
    val encoderConfig: String? = null,
    val pngs: List<ResumePngEntry>,
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}

/**
 * Content-addressed chunk cache (strict-engine Phase 3).
 *
 * Layout under [root]: `blobs/<hh>/<sha256>` for PNG contents,
 * `chunks/<hh>/<key>/manifest.json` for chunk entries, `pins/`
 * per-owner pin files for in-use keys, `live/` job manifest
 * registrations for GC, `tmp/` staging. Writes are atomic
 * (temp + rename on the same filesystem); reads verify every
 * blob's size and sha256 and the PNG dimensions — a corrupt
 * entry is evicted and reported as a miss. The whole cache is
 * deletable at any time: a miss only costs a re-render.
 */
@Suppress("TooManyFunctions") // one cohesive store: public API plus its layout/eviction internals
class ChunkContentCache(
    private val root: Path,
    private val quotaBytes: Long = DEFAULT_QUOTA_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val pidAlive: (Long) -> Boolean = { pid -> ProcessHandle.of(pid).isPresent },
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    /** Verified manifest for [key] at the expected geometry, or null on miss/corruption. */
    fun get(
        key: String,
        width: Int,
        height: Int,
    ): ChunkCacheManifest? {
        val manifest = readManifest(key) ?: return null
        val valid =
            manifest.width == width &&
                manifest.height == height &&
                manifest.pngs.all { entry ->
                    val blob = blobPath(entry.sha256)
                    Files.isRegularFile(blob) &&
                        Files.size(blob) == entry.bytes &&
                        sha256Hex(Files.readAllBytes(blob)) == entry.sha256 &&
                        pngDimensionsOrNull(blob) == (width to height)
                }
        if (!valid) deleteChunk(key)
        return if (valid) manifest else null
    }

    /** Copies the verified blobs of [key] into [targetDir]; returns the manifest on a hit. */
    fun materialize(
        key: String,
        targetDir: Path,
        width: Int,
        height: Int,
    ): ChunkCacheManifest? {
        val manifest = get(key, width, height) ?: return null
        Files.createDirectories(targetDir)
        for (entry in manifest.pngs) {
            Files.copy(blobPath(entry.sha256), targetDir.resolve(entry.name), StandardCopyOption.REPLACE_EXISTING)
        }
        touchManifest(key)
        return manifest
    }

    /**
     * Stores chunk PNGs from [sourceDir] under [manifest]'s key.
     * Returns false on the early cutoff: a valid entry already
     * exists, so nothing is rewritten. Identical PNG contents
     * across chunks share one blob.
     */
    fun put(
        manifest: ChunkCacheManifest,
        sourceDir: Path,
    ): Boolean {
        if (get(manifest.key, manifest.width, manifest.height) != null) return false
        Files.createDirectories(root.resolve(TMP_DIR))
        val staging = Files.createTempDirectory(root.resolve(TMP_DIR), "chunk-")
        var stored = false
        try {
            stored = stageAndMove(manifest, sourceDir, staging)
        } finally {
            if (!stored) deleteRecursively(staging)
        }
        if (stored) evictIfNeeded(protectedKey = manifest.key)
        return stored
    }

    private fun stageAndMove(
        manifest: ChunkCacheManifest,
        sourceDir: Path,
        staging: Path,
    ): Boolean {
        stageBlobs(manifest, sourceDir)
        Files.writeString(
            staging.resolve(MANIFEST_FILE),
            json.encodeToString(manifest) + "\n",
        )
        val dest = chunkDir(manifest.key)
        if (Files.isDirectory(dest)) return false
        Files.createDirectories(dest.parent)
        moveAtomic(staging, dest)
        return true
    }

    /**
     * Pins [key] for [owner] (one render job). Pins are per-owner
     * files recording pid and expiry, so a crashed job's pin stops
     * blocking eviction after [PIN_TTL_MS] (or immediately when
     * its pid is dead) and one job unpinning never releases a key
     * another concurrent job still materializes.
     */
    fun pin(
        key: String,
        owner: String = DEFAULT_PIN_OWNER,
        pid: Long = ProcessHandle.current().pid(),
    ) {
        Files.createDirectories(root.resolve(PINS_DIR))
        val now = clockMs()
        Files.writeString(
            pinPath(key, owner),
            "owner=$owner pid=$pid started=$now expires=${now + PIN_TTL_MS}\n",
        )
    }

    fun unpin(
        key: String,
        owner: String = DEFAULT_PIN_OWNER,
    ) {
        Files.deleteIfExists(pinPath(key, owner))
    }

    /** True while any owner's pin is unexpired and its pid lives; expired pins are collected. */
    fun isPinned(key: String): Boolean {
        val pinsDir = root.resolve(PINS_DIR)
        if (!Files.isDirectory(pinsDir)) return false
        val now = clockMs()
        var pinned = false
        Files.list(pinsDir).use { stream ->
            stream
                .filter { it.fileName.toString().startsWith("$key.") }
                .forEach { pinFile ->
                    if (pinIsLive(pinFile, now)) {
                        pinned = true
                    } else {
                        Files.deleteIfExists(pinFile)
                    }
                }
        }
        return pinned
    }

    private fun pinIsLive(
        pinFile: Path,
        nowMs: Long,
    ): Boolean {
        val fields =
            runCatching { Files.readString(pinFile) }
                .getOrNull()
                .orEmpty()
                .trim()
                .split(Regex("\\s+"))
                .mapNotNull { token ->
                    val parts = token.split("=", limit = 2)
                    if (parts.size == 2) parts[0] to parts[1] else null
                }.toMap()
        val expires = fields["expires"]?.toLongOrNull()
        val pid = fields["pid"]?.toLongOrNull()
        return expires != null && nowMs < expires && (pid == null || pidAlive(pid))
    }

    /**
     * Registers [keys] as the live manifest set of job [owner]
     * (production GC input): while registered and unexpired, GC
     * keeps these chunks even when another job triggers it.
     */
    fun registerLive(
        owner: String,
        keys: Set<String>,
        pid: Long = ProcessHandle.current().pid(),
    ) {
        val liveDir = root.resolve(LIVE_DIR)
        Files.createDirectories(liveDir)
        val now = clockMs()
        val body =
            buildString {
                appendLine("owner=$owner pid=$pid started=$now expires=${now + PIN_TTL_MS}")
                keys.sorted().forEach { appendLine(it) }
            }
        Files.writeString(liveDir.resolve(sanitizeOwner(owner) + ".live"), body)
    }

    fun unregisterLive(owner: String) {
        Files.deleteIfExists(root.resolve(LIVE_DIR).resolve(sanitizeOwner(owner) + ".live"))
    }

    /** Live keys from every unexpired, live-pid job registration; expired ones are collected. */
    fun liveKeys(): Set<String> {
        val liveDir = root.resolve(LIVE_DIR)
        if (!Files.isDirectory(liveDir)) return emptySet()
        val now = clockMs()
        val keys = mutableSetOf<String>()
        Files.list(liveDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".live") }.forEach { file ->
                val lines = runCatching { Files.readAllLines(file) }.getOrDefault(emptyList())
                val header = lines.firstOrNull().orEmpty()
                val fields =
                    header
                        .split(Regex("\\s+"))
                        .mapNotNull { token ->
                            val parts = token.split("=", limit = 2)
                            if (parts.size == 2) parts[0] to parts[1] else null
                        }.toMap()
                val expires = fields["expires"]?.toLongOrNull()
                val pid = fields["pid"]?.toLongOrNull()
                val live = expires != null && now < expires && (pid == null || pidAlive(pid))
                if (live) {
                    keys += lines.drop(1).filter { it.isNotBlank() }
                } else {
                    Files.deleteIfExists(file)
                }
            }
        }
        return keys
    }

    /** Deletes every unpinned chunk not in [liveKeys], then blobs no surviving manifest references. */
    fun gc(liveKeys: Set<String>) {
        for (key in chunkKeys()) {
            if (key !in liveKeys && !isPinned(key)) deleteChunk(key)
        }
        collectOrphanBlobs()
    }

    /** Production GC: keeps every registered live job's keys plus [extraLiveKeys]. */
    fun gcRegistered(extraLiveKeys: Set<String> = emptySet()) {
        gc(liveKeys() + extraLiveKeys)
    }

    fun totalBytes(): Long = treeSize(root.resolve(BLOBS_DIR)) + treeSize(root.resolve(CHUNKS_DIR))

    private fun stageBlobs(
        manifest: ChunkCacheManifest,
        sourceDir: Path,
    ) {
        for (entry in manifest.pngs) {
            val dest = blobPath(entry.sha256)
            if (Files.isRegularFile(dest)) continue
            val bytes = Files.readAllBytes(sourceDir.resolve(entry.name))
            check(sha256Hex(bytes) == entry.sha256) { "source PNG changed while storing: ${entry.name}" }
            Files.createDirectories(dest.parent)
            val temp = dest.resolveSibling(entry.sha256 + ".tmp-" + stagingId())
            Files.write(temp, bytes)
            moveAtomic(temp, dest)
        }
    }

    private fun stagingId(): String =
        java.util.UUID
            .randomUUID()
            .toString()

    private fun readManifest(key: String): ChunkCacheManifest? {
        val file = chunkDir(key).resolve(MANIFEST_FILE)
        val manifest =
            if (!Files.isRegularFile(file)) {
                null
            } else {
                runCatching { json.decodeFromString<ChunkCacheManifest>(Files.readString(file)) }.getOrNull()
            }
        return manifest?.takeIf { it.key == key && it.schemaVersion == ChunkCacheManifest.SCHEMA_VERSION }
    }

    private fun touchManifest(key: String) {
        runCatching {
            Files.setLastModifiedTime(
                chunkDir(key).resolve(MANIFEST_FILE),
                java.nio.file.attribute.FileTime
                    .fromMillis(System.currentTimeMillis()),
            )
        }
    }

    // detekt false positive: the elvis-break victim path is reachable whenever over quota.
    @Suppress("UnreachableCode")
    private fun evictIfNeeded(protectedKey: String) {
        var guard = 0
        while (totalBytes() > quotaBytes && guard++ <= MAX_EVICTION_ROUNDS) {
            val victim =
                chunkKeys()
                    .filter { it != protectedKey && !isPinned(it) }
                    .minByOrNull { manifestMtime(it) }
                    ?: break
            deleteChunk(victim)
            collectOrphanBlobs()
        }
    }

    private fun manifestMtime(key: String): Long {
        val file = chunkDir(key).resolve(MANIFEST_FILE)
        return runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L)
    }

    private fun collectOrphanBlobs() {
        val referenced = chunkKeys().flatMap { key -> readManifest(key)?.pngs.orEmpty().map { it.sha256 } }.toSet()
        val blobsDir = root.resolve(BLOBS_DIR)
        if (!Files.isDirectory(blobsDir)) return
        Files.walk(blobsDir).use { stream ->
            stream
                .filter { Files.isRegularFile(it) }
                .filter { it.fileName.toString() !in referenced }
                .forEach { Files.deleteIfExists(it) }
        }
    }

    private fun deleteChunk(key: String) {
        val dir = chunkDir(key)
        if (Files.isDirectory(dir)) deleteRecursively(dir)
    }

    private fun deleteRecursively(dir: Path) {
        if (!Files.isDirectory(dir)) return
        Files.walk(dir).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private fun chunkKeys(): List<String> {
        val chunksDir = root.resolve(CHUNKS_DIR)
        if (!Files.isDirectory(chunksDir)) return emptyList()
        return Files.list(chunksDir).use { stream ->
            stream
                .filter { Files.isDirectory(it) }
                .flatMap { hh ->
                    val keys =
                        Files.list(hh).use { inner ->
                            inner.filter { Files.isDirectory(it) }.map { it.fileName.toString() }.toList()
                        }
                    keys.stream()
                }.toList()
        }
    }

    private fun treeSize(dir: Path): Long {
        if (!Files.isDirectory(dir)) return 0
        return Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.mapToLong { Files.size(it) }.sum()
        }
    }

    private fun blobPath(sha256: String): Path = root.resolve(BLOBS_DIR).resolve(sha256.take(2)).resolve(sha256)

    private fun chunkDir(key: String): Path = root.resolve(CHUNKS_DIR).resolve(key.take(2)).resolve(key)

    private fun pinPath(
        key: String,
        owner: String,
    ): Path =
        root
            .resolve(PINS_DIR)
            .resolve(key + "." + sanitizeOwner(owner))

    private fun sanitizeOwner(owner: String): String {
        val cleaned = owner.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return cleaned.ifBlank { DEFAULT_PIN_OWNER }
    }

    // The fallback move IS the handling when the filesystem cannot rename atomically.
    @Suppress("SwallowedException")
    private fun moveAtomic(
        source: Path,
        dest: Path,
    ) {
        try {
            Files.move(source, dest, StandardCopyOption.ATOMIC_MOVE)
        } catch (error: AtomicMoveNotSupportedException) {
            Files.move(source, dest, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val DEFAULT_QUOTA_BYTES: Long = 2L * 1024 * 1024 * 1024
        private const val MAX_EVICTION_ROUNDS: Int = 1000
        private const val BLOBS_DIR: String = "blobs"
        private const val CHUNKS_DIR: String = "chunks"
        private const val PINS_DIR: String = "pins"
        private const val LIVE_DIR: String = "live"
        private const val DEFAULT_PIN_OWNER: String = "job"
        const val PIN_TTL_MS: Long = 6L * 60L * 60L * 1000L
        private const val TMP_DIR: String = "tmp"
        private const val MANIFEST_FILE: String = "manifest.json"
    }
}
