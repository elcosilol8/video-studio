package com.rotalex.videostudio.core.engine.engine2.encode

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Audio mix planning: track gains, ducking under voice, loudness
 * normalization to the delivery target (-14 LUFS, -1 dBTP ceiling) and
 * fade placement. Planning is separate from DSP execution so the mix
 * decision is inspectable and reproducible.
 */

enum class TrackRole { VOICE, MUSIC, SFX, AMBIENCE }

data class AudioTrackPlan(
    val id: String,
    val role: TrackRole,
    val startMillis: Long,
    val durationMillis: Long,
    val sourceLufs: Double,
    val sourcePeakDb: Double,
    val gainDb: Double = 0.0,
) {
    init {
        require(startMillis >= 0 && durationMillis > 0)
    }

    val endMillis: Long get() = startMillis + durationMillis
    val effectiveLufs: Double get() = sourceLufs + gainDb
    val effectivePeakDb: Double get() = sourcePeakDb + gainDb

    fun overlaps(other: AudioTrackPlan): Boolean = startMillis < other.endMillis && other.startMillis < endMillis
}

data class DuckingRule(
    val duckDb: Double = -12.0,
    val attackMillis: Long = 80,
    val releaseMillis: Long = 300,
) {
    init {
        require(duckDb <= 0.0)
    }
}

data class GainEnvelopePoint(
    val atMillis: Long,
    val gainDb: Double,
)

object AudioPlanner {
    /**
     * Ducking envelope for a music track under voice activity regions:
     * gain drops by [DuckingRule.duckDb] while voice is present, with
     * attack/release ramps. Points are exact and minimal.
     */
    fun duckingEnvelope(
        music: AudioTrackPlan,
        voiceRegions: List<LongRange>,
        rule: DuckingRule = DuckingRule(),
    ): List<GainEnvelopePoint> {
        val relevant =
            voiceRegions
                .map { region ->
                    val start = max(region.first, music.startMillis)
                    val end = min(region.last, music.endMillis)
                    if (end > start) start..end else null
                }.filterNotNull()
                .sortedBy { it.first }
        if (relevant.isEmpty()) {
            return listOf(
                GainEnvelopePoint(music.startMillis, 0.0),
                GainEnvelopePoint(music.endMillis, 0.0),
            )
        }
        // Merge overlapping/adjacent voice regions (gap < release).
        val merged = mutableListOf<LongRange>()
        for (region in relevant) {
            val last = merged.lastOrNull()
            if (last != null && region.first - last.last <= rule.releaseMillis) {
                merged[merged.lastIndex] = last.first..max(last.last, region.last)
            } else {
                merged += region
            }
        }
        val points = mutableListOf<GainEnvelopePoint>()
        points += GainEnvelopePoint(music.startMillis, 0.0)
        for (region in merged) {
            val attackStart = max(music.startMillis, region.first - rule.attackMillis)
            if (attackStart > points.last().atMillis) {
                points += GainEnvelopePoint(attackStart, 0.0)
            }
            points += GainEnvelopePoint(region.first, rule.duckDb)
            points += GainEnvelopePoint(region.last, rule.duckDb)
            val releaseEnd = min(music.endMillis, region.last + rule.releaseMillis)
            points += GainEnvelopePoint(releaseEnd, 0.0)
        }
        if (points.last().atMillis < music.endMillis) {
            points += GainEnvelopePoint(music.endMillis, 0.0)
        }
        return points
    }

    /** Gain at a time from an envelope (linear in dB between points). */
    fun gainAt(
        envelope: List<GainEnvelopePoint>,
        atMillis: Long,
    ): Double {
        if (envelope.isEmpty()) return 0.0
        if (atMillis <= envelope.first().atMillis) return envelope.first().gainDb
        if (atMillis >= envelope.last().atMillis) return envelope.last().gainDb
        val segment = envelope.zipWithNext().first { (a, b) -> atMillis in a.atMillis..b.atMillis }
        val (a, b) = segment
        if (b.atMillis == a.atMillis) return b.gainDb
        val t = (atMillis - a.atMillis).toDouble() / (b.atMillis - a.atMillis)
        return a.gainDb + (b.gainDb - a.gainDb) * t
    }

    /**
     * Combined loudness of overlapping tracks (energy sum approximation)
     * and the master gain needed to hit target without clipping.
     */
    data class NormalizationPlan(
        val combinedLufs: Double,
        val masterGainDb: Double,
        val predictedPeakDb: Double,
        val limitedByPeak: Boolean,
    )

    fun normalization(
        tracks: List<AudioTrackPlan>,
        targetLufs: Double = -14.0,
        maxPeakDb: Double = -1.0,
    ): NormalizationPlan {
        if (tracks.isEmpty()) return NormalizationPlan(Double.NEGATIVE_INFINITY, 0.0, Double.NEGATIVE_INFINITY, false)
        // Energy sum weighted by duration share of the longest span.
        val spanStart = tracks.minOf { it.startMillis }
        val spanEnd = tracks.maxOf { it.endMillis }
        val span = max(1L, spanEnd - spanStart).toDouble()
        var energy = 0.0
        for (track in tracks) {
            val share = track.durationMillis / span
            energy += share * 10.0.pow(track.effectiveLufs / 10.0)
        }
        val combined = 10 * log10(energy)
        val wantedGain = targetLufs - combined
        val peak = tracks.maxOf { it.effectivePeakDb }
        val headroom = maxPeakDb - peak
        val masterGain = min(wantedGain, headroom)
        return NormalizationPlan(
            combinedLufs = combined,
            masterGainDb = masterGain,
            predictedPeakDb = peak + masterGain,
            limitedByPeak = masterGain < wantedGain - 0.01,
        )
    }

    /** Balance check: voice should sit clearly above music. */
    fun voiceMusicBalanceDb(tracks: List<AudioTrackPlan>): Double? {
        val voice = tracks.filter { it.role == TrackRole.VOICE }
        val music = tracks.filter { it.role == TrackRole.MUSIC }
        if (voice.isEmpty() || music.isEmpty()) return null
        val voiceLufs = voice.maxOf { it.effectiveLufs }
        val musicLufs = music.maxOf { it.effectiveLufs }
        return voiceLufs - musicLufs
    }

    fun validateMix(
        tracks: List<AudioTrackPlan>,
        totalDurationMillis: Long,
    ): List<String> {
        val problems = mutableListOf<String>()
        for (track in tracks) {
            if (track.endMillis > totalDurationMillis) {
                problems += "track ${track.id} ends at ${track.endMillis} beyond duration $totalDurationMillis"
            }
            if (track.effectivePeakDb > 0.0) {
                problems += "track ${track.id} peaks above 0 dBFS (${track.effectivePeakDb})"
            }
        }
        val balance = voiceMusicBalanceDb(tracks)
        if (balance != null && balance < 6.0) {
            problems += "voice only ${"%.1f".format(balance)} dB above music (want >= 6 dB or ducking)"
        }
        val normalization = normalization(tracks)
        if (abs(normalization.combinedLufs + normalization.masterGainDb - (-14.0)) > 1.0 &&
            normalization.limitedByPeak
        ) {
            problems += "mix cannot reach -14 LUFS without clipping; reduce peaks first"
        }
        return problems
    }
}
