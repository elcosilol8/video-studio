package com.rotalex.videostudio.core.engine.storyboard

/**
 * Continuity checking across scenes and shots.
 *
 * Checks are deterministic rules over the parsed script plus optional
 * production data (props, wardrobe states, shot list):
 * - characters speaking before any introduction in action text;
 * - characters referenced in dialogue who never appear;
 * - similar character names that are probably typos (edit distance);
 * - props used before introduction or never used after introduction;
 * - wardrobe changes without a location/time change to justify them;
 * - time-of-day jumps (DAY -> NIGHT -> DAY) inside one location block;
 * - CONTINUOUS scenes whose location differs from the previous scene;
 * - screen-direction flips between adjacent shots of one scene
 *   (180-degree rule) and eyeline mismatches in dialogue coverage;
 * - dialogue mentioning a location different from the scene heading;
 * - voice-over characters also appearing on camera in the same scene.
 *
 * Every finding carries a stable code so reports can be diffed in CI.
 */

/** Production data feeding continuity checks; all parts optional. */
data class ContinuityData(
    val props: List<Prop> = emptyList(),
    val appearances: List<AppearanceState> = emptyList(),
    /** Characters known to exist even if they never speak. */
    val knownCharacters: Set<String> = emptySet(),
    /** Prop name -> scenes where it is used (overrides text search). */
    val propUsage: Map<String, List<Int>> = emptyMap(),
)

object ContinuityChecker {
    /** Runs every script-level check and returns a sorted report. */
    fun checkScript(
        script: Script,
        data: ContinuityData = ContinuityData(),
    ): CheckReport {
        val findings = mutableListOf<Finding>()
        findings += checkCharacterIntroductions(script, data)
        findings += checkSimilarNames(script)
        findings += checkProps(script, data)
        findings += checkWardrobe(script, data)
        findings += checkTimeAndLocation(script)
        findings += checkDialogueReferences(script, data)
        findings += checkVoiceOver(script)
        return CheckReport(findings).sorted()
    }

    /** Runs shot-level checks (direction, eyeline, lens jumps). */
    fun checkShots(shots: List<Shot>): CheckReport {
        val findings = mutableListOf<Finding>()
        findings += checkScreenDirection(shots)
        findings += checkEyelines(shots)
        findings += checkLensJumps(shots)
        return CheckReport(findings).sorted()
    }

    /** Script + shots combined. */
    fun checkAll(
        script: Script,
        shots: List<Shot>,
        data: ContinuityData = ContinuityData(),
    ): CheckReport = (checkScript(script, data) + checkShots(shots)).sorted()

    /**
     * A speaking character should be named in action text at or before
     * their first line (screenplay convention: introductions in caps).
     * Narrators / voice-over are exempt.
     */
    fun checkCharacterIntroductions(
        script: Script,
        data: ContinuityData = ContinuityData(),
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        val introduced = mutableSetOf<String>()
        introduced.addAll(
            data.knownCharacters.map {
                TextMetrics.normalizeCharacterName(it)
            },
        )
        val reported = mutableSetOf<String>()
        for (scene in script.scenes) {
            for (element in scene.elements) {
                when (element.kind) {
                    ElementKind.ACTION -> {
                        for (name in script.characters) {
                            if (mentionsName(element.text, name)) {
                                introduced.add(name)
                            }
                        }
                    }
                    ElementKind.DIALOGUE, ElementKind.LYRIC -> {
                        val speaker = element.character ?: continue
                        if (isNarratorLike(speaker)) continue
                        if (speaker !in introduced && speaker !in reported) {
                            reported.add(speaker)
                            findings.add(
                                Finding(
                                    "unintroduced-speaker",
                                    Severity.WARNING,
                                    "$speaker speaks in scene " +
                                        "${scene.number} before being " +
                                        "introduced in action text",
                                    scene.number,
                                ),
                            )
                        }
                        introduced.add(speaker)
                    }
                    else -> Unit
                }
            }
        }
        return findings
    }

    /** Names within edit distance 2 are likely the same person mistyped. */
    fun checkSimilarNames(script: Script): List<Finding> {
        val findings = mutableListOf<Finding>()
        val names = script.characters
        for (i in names.indices) {
            for (j in i + 1 until names.size) {
                val a = names[i]
                val b = names[j]
                if (a.length < 4 || b.length < 4) continue
                val distance = editDistance(a, b)
                val threshold = if (minOf(a.length, b.length) >= 7) 2 else 1
                if (distance in 1..threshold) {
                    findings.add(
                        Finding(
                            "similar-character-names",
                            Severity.WARNING,
                            "'$a' and '$b' differ by $distance edit(s); " +
                                "possible typo of one character",
                            0,
                        ),
                    )
                }
            }
        }
        return findings
    }

    /**
     * Props: used (mentioned in action) before their introduction scene,
     * or introduced and never mentioned again (Chekhov check).
     */
    fun checkProps(
        script: Script,
        data: ContinuityData = ContinuityData(),
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (prop in data.props) {
            val usage =
                data.propUsage[prop.key]
                    ?: data.propUsage[prop.name]
                    ?: scenesMentioning(script, prop.name)
            val early = usage.filter { it < prop.introducedInScene }
            for (sceneNumber in early) {
                findings.add(
                    Finding(
                        "prop-before-introduction",
                        Severity.ERROR,
                        "Prop '${prop.name}' is used in scene $sceneNumber " +
                            "but introduced in scene ${prop.introducedInScene}",
                        sceneNumber,
                    ),
                )
            }
            val after = usage.filter { it > prop.introducedInScene }
            if (usage.isEmpty()) {
                findings.add(
                    Finding(
                        "prop-never-mentioned",
                        Severity.WARNING,
                        "Prop '${prop.name}' is declared for scene " +
                            "${prop.introducedInScene} but never mentioned",
                        prop.introducedInScene,
                    ),
                )
            } else if (after.isEmpty() &&
                script.sceneCount >
                prop.introducedInScene
            ) {
                findings.add(
                    Finding(
                        "prop-never-reused",
                        Severity.INFO,
                        "Prop '${prop.name}' appears only in its " +
                            "introduction scene ${prop.introducedInScene}",
                        prop.introducedInScene,
                    ),
                )
            }
        }
        return findings
    }

    /**
     * Wardrobe: a change between consecutive appearances of a character
     * needs a location change, a day/night change, or a time jump
     * (LATER) in between; otherwise it reads as a continuity error.
     */
    fun checkWardrobe(
        script: Script,
        data: ContinuityData = ContinuityData(),
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        val byCharacter =
            data.appearances.groupBy {
                TextMetrics.normalizeCharacterName(it.character)
            }
        for ((character, states) in byCharacter) {
            val ordered = states.sortedBy { it.fromScene }
            for (i in 1 until ordered.size) {
                val prev = ordered[i - 1]
                val curr = ordered[i]
                if (prev.wardrobe.equals(curr.wardrobe, ignoreCase = true)) {
                    continue
                }
                val justified =
                    wardrobeChangeJustified(
                        script,
                        prev.fromScene,
                        curr.fromScene,
                    )
                if (!justified) {
                    findings.add(
                        Finding(
                            "unjustified-wardrobe-change",
                            Severity.WARNING,
                            "$character changes wardrobe ('${prev.wardrobe}'" +
                                " -> '${curr.wardrobe}') at scene " +
                                "${curr.fromScene} with no location/time " +
                                "change since scene ${prev.fromScene}",
                            curr.fromScene,
                        ),
                    )
                }
            }
            for (state in ordered) {
                if (state.fromScene > script.sceneCount) {
                    findings.add(
                        Finding(
                            "wardrobe-scene-out-of-range",
                            Severity.ERROR,
                            "Wardrobe state for $character starts at scene " +
                                "${state.fromScene}, beyond the script " +
                                "(${script.sceneCount} scenes)",
                            state.fromScene,
                        ),
                    )
                }
            }
        }
        return findings
    }

    private fun wardrobeChangeJustified(
        script: Script,
        fromScene: Int,
        toScene: Int,
    ): Boolean {
        val from = script.sceneByNumber(fromScene) ?: return true
        for (number in fromScene + 1..toScene) {
            val scene = script.sceneByNumber(number) ?: continue
            if (scene.heading.locationKey != from.heading.locationKey) {
                return true
            }
            if (scene.heading.timeOfDay == TimeOfDay.LATER) return true
            if (scene.heading.timeOfDay.isNightLike !=
                from.heading.timeOfDay.isNightLike &&
                scene.heading.timeOfDay != TimeOfDay.UNKNOWN
            ) {
                return true
            }
        }
        return false
    }

    /** Effective wardrobe of [character] in [sceneNumber], if declared. */
    fun wardrobeAt(
        data: ContinuityData,
        character: String,
        sceneNumber: Int,
    ): String? {
        val name = TextMetrics.normalizeCharacterName(character)
        return data.appearances
            .filter {
                TextMetrics.normalizeCharacterName(it.character) == name &&
                    it.fromScene <= sceneNumber
            }.maxByOrNull { it.fromScene }
            ?.wardrobe
    }

    /**
     * Time/location logic: CONTINUOUS or SAME scenes must keep the
     * previous location; DAY->NIGHT->DAY inside one location block is
     * flagged; INT/EXT flips at one location are noted.
     */
    fun checkTimeAndLocation(script: Script): List<Finding> {
        val findings = mutableListOf<Finding>()
        var previous: Scene? = null
        var lastExplicitTime: TimeOfDay = TimeOfDay.UNKNOWN
        var lastExplicitLocation: String? = null
        var sawNightSinceDay = false
        for (scene in script.scenes) {
            val heading = scene.heading
            if (previous != null &&
                heading.timeOfDay.inheritsPrevious &&
                heading.locationKey != previous.heading.locationKey
            ) {
                findings.add(
                    Finding(
                        "continuous-location-change",
                        Severity.WARNING,
                        "Scene ${scene.number} is ${heading.timeOfDay.label} " +
                            "but location changes from " +
                            "'${previous.heading.location}' to " +
                            "'${heading.location}'",
                        scene.number,
                    ),
                )
            }
            if (heading.timeOfDay == TimeOfDay.DAY ||
                heading.timeOfDay == TimeOfDay.MORNING
            ) {
                if (sawNightSinceDay &&
                    heading.locationKey == lastExplicitLocation
                ) {
                    findings.add(
                        Finding(
                            "day-night-day",
                            Severity.INFO,
                            "Scene ${scene.number} returns to DAY at " +
                                "'${heading.location}' after NIGHT scenes " +
                                "there; confirm a new day is intended",
                            scene.number,
                        ),
                    )
                }
                sawNightSinceDay = false
                lastExplicitTime = heading.timeOfDay
                lastExplicitLocation = heading.locationKey
            }
            if (heading.timeOfDay.isNightLike) {
                if (lastExplicitTime == TimeOfDay.DAY ||
                    lastExplicitTime == TimeOfDay.MORNING
                ) {
                    sawNightSinceDay = true
                }
                lastExplicitTime = heading.timeOfDay
                lastExplicitLocation = heading.locationKey
            }
            if (previous != null &&
                heading.locationKey == previous.heading.locationKey &&
                heading.kind != previous.heading.kind &&
                heading.kind != SceneHeadingKind.UNKNOWN &&
                previous.heading.kind != SceneHeadingKind.UNKNOWN &&
                heading.kind != SceneHeadingKind.INT_EXT &&
                previous.heading.kind != SceneHeadingKind.INT_EXT
            ) {
                findings.add(
                    Finding(
                        "int-ext-flip",
                        Severity.INFO,
                        "Scene ${scene.number} flips " +
                            "${previous.heading.kind.label} -> " +
                            "${heading.kind.label} at '${heading.location}'",
                        scene.number,
                    ),
                )
            }
            previous = scene
        }
        return findings
    }

    /**
     * Dialogue references: capitalized names spoken about who never speak
     * or appear, and location names mentioned that never get a scene.
     * Heuristic: only ALL-CAPS tokens of 3+ letters inside dialogue.
     */
    fun checkDialogueReferences(
        script: Script,
        data: ContinuityData = ContinuityData(),
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        val known =
            script.characters.toSet() +
                data.knownCharacters.map { TextMetrics.normalizeCharacterName(it) }
        val locationWords =
            script.locations
                .flatMap { it.split(" ") }
                .toSet()
        val reported = mutableSetOf<String>()
        val capsRegex = Regex("""\b[A-ZÁÉÍÓÚÑ]{3,}\b""")
        val stopwords =
            setOf(
                "THE",
                "AND",
                "BUT",
                "NOT",
                "YOU",
                "ALL",
                "CAN",
                "HER",
                "WAS",
                "ONE",
                "OUR",
                "OUT",
                "DAY",
                "GET",
                "HAS",
                "HIM",
                "HIS",
                "HOW",
                "MAN",
                "NEW",
                "NOW",
                "OLD",
                "SEE",
                "TWO",
                "WAY",
                "WHO",
                "BOY",
                "DID",
                "ITS",
                "LET",
                "PUT",
                "SAY",
                "SHE",
                "TOO",
                "USE",
                "QUE",
                "LOS",
                "LAS",
                "UNA",
                "POR",
                "CON",
                "DEL",
                "EST",
                "SUS",
                "PARA",
                "COMO",
                "PERO",
                "MÁS",
                "MAS",
                "MUY",
                "SIN",
                "SOBRE",
            )
        for (scene in script.scenes) {
            for (element in scene.dialogueElements) {
                for (match in capsRegex.findAll(element.text)) {
                    val token = match.value
                    if (token in stopwords) continue
                    if (token in known) continue
                    if (known.any { it.split(" ").contains(token) }) continue
                    if (token in locationWords) continue
                    if (token in reported) continue
                    reported.add(token)
                    findings.add(
                        Finding(
                            "unresolved-dialogue-reference",
                            Severity.INFO,
                            "Dialogue in scene ${scene.number} mentions " +
                                "'$token', which is not a known character " +
                                "or location",
                            scene.number,
                        ),
                    )
                }
            }
        }
        return findings
    }

    /**
     * A character marked voice-over in a scene should not also be
     * described acting on camera in the same scene's action.
     * The parser normalizes cues, so this uses raw cue extensions stored
     * in NOTE-free form: speakers named NARRATOR/V.O. style plus action
     * mentions are flagged for review.
     */
    fun checkVoiceOver(script: Script): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (scene in script.scenes) {
            val speakers = scene.speakingCharacters
            val narrators = speakers.filter { isNarratorLike(it) }
            for (narrator in narrators) {
                val actsOnCamera =
                    scene.actionElements.any { element ->
                        mentionsName(element.text, narrator) &&
                            actionVerbs.any { verb ->
                                element.text.lowercase().contains(verb)
                            }
                    }
                if (actsOnCamera) {
                    findings.add(
                        Finding(
                            "narrator-on-camera",
                            Severity.INFO,
                            "$narrator narrates scene ${scene.number} but " +
                                "is also described acting on camera",
                            scene.number,
                        ),
                    )
                }
            }
        }
        return findings
    }

    private val actionVerbs =
        listOf(
            "entra",
            "sale",
            "camina",
            "corre",
            "mira",
            "toma",
            "abre",
            "cierra",
            "se sienta",
            "se levanta",
            "enters",
            "exits",
            "walks",
            "runs",
            "looks",
            "takes",
            "opens",
            "closes",
            "sits",
            "stands",
        )

    /** True for narrator-like speaker names exempt from introductions. */
    fun isNarratorLike(name: String): Boolean {
        val n = name.uppercase()
        return n == "NARRATOR" ||
            n == "NARRADOR" ||
            n == "VOICE" ||
            n == "VOZ" ||
            n == "VOZ EN OFF" ||
            n.startsWith("NARRATOR ") ||
            n.startsWith("NARRADOR ")
    }

    /**
     * 180-degree rule: adjacent lateral shots in one scene must not flip
     * direction unless a neutral (toward/away/static) shot intervenes or
     * the subject changes to the opposing character in dialogue coverage.
     */
    fun checkScreenDirection(shots: List<Shot>): List<Finding> {
        val findings = mutableListOf<Finding>()
        val byScene = shots.groupBy { it.sceneNumber }
        for ((sceneNumber, sceneShots) in byScene.toSortedMap()) {
            var lastLateral: Shot? = null
            for (shot in sceneShots) {
                if (!shot.direction.isLateral) {
                    if (shot.direction == ScreenDirection.TOWARD_CAMERA ||
                        shot.direction == ScreenDirection.AWAY_FROM_CAMERA
                    ) {
                        lastLateral = null // neutral shot resets the axis
                    }
                    continue
                }
                val prev = lastLateral
                if (prev != null && prev.direction != shot.direction) {
                    val opposingCoverage =
                        prev.subject != shot.subject &&
                            prev.dialogueText.isNotEmpty() &&
                            shot.dialogueText.isNotEmpty()
                    if (!opposingCoverage) {
                        findings.add(
                            Finding(
                                "screen-direction-flip",
                                Severity.WARNING,
                                "Shot ${shot.id} flips screen direction " +
                                    "(${prev.direction} in ${prev.id} -> " +
                                    "${shot.direction}) without a neutral " +
                                    "shot; 180-degree rule",
                                sceneNumber,
                                -1,
                                shot.id,
                            ),
                        )
                    }
                }
                lastLateral = shot
            }
        }
        return findings
    }

    /**
     * Eyelines: in two-speaker coverage, consecutive singles of different
     * speakers should look opposite ways (left vs right of frame).
     * Direction encodes gaze side here: LEFT_TO_RIGHT = looking right.
     */
    fun checkEyelines(shots: List<Shot>): List<Finding> {
        val findings = mutableListOf<Finding>()
        val byScene = shots.groupBy { it.sceneNumber }
        for ((sceneNumber, sceneShots) in byScene.toSortedMap()) {
            val singles =
                sceneShots.filter {
                    it.dialogueText.isNotEmpty() &&
                        it.direction.isLateral &&
                        it.characters.size == 1
                }
            for (i in 1 until singles.size) {
                val prev = singles[i - 1]
                val curr = singles[i]
                if (prev.characters.first() != curr.characters.first() &&
                    prev.direction == curr.direction
                ) {
                    findings.add(
                        Finding(
                            "eyeline-mismatch",
                            Severity.WARNING,
                            "Singles ${prev.id} (${prev.characters.first()}) " +
                                "and ${curr.id} (${curr.characters.first()}) " +
                                "look the same way; eyelines will not match",
                            sceneNumber,
                            -1,
                            curr.id,
                        ),
                    )
                }
            }
        }
        return findings
    }

    /** Extreme lens jumps between adjacent shots read as errors. */
    fun checkLensJumps(shots: List<Shot>): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (i in 1 until shots.size) {
            val prev = shots[i - 1]
            val curr = shots[i]
            if (prev.sceneNumber != curr.sceneNumber) continue
            val ratio =
                maxOf(prev.lensMm, curr.lensMm).toDouble() /
                    minOf(prev.lensMm, curr.lensMm)
            if (ratio >= 3.0 &&
                prev.subject == curr.subject &&
                prev.subject.isNotEmpty()
            ) {
                findings.add(
                    Finding(
                        "extreme-lens-jump",
                        Severity.INFO,
                        "Lens jumps ${prev.lensMm}mm -> ${curr.lensMm}mm on " +
                            "the same subject (${prev.id} -> ${curr.id})",
                        curr.sceneNumber,
                        -1,
                        curr.id,
                    ),
                )
            }
        }
        return findings
    }

    /** Scenes whose action text mentions [phrase] (case-insensitive). */
    fun scenesMentioning(
        script: Script,
        phrase: String,
    ): List<Int> {
        val needle = phrase.lowercase()
        return script.scenes
            .filter { scene ->
                scene.actionElements.any { it.text.lowercase().contains(needle) }
            }.map { it.number }
    }

    /** True when [text] mentions character [name] as a whole word. */
    fun mentionsName(
        text: String,
        name: String,
    ): Boolean {
        if (name.isBlank()) return false
        val pattern =
            Regex(
                """(?i)(?<![\p{L}])""" + Regex.escape(name) + """(?![\p{L}])""",
            )
        if (pattern.containsMatchIn(text)) return true
        // First name alone also counts as a mention.
        val first = name.split(" ").first()
        if (first.length >= 3 && first != name) {
            val firstPattern =
                Regex(
                    """(?i)(?<![\p{L}])""" + Regex.escape(first) +
                        """(?![\p{L}])""",
                )
            return firstPattern.containsMatchIn(text)
        }
        return false
    }

    /** Levenshtein edit distance, O(a*b) with two rows. */
    fun editDistance(
        a: String,
        b: String,
    ): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] =
                    minOf(
                        prev[j] + 1,
                        curr[j - 1] + 1,
                        prev[j - 1] + cost,
                    )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    /**
     * Character presence matrix: character -> scene numbers where they
     * speak or are mentioned in action. Sorted by first appearance.
     */
    fun presenceMatrix(script: Script): Map<String, List<Int>> {
        val result = LinkedHashMap<String, MutableList<Int>>()
        for (character in script.characters) {
            result[character] = mutableListOf()
        }
        for (scene in script.scenes) {
            for (character in script.characters) {
                val speaks = character in scene.speakingCharacters
                val mentioned =
                    scene.actionElements.any {
                        mentionsName(it.text, character)
                    }
                if (speaks || mentioned) result[character]?.add(scene.number)
            }
        }
        return result.mapValues { it.value.toList() }
    }

    /** First and last scene each character appears in (presence based). */
    fun characterSpans(script: Script): Map<String, IntRange> =
        presenceMatrix(script)
            .filterValues { it.isNotEmpty() }
            .mapValues { (_, scenes) -> scenes.first()..scenes.last() }
}
