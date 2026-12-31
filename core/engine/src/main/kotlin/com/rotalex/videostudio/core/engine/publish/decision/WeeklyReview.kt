package com.rotalex.videostudio.core.engine.publish.decision

import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregate
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregator
import com.rotalex.videostudio.core.engine.publish.metrics.PeriodComparison
import com.rotalex.videostudio.core.engine.publish.metrics.RetentionCurve

/**
 * The weekly review: the decision loop's heartbeat. It assembles the week's
 * evidence (aggregates, comparison, retention diagnoses, recommendations,
 * experiment states, decisions due for review) into one structured review the
 * creator walks through, and turns accepted recommendations into recorded
 * decisions with a review date.
 */

data class WeeklyReview(
    val accountId: String,
    val weekStart: CivilDate,
    val aggregate: MetricAggregate,
    val comparison: PeriodComparison?,
    val recommendations: List<Recommendation>,
    val experimentEvaluations: List<ExperimentEvaluation>,
    val decisionsDueForReview: List<DecisionRecord>,
    val snapshot: AccountSnapshot,
) {
    val headline: String
        get() {
            val views = aggregate.views.toLong()
            val trend = comparison?.delta("views")?.relativeChange
            val trendText =
                when {
                    trend == null -> "no previous week to compare"
                    trend > 0.05 -> "views up ${(trend * 100).toInt()}% week over week"
                    trend < -0.05 -> "views down ${(-trend * 100).toInt()}% week over week"
                    else -> "views flat week over week"
                }
            return "$views views, $trendText, " +
                "${recommendations.count { it.priority == RecommendationPriority.HIGH }} " +
                "high-priority recommendation(s)"
        }
}

object WeeklyReviewBuilder {
    fun build(
        accountId: String,
        weekStart: CivilDate,
        currentWeekPosts: List<MetricAggregate>,
        previousWeekPosts: List<MetricAggregate>,
        retentionCurves: List<RetentionCurve> = emptyList(),
        publishEpochSeconds: List<Long> = emptyList(),
        targetPostsPerWeek: Double = 0.0,
        experimentEvaluations: List<ExperimentEvaluation> = emptyList(),
        decisionLog: DecisionLog = DecisionLog(),
        nowEpochSecond: Long = 0,
        zone: ZoneRules = ZoneRules.BUENOS_AIRES,
    ): WeeklyReview {
        val aggregate = MetricAggregator.combineAggregates(currentWeekPosts, accountId)
        val previous = MetricAggregator.combineAggregates(previousWeekPosts, "$accountId-prev")
        val comparison =
            if (previousWeekPosts.isEmpty()) {
                null
            } else {
                MetricAggregator.compare(previous, aggregate)
            }
        val snapshot =
            SnapshotBuilder
                .build(
                    posts = currentWeekPosts,
                    retentionCurves = retentionCurves,
                    publishEpochSeconds = publishEpochSeconds,
                    targetPostsPerWeek = targetPostsPerWeek,
                    nowEpochSecond = nowEpochSecond,
                ).copy(
                    viewsTrendRatio =
                        comparison
                            ?.delta("views")
                            ?.let { 1.0 + it.relativeChange } ?: 1.0,
                    activeExperiments =
                        experimentEvaluations.count {
                            it.verdict == ExperimentVerdict.INSUFFICIENT_DATA
                        },
                )
        return WeeklyReview(
            accountId = accountId,
            weekStart = weekStart,
            aggregate = aggregate,
            comparison = comparison,
            recommendations = RecommendationEngine.recommend(snapshot),
            experimentEvaluations = experimentEvaluations,
            decisionsDueForReview = decisionLog.dueForReview(nowEpochSecond),
            snapshot = snapshot,
        )
    }

    /**
     * Turns an accepted recommendation into a recorded decision with a
     * default two-week review horizon.
     */
    fun acceptRecommendation(
        review: WeeklyReview,
        recommendation: Recommendation,
        decidedAtEpochSecond: Long,
        reviewAfterDays: Long = 14,
    ): DecisionRecord =
        DecisionRecord(
            id = "dec-${review.accountId}-${recommendation.code}-$decidedAtEpochSecond",
            decidedAtEpochSecond = decidedAtEpochSecond,
            subject = recommendation.category.name.lowercase(),
            choice = recommendation.action,
            rationale = recommendation.title,
            evidenceSummary = review.headline,
            reviewAtEpochSecond = decidedAtEpochSecond + reviewAfterDays * 86400,
        )

    /** Renders the review as a checklist the creator can walk top to bottom. */
    fun renderChecklist(review: WeeklyReview): String {
        val builder = StringBuilder()
        builder.appendLine("Weekly review ${review.accountId} · week of ${review.weekStart}")
        builder.appendLine(review.headline)
        builder.appendLine()
        if (review.decisionsDueForReview.isNotEmpty()) {
            builder.appendLine("Decisions due for review:")
            for (decision in review.decisionsDueForReview) {
                builder.appendLine("- [ ] ${decision.subject}: ${decision.choice}")
            }
            builder.appendLine()
        }
        if (review.experimentEvaluations.isNotEmpty()) {
            builder.appendLine("Experiments:")
            for (evaluation in review.experimentEvaluations) {
                builder.appendLine("- ${evaluation.experimentId}: ${evaluation.verdict} — ${evaluation.explanation}")
            }
            builder.appendLine()
        }
        builder.appendLine("Recommendations:")
        if (review.recommendations.isEmpty()) {
            builder.appendLine("- none; keep the current plan")
        }
        for (recommendation in review.recommendations) {
            builder.appendLine(
                "- [ ] (${recommendation.priority.name.lowercase()}) " +
                    "${recommendation.title}: ${recommendation.action}",
            )
        }
        return builder.toString().trimEnd()
    }
}

/**
 * Guardrails that stop the loop from thrashing: one structural change at a
 * time, minimum observation windows, and a cooldown after a format change.
 */
data class ChangeGuardrails(
    val minDaysBetweenStructuralChanges: Int = 7,
    val maxConcurrentExperiments: Int = 2,
    val minPostsBeforeJudging: Int = 6,
) {
    init {
        require(minDaysBetweenStructuralChanges >= 0) { "cooldown must not be negative" }
        require(maxConcurrentExperiments >= 1) { "maxConcurrentExperiments must be positive" }
        require(minPostsBeforeJudging >= 1) { "minPostsBeforeJudging must be positive" }
    }

    fun canStartStructuralChange(
        lastChangeEpochSecond: Long?,
        nowEpochSecond: Long,
    ): Boolean {
        if (lastChangeEpochSecond == null) return true
        val elapsedDays = (nowEpochSecond - lastChangeEpochSecond) / 86400
        return elapsedDays >= minDaysBetweenStructuralChanges
    }

    fun canStartExperiment(activeExperiments: Int): Boolean = activeExperiments < maxConcurrentExperiments

    fun canJudge(postsSinceChange: Int): Boolean = postsSinceChange >= minPostsBeforeJudging

    /** Explains a blocked change instead of silently refusing. */
    fun blockReason(
        lastChangeEpochSecond: Long?,
        activeExperiments: Int,
        postsSinceChange: Int,
        nowEpochSecond: Long,
    ): String? =
        when {
            !canStartStructuralChange(lastChangeEpochSecond, nowEpochSecond) ->
                "structural change cooldown: wait " +
                    "${minDaysBetweenStructuralChanges - (nowEpochSecond - (lastChangeEpochSecond ?: nowEpochSecond)) / 86400} more day(s)"
            !canStartExperiment(activeExperiments) ->
                "already $activeExperiments active experiments (max $maxConcurrentExperiments)"
            !canJudge(postsSinceChange) ->
                "only $postsSinceChange posts since the last change (need $minPostsBeforeJudging to judge)"
            else -> null
        }
}
