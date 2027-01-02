package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.BenchFingerprint
import com.rotalex.videostudio.core.domain.FrameChunk
import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.domain.FrameSpec
import com.rotalex.videostudio.core.engine.audio.sha256Hex
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Strict-engine residuals (phases 1-4): each test pins one gap
 * that survived the first implementation — legacy weak-identity
 * resume, lock recovery race, incomplete fingerprint, CAS key
 * factors, ±1-frame context sub-invalidation, unwired gc,
 * non-expiring pins, opt-in splitting, missing encode pool and
 * unmeasured swap.
 */
class StrictEngineResidualsTest {
    @TempDir
    lateinit var temp: Path

    private fun pngBytes(
        width: Int = 1080,
        height: Int = 1920,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(33).order(ByteOrder.BIG_ENDIAN)
        buffer.put(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        buffer.putInt(13)
        buffer.put("IHDR".encodeToByteArray())
        buffer.putInt(width)
        buffer.putInt(height)
        buffer.put(byteArrayOf(8, 2, 0, 0, 0))
        buffer.putInt(0)
        return buffer.array()
    }

    private fun factors(frames: String) =
        ResumeKeyFactors(
            framesSha256 = sha256Hex(frames.encodeToByteArray()),
            density = 4,
            size = "270x480",
            width = 1080,
            height = 1920,
            cardSourcesSha256 = "cards-v2",
            binarySha256 = "binary-v2",
            fontsSha256 = "fonts-v2",
        )

    @Test
    fun `legacy chunk without resume metadata is never reused`() {
        val dir = temp.resolve("chunk-000")
        Files.createDirectories(dir)
        val frames = "// generated frames"
        Files.writeString(dir.resolve("Frames.kt"), frames)
        // Correct count and dimensions, one PNG truncated to its
        // header: the old legacy check reused this directory even
        // after card/binary changes it could not see.
        Files.write(dir.resolve("frame-000.png"), pngBytes())
        Files.write(dir.resolve("frame-001.png"), pngBytes().copyOf(24))

        assertFalse(
            ChunkResumeStore.isResumable(dir, frames, factors(frames), frameCount = 2),
            "legacy directory must re-render once and gain metadata",
        )
    }

    @Test
    fun `held render lock excludes a second acquirer until close`() {
        val lockPath = temp.resolve("pkg/render.lock")
        val first = RenderLock.acquire(lockPath, "s", pid = 111L, nowMs = 1_000L) { true }
        try {
            assertFailsWith<IllegalStateException> {
                RenderLock.acquire(lockPath, "s", pid = 222L, nowMs = 2_000L) { true }
            }
        } finally {
            first.close()
        }
        assertFalse(Files.exists(lockPath), "close removes our lock file")
        // After release the next render acquires cleanly, no warning.
        RenderLock.acquire(lockPath, "s", pid = 222L, nowMs = 3_000L) { true }.use { second ->
            assertNull(second.recoveredWarning)
        }
    }

    @Test
    fun `stale legacy lock is taken over with a warning, live legacy lock blocks`() {
        val lockPath = temp.resolve("render.lock")
        Files.writeString(lockPath, "pid=999999937 started=1000 slug=s\n")
        RenderLock.acquire(lockPath, "s", pid = 111L, nowMs = 10_000_000L) { false }.use { taken ->
            assertTrue(taken.recoveredWarning?.contains("stale render lock") == true)
        }
        Files.writeString(lockPath, "pid=424242 started=10000000 slug=s\n")
        assertFailsWith<IllegalStateException> {
            RenderLock.acquire(lockPath, "s", pid = 111L, nowMs = 10_001_000L) { true }
        }
        assertTrue(Files.isRegularFile(lockPath), "live legacy lock stays untouched")
    }

    @Test
    fun `cas key separates account density and size at identical pixels`() {
        val base =
            ChunkKeyInputs(
                irSha256 = "ir",
                account = "riqueza_mental",
                themeAccount = "riqueza_mental",
                density = 4,
                size = "270x480",
                themeSha256 = "theme",
                cardSourcesSha256 = "cards",
                binarySha256 = "binary",
                fontsSha256 = "fonts",
                width = 1080,
                height = 1920,
                fpsRational = "30/1",
            )
        val key = ChunkKeys.compute(base)
        // Same pixel geometry, different dp layout.
        assertNotEquals(key, ChunkKeys.compute(base.copy(density = 2, size = "540x960")))
        assertNotEquals(key, ChunkKeys.compute(base.copy(account = "otra_cuenta")))
        assertNotEquals(key, ChunkKeys.compute(base.copy(themeAccount = "otra_cuenta")))
        assertEquals(key, ChunkKeys.compute(base.copy()))
    }

    private fun plan(prevText: String): FramePlan {
        val frames =
            (0 until 180).map { index ->
                val beat = index / 60
                FrameSpec(
                    index = index,
                    t = index / 30.0,
                    beatId = "beat-$beat",
                    onScreen = "card-$beat",
                    onText = if (beat == 0) prevText else "TEXT $beat",
                    cueStartFrame = beat * 60,
                    cueEndFrame = beat * 60 + 59,
                    continuityKey = if (beat < 2) "group" else null,
                )
            }
        return FramePlan(
            slug = "s",
            durationS = 6.0,
            totalFrames = 180,
            hookFrames = 60,
            frames = frames,
        )
    }

    @Test
    fun `chunk starting mid cue depends on the previous cue not just frame minus one`() {
        // Chunk starts at frame 70, inside beat-1: frame 69 is the
        // same cue, but exit crossfade draws beat-0 beneath the
        // first frames. Editing beat-0 must change this chunk's IR.
        val chunk = FrameChunk(index = 1, startFrame = 70, frameCount = 50)
        val before = ChunkIrBuilder.sha256(ChunkIrBuilder.irFor(plan("ANTES"), chunk))
        val after = ChunkIrBuilder.sha256(ChunkIrBuilder.irFor(plan("DESPUES"), chunk))
        assertNotEquals(before, after, "previous-cue edit must invalidate the mid-cue chunk")

        val ir = ChunkIrBuilder.irFor(plan("ANTES"), chunk)
        assertEquals(listOf("beat-0", "beat-2"), ir.contextCues.map { it.beatId })
        assertEquals(
            listOf(ChunkIrContinuityGroup("group", 0, 119)),
            ir.continuityGroups,
            "continuity phase spans the whole group, not the chunk",
        )
    }

    @Test
    fun `expired pin stops protecting and collectGarbage drops orphan blobs`() {
        var now = 1_000_000L
        val cache =
            ChunkContentCache(
                temp.resolve("cas"),
                pinTtlMs = 60_000L,
                nowMs = { now },
                pinPid = { 111L },
            )
        cache.pin("key-a")
        assertTrue(cache.isPinned("key-a"))
        now += 61_000L
        assertFalse(cache.isPinned("key-a"), "crashed render's pin must expire")

        // Orphan blob with no manifest: collectGarbage removes it
        // without touching chunks.
        val blobDir = temp.resolve("cas/blobs/ab")
        Files.createDirectories(blobDir)
        val orphan = blobDir.resolve("ab".repeat(32))
        Files.write(orphan, pngBytes())
        assertEquals(1, cache.collectGarbage())
        assertFalse(Files.exists(orphan))
    }

    @Test
    fun `encode segments are gop aligned and cover every frame`() {
        val segments = SegmentedEncodePool.planSegments(totalFrames = 1350, workers = 4)
        assertTrue(segments.size > 1)
        assertEquals(1350, segments.sumOf { it.frameCount })
        assertEquals(0, segments.first().startFrame)
        for ((previous, next) in segments.zipWithNext()) {
            assertEquals(previous.startFrame + previous.frameCount, next.startFrame)
            assertEquals(0, next.startFrame % SegmentedEncodePool.GOP_FRAMES)
        }
        assertEquals(1, SegmentedEncodePool.planSegments(totalFrames = 450, workers = 4).size)
        assertEquals(1, SegmentedEncodePool.planSegments(totalFrames = 1350, workers = 1).size)
    }

    @Test
    fun `deterministic pre split adapts partition to workers reproducibly`() {
        val chunks =
            listOf(
                FrameChunk(index = 0, startFrame = 0, frameCount = 240),
                FrameChunk(index = 1, startFrame = 240, frameCount = 240),
            )
        val split = deterministicPreSplit(chunks, workers = 4)
        assertEquals(480, split.sumOf { it.frameCount })
        assertTrue(split.size > chunks.size, "pool of 4 needs more than 2 units: $split")
        assertEquals(split, deterministicPreSplit(chunks, workers = 4), "pure function of plan+workers")
        assertEquals(chunks, deterministicPreSplit(chunks, workers = 1))
        // Coverage stays contiguous and ordered.
        var cursor = 0
        for (chunk in split) {
            assertEquals(cursor, chunk.startFrame)
            cursor += chunk.frameCount
        }
    }

    @Test
    fun `swap delta parses vmstat and flags contamination`() {
        val before = SwapActivitySampler.parseVmstat("pswpin 100\npswpout 50\npgfault 9\n")
        val after = SwapActivitySampler.parseVmstat("pswpin 100\npswpout 57\n")
        val delta = SwapActivitySampler.delta(before, after)
        assertEquals(SwapDelta(0L, 7L), delta)
        assertTrue(delta?.contaminated == true)
        assertNull(SwapActivitySampler.parseVmstat("pgfault 9\n"))
        assertNull(SwapActivitySampler.delta(null, after))
    }

    @Test
    fun `extended fingerprint separates environments the base fingerprint conflates`() {
        fun extended(
            cores: Int,
            ffmpegSha: String,
        ) = ExtendedBenchFingerprint(
            base =
                BenchFingerprint(
                    cpuModel = "CPU",
                    ramBytes = 1024,
                    filesystem = "ext4",
                    kernel = "Linux 6",
                    jdkVersion = "21",
                    fastComposeSha256 = "fc",
                    ffmpegVersion = "ffmpeg version 7",
                    encoderThreads = "auto:8",
                    maxHeapBytes = 1024,
                    osName = "Linux",
                    osArch = "amd64",
                ),
            cores = cores,
            ffmpegSha256 = ffmpegSha,
            cardSourcesSha256 = "cards",
            fontsSha256 = "fonts",
            engineVersion = "strict-engine-1",
            javaVendor = "Temurin",
            javaVmName = "OpenJDK",
            swapFreeBytes = 0L,
        )
        val a = extended(cores = 8, ffmpegSha = "ff-a")
        val b = extended(cores = 4, ffmpegSha = "ff-b")
        assertNotEquals(a.digest(), b.digest())
        assertFalse(a.comparableWith(b))
        assertTrue(a.comparabilityDiff(b).any { it.startsWith("cores:") })
        assertTrue(a.comparabilityDiff(b).any { it.startsWith("ffmpeg:") })
        assertTrue(a.comparableWith(extended(cores = 8, ffmpegSha = "ff-a")))
    }

    @Test
    fun `font identity covers system font directories`() {
        val dirs = defaultRenderFontDirs()
        assertTrue(Path.of("/usr/share/fonts") in dirs, "system fonts must be in the identity: $dirs")
        val systemRoot = System.getenv("SystemRoot")?.takeIf { it.isNotBlank() }
        if (systemRoot != null) {
            assertTrue(Path.of(systemRoot, "Fonts") in dirs, "windows fonts must be in the identity: $dirs")
        }
    }
}
