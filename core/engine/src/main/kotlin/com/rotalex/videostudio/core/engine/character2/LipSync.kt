package com.rotalex.videostudio.core.engine.character2

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** One timed phoneme from a TTS/alignment source. Times in seconds. */
public data class PhonemeEvent(
    public val phoneme: String,
    public val startSeconds: Double,
    public val endSeconds: Double,
) {
    init {
        require(endSeconds >= startSeconds) { "phoneme end before start" }
        require(startSeconds.isFinite() && endSeconds.isFinite()) { "times must be finite" }
    }

    public val duration: Double get() = endSeconds - startSeconds
    public val center: Double get() = (startSeconds + endSeconds) / 2.0
}

/** One timed viseme target derived from phonemes. */
public data class VisemeEvent(
    public val viseme: Viseme,
    public val startSeconds: Double,
    public val endSeconds: Double,
    public val strength: Double = 1.0,
) {
    init {
        require(endSeconds >= startSeconds) { "viseme end before start" }
        require(strength in 0.0..1.5) { "strength out of range" }
    }

    public val duration: Double get() = endSeconds - startSeconds
    public val center: Double get() = (startSeconds + endSeconds) / 2.0
}

/**
 * Coarticulation model: each viseme target influences neighbouring time
 * with a dominance curve (raised cosine by default), so the mouth starts
 * moving toward the next shape before the current phoneme ends — the
 * single biggest quality factor in stylised lip-sync.
 */
public data class CoarticulationSettings(
    /** How far (seconds) influence extends beyond the event edges. */
    public val spreadSeconds: Double = 0.09,
    /** Extra anticipation for lip-closure shapes (BMP) which must land. */
    public val closureAnticipationSeconds: Double = 0.05,
    /** Minimum target hold so fast phonemes still read. */
    public val minimumHoldSeconds: Double = 0.03,
    /** Overall articulation strength multiplier. */
    public val strength: Double = 1.0,
    /** Rest shape weight floor during silence gaps. */
    public val restBias: Double = 0.15,
) {
    init {
        require(spreadSeconds >= 0.0) { "spread must be non-negative" }
        require(strength > 0.0) { "strength must be positive" }
    }
}

/**
 * Lip-sync timeline: viseme events evaluated as a pure function of time.
 * [weightsAt] blends overlapping dominance curves and normalises; silence
 * falls back to REST. Deterministic and seekable — frame N never depends
 * on frame N-1.
 */
public class LipSyncTimeline(
    events: List<VisemeEvent>,
    private val settings: CoarticulationSettings = CoarticulationSettings(),
) {
    public val events: List<VisemeEvent> = events.sortedBy { it.startSeconds }
    public val durationSeconds: Double
        get() = events.maxOfOrNull { it.endSeconds } ?: 0.0

    /** Blended viseme weights at [timeSeconds]. */
    public fun weightsAt(timeSeconds: Double): VisemeWeights {
        val accumulated = HashMap<Viseme, Double>()
        var totalInfluence = 0.0
        for (event in events) {
            val influence = dominance(event, timeSeconds)
            if (influence <= 0.0) continue
            val weighted = influence * event.strength * settings.strength
            accumulated[event.viseme] = (accumulated[event.viseme] ?: 0.0) + weighted
            totalInfluence += weighted
        }
        if (totalInfluence <= 1e-9) return VisemeWeights.REST_WEIGHTS
        // Rest bias fills gaps so the mouth relaxes instead of freezing.
        val restWeight = settings.restBias * max(0.0, 1.0 - totalInfluence)
        if (restWeight > 0.0) {
            accumulated[Viseme.REST] = (accumulated[Viseme.REST] ?: 0.0) + restWeight
        }
        return VisemeWeights(accumulated).normalized()
    }

    /** Mouth shape parameters at [timeSeconds]. */
    public fun mouthAt(timeSeconds: Double): MouthShape = MouthShape.fromWeights(weightsAt(timeSeconds))

    /**
     * Dominance of [event] at [time]: 1 inside the event (with minimum
     * hold), raised-cosine falloff across the spread window outside.
     */
    public fun dominance(
        event: VisemeEvent,
        timeSeconds: Double,
    ): Double {
        val anticipation =
            if (event.viseme == Viseme.BMP) {
                settings.closureAnticipationSeconds
            } else {
                0.0
            }
        val start = event.startSeconds - anticipation
        val end = max(event.endSeconds, start + settings.minimumHoldSeconds)
        if (timeSeconds in start..end) return 1.0
        val spread = settings.spreadSeconds + anticipation
        if (spread <= 0.0) return 0.0
        val distance = if (timeSeconds < start) start - timeSeconds else timeSeconds - end
        if (distance >= spread) return 0.0
        val phase = distance / spread
        return 0.5 * (1.0 + kotlin.math.cos(phase * Math.PI))
    }

    /** Events overlapping [startSeconds, endSeconds]. */
    public fun eventsInRange(
        startSeconds: Double,
        endSeconds: Double,
    ): List<VisemeEvent> = events.filter { it.endSeconds >= startSeconds && it.startSeconds <= endSeconds }

    /** Timeline shifted by [offsetSeconds] (audio start alignment). */
    public fun shifted(offsetSeconds: Double): LipSyncTimeline =
        LipSyncTimeline(
            events.map {
                it.copy(
                    startSeconds = it.startSeconds + offsetSeconds,
                    endSeconds = it.endSeconds + offsetSeconds,
                )
            },
            settings,
        )

    /** Timeline time-scaled (voice speed change). */
    public fun scaled(factor: Double): LipSyncTimeline {
        require(factor > 0.0) { "scale factor must be positive" }
        return LipSyncTimeline(
            events.map {
                it.copy(
                    startSeconds = it.startSeconds * factor,
                    endSeconds = it.endSeconds * factor,
                )
            },
            settings,
        )
    }
}

/** Builds lip-sync timelines from phoneme alignments or raw text. */
public object LipSyncBuilder {
    /** From ARPAbet phoneme events; unknown phonemes become REST. */
    public fun fromArpabet(
        phonemes: List<PhonemeEvent>,
        settings: CoarticulationSettings = CoarticulationSettings(),
    ): LipSyncTimeline {
        val events =
            phonemes.map { phoneme ->
                val viseme = PhonemeMap.fromArpabet(phoneme.phoneme) ?: Viseme.REST
                // Vowels articulate stronger; short consonants weaker.
                val strength =
                    when {
                        viseme == Viseme.BMP -> 1.2
                        PhonemeMap.isVowelArpabet(phoneme.phoneme) -> 1.0
                        phoneme.duration < 0.04 -> 0.7
                        else -> 0.9
                    }
                VisemeEvent(viseme, phoneme.startSeconds, phoneme.endSeconds, strength)
            }
        return LipSyncTimeline(mergeAdjacent(events), settings)
    }

    /** From IPA phoneme events. */
    public fun fromIpa(
        phonemes: List<PhonemeEvent>,
        settings: CoarticulationSettings = CoarticulationSettings(),
    ): LipSyncTimeline {
        val events =
            phonemes.map { phoneme ->
                VisemeEvent(
                    PhonemeMap.fromIpa(phoneme.phoneme) ?: Viseme.REST,
                    phoneme.startSeconds,
                    phoneme.endSeconds,
                )
            }
        return LipSyncTimeline(mergeAdjacent(events), settings)
    }

    /**
     * From Spanish text and a total duration: visemes are distributed by
     * estimated sound durations (vowels longer, closures short). A
     * fallback for when no alignment exists — clearly an estimate.
     */
    public fun fromSpanishText(
        text: String,
        durationSeconds: Double,
        settings: CoarticulationSettings = CoarticulationSettings(),
    ): LipSyncTimeline {
        require(durationSeconds > 0.0) { "duration must be positive" }
        val visemes = SpanishGraphemeMap.toVisemes(text)
        if (visemes.isEmpty()) return LipSyncTimeline(emptyList(), settings)

        fun weightOf(viseme: Viseme): Double =
            when (viseme) {
                Viseme.REST -> 1.6
                Viseme.AA, Viseme.AE, Viseme.EH, Viseme.EE, Viseme.OH, Viseme.OO -> 1.25
                Viseme.BMP -> 0.75
                else -> 0.9
            }
        val totalWeight = visemes.sumOf { weightOf(it) }
        val events = ArrayList<VisemeEvent>()
        var cursor = 0.0
        for (viseme in visemes) {
            val span = durationSeconds * weightOf(viseme) / totalWeight
            events.add(VisemeEvent(viseme, cursor, cursor + span))
            cursor += span
        }
        return LipSyncTimeline(mergeAdjacent(events), settings)
    }

    /** Merges consecutive events with the same viseme. */
    public fun mergeAdjacent(events: List<VisemeEvent>): List<VisemeEvent> {
        if (events.isEmpty()) return events
        val merged = ArrayList<VisemeEvent>()
        for (event in events.sortedBy { it.startSeconds }) {
            val last = merged.lastOrNull()
            if (last != null &&
                last.viseme == event.viseme &&
                event.startSeconds <= last.endSeconds + 0.02
            ) {
                merged[merged.size - 1] =
                    last.copy(
                        endSeconds = max(last.endSeconds, event.endSeconds),
                        strength = max(last.strength, event.strength),
                    )
            } else {
                merged.add(event)
            }
        }
        return merged
    }
}

/**
 * Audio-energy driven fallback: jaw opening from an amplitude envelope
 * when no phonemes exist (e.g. singing, crowd). Smoothed with attack /
 * release so the jaw does not chatter; still a pure function because the
 * envelope is precomputed per frame.
 */
public class AmplitudeLipSync(
    private val envelope: DoubleArray,
    private val frameRate: Double,
    private val sensitivity: Double = 1.0,
) {
    init {
        require(frameRate > 0.0) { "frame rate must be positive" }
        require(envelope.all { it.isFinite() && it >= 0.0 }) { "envelope must be finite" }
    }

    /** Smoothed jaw opening 0..1 at [timeSeconds]. */
    public fun jawOpenAt(timeSeconds: Double): Double {
        if (envelope.isEmpty()) return 0.0
        val frame = timeSeconds * frameRate
        // Attack/release smoothing over a short window, computed directly
        // (no state) by scanning backwards with exponential weights.
        var weighted = 0.0
        var weightSum = 0.0
        val windowFrames = (frameRate * 0.08).toInt().coerceAtLeast(1)
        val center = frame.toInt()
        for (offset in -windowFrames..windowFrames) {
            val index = center + offset
            if (index !in envelope.indices) continue
            val weight = exp(-abs(offset).toDouble() / (windowFrames * 0.5))
            weighted += envelope[index] * weight
            weightSum += weight
        }
        val smoothed = if (weightSum > 0) weighted / weightSum else 0.0
        return (smoothed * sensitivity).coerceIn(0.0, 1.0)
    }

    /** Mouth shape from amplitude only (generic open vowel). */
    public fun mouthAt(timeSeconds: Double): MouthShape {
        val jaw = jawOpenAt(timeSeconds)
        return MouthShape(
            jawOpen = jaw,
            lipRound = jaw * 0.25,
            lipWidth = 0.55 + jaw * 0.15,
            teethVisible = jaw * 0.4,
            tongueVisible = 0.0,
            lipPress = if (jaw < 0.03) 0.6 else 0.0,
        )
    }

    public companion object {
        /** RMS envelope of mono samples, one value per video frame. */
        public fun envelopeFromSamples(
            samples: FloatArray,
            sampleRate: Int,
            frameRate: Double,
        ): DoubleArray {
            require(sampleRate > 0 && frameRate > 0) { "rates must be positive" }
            val samplesPerFrame = (sampleRate / frameRate).toInt().coerceAtLeast(1)
            val frameCount = (samples.size + samplesPerFrame - 1) / samplesPerFrame
            return DoubleArray(frameCount) { frame ->
                val start = frame * samplesPerFrame
                val end = min(samples.size, start + samplesPerFrame)
                var sumSquares = 0.0
                for (i in start until end) sumSquares += samples[i] * samples[i]
                val rms = kotlin.math.sqrt(sumSquares / max(1, end - start))
                min(1.0, rms * 3.0)
            }
        }
    }
}

/**
 * Quality checks for a timeline against its audio: closures landing,
 * no impossible jaw speeds, coverage of speech regions.
 */
public object LipSyncQuality {
    /** Maximum jaw-open change per second sampled at [sampleRate] Hz. */
    public fun maxJawVelocity(
        timeline: LipSyncTimeline,
        sampleRate: Double = 120.0,
    ): Double {
        val duration = timeline.durationSeconds
        if (duration <= 0.0) return 0.0
        var previous = timeline.mouthAt(0.0).jawOpen
        var maxVelocity = 0.0
        var time = 1.0 / sampleRate
        while (time <= duration) {
            val jaw = timeline.mouthAt(time).jawOpen
            val velocity = abs(jaw - previous) * sampleRate
            if (velocity > maxVelocity) maxVelocity = velocity
            previous = jaw
            time += 1.0 / sampleRate
        }
        return maxVelocity
    }

    /** Fraction of BMP events where lip press exceeds [threshold]. */
    public fun closureHitRate(
        timeline: LipSyncTimeline,
        threshold: Double = 0.7,
    ): Double {
        val closures = timeline.events.filter { it.viseme == Viseme.BMP }
        if (closures.isEmpty()) return 1.0
        val hits =
            closures.count { event ->
                timeline.mouthAt(event.center).lipPress >= threshold
            }
        return hits.toDouble() / closures.size
    }
}
