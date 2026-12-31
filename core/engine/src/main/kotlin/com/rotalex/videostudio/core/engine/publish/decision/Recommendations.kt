package com.rotalex.videostudio.core.engine.publish.decision

import com.rotalex.videostudio.core.engine.publish.core.safeRatio
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregate
import com.rotalex.videostudio.core.engine.publish.metrics.RetentionAnalyzer
import com.rotalex.videostudio.core.engine.publish.metrics.RetentionCurve
import com.rotalex.videostudio.core.engine.publish.metrics.RetentionDiagnosis
import com.rotalex.videostudio.core.engine.publish.metrics.Stats

/**
 * The decision loop's recommendation engine plus the silent-vigilance policy.
 *
 * Rules are data with explicit predicates over an account snapshot, evaluated
 * in priority order, each carrying the action a human should take. Nothing
 * here auto-applies a change: the factory proposes, the creator decides, and
 * the decision is recorded in the DecisionLog with its evidence.
 */

enum class RecommendationPriority { HIGH, MEDIUM, LOW }

enum class RecommendationCategory {
    HOOK,
    RETENTION,
    ENGAGEMENT,
    GROWTH,
    CADENCE,
    TIMING,
    TOPIC,
    CAPTION,
    DATA,
    QUALITY,
    DISCOVERY,
    EXPERIMENT,
    BRAND,
    OPS,
}

/** Everything the rules may look at, computed once per evaluation. */
data class AccountSnapshot(
    val postsAnalyzed: Int = 0,
    val totalViews: Long = 0,
    val medianHookRetention: Double = -1.0,
    val medianCompletionRate: Double = -1.0,
    val midSagShare: Double = 0.0,
    val shareRate: Double = -1.0,
    val saveRate: Double = -1.0,
    val commentRate: Double = -1.0,
    val followConversion: Double = -1.0,
    val profileVisits: Long = 0,
    val nonFollowerViewShare: Double = -1.0,
    val longestGapDays: Int = 0,
    val postsPerWeek: Double = 0.0,
    val targetPostsPerWeek: Double = 0.0,
    val timingMeanScore: Double = -1.0,
    val topicFatigueScore: Double = 0.0,
    val bestTopicLift: Double = 1.0,
    val openSeriesCount: Int = 0,
    val averageHashtags: Double = 0.0,
    val recommendedHashtags: Int = 0,
    val ctaShare: Double = -1.0,
    val averageCaptionGraphemes: Double = 0.0,
    val viewsTrendRatio: Double = 1.0,
    val negativeFeedbackRate: Double = 0.0,
    val rewatchRate: Double = -1.0,
    val skipRate: Double = -1.0,
    val searchViewShare: Double = -1.0,
    val externalViewShare: Double = -1.0,
    val activeExperiments: Int = 0,
    val oldestExperimentDays: Int = 0,
    val coverConsistencyScore: Double = -1.0,
    val loudnessFailureShare: Double = 0.0,
    val medianApprovalWaitHours: Double = 0.0,
    val publishFailureRate: Double = 0.0,
    val openVerificationFindings: Int = 0,
)

data class RecommendationRule(
    val code: String,
    val priority: RecommendationPriority,
    val category: RecommendationCategory,
    val title: String,
    val action: String,
    val applies: (AccountSnapshot) -> Boolean,
)

data class Recommendation(
    val code: String,
    val priority: RecommendationPriority,
    val category: RecommendationCategory,
    val title: String,
    val action: String,
)

object RecommendationEngine {
    val rules: List<RecommendationRule> =
        listOf(
            RecommendationRule(
                code = "rec.hook.weak",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.HOOK,
                title = "Hook is losing viewers",
                action = "Open on the payoff; cut any intro before the first claim",
                applies = { ctx -> ctx.medianHookRetention in 0.0..0.55 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.hook.strong",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.HOOK,
                title = "Hook structure works",
                action = "Keep the current hook pattern; vary only the topic",
                applies = { ctx -> ctx.medianHookRetention >= 0.75 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.completion.low",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.RETENTION,
                title = "Completion rate is low",
                action = "Shorten videos or move the payoff before the midpoint",
                applies = { ctx -> ctx.medianCompletionRate in 0.0..0.25 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.completion.high",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.RETENTION,
                title = "Completion is strong",
                action = "Try slightly longer videos; the audience stays",
                applies = { ctx -> ctx.medianCompletionRate >= 0.6 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.mid.sag",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.RETENTION,
                title = "Mid-video sag detected",
                action = "Add a visual change or open loop at the typical drop point",
                applies = { ctx -> ctx.midSagShare >= 0.4 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.share.low",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.ENGAGEMENT,
                title = "Share rate is low",
                action = "Make one line quotable enough to send to a friend",
                applies = { ctx -> ctx.shareRate in 0.0..0.002 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.share.high",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.ENGAGEMENT,
                title = "Shares drive distribution",
                action = "Double down on shareable formats and series",
                applies = { ctx -> ctx.shareRate >= 0.01 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.save.low",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.ENGAGEMENT,
                title = "Save rate is low",
                action = "Add a checklist or summary frame worth saving",
                applies = { ctx -> ctx.saveRate in 0.0..0.002 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.comment.low",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.ENGAGEMENT,
                title = "Comments are scarce",
                action = "End with one specific question, not a generic CTA",
                applies = { ctx -> ctx.commentRate in 0.0..0.001 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.follow.conversion.low",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.GROWTH,
                title = "Profile visits do not convert",
                action = "Fix the profile promise: bio, pinned posts, cover grid",
                applies = { ctx -> ctx.followConversion in 0.0..0.02 && ctx.profileVisits >= 100 },
            ),
            RecommendationRule(
                code = "rec.nonfollower.low",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.GROWTH,
                title = "Reach stays inside followers",
                action = "Broaden topics/hooks for cold audiences; check search terms",
                applies = { ctx -> ctx.nonFollowerViewShare in 0.0..0.3 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.nonfollower.high",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.GROWTH,
                title = "Discovery is working",
                action = "Cold reach is healthy; keep hooks self-contained",
                applies = { ctx -> ctx.nonFollowerViewShare >= 0.7 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.cadence.gap",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.CADENCE,
                title = "Posting gaps detected",
                action = "Restore the cadence before changing anything else",
                applies = { ctx -> ctx.longestGapDays >= 4 },
            ),
            RecommendationRule(
                code = "rec.cadence.overload",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.CADENCE,
                title = "Posting above the quality cadence",
                action = "Cut volume; protect per-video quality",
                applies = { ctx -> ctx.postsPerWeek > ctx.targetPostsPerWeek * 1.5 && ctx.targetPostsPerWeek > 0 },
            ),
            RecommendationRule(
                code = "rec.cadence.under",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.CADENCE,
                title = "Posting below target cadence",
                action = "Add slots or batch-produce to reach the target",
                applies = { ctx -> ctx.postsPerWeek < ctx.targetPostsPerWeek * 0.6 && ctx.targetPostsPerWeek > 0 },
            ),
            RecommendationRule(
                code = "rec.timing.poor",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.TIMING,
                title = "Posts land in weak hours",
                action = "Move slots toward the learned best hours",
                applies = { ctx -> ctx.timingMeanScore in 0.0..0.5 && ctx.postsAnalyzed >= 10 },
            ),
            RecommendationRule(
                code = "rec.timing.good",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.TIMING,
                title = "Timing is well placed",
                action = "Keep the current slots",
                applies = { ctx -> ctx.timingMeanScore >= 0.8 && ctx.postsAnalyzed >= 10 },
            ),
            RecommendationRule(
                code = "rec.topic.fatigue",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.TOPIC,
                title = "Topic fatigue",
                action = "Rotate topics; the same theme is decaying",
                applies = { ctx -> ctx.topicFatigueScore >= 0.7 },
            ),
            RecommendationRule(
                code = "rec.topic.winner",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.TOPIC,
                title = "A topic outperforms",
                action = "Produce a series around the winning topic",
                applies = { ctx -> ctx.bestTopicLift >= 2.0 && ctx.postsAnalyzed >= 10 },
            ),
            RecommendationRule(
                code = "rec.series.incomplete",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.TOPIC,
                title = "Series left unfinished",
                action = "Finish open series before starting new ones",
                applies = { ctx -> ctx.openSeriesCount >= 2 },
            ),
            RecommendationRule(
                code = "rec.caption.hashtags",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.CAPTION,
                title = "Hashtag count above recommendation",
                action = "Trim hashtags to the platform's recommended range",
                applies = { ctx -> ctx.averageHashtags > ctx.recommendedHashtags && ctx.recommendedHashtags > 0 },
            ),
            RecommendationRule(
                code = "rec.caption.nocta",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.CAPTION,
                title = "Captions lack a call to action",
                action = "Add one specific CTA per caption",
                applies = { ctx -> ctx.ctaShare in 0.0..0.3 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.caption.long",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.CAPTION,
                title = "Captions are walls of text",
                action = "Break captions into hook, body and CTA lines",
                applies = { ctx -> ctx.averageCaptionGraphemes > 600 },
            ),
            RecommendationRule(
                code = "rec.views.flat",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.GROWTH,
                title = "Views are flat",
                action = "Change one variable: hook, topic or format; measure for two weeks",
                applies = { ctx -> ctx.viewsTrendRatio in 0.9..1.1 && ctx.postsAnalyzed >= 14 },
            ),
            RecommendationRule(
                code = "rec.views.declining",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.GROWTH,
                title = "Views are declining",
                action = "Audit recent changes; return to the last working format",
                applies = { ctx -> ctx.viewsTrendRatio < 0.7 && ctx.postsAnalyzed >= 14 },
            ),
            RecommendationRule(
                code = "rec.views.growing",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.GROWTH,
                title = "Views are growing",
                action = "Do not change the formula mid-growth; scale cadence carefully",
                applies = { ctx -> ctx.viewsTrendRatio > 1.5 && ctx.postsAnalyzed >= 14 },
            ),
            RecommendationRule(
                code = "rec.data.insufficient",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.DATA,
                title = "Not enough data to decide",
                action = "Publish consistently for two weeks before drawing conclusions",
                applies = { ctx -> ctx.postsAnalyzed < 5 },
            ),
            RecommendationRule(
                code = "rec.data.no_metrics",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.DATA,
                title = "Metrics are missing",
                action = "Reconnect metric ingestion; decisions are blind without it",
                applies = { ctx -> ctx.postsAnalyzed == 0 },
            ),
            RecommendationRule(
                code = "rec.negative.feedback",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.QUALITY,
                title = "Negative feedback is rising",
                action = "Review recent posts for clickbait or quality slips",
                applies = { ctx -> ctx.negativeFeedbackRate >= 0.01 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.rewatch.high",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.RETENTION,
                title = "Rewatch rate is high",
                action = "Loop-friendly endings work; keep designing for the loop",
                applies = { ctx -> ctx.rewatchRate >= 0.15 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.skip.high",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.HOOK,
                title = "Skip rate is high",
                action = "First frame must carry the whole promise",
                applies = { ctx -> ctx.skipRate >= 0.5 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.search.weak",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.DISCOVERY,
                title = "Search discovery is weak",
                action = "Put searchable terms in captions and on-screen text",
                applies = { ctx -> ctx.searchViewShare in 0.0..0.02 && ctx.totalViews >= 5000 },
            ),
            RecommendationRule(
                code = "rec.external.strong",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.DISCOVERY,
                title = "External shares are strong",
                action = "Make embeds/shares first-class: clean covers, clear titles",
                applies = { ctx -> ctx.externalViewShare >= 0.2 && ctx.totalViews >= 1000 },
            ),
            RecommendationRule(
                code = "rec.experiment.ready",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.EXPERIMENT,
                title = "Enough traffic to experiment",
                action = "Run one A/B test on hooks with the planned sample size",
                applies = { ctx -> ctx.totalViews >= 20000 && ctx.activeExperiments == 0 },
            ),
            RecommendationRule(
                code = "rec.experiment.stale",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.EXPERIMENT,
                title = "Experiment running too long",
                action = "Evaluate or stop the stale experiment",
                applies = { ctx -> ctx.oldestExperimentDays >= 30 },
            ),
            RecommendationRule(
                code = "rec.cover.inconsistent",
                priority = RecommendationPriority.LOW,
                category = RecommendationCategory.BRAND,
                title = "Covers are inconsistent",
                action = "Apply one cover template across the grid",
                applies = { ctx -> ctx.coverConsistencyScore in 0.0..0.5 && ctx.postsAnalyzed >= 9 },
            ),
            RecommendationRule(
                code = "rec.audio.loudness",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.QUALITY,
                title = "Loudness gate failures",
                action = "Fix the mix to the -14 LUFS target before publishing",
                applies = { ctx -> ctx.loudnessFailureShare >= 0.2 && ctx.postsAnalyzed >= 5 },
            ),
            RecommendationRule(
                code = "rec.approval.bottleneck",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.OPS,
                title = "Approvals are the bottleneck",
                action = "Batch approvals or move trusted formats to auto-approve",
                applies = { ctx -> ctx.medianApprovalWaitHours >= 12.0 },
            ),
            RecommendationRule(
                code = "rec.failure.rate",
                priority = RecommendationPriority.HIGH,
                category = RecommendationCategory.OPS,
                title = "Publish failures are frequent",
                action = "Fix the top failure code before adding volume",
                applies = { ctx -> ctx.publishFailureRate >= 0.1 && ctx.postsAnalyzed >= 10 },
            ),
            RecommendationRule(
                code = "rec.verification.findings",
                priority = RecommendationPriority.MEDIUM,
                category = RecommendationCategory.OPS,
                title = "Post-publish verification finds issues",
                action = "Fix caption/cover verification findings promptly",
                applies = { ctx -> ctx.openVerificationFindings >= 3 },
            ),
        )

    /**
     * Evaluates every rule and returns the firing ones, highest priority
     * first, capped so a report stays actionable instead of overwhelming.
     */
    fun recommend(
        snapshot: AccountSnapshot,
        maxRecommendations: Int = 8,
        disabledCodes: Set<String> = emptySet(),
    ): List<Recommendation> {
        require(maxRecommendations >= 1) { "maxRecommendations must be positive" }
        return rules
            .filter { it.code !in disabledCodes }
            .filter { rule -> runCatching { rule.applies(snapshot) }.getOrDefault(false) }
            .sortedWith(
                compareBy<RecommendationRule> { it.priority.ordinal }
                    .thenBy { it.category.ordinal }
                    .thenBy { it.code },
            ).take(maxRecommendations)
            .map { Recommendation(it.code, it.priority, it.category, it.title, it.action) }
    }

    fun byCategory(snapshot: AccountSnapshot): Map<RecommendationCategory, List<Recommendation>> =
        recommend(snapshot, maxRecommendations = rules.size).groupBy { it.category }
}

/** Builds an [AccountSnapshot] from aggregates and retention curves. */
object SnapshotBuilder {
    fun build(
        posts: List<MetricAggregate>,
        retentionCurves: List<RetentionCurve> = emptyList(),
        publishEpochSeconds: List<Long> = emptyList(),
        targetPostsPerWeek: Double = 0.0,
        nowEpochSecond: Long = 0,
    ): AccountSnapshot {
        val totalViews = posts.sumOf { it.views }.toLong()
        val diagnoses = retentionCurves.map { RetentionAnalyzer.diagnose(it) }
        val sortedPublishes = publishEpochSeconds.sorted()
        val longestGap =
            if (sortedPublishes.size < 2) {
                0
            } else {
                sortedPublishes.zipWithNext().maxOf { (a, b) -> ((b - a) / 86400).toInt() }
            }
        val windowDays =
            if (sortedPublishes.size < 2) {
                0.0
            } else {
                (sortedPublishes.last() - sortedPublishes.first()) / 86400.0
            }
        val postsPerWeek = if (windowDays > 0) sortedPublishes.size / windowDays * 7 else 0.0
        return AccountSnapshot(
            postsAnalyzed = posts.size,
            totalViews = totalViews,
            medianHookRetention =
                if (retentionCurves.isEmpty()) {
                    -1.0
                } else {
                    Stats.median(retentionCurves.map { it.hookRetention })
                },
            medianCompletionRate =
                if (posts.isEmpty()) {
                    -1.0
                } else {
                    Stats.median(posts.map { it.value("completion_rate") })
                },
            midSagShare =
                if (diagnoses.isEmpty()) {
                    0.0
                } else {
                    diagnoses.count { it == RetentionDiagnosis.MID_SAG }.toDouble() / diagnoses.size
                },
            shareRate = rate(posts, "shares", totalViews),
            saveRate = rate(posts, "saves", totalViews),
            commentRate = rate(posts, "comments", totalViews),
            followConversion =
                safeRatio(
                    posts.sumOf { it.value("follows") },
                    posts.sumOf { it.value("profile_visits") },
                ),
            profileVisits = posts.sumOf { it.value("profile_visits") }.toLong(),
            nonFollowerViewShare =
                if (posts.isEmpty()) {
                    -1.0
                } else {
                    Stats.mean(posts.map { it.value("non_follower_view_share") })
                },
            longestGapDays = longestGap,
            postsPerWeek = postsPerWeek,
            targetPostsPerWeek = targetPostsPerWeek,
            rewatchRate =
                if (posts.isEmpty()) {
                    -1.0
                } else {
                    Stats.mean(posts.map { it.value("rewatch_rate") })
                },
            skipRate =
                if (posts.isEmpty()) {
                    -1.0
                } else {
                    Stats.mean(posts.map { it.value("skip_rate") })
                },
            negativeFeedbackRate = rate(posts, "negative_feedback", totalViews),
            searchViewShare = rate(posts, "search_impressions", totalViews),
            externalViewShare = rate(posts, "external_views", totalViews),
        )
    }

    private fun rate(
        posts: List<MetricAggregate>,
        metricId: String,
        totalViews: Long,
    ): Double =
        if (totalViews <= 0) {
            -1.0
        } else {
            posts.sumOf { it.value(metricId) } / totalViews.toDouble()
        }

    /**
     * Topic fatigue: decay of median views across repeated posts on one
     * topic. 0 means fresh, 1 means the topic is exhausted.
     */
    fun topicFatigue(viewsByTopicInOrder: Map<String, List<Double>>): Double {
        val fatigues =
            viewsByTopicInOrder.values
                .filter { it.size >= 4 }
                .map { views ->
                    val firstHalf = Stats.median(views.take(views.size / 2))
                    val secondHalf = Stats.median(views.drop(views.size / 2))
                    if (firstHalf <= 0) {
                        0.0
                    } else {
                        (1.0 - secondHalf / firstHalf).coerceIn(0.0, 1.0)
                    }
                }
        return if (fatigues.isEmpty()) 0.0 else Stats.mean(fatigues)
    }

    /** Lift of the best topic's median views over the overall median. */
    fun bestTopicLift(viewsByTopic: Map<String, List<Double>>): Double {
        val all = viewsByTopic.values.flatten()
        if (all.size < 6) return 1.0
        val overall = Stats.median(all)
        if (overall <= 0) return 1.0
        val best =
            viewsByTopic.values
                .filter { it.size >= 3 }
                .maxOfOrNull { Stats.median(it) } ?: return 1.0
        return best / overall
    }

    /** Views trend: recent window median over the previous window median. */
    fun viewsTrendRatio(
        viewsInOrder: List<Double>,
        window: Int = 7,
    ): Double {
        if (viewsInOrder.size < window * 2) return 1.0
        val recent = Stats.median(viewsInOrder.takeLast(window))
        val previous = Stats.median(viewsInOrder.dropLast(window).takeLast(window))
        if (previous <= 0) return 1.0
        return recent / previous
    }
}

/**
 * Silent vigilance: watch metrics on a schedule and speak only when a
 * threshold is crossed. Zeroes are not reported; a quiet account stays quiet
 * until something actually happens.
 */
data class VigilancePolicy(
    val minViewsInWindow: Long = 20,
    val minInteractionsInWindow: Long = 1,
    val windowDays: Int = 7,
    val alertOnAnomaly: Boolean = true,
    val alertOnFailure: Boolean = true,
) {
    init {
        require(minViewsInWindow >= 0) { "minViewsInWindow must not be negative" }
        require(minInteractionsInWindow >= 0) { "minInteractionsInWindow must not be negative" }
        require(windowDays >= 1) { "windowDays must be positive" }
    }
}

data class VigilanceObservation(
    val viewsInWindow: Long,
    val interactionsInWindow: Long,
    val anomalyDetected: Boolean = false,
    val publishFailuresInWindow: Int = 0,
)

data class VigilanceVerdict(
    val shouldAlert: Boolean,
    val reasons: List<String>,
)

object Vigilance {
    fun evaluate(
        policy: VigilancePolicy,
        observation: VigilanceObservation,
    ): VigilanceVerdict {
        val reasons = mutableListOf<String>()
        if (observation.viewsInWindow >= policy.minViewsInWindow && policy.minViewsInWindow > 0) {
            reasons += "${observation.viewsInWindow} views in ${policy.windowDays}d " +
                "(threshold ${policy.minViewsInWindow})"
        }
        if (observation.interactionsInWindow >= policy.minInteractionsInWindow &&
            policy.minInteractionsInWindow > 0
        ) {
            reasons += "${observation.interactionsInWindow} interactions in ${policy.windowDays}d " +
                "(threshold ${policy.minInteractionsInWindow})"
        }
        if (policy.alertOnAnomaly && observation.anomalyDetected) {
            reasons += "metric anomaly detected"
        }
        if (policy.alertOnFailure && observation.publishFailuresInWindow > 0) {
            reasons += "${observation.publishFailuresInWindow} publish failure(s) in window"
        }
        return VigilanceVerdict(shouldAlert = reasons.isNotEmpty(), reasons = reasons)
    }
}

/** Content scoring for queue prioritisation before publishing. */
data class ContentScoreInputs(
    val hookStrength: Double,
    val topicRelevance: Double,
    val novelty: Double,
    val productionQuality: Double,
    val seriesContinuation: Boolean = false,
    val trendAlignment: Double = 0.5,
)

data class ContentScore(
    val total: Double,
    val components: Map<String, Double>,
    val grade: String,
)

object ContentScorer {
    /**
     * Weighted pre-publish score in [0, 1]. Weights are explicit and sum to
     * one; the hook dominates because distribution is decided in seconds.
     */
    fun score(inputs: ContentScoreInputs): ContentScore {
        val components =
            linkedMapOf(
                "hook" to clamp01(inputs.hookStrength) * 0.35,
                "topic" to clamp01(inputs.topicRelevance) * 0.20,
                "novelty" to clamp01(inputs.novelty) * 0.15,
                "quality" to clamp01(inputs.productionQuality) * 0.15,
                "trend" to clamp01(inputs.trendAlignment) * 0.10,
                "series" to if (inputs.seriesContinuation) 0.05 else 0.0,
            )
        val total = components.values.sum().coerceIn(0.0, 1.0)
        val grade =
            when {
                total >= 0.8 -> "publish first"
                total >= 0.6 -> "publish"
                total >= 0.4 -> "publish if slots are free"
                else -> "rework before publishing"
            }
        return ContentScore(total, components, grade)
    }

    fun rankQueue(items: Map<String, ContentScoreInputs>): List<Pair<String, ContentScore>> =
        items
            .map { (id, inputs) -> id to score(inputs) }
            .sortedWith(compareByDescending<Pair<String, ContentScore>> { it.second.total }.thenBy { it.first })

    private fun clamp01(value: Double): Double = value.coerceIn(0.0, 1.0)
}
