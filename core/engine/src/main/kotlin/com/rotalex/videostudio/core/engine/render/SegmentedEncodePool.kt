package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.FfmpegResult
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** One GOP-aligned encode segment: frames [startFrame, startFrame+frameCount). */
data class EncodeSegment(
    val index: Int,
    val startFrame: Int,
    val frameCount: Int,
)

/**
 * Parallel segmented encoder (strict-engine Phase 4): the old
 * path encoded the whole video in one ffmpeg process after all
 * chunks rendered, leaving every other core idle during the
 * encode stage. This pool splits the assembled frames into
 * GOP-aligned segments (multiples of [GOP_FRAMES], matching the
 * encoder's `-g 60`), encodes them concurrently on a bounded
 * pool, then stream-copy concatenates them and muxes narration.
 *
 * Segment starts are keyframes by construction, so concat is a
 * copy, not a re-encode. Below [MIN_SEGMENTED_FRAMES] (or with
 * one worker) the caller keeps the single-pass encoder: segment
 * overhead is not free on short videos.
 */
class SegmentedEncodePool(
    private val encoder: FfmpegEncoder,
    private val workers: Int,
) {
    fun encode(
        framesDir: Path,
        narrationWav: Path,
        output: Path,
        totalFrames: Int,
    ): FfmpegResult {
        val segments = planSegments(totalFrames, workers)
        require(segments.size > 1) { "segmented encode needs more than one segment" }
        val segmentDir = output.resolveSibling(output.fileName.toString() + ".segments")
        Files.createDirectories(segmentDir)
        try {
            val segmentFiles = encodeSegments(framesDir, segments, segmentDir)
            return encoder.concatSegments(segmentFiles, narrationWav, output)
        } finally {
            deleteRecursively(segmentDir)
        }
    }

    private fun encodeSegments(
        framesDir: Path,
        segments: List<EncodeSegment>,
        segmentDir: Path,
    ): List<Path> {
        val pool = Executors.newFixedThreadPool(workers.coerceAtLeast(1))
        try {
            val futures =
                segments.map { segment ->
                    val file = segmentDir.resolve("segment-%03d.mp4".format(segment.index))
                    pool.submit(
                        Callable {
                            encoder.encodeSegment(
                                framesDir = framesDir,
                                startFrame = segment.startFrame,
                                frameCount = segment.frameCount,
                                output = file,
                            )
                            file
                        },
                    )
                }
            // get() in segment order: first failure surfaces
            // unwrapped, no partial output is ever concatenated.
            return futures.map { future ->
                try {
                    future.get()
                } catch (error: java.util.concurrent.ExecutionException) {
                    throw error.cause ?: error
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun deleteRecursively(dir: Path) {
        if (!Files.isDirectory(dir)) return
        runCatching {
            Files.walk(dir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    companion object {
        /** GOP size of the encoder (`-g 60`); segment boundaries align to it. */
        const val GOP_FRAMES: Int = 60

        /** Below this many frames single-pass encode wins; pool stays off. */
        const val MIN_SEGMENTED_FRAMES: Int = 900

        /**
         * Splits [totalFrames] into at most [workers] GOP-aligned
         * segments of near-equal length. The last segment takes
         * the remainder and need not be GOP-aligned.
         */
        fun planSegments(
            totalFrames: Int,
            workers: Int,
        ): List<EncodeSegment> {
            require(totalFrames > 0) { "totalFrames must be positive: $totalFrames" }
            val wanted = workers.coerceAtLeast(1)
            if (wanted == 1 || totalFrames < MIN_SEGMENTED_FRAMES) {
                return listOf(EncodeSegment(0, 0, totalFrames))
            }
            val rawPerSegment = totalFrames / wanted
            val aligned = (rawPerSegment / GOP_FRAMES).coerceAtLeast(1) * GOP_FRAMES
            val segments = mutableListOf<EncodeSegment>()
            var start = 0
            while (start < totalFrames) {
                val remaining = totalFrames - start
                val count =
                    if (segments.size == wanted - 1 || remaining <= aligned) {
                        remaining
                    } else {
                        aligned
                    }
                segments += EncodeSegment(segments.size, start, count)
                start += count
            }
            return segments
        }
    }
}
