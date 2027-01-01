package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.AssembledFrame
import com.rotalex.videostudio.core.domain.Beat
import com.rotalex.videostudio.core.domain.FrameChunk
import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.domain.FrameSpec
import com.rotalex.videostudio.core.domain.Script
import com.rotalex.videostudio.core.engine.audio.CommandOutcome
import com.rotalex.videostudio.core.engine.audio.CommandRunner
import com.rotalex.videostudio.core.engine.audio.SfxTrack
import com.rotalex.videostudio.core.engine.audio.sha256Hex
import com.rotalex.videostudio.core.engine.character2.CharacterAsset
import com.rotalex.videostudio.core.engine.character2.CharacterAssetKind
import com.rotalex.videostudio.core.engine.character2.CharacterSkin
import com.rotalex.videostudio.core.engine.character2.LipSyncBuilder
import com.rotalex.videostudio.core.engine.character2.PhonemeEvent
import com.rotalex.videostudio.core.engine.character2.Point2
import com.rotalex.videostudio.core.engine.character2.SkinStack
import com.rotalex.videostudio.core.engine.character2.SlotAttachment
import com.rotalex.videostudio.core.engine.character2.characterPreset
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StrictEngineMotorTest {
    @TempDir
    lateinit var temp: Path

    private fun pngBytes(
        width: Int = 1080,
        height: Int = 1920,
        payload: ByteArray = byteArrayOf(1),
    ): ByteArray {
        val buffer = ByteBuffer.allocate(33 + payload.size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        buffer.putInt(13)
        buffer.put("IHDR".encodeToByteArray())
        buffer.putInt(width)
        buffer.putInt(height)
        buffer.put(byteArrayOf(8, 2, 0, 0, 0))
        buffer.putInt(0)
        buffer.put(payload)
        return buffer.array()
    }

    private fun factors(frames: String) =
        ResumeKeyFactors(
            framesSha256 = sha256Hex(frames.encodeToByteArray()),
            density = 4,
            size = "270x480",
            width = 1080,
            height = 1920,
            cardSourcesSha256 = "cards",
            binarySha256 = "binary",
            fontsSha256 = "fonts",
        )

    @Test
    fun `legacy chunk without metadata is never reused even truncated after valid header`() {
        val dir = temp.resolve("chunk-000")
        Files.createDirectories(dir)
        val frames = "generated frames source"
        Files.writeString(dir.resolve("Frames.kt"), frames)
        // Valid IHDR header, truncated body: the old legacy check reused this.
        Files.write(dir.resolve("frame-000.png"), pngBytes().copyOf(24))
        Files.write(dir.resolve("frame-001.png"), pngBytes())
        assertFalse(
            ChunkResumeStore.isResumable(dir, frames, factors(frames), frameCount = 2),
            "legacy directory without resume.json must re-render",
        )
    }

    private fun planWithBeats(
        editedFirst: Boolean = false,
        continuity: Boolean = false,
    ): FramePlan {
        val beats =
            (0 until 4).map { index ->
                Beat(
                    id = "beat-$index",
                    role = "Definición",
                    tIn = index * 2.0,
                    tOut = index * 2.0 + 2.0,
                    onScreen = "narrative/definition-card",
                    onText = if (editedFirst && index == 0) "EDITED" else "TEXT $index",
                    voice = "voice $index",
                    continuityKey = if (continuity) "run" else null,
                )
            }
        val script =
            Script(
                style = "concept-drop",
                account = "riqueza_mental",
                duration = 8.0,
                voiceWpm = 155,
                topic = "Context",
                beats = beats,
            )
        return FramePlanner().plan(script, slug = "context-test")
    }

    @Test
    fun `chunk starting inside crossfade window depends on previous cue`() {
        // Chunk starts at frame 65, inside beat-1 (60..119) but within
        // the exit-crossfade window of beat-0; beats/chunks unaligned.
        val chunk = FrameChunk(index = 1, startFrame = 65, frameCount = 30)
        val before = ChunkIrBuilder.sha256(ChunkIrBuilder.irFor(planWithBeats(), chunk))
        val after = ChunkIrBuilder.sha256(ChunkIrBuilder.irFor(planWithBeats(editedFirst = true), chunk))
        assertNotEquals(before, after, "editing the previous cue must invalidate the crossfade chunk")
    }

    @Test
    fun `continuity group context covers the whole group`() {
        val chunk = FrameChunk(index = 2, startFrame = 120, frameCount = 60)
        val ir = ChunkIrBuilder.irFor(planWithBeats(continuity = true), chunk)
        val contextIds = ir.contextCues.map { it.beatId }.toSet()
        assertTrue("beat-0" in contextIds, "group start must be in context: $contextIds")
        assertTrue("beat-3" in contextIds, "group end must be in context: $contextIds")
    }

    @Test
    fun `pinning is per owner with expiry and gc keeps registered live keys`() {
        var now = 1_000L
        val cache =
            ChunkContentCache(
                temp.resolve("cas"),
                clockMs = { now },
                pidAlive = { true },
            )
        cache.pin("key-a", owner = "job-1", pid = 111)
        cache.pin("key-a", owner = "job-2", pid = 222)
        cache.unpin("key-a", owner = "job-1")
        assertTrue(cache.isPinned("key-a"), "job-2 pin must survive job-1 unpin")
        now += ChunkContentCache.PIN_TTL_MS + 1
        assertFalse(cache.isPinned("key-a"), "expired pin must not block eviction")

        cache.registerLive("job-3", setOf("key-live"), pid = 333)
        assertEquals(setOf("key-live"), cache.liveKeys())
        cache.unregisterLive("job-3")
        assertTrue(cache.liveKeys().isEmpty())
    }

    @Test
    fun `stale lock recovery claims by rename and live lock aborts`() {
        val lock = temp.resolve("render.lock")
        Files.writeString(lock, "pid=999999 started=0 slug=old\n")
        val acquired =
            RenderLock.acquire(lock, "new", pid = 4242, nowMs = 10_000, pidAlive = { false })
        assertTrue(acquired.recoveredWarning != null)
        assertTrue(Files.readString(lock).contains("pid=4242"))
        val error =
            runCatching {
                RenderLock.acquire(lock, "other", pid = 5555, nowMs = 11_000, pidAlive = { true })
            }.exceptionOrNull()
        assertTrue(error is IllegalStateException, "live lock must abort: $error")
        assertTrue(Files.readString(lock).contains("pid=4242"), "live lock must stay untouched")
    }

    @Test
    fun `encode pool runs off caller thread and reservations learn real bytes`() {
        val caller = Thread.currentThread().name
        var encodeThread = ""
        val scheduler =
            ChunkScheduler(
                ChunkSchedulerConfig(
                    maxParallel = 2,
                    ioParallel = 1,
                    encodeParallel = 1,
                    budgetBytes = Long.MAX_VALUE / 4,
                    bytesPerFrame = 1_000_000,
                    splitThresholdMs = Long.MAX_VALUE,
                    minSplitFrames = 60,
                ),
            )
        val outcomes =
            scheduler.run(
                listOf(
                    ScheduledUnit("chunk-000", FrameChunk(0, 0, 60), ChunkPool.RENDER) { 6_000L },
                    ScheduledUnit("encode", FrameChunk(1, 60, 1), ChunkPool.ENCODE) {
                        encodeThread = Thread.currentThread().name
                        0L
                    },
                ),
                onAssembled = {},
                actualBytes = { it.value },
            )
        assertEquals(2, outcomes.size)
        assertNotEquals(caller, encodeThread)
        assertTrue(encodeThread.startsWith("chunk-encode"), encodeThread)
    }

    @Test
    fun `canonical partition is gop aligned regardless of requested size`() {
        assertEquals(120, CanonicalPartition.chunkSizeFor(120))
        assertEquals(240, CanonicalPartition.chunkSizeFor(240))
        assertEquals(60, CanonicalPartition.chunkSizeFor(90))
        assertEquals(60, CanonicalPartition.chunkSizeFor(60))
        assertEquals(30, CanonicalPartition.chunkSizeFor(30))
    }

    @Test
    fun `segment encode reuses unchanged segments and re-encodes edited range`() {
        val commands = mutableListOf<List<String>>()
        val runner =
            CommandRunner { command ->
                commands += command
                Files.createDirectories(Path.of(command.last()).toAbsolutePath().parent)
                Files.write(Path.of(command.last()), ("mp4-" + commands.size).encodeToByteArray())
                CommandOutcome(exitCode = 0, stdout = "", stderr = "")
            }
        val encoder = FfmpegEncoder(binary = Path.of("/fake/ffmpeg"), runner = runner)
        val service = SegmentEncodeService(encoder, temp.resolve("cache"))
        val framesDir = temp.resolve("frames")
        Files.createDirectories(framesDir)
        val narration = temp.resolve("narration.wav")
        BenchFixtures.writeExactWav(narration, 4.0)

        fun assembled(edited: Boolean) =
            (0 until 120).map { frame ->
                AssembledFrame(
                    frame = frame,
                    name = "%05d.png".format(frame),
                    sha256 = if (edited && frame == 90) "edited" else "hash-$frame",
                )
            }
        val first =
            service.encode(
                SegmentEncodeRequest(framesDir, assembled(false), narration, temp.resolve("out.mp4"), "id-1"),
            )
        assertEquals(2, first.segmentsTotal)
        assertEquals(0, first.segmentsReused)
        val second =
            service.encode(
                SegmentEncodeRequest(framesDir, assembled(false), narration, temp.resolve("out.mp4"), "id-1"),
            )
        assertEquals(2, second.segmentsReused, "unchanged re-render must reuse every segment")
        val third =
            service.encode(
                SegmentEncodeRequest(framesDir, assembled(true), narration, temp.resolve("out.mp4"), "id-1"),
            )
        assertEquals(1, third.segmentsReused)
        assertEquals(1, third.segmentsEncoded, "only the edited GOP segment re-encodes")
        val draft =
            service.encode(
                SegmentEncodeRequest(
                    framesDir,
                    assembled(false),
                    narration,
                    temp.resolve("draft.mp4"),
                    "id-1",
                    draft = true,
                ),
            )
        assertEquals(0, draft.segmentsReused, "draft rung has its own segment identity")
    }

    @Test
    fun `sfx events are semantic deterministic and mix keeps duration`() {
        val plan = planWithBeats()
        val events = SfxTrack.eventsFor(plan, sampleRate = 24_000)
        assertEquals(events, SfxTrack.eventsFor(plan, sampleRate = 24_000))
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { it.atSample > 0 })
        val narration = temp.resolve("narration.wav")
        BenchFixtures.writeExactWav(narration, 8.0)
        val outcome = SfxTrack.mixIntoNarration(plan, narration, temp.resolve("mixed.wav"))
        assertTrue(outcome.eventsPlaced > 0)
        val mixed = WavAnalyzerProbe.durationSeconds(outcome.mixedWav)
        assertEquals(8.0, mixed, 0.05)
    }

    @Test
    fun `character preset seek is deterministic with lip sync and draw list`() {
        val preset =
            characterPreset("presenter", "Presenter") {
                slot("body", defaultAssetId = "body-vector", drawOrder = 10, required = true)
                slot("head", defaultAssetId = "head-vector", drawOrder = 20, required = true)
                asset(
                    CharacterAsset(
                        id = "body-vector",
                        kind = CharacterAssetKind.VECTOR,
                        sourcePath = "vector:body",
                        designWidth = 380.0,
                        designHeight = 620.0,
                    ),
                )
                asset(
                    CharacterAsset(
                        id = "head-vector",
                        kind = CharacterAssetKind.VECTOR,
                        sourcePath = "vector:head",
                        designWidth = 300.0,
                        designHeight = 300.0,
                    ),
                )
                skin(
                    SkinStack(
                        listOf(
                            CharacterSkin(
                                id = "base",
                                displayName = "Base",
                                attachments =
                                    mapOf(
                                        "body" to SlotAttachment("body", "body-vector"),
                                        "head" to SlotAttachment("head", "head-vector"),
                                    ),
                            ),
                        ),
                    ),
                )
                place(Point2(540.0, 1574.0))
                says(0.0, 2.0, "Hola, esto es una prueba")
                lipSync(
                    LipSyncBuilder.fromArpabet(
                        listOf(
                            PhonemeEvent("HH", 0.0, 0.2),
                            PhonemeEvent("OW", 0.2, 0.5),
                            PhonemeEvent("L", 0.5, 0.7),
                            PhonemeEvent("AA", 0.7, 1.0),
                        ),
                    ),
                )
            }
        val first = preset.seek(frameIndex = 15, fps = 30)
        val second = preset.seek(frameIndex = 15, fps = 30)
        assertEquals(first.drawList.toString(), second.drawList.toString())
        assertTrue(first.drawList.size >= 4, "parts + face + mouth: ${first.drawList}")
        assertEquals("presenter", preset.toCardParams()["character"])
    }

    @Test
    fun `frame spec fixture sanity`() {
        val spec =
            FrameSpec(
                index = 0,
                t = 0.0,
                beatId = "b",
                onScreen = null,
                onText = "",
                cueStartFrame = 0,
                cueEndFrame = 59,
            )
        assertEquals(59, spec.cueEndFrame)
    }
}

/** Duration probe via the production analyzer. */
object WavAnalyzerProbe {
    fun durationSeconds(path: Path): Double =
        com.rotalex.videostudio.core.engine.audio
            .WavAnalyzer()
            .analyze(path)
            .durationS
}
