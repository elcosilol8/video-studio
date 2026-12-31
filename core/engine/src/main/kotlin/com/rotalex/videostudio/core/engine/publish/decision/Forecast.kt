package com.rotalex.videostudio.core.engine.publish.decision

import com.rotalex.videostudio.core.engine.publish.core.safeRatio
import com.rotalex.videostudio.core.engine.publish.metrics.Stats
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Growth forecasting and goal tracking. Forecasts are deliberately humble:
 * log-linear trend with a prediction band, labelled as projection, and goal
 * pace computed from observed rates rather than wishes.
 */

data class ForecastPoint(
    val daysAhead: Int,
    val projected: Double,
    val lowBand: Double,
    val highBand: Double,
)

data class GrowthForecast(
    val metricId: String,
    val currentValue: Double,
    val dailyGrowthRate: Double,
    val points: List<ForecastPoint>,
    val basedOnDays: Int,
) {
    val isGrowing: Boolean get() = dailyGrowthRate > 0.001
    val isDeclining: Boolean get() = dailyGrowthRate < -0.001
}

object Forecaster {
    /**
     * Log-linear forecast from a daily series (oldest first). The band widens
     * with horizon using the residual spread, so long projections look as
     * uncertain as they are.
     */
    fun forecast(
        metricId: String,
        dailyValues: List<Double>,
        horizonDays: List<Int> = listOf(7, 30, 90),
    ): GrowthForecast {
        require(dailyValues.size >= 3) { "need at least 3 days to forecast" }
        require(horizonDays.all { it > 0 }) { "horizons must be positive" }
        val xs = dailyValues.indices.map { it.toDouble() }
        val ys = dailyValues.map { ln(max(it, 1.0)) }
        val slope = Stats.linearSlope(xs, ys)
        val intercept = Stats.mean(ys) - slope * Stats.mean(xs)
        val residuals =
            xs.indices.map { index ->
                ys[index] - (intercept + slope * xs[index])
            }
        val residualStd = Stats.stdDev(residuals)
        val lastDay = dailyValues.lastIndex.toDouble()
        val points =
            horizonDays.sorted().map { daysAhead ->
                val x = lastDay + daysAhead
                val projectedLog = intercept + slope * x
                val band = 1.96 * residualStd * kotlin.math.sqrt(1.0 + daysAhead / 30.0)
                ForecastPoint(
                    daysAhead = daysAhead,
                    projected = exp(projectedLog),
                    lowBand = exp(projectedLog - band),
                    highBand = exp(projectedLog + band),
                )
            }
        return GrowthForecast(
            metricId = metricId,
            currentValue = dailyValues.last(),
            dailyGrowthRate = exp(slope) - 1.0,
            points = points,
            basedOnDays = dailyValues.size,
        )
    }

    /** Days to reach [target] at the forecast growth rate; null if never. */
    fun daysToTarget(
        forecast: GrowthForecast,
        target: Double,
    ): Int? {
        if (forecast.currentValue >= target) return 0
        if (forecast.dailyGrowthRate <= 0.0) return null
        val days = ln(target / forecast.currentValue) / ln(1.0 + forecast.dailyGrowthRate)
        return kotlin.math.ceil(days).toInt()
    }
}

data class AccountGoal(
    val id: String,
    val metricId: String,
    val targetValue: Double,
    val deadlineEpochSecond: Long,
    val startedAtEpochSecond: Long,
    val startValue: Double,
)

data class GoalProgress(
    val goal: AccountGoal,
    val currentValue: Double,
    val progressRatio: Double,
    val paceRatio: Double,
    val projectedValueAtDeadline: Double,
    val onTrack: Boolean,
)

object GoalTracker {
    /**
     * Progress and pace: paceRatio compares actual progress against the
     * linear schedule; above 1 is ahead. Projection extrapolates the
     * observed daily rate to the deadline.
     */
    fun progress(
        goal: AccountGoal,
        currentValue: Double,
        nowEpochSecond: Long,
    ): GoalProgress {
        val totalSpan = maxOf(goal.deadlineEpochSecond - goal.startedAtEpochSecond, 1L)
        val elapsed = (nowEpochSecond - goal.startedAtEpochSecond).coerceIn(0L, totalSpan)
        val timeRatio = elapsed.toDouble() / totalSpan
        val valueSpan = goal.targetValue - goal.startValue
        val progressRatio =
            if (valueSpan == 0.0) {
                1.0
            } else {
                ((currentValue - goal.startValue) / valueSpan).coerceIn(0.0, 1.0)
            }
        val paceRatio = safeRatio(progressRatio, timeRatio)
        val elapsedDays = maxOf(elapsed / 86400.0, 1.0)
        val dailyRate = (currentValue - goal.startValue) / elapsedDays
        val remainingDays = maxOf((goal.deadlineEpochSecond - nowEpochSecond) / 86400.0, 0.0)
        val projected = currentValue + dailyRate * remainingDays
        return GoalProgress(
            goal = goal,
            currentValue = currentValue,
            progressRatio = progressRatio,
            paceRatio = paceRatio,
            projectedValueAtDeadline = projected,
            onTrack = projected >= goal.targetValue || progressRatio >= 1.0,
        )
    }
}
