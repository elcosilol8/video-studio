package com.rotalex.videostudio.core.engine.design

/**
 * P0-P3 score for one video. The score is stored in the recipe as an input
 * metric for the improvement loop: comparable between variants of a video
 * and between accounts, because the weights are fixed here and versioned.
 */

/** Letter grade derived from the numeric score; bands are part of the metric. */
public enum class ScoreGrade { A, B, C, D, F }

/**
 * The score card: raw counts per severity, the weighted 0-100 score and the
 * grade. Waived findings do not penalize, but [waivedCount] stays visible
 * so a clean score bought with waivers reads differently from a clean
 * design.
 */
public data class ScoreCard(
    public val score: Int,
    public val grade: ScoreGrade,
    public val p0: Int,
    public val p1: Int,
    public val p2: Int,
    public val p3: Int,
    public val waivedCount: Int,
    public val rulesChecked: Int,
    public val rulesSkipped: Int,
    public val scoringVersion: Int = SCORING_VERSION,
) {
    public val totalActive: Int get() = p0 + p1 + p2 + p3

    /** One-line summary for recipe storage and reports, e.g. `87 (B) P0=0 P1=1 P2=2 P3=0 waived=1`. */
    public fun summaryLine(): String = "$score (${grade.name}) P0=$p0 P1=$p1 P2=$p2 P3=$p3 waived=$waivedCount"

    public companion object {
        /** Bump when weights or bands change, so stored scores stay comparable. */
        public const val SCORING_VERSION: Int = 1
    }
}

/** Grade bands: A >= 95, B >= 85, C >= 70, D >= 50, F below. Any P0 caps at D. */
public fun gradeFor(
    score: Int,
    p0Count: Int,
): ScoreGrade {
    val band =
        when {
            score >= 95 -> ScoreGrade.A
            score >= 85 -> ScoreGrade.B
            score >= 70 -> ScoreGrade.C
            score >= 50 -> ScoreGrade.D
            else -> ScoreGrade.F
        }
    return if (p0Count > 0 && band.ordinal < ScoreGrade.D.ordinal) ScoreGrade.D else band
}

/**
 * Computes the score from post-waiver findings. Penalties are per finding
 * (P0 40, P1 15, P2 5, P3 1) subtracted from 100 and floored at 0. Only
 * FAIL and WARN findings count; WAIVED findings are tallied separately.
 */
public fun computeScore(
    findings: List<Finding>,
    rulesChecked: Int,
    rulesSkipped: Int,
): ScoreCard {
    val active = findings.filter { it.status == FindingStatus.FAIL || it.status == FindingStatus.WARN }
    val counts =
        Severity.entries.associateWith { severity ->
            active.count { it.severity == severity }
        }
    val penalty = active.sumOf { it.severity.penaltyPoints }
    val score = (100 - penalty).coerceIn(0, 100)
    return ScoreCard(
        score = score,
        grade = gradeFor(score, counts.getValue(Severity.P0)),
        p0 = counts.getValue(Severity.P0),
        p1 = counts.getValue(Severity.P1),
        p2 = counts.getValue(Severity.P2),
        p3 = counts.getValue(Severity.P3),
        waivedCount = findings.count { it.status == FindingStatus.WAIVED },
        rulesChecked = rulesChecked,
        rulesSkipped = rulesSkipped,
    )
}

/** Per-scene active finding counts, for spotting which scene drags the score. */
public fun findingsByScene(findings: List<Finding>): Map<String, Int> =
    findings
        .filter { it.status == FindingStatus.FAIL || it.status == FindingStatus.WARN }
        .groupingBy { it.sceneId ?: "video" }
        .eachCount()
        .toList()
        .sortedByDescending { it.second }
        .toMap()

/**
 * Compares two score cards of the same scoring version. Returns a signed
 * delta of the numeric score, or null when versions differ and the numbers
 * are not comparable.
 */
public fun scoreDelta(
    before: ScoreCard,
    after: ScoreCard,
): Int? = if (before.scoringVersion != after.scoringVersion) null else after.score - before.score
