package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AlertsStoreProfilesTest {
    @Test
    fun alertFiresAfterForDurationAndResolvesWithHysteresis() {
        val engine = AlertEngine()
        engine.addRule(
            AlertRule(
                id = "queue-stuck",
                metric = "queue_depth",
                threshold = 50.0,
                forMs = 60_000,
                hysteresis = 10.0,
            ),
        )
        val pending = engine.evaluate("queue-stuck", 80.0, nowEpochMs = 0)
        assertEquals(AlertState.PENDING, pending!!.to)
        assertFalse(pending.notify)
        assertNull(engine.evaluate("queue-stuck", 80.0, nowEpochMs = 30_000))
        val firing = engine.evaluate("queue-stuck", 80.0, nowEpochMs = 61_000)
        assertEquals(AlertState.FIRING, firing!!.to)
        assertTrue(firing.notify)
        // Inside hysteresis band: still firing.
        assertNull(engine.evaluate("queue-stuck", 45.0, nowEpochMs = 70_000))
        val resolved = engine.evaluate("queue-stuck", 30.0, nowEpochMs = 80_000)
        assertEquals(AlertState.RESOLVED, resolved!!.to)
    }

    @Test
    fun pendingAlertCancelsWhenConditionClears() {
        val engine = AlertEngine()
        engine.addRule(AlertRule("r", "m", 10.0, forMs = 60_000))
        engine.evaluate("r", 20.0, 0)
        val cancelled = engine.evaluate("r", 5.0, 10_000)
        assertEquals(AlertState.INACTIVE, cancelled!!.to)
        assertTrue(engine.firing().isEmpty())
    }

    @Test
    fun cooldownAndEscalation() {
        val engine = AlertEngine()
        engine.addRule(
            AlertRule(
                "disk",
                "disk_free_pct",
                10.0,
                comparison = AlertRule.Comparison.LESS_THAN,
                severity = Severity.MEDIUM,
                cooldownMs = 60_000,
                escalateAfterMs = 120_000,
            ),
        )
        val fired = engine.evaluate("disk", 5.0, 0)
        assertTrue(fired!!.notify)
        // Before cooldown: silent.
        assertNull(engine.evaluate("disk", 5.0, 30_000))
        // Escalation after 2 minutes unacknowledged.
        val escalated = engine.evaluate("disk", 5.0, 130_000)
        assertEquals(Severity.HIGH, escalated!!.severity)
        engine.acknowledge("disk")
        assertNull(engine.evaluate("disk", 5.0, 400_000))
    }

    @Test
    fun silenceWindowSuppressesNonCritical() {
        // 03:00 UTC with ART offset -180 => 00:00 local, inside 23:00-07:00.
        val engine =
            AlertEngine(
                silenceWindows = listOf(SilenceWindow(23 * 60, 7 * 60)),
                utcOffsetMinutes = -180,
            )
        engine.addRule(AlertRule("warn-rule", "m", 10.0, severity = Severity.MEDIUM))
        engine.addRule(AlertRule("crit-rule", "m2", 10.0, severity = Severity.CRITICAL))
        val threeAmUtc = 3L * 3600 * 1000
        val silenced = engine.evaluate("warn-rule", 20.0, threeAmUtc)
        assertEquals(AlertState.SILENCED, silenced!!.to)
        assertFalse(silenced.notify)
        val critical = engine.evaluate("crit-rule", 20.0, threeAmUtc)
        assertEquals(AlertState.FIRING, critical!!.to)
        assertTrue(critical.notify)
    }

    @Test
    fun healthAggregationRespectsCriticality() {
        val registry = HealthRegistry()
        registry.register("db", critical = true) {
            HealthCheckResult("db", HealthStatus.UP)
        }
        registry.register("cache", critical = false) {
            HealthCheckResult("cache", HealthStatus.DOWN, "cold")
        }
        val report = registry.runAll(1000)
        assertEquals(HealthStatus.DEGRADED, report.status)
        assertEquals(QaVerdict.WARN, report.toCheckResult().verdict)

        val downRegistry = HealthRegistry()
        downRegistry.register("db", critical = true) {
            throw IllegalStateException("connection refused")
        }
        val downReport = downRegistry.runAll(1000)
        assertEquals(HealthStatus.DOWN, downReport.status)
        assertTrue(downReport.toJson().contains("\"status\":\"DOWN\""))
    }

    @Test
    fun sloBudgetAndBurnRate() {
        val slo = SloTracker("render-success", targetFraction = 0.99, windowMs = 86_400_000)
        repeat(990) { slo.record(good = true, atEpochMs = 1000) }
        repeat(10) { slo.record(good = false, atEpochMs = 1000) }
        assertEquals(0.99, slo.goodFraction(2000), 1e-9)
        assertEquals(0.0, slo.budgetRemainingFraction(2000), 0.01)
        assertEquals(1.0, slo.burnRate(2000, 86_400_000), 0.01)

        val burning = SloTracker("fast-burn", 0.99, 86_400_000)
        repeat(50) { burning.record(good = false, atEpochMs = 10_000) }
        repeat(50) { burning.record(good = true, atEpochMs = 10_000) }
        assertTrue(burning.burnRate(11_000, 3_600_000) > 14.4)
        assertTrue(burning.burnAlert(11_000))
        assertEquals(QaVerdict.FAIL, burning.toCheckResult(11_000).verdict)
    }

    @Test
    fun anomalyDetectorWarmupSpikeAndShift() {
        val detector = AnomalyDetector(alpha = 0.1, warmupSamples = 30)
        var verdict = detector.observe(100.0)
        assertFalse(verdict.warmedUp)
        val rng = Xoshiro256StarStar(4L)
        repeat(60) { verdict = detector.observe(100.0 + rng.nextDouble() * 2 - 1) }
        assertTrue(verdict.warmedUp)
        assertFalse(verdict.anomalous)
        val spike = detector.observe(200.0)
        assertTrue(spike.anomalous, spike.reason)
        // Sustained shift eventually trips CUSUM.
        var shiftSeen = false
        repeat(40) {
            if (detector.observe(108.0).anomalous) shiftSeen = true
        }
        assertTrue(shiftSeen)
    }

    @Test
    fun journalChainVerifiesAndDetectsTampering() {
        val journal = EventJournal()
        journal.append("render.started", 1000, mapOf("id" to "r1"))
        journal.append("render.chunk", 2000, mapOf("id" to "r1", "chunk" to "0"))
        journal.append("render.done", 3000, mapOf("id" to "r1"))
        assertEquals(-1, journal.verify())
        val (parsed, malformed) = EventJournal.parse(journal.serialize() + "\ntorn-line")
        assertEquals(1, malformed)
        assertEquals(3, parsed.size)
        assertEquals(-1, parsed.verify())
        // Tamper with a payload in the serialised form.
        val tampered = journal.serialize().replace("chunk=0", "chunk=9")
        val (tamperedJournal, _) = EventJournal.parse(tampered)
        assertTrue(tamperedJournal.verify() >= 0)
    }

    @Test
    fun journalCompactionKeepsChain() {
        val journal = EventJournal()
        for (i in 0 until 10) journal.append("event", i * 1000L, mapOf("i" to i.toString()))
        val dropped = journal.compact(cutoffEpochMs = 5000, nowEpochMs = 10_000)
        assertEquals(5, dropped)
        assertEquals(6, journal.size) // checkpoint + 5 kept
        assertEquals(-1, journal.verify())
    }

    @Test
    fun logQueryFiltersAndAggregates() {
        val records =
            listOf(
                LogRecord(1000, LogLevel.INFO, "render.chunk", "done", mapOf("preset" to logText("neon"))),
                LogRecord(2000, LogLevel.ERROR, "render.encode", "failed", errorType = "IOException"),
                LogRecord(3000, LogLevel.ERROR, "render.encode", "failed again", errorType = "IOException"),
                LogRecord(4000, LogLevel.WARN, "publish", "slow"),
            )
        val errors = LogQuery.filter(records, LogQuery.Filter(minLevel = LogLevel.ERROR))
        assertEquals(2, errors.size)
        val byPreset =
            LogQuery.filter(
                records,
                LogQuery.Filter(fieldEquals = mapOf("preset" to "neon")),
            )
        assertEquals(1, byPreset.size)
        val parsed = LogQuery.parseQuery("level>=WARN logger:render msg~fail")
        assertEquals(LogLevel.WARN, parsed.minLevel)
        assertEquals("render", parsed.loggerPrefix)
        assertEquals(2, LogQuery.filter(records, parsed).size)
        val top = LogQuery.topErrors(records)
        assertEquals(Triple("render.encode", "IOException", 2), top.first())
        val buckets = LogQuery.errorRateBuckets(records, 2000, 0, 4000)
        assertTrue(buckets.any { it.second > 0.0 })
    }

    @Test
    fun retentionPolicyEvictsOldestFirst() {
        val policy =
            RetentionPolicy(
                maxTotalBytes = 1000,
                maxAgeMs = 10_000,
                maxFiles = 3,
                maxFileBytes = 400,
            )
        val files =
            listOf(
                RetentionPolicy.StoredFile("old.log", 300, modifiedEpochMs = 0),
                RetentionPolicy.StoredFile("mid.log", 300, modifiedEpochMs = 5000),
                RetentionPolicy.StoredFile("new.log", 300, modifiedEpochMs = 9000),
                RetentionPolicy.StoredFile("active.log", 300, modifiedEpochMs = 10_000, isActive = true),
            )
        val evictions = policy.evictions(files, nowEpochMs = 10_000)
        assertTrue("old.log" in evictions, evictions.toString())
        assertFalse("active.log" in evictions)
        assertTrue(policy.shouldRotate(400))
        assertFalse(policy.shouldRotate(399))
        assertEquals("app.123.log", policy.rotatedName("app.log", 123))
    }

    @Test
    fun diagnosticsBundleRedactsAndCaps() {
        val bundle = DiagnosticsBundle(createdAtEpochMs = 1000, maxTotalBytes = 500)
        bundle.addText("notes.txt", "token is Bearer abcdefgh12345678 ok")
        bundle.addLogs(
            "logs.jsonl",
            listOf(LogRecord(0, LogLevel.ERROR, "x", "boom", fields = mapOf("password" to logText("hunter2")))),
        )
        val notes = bundle.file("notes.txt")!!
        assertFalse(notes.contains("abcdefgh12345678"), notes)
        assertFalse(bundle.file("logs.jsonl")!!.contains("hunter2"))
        assertTrue(bundle.manifest().contains("sha256="))
        bundle.addText("big.txt", "x".repeat(5000))
        assertTrue(bundle.totalBytes() <= 500 + 60, "bytes ${bundle.totalBytes()}")
        assertTrue(bundle.truncatedCount() > 0)
    }

    @Test
    fun watchdogReportsOverdue() {
        val watchdog = Watchdog(defaultDeadlineMs = 30_000)
        watchdog.register("encoder", nowEpochMs = 0)
        watchdog.register("uploader", nowEpochMs = 0)
        watchdog.beat("encoder", 40_000)
        val overdue = watchdog.overdue(45_000)
        assertEquals(1, overdue.size)
        assertEquals("uploader", overdue[0].first)
        assertEquals(HealthStatus.DOWN, watchdog.healthCheck(45_000).status)
        assertEquals(HealthStatus.UP, watchdog.healthCheck(10_000).status)
    }

    @Test
    fun renderGateAndPublishDecision() {
        val media =
            MediaInfo(
                container = "mp4",
                width = 1080,
                height = 1920,
                fpsNumerator = 30,
                fpsDenominator = 1,
                durationMs = 45_000,
                videoCodec = "h264",
                audioCodec = "aac",
                videoBitrateKbps = 8000.0,
                audioBitrateKbps = 128.0,
                audioSampleRateHz = 48_000,
                audioChannels = 2,
                keyframeIntervalFrames = 30,
                fileSizeBytes = 40_000_000,
            )
        val frames =
            (0 until 5).map { i ->
                ArgbFrame.of(64, 64) { x, y ->
                    ArgbFrame.packArgb(255, (x * 4 + i * 10) % 256, y * 4, 128)
                }
            }
        val artifact =
            RenderArtifact(
                id = "reel-1",
                media = media,
                frames = frames,
                audio = PcmAudio.sine(48_000, 3000, 1000.0, amplitude = 0.19, channels = 2),
                captions = listOf(CaptionCue(0, 0, 2000, listOf("Hola"))),
                renderTimeMsSamples = DoubleArray(20) { 10.0 },
            )
        val report = RenderGate.evaluate(artifact)
        val decision = RenderGate.publishDecision(report, acceptSkipped = true)
        assertTrue(
            decision.allowed,
            "blocked: ${decision.reason}; report=${QaReporters.text(report, includePassing = true)}",
        )
        // Without accepting skipped evidence, publication is refused.
        val strict = RenderGate.publishDecision(report, acceptSkipped = false)
        if (report.skippedCount > 0) assertFalse(strict.allowed)
    }

    @Test
    fun presetAcceptanceMatrix() {
        fun probe(
            id: String,
            moving: Boolean,
        ): PresetProbe {
            val frames =
                (0 until 3).map { i ->
                    ArgbFrame.of(32, 32) { x, y ->
                        ArgbFrame.packArgb(
                            255,
                            (x * 8 + if (moving) i * 40 else 0) % 256,
                            y * 8,
                            100,
                        )
                    }
                }
            return PresetProbe(id, frames, renderHashes = listOf(42L, 42L, 42L))
        }
        val good = PresetAcceptance.evaluateProbe(probe("neon", moving = true))
        assertEquals(QaVerdict.PASS, good.verdict, QaReporters.text(good, includePassing = true))
        val static = PresetAcceptance.evaluateProbe(probe("static", moving = false))
        assertEquals(QaVerdict.FAIL, static.verdict)
        val summary = PresetAcceptance.summarise(mapOf("neon" to good, "static" to static))
        assertEquals(0.5, summary.passRate, 1e-9)
        assertEquals(listOf("static"), summary.failedPresetIds)
        assertTrue(summary.render().contains("1/2"))
    }

    @Test
    fun impactSelectorLanes() {
        val selector = ImpactSelector.videoStudioDefault()
        val docsOnly = selector.select(listOf("docs/numero-97.md"))
        assertTrue(docsOnly.tags.isEmpty())
        assertFalse(docsOnly.runAll)
        val motion =
            selector.select(
                listOf("core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/motion2/X.kt"),
            )
        assertEquals(setOf("visual", "fast"), motion.tags)
        val unknown = selector.select(listOf("somewhere/else/Thing.kt"))
        assertTrue(unknown.runAll)
        assertTrue(unknown.tags.contains("audio"))
    }

    @Test
    fun checkCoverageTracker() {
        val tracker = CheckCoverageTracker()
        repeat(6) {
            tracker.record(
                QaReport(
                    "s",
                    listOf(
                        CheckResult.skipped("dead", "dead", "no wiring"),
                        CheckResult.pass("alive", "alive"),
                    ),
                ),
            )
        }
        assertEquals(listOf("dead"), tracker.alwaysSkipped())
        assertEquals(0.0, tracker.failureRate("alive"), 1e-9)
        assertTrue(tracker.summary().contains("dead"))
    }
}
