package com.rotalex.videostudio.core.engine.director

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DirectorTest {
    private fun c(
        beat: Int,
        preset: String,
        score: Double,
        flash: Double = 0.0,
        cost: Int = 1,
        cat: String = "default",
        safe: Boolean = true,
        energy: Double = 0.5,
        tags: Set<String> = emptySet(),
        dur: Double = 1.0,
        text: Int = 0,
        motion: Double = 0.0,
        variant: String = "",
    ) = Candidate(beat, preset, score, flash, cost, safe, cat, motion, dur, text, energy, tags, variant)

    @Test fun v1FlashAndRepeatRejected() {
        val beats =
            listOf(
                listOf(c(0, "pop", 9.0), c(0, "flash", 10.0, flash = 0.9)),
                listOf(c(1, "pop", 9.0), c(1, "wipe", 8.0)),
            )
        assertEquals(listOf("pop", "wipe"), solve(beats, Rules())!!.presets())
    }

    @Test fun hashStableAndHex64() {
        val beats = listOf(listOf(c(0, "a", 1.0)), listOf(c(1, "b", 1.0)))
        val p1 = solve(beats, Rules())!!
        val p2 = solve(beats, Rules())!!
        assertEquals(p1.hash, p2.hash)
        assertEquals(64, p1.hash.length)
        assertEquals(sha256Hex("0:a|1:b"), p1.hash)
    }

    @Test fun hashDistinguishesVariant() {
        val a = Plan(listOf(c(0, "pop", 1.0, variant = "rojo")), 1.0)
        val b = Plan(listOf(c(0, "pop", 1.0, variant = "azul")), 1.0)
        assertNotEquals(a.hash, b.hash)
    }

    @Test fun noSolutionNull() {
        assertNull(solve(listOf(listOf(c(0, "x", 1.0, safe = false))), Rules()))
    }

    @Test fun emptyBeatsEmptyPlan() {
        assertEquals(0, solve(emptyList(), Rules())!!.chosen.size)
    }

    @Test fun budgetEnforced() {
        val beats =
            listOf(
                listOf(c(0, "caro", 10.0, cost = 60), c(0, "barato", 5.0, cost = 10)),
                listOf(c(1, "caro2", 10.0, cost = 60), c(1, "barato2", 5.0, cost = 10)),
            )
        val plan = solve(beats, Rules(budget = 70))!!
        assertTrue(plan.totalCost <= 70)
        assertEquals(70, plan.totalCost)
    }

    @Test fun budgetPerCategory() {
        val beats =
            listOf(
                listOf(c(0, "a", 10.0, cost = 50, cat = "fx"), c(0, "b", 5.0, cost = 5, cat = "base")),
                listOf(c(1, "d", 10.0, cost = 50, cat = "fx"), c(1, "e", 5.0, cost = 5, cat = "base")),
            )
        val plan = solve(beats, Rules(budgetPerCategory = mapOf("fx" to 60)))!!
        assertEquals(1, plan.chosen.count { it.category == "fx" })
    }

    @Test fun totalFlashCap() {
        val beats = (0..3).map { b -> listOf(c(b, "brillo$b", 10.0, flash = 0.15), c(b, "suave$b", 5.0, flash = 0.0)) }
        val plan = solve(beats, Rules(maxTotalFlash = 0.2))!!
        assertTrue(plan.totalFlash <= 0.2 + 1e-9)
    }

    @Test fun flashWindowCap() {
        val beats = (0..5).map { b -> listOf(c(b, "brillo$b", 10.0, flash = 0.15), c(b, "suave$b", 5.0)) }
        val plan = solve(beats, Rules(flashWindowBeats = 3, maxFlashInWindow = 0.2))!!
        for (i in 0..3) assertTrue(plan.chosen.subList(i, i + 3).sumOf { it.flash } <= 0.2 + 1e-9)
    }

    @Test fun cooldownPreventsEarlyRepeat() {
        val beats = (0..3).map { b -> listOf(c(b, "pop", 10.0), c(b, "alt$b", 5.0)) }
        val plan = solve(beats, Rules(cooldownBeats = 2))!!
        val popAt = plan.chosen.indices.filter { plan.chosen[it].preset == "pop" }
        for ((x, y) in popAt.zipWithNext()) assertTrue(y - x > 2)
    }

    @Test fun maxSamePreset() {
        val beats = (0..5).map { b -> listOf(c(b, "pop", 10.0), c(b, "alt$b", 5.0)) }
        val plan = solve(beats, Rules(maxSamePreset = 2))!!
        assertTrue(plan.chosen.count { it.preset == "pop" } <= 2)
    }

    @Test fun categoryRunLimit() {
        val beats = (0..5).map { b -> listOf(c(b, "fx$b", 10.0, cat = "fx"), c(b, "base$b", 5.0, cat = "base")) }
        val plan = solve(beats, Rules(maxSameCategoryRun = 2))!!
        var run = 1
        var maxRun = 1
        for ((a, b) in plan.chosen.zipWithNext()) {
            run = if (a.category == b.category) run + 1 else 1
            maxRun = maxOf(maxRun, run)
        }
        assertTrue(maxRun <= 2)
    }

    @Test fun categoryMinAndMax() {
        val beats = (0..5).map { b -> listOf(c(b, "fx$b", 10.0, cat = "fx"), c(b, "base$b", 9.0, cat = "base")) }
        val plan = solve(beats, Rules(categoryMin = mapOf("base" to 2), categoryMax = mapOf("fx" to 3)))!!
        assertTrue(plan.chosen.count { it.category == "base" } >= 2)
        assertTrue(plan.chosen.count { it.category == "fx" } <= 3)
    }

    @Test fun requiredPresetIncluded() {
        val beats = listOf(listOf(c(0, "a", 10.0), c(0, "logo", 1.0)), listOf(c(1, "b", 10.0), c(1, "c", 9.0)))
        assertTrue(solve(beats, Rules(requiredPresets = setOf("logo")))!!.presets().contains("logo"))
    }

    @Test fun requiredTagIncluded() {
        val beats =
            listOf(
                listOf(c(0, "a", 10.0), c(0, "b", 1.0, tags = setOf("cta"))),
                listOf(c(1, "d", 10.0), c(1, "e", 9.0)),
            )
        val plan = solve(beats, Rules(requiredTags = setOf("cta")))!!
        assertTrue(plan.chosen.any { "cta" in it.tags })
    }

    @Test fun forbiddenPresetCategoryTag() {
        val beats =
            listOf(
                listOf(
                    c(0, "malo", 10.0),
                    c(0, "fx1", 9.0, cat = "fx"),
                    c(0, "tag1", 8.0, tags = setOf("spoiler")),
                    c(0, "ok", 5.0),
                ),
            )
        val plan =
            solve(
                beats,
                Rules(
                    forbiddenPresets = setOf("malo"),
                    forbiddenCategories = setOf("fx"),
                    forbiddenTags = setOf("spoiler"),
                ),
            )!!
        assertEquals(listOf("ok"), plan.presets())
    }

    @Test fun forbiddenAdjacency() {
        val beats = listOf(listOf(c(0, "a", 10.0)), listOf(c(1, "b", 10.0), c(1, "c", 5.0)))
        val plan = solve(beats, Rules(forbiddenAdjacency = setOf("a" to "b")))!!
        assertEquals(listOf("a", "c"), plan.presets())
    }

    @Test fun minDistinctPresets() {
        val beats = (0..3).map { b -> listOf(c(b, "pop", 10.0), c(b, "alt$b", 9.0)) }
        val plan = solve(beats, Rules(minDistinctPresets = 4, noRepeatAdjacent = false))!!
        assertEquals(4, plan.distinctPresets)
    }

    @Test fun durationRange() {
        val beats = (0..2).map { b -> listOf(c(b, "largo$b", 10.0, dur = 3.0), c(b, "corto$b", 9.0, dur = 1.0)) }
        val plan = solve(beats, Rules(minDurationSec = 5.0, maxDurationSec = 7.0))!!
        assertTrue(plan.totalDurationSec in 5.0..7.0, "${plan.totalDurationSec}")
    }

    @Test fun textCaps() {
        val beats =
            listOf(
                listOf(c(0, "mucho", 10.0, text = 100), c(0, "poco", 5.0, text = 10)),
                listOf(c(1, "mucho2", 10.0, text = 100), c(1, "poco2", 5.0, text = 10)),
            )
        assertEquals(
            listOf("poco", "poco2"),
            solve(beats, Rules(maxTextCharsPerBeat = 50))!!.presets(),
        )
        val plan2 = solve(beats, Rules(maxTotalTextChars = 110))!!
        assertTrue(plan2.chosen.sumOf { it.textChars } <= 110)
    }

    @Test fun motionCap() {
        val beats = listOf(listOf(c(0, "shake", 10.0, motion = 9.0), c(0, "calm", 5.0, motion = 1.0)))
        assertEquals(listOf("calm"), solve(beats, Rules(maxMotion = 5.0))!!.presets())
    }

    @Test fun costPenaltyChangesChoice() {
        val beats = listOf(listOf(c(0, "caro", 10.0, cost = 20), c(0, "barato", 9.0, cost = 1)))
        assertEquals(listOf("caro"), solve(beats, Rules())!!.presets())
        assertEquals(listOf("barato"), solve(beats, Rules(costPenaltyPerUnit = 0.5))!!.presets())
    }

    @Test fun diversityBonusAndRepeatPenalty() {
        val beats = (0..3).map { b -> listOf(c(b, "pop", 10.0), c(b, "alt$b", 9.5)) }
        val plan = solve(beats, Rules(diversityBonus = 1.0, repeatPenalty = 1.0))!!
        assertTrue(plan.distinctPresets >= 3)
    }

    @Test fun transitionPenalty() {
        val beats = listOf(listOf(c(0, "a", 10.0)), listOf(c(1, "b", 10.0), c(1, "c", 9.0)))
        val plan = solve(beats, Rules(transitionPenalty = mapOf(("a" to "b") to 5.0)))!!
        assertEquals(listOf("a", "c"), plan.presets())
    }

    @Test fun energyArcGuides() {
        val beats =
            listOf(
                listOf(c(0, "calma", 5.0, energy = 0.1), c(0, "explosion", 5.0, energy = 1.0)),
                listOf(c(1, "calma2", 5.0, energy = 0.1), c(1, "explosion2", 5.0, energy = 1.0)),
            )
        val plan = solve(beats, Rules(energyArc = listOf(0.1, 1.0), energyArcWeight = 10.0))!!
        assertEquals(listOf("calma", "explosion2"), plan.presets())
    }

    @Test fun contributionsSumToTotal() {
        val beats = (0..4).map { b -> listOf(c(b, "a$b", 5.0, cost = 2), c(b, "b$b", 4.0)) }
        val plan = solve(beats, Rules(costPenaltyPerUnit = 0.3, diversityBonus = 0.5))!!
        assertEquals(plan.totalScore, plan.contributions.sumOf { it.effective }, 1e-9)
        assertEquals(5, plan.contributions.size)
        assertTrue(plan.contributions.all { it.reasons.isNotEmpty() })
    }

    @Test fun deterministicTieBreak() {
        val beats = listOf(listOf(c(0, "zeta", 5.0), c(0, "alfa", 5.0)))
        assertEquals(listOf("alfa"), solve(beats, Rules())!!.presets())
        assertEquals(solve(beats, Rules())!!.hash, solve(beats, Rules())!!.hash)
    }

    @Test fun beamFindsOptimumSmallCase() {
        // óptimo verificable a mano: presupuesto obliga a mezclar
        val beats =
            listOf(
                listOf(c(0, "a", 10.0, cost = 30), c(0, "b", 9.0, cost = 10)),
                listOf(c(1, "d", 10.0, cost = 30), c(1, "e", 9.0, cost = 10)),
                listOf(c(2, "f", 10.0, cost = 30), c(2, "g", 9.0, cost = 10)),
            )
        val plan = solve(beats, Rules(budget = 50))!!
        assertEquals(28.0, plan.totalScore, 1e-9) // 10+9+9 o 9+10+9...
        assertTrue(plan.totalCost <= 50)
    }

    @Test fun variantsDiverseAndValid() {
        val beats = (0..5).map { b -> (0..3).map { k -> c(b, "p${b}_$k", 10.0 - k) } }
        val variants = solveVariants(beats, Rules(), k = 3, minDistance = 3)
        assertEquals(3, variants.size)
        assertEquals(3, variants.map { it.hash }.distinct().size)
        for ((a, b) in variants.zipWithNext()) assertTrue(hamming(a, b) >= 1)
        assertTrue(variants.all { isValidPlan(it.chosen, Rules()) })
        assertTrue(variants[0].totalScore >= variants[1].totalScore)
    }

    @Test fun variantProfilesDedupAndLabels() {
        val beats =
            (0..3).map { b ->
                listOf(
                    c(b, "caro$b", 10.0, cost = 20, flash = 0.15),
                    c(b, "barato$b", 8.0, cost = 2),
                )
            }
        val profiles = solveVariantProfiles(beats, Rules())
        assertTrue(profiles.isNotEmpty())
        assertEquals(profiles.size, profiles.map { it.second.hash }.distinct().size)
        assertEquals("optimo", profiles.first().first)
    }

    @Test fun paretoFrontierNonDominated() {
        val beats = (0..3).map { b -> listOf(c(b, "caro$b", 10.0, cost = 20), c(b, "barato$b", 8.0, cost = 2)) }
        val frontier = paretoFrontier(beats, Rules())
        assertTrue(frontier.size >= 2)
        for (a in frontier) {
            for (b in frontier) {
                if (a !== b) {
                    assertFalse(
                        b.totalScore >= a.totalScore &&
                            b.totalCost <= a.totalCost &&
                            (b.totalScore > a.totalScore || b.totalCost < a.totalCost),
                    )
                }
            }
        }
    }

    @Test fun explainShowsRejections() {
        val beats = listOf(listOf(c(0, "pop", 9.0), c(0, "flash", 10.0, flash = 0.9), c(0, "wipe", 5.0)))
        val plan = solve(beats, Rules())!!
        val exp = explain(beats, Rules(), plan)
        assertEquals("pop", exp.beats[0].chosen!!.preset)
        assertEquals(1, exp.beats[0].rejected.size)
        assertEquals(
            ViolationCode.FLASH_BEAT,
            exp.beats[0]
                .rejected[0]
                .violations[0]
                .code,
        )
        assertEquals(listOf("wipe"), exp.beats[0].beatenByScore.map { it.preset })
        assertTrue(exp.summary.contains(plan.hash.take(12)))
    }

    @Test fun diagnoseEmptyBeat() {
        val beats = listOf(listOf(c(0, "x", 1.0, safe = false)), listOf(c(1, "y", 1.0)))
        val d = diagnose(beats, Rules())
        assertFalse(d.feasible)
        assertTrue(d.emptyBeats.containsKey(0))
        assertTrue(d.problems.any { it.contains("beat 0") })
    }

    @Test fun diagnoseBudgetTooLow() {
        val beats = listOf(listOf(c(0, "a", 1.0, cost = 50)), listOf(c(1, "b", 1.0, cost = 50)))
        val d = diagnose(beats, Rules(budget = 60))
        assertFalse(d.feasible)
        assertEquals(100, d.minPossibleCost)
    }

    @Test fun diagnoseRequiredMissing() {
        val d = diagnose(listOf(listOf(c(0, "a", 1.0))), Rules(requiredPresets = setOf("logo")))
        assertTrue(d.problems.any { it.contains("logo") })
    }

    @Test fun diagnoseFeasibleWhenOk() {
        val d = diagnose(listOf(listOf(c(0, "a", 1.0))), Rules())
        assertTrue(d.feasible)
        assertTrue(d.problems.isEmpty())
    }

    @Test fun suggestRelaxationsFindsFlash() {
        val beats = listOf(listOf(c(0, "flash", 10.0, flash = 0.9)))
        val suggestions = suggestRelaxations(beats, Rules())
        assertTrue(suggestions.any { it.contains("maxFlash") }, "$suggestions")
    }

    @Test fun suggestRelaxationsWhenAlreadyFeasible() {
        val s = suggestRelaxations(listOf(listOf(c(0, "a", 1.0))), Rules())
        assertTrue(s[0].contains("ya hay plan"))
    }

    @Test fun globalViolationsDetectsBadPlan() {
        val bad = listOf(c(0, "pop", 1.0), c(1, "pop", 1.0))
        assertFalse(isValidPlan(bad, Rules()))
        assertTrue(globalViolations(bad, Rules()).any { it.code == ViolationCode.REPEAT_ADJACENT })
    }

    @Test fun violationsForCodes() {
        val v = violationsFor(listOf(c(0, "a", 1.0, cost = 90)), c(1, "a", 1.0, cost = 90, flash = 0.9), Rules())
        val codes = v.map { it.code }.toSet()
        assertTrue(
            ViolationCode.BUDGET in codes &&
                ViolationCode.FLASH_BEAT in codes &&
                ViolationCode.REPEAT_ADJACENT in codes,
        )
    }

    @Test fun largeInstanceSolvesFastAndValid() {
        val beats =
            (0 until 30).map { b ->
                (0 until 8).map { k ->
                    c(
                        b,
                        "preset$k",
                        score = 10.0 - k + (b % 3) * 0.1,
                        flash = k * 0.02,
                        cost = k + 1,
                        cat = "cat${k % 3}",
                        energy = k / 7.0,
                    )
                }
            }
        val rules =
            Rules(
                budget = 120,
                maxTotalFlash = 1.5,
                cooldownBeats = 2,
                categoryMin = mapOf("cat0" to 3),
                energyArc = List(30) { it / 29.0 },
                energyArcWeight = 2.0,
            )
        val t0 = System.nanoTime()
        val plan = solve(beats, rules)!!
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(isValidPlan(plan.chosen, rules), "${globalViolations(plan.chosen, rules)}")
        assertTrue(ms < 5000, "tardó ${ms}ms")
        println("director 30x8: ${ms}ms score=${plan.totalScore} costo=${plan.totalCost}")
    }
}
