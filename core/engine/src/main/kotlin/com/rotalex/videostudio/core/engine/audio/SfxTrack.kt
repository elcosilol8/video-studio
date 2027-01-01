package com.rotalex.videostudio.core.engine.audio

import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.engine.audio.dsp.SfxEvent
import com.rotalex.videostudio.core.engine.audio.dsp.SfxKind
import com.rotalex.videostudio.core.engine.audio.dsp.placeSfxEvents
import com.rotalex.videostudio.core.engine.audio.dsp.readWav
import com.rotalex.videostudio.core.engine.audio.dsp.writeWav
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.roundToInt

/** Semantic SFX placement result for one render. */
data class SfxTrackOutcome(
    val mixedWav: Path,
    val eventsPlaced: Int,
    val eventsDroppedByDensity: Int,
    val clippedSamples: Int,
)

/**
 * Short procedural SFX wired into the render pipeline
 * (decision 9A): deterministic blip/whoosh/tick-style effects
 * placed at semantic cue events of the frame plan — cue enter,
 * transition cards, emphasis cards — mixed sample-accurately
 * under the narration without changing its duration. The
 * collection is the existing [SfxKind] synth set; placement
 * policy caps density so effects never pile up.
 */
object SfxTrack {
    const val MAX_EVENTS_PER_SECOND: Int = 2
    private const val ENTER_GAIN_DB: Double = -18.0
    private const val TRANSITION_GAIN_DB: Double = -14.0
    private const val EMPHASIS_GAIN_DB: Double = -16.0

    /** Semantic events for [plan] at [sampleRate]; pure and deterministic. */
    fun eventsFor(
        plan: FramePlan,
        sampleRate: Int,
    ): List<SfxEvent> {
        val events = mutableListOf<SfxEvent>()
        var previousBeat: String? = null
        var previousCueStart = -1
        for (frame in plan.frames) {
            val cueStarts = frame.beatId != previousBeat || frame.cueStartFrame != previousCueStart
            if (cueStarts && frame.index > 0) {
                val atSample = (frame.index.toDouble() / plan.fps * sampleRate).roundToInt()
                val card = frame.onScreen.orEmpty()
                val (kind, gain) =
                    when {
                        card.startsWith("transition/") -> SfxKind.WHOOSH to TRANSITION_GAIN_DB
                        card.startsWith("emphasis/") -> SfxKind.POP to EMPHASIS_GAIN_DB
                        card.startsWith("host/") -> SfxKind.BLIP to ENTER_GAIN_DB
                        else -> SfxKind.CLICK to ENTER_GAIN_DB
                    }
                events +=
                    SfxEvent(
                        kind = kind,
                        atSample = atSample,
                        gainDb = gain,
                        seed = (frame.index + 1).toLong(),
                        tag = frame.beatId,
                    )
            }
            previousBeat = frame.beatId
            previousCueStart = frame.cueStartFrame
        }
        return events
    }

    /**
     * Mixes the plan's SFX under [narrationWav] into [outputWav]
     * (same sample rate, channel count and frame count).
     */
    fun mixIntoNarration(
        plan: FramePlan,
        narrationWav: Path,
        outputWav: Path,
    ): SfxTrackOutcome {
        val wav = readWav(narrationWav.toFile())
        require(wav.channels.isNotEmpty()) { "narration WAV has no channels: $narrationWav" }
        val left = wav.channels[0].copyOf()
        val right = (wav.channels.getOrNull(1) ?: wav.channels[0]).copyOf()
        val report =
            placeSfxEvents(
                left = left,
                right = right,
                events = eventsFor(plan, wav.sr),
                sr = wav.sr,
                maxPerSecond = MAX_EVENTS_PER_SECOND,
            )
        val channels = if (wav.channels.size >= 2) listOf(left, right) else listOf(left)
        Files.createDirectories(outputWav.toAbsolutePath().parent)
        writeWav(outputWav.toFile(), channels, wav.sr, wav.format)
        return SfxTrackOutcome(
            mixedWav = outputWav,
            eventsPlaced = report.placed,
            eventsDroppedByDensity = report.droppedByDensity,
            clippedSamples = report.clippedSamples,
        )
    }
}
