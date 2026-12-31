package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.max
import kotlin.math.min

/**
 * Shot-list generation from a beat breakdown.
 *
 * Coverage rules (deterministic, documented, overridable per shot):
 * - Every scene opens with an establishing wide shot unless the scene is a
 *   continuation (CONTINUOUS/SAME) of the previous location.
 * - Dialogue beats get coverage by speaker count: one speaker -> medium
 *   close-up; two speakers -> two-shot then singles; three or more ->
 *   wide master plus singles for the longest lines.
 * - High-intensity beats (>= 8) tighten to close-up and add a push-in.
 * - Action-only beats alternate wide/medium-wide with tracking or pan.
 * - A reaction cutaway is inserted after reveals/reversals.
 * - Shot durations come from narration timing of the covered dialogue,
 *   clamped to [minShotSeconds, maxShotSeconds]; long lines split into
 *   multiple shots at caption-chunk boundaries.
 * - Lens choice follows shot size (wide = 24mm, medium = 35mm,
 *   close = 50mm, extreme close = 85mm) unless overridden.
 */

/** Options for [ShotListGenerator]. */
data class ShotListOptions(
    val profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    val minShotSeconds: Double = 1.2,
    val maxShotSeconds: Double = 8.0,
    val establishingShots: Boolean = true,
    val reactionCutaways: Boolean = true,
    val verticalFraming: Boolean = true,
    val defaultDirection: ScreenDirection = ScreenDirection.LEFT_TO_RIGHT,
) {
    init {
        require(minShotSeconds > 0) { "minShotSeconds must be > 0" }
        require(maxShotSeconds >= minShotSeconds) { "max < min shot seconds" }
    }
}

/** A generated shot list plus aggregate stats. */
data class ShotList(
    val shots: List<Shot>,
    val totalSeconds: Double,
) {
    fun shotsInScene(sceneNumber: Int): List<Shot> = shots.filter { it.sceneNumber == sceneNumber }

    fun shotById(id: String): Shot? = shots.firstOrNull { it.id == id }

    /** Count per shot size, widest first. */
    fun sizeHistogram(): List<Pair<ShotSize, Int>> =
        ShotSize.entries
            .map { size ->
                size to shots.count { it.size == size }
            }.filter { it.second > 0 }

    /** Count per movement, most used first. */
    fun movementHistogram(): List<Pair<CameraMovement, Int>> =
        shots
            .groupingBy { it.movement }
            .eachCount()
            .entries
            .map { it.key to it.value }
            .sortedWith(
                compareByDescending<Pair<CameraMovement, Int>> { it.second }
                    .thenBy { it.first.name },
            )

    /** Average shot length (ASL), the classic editing pace metric. */
    val averageShotLength: Double
        get() =
            if (shots.isEmpty()) {
                0.0
            } else {
                StoryboardMath.seconds3(totalSeconds / shots.size)
            }

    /** Cumulative start time per shot id. */
    fun startTimes(): Map<String, Double> {
        val result = LinkedHashMap<String, Double>()
        var cursor = 0.0
        for (shot in shots) {
            result[shot.id] = StoryboardMath.seconds3(cursor)
            cursor += shot.durationSeconds
        }
        return result
    }
}

object ShotListGenerator {
    /** Lens (mm) conventionally paired with a shot size. */
    fun lensFor(
        size: ShotSize,
        vertical: Boolean = true,
    ): Int =
        when (size) {
            ShotSize.EXTREME_WIDE -> 16
            ShotSize.WIDE -> 24
            ShotSize.FULL -> 28
            ShotSize.MEDIUM_WIDE -> 32
            ShotSize.MEDIUM -> 35
            ShotSize.MEDIUM_CLOSE_UP -> if (vertical) 40 else 50
            ShotSize.CLOSE_UP -> 50
            ShotSize.EXTREME_CLOSE_UP -> 85
            ShotSize.INSERT -> 60
            ShotSize.CUTAWAY -> 50
        }

    /** Angle suggestion by beat kind. */
    fun angleFor(
        kind: BeatKind,
        size: ShotSize,
    ): CameraAngle =
        when {
            size == ShotSize.EXTREME_WIDE || size == ShotSize.WIDE ->
                CameraAngle.HIGH
            kind == BeatKind.CLIMAX -> CameraAngle.LOW
            kind == BeatKind.EMOTIONAL -> CameraAngle.THREE_QUARTER
            kind == BeatKind.CONFLICT -> CameraAngle.DUTCH
            kind == BeatKind.REVEAL -> CameraAngle.OVER_SHOULDER
            else -> CameraAngle.EYE_LEVEL
        }

    /** Movement suggestion by beat kind and intensity. */
    fun movementFor(
        kind: BeatKind,
        intensity: Int,
        size: ShotSize,
    ): CameraMovement =
        when {
            kind == BeatKind.HOOK && size.isWide -> CameraMovement.PUSH_IN
            intensity >= 9 -> CameraMovement.PUSH_IN
            kind == BeatKind.TRANSITION_BEAT -> CameraMovement.PAN
            kind == BeatKind.ESCALATION -> CameraMovement.TRACK
            kind == BeatKind.CLIMAX -> CameraMovement.ORBIT
            kind == BeatKind.RESOLUTION -> CameraMovement.PULL_OUT
            kind == BeatKind.PAYOFF -> CameraMovement.PULL_OUT
            kind == BeatKind.CALL_TO_ACTION -> CameraMovement.STATIC
            size == ShotSize.INSERT -> CameraMovement.STATIC
            else -> CameraMovement.STATIC
        }

    /**
     * Generates shots for a whole script from its breakdown.
     * [script] supplies element text; [breakdown] supplies beats.
     */
    fun generate(
        script: Script,
        breakdown: ScriptBreakdown,
        options: ShotListOptions = ShotListOptions(),
    ): ShotList {
        val shots = mutableListOf<Shot>()
        var previousLocation: String? = null
        for (scene in script.scenes) {
            val sceneBreakdown =
                breakdown.scenes
                    .firstOrNull { it.sceneNumber == scene.number }
            val beats = sceneBreakdown?.beats ?: emptyList()
            val sceneShots =
                generateForScene(
                    scene = scene,
                    beats = beats,
                    options = options,
                    previousLocationKey = previousLocation,
                )
            shots.addAll(sceneShots)
            previousLocation = scene.heading.locationKey
        }
        return ShotList(
            shots = shots,
            totalSeconds =
                StoryboardMath.seconds3(
                    shots.sumOf { it.durationSeconds },
                ),
        )
    }

    /** Generates shots for one scene. */
    fun generateForScene(
        scene: Scene,
        beats: List<Beat>,
        options: ShotListOptions = ShotListOptions(),
        previousLocationKey: String? = null,
    ): List<Shot> {
        val shots = mutableListOf<Shot>()
        var index = 0

        fun nextId(): String {
            index++
            return StoryboardIds.shotId(scene.number, index)
        }

        fun addShot(
            beat: Beat?,
            size: ShotSize,
            subject: String,
            description: String,
            dialogue: String,
            duration: Double,
            characters: List<String>,
            movement: CameraMovement? = null,
            angle: CameraAngle? = null,
        ) {
            val kind = beat?.kind ?: BeatKind.SETUP
            shots.add(
                Shot(
                    id = nextId(),
                    sceneNumber = scene.number,
                    indexInScene = index,
                    beatId = beat?.id,
                    size = size,
                    angle = angle ?: angleFor(kind, size),
                    movement =
                        movement ?: movementFor(
                            kind,
                            beat?.intensity ?: 5,
                            size,
                        ),
                    lensMm = lensFor(size, options.verticalFraming),
                    durationSeconds =
                        StoryboardMath.seconds3(
                            StoryboardMath.clamp(
                                duration,
                                options.minShotSeconds,
                                options.maxShotSeconds,
                            ),
                        ),
                    subject = subject,
                    description = description,
                    dialogueText = dialogue,
                    characters = characters,
                    direction = options.defaultDirection,
                    locationKey = scene.heading.locationKey,
                ),
            )
        }

        val isContinuation =
            previousLocationKey == scene.heading.locationKey &&
                scene.heading.timeOfDay.inheritsPrevious
        if (options.establishingShots && !isContinuation) {
            addShot(
                beat = beats.firstOrNull(),
                size =
                    if (scene.heading.kind == SceneHeadingKind.EXT) {
                        ShotSize.EXTREME_WIDE
                    } else {
                        ShotSize.WIDE
                    },
                subject = scene.heading.location,
                description = "Establishing: " + scene.heading.render(),
                dialogue = "",
                duration = 2.0,
                characters = scene.speakingCharacters,
                movement = CameraMovement.PAN,
                angle = CameraAngle.HIGH,
            )
        }

        for (beat in beats) {
            val elements =
                scene.elements.subList(
                    beat.elementRange.first.coerceIn(0, max(0, scene.elements.size - 1)),
                    (beat.elementRange.last + 1).coerceIn(0, scene.elements.size),
                )
            val spoken = elements.filter { it.isSpoken }
            val actionText =
                elements
                    .filter { it.kind == ElementKind.ACTION }
                    .joinToString(" ") { it.text }

            if (spoken.isEmpty()) {
                // Visual beat: one or two shots by action length.
                val words = TextMetrics.wordCount(actionText)
                val duration =
                    max(
                        options.minShotSeconds,
                        min(options.maxShotSeconds, words * 0.12 + 1.0),
                    )
                addShot(
                    beat = beat,
                    size =
                        if (beat.intensity >= 7) {
                            ShotSize.MEDIUM_WIDE
                        } else {
                            ShotSize.WIDE
                        },
                    subject =
                        beat.characters.firstOrNull()
                            ?: scene.heading.location,
                    description = beat.summary,
                    dialogue = "",
                    duration = duration,
                    characters = beat.characters,
                )
                if (words > 60) {
                    addShot(
                        beat = beat,
                        size = ShotSize.INSERT,
                        subject = "detail",
                        description = "Insert detail: " + beat.summary,
                        dialogue = "",
                        duration = 1.6,
                        characters = beat.characters,
                        movement = CameraMovement.STATIC,
                    )
                }
            } else {
                val speakers = spoken.mapNotNull { it.character }.distinct()
                if (speakers.size >= 2) {
                    // Two-shot / master before singles.
                    addShot(
                        beat = beat,
                        size =
                            if (speakers.size >= 3) {
                                ShotSize.WIDE
                            } else {
                                ShotSize.MEDIUM_WIDE
                            },
                        subject = speakers.joinToString(" + "),
                        description = "Master two-shot: " + beat.summary,
                        dialogue = "",
                        duration = 1.8,
                        characters = speakers,
                        movement = CameraMovement.STATIC,
                    )
                }
                for (element in spoken) {
                    val chunks =
                        splitDialogueForShots(
                            element.text,
                            options,
                        )
                    for ((chunkIndex, chunk) in chunks.withIndex()) {
                        val seconds =
                            NarrationTiming
                                .estimate(
                                    chunk,
                                    options.profile,
                                ).totalSeconds
                        val size =
                            dialogueShotSize(
                                beat = beat,
                                speakerCount = speakers.size,
                                chunkIndex = chunkIndex,
                                chunkCount = chunks.size,
                            )
                        addShot(
                            beat = beat,
                            size = size,
                            subject = element.character ?: "NARRATOR",
                            description = beat.summary,
                            dialogue = chunk,
                            duration = seconds,
                            characters = listOfNotNull(element.character),
                            angle =
                                if (speakers.size >= 2 &&
                                    chunkIndex == 0
                                ) {
                                    CameraAngle.OVER_SHOULDER
                                } else {
                                    null
                                },
                        )
                    }
                }
            }

            if (options.reactionCutaways &&
                (
                    beat.kind == BeatKind.REVEAL ||
                        beat.kind == BeatKind.REVERSAL
                ) &&
                beat.characters.isNotEmpty()
            ) {
                addShot(
                    beat = beat,
                    size = ShotSize.CUTAWAY,
                    subject = beat.characters.first(),
                    description = "Reaction cutaway after " + beat.kind.label,
                    dialogue = "",
                    duration = 1.4,
                    characters = listOf(beat.characters.first()),
                    movement = CameraMovement.STATIC,
                    angle = CameraAngle.THREE_QUARTER,
                )
            }
        }

        if (shots.isEmpty()) {
            addShot(
                beat = null,
                size = ShotSize.WIDE,
                subject = scene.heading.location,
                description = scene.heading.render(),
                dialogue = "",
                duration = 2.0,
                characters = emptyList(),
            )
        }
        return shots
    }

    /** Shot size for a dialogue chunk given beat pressure and coverage. */
    fun dialogueShotSize(
        beat: Beat,
        speakerCount: Int,
        chunkIndex: Int,
        chunkCount: Int,
    ): ShotSize =
        when {
            beat.intensity >= 9 -> ShotSize.CLOSE_UP
            beat.kind == BeatKind.HOOK && chunkIndex == 0 -> ShotSize.CLOSE_UP
            beat.kind == BeatKind.EMOTIONAL -> ShotSize.CLOSE_UP
            beat.kind == BeatKind.CALL_TO_ACTION -> ShotSize.MEDIUM_CLOSE_UP
            speakerCount >= 3 -> ShotSize.MEDIUM
            chunkCount >= 3 && chunkIndex == chunkCount - 1 ->
                ShotSize.CLOSE_UP
            else -> ShotSize.MEDIUM_CLOSE_UP
        }

    /**
     * Splits a dialogue line into shot-sized chunks: caption chunks merged
     * until each chunk's estimated duration approaches maxShotSeconds.
     */
    fun splitDialogueForShots(
        text: String,
        options: ShotListOptions = ShotListOptions(),
    ): List<String> {
        val whole = NarrationTiming.estimate(text, options.profile)
        if (whole.totalSeconds <= options.maxShotSeconds) {
            return listOf(text.trim()).filter { it.isNotEmpty() }
        }
        val captionChunks =
            NarrationTiming.captionChunks(
                text,
                maxWords = 9,
                maxChars = 60,
            )
        val result = mutableListOf<String>()
        var current = StringBuilder()
        for (chunk in captionChunks) {
            val candidate =
                if (current.isEmpty()) {
                    chunk
                } else {
                    current.toString() + " " + chunk
                }
            val seconds =
                NarrationTiming
                    .estimate(
                        candidate,
                        options.profile,
                    ).totalSeconds
            if (seconds > options.maxShotSeconds && current.isNotEmpty()) {
                result.add(current.toString())
                current = StringBuilder(chunk)
            } else {
                current = StringBuilder(candidate)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result.ifEmpty { listOf(text.trim()) }
    }

    /**
     * Rebalances shot durations so the list totals [targetSeconds],
     * scaling proportionally but never below [minSeconds] per shot.
     * Returns the adjusted list; when the minimum already exceeds the
     * target, durations stay at the minimum (declared via total).
     */
    fun fitToTarget(
        shotList: ShotList,
        targetSeconds: Double,
        minSeconds: Double = 0.8,
    ): ShotList {
        require(targetSeconds > 0) { "targetSeconds must be > 0" }
        if (shotList.shots.isEmpty()) return shotList
        val minTotal = minSeconds * shotList.shots.size
        if (targetSeconds <= minTotal) {
            val shots =
                shotList.shots.map {
                    it.copy(durationSeconds = StoryboardMath.seconds3(minSeconds))
                }
            return ShotList(shots, StoryboardMath.seconds3(minTotal))
        }
        // Water-filling: scale the flexible part above the minimum.
        val flexible =
            shotList.shots.sumOf {
                max(0.0, it.durationSeconds - minSeconds)
            }
        val budget = targetSeconds - minTotal
        val factor = if (flexible > 0) budget / flexible else 0.0
        val shots =
            shotList.shots.map { shot ->
                val extra = max(0.0, shot.durationSeconds - minSeconds) * factor
                shot.copy(
                    durationSeconds = StoryboardMath.seconds3(minSeconds + extra),
                )
            }
        return ShotList(
            shots,
            StoryboardMath.seconds3(shots.sumOf { it.durationSeconds }),
        )
    }

    /** Coverage findings: missing establishing, jump-cut risk, monotony. */
    fun coverageFindings(
        script: Script,
        shotList: ShotList,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (scene in script.scenes) {
            val shots = shotList.shotsInScene(scene.number)
            if (shots.isEmpty()) {
                findings.add(
                    Finding(
                        "scene-without-shots",
                        Severity.ERROR,
                        "Scene ${scene.number} has no shots",
                        scene.number,
                    ),
                )
                continue
            }
            if (shots.none { it.size.isWide } && shots.size >= 3) {
                findings.add(
                    Finding(
                        "no-wide-coverage",
                        Severity.WARNING,
                        "Scene ${scene.number} has no wide shot; geography " +
                            "may be unclear",
                        scene.number,
                    ),
                )
            }
            if (shots.size >= 4 &&
                shots.all { it.size == shots.first().size }
            ) {
                findings.add(
                    Finding(
                        "monotonous-coverage",
                        Severity.INFO,
                        "Scene ${scene.number} uses only " +
                            "${shots.first().size.label} shots",
                        scene.number,
                    ),
                )
            }
            for (i in 1 until shots.size) {
                val prev = shots[i - 1]
                val curr = shots[i]
                val sameSubject =
                    prev.subject == curr.subject &&
                        prev.subject.isNotEmpty()
                val sameSize = prev.size == curr.size
                val sameAngle = prev.angle == curr.angle
                if (sameSubject &&
                    sameSize &&
                    sameAngle &&
                    prev.dialogueText.isNotEmpty() &&
                    curr.dialogueText.isNotEmpty()
                ) {
                    findings.add(
                        Finding(
                            "jump-cut-risk",
                            Severity.WARNING,
                            "Shots ${prev.id} and ${curr.id} share subject, " +
                                "size and angle; cut may jump",
                            scene.number,
                            -1,
                            curr.id,
                        ),
                    )
                }
            }
            val dialogueWords = scene.dialogueWordCount
            val coveredWords = shots.sumOf { it.dialogueWordCount }
            if (dialogueWords > 0 && coveredWords < dialogueWords * 0.9) {
                findings.add(
                    Finding(
                        "dialogue-not-covered",
                        Severity.WARNING,
                        "Scene ${scene.number}: shots cover $coveredWords " +
                            "of $dialogueWords dialogue words",
                        scene.number,
                    ),
                )
            }
        }
        val asl = shotList.averageShotLength
        if (shotList.shots.size >= 8 && asl > 9.0) {
            findings.add(
                Finding(
                    "slow-cutting",
                    Severity.INFO,
                    "Average shot length is ${asl}s; short-form usually " +
                        "cuts faster",
                    0,
                ),
            )
        }
        if (shotList.shots.size >= 8 && asl < 1.0) {
            findings.add(
                Finding(
                    "frantic-cutting",
                    Severity.INFO,
                    "Average shot length is ${asl}s; comprehension may suffer",
                    0,
                ),
            )
        }
        return findings
    }

    /** Renumbers shots per scene after manual edits, preserving order. */
    fun renumber(shots: List<Shot>): List<Shot> {
        val counters = mutableMapOf<Int, Int>()
        return shots.map { shot ->
            val next = (counters[shot.sceneNumber] ?: 0) + 1
            counters[shot.sceneNumber] = next
            shot.copy(
                indexInScene = next,
                id = StoryboardIds.shotId(shot.sceneNumber, next),
            )
        }
    }

    /** Total setup effort of the list in shot order. */
    fun totalSetupCost(shots: List<Shot>): Double {
        var total = 0.0
        var prevLens: Int? = null
        var prevLocation: String? = null
        for (shot in shots) {
            total += shot.setupCost(prevLens)
            if (prevLocation != null && shot.locationKey != prevLocation) {
                total += 2.5 // company move between locations
            }
            prevLens = shot.lensMm
            prevLocation = shot.locationKey
        }
        return StoryboardMath.roundTo(total, 3)
    }
}
