package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.max
import kotlin.math.min

/**
 * Beat / scene breakdown: turns parsed scenes into planned story units,
 * classifies narrative function with transparent keyword/structure rules
 * (no ML, fully deterministic and explainable), and computes pacing
 * metrics (act structure, intensity curve, dialogue/action balance).
 *
 * Classification is a heuristic aid for planning, not ground truth: every
 * beat keeps its source element range so a human can override the kind.
 */

/** Options for beat segmentation. */
data class BreakdownOptions(
    /** Split a scene into a new beat after this many spoken words. */
    val maxDialogueWordsPerBeat: Int = 55,
    /** Split after this many action words without dialogue. */
    val maxActionWordsPerBeat: Int = 70,
    /** A speaker change always starts a new beat when true. */
    val splitOnSpeakerChange: Boolean = true,
    val profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
) {
    init {
        require(maxDialogueWordsPerBeat >= 5) { "maxDialogueWordsPerBeat < 5" }
        require(maxActionWordsPerBeat >= 5) { "maxActionWordsPerBeat < 5" }
    }
}

/** Breakdown of one scene into beats. */
data class SceneBreakdown(
    val sceneNumber: Int,
    val beats: List<Beat>,
    val estimatedSeconds: Double,
    val dialogueRatio: Double,
)

/** Whole-script breakdown with act assignment. */
data class ScriptBreakdown(
    val scenes: List<SceneBreakdown>,
    val totalBeats: Int,
    val totalSeconds: Double,
    val actBoundaries: ActBoundaries,
) {
    fun allBeats(): List<Beat> = scenes.flatMap { it.beats }

    fun beatsOfKind(kind: BeatKind): List<Beat> = allBeats().filter { it.kind == kind }

    /** Intensity curve in beat order (for pacing charts). */
    fun intensityCurve(): List<Int> = allBeats().map { it.intensity }
}

/**
 * Act structure by cumulative time: act 1 ends near 25%, act 2 near 75%
 * (classic three-act proportions), snapped to scene boundaries.
 * Scene numbers are the last scene of each act; 0 when there are no scenes.
 */
data class ActBoundaries(
    val act1EndScene: Int,
    val act2EndScene: Int,
    val act3EndScene: Int,
) {
    fun actOf(sceneNumber: Int): Int =
        when {
            sceneNumber <= act1EndScene -> 1
            sceneNumber <= act2EndScene -> 2
            else -> 3
        }
}

object BeatBreakdown {
    // Keyword cues, Spanish + English, matched on normalized lowercase text.
    // Order matters: more specific kinds are tested first.
    private val cues: List<Pair<BeatKind, List<String>>> =
        listOf(
            BeatKind.CALL_TO_ACTION to
                listOf(
                    "suscríbete",
                    "suscribete",
                    "subscribe",
                    "comenta",
                    "comment below",
                    "guarda este",
                    "save this",
                    "sígueme",
                    "sigueme",
                    "follow me",
                    "hazlo ahora",
                    "do it now",
                    "empieza hoy",
                    "start today",
                    "link en",
                    "link in bio",
                    "compártelo",
                    "compartelo",
                    "share this",
                ),
            BeatKind.HOOK to
                listOf(
                    "¿sabías",
                    "sabias que",
                    "did you know",
                    "nadie te dice",
                    "nobody tells you",
                    "el error",
                    "the mistake",
                    "deja de",
                    "stop doing",
                    "esto cambia",
                    "this changes",
                    "en 60 segundos",
                    "in 60 seconds",
                    "atención",
                    "warning",
                ),
            BeatKind.REVERSAL to
                listOf(
                    "pero en realidad",
                    "but actually",
                    "sin embargo",
                    "however",
                    "resulta que",
                    "it turns out",
                    "al contrario",
                    "on the contrary",
                    "plot twist",
                    "giro inesperado",
                ),
            BeatKind.REVEAL to
                listOf(
                    "la verdad es",
                    "the truth is",
                    "descubrí",
                    "descubri",
                    "discovered",
                    "el secreto",
                    "the secret",
                    "revela",
                    "reveals",
                    "por eso",
                    "that's why",
                    "esa es la razón",
                    "the reason is",
                ),
            BeatKind.CLIMAX to
                listOf(
                    "finalmente",
                    "finally",
                    "el momento",
                    "the moment",
                    "todo depende",
                    "everything depends",
                    "ahora o nunca",
                    "now or never",
                    "el punto de no retorno",
                    "point of no return",
                ),
            BeatKind.CONFLICT to
                listOf(
                    "problema",
                    "problem",
                    "falla",
                    "fails",
                    "error",
                    "conflicto",
                    "conflict",
                    "no funciona",
                    "doesn't work",
                    "pelea",
                    "fight",
                    "obstáculo",
                    "obstaculo",
                    "obstacle",
                    "riesgo",
                    "risk",
                ),
            BeatKind.ESCALATION to
                listOf(
                    "peor",
                    "worse",
                    "cada vez más",
                    "cada vez mas",
                    "more and more",
                    "se complica",
                    "gets harder",
                    "aumenta",
                    "increases",
                    "además",
                    "ademas",
                    "on top of that",
                ),
            BeatKind.RESOLUTION to
                listOf(
                    "la solución",
                    "la solucion",
                    "the solution",
                    "se resuelve",
                    "is solved",
                    "funciona",
                    "it works",
                    "logra",
                    "achieves",
                    "consigue",
                    "manages to",
                ),
            BeatKind.PAYOFF to
                listOf(
                    "resultado",
                    "result",
                    "así que",
                    "asi que",
                    "so now",
                    "en resumen",
                    "in summary",
                    "la lección",
                    "la leccion",
                    "the lesson",
                    "recuerda",
                    "remember",
                ),
            BeatKind.COMEDIC to
                listOf(
                    "jaja",
                    "haha",
                    "broma",
                    "joke",
                    "ridículo",
                    "ridiculo",
                    "absurdo",
                    "absurd",
                ),
            BeatKind.EMOTIONAL to
                listOf(
                    "miedo",
                    "fear",
                    "amor",
                    "love",
                    "triste",
                    "sad",
                    "feliz",
                    "happy",
                    "llora",
                    "cries",
                    "esperanza",
                    "hope",
                    "sueño",
                    "sueno",
                    "dream",
                ),
            BeatKind.INCITING to
                listOf(
                    "un día",
                    "un dia",
                    "one day",
                    "de repente",
                    "suddenly",
                    "todo cambió",
                    "todo cambio",
                    "everything changed",
                    "recibe una",
                    "receives a",
                ),
            BeatKind.EXPOSITION to
                listOf(
                    "hace años",
                    "hace anos",
                    "years ago",
                    "en el pasado",
                    "in the past",
                    "historia de",
                    "history of",
                    "contexto",
                    "background",
                    "originalmente",
                    "originally",
                ),
        )

    /**
     * Segments one scene into beats. A new beat starts on speaker change
     * (optional), when word budgets are exceeded, at transitions/sections,
     * and before a parenthetical that opens a new intention.
     */
    fun breakdownScene(
        scene: Scene,
        options: BreakdownOptions = BreakdownOptions(),
        scenePositionRatio: Double = 0.5,
    ): SceneBreakdown {
        val beats = mutableListOf<Beat>()
        var rangeStart = -1
        var dialogueWords = 0
        var actionWords = 0
        var lastSpeaker: String? = null

        fun flush(endIndex: Int) {
            if (rangeStart < 0 || endIndex < rangeStart) return
            val slice = scene.elements.subList(rangeStart, endIndex + 1)
            if (slice.all { it.kind == ElementKind.NOTE }) {
                rangeStart = -1
                return
            }
            val indexInScene = beats.size + 1
            val text = slice.joinToString(" ") { it.text }
            val kind =
                classify(
                    text = text,
                    isFirstBeatOfScript = scene.number == 1 && indexInScene == 1,
                    isLastBeatOfScene = endIndex == scene.elements.lastIndex,
                    positionRatio = scenePositionRatio,
                    hasDialogue = slice.any { it.isSpoken },
                )
            val characters = slice.mapNotNull { it.character }.distinct()
            val seconds =
                slice.filter { it.isSpoken }.sumOf {
                    NarrationTiming.estimate(it.text, options.profile).totalSeconds
                } + slice
                    .filter { it.kind == ElementKind.ACTION }
                    .sumOf { it.wordCount } * 0.12
            beats.add(
                Beat(
                    id = StoryboardIds.beatId(scene.number, indexInScene),
                    sceneNumber = scene.number,
                    indexInScene = indexInScene,
                    kind = kind,
                    summary = summarize(slice),
                    elementRange = rangeStart..endIndex,
                    characters = characters,
                    intensity = intensityFor(kind, text, scenePositionRatio),
                    estimatedSeconds = StoryboardMath.seconds3(seconds),
                ),
            )
            rangeStart = -1
            dialogueWords = 0
            actionWords = 0
            lastSpeaker = null
        }

        for ((i, element) in scene.elements.withIndex()) {
            when (element.kind) {
                ElementKind.TRANSITION, ElementKind.SECTION -> {
                    flush(i - 1)
                    rangeStart = i
                    flush(i)
                    continue
                }
                ElementKind.NOTE, ElementKind.SYNOPSIS -> {
                    if (rangeStart < 0) rangeStart = i
                    continue
                }
                else -> Unit
            }
            val speakerChange =
                options.splitOnSpeakerChange &&
                    element.isSpoken &&
                    element.character != null &&
                    lastSpeaker != null &&
                    element.character != lastSpeaker
            val overBudget =
                dialogueWords > options.maxDialogueWordsPerBeat ||
                    actionWords > options.maxActionWordsPerBeat
            if (rangeStart >= 0 && (speakerChange || overBudget)) {
                flush(i - 1)
            }
            if (rangeStart < 0) rangeStart = i
            if (element.isSpoken) {
                dialogueWords += element.wordCount
                lastSpeaker = element.character
            }
            if (element.kind == ElementKind.ACTION) {
                actionWords += element.wordCount
            }
        }
        flush(scene.elements.lastIndex)

        // A scene with no plannable elements still gets one placeholder
        // beat so downstream shot/panel generation never sees a gap.
        if (beats.isEmpty()) {
            beats.add(
                Beat(
                    id = StoryboardIds.beatId(scene.number, 1),
                    sceneNumber = scene.number,
                    indexInScene = 1,
                    kind = BeatKind.SETUP,
                    summary = scene.heading.render(),
                    elementRange = 0..max(0, scene.elements.lastIndex),
                    intensity = 3,
                    estimatedSeconds = 1.0,
                ),
            )
        }

        val totalWords = max(1, scene.totalWordCount)
        return SceneBreakdown(
            sceneNumber = scene.number,
            beats = beats,
            estimatedSeconds =
                StoryboardMath.seconds3(
                    beats.sumOf { it.estimatedSeconds },
                ),
            dialogueRatio =
                StoryboardMath.roundTo(
                    scene.dialogueWordCount.toDouble() / totalWords,
                    4,
                ),
        )
    }

    /** Breaks down a whole script and computes act boundaries by time. */
    fun breakdownScript(
        script: Script,
        options: BreakdownOptions = BreakdownOptions(),
    ): ScriptBreakdown {
        val timing = NarrationTiming.timeScript(script, options.profile)
        val total = max(0.001, timing.totalSeconds)
        val starts = NarrationTiming.sceneStartTimes(timing)
        val sceneBreakdowns =
            script.scenes.map { scene ->
                val ratio = (starts[scene.number] ?: 0.0) / total
                breakdownScene(scene, options, ratio)
            }
        return ScriptBreakdown(
            scenes = sceneBreakdowns,
            totalBeats = sceneBreakdowns.sumOf { it.beats.size },
            totalSeconds = timing.totalSeconds,
            actBoundaries = actBoundaries(script, timing),
        )
    }

    /** Three-act boundaries snapped to scenes nearest 25% / 75% of time. */
    fun actBoundaries(
        script: Script,
        timing: ScriptTiming,
    ): ActBoundaries {
        if (script.scenes.isEmpty()) return ActBoundaries(0, 0, 0)
        val total = max(0.001, timing.totalSeconds)
        var cumulative = 0.0
        var act1End = script.scenes.first().number
        var act2End = script.scenes.last().number
        var best1 = Double.MAX_VALUE
        var best2 = Double.MAX_VALUE
        for (sceneTiming in timing.scenes) {
            cumulative += sceneTiming.totalSeconds
            val ratio = cumulative / total
            val d1 = kotlin.math.abs(ratio - 0.25)
            val d2 = kotlin.math.abs(ratio - 0.75)
            if (d1 < best1) {
                best1 = d1
                act1End = sceneTiming.sceneNumber
            }
            if (d2 < best2) {
                best2 = d2
                act2End = sceneTiming.sceneNumber
            }
        }
        if (act2End < act1End) act2End = act1End
        return ActBoundaries(act1End, act2End, script.scenes.last().number)
    }

    /**
     * Classifies a beat from its text and position. Keyword cues win;
     * otherwise position decides (opening = hook/setup, closing = payoff).
     */
    fun classify(
        text: String,
        isFirstBeatOfScript: Boolean,
        isLastBeatOfScene: Boolean,
        positionRatio: Double,
        hasDialogue: Boolean,
    ): BeatKind {
        val lower = text.lowercase()
        for ((kind, phrases) in cues) {
            if (phrases.any { lower.contains(it) }) {
                // A CTA cue only counts near the end; early mentions of
                // "comenta" inside dialogue are not the closing CTA.
                if (kind == BeatKind.CALL_TO_ACTION && positionRatio < 0.6) {
                    continue
                }
                if (kind == BeatKind.HOOK && positionRatio > 0.35) continue
                return kind
            }
        }
        return when {
            isFirstBeatOfScript -> BeatKind.HOOK
            positionRatio < 0.15 -> BeatKind.SETUP
            positionRatio > 0.92 && isLastBeatOfScene -> BeatKind.PAYOFF
            positionRatio > 0.8 -> BeatKind.RESOLUTION
            !hasDialogue -> BeatKind.TRANSITION_BEAT
            else -> BeatKind.ESCALATION
        }
    }

    /** Intensity 0..10 from kind base + textual emphasis signals. */
    fun intensityFor(
        kind: BeatKind,
        text: String,
        positionRatio: Double,
    ): Int {
        var base =
            when (kind) {
                BeatKind.HOOK -> 8
                BeatKind.CLIMAX -> 10
                BeatKind.REVERSAL -> 9
                BeatKind.CONFLICT -> 8
                BeatKind.REVEAL -> 8
                BeatKind.INCITING -> 7
                BeatKind.ESCALATION -> 7
                BeatKind.EMOTIONAL -> 7
                BeatKind.CALL_TO_ACTION -> 7
                BeatKind.PAYOFF -> 6
                BeatKind.RESOLUTION -> 6
                BeatKind.COMEDIC -> 5
                BeatKind.SETUP -> 4
                BeatKind.EXPOSITION -> 3
                BeatKind.TRANSITION_BEAT -> 2
                BeatKind.UNKNOWN -> 5
            }
        val exclamations = text.count { it == '!' || it == '¡' }
        val questions = text.count { it == '?' || it == '¿' }
        if (exclamations >= 2) base += 1
        if (questions >= 2 && kind == BeatKind.HOOK) base += 1
        if (TextMetrics.uppercaseRatio(text) > 0.5 &&
            TextMetrics.wordCount(text) >= 3
        ) {
            base += 1
        }
        // Late-script beats trend hotter; opening hook already counted.
        if (positionRatio > 0.75 && kind != BeatKind.RESOLUTION) base += 0
        return base.coerceIn(0, 10)
    }

    /** One-line summary: first spoken/action text, truncated at a word. */
    fun summarize(
        elements: List<ScriptElement>,
        maxChars: Int = 90,
    ): String {
        val source =
            elements.firstOrNull { it.isSpoken }?.text
                ?: elements.firstOrNull { it.kind == ElementKind.ACTION }?.text
                ?: elements.firstOrNull()?.text
                ?: ""
        val flat = source.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= maxChars) return flat
        val cut = flat.lastIndexOf(' ', maxChars - 1)
        return flat.substring(0, if (cut > 20) cut else maxChars - 1) + "…"
    }

    /** Pacing findings: dead zones, missing hook/CTA, flat intensity. */
    fun pacingFindings(breakdown: ScriptBreakdown): List<Finding> {
        val findings = mutableListOf<Finding>()
        val beats = breakdown.allBeats()
        if (beats.isEmpty()) return findings

        val first = beats.first()
        if (first.kind != BeatKind.HOOK && first.intensity < 6) {
            findings.add(
                Finding(
                    "weak-opening",
                    Severity.WARNING,
                    "Opening beat is ${first.kind.label} with intensity " +
                        "${first.intensity}; short-form needs a hook first",
                    first.sceneNumber,
                ),
            )
        }
        val hasCta = beats.any { it.kind == BeatKind.CALL_TO_ACTION }
        if (!hasCta && breakdown.totalSeconds >= 20.0) {
            findings.add(
                Finding(
                    "missing-cta",
                    Severity.INFO,
                    "No call-to-action beat detected in a " +
                        "${StoryboardMath.formatTimecode(breakdown.totalSeconds)} piece",
                    beats.last().sceneNumber,
                ),
            )
        }
        // Dead zone: 3+ consecutive low-intensity beats after the opening.
        var run = 0
        var runStart: Beat? = null
        for ((i, beat) in beats.withIndex()) {
            if (i > 0 && beat.intensity <= 3) {
                if (run == 0) runStart = beat
                run++
                if (run == 3 && runStart != null) {
                    findings.add(
                        Finding(
                            "pacing-dead-zone",
                            Severity.WARNING,
                            "Three consecutive low-intensity beats starting " +
                                "at ${runStart.id}",
                            runStart.sceneNumber,
                        ),
                    )
                }
            } else {
                run = 0
                runStart = null
            }
        }
        val intensities = breakdown.intensityCurve().map { it.toDouble() }
        if (beats.size >= 6 && StoryboardMath.stdDev(intensities) < 1.0) {
            findings.add(
                Finding(
                    "flat-intensity",
                    Severity.WARNING,
                    "Intensity curve is nearly flat " +
                        "(stddev ${StoryboardMath.roundTo(StoryboardMath.stdDev(intensities), 2)})",
                    0,
                ),
            )
        }
        val peakIndex = intensities.indices.maxByOrNull { intensities[it] } ?: 0
        val peakRatio =
            if (beats.size <= 1) {
                1.0
            } else {
                peakIndex.toDouble() / (beats.size - 1)
            }
        if (beats.size >= 5 && peakRatio < 0.3) {
            findings.add(
                Finding(
                    "early-peak",
                    Severity.INFO,
                    "Intensity peaks at ${(peakRatio * 100).toInt()}% of the " +
                        "piece; climax usually lands late",
                    beats[peakIndex].sceneNumber,
                ),
            )
        }
        for (scene in breakdown.scenes) {
            if (scene.estimatedSeconds > 45.0) {
                findings.add(
                    Finding(
                        "long-scene",
                        Severity.INFO,
                        "Scene ${scene.sceneNumber} runs " +
                            "${StoryboardMath.formatTimecode(scene.estimatedSeconds)}; " +
                            "consider splitting",
                        scene.sceneNumber,
                    ),
                )
            }
            if (scene.dialogueRatio > 0.92 && scene.beats.size >= 3) {
                findings.add(
                    Finding(
                        "talking-heads",
                        Severity.INFO,
                        "Scene ${scene.sceneNumber} is " +
                            "${(scene.dialogueRatio * 100).toInt()}% dialogue " +
                            "with little visual action",
                        scene.sceneNumber,
                    ),
                )
            }
        }
        return findings
    }

    /** Reassigns beat kinds manually; returns a new breakdown. */
    fun overrideKinds(
        breakdown: ScriptBreakdown,
        overrides: Map<String, BeatKind>,
    ): ScriptBreakdown {
        if (overrides.isEmpty()) return breakdown
        val scenes =
            breakdown.scenes.map { scene ->
                scene.copy(
                    beats =
                        scene.beats.map { beat ->
                            val kind = overrides[beat.id]
                            if (kind == null) {
                                beat
                            } else {
                                beat.copy(
                                    kind = kind,
                                    intensity = intensityFor(kind, beat.summary, 0.5),
                                )
                            }
                        },
                )
            }
        return breakdown.copy(scenes = scenes)
    }

    /** Merges adjacent beats of a scene by id pairs (editor operation). */
    fun mergeBeats(
        scene: SceneBreakdown,
        firstId: String,
        secondId: String,
    ): SceneBreakdown {
        val first = scene.beats.firstOrNull { it.id == firstId } ?: return scene
        val second = scene.beats.firstOrNull { it.id == secondId } ?: return scene
        if (second.indexInScene != first.indexInScene + 1) return scene
        val merged =
            first.copy(
                elementRange = first.elementRange.first..second.elementRange.last,
                characters = (first.characters + second.characters).distinct(),
                intensity = max(first.intensity, second.intensity),
                estimatedSeconds =
                    StoryboardMath.seconds3(
                        first.estimatedSeconds + second.estimatedSeconds,
                    ),
                summary =
                    summarize(
                        listOf(
                            ScriptElement(ElementKind.ACTION, first.summary),
                            ScriptElement(ElementKind.ACTION, second.summary),
                        ),
                    ),
            )
        val rest = scene.beats.filter { it.id != firstId && it.id != secondId }
        val reindexed =
            (listOf(merged) + rest)
                .sortedBy { it.elementRange.first }
                .mapIndexed { i, beat ->
                    beat.copy(
                        indexInScene = i + 1,
                        id = StoryboardIds.beatId(beat.sceneNumber, i + 1),
                    )
                }
        return scene.copy(beats = reindexed)
    }

    /** Average beat length and beats-per-minute for a breakdown. */
    fun beatStats(breakdown: ScriptBreakdown): BeatStats {
        val beats = breakdown.allBeats()
        if (beats.isEmpty()) return BeatStats(0, 0.0, 0.0, 0.0, 0.0)
        val lengths = beats.map { it.estimatedSeconds }
        val minutes = max(0.001, breakdown.totalSeconds / 60.0)
        return BeatStats(
            beatCount = beats.size,
            meanSeconds = StoryboardMath.seconds3(StoryboardMath.mean(lengths)),
            medianSeconds = StoryboardMath.seconds3(StoryboardMath.median(lengths)),
            longestSeconds = StoryboardMath.seconds3(lengths.max()),
            beatsPerMinute = StoryboardMath.roundTo(beats.size / minutes, 2),
        )
    }

    /** Share of total time per beat kind, descending. */
    fun kindTimeShares(breakdown: ScriptBreakdown): List<Pair<BeatKind, Double>> {
        val total = max(0.001, breakdown.allBeats().sumOf { it.estimatedSeconds })
        return breakdown
            .allBeats()
            .groupBy { it.kind }
            .map { (kind, beats) ->
                kind to
                    StoryboardMath.roundTo(
                        beats.sumOf { it.estimatedSeconds } / total,
                        4,
                    )
            }.sortedByDescending { it.second }
    }

    internal fun clampIntensity(v: Int): Int = min(10, max(0, v))
}

/** Aggregate beat statistics. */
data class BeatStats(
    val beatCount: Int,
    val meanSeconds: Double,
    val medianSeconds: Double,
    val longestSeconds: Double,
    val beatsPerMinute: Double,
)
