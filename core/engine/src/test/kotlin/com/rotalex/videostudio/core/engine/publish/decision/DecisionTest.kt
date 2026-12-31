package com.rotalex.videostudio.core.engine.publish.decision

import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.SeededRandom
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DecisionTest {
    private fun experiment() =
        Experiment(
            id = "exp-hook",
            hypothesis = "Payoff-first hooks retain better",
            variants = listOf(ExperimentVariant("control"), ExperimentVariant("payoff")),
            primaryMetricId = "completion_rate",
            minimumViewsPerVariant = 1000,
            startedAtEpochSecond = 1_800_000_000,
        )

    @Test
    fun `assignment is deterministic and balanced`() {
        val experiment = experiment()
        assertEquals(experiment.assign("video-1"), experiment.assign("video-1"))
        val counts =
            (1..10000)
                .map { experiment.assign("unit-$it").id }
                .groupingBy { it }
                .eachCount()
        assertTrue(counts.getValue("control") in 4600..5400, counts.toString())
        assertTrue(counts.getValue("payoff") in 4600..5400, counts.toString())
        val weighted =
            experiment().copy(
                variants = listOf(ExperimentVariant("a", 3.0), ExperimentVariant("b", 1.0)),
            )
        assertEquals(0.75, weighted.expectedShares().getValue("a"), 1e-9)
    }

    @Test
    fun `insufficient data never produces a winner`() {
        val evaluation =
            ExperimentEvaluator.evaluateConversion(
                experiment(),
                VariantOutcome("control", posts = 3, views = 100, successes = 1),
                VariantOutcome("payoff", posts = 3, views = 100, successes = 50),
            )
        assertEquals(ExperimentVerdict.INSUFFICIENT_DATA, evaluation.verdict)
        assertNull(evaluation.winningVariantId)
    }

    @Test
    fun `clear conversion difference wins`() {
        val evaluation =
            ExperimentEvaluator.evaluateConversion(
                experiment(),
                VariantOutcome("control", posts = 20, views = 10000, successes = 100),
                VariantOutcome("payoff", posts = 20, views = 10000, successes = 200),
            )
        assertEquals(ExperimentVerdict.VARIANT_WINS, evaluation.verdict)
        assertEquals("payoff", evaluation.winningVariantId)
        assertEquals(1.0, evaluation.relativeLift, 1e-9)
        val tie =
            ExperimentEvaluator.evaluateConversion(
                experiment(),
                VariantOutcome("control", posts = 20, views = 10000, successes = 100),
                VariantOutcome("payoff", posts = 20, views = 10000, successes = 102),
            )
        assertEquals(ExperimentVerdict.NO_DIFFERENCE, tie.verdict)
    }

    @Test
    fun `mean metric evaluation needs enough posts`() {
        val few =
            ExperimentEvaluator.evaluateMeanMetric(
                experiment(),
                VariantOutcome("control", 3, 5000, 0, metricValues = listOf(0.3, 0.31, 0.29)),
                VariantOutcome("payoff", 3, 5000, 0, metricValues = listOf(0.6, 0.61, 0.59)),
            )
        assertEquals(ExperimentVerdict.INSUFFICIENT_DATA, few.verdict)
        val enough =
            ExperimentEvaluator.evaluateMeanMetric(
                experiment(),
                VariantOutcome("control", 10, 5000, 0, metricValues = List(10) { 0.30 + it * 0.001 }),
                VariantOutcome("payoff", 10, 5000, 0, metricValues = List(10) { 0.45 + it * 0.001 }),
            )
        assertEquals(ExperimentVerdict.VARIANT_WINS, enough.verdict)
    }

    @Test
    fun `sample size planning is monotone in lift`() {
        val smallLift = SampleSizePlanner.viewsPerVariant(0.02, 0.10)
        val bigLift = SampleSizePlanner.viewsPerVariant(0.02, 0.50)
        assertTrue(smallLift > bigLift, "$smallLift vs $bigLift")
        assertTrue(bigLift in 1000..20000, "bigLift=$bigLift")
        assertEquals(1.959964, SampleSizePlanner.inverseNormalCdf(0.975), 0.001)
        assertEquals(0.0, SampleSizePlanner.inverseNormalCdf(0.5), 0.001)
        val days = SampleSizePlanner.daysToSample(10000, 2, viewsPerDay = 1000.0)
        assertEquals(20.0, days, 1e-9)
    }

    @Test
    fun `bandit explores untried arms first`() {
        val bandit =
            Bandit(
                listOf(BanditArm("a", pulls = 10, totalReward = 5.0), BanditArm("b")),
                BanditStrategy.UCB1,
            )
        assertEquals("b", bandit.choose(SeededRandom(1)).id)
    }

    @Test
    fun `ucb bandit converges to the better arm`() {
        val bandit =
            Bandit(
                listOf(BanditArm("good"), BanditArm("bad")),
                BanditStrategy.UCB1,
            )
        val random = SeededRandom(42)
        repeat(300) {
            val arm = bandit.choose(random)
            val successProbability = if (arm.id == "good") 0.8 else 0.2
            val success = random.nextBoolean(successProbability)
            bandit.record(arm.id, if (success) 1.0 else 0.0, success)
        }
        assertEquals("good", bandit.leader().id)
        assertTrue(bandit.arm("good").pulls > bandit.arm("bad").pulls * 2)
        assertTrue(bandit.estimatedRegret() >= 0.0)
    }

    @Test
    fun `thompson and epsilon greedy choose valid arms`() {
        for (strategy in BanditStrategy.entries) {
            val bandit =
                Bandit(
                    listOf(
                        BanditArm("a", pulls = 20, totalReward = 18.0, successes = 18, failures = 2),
                        BanditArm("b", pulls = 20, totalReward = 2.0, successes = 2, failures = 18),
                    ),
                    strategy,
                    epsilon = 0.0,
                )
            val picks = (1..50).map { bandit.choose(SeededRandom(it.toLong())).id }
            assertTrue(picks.count { it == "a" } >= 45, "$strategy picks: $picks")
        }
    }

    @Test
    fun `recommendations fire in priority order and cap`() {
        val snapshot =
            AccountSnapshot(
                postsAnalyzed = 20,
                totalViews = 50000,
                medianHookRetention = 0.4,
                medianCompletionRate = 0.2,
                longestGapDays = 6,
                viewsTrendRatio = 0.6,
            )
        val recommendations = RecommendationEngine.recommend(snapshot, maxRecommendations = 3)
        assertEquals(3, recommendations.size)
        assertTrue(recommendations.all { it.priority == RecommendationPriority.HIGH })
        val codes =
            RecommendationEngine
                .recommend(snapshot, maxRecommendations = 50)
                .map { it.code }
        assertTrue("rec.hook.weak" in codes)
        assertTrue("rec.cadence.gap" in codes)
        assertTrue("rec.views.declining" in codes)
        val disabled =
            RecommendationEngine.recommend(
                snapshot,
                maxRecommendations = 50,
                disabledCodes = setOf("rec.hook.weak"),
            )
        assertFalse(disabled.any { it.code == "rec.hook.weak" })
    }

    @Test
    fun `healthy account gets no high priority alarms`() {
        val snapshot =
            AccountSnapshot(
                postsAnalyzed = 30,
                totalViews = 100000,
                medianHookRetention = 0.8,
                medianCompletionRate = 0.65,
                shareRate = 0.02,
                nonFollowerViewShare = 0.8,
                timingMeanScore = 0.9,
                viewsTrendRatio = 1.8,
            )
        val recommendations = RecommendationEngine.recommend(snapshot, maxRecommendations = 50)
        assertFalse(
            recommendations.any { it.priority == RecommendationPriority.HIGH },
            recommendations.toString(),
        )
    }

    @Test
    fun `snapshot builder derives rates and gaps`() {
        val posts =
            (1..10).map { index ->
                MetricAggregate(
                    key = "p$index",
                    values =
                        mapOf(
                            "views" to 1000.0,
                            "shares" to 20.0,
                            "completion_rate" to 0.5,
                            "profile_visits" to 50.0,
                            "follows" to 5.0,
                        ),
                    snapshotCount = 1,
                )
            }
        val publishes = (0 until 10).map { it * 86400L } + listOf(20 * 86400L)
        val snapshot =
            SnapshotBuilder.build(
                posts = posts,
                publishEpochSeconds = publishes,
                targetPostsPerWeek = 7.0,
            )
        assertEquals(10000L, snapshot.totalViews)
        assertEquals(0.02, snapshot.shareRate, 1e-9)
        assertEquals(0.1, snapshot.followConversion, 1e-9)
        assertEquals(11, snapshot.longestGapDays)
        assertEquals(0.5, snapshot.medianCompletionRate, 1e-9)
    }

    @Test
    fun `topic fatigue and lift`() {
        val fatigue =
            SnapshotBuilder.topicFatigue(
                mapOf("same" to listOf(1000.0, 900.0, 300.0, 200.0)),
            )
        assertTrue(fatigue > 0.6, "fatigue=$fatigue")
        val fresh =
            SnapshotBuilder.topicFatigue(
                mapOf("new" to listOf(200.0, 300.0, 900.0, 1000.0)),
            )
        assertEquals(0.0, fresh, 1e-9)
        val lift =
            SnapshotBuilder.bestTopicLift(
                mapOf(
                    "winner" to listOf(900.0, 1000.0, 1100.0),
                    "other" to listOf(100.0, 120.0, 90.0, 110.0),
                ),
            )
        assertTrue(lift > 3.0, "lift=$lift")
        assertEquals(
            2.0,
            SnapshotBuilder.viewsTrendRatio(
                listOf(100.0, 100.0, 200.0, 200.0),
                window = 2,
            ),
            1e-9,
        )
    }

    @Test
    fun `vigilance stays silent below thresholds`() {
        val policy = VigilancePolicy(minViewsInWindow = 20, minInteractionsInWindow = 1)
        val quiet = Vigilance.evaluate(policy, VigilanceObservation(0, 0))
        assertFalse(quiet.shouldAlert)
        assertTrue(quiet.reasons.isEmpty())
        val views = Vigilance.evaluate(policy, VigilanceObservation(25, 0))
        assertTrue(views.shouldAlert)
        val interaction = Vigilance.evaluate(policy, VigilanceObservation(3, 1))
        assertTrue(interaction.shouldAlert)
        val failure =
            Vigilance.evaluate(
                policy,
                VigilanceObservation(0, 0, publishFailuresInWindow = 2),
            )
        assertTrue(failure.shouldAlert)
    }

    @Test
    fun `content scorer ranks the queue`() {
        val strong = ContentScoreInputs(0.9, 0.9, 0.8, 0.9, seriesContinuation = true)
        val weak = ContentScoreInputs(0.2, 0.3, 0.1, 0.4)
        assertTrue(ContentScorer.score(strong).total > ContentScorer.score(weak).total)
        assertEquals("publish first", ContentScorer.score(strong).grade)
        val ranked = ContentScorer.rankQueue(mapOf("weak" to weak, "strong" to strong))
        assertEquals("strong", ranked.first().first)
    }

    @Test
    fun `decision log tracks review dates`() {
        val log = DecisionLog()
        log.record(
            DecisionRecord(
                id = "d1",
                decidedAtEpochSecond = 1000,
                subject = "hook",
                choice = "payoff first",
                rationale = "retention",
                evidenceSummary = "20 posts",
                reviewAtEpochSecond = 2000,
            ),
        )
        assertEquals(1, log.dueForReview(2500).size)
        assertTrue(log.dueForReview(1500).isEmpty())
        assertEquals("payoff first", log.latestForSubject("hook")?.choice)
        assertThrows(IllegalArgumentException::class.java) {
            log.record(
                DecisionRecord("d1", 3000, "hook", "x", "y", "z"),
            )
        }
    }

    @Test
    fun `weekly review assembles evidence and checklist`() {
        val current =
            (1..7).map {
                MetricAggregate(
                    "p$it",
                    mapOf("views" to 2000.0, "completion_rate" to 0.4, "shares" to 30.0),
                    1,
                )
            }
        val previous =
            (1..7).map {
                MetricAggregate(
                    "q$it",
                    mapOf("views" to 1000.0, "completion_rate" to 0.4, "shares" to 10.0),
                    1,
                )
            }
        val review =
            WeeklyReviewBuilder.build(
                accountId = "acc-1",
                weekStart = CivilDate(2026, 12, 28),
                currentWeekPosts = current,
                previousWeekPosts = previous,
                targetPostsPerWeek = 7.0,
                nowEpochSecond = 1_800_000_000,
            )
        assertEquals(14000.0, review.aggregate.views)
        assertTrue(review.headline.contains("views up"), review.headline)
        val checklist = WeeklyReviewBuilder.renderChecklist(review)
        assertTrue(checklist.contains("Weekly review acc-1"))
        val recommendation =
            Recommendation(
                "rec.test",
                RecommendationPriority.HIGH,
                RecommendationCategory.HOOK,
                "Hook",
                "Open on payoff",
            )
        val decision =
            WeeklyReviewBuilder.acceptRecommendation(
                review,
                recommendation,
                decidedAtEpochSecond = 1_800_000_000,
            )
        assertEquals(1_800_000_000L + 14 * 86400, decision.reviewAtEpochSecond)
    }

    @Test
    fun `change guardrails explain blocks`() {
        val guardrails = ChangeGuardrails()
        assertTrue(guardrails.canStartStructuralChange(null, 1_800_000_000))
        assertFalse(guardrails.canStartStructuralChange(1_800_000_000, 1_800_000_000 + 86400))
        assertTrue(guardrails.canStartStructuralChange(1_800_000_000, 1_800_000_000 + 8 * 86400))
        val reason =
            guardrails.blockReason(
                lastChangeEpochSecond = 1_800_000_000,
                activeExperiments = 0,
                postsSinceChange = 10,
                nowEpochSecond = 1_800_000_000 + 86400,
            )
        assertTrue(reason!!.contains("cooldown"))
        assertNull(
            guardrails.blockReason(null, activeExperiments = 1, postsSinceChange = 10, nowEpochSecond = 0),
        )
    }
}
