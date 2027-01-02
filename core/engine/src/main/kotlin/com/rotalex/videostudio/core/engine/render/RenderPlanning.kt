package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.FrameChunk
import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.domain.RenderBinaryIdentity
import com.rotalex.videostudio.core.domain.RenderInstrumentation
import com.rotalex.videostudio.core.domain.RenderStageTiming
import com.rotalex.videostudio.core.domain.Scene
import com.rotalex.videostudio.core.domain.SceneCue
import com.rotalex.videostudio.core.domain.Script
import com.rotalex.videostudio.core.engine.audio.sha256Hex
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.math.abs

/**
 * Complete resume-key factors per chunk (strict-engine Phase
 * 1): `Frames.kt` hash plus density/size geometry, card source
 * hash, fast-compose binary hash and declared font identity —
 * computed once per render and shared by every chunk.
 */
internal fun chunkFactors(
    files: Map<String, String>,
    chunks: List<FrameChunk>,
    context: ChunkRenderContext,
): Map<Int, ResumeKeyFactors> {
    val req = context.req
    val shared = context.sharedHashes
    val cardHash = shared.cardSourcesSha256
    val binaryHash = shared.binarySha256
    val fontsHash = shared.fontsSha256
    return chunks.associate { chunk ->
        val dirName = String.format(Locale.ROOT, "chunk-%03d", chunk.index)
        val generated = files[dirName + "/Frames.kt"]
        chunk.index to
            ResumeKeyFactors(
                framesSha256 = sha256Hex(generated.orEmpty().encodeToByteArray()),
                density = req.density,
                size = req.size,
                width = context.sizeWidth * req.density,
                height = context.sizeHeight * req.density,
                cardSourcesSha256 = cardHash,
                binarySha256 = binaryHash,
                fontsSha256 = fontsHash,
            )
    }
}

/**
 * Chunks reusable on resume: complete key factors match and
 * every recorded PNG still hashes correctly at the expected
 * dimensions. Legacy directories without metadata are never
 * reusable (weak identity: card/binary/font provenance and
 * PNG wholeness are unknowable). Checked
 * before sources are rewritten; the assembler revalidates.
 */
internal fun resumableChunks(
    files: Map<String, String>,
    chunks: List<FrameChunk>,
    framesDir: Path,
    resume: Boolean,
    factorsByChunk: Map<Int, ResumeKeyFactors>,
): Set<Int> {
    if (!resume) return emptySet()
    return chunks
        .filter { chunk ->
            val dirName = String.format(Locale.ROOT, "chunk-%03d", chunk.index)
            ChunkResumeStore.isResumable(
                dir = framesDir.resolve(dirName),
                generatedFrames = files["$dirName/Frames.kt"],
                factors = factorsByChunk.getValue(chunk.index),
                frameCount = chunk.frameCount,
            )
        }.map { it.index }
        .toSet()
}

internal fun buildInstrumentation(
    totalStart: Long,
    inputs: InstrumentationInputs,
    fastCompose: FastComposeRunner,
    encoder: FfmpegEncoder,
): RenderInstrumentation {
    val timings = inputs.timings
    val stages =
        listOf(
            RenderStageTiming("plan", timings.planMs),
            RenderStageTiming("generate", timings.generateMs),
            RenderStageTiming("fastCompose", timings.fastComposeMs),
            RenderStageTiming("assemble", timings.assembleMs),
            RenderStageTiming("ffmpeg", timings.ffmpegMs),
            RenderStageTiming("qa", timings.qaMs),
        )
    return RenderInstrumentation(
        totalMs = elapsedMs(totalStart),
        stages = stages,
        chunks = inputs.chunkTimings,
        binaries =
            listOf(
                binaryIdentity("fast-compose", fastCompose.resolveBinary()),
                binaryIdentity("ffmpeg", encoder.binaryPath()),
            ),
        cacheHits = inputs.chunkTimings.count { it.cacheHit },
        cacheMisses = inputs.chunkTimings.count { !it.cacheHit },
        narrationDurationS = inputs.narrationDurationS,
        plannedDurationS = inputs.plannedDurationS,
        audioDeltaS = abs(inputs.narrationDurationS - inputs.plannedDurationS),
    )
}

/**
 * Beats that plan to zero frames at the plan fps (duration
 * below one frame after rounding) are ERRORs naming the beat:
 * silently dropping their content is never acceptable
 * (fix-batch §4). Checked from the script, since a zero-frame
 * beat never appears in the planned scene validation reads.
 */
internal fun zeroFrameIssues(
    script: Script,
    fps: Int,
    framePlanner: FramePlanner,
): List<ValidationIssue> {
    val counts = framePlanner.plannedBeatFrameCounts(script)
    return script.beats.mapIndexedNotNull { index, beat ->
        if ((counts.getOrElse(index) { 0 }) <= 0) {
            ValidationIssue(
                beatId = beat.id,
                message =
                    "cue ${beat.id}: beat '${beat.id}' plans to zero frames " +
                        "at $fps fps (too short to render); lengthen the beat or remove it",
                severity = Severity.ERROR,
            )
        } else {
            null
        }
    }
}

internal fun parseSize(size: String): Pair<Int, Int> {
    val parts = size.split('x')
    val width = parts.getOrNull(0)?.toIntOrNull()
    val height = parts.getOrNull(1)?.toIntOrNull()
    require(parts.size == 2 && width != null && height != null && width > 0 && height > 0) {
        "Invalid render size: $size (expected <width>x<height>)"
    }
    return width!! to height!!
}

/**
 * Domain scene view of a plan for validation: consecutive frame
 * runs become cues with original bounds and typed params.
 */
internal fun FramePlan.toDomainScene(
    script: Script,
    themeAccount: String?,
): Scene {
    val cues = mutableListOf<SceneCue>()
    for (frame in frames) {
        val open = cues.lastOrNull()
        val sameCue =
            open != null &&
                open.beatId == frame.beatId &&
                open.startFrame == frame.cueStartFrame
        if (!sameCue) {
            val cueStart =
                if (frame.cueStartFrame >= 0) {
                    frame.cueStartFrame
                } else {
                    frame.index
                }
            val cueEnd =
                if (frame.cueEndFrame >= 0) {
                    frame.cueEndFrame
                } else {
                    frame.index
                }
            cues +=
                SceneCue(
                    beatId = frame.beatId,
                    onScreen = frame.onScreen,
                    onText = frame.onText,
                    stack = frame.stack,
                    startFrame = cueStart,
                    endFrame = cueEnd,
                    cardParams = frame.cardParams,
                    continuityKey = frame.continuityKey,
                )
        } else if (open != null) {
            val lastIndex = cues.lastIndex
            val extendedEnd = if (frame.cueEndFrame >= 0) frame.cueEndFrame else frame.index
            cues[lastIndex] = open.copy(endFrame = maxOf(open.endFrame, extendedEnd))
        }
    }
    return Scene(
        slug = slug,
        account = script.account,
        themeAccount = themeAccount ?: script.account,
        cues = cues,
        fps = fps,
    )
}

internal fun binaryIdentity(
    name: String,
    path: Path?,
): RenderBinaryIdentity =
    RenderBinaryIdentity(
        name = name,
        path = path?.toString() ?: "unresolved",
        sha256 =
            if (path != null && Files.isRegularFile(path)) {
                sha256Hex(Files.readAllBytes(path))
            } else {
                null
            },
    )
