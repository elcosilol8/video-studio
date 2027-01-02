package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.Beat
import com.rotalex.videostudio.core.domain.Script
import com.rotalex.videostudio.core.engine.audio.CommandOutcome
import com.rotalex.videostudio.core.engine.audio.CommandRunner
import com.rotalex.videostudio.core.engine.audio.sha256Hex
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Resume identity under deterministic pre-splitting: a split half
 * resumes only from its own directory and metadata, never from
 * the parent chunk sharing its index, and a stale split-directory
 * Frames.kt is rewritten before it can render.
 */
class ParallelResumeSplitTest {
    @TempDir
    lateinit var temp: Path

    private inner class ScriptedRunner : CommandRunner {
        val commands = Collections.synchronizedList(mutableListOf<List<String>>())

        override fun run(command: List<String>): CommandOutcome {
            commands += command
            return when {
                command.any { it.contains("ffprobe") } -> {
                    CommandOutcome(exitCode = 0, stdout = probeJson(), stderr = "")
                }

                command.any { it.contains("volumedetect") } -> {
                    CommandOutcome(exitCode = 0, stdout = "", stderr = "mean_volume: -24.1 dB")
                }

                command.any { it == "-framerate" } -> {
                    Files.write(Path.of(command.last()), "fake-mp4".encodeToByteArray())
                    CommandOutcome(exitCode = 0, stdout = "", stderr = "")
                }

                command[1] == "render" -> renderChunk(command)
                else -> CommandOutcome(exitCode = 0, stdout = "", stderr = "")
            }
        }

        fun renderOutputDirs(): List<String> =
            commands
                .filter { it.getOrNull(1) == "render" }
                .map { Path.of(it[it.indexOf("-o") + 1]).fileName.toString() }

        private fun renderChunk(command: List<String>): CommandOutcome {
            val outDir = Path.of(command[command.indexOf("-o") + 1])
            Files.createDirectories(outDir)
            val framesText = Files.readString(Path.of(command[2]))
            val sequence =
                Regex("sequenceOf\\(([0-9, ]*)\\)")
                    .find(framesText)
                    ?.groupValues
                    ?.get(1)
                    .orEmpty()
            val count = if (sequence.isBlank()) 0 else sequence.split(",").size
            val seed = sha256Hex(framesText.encodeToByteArray()).encodeToByteArray()
            repeat(count) { index ->
                Files.write(
                    outDir.resolve("frame-%03d.png".format(index)),
                    pngBytes(1080, 1920, seed + index.toByte()),
                )
            }
            return CommandOutcome(exitCode = 0, stdout = "{}", stderr = "")
        }
    }

    private fun pngBytes(
        width: Int,
        height: Int,
        payload: ByteArray,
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

    private fun probeJson(): String {
        val formatted = String.format(Locale.ROOT, "%.6f", 8.0)
        return """
            {"streams":[
              {"codec_type":"video","codec_name":"h264","width":1080,"height":1920,
               "r_frame_rate":"30/1","nb_frames":"240","duration":"$formatted","pix_fmt":"yuv420p"},
              {"codec_type":"audio","codec_name":"aac","sample_rate":"48000","duration":"$formatted"}
            ],"format":{"bit_rate":"1450000","duration":"$formatted"}}
            """.trimIndent()
    }

    private fun script(): Script =
        Script(
            style = "concept-drop",
            account = "riqueza_mental",
            duration = 8.0,
            voiceWpm = 155,
            topic = "Scheduler",
            beats =
                (0 until 4).map { index ->
                    Beat(
                        id = "beat-$index",
                        role = "Definición",
                        tIn = index * 2.0,
                        tOut = index * 2.0 + 2.0,
                        onScreen = "narrative/definition-card",
                        onText = "TEXT $index",
                        voice = "voice $index",
                    )
                },
        )

    private fun narration(): Path {
        val path = temp.resolve("narration.wav")
        BenchFixtures.writeExactWav(path, 8.0)
        return path
    }

    private fun service(
        stub: ScriptedRunner,
        maxParallelChunks: Int,
    ): RenderVideoService =
        RenderVideoService(
            fastCompose =
                FastComposeRunner(
                    workspaceRoot = temp,
                    envFastComposeBin = "/fake/fast-compose",
                    pathEntries = emptyList(),
                    runner = stub,
                ),
            encoder = FfmpegEncoder(binary = Path.of("/fake/ffmpeg"), runner = stub),
            qa =
                RenderQa(
                    ffprobeBinary = Path.of("/fake/ffprobe"),
                    ffmpegBinary = Path.of("/fake/ffmpeg"),
                    runner = stub,
                ),
            seams =
                RenderSeams(
                    cardSourcesHash = { "cards-v1" },
                    fontDirs = listOf(temp.resolve("fonts")),
                    maxParallelChunks = { maxParallelChunks },
                    inFlightBudgetBytes = { Long.MAX_VALUE / 4 },
                ),
        )

    private fun request(
        narration: Path,
        packageDir: Path,
        resume: Boolean,
    ): RenderVideoRequest =
        RenderVideoRequest(
            script = script(),
            slug = "parallel-resume-test",
            narrationWav = narration,
            packageDir = packageDir,
            chunkSize = 120,
            density = 4,
            size = "270x480",
            resume = resume,
        )

    @Test
    fun `parallel resume reuses split units from the previous parallel render`() {
        val narration = narration()
        val packageDir = temp.resolve("pkg-split-resume")
        val firstStub = ScriptedRunner()
        val first =
            service(firstStub, maxParallelChunks = 4)
                .renderVideo(request(narration, packageDir, resume = false))

        assertEquals(
            setOf("chunk-000-s0", "chunk-000-s60", "chunk-001-s120", "chunk-001-s180"),
            firstStub.renderOutputDirs().toSet(),
            "two 120-frame chunks at four workers must pre-split into four 60-frame units",
        )

        val resumeStub = ScriptedRunner()
        val resumed =
            service(resumeStub, maxParallelChunks = 4)
                .renderVideo(request(narration, packageDir, resume = true))

        assertEquals(0, resumeStub.renderOutputDirs().size, "every split unit must resume from its own metadata")
        assertEquals(first.assembled.map { it.sha256 }, resumed.assembled.map { it.sha256 })
        assertEquals(4, resumed.qa.instrumentation?.cacheHits)
        assertEquals(0, resumed.qa.instrumentation?.cacheMisses)
        assertTrue(resumed.qa.gate, "${resumed.qa.items}")
    }

    @Test
    fun `parent chunk resume does not leak into split halves`() {
        val narration = narration()
        val packageDir = temp.resolve("pkg-parent-resume")
        val sequentialStub = ScriptedRunner()
        service(sequentialStub, maxParallelChunks = 1)
            .renderVideo(request(narration, packageDir, resume = false))
        assertEquals(setOf("chunk-000", "chunk-001"), sequentialStub.renderOutputDirs().toSet())

        val parallelStub = ScriptedRunner()
        val outcome =
            service(parallelStub, maxParallelChunks = 4)
                .renderVideo(request(narration, packageDir, resume = true))

        assertEquals(
            setOf("chunk-000-s0", "chunk-000-s60", "chunk-001-s120", "chunk-001-s180"),
            parallelStub.renderOutputDirs().toSet(),
            "split halves hold no PNGs yet and must render, not inherit the parent resume verdict",
        )
        assertEquals(240, outcome.assembled.size)
        assertEquals(0, outcome.qa.instrumentation?.cacheHits)
        assertEquals(4, outcome.qa.instrumentation?.cacheMisses)
        assertTrue(outcome.qa.gate, "${outcome.qa.items}")
    }

    @Test
    fun `stale Frames source in a split directory is rewritten before rendering`() {
        val narration = narration()
        val packageDir = temp.resolve("pkg-stale-split")
        for (dirName in listOf("chunk-000-s0", "chunk-000-s60", "chunk-001-s120", "chunk-001-s180")) {
            val dir = packageDir.resolve("frames").resolve(dirName)
            Files.createDirectories(dir)
            Files.writeString(dir.resolve("Frames.kt"), "sequenceOf(0)")
        }

        val stub = ScriptedRunner()
        val outcome =
            service(stub, maxParallelChunks = 4)
                .renderVideo(request(narration, packageDir, resume = false))

        assertEquals(240, outcome.assembled.size)
        val rewritten =
            Files.readString(
                packageDir.resolve("frames").resolve("chunk-000-s60").resolve("Frames.kt"),
            )
        assertTrue(rewritten.contains("sequenceOf(60, 61"), "split Frames.kt must describe its own range")
        assertTrue(outcome.qa.gate, "${outcome.qa.items}")
    }

    @Test
    fun `resume metadata must record exactly the PNG files present`() {
        val dir = temp.resolve("chunk-exact")
        Files.createDirectories(dir)
        val frames = "// generated frames"
        Files.write(dir.resolve("frame-000.png"), pngBytes(1080, 1920, byteArrayOf(1)))
        Files.write(dir.resolve("frame-001.png"), pngBytes(1080, 1920, byteArrayOf(2)))
        val factors =
            ResumeKeyFactors(
                framesSha256 = sha256Hex(frames.encodeToByteArray()),
                density = 4,
                size = "270x480",
                width = 1080,
                height = 1920,
                cardSourcesSha256 = "cards-v1",
                binarySha256 = "binary-v1",
                fontsSha256 = "fonts-v1",
            )
        val oneEntry = ChunkResumeStore.pngEntries(dir, listOf("frame-000.png"))
        ChunkResumeStore.write(
            dir,
            ChunkResumeMetadata(
                framesSha256 = factors.framesSha256,
                density = factors.density,
                size = factors.size,
                width = factors.width,
                height = factors.height,
                cardSourcesSha256 = factors.cardSourcesSha256,
                binarySha256 = factors.binarySha256,
                fontsSha256 = factors.fontsSha256,
                pngs = oneEntry + oneEntry,
            ),
        )

        assertFalse(
            ChunkResumeStore.isResumable(dir, frames, factors, frameCount = 2),
            "a duplicated entry must not vouch for an unrecorded PNG",
        )

        ChunkResumeStore.write(
            dir,
            ChunkResumeMetadata(
                framesSha256 = factors.framesSha256,
                density = factors.density,
                size = factors.size,
                width = factors.width,
                height = factors.height,
                cardSourcesSha256 = factors.cardSourcesSha256,
                binarySha256 = factors.binarySha256,
                fontsSha256 = factors.fontsSha256,
                pngs = ChunkResumeStore.pngEntries(dir, listOf("frame-000.png", "frame-001.png")),
            ),
        )
        assertTrue(
            ChunkResumeStore.isResumable(dir, frames, factors, frameCount = 2),
            "the exact recorded set with matching hashes stays resumable",
        )
    }
}
