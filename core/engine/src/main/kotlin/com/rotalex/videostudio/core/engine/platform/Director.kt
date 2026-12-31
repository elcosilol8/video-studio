package com.rotalex.videostudio.core.engine.platform

import kotlin.math.abs

/**
 * Number 102 — director: shot planning, camera framing/movement, pacing
 * and continuity checks (deepens idea 76, director).
 *
 * Input is a script of beats (hook, problem, explanation, payoff...);
 * output is a shot list the renderer can execute deterministically: each
 * shot has a type, framing, camera move, duration and the character intent
 * that behavior/gesture layers consume. Rules encode short-form practice:
 * complete frame 0, visual change per idea, no shot overstaying.
 */

/** Narrative function of a script beat. */
public enum class BeatKind {
    HOOK,
    PROBLEM,
    AGITATION,
    EXPLANATION,
    EXAMPLE,
    EVIDENCE,
    TWIST,
    PAYOFF,
    CALL_TO_ACTION,
    TRANSITION,
    RECAP,
}

/** One script beat with timing and delivery hints. */
public data class ScriptBeat(
    public val id: String,
    public val kind: BeatKind,
    public val text: String,
    public val startSeconds: Double,
    public val durationSeconds: Double,
    public val energy: Double,
    public val hasVisualAsset: Boolean,
) {
    init {
        PlatformIds.requireValid(id, "beat")
        platformRequire(startSeconds >= 0, "beat.start", "start must not be negative")
        platformRequire(durationSeconds > 0, "beat.duration", "duration must be positive")
        platformRequire(energy in 0.0..1.0, "beat.energy", "energy must be 0..1")
    }

    public val endSeconds: Double get() = startSeconds + durationSeconds
    public val wordCount: Int get() = text.split(Regex("\\s+")).count { it.isNotBlank() }
    public val wordsPerSecond: Double get() = wordCount / durationSeconds
}

/** Shot scale from extreme close-up to extreme wide. */
public enum class ShotScale {
    EXTREME_CLOSE_UP,
    CLOSE_UP,
    MEDIUM_CLOSE_UP,
    MEDIUM,
    MEDIUM_WIDE,
    WIDE,
    EXTREME_WIDE,
}

/** Camera movement during a shot. */
public enum class CameraMove {
    STATIC,
    PUSH_IN,
    PULL_OUT,
    PAN_LEFT,
    PAN_RIGHT,
    TILT_UP,
    TILT_DOWN,
    TRACK_LEFT,
    TRACK_RIGHT,
    ORBIT,
    HANDHELD,
    WHIP_PAN,
    DOLLY_ZOOM,
    CRANE_UP,
}

/** Framing of the subject inside the 9:16 frame, normalized coordinates. */
public data class Framing(
    public val subjectCenterX: Double,
    public val subjectCenterY: Double,
    public val subjectHeightFraction: Double,
    public val headroomFraction: Double,
    public val lookRoomFraction: Double,
) {
    init {
        platformRequire(subjectCenterX in 0.0..1.0, "framing.x", "center x must be 0..1")
        platformRequire(subjectCenterY in 0.0..1.0, "framing.y", "center y must be 0..1")
        platformRequire(subjectHeightFraction in 0.05..1.2, "framing.height", "subject height out of range")
        platformRequire(headroomFraction in 0.0..0.6, "framing.headroom", "headroom out of range")
    }

    /** Distance from rule-of-thirds intersections; lower is more composed. */
    public fun thirdsError(): Double {
        val thirds = listOf(1.0 / 3, 2.0 / 3)
        val dx = thirds.minOf { abs(subjectCenterX - it) }
        val dy = thirds.minOf { abs(subjectCenterY - it) }
        return dx + dy
    }

    /** True when the subject intrudes into caption/action safe zones. */
    public fun violatesSafeZones(safe: SafeZones): Boolean {
        val top = subjectCenterY - subjectHeightFraction / 2
        val bottom = subjectCenterY + subjectHeightFraction / 2
        return top < safe.topFraction || bottom > 1.0 - safe.bottomFraction
    }
}

/** Platform safe zones as fractions of frame height/width. */
public data class SafeZones(
    public val topFraction: Double,
    public val bottomFraction: Double,
    public val rightFraction: Double,
    public val leftFraction: Double,
) {
    init {
        platformRequire(
            listOf(topFraction, bottomFraction, rightFraction, leftFraction).all {
                it in 0.0..0.5
            },
            "safe.range",
            "safe zone fractions must be 0..0.5",
        )
    }

    public companion object {
        /** Typical vertical short-form UI overlay margins. */
        public val SHORT_FORM: SafeZones = SafeZones(0.08, 0.22, 0.14, 0.04)
        public val NONE: SafeZones = SafeZones(0.0, 0.0, 0.0, 0.0)
    }
}

/** One planned shot. */
public data class Shot(
    public val id: String,
    public val beatId: String,
    public val shotTypeId: String,
    public val scale: ShotScale,
    public val move: CameraMove,
    public val framing: Framing,
    public val startSeconds: Double,
    public val durationSeconds: Double,
    public val characterIntent: String,
    public val transitionIn: String,
) {
    init {
        platformRequire(startSeconds >= 0 && durationSeconds > 0, "shot.time", "bad shot timing")
    }

    public val endSeconds: Double get() = startSeconds + durationSeconds

    public fun contains(timeSeconds: Double): Boolean = timeSeconds in startSeconds..<endSeconds
}

/** A complete shot list for one video. */
public data class ShotList(
    public val shots: List<Shot>,
    public val totalDurationSeconds: Double,
) {
    public fun shotAt(timeSeconds: Double): Shot? = shots.firstOrNull { it.contains(timeSeconds) }

    public fun averageShotSeconds(): Double = if (shots.isEmpty()) 0.0 else shots.sumOf { it.durationSeconds } / shots.size

    public fun cutsPerMinute(): Double = if (totalDurationSeconds <= 0) 0.0 else shots.size / (totalDurationSeconds / 60.0)

    public fun scaleHistogram(): Map<ShotScale, Int> = shots.groupingBy { it.scale }.eachCount()

    public fun moveHistogram(): Map<CameraMove, Int> = shots.groupingBy { it.move }.eachCount()
}

/** Director preferences that shape automatic shot planning. */
public data class DirectorStyle(
    public val maxShotSeconds: Double = 4.0,
    public val minShotSeconds: Double = 0.8,
    public val preferCharacterOnLeft: Boolean = true,
    public val energy: Double = 0.6,
    public val safeZones: SafeZones = SafeZones.SHORT_FORM,
) {
    init {
        platformRequire(maxShotSeconds >= minShotSeconds && minShotSeconds > 0, "director.shot_length", "bad shot length bounds")
        platformRequire(energy in 0.0..1.0, "director.energy", "energy must be 0..1")
    }
}

/**
 * Plans shots for [beats]: long beats split at [DirectorStyle.maxShotSeconds],
 * scale/move chosen from the beat kind and energy, framing keeps the
 * character on one side with content room on the other, and consecutive
 * shots never repeat the same scale+move pair.
 */
public fun planShots(
    beats: List<ScriptBeat>,
    style: DirectorStyle = DirectorStyle(),
): ShotList {
    platformRequire(beats.isNotEmpty(), "director.empty", "at least one beat is required")
    val sorted = beats.sortedBy { it.startSeconds }
    val shots = ArrayList<Shot>()
    var previousScale: ShotScale? = null
    var previousMove: CameraMove? = null
    var shotIndex = 0
    for (beat in sorted) {
        var remaining = beat.durationSeconds
        var cursor = beat.startSeconds
        var part = 0
        while (remaining > 0.001) {
            val duration = minOf(remaining, style.maxShotSeconds)
            val type = chooseShotType(beat, part, previousScale, previousMove, style)
            val framing = framingFor(type.scale, style, beat.hasVisualAsset)
            shots.add(
                Shot(
                    id = "shot-${shotIndex + 1}",
                    beatId = beat.id,
                    shotTypeId = type.id,
                    scale = type.scale,
                    move = type.move,
                    framing = framing,
                    startSeconds = cursor,
                    durationSeconds = duration,
                    characterIntent = intentFor(beat.kind),
                    transitionIn = if (shotIndex == 0) "none" else transitionFor(beat.kind, part),
                ),
            )
            previousScale = type.scale
            previousMove = type.move
            cursor += duration
            remaining -= duration
            part++
            shotIndex++
        }
    }
    val total = sorted.maxOf { it.endSeconds }
    return ShotList(shots, total)
}

private fun chooseShotType(
    beat: ScriptBeat,
    part: Int,
    previousScale: ShotScale?,
    previousMove: CameraMove?,
    style: DirectorStyle,
): ShotType {
    val preferred = ShotTypes.forBeat(beat.kind)
    val candidates = preferred.ifEmpty { ShotTypes.all }
    val scored =
        candidates.map { type ->
            var score = 0.0
            score -= abs(type.energy - beat.energy) * 2.0
            score -= abs(type.energy - style.energy)
            if (type.scale == previousScale) score -= 1.5
            if (type.move == previousMove) score -= 1.0
            if (part == 0 && beat.kind == BeatKind.HOOK && type.scale.ordinal > ShotScale.MEDIUM_CLOSE_UP.ordinal) score -= 2.0
            if (beat.hasVisualAsset && !type.showsContent) score -= 1.25
            if (!beat.hasVisualAsset && type.requiresAsset) score -= 10.0
            type to score
        }
    return scored.maxByOrNull { it.second }!!.first
}

private fun framingFor(
    scale: ShotScale,
    style: DirectorStyle,
    hasAsset: Boolean,
): Framing {
    val height =
        when (scale) {
            ShotScale.EXTREME_CLOSE_UP -> 0.55
            ShotScale.CLOSE_UP -> 0.62
            ShotScale.MEDIUM_CLOSE_UP -> 0.72
            ShotScale.MEDIUM -> 0.82
            ShotScale.MEDIUM_WIDE -> 0.9
            ShotScale.WIDE -> 0.95
            ShotScale.EXTREME_WIDE -> 0.6
        }
    val centerX =
        when {
            hasAsset && style.preferCharacterOnLeft -> 0.32
            hasAsset -> 0.68
            else -> 0.5
        }
    val centerY = clampDouble(0.5 - style.safeZones.bottomFraction / 3, 0.3, 0.55)
    return Framing(
        subjectCenterX = centerX,
        subjectCenterY = centerY,
        subjectHeightFraction = height,
        headroomFraction = 0.08,
        lookRoomFraction = if (hasAsset) 0.3 else 0.12,
    )
}

/** Character intent label per beat kind; behavior layer consumes these. */
public fun intentFor(kind: BeatKind): String =
    when (kind) {
        BeatKind.HOOK -> "grab-attention"
        BeatKind.PROBLEM -> "empathize"
        BeatKind.AGITATION -> "raise-stakes"
        BeatKind.EXPLANATION -> "explain"
        BeatKind.EXAMPLE -> "show-example"
        BeatKind.EVIDENCE -> "present-evidence"
        BeatKind.TWIST -> "surprise"
        BeatKind.PAYOFF -> "celebrate"
        BeatKind.CALL_TO_ACTION -> "invite-action"
        BeatKind.TRANSITION -> "bridge"
        BeatKind.RECAP -> "summarize"
    }

private fun transitionFor(
    kind: BeatKind,
    part: Int,
): String =
    when {
        part > 0 -> "cut"
        kind == BeatKind.TWIST -> "whip"
        kind == BeatKind.PAYOFF -> "push"
        kind == BeatKind.TRANSITION -> "dissolve"
        else -> "cut"
    }

/** Camera state at one instant inside a shot. */
public data class CameraState(
    public val zoom: Double,
    public val panX: Double,
    public val panY: Double,
    public val rotationDegrees: Double,
)

/**
 * Camera move as a pure function of shot-local progress. Push-in eases,
 * handheld is seeded noise (deterministic per shot), whip pan peaks mid-shot.
 */
public fun cameraStateAt(
    shot: Shot,
    timeSeconds: Double,
    seed: Long = 42L,
): CameraState {
    val progress = clamp01((timeSeconds - shot.startSeconds) / shot.durationSeconds)
    val eased = smootherStep(progress)
    return when (shot.move) {
        CameraMove.STATIC -> CameraState(1.0, 0.0, 0.0, 0.0)
        CameraMove.PUSH_IN -> CameraState(lerp(1.0, 1.18, eased), 0.0, 0.0, 0.0)
        CameraMove.PULL_OUT -> CameraState(lerp(1.18, 1.0, eased), 0.0, 0.0, 0.0)
        CameraMove.PAN_LEFT -> CameraState(1.05, lerp(0.04, -0.04, eased), 0.0, 0.0)
        CameraMove.PAN_RIGHT -> CameraState(1.05, lerp(-0.04, 0.04, eased), 0.0, 0.0)
        CameraMove.TILT_UP -> CameraState(1.05, 0.0, lerp(0.03, -0.03, eased), 0.0)
        CameraMove.TILT_DOWN -> CameraState(1.05, 0.0, lerp(-0.03, 0.03, eased), 0.0)
        CameraMove.TRACK_LEFT -> CameraState(1.08, lerp(0.06, -0.06, eased), 0.0, 0.0)
        CameraMove.TRACK_RIGHT -> CameraState(1.08, lerp(-0.06, 0.06, eased), 0.0, 0.0)
        CameraMove.ORBIT -> CameraState(1.06, kotlin.math.sin(progress * kotlin.math.PI) * 0.05, 0.0, lerp(-1.5, 1.5, eased))
        CameraMove.HANDHELD -> {
            val random = SeededRandom.forStream(seed, shot.id)
            val wobbleX = (random.nextDouble() - 0.5) * 0.006
            val wobbleY = (random.nextDouble() - 0.5) * 0.006
            CameraState(
                1.04,
                kotlin.math.sin(timeSeconds * 1.7) * 0.004 + wobbleX,
                kotlin.math.cos(timeSeconds * 2.3) * 0.004 + wobbleY,
                kotlin.math.sin(timeSeconds * 0.9) * 0.25,
            )
        }
        CameraMove.WHIP_PAN -> {
            val velocity = kotlin.math.sin(progress * kotlin.math.PI)
            CameraState(1.1, lerp(-0.25, 0.25, eased), 0.0, velocity * 2.0)
        }
        CameraMove.DOLLY_ZOOM -> CameraState(lerp(1.0, 1.35, eased), 0.0, 0.0, 0.0)
        CameraMove.CRANE_UP -> CameraState(lerp(1.12, 1.0, eased), 0.0, lerp(0.05, -0.02, eased), 0.0)
    }
}

/** Pacing analysis of a shot list against short-form norms. */
public data class PacingReport(
    public val averageShotSeconds: Double,
    public val cutsPerMinute: Double,
    public val longestShotSeconds: Double,
    public val firstShotSeconds: Double,
    public val warnings: List<String>,
    public val score: Int,
)

public fun analyzePacing(
    shotList: ShotList,
    beats: List<ScriptBeat>,
): PacingReport {
    val warnings = ArrayList<String>()
    var score = 100
    val longest = shotList.shots.maxOfOrNull { it.durationSeconds } ?: 0.0
    if (longest > 5.0) {
        warnings.add("longest shot ${longest}s exceeds 5s; viewers drop off")
        score -= 20
    }
    val first = shotList.shots.firstOrNull()
    if (first != null && first.durationSeconds > 3.0) {
        warnings.add("first shot lasts ${first.durationSeconds}s; hook needs a visual change sooner")
        score -= 15
    }
    val cuts = shotList.cutsPerMinute()
    if (shotList.totalDurationSeconds >= 20 && cuts < 8) {
        warnings.add("only ${cuts.toInt()} cuts/min; short-form pacing usually needs 8+")
        score -= 15
    }
    val scales = shotList.scaleHistogram()
    if (shotList.shots.size >= 6 && scales.size == 1) {
        warnings.add("every shot uses the same scale; vary framing per idea")
        score -= 15
    }
    val moves = shotList.moveHistogram()
    if (shotList.shots.size >= 6 && (moves[CameraMove.STATIC] ?: 0) == shotList.shots.size) {
        warnings.add("camera never moves; add push-ins on emphasis beats")
        score -= 10
    }
    for (beat in beats) {
        if (beat.wordsPerSecond > 3.2) {
            warnings.add("beat '${beat.id}' speaks at ${beat.wordsPerSecond} words/s; too fast to follow")
            score -= 5
        }
        if (beat.wordsPerSecond in 0.01..1.2 && beat.kind != BeatKind.TRANSITION) {
            warnings.add("beat '${beat.id}' is slow (${beat.wordsPerSecond} words/s); tighten or add visual change")
            score -= 5
        }
    }
    val hook = beats.firstOrNull { it.kind == BeatKind.HOOK }
    if (hook == null) {
        warnings.add("no HOOK beat; frame 0 must promise the payoff")
        score -= 20
    } else if (hook.startSeconds > 0.01) {
        warnings.add("hook does not start at 0s")
        score -= 10
    }
    if (beats.none { it.kind == BeatKind.CALL_TO_ACTION }) {
        warnings.add("no call to action beat")
        score -= 5
    }
    return PacingReport(
        averageShotSeconds = shotList.averageShotSeconds(),
        cutsPerMinute = cuts,
        longestShotSeconds = longest,
        firstShotSeconds = first?.durationSeconds ?: 0.0,
        warnings = warnings,
        score = score.coerceIn(0, 100),
    )
}

/** Continuity problems between consecutive shots. */
public fun continuityProblems(shotList: ShotList): List<String> {
    val problems = ArrayList<String>()
    for ((a, b) in shotList.shots.zipWithNext()) {
        if (a.scale == b.scale && a.move == b.move && a.beatId != b.beatId) {
            problems.add("shots ${a.id}->${b.id} repeat scale+move across beats; cut will feel invisible")
        }
        val jumpX = abs(a.framing.subjectCenterX - b.framing.subjectCenterX)
        if (jumpX > 0.45) {
            problems.add("shots ${a.id}->${b.id} subject jumps across frame ($jumpX); check eyeline/180 rule")
        }
        if (b.startSeconds < a.endSeconds - 0.001) {
            problems.add("shots ${a.id} and ${b.id} overlap in time")
        }
        if (b.startSeconds > a.endSeconds + 0.05) {
            problems.add("gap between shots ${a.id} and ${b.id}")
        }
    }
    for (shot in shotList.shots) {
        if (shot.framing.violatesSafeZones(SafeZones.SHORT_FORM)) {
            problems.add("shot ${shot.id} subject intrudes into platform safe zones")
        }
        if (shot.framing.headroomFraction > 0.25) {
            problems.add("shot ${shot.id} has excessive headroom")
        }
    }
    return problems
}

/** One reusable shot type in the director catalog. */
public data class ShotType(
    public val id: String,
    public val scale: ShotScale,
    public val move: CameraMove,
    public val energy: Double,
    public val suitableBeats: Set<BeatKind>,
    public val showsContent: Boolean,
    public val requiresAsset: Boolean,
    public val description: String,
)

/** Shot type catalog; the planner scores these against each beat. */
public object ShotTypes {
    public val all: List<ShotType> =
        listOf(
            ShotType(
                id = "hook-close-push",
                scale = ShotScale.CLOSE_UP,
                move = CameraMove.PUSH_IN,
                energy = 0.85,
                suitableBeats = setOf(BeatKind.HOOK, BeatKind.TWIST),
                showsContent = false,
                requiresAsset = false,
                description = "tight hook with push-in",
            ),
            ShotType(
                id = "hook-medium-static",
                scale = ShotScale.MEDIUM,
                move = CameraMove.STATIC,
                energy = 0.6,
                suitableBeats = setOf(BeatKind.HOOK),
                showsContent = false,
                requiresAsset = false,
                description = "direct-to-camera hook",
            ),
            ShotType(
                id = "problem-medium",
                scale = ShotScale.MEDIUM,
                move = CameraMove.STATIC,
                energy = 0.4,
                suitableBeats = setOf(BeatKind.PROBLEM, BeatKind.AGITATION),
                showsContent = false,
                requiresAsset = false,
                description = "empathy framing",
            ),
            ShotType(
                id = "problem-close-handheld",
                scale = ShotScale.CLOSE_UP,
                move = CameraMove.HANDHELD,
                energy = 0.55,
                suitableBeats = setOf(BeatKind.PROBLEM, BeatKind.AGITATION),
                showsContent = false,
                requiresAsset = false,
                description = "uneasy handheld problem",
            ),
            ShotType(
                id = "explain-medium-pan",
                scale = ShotScale.MEDIUM,
                move = CameraMove.PAN_RIGHT,
                energy = 0.5,
                suitableBeats = setOf(BeatKind.EXPLANATION),
                showsContent = true,
                requiresAsset = false,
                description = "pan toward content while explaining",
            ),
            ShotType(
                id = "explain-wide-content",
                scale = ShotScale.MEDIUM_WIDE,
                move = CameraMove.STATIC,
                energy = 0.45,
                suitableBeats = setOf(BeatKind.EXPLANATION, BeatKind.EXAMPLE),
                showsContent = true,
                requiresAsset = true,
                description = "character plus full content area",
            ),
            ShotType(
                id = "example-content-full",
                scale = ShotScale.WIDE,
                move = CameraMove.PUSH_IN,
                energy = 0.55,
                suitableBeats = setOf(BeatKind.EXAMPLE, BeatKind.EVIDENCE),
                showsContent = true,
                requiresAsset = true,
                description = "content fills frame, character small",
            ),
            ShotType(
                id = "evidence-close-asset",
                scale = ShotScale.MEDIUM_CLOSE_UP,
                move = CameraMove.PUSH_IN,
                energy = 0.6,
                suitableBeats = setOf(BeatKind.EVIDENCE),
                showsContent = true,
                requiresAsset = true,
                description = "push into the evidence asset",
            ),
            ShotType(
                id = "twist-whip",
                scale = ShotScale.MEDIUM_CLOSE_UP,
                move = CameraMove.WHIP_PAN,
                energy = 0.9,
                suitableBeats = setOf(BeatKind.TWIST),
                showsContent = false,
                requiresAsset = false,
                description = "whip pan into the twist",
            ),
            ShotType(
                id = "twist-dolly-zoom",
                scale = ShotScale.CLOSE_UP,
                move = CameraMove.DOLLY_ZOOM,
                energy = 0.85,
                suitableBeats = setOf(BeatKind.TWIST),
                showsContent = false,
                requiresAsset = false,
                description = "dolly zoom realization",
            ),
            ShotType(
                id = "payoff-wide-celebrate",
                scale = ShotScale.MEDIUM_WIDE,
                move = CameraMove.PULL_OUT,
                energy = 0.85,
                suitableBeats = setOf(BeatKind.PAYOFF),
                showsContent = true,
                requiresAsset = false,
                description = "pull out for celebration",
            ),
            ShotType(
                id = "payoff-close-smile",
                scale = ShotScale.CLOSE_UP,
                move = CameraMove.STATIC,
                energy = 0.65,
                suitableBeats = setOf(BeatKind.PAYOFF),
                showsContent = false,
                requiresAsset = false,
                description = "satisfied close-up",
            ),
            ShotType(
                id = "cta-medium-point",
                scale = ShotScale.MEDIUM,
                move = CameraMove.PUSH_IN,
                energy = 0.7,
                suitableBeats = setOf(BeatKind.CALL_TO_ACTION),
                showsContent = true,
                requiresAsset = false,
                description = "point at the action area",
            ),
            ShotType(
                id = "cta-close-direct",
                scale = ShotScale.MEDIUM_CLOSE_UP,
                move = CameraMove.STATIC,
                energy = 0.6,
                suitableBeats = setOf(BeatKind.CALL_TO_ACTION),
                showsContent = false,
                requiresAsset = false,
                description = "direct ask to camera",
            ),
            ShotType(
                id = "transition-crane",
                scale = ShotScale.WIDE,
                move = CameraMove.CRANE_UP,
                energy = 0.4,
                suitableBeats = setOf(BeatKind.TRANSITION, BeatKind.RECAP),
                showsContent = true,
                requiresAsset = false,
                description = "crane up between sections",
            ),
            ShotType(
                id = "recap-medium-track",
                scale = ShotScale.MEDIUM,
                move = CameraMove.TRACK_LEFT,
                energy = 0.5,
                suitableBeats = setOf(BeatKind.RECAP),
                showsContent = true,
                requiresAsset = false,
                description = "track across recap items",
            ),
            ShotType(
                id = "orbit-showcase",
                scale = ShotScale.MEDIUM_WIDE,
                move = CameraMove.ORBIT,
                energy = 0.65,
                suitableBeats = setOf(BeatKind.EXAMPLE, BeatKind.PAYOFF),
                showsContent = true,
                requiresAsset = true,
                description = "orbit around showcased result",
            ),
            ShotType(
                id = "tilt-reveal",
                scale = ShotScale.MEDIUM,
                move = CameraMove.TILT_UP,
                energy = 0.6,
                suitableBeats = setOf(BeatKind.EXAMPLE, BeatKind.TWIST),
                showsContent = true,
                requiresAsset = true,
                description = "tilt up to reveal",
            ),
            ShotType(
                id = "extreme-close-detail",
                scale = ShotScale.EXTREME_CLOSE_UP,
                move = CameraMove.STATIC,
                energy = 0.7,
                suitableBeats = setOf(BeatKind.EVIDENCE, BeatKind.EXAMPLE),
                showsContent = true,
                requiresAsset = true,
                description = "detail insert shot",
            ),
            ShotType(
                id = "establishing-wide",
                scale = ShotScale.EXTREME_WIDE,
                move = CameraMove.PULL_OUT,
                energy = 0.35,
                suitableBeats = setOf(BeatKind.HOOK, BeatKind.TRANSITION),
                showsContent = true,
                requiresAsset = false,
                description = "establishing context",
            ),
        )

    private val byId: Map<String, ShotType> = all.associateBy { it.id }

    public fun find(id: String): ShotType? = byId[id]

    public fun forBeat(kind: BeatKind): List<ShotType> = all.filter { kind in it.suitableBeats }

    public fun byScale(scale: ShotScale): List<ShotType> = all.filter { it.scale == scale }
}
