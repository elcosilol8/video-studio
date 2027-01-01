package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.AssembledFrame
import com.rotalex.videostudio.core.domain.FfmpegResult
import com.rotalex.videostudio.core.engine.audio.sha256Hex
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** One encoded segment recorded in the segment CAS. */
@Serializable
data class SegmentManifest(
    val key: String,
    val startFrame: Int,
    val frameCount: Int,
    val draft: Boolean,
    val bytes: Long,
    val sha256: String,
)

/** Segment encode outcome: final result plus reuse accounting. */
data class SegmentEncodeOutcome(
    val result: FfmpegResult,
    val segmentsTotal: Int,
    val segmentsReused: Int,
    val segmentsEncoded: Int,
)

/**
 * Encoded-segment CAS (idea 54, draft rung of idea 72).
 *
 * The timeline is cut on the GOP grid ([CanonicalPartition]);
 * each segment's identity hashes the assembled frame hashes in
 * its range plus every encode factor, so an unchanged segment
 * is reused byte-identically and only edited ranges re-encode.
 * The final file is a stream-copy concatenation with the
 * narration muxed in. Segment files live under
 * `<cacheRoot>/segments/`; deleting them only costs re-encode.
 */
class SegmentEncodeService(
    private val encoder: FfmpegEncoder,
    private val cacheRoot: Path,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun encode(request: SegmentEncodeRequest): SegmentEncodeOutcome {
        val framesDir = request.framesDir
        val assembled = request.assembled
        val narrationWav = request.narrationWav
        val output = request.output
        val identity = request.identity
        val draft = request.draft
        require(assembled.isNotEmpty()) { "segment encode needs assembled frames" }
        val ordered = assembled.sortedBy { it.frame }
        val segmentsDir = cacheRoot.resolve(SEGMENTS_DIR)
        Files.createDirectories(segmentsDir)
        val ranges = segmentRanges(ordered.size)
        var reused = 0
        val files =
            ranges.map { (start, count) ->
                val key = segmentKey(ordered, start, count, identity, draft)
                val file = segmentsDir.resolve("$key.mp4")
                if (verified(file, key, start, count, draft)) {
                    reused++
                } else {
                    val staging = segmentsDir.resolve("$key.tmp.mp4")
                    encoder.encodeSegment(framesDir, start, count, staging, draft)
                    moveAtomic(staging, file)
                    writeManifest(file, key, start, count, draft)
                }
                file
            }
        val result = encoder.concatSegments(files, narrationWav, output)
        return SegmentEncodeOutcome(
            result = result,
            segmentsTotal = ranges.size,
            segmentsReused = reused,
            segmentsEncoded = ranges.size - reused,
        )
    }

    /** GOP-grid ranges covering [totalFrames]; the last segment may be short. */
    fun segmentRanges(totalFrames: Int): List<Pair<Int, Int>> {
        val ranges = mutableListOf<Pair<Int, Int>>()
        var start = 0
        while (start < totalFrames) {
            val count = minOf(CanonicalPartition.GOP_FRAMES, totalFrames - start)
            ranges += start to count
            start += count
        }
        return ranges
    }

    fun segmentKey(
        ordered: List<AssembledFrame>,
        startFrame: Int,
        frameCount: Int,
        identity: String,
        draft: Boolean,
    ): String {
        val frameHashes =
            ordered
                .filter { it.frame in startFrame until startFrame + frameCount }
                .joinToString("\n") { "${it.frame}=${it.sha256}" }
        val material =
            listOf(
                "segment-v1",
                "identity=$identity",
                "start=$startFrame",
                "frames=$frameCount",
                "gop=${CanonicalPartition.GOP_FRAMES}",
                "draft=$draft",
                frameHashes,
            ).joinToString("\n")
        return sha256Hex(material.encodeToByteArray())
    }

    private fun verified(
        file: Path,
        key: String,
        startFrame: Int,
        frameCount: Int,
        draft: Boolean,
    ): Boolean {
        val manifest = loadManifest(file) ?: return false
        val bytes = Files.readAllBytes(file)
        val identityMatches =
            manifest.key == key && manifest.startFrame == startFrame && manifest.frameCount == frameCount
        val contentMatches =
            manifest.draft == draft &&
                manifest.bytes == bytes.size.toLong() &&
                manifest.sha256 == sha256Hex(bytes)
        return identityMatches && contentMatches
    }

    private fun loadManifest(file: Path): SegmentManifest? {
        val manifestFile = manifestPath(file)
        val present = Files.isRegularFile(file) && Files.isRegularFile(manifestFile)
        return if (present) {
            runCatching {
                json.decodeFromString<SegmentManifest>(Files.readString(manifestFile))
            }.getOrNull()
        } else {
            null
        }
    }

    private fun writeManifest(
        file: Path,
        key: String,
        startFrame: Int,
        frameCount: Int,
        draft: Boolean,
    ) {
        val bytes = Files.readAllBytes(file)
        val manifest =
            SegmentManifest(
                key = key,
                startFrame = startFrame,
                frameCount = frameCount,
                draft = draft,
                bytes = bytes.size.toLong(),
                sha256 = sha256Hex(bytes),
            )
        Files.writeString(manifestPath(file), json.encodeToString(manifest) + "\n")
    }

    private fun manifestPath(file: Path): Path {
        val name = file.fileName.toString().removeSuffix(".mp4") + ".json"
        return file.resolveSibling(name)
    }

    private fun moveAtomic(
        source: Path,
        dest: Path,
    ) {
        runCatching {
            Files.move(source, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.getOrElse {
            Files.move(source, dest, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val SEGMENTS_DIR: String = "segments"
    }
}

/** Segment encode inputs. */
data class SegmentEncodeRequest(
    val framesDir: Path,
    val assembled: List<AssembledFrame>,
    val narrationWav: Path,
    val output: Path,
    val identity: String,
    val draft: Boolean = false,
)
