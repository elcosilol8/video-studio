package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.FfmpegResult
import com.rotalex.videostudio.core.engine.audio.BinaryLocator
import com.rotalex.videostudio.core.engine.audio.CommandRunner
import com.rotalex.videostudio.core.engine.audio.ProcessCommandRunner
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Single-pass ffmpeg encoder (PLAN §13.7): `%05d.png` frames plus the
 * narration WAV become one H.264/AAC MP4 (`yuv420p` mandatory, 48 kHz
 * AAC). A dry run returns the exact command without executing it.
 *
 * No `-shortest` (strict-engine Phase 1): a narration/video duration
 * mismatch must surface as an explicit pre-render or QA error, never
 * as silent truncation of either stream.
 */
class FfmpegEncoder(
    binary: Path? = locateDefaultBinary(),
    runner: CommandRunner? = null,
    timeoutSeconds: Long = 1800,
    private val crf: Int = 18,
    private val preset: String = "medium",
) {
    private val resolvedBinary: Path? = binary
    private val commandRunner: CommandRunner = runner ?: ProcessCommandRunner(timeoutSeconds)

    /** Resolved encoder binary for render instrumentation; null when unresolved. */
    fun binaryPath(): Path? = resolvedBinary

    fun encode(
        framesDir: Path,
        narrationWav: Path,
        output: Path,
        dryRun: Boolean = false,
    ): FfmpegResult {
        require(Files.isDirectory(framesDir)) { "Frames directory not found: $framesDir" }
        require(Files.isRegularFile(narrationWav)) { "Narration file not found: $narrationWav" }
        val command =
            listOf(
                (resolvedBinary ?: Path.of("ffmpeg")).toString(),
                "-y",
                "-framerate",
                "30",
                "-i",
                framesDir.resolve("%05d.png").toString(),
                "-i",
                narrationWav.toString(),
                "-c:v",
                "libx264",
                "-preset",
                preset,
                "-crf",
                crf.toString(),
                "-pix_fmt",
                "yuv420p",
                "-g",
                "60",
                "-c:a",
                "aac",
                "-b:a",
                "192k",
                "-ar",
                "48000",
                "-movflags",
                "+faststart",
                output.toString(),
            )
        if (dryRun) {
            return FfmpegResult(command = command, output = output.toString(), executed = false)
        }
        resolvedBinary
            ?: throw IllegalStateException("ffmpeg binary not found on PATH or FFMPEG_BIN")
        val outcome = commandRunner.run(command)
        if (outcome.exitCode != 0) {
            val detail = outcome.stderr.ifBlank { outcome.stdout }.trim()
            throw IllegalStateException(
                "ffmpeg encode failed (exit ${outcome.exitCode}): ${detail.take(200)}",
            )
        }
        if (!Files.isRegularFile(output)) {
            throw IllegalStateException(
                "ffmpeg encoder reported success but output is missing: $output",
            )
        }
        return FfmpegResult(command = command, output = output.toString(), executed = true)
    }

    /**
     * Encodes one GOP-aligned segment (idea 54) from assembled
     * frames [startFrame]..[startFrame]+[frameCount]-1 as a
     * video-only MP4 starting with a keyframe (`-g 60`,
     * `-keyint_min 60`, scene-cut keyframes off), so segments
     * concatenate by stream copy. [draft] is the idea-72 draft
     * rung: half scale, higher CRF, faster preset, own identity.
     */
    fun encodeSegment(
        framesDir: Path,
        startFrame: Int,
        frameCount: Int,
        output: Path,
        draft: Boolean = false,
    ): FfmpegResult {
        require(frameCount > 0) { "segment needs at least one frame" }
        val command =
            buildList {
                add((resolvedBinary ?: Path.of("ffmpeg")).toString())
                add("-y")
                add("-framerate")
                add(FPS.toString())
                add("-start_number")
                add(startFrame.toString())
                add("-i")
                add(framesDir.resolve("%05d.png").toString())
                add("-frames:v")
                add(frameCount.toString())
                add("-an")
                if (draft) {
                    add("-vf")
                    add("scale=iw/2:ih/2")
                }
                add("-c:v")
                add("libx264")
                add("-preset")
                add(if (draft) "veryfast" else preset)
                add("-crf")
                add((if (draft) DRAFT_CRF else crf).toString())
                add("-pix_fmt")
                add("yuv420p")
                add("-g")
                add(GOP_FRAMES.toString())
                add("-keyint_min")
                add(GOP_FRAMES.toString())
                add("-sc_threshold")
                add("0")
                add("-movflags")
                add("+faststart")
                add(output.toString())
            }
        return runChecked(command, output, "ffmpeg segment encode")
    }

    /**
     * Stream-copy concatenation of segment MP4s plus narration
     * mux (idea 54): no video re-encode, AAC audio at 48 kHz,
     * no `-shortest`.
     */
    fun concatSegments(
        segmentFiles: List<Path>,
        narrationWav: Path,
        output: Path,
    ): FfmpegResult {
        require(segmentFiles.isNotEmpty()) { "concat needs at least one segment" }
        val listFile = output.resolveSibling(output.fileName.toString() + ".concat.txt")
        val listBody =
            segmentFiles.joinToString("\n") { file ->
                "file '" + file.toAbsolutePath().toString().replace("'", "'\\''") + "'"
            } + "\n"
        Files.writeString(listFile, listBody)
        val command =
            listOf(
                (resolvedBinary ?: Path.of("ffmpeg")).toString(),
                "-y",
                "-f",
                "concat",
                "-safe",
                "0",
                "-i",
                listFile.toString(),
                "-i",
                narrationWav.toString(),
                "-map",
                "0:v:0",
                "-map",
                "1:a:0",
                "-c:v",
                "copy",
                "-c:a",
                "aac",
                "-b:a",
                "192k",
                "-ar",
                "48000",
                "-movflags",
                "+faststart",
                output.toString(),
            )
        try {
            return runChecked(command, output, "ffmpeg segment concat")
        } finally {
            Files.deleteIfExists(listFile)
        }
    }

    /**
     * Rawvideo pipe encode (idea 57): PNG frames are decoded in
     * process and streamed as rgb24 to ffmpeg stdin, skipping
     * the PNG re-read/decode inside ffmpeg. Returns wall time
     * spent decoding+piping so callers can measure the PNG
     * fraction against the encode total (the idea-57 gate).
     */
    fun encodeRawPipe(request: RawPipeRequest): RawPipeResult {
        val binary = resolvedBinary
        check(binary != null) { "ffmpeg binary not found on PATH or FFMPEG_BIN" }
        val command = rawPipeCommand(binary, request)
        val startNs = System.nanoTime()
        val process =
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
        val drain =
            Thread {
                process.inputStream.readBytes()
            }.apply {
                isDaemon = true
                start()
            }
        process.outputStream.use { stdin -> writeRawFrames(stdin, request) }
        val exit = process.waitFor()
        drain.join()
        check(exit == 0 && Files.isRegularFile(request.output)) {
            "ffmpeg rawvideo pipe encode failed (exit $exit)"
        }
        return RawPipeResult(
            result = FfmpegResult(command = command, output = request.output.toString(), executed = true),
            pipeMs = (System.nanoTime() - startNs) / NANOS_PER_MS,
        )
    }

    private fun rawPipeCommand(
        binary: Path,
        request: RawPipeRequest,
    ): List<String> =
        listOf(
            binary.toString(),
            "-y",
            "-f",
            "rawvideo",
            "-pix_fmt",
            "rgb24",
            "-s",
            request.width.toString() + "x" + request.height.toString(),
            "-r",
            FPS.toString(),
            "-i",
            "-",
            "-i",
            request.narrationWav.toString(),
            "-map",
            "0:v:0",
            "-map",
            "1:a:0",
            "-c:v",
            "libx264",
            "-preset",
            preset,
            "-crf",
            crf.toString(),
            "-pix_fmt",
            "yuv420p",
            "-g",
            GOP_FRAMES.toString(),
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            "-ar",
            "48000",
            "-movflags",
            "+faststart",
            request.output.toString(),
        )

    private fun writeRawFrames(
        stdin: java.io.OutputStream,
        request: RawPipeRequest,
    ) {
        val row = ByteArray(request.width * RGB_BYTES)
        for (frame in 0 until request.frameCount) {
            val file =
                request.framesDir.resolve(
                    String.format(java.util.Locale.ROOT, "%05d.png", frame),
                )
            val image = ImageIO.read(file.toFile()) ?: error("unreadable PNG frame: $file")
            require(image.width == request.width && image.height == request.height) {
                "frame $frame is ${image.width}x${image.height}, " +
                    "expected ${request.width}x${request.height}"
            }
            for (y in 0 until request.height) {
                var offset = 0
                for (x in 0 until request.width) {
                    val rgb = image.getRGB(x, y)
                    row[offset++] = (rgb shr RED_SHIFT).toByte()
                    row[offset++] = (rgb shr GREEN_SHIFT).toByte()
                    row[offset++] = rgb.toByte()
                }
                stdin.write(row)
            }
        }
    }

    private fun runChecked(
        command: List<String>,
        output: Path,
        label: String,
    ): FfmpegResult {
        check(resolvedBinary != null) { "ffmpeg binary not found on PATH or FFMPEG_BIN" }
        Files.createDirectories(output.toAbsolutePath().parent)
        val outcome = commandRunner.run(command)
        if (outcome.exitCode != 0) {
            val detail = outcome.stderr.ifBlank { outcome.stdout }.trim()
            error("$label failed (exit ${outcome.exitCode}): ${detail.take(ERROR_DETAIL_CHARS)}")
        }
        check(Files.isRegularFile(output)) { "$label reported success but output is missing: $output" }
        return FfmpegResult(command = command, output = output.toString(), executed = true)
    }

    private companion object {
        const val FPS: Int = 30
        const val GOP_FRAMES: Int = 60
        const val DRAFT_CRF: Int = 28
        const val ERROR_DETAIL_CHARS: Int = 200
        const val RGB_BYTES: Int = 3
        const val RED_SHIFT: Int = 16
        const val GREEN_SHIFT: Int = 8
        const val NANOS_PER_MS: Long = 1_000_000L

        fun locateDefaultBinary(): Path? =
            BinaryLocator.locate(
                "ffmpeg",
                configuredPath =
                    System
                        .getenv("FFMPEG_BIN")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { Path.of(it) },
            )
    }
}

/** Rawvideo pipe outcome: the encode result plus decode+pipe wall time. */
data class RawPipeResult(
    val result: FfmpegResult,
    val pipeMs: Long,
)

/** Rawvideo pipe inputs. */
data class RawPipeRequest(
    val framesDir: Path,
    val frameCount: Int,
    val width: Int,
    val height: Int,
    val narrationWav: Path,
    val output: Path,
)
