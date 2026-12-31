package com.rotalex.videostudio.core.engine.platform

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Number 102 — character face: visemes/lip-sync, expression blendshapes,
 * blink and gaze, all as pure functions of time (deepens idea 65).
 *
 * The face is a set of named weights in [0,1] (blendshapes). Speech drives
 * mouth shapes from a phoneme timeline; emotion drives brows/cheeks/lids;
 * idle life (blink, saccades, breathing) is seeded so a render is
 * reproducible but never looks frozen. Layers compose by max/additive rules
 * declared per channel, then clamp.
 */

/** Mouth shape for a phoneme class, as blendshape weights. */
public data class Viseme(
    public val id: String,
    public val jawOpen: Double,
    public val lipRound: Double,
    public val lipWide: Double,
    public val lipPress: Double,
    public val teethShow: Double,
    public val tongueVisible: Double,
) {
    init {
        for (value in listOf(jawOpen, lipRound, lipWide, lipPress, teethShow, tongueVisible)) {
            platformRequire(value in 0.0..1.0, "viseme.range", "viseme '$id' weight out of 0..1")
        }
    }

    public fun lerpTo(
        other: Viseme,
        t: Double,
    ): Viseme =
        Viseme(
            id = if (t < 0.5) id else other.id,
            jawOpen = lerp(jawOpen, other.jawOpen, t),
            lipRound = lerp(lipRound, other.lipRound, t),
            lipWide = lerp(lipWide, other.lipWide, t),
            lipPress = lerp(lipPress, other.lipPress, t),
            teethShow = lerp(teethShow, other.teethShow, t),
            tongueVisible = lerp(tongueVisible, other.tongueVisible, t),
        )
}

/** One phoneme placed on the speech timeline. */
public data class PhonemeEvent(
    public val phoneme: String,
    public val startSeconds: Double,
    public val durationSeconds: Double,
) {
    init {
        platformRequire(startSeconds >= 0, "phoneme.start", "start must not be negative")
        platformRequire(durationSeconds > 0, "phoneme.duration", "duration must be positive")
    }

    public val endSeconds: Double get() = startSeconds + durationSeconds

    public fun contains(timeSeconds: Double): Boolean = timeSeconds in startSeconds..<endSeconds
}

/**
 * Lip-sync track: phoneme events sampled with coarticulation smoothing.
 * The mouth anticipates the next phoneme slightly and relaxes toward rest
 * during silence, which reads far better than hard shape switches.
 */
public class LipSyncTrack(
    events: List<PhonemeEvent>,
    public val anticipationSeconds: Double = 0.04,
    public val releaseSeconds: Double = 0.09,
) {
    public val events: List<PhonemeEvent> = events.sortedBy { it.startSeconds }

    init {
        platformRequire(anticipationSeconds >= 0 && releaseSeconds > 0, "lipsync.timing", "bad smoothing times")
        for ((a, b) in this.events.zipWithNext()) {
            platformRequire(b.startSeconds >= a.startSeconds, "lipsync.order", "events out of order")
        }
    }

    public val durationSeconds: Double get() = events.maxOfOrNull { it.endSeconds } ?: 0.0

    /** Viseme at [timeSeconds], smoothed across neighbouring events. */
    public fun sample(timeSeconds: Double): Viseme {
        if (events.isEmpty()) return Visemes.rest
        val current = events.firstOrNull { it.contains(timeSeconds) }
        val previous = events.lastOrNull { it.endSeconds <= timeSeconds }
        val next = events.firstOrNull { it.startSeconds > timeSeconds }
        if (current != null) {
            val currentViseme = Visemes.forPhoneme(current.phoneme)
            val intoEvent = timeSeconds - current.startSeconds
            if (previous != null && intoEvent < anticipationSeconds) {
                val previousViseme = Visemes.forPhoneme(previous.phoneme)
                return previousViseme.lerpTo(currentViseme, smootherStep(intoEvent / anticipationSeconds))
            }
            val untilEnd = current.endSeconds - timeSeconds
            if (next != null && untilEnd < anticipationSeconds) {
                val nextViseme = Visemes.forPhoneme(next.phoneme)
                return currentViseme.lerpTo(nextViseme, smootherStep(1.0 - untilEnd / anticipationSeconds) * 0.5)
            }
            return currentViseme
        }
        if (previous != null) {
            val sinceEnd = timeSeconds - previous.endSeconds
            if (sinceEnd < releaseSeconds) {
                val previousViseme = Visemes.forPhoneme(previous.phoneme)
                return previousViseme.lerpTo(Visemes.rest, smootherStep(sinceEnd / releaseSeconds))
            }
        }
        if (next != null) {
            val untilStart = next.startSeconds - timeSeconds
            if (untilStart < anticipationSeconds) {
                val nextViseme = Visemes.forPhoneme(next.phoneme)
                return Visemes.rest.lerpTo(nextViseme, smootherStep(1.0 - untilStart / anticipationSeconds) * 0.6)
            }
        }
        return Visemes.rest
    }

    /** Mouth openness envelope at [timeSeconds], for audio-reactive scaling. */
    public fun opennessAt(timeSeconds: Double): Double = sample(timeSeconds).jawOpen

    /** Events overlapping a window, for caption/viseme alignment checks. */
    public fun eventsIn(
        windowStart: Double,
        windowEnd: Double,
    ): List<PhonemeEvent> = events.filter { it.endSeconds > windowStart && it.startSeconds < windowEnd }
}

/**
 * Builds a rough phoneme timeline from text and word timings, for previews
 * before real forced alignment exists. Spanish-first grapheme mapping:
 * vowels dominate the visible mouth shape, which is what viewers read.
 */
public fun approximatePhonemes(words: List<Pair<String, TimeWindow>>): List<PhonemeEvent> {
    val events = ArrayList<PhonemeEvent>()
    for ((word, window) in words) {
        val letters = word.lowercase().filter { it.isLetter() }
        if (letters.isEmpty()) continue
        val startSeconds = window.startMs / 1000.0
        val durationSeconds = window.durationMs / 1000.0
        val perLetter = durationSeconds / letters.length
        letters.forEachIndexed { index, letter ->
            val phoneme = graphemeToPhoneme(letter, letters.getOrNull(index + 1))
            events.add(
                PhonemeEvent(
                    phoneme = phoneme,
                    startSeconds = startSeconds + index * perLetter,
                    durationSeconds = perLetter,
                ),
            )
        }
    }
    return events
}

private fun graphemeToPhoneme(
    letter: Char,
    next: Char?,
): String =
    when (letter) {
        'a', 'á' -> "a"
        'e', 'é' -> "e"
        'i', 'í', 'y' -> "i"
        'o', 'ó' -> "o"
        'u', 'ú', 'ü' -> "u"
        'p', 'b', 'v' -> "p"
        'm' -> "m"
        'f' -> "f"
        't', 'd' -> "t"
        'n', 'ñ' -> "n"
        'l' -> "l"
        'r' -> "r"
        's', 'z', 'c' -> if (letter == 'c' && (next == 'a' || next == 'o' || next == 'u')) "k" else "s"
        'k', 'q', 'g', 'j', 'x' -> "k"
        'h' -> "sil"
        'w' -> "u"
        else -> "sil"
    }

/** A named expression as blendshape weights. */
public data class Expression(
    public val id: String,
    public val weights: Map<String, Double>,
    public val valence: Double,
    public val arousal: Double,
) {
    init {
        PlatformIds.requireValid(id, "expression")
        platformRequire(weights.values.all { it in 0.0..1.0 }, "expression.range", "weights must be 0..1")
        platformRequire(valence in -1.0..1.0 && arousal in -1.0..1.0, "expression.pad", "valence/arousal must be -1..1")
    }

    public fun weight(channel: String): Double = weights[channel] ?: 0.0
}

/** Face state at one instant: blendshape weights plus gaze and blink. */
public data class FaceState(
    public val weights: Map<String, Double>,
    public val gaze: Vec2,
    public val blink: Double,
    public val viseme: Viseme,
) {
    public fun weight(channel: String): Double = clamp01(weights[channel] ?: 0.0)

    /** Eye openness after blink and lid weights, 0 closed .. 1 open. */
    public fun eyeOpenness(): Double = clamp01((1.0 - blink) * (1.0 - weight("lid-lower") * 0.7) + weight("eye-wide") * 0.2)
}

/** Deterministic blink schedule: seeded intervals, fixed blink profile. */
public class BlinkTrack(
    seed: Long,
    public val meanIntervalSeconds: Double = 3.8,
    public val blinkDurationSeconds: Double = 0.22,
) {
    private val random = SeededRandom.forStream(seed, "blink")
    private val blinkStarts: List<Double>

    init {
        platformRequire(meanIntervalSeconds > 0.5, "blink.interval", "mean interval too small")
        platformRequire(blinkDurationSeconds in 0.05..0.6, "blink.duration", "blink duration out of range")
        val starts = ArrayList<Double>()
        var cursor = random.nextDoubleIn(0.4, meanIntervalSeconds)
        while (cursor < HORIZON_SECONDS) {
            starts.add(cursor)
            val jitter = random.nextDoubleIn(0.45, 1.9)
            cursor += meanIntervalSeconds * jitter
            if (random.nextBoolean(0.12)) {
                starts.add(cursor)
                cursor += blinkDurationSeconds * 2.2
            }
        }
        blinkStarts = starts
    }

    /** Blink amount 0..1 at [timeSeconds] (1 = fully closed). */
    public fun blinkAt(timeSeconds: Double): Double {
        for (start in blinkStarts) {
            if (timeSeconds < start) break
            val elapsed = timeSeconds - start
            if (elapsed <= blinkDurationSeconds) {
                val phase = elapsed / blinkDurationSeconds
                return if (phase < 0.4) {
                    smootherStep(phase / 0.4)
                } else {
                    1.0 - smootherStep((phase - 0.4) / 0.6)
                }
            }
        }
        return 0.0
    }

    public fun blinkCountUntil(timeSeconds: Double): Int = blinkStarts.count { it <= timeSeconds }

    public fun nextBlinkAfter(timeSeconds: Double): Double? = blinkStarts.firstOrNull { it > timeSeconds }

    public companion object {
        public const val HORIZON_SECONDS: Double = 3600.0
    }
}

/** Gaze target over time: saccades between fixations, smooth pursuit option. */
public class GazeTrack(
    seed: Long,
    public val fixationSeconds: Double = 1.6,
    public val rangeX: Double = 0.55,
    public val rangeY: Double = 0.35,
) {
    private data class Fixation(
        val startSeconds: Double,
        val target: Vec2,
    )

    private val fixations: List<Fixation>

    init {
        platformRequire(fixationSeconds > 0.2, "gaze.fixation", "fixation too short")
        val random = SeededRandom.forStream(seed, "gaze")
        val list = ArrayList<Fixation>()
        var cursor = 0.0
        list.add(Fixation(0.0, Vec2.ZERO))
        while (cursor < BlinkTrack.HORIZON_SECONDS) {
            cursor += fixationSeconds * random.nextDoubleIn(0.5, 1.8)
            val target =
                if (random.nextBoolean(0.55)) {
                    Vec2(random.nextDoubleIn(-0.12, 0.12), random.nextDoubleIn(-0.08, 0.08))
                } else {
                    Vec2(random.nextDoubleIn(-rangeX, rangeX), random.nextDoubleIn(-rangeY, rangeY))
                }
            list.add(Fixation(cursor, target))
        }
        fixations = list
    }

    /** Gaze direction at [timeSeconds]; saccades take ~60ms with easing. */
    public fun gazeAt(timeSeconds: Double): Vec2 {
        val index = fixations.indexOfLast { it.startSeconds <= timeSeconds }
        if (index <= 0) return fixations.first().target
        val current = fixations[index]
        val previous = fixations[index - 1]
        val sinceStart = timeSeconds - current.startSeconds
        val saccadeSeconds = 0.06
        return if (sinceStart >= saccadeSeconds) {
            current.target
        } else {
            previous.target.lerpTo(current.target, smootherStep(sinceStart / saccadeSeconds))
        }
    }
}

/** Breathing/idle sway: sum of two incommensurate sines, seeded phase. */
public class IdleMotion(
    seed: Long,
    public val breathRateHz: Double = 0.22,
    public val swayAmplitude: Double = 0.012,
) {
    private val phaseA: Double
    private val phaseB: Double

    init {
        platformRequire(breathRateHz in 0.05..1.0, "idle.breath", "breath rate out of range")
        val random = SeededRandom.forStream(seed, "idle")
        phaseA = random.nextDouble() * 2 * PI
        phaseB = random.nextDouble() * 2 * PI
    }

    /** Vertical breath offset in meters at [timeSeconds]. */
    public fun breathOffsetAt(timeSeconds: Double): Double = sin(2 * PI * breathRateHz * timeSeconds + phaseA) * swayAmplitude

    /** Head sway in degrees at [timeSeconds]. */
    public fun headSwayDegreesAt(timeSeconds: Double): Double =
        sin(2 * PI * breathRateHz * 0.37 * timeSeconds + phaseB) * 1.6 +
            cos(2 * PI * breathRateHz * 1.13 * timeSeconds + phaseA) * 0.5

    /** Shoulder rise 0..1 following the breath cycle. */
    public fun shoulderRiseAt(timeSeconds: Double): Double = 0.5 + 0.5 * sin(2 * PI * breathRateHz * timeSeconds + phaseA)
}

/**
 * Composes a full face state from emotion expression, speech and idle life.
 * Mouth channels come from the viseme (speech wins), brow/cheek/lid from the
 * expression, and blink/gaze from their tracks.
 */
public fun composeFace(
    expression: Expression,
    expressionStrength: Double,
    viseme: Viseme,
    blink: Double,
    gaze: Vec2,
): FaceState {
    val strength = clamp01(expressionStrength)
    val weights = HashMap<String, Double>()
    for ((channel, weight) in expression.weights) {
        weights[channel] = clamp01(weight * strength)
    }
    weights["jaw-open"] = viseme.jawOpen
    weights["lip-round"] = viseme.lipRound
    weights["lip-wide"] = maxOf(viseme.lipWide, (weights["lip-wide"] ?: 0.0) * (1.0 - viseme.jawOpen))
    weights["lip-press"] = viseme.lipPress
    weights["teeth-show"] = maxOf(viseme.teethShow, weights["teeth-show"] ?: 0.0)
    weights["tongue-visible"] = viseme.tongueVisible
    return FaceState(weights, gaze, clamp01(blink), viseme)
}

/** Interpolates between two expressions (weights and PAD coordinates). */
public fun blendExpressions(
    a: Expression,
    b: Expression,
    t: Double,
): Expression {
    val channels = a.weights.keys + b.weights.keys
    val weights =
        channels
            .associateWith { channel -> lerp(a.weight(channel), b.weight(channel), t) }
            .filterValues { it > 0.001 }
    return Expression(
        id = if (t < 0.5) a.id else b.id,
        weights = weights,
        valence = lerp(a.valence, b.valence, t),
        arousal = lerp(a.arousal, b.arousal, t),
    )
}

/** Nearest catalog expression to a valence/arousal point. */
public fun expressionForMood(
    valence: Double,
    arousal: Double,
): Expression =
    Expressions.all.minByOrNull { expression ->
        val dv = expression.valence - clampDouble(valence, -1.0, 1.0)
        val da = expression.arousal - clampDouble(arousal, -1.0, 1.0)
        dv * dv + da * da
    } ?: Expressions.neutral

/** Viseme catalog and phoneme mapping (Spanish-first, IPA-ish ids). */
public object Visemes {
    public val rest: Viseme =
        Viseme(
            id = "rest",
            jawOpen = 0.02,
            lipRound = 0.0,
            lipWide = 0.05,
            lipPress = 0.15,
            teethShow = 0.0,
            tongueVisible = 0.0,
        )
    public val a: Viseme =
        Viseme(
            id = "a",
            jawOpen = 0.85,
            lipRound = 0.05,
            lipWide = 0.25,
            lipPress = 0.0,
            teethShow = 0.25,
            tongueVisible = 0.35,
        )
    public val e: Viseme =
        Viseme(
            id = "e",
            jawOpen = 0.45,
            lipRound = 0.0,
            lipWide = 0.65,
            lipPress = 0.0,
            teethShow = 0.55,
            tongueVisible = 0.2,
        )
    public val i: Viseme =
        Viseme(
            id = "i",
            jawOpen = 0.25,
            lipRound = 0.0,
            lipWide = 0.85,
            lipPress = 0.0,
            teethShow = 0.7,
            tongueVisible = 0.15,
        )
    public val o: Viseme =
        Viseme(
            id = "o",
            jawOpen = 0.6,
            lipRound = 0.8,
            lipWide = 0.05,
            lipPress = 0.0,
            teethShow = 0.1,
            tongueVisible = 0.1,
        )
    public val u: Viseme =
        Viseme(
            id = "u",
            jawOpen = 0.3,
            lipRound = 0.95,
            lipWide = 0.0,
            lipPress = 0.1,
            teethShow = 0.0,
            tongueVisible = 0.0,
        )
    public val p: Viseme =
        Viseme(
            id = "p",
            jawOpen = 0.05,
            lipRound = 0.1,
            lipWide = 0.1,
            lipPress = 0.95,
            teethShow = 0.0,
            tongueVisible = 0.0,
        )
    public val m: Viseme =
        Viseme(
            id = "m",
            jawOpen = 0.03,
            lipRound = 0.05,
            lipWide = 0.15,
            lipPress = 0.9,
            teethShow = 0.0,
            tongueVisible = 0.0,
        )
    public val f: Viseme =
        Viseme(
            id = "f",
            jawOpen = 0.18,
            lipRound = 0.0,
            lipWide = 0.4,
            lipPress = 0.35,
            teethShow = 0.8,
            tongueVisible = 0.0,
        )
    public val t: Viseme =
        Viseme(
            id = "t",
            jawOpen = 0.3,
            lipRound = 0.0,
            lipWide = 0.35,
            lipPress = 0.1,
            teethShow = 0.6,
            tongueVisible = 0.45,
        )
    public val n: Viseme =
        Viseme(
            id = "n",
            jawOpen = 0.22,
            lipRound = 0.0,
            lipWide = 0.3,
            lipPress = 0.2,
            teethShow = 0.4,
            tongueVisible = 0.4,
        )
    public val l: Viseme =
        Viseme(
            id = "l",
            jawOpen = 0.35,
            lipRound = 0.0,
            lipWide = 0.4,
            lipPress = 0.0,
            teethShow = 0.5,
            tongueVisible = 0.7,
        )
    public val r: Viseme =
        Viseme(
            id = "r",
            jawOpen = 0.4,
            lipRound = 0.25,
            lipWide = 0.3,
            lipPress = 0.0,
            teethShow = 0.45,
            tongueVisible = 0.55,
        )
    public val s: Viseme =
        Viseme(
            id = "s",
            jawOpen = 0.15,
            lipRound = 0.0,
            lipWide = 0.55,
            lipPress = 0.15,
            teethShow = 0.85,
            tongueVisible = 0.25,
        )
    public val k: Viseme =
        Viseme(
            id = "k",
            jawOpen = 0.5,
            lipRound = 0.1,
            lipWide = 0.25,
            lipPress = 0.0,
            teethShow = 0.3,
            tongueVisible = 0.1,
        )
    public val sil: Viseme =
        Viseme(
            id = "sil",
            jawOpen = 0.02,
            lipRound = 0.0,
            lipWide = 0.05,
            lipPress = 0.2,
            teethShow = 0.0,
            tongueVisible = 0.0,
        )

    public val all: List<Viseme> = listOf(rest, a, e, i, o, u, p, m, f, t, n, l, r, s, k, sil)

    private val phonemeToViseme: Map<String, Viseme> =
        mapOf(
            "a" to a,
            "e" to e,
            "i" to i,
            "o" to o,
            "u" to u,
            "p" to p,
            "b" to p,
            "m" to m,
            "f" to f,
            "v" to f,
            "t" to t,
            "d" to t,
            "n" to n,
            "l" to l,
            "r" to r,
            "s" to s,
            "z" to s,
            "k" to k,
            "g" to k,
            "sil" to sil,
            "" to sil,
        )

    /** Viseme for a phoneme id; unknown phonemes rest instead of crashing a render. */
    public fun forPhoneme(phoneme: String): Viseme = phonemeToViseme[phoneme.lowercase()] ?: rest

    public fun knownPhonemes(): Set<String> = phonemeToViseme.keys
}

/** Expression catalog placed in valence/arousal space. */
public object Expressions {
    public val neutral: Expression =
        Expression(
            id = "neutral",
            weights = mapOf(),
            valence = 0.0,
            arousal = 0.0,
        )
    public val happy: Expression =
        Expression(
            id = "happy",
            weights = mapOf("cheek-raise" to 0.7, "lip-wide" to 0.6, "brow-raise" to 0.2, "teeth-show" to 0.4),
            valence = 0.8,
            arousal = 0.4,
        )
    public val joyful: Expression =
        Expression(
            id = "joyful",
            weights = mapOf("cheek-raise" to 0.95, "lip-wide" to 0.85, "brow-raise" to 0.45, "teeth-show" to 0.75, "eye-wide" to 0.3),
            valence = 0.95,
            arousal = 0.85,
        )
    public val content: Expression =
        Expression(
            id = "content",
            weights = mapOf("cheek-raise" to 0.45, "lip-wide" to 0.35, "lid-lower" to 0.25),
            valence = 0.55,
            arousal = -0.35,
        )
    public val sad: Expression =
        Expression(
            id = "sad",
            weights = mapOf("brow-inner-raise" to 0.8, "lip-corner-down" to 0.7, "lid-lower" to 0.4),
            valence = -0.75,
            arousal = -0.45,
        )
    public val angry: Expression =
        Expression(
            id = "angry",
            weights = mapOf("brow-lower" to 0.9, "lip-press" to 0.6, "nose-wrinkle" to 0.55, "eye-wide" to 0.35),
            valence = -0.8,
            arousal = 0.8,
        )
    public val surprised: Expression =
        Expression(
            id = "surprised",
            weights = mapOf("brow-raise" to 0.95, "eye-wide" to 0.9, "jaw-open" to 0.45),
            valence = 0.15,
            arousal = 0.9,
        )
    public val fearful: Expression =
        Expression(
            id = "fearful",
            weights = mapOf("brow-inner-raise" to 0.75, "brow-raise" to 0.6, "eye-wide" to 0.85, "lip-wide" to 0.4),
            valence = -0.65,
            arousal = 0.85,
        )
    public val disgusted: Expression =
        Expression(
            id = "disgusted",
            weights = mapOf("nose-wrinkle" to 0.9, "lip-corner-down" to 0.5, "brow-lower" to 0.45),
            valence = -0.7,
            arousal = 0.35,
        )
    public val contempt: Expression =
        Expression(
            id = "contempt",
            weights = mapOf("lip-corner-down" to 0.35, "cheek-raise" to 0.3, "brow-lower" to 0.3),
            valence = -0.45,
            arousal = 0.1,
        )
    public val thinking: Expression =
        Expression(
            id = "thinking",
            weights = mapOf("brow-lower" to 0.4, "lip-press" to 0.35, "lid-lower" to 0.3),
            valence = 0.05,
            arousal = 0.15,
        )
    public val confused: Expression =
        Expression(
            id = "confused",
            weights = mapOf("brow-inner-raise" to 0.55, "brow-lower" to 0.35, "lip-corner-down" to 0.3),
            valence = -0.25,
            arousal = 0.4,
        )
    public val determined: Expression =
        Expression(
            id = "determined",
            weights = mapOf("brow-lower" to 0.55, "lip-press" to 0.5, "eye-wide" to 0.25),
            valence = 0.35,
            arousal = 0.55,
        )
    public val proud: Expression =
        Expression(
            id = "proud",
            weights = mapOf("cheek-raise" to 0.55, "lip-wide" to 0.45, "brow-raise" to 0.3),
            valence = 0.75,
            arousal = 0.3,
        )
    public val tired: Expression =
        Expression(
            id = "tired",
            weights = mapOf("lid-lower" to 0.85, "brow-inner-raise" to 0.3, "jaw-open" to 0.25),
            valence = -0.3,
            arousal = -0.8,
        )
    public val focused: Expression =
        Expression(
            id = "focused",
            weights = mapOf("brow-lower" to 0.45, "lid-lower" to 0.35, "lip-press" to 0.3),
            valence = 0.1,
            arousal = 0.35,
        )
    public val playful: Expression =
        Expression(
            id = "playful",
            weights = mapOf("cheek-raise" to 0.8, "lip-wide" to 0.7, "brow-raise" to 0.5, "teeth-show" to 0.6),
            valence = 0.85,
            arousal = 0.65,
        )
    public val embarrassed: Expression =
        Expression(
            id = "embarrassed",
            weights = mapOf("cheek-raise" to 0.4, "brow-inner-raise" to 0.45, "lip-wide" to 0.3, "lid-lower" to 0.35),
            valence = -0.2,
            arousal = 0.45,
        )
    public val skeptical: Expression =
        Expression(
            id = "skeptical",
            weights = mapOf("brow-lower" to 0.5, "lip-corner-down" to 0.4, "lid-lower" to 0.4),
            valence = -0.15,
            arousal = 0.2,
        )
    public val relieved: Expression =
        Expression(
            id = "relieved",
            weights = mapOf("brow-raise" to 0.35, "cheek-raise" to 0.4, "lid-lower" to 0.3, "lip-wide" to 0.3),
            valence = 0.6,
            arousal = -0.5,
        )

    public val all: List<Expression> =
        listOf(
            neutral,
            happy,
            joyful,
            content,
            sad,
            angry,
            surprised,
            fearful,
            disgusted,
            contempt,
            thinking,
            confused,
            determined,
            proud,
            tired,
            focused,
            playful,
            embarrassed,
            skeptical,
            relieved,
        )

    private val byId: Map<String, Expression> = all.associateBy { it.id }

    public fun find(id: String): Expression? = byId[id]

    public fun require(id: String): Expression = byId[id] ?: throw PlatformException("expression.unknown", "unknown expression '$id'")

    public fun channels(): Set<String> = all.flatMap { it.weights.keys }.toSet()
}
