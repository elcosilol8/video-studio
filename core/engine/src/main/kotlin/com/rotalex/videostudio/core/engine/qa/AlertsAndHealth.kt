package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs

/**
 * Local alerting, health checks and SLO accounting (number 98).
 *
 * Alerts are for the user's own machine (render queue stuck, disk filling,
 * error budget burning), so the engine favours precision over speed:
 * hysteresis bands stop flapping, `forMs` requires a condition to hold,
 * cooldowns cap notification rate, silence windows honour "not while I
 * sleep", and escalation raises severity when nobody acknowledges.
 * All evaluation is a pure function of (rule, samples, now).
 */

public enum class AlertState { INACTIVE, PENDING, FIRING, RESOLVED, SILENCED }

public data class AlertRule(
    val id: String,
    val metric: String,
    val threshold: Double,
    val comparison: Comparison = Comparison.GREATER_THAN,
    /** Condition must hold this long before firing. */
    val forMs: Long = 0L,
    /** Resolve only below threshold - hysteresis (for GREATER_THAN). */
    val hysteresis: Double = 0.0,
    val severity: Severity = Severity.HIGH,
    /** Minimum gap between notifications for this rule. */
    val cooldownMs: Long = 15 * 60_000L,
    /** Escalate one severity step after this long unacknowledged; 0 disables. */
    val escalateAfterMs: Long = 0L,
    val labels: Labels = emptyMap(),
    val summary: String = "",
) {
    public enum class Comparison { GREATER_THAN, LESS_THAN, GREATER_OR_EQUAL, LESS_OR_EQUAL }

    init {
        require(id.isNotBlank() && metric.isNotBlank()) { "rule id/metric required" }
        require(forMs >= 0 && cooldownMs >= 0 && hysteresis >= 0.0) { "negative timing/hysteresis" }
    }

    public fun breached(value: Double): Boolean =
        when (comparison) {
            Comparison.GREATER_THAN -> value > threshold
            Comparison.LESS_THAN -> value < threshold
            Comparison.GREATER_OR_EQUAL -> value >= threshold
            Comparison.LESS_OR_EQUAL -> value <= threshold
        }

    /** True once the value has retreated past the hysteresis band. */
    public fun cleared(value: Double): Boolean =
        when (comparison) {
            Comparison.GREATER_THAN, Comparison.GREATER_OR_EQUAL -> value <= threshold - hysteresis
            Comparison.LESS_THAN, Comparison.LESS_OR_EQUAL -> value >= threshold + hysteresis
        }
}

public data class AlertInstance(
    val ruleId: String,
    val state: AlertState,
    val severity: Severity,
    val value: Double,
    val sinceEpochMs: Long,
    val lastNotifiedEpochMs: Long = 0L,
    val acknowledged: Boolean = false,
    val labels: Labels = emptyMap(),
)

public data class AlertTransition(
    val ruleId: String,
    val from: AlertState,
    val to: AlertState,
    val atEpochMs: Long,
    val value: Double,
    val notify: Boolean,
    val severity: Severity,
)

/** Daily silence window in minutes-of-day, may wrap midnight. */
public data class SilenceWindow(
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
) {
    init {
        require(startMinuteOfDay in 0 until 1440 && endMinuteOfDay in 0 until 1440) {
            "minutes of day out of range"
        }
    }

    public fun contains(minuteOfDay: Int): Boolean =
        if (startMinuteOfDay <= endMinuteOfDay) {
            minuteOfDay in startMinuteOfDay until endMinuteOfDay
        } else {
            minuteOfDay >= startMinuteOfDay || minuteOfDay < endMinuteOfDay
        }
}

public class AlertEngine(
    private val silenceWindows: List<SilenceWindow> = emptyList(),
    /** Minutes offset from UTC for silence evaluation (e.g. -180 for ART). */
    private val utcOffsetMinutes: Int = -180,
) {
    private val rules = LinkedHashMap<String, AlertRule>()
    private val instances = mutableMapOf<String, AlertInstance>()
    private val pendingSince = mutableMapOf<String, Long>()
    private val history = mutableListOf<AlertTransition>()

    public fun addRule(rule: AlertRule) {
        require(rule.id !in rules) { "duplicate alert rule '${rule.id}'" }
        rules[rule.id] = rule
    }

    public fun ruleIds(): List<String> = rules.keys.toList()

    public fun instance(ruleId: String): AlertInstance? = instances[ruleId]

    public fun firing(): List<AlertInstance> = instances.values.filter { it.state == AlertState.FIRING }

    public fun history(): List<AlertTransition> = history.toList()

    public fun acknowledge(ruleId: String) {
        instances[ruleId]?.let { instances[ruleId] = it.copy(acknowledged = true) }
    }

    private fun isSilenced(
        nowEpochMs: Long,
        severity: Severity,
    ): Boolean {
        if (severity == Severity.CRITICAL) return false
        val minuteOfDay = (((nowEpochMs / 60_000L) + utcOffsetMinutes) % 1440 + 1440) % 1440
        return silenceWindows.any { it.contains(minuteOfDay.toInt()) }
    }

    /**
     * Evaluates one metric sample against its rule. Returns the transition
     * when the state changed (or a re-notification/escalation is due).
     */
    public fun evaluate(
        ruleId: String,
        value: Double,
        nowEpochMs: Long,
    ): AlertTransition? {
        val rule = requireNotNull(rules[ruleId]) { "unknown alert rule '$ruleId'" }
        val current = instances[ruleId]
        val currentState = current?.state ?: AlertState.INACTIVE
        val breached = rule.breached(value)
        val cleared = rule.cleared(value)

        fun transition(
            to: AlertState,
            notify: Boolean,
            severity: Severity = rule.severity,
        ): AlertTransition {
            val t = AlertTransition(ruleId, currentState, to, nowEpochMs, value, notify, severity)
            history += t
            return t
        }

        return when (currentState) {
            AlertState.INACTIVE, AlertState.RESOLVED -> {
                if (!breached) {
                    null
                } else if (rule.forMs > 0) {
                    pendingSince[ruleId] = nowEpochMs
                    instances[ruleId] =
                        AlertInstance(
                            ruleId,
                            AlertState.PENDING,
                            rule.severity,
                            value,
                            nowEpochMs,
                            labels = rule.labels,
                        )
                    transition(AlertState.PENDING, notify = false)
                } else {
                    fire(rule, value, nowEpochMs, currentState, ::transition)
                }
            }
            AlertState.PENDING -> {
                val since = pendingSince[ruleId] ?: nowEpochMs
                when {
                    cleared || !breached -> {
                        pendingSince.remove(ruleId)
                        instances[ruleId] =
                            AlertInstance(
                                ruleId,
                                AlertState.INACTIVE,
                                rule.severity,
                                value,
                                nowEpochMs,
                                labels = rule.labels,
                            )
                        transition(AlertState.INACTIVE, notify = false)
                    }
                    nowEpochMs - since >= rule.forMs -> {
                        pendingSince.remove(ruleId)
                        fire(rule, value, nowEpochMs, currentState, ::transition)
                    }
                    else -> {
                        instances[ruleId] = current!!.copy(value = value)
                        null
                    }
                }
            }
            AlertState.FIRING, AlertState.SILENCED -> {
                if (cleared) {
                    instances[ruleId] =
                        AlertInstance(
                            ruleId,
                            AlertState.RESOLVED,
                            rule.severity,
                            value,
                            nowEpochMs,
                            labels = rule.labels,
                        )
                    transition(AlertState.RESOLVED, notify = !isSilenced(nowEpochMs, rule.severity))
                } else {
                    val instance = current!!
                    val escalated =
                        rule.escalateAfterMs > 0 &&
                            !instance.acknowledged &&
                            nowEpochMs - instance.sinceEpochMs >= rule.escalateAfterMs &&
                            instance.severity.ordinal < Severity.CRITICAL.ordinal
                    val renotifyDue =
                        !instance.acknowledged &&
                            nowEpochMs - instance.lastNotifiedEpochMs >= rule.cooldownMs &&
                            !isSilenced(nowEpochMs, instance.severity)
                    when {
                        escalated -> {
                            val newSeverity = Severity.entries[instance.severity.ordinal + 1]
                            instances[ruleId] =
                                instance.copy(
                                    severity = newSeverity,
                                    value = value,
                                    lastNotifiedEpochMs = nowEpochMs,
                                )
                            transition(AlertState.FIRING, notify = true, severity = newSeverity)
                        }
                        renotifyDue -> {
                            instances[ruleId] =
                                instance.copy(
                                    value = value,
                                    lastNotifiedEpochMs = nowEpochMs,
                                )
                            transition(AlertState.FIRING, notify = true, severity = instance.severity)
                        }
                        else -> {
                            instances[ruleId] = instance.copy(value = value)
                            null
                        }
                    }
                }
            }
        }
    }

    private fun fire(
        rule: AlertRule,
        value: Double,
        nowEpochMs: Long,
        from: AlertState,
        transition: (AlertState, Boolean, Severity) -> AlertTransition,
    ): AlertTransition {
        val silenced = isSilenced(nowEpochMs, rule.severity)
        instances[rule.id] =
            AlertInstance(
                rule.id,
                if (silenced) AlertState.SILENCED else AlertState.FIRING,
                rule.severity,
                value,
                nowEpochMs,
                lastNotifiedEpochMs = if (silenced) 0L else nowEpochMs,
                labels = rule.labels,
            )
        val t =
            transition(
                if (silenced) AlertState.SILENCED else AlertState.FIRING,
                !silenced,
                rule.severity,
            )
        check(t.from == from) { "transition source mismatch" }
        return t
    }

    /** Evaluates many metrics at once; unknown metrics are ignored. */
    public fun evaluateAll(
        values: Map<String, Double>,
        nowEpochMs: Long,
    ): List<AlertTransition> =
        rules.values.mapNotNull { rule ->
            values[rule.metric]?.let { evaluate(rule.id, it, nowEpochMs) }
        }
}

/** Health of one dependency/component. */
public enum class HealthStatus { UP, DEGRADED, DOWN, UNKNOWN }

public data class HealthCheckResult(
    val name: String,
    val status: HealthStatus,
    val detail: String = "",
    val latencyMs: Double = 0.0,
    val checkedAtEpochMs: Long = 0L,
)

public data class HealthReport(
    val status: HealthStatus,
    val checks: List<HealthCheckResult>,
    val checkedAtEpochMs: Long,
) {
    public val isHealthy: Boolean get() = status == HealthStatus.UP
    public val downChecks: List<HealthCheckResult> get() = checks.filter { it.status == HealthStatus.DOWN }

    public fun toJson(): String =
        buildString {
            append("{\"status\":").append(JsonEscape.quoted(status.name))
            append(",\"checkedAt\":").append(checkedAtEpochMs)
            append(",\"checks\":[")
            checks.forEachIndexed { index, check ->
                if (index > 0) append(',')
                append("{\"name\":").append(JsonEscape.quoted(check.name))
                append(",\"status\":").append(JsonEscape.quoted(check.status.name))
                append(",\"detail\":").append(JsonEscape.quoted(check.detail))
                append(",\"latencyMs\":").append(QaMath.formatFixed(check.latencyMs, 3))
                append('}')
            }
            append("]}")
        }

    public fun toCheckResult(
        id: String = "health",
        title: String = "system health",
    ): CheckResult =
        when (status) {
            HealthStatus.UP -> CheckResult.pass(id, title)
            HealthStatus.DEGRADED ->
                CheckResult(
                    id,
                    title,
                    QaVerdict.WARN,
                    Severity.MEDIUM,
                    checks
                        .filter { it.status != HealthStatus.UP }
                        .joinToString("; ") { "${it.name}: ${it.status} ${it.detail}" },
                )
            HealthStatus.DOWN ->
                CheckResult.fail(
                    id,
                    title,
                    downChecks.joinToString("; ") { "${it.name}: ${it.detail}" },
                    Severity.CRITICAL,
                )
            HealthStatus.UNKNOWN ->
                CheckResult(
                    id,
                    title,
                    QaVerdict.WARN,
                    Severity.LOW,
                    "health unknown (no checks ran)",
                )
        }
}

/**
 * Health aggregation with criticality: a DOWN critical check downs the
 * whole report; a DOWN non-critical check only degrades it. Liveness
 * (process alive) and readiness (can accept work) are separate questions.
 */
public class HealthRegistry {
    private data class Entry(
        val name: String,
        val critical: Boolean,
        val readiness: Boolean,
        val probe: (nowEpochMs: Long) -> HealthCheckResult,
    )

    private val entries = LinkedHashMap<String, Entry>()

    public fun register(
        name: String,
        critical: Boolean = true,
        readiness: Boolean = true,
        probe: (nowEpochMs: Long) -> HealthCheckResult,
    ) {
        require(name !in entries) { "duplicate health check '$name'" }
        entries[name] = Entry(name, critical, readiness, probe)
    }

    public fun checkNames(): List<String> = entries.keys.toList()

    public fun runAll(nowEpochMs: Long): HealthReport {
        val results =
            entries.values.map { entry ->
                try {
                    entry.probe(nowEpochMs).copy(name = entry.name, checkedAtEpochMs = nowEpochMs)
                } catch (t: Throwable) {
                    HealthCheckResult(
                        entry.name,
                        HealthStatus.DOWN,
                        "probe threw ${t::class.simpleName}: ${t.message}",
                        checkedAtEpochMs = nowEpochMs,
                    )
                }
            }
        return HealthReport(aggregate(results), results, nowEpochMs)
    }

    /** Readiness: only readiness checks count; liveness is runAll's DOWN view. */
    public fun readiness(nowEpochMs: Long): HealthReport {
        val results =
            entries.values.filter { it.readiness }.map { entry ->
                try {
                    entry.probe(nowEpochMs).copy(name = entry.name, checkedAtEpochMs = nowEpochMs)
                } catch (t: Throwable) {
                    HealthCheckResult(
                        entry.name,
                        HealthStatus.DOWN,
                        "probe threw ${t::class.simpleName}",
                        checkedAtEpochMs = nowEpochMs,
                    )
                }
            }
        return HealthReport(aggregate(results), results, nowEpochMs)
    }

    private fun aggregate(results: List<HealthCheckResult>): HealthStatus {
        if (results.isEmpty()) return HealthStatus.UNKNOWN
        val criticalNames =
            entries.values
                .filter { it.critical }
                .map { it.name }
                .toSet()
        val criticalDown = results.any { it.name in criticalNames && it.status == HealthStatus.DOWN }
        if (criticalDown) return HealthStatus.DOWN
        val anyBad = results.any { it.status != HealthStatus.UP }
        return if (anyBad) HealthStatus.DEGRADED else HealthStatus.UP
    }

    public companion object {
        /** Disk-space probe factory: DEGRADED below [warnFreeBytes], DOWN below [downFreeBytes]. */
        public fun diskSpaceProbe(
            freeBytes: () -> Long,
            warnFreeBytes: Long = 5L * 1024 * 1024 * 1024,
            downFreeBytes: Long = 1L * 1024 * 1024 * 1024,
        ): (Long) -> HealthCheckResult =
            { now ->
                val free = freeBytes()
                val status =
                    when {
                        free < downFreeBytes -> HealthStatus.DOWN
                        free < warnFreeBytes -> HealthStatus.DEGRADED
                        else -> HealthStatus.UP
                    }
                HealthCheckResult(
                    "disk",
                    status,
                    "freeBytes=$free",
                    checkedAtEpochMs = now,
                )
            }

        /** Queue-depth probe: a render queue that only grows is a stuck worker. */
        public fun queueDepthProbe(
            depth: () -> Int,
            warnDepth: Int = 50,
            downDepth: Int = 200,
        ): (Long) -> HealthCheckResult =
            { now ->
                val current = depth()
                val status =
                    when {
                        current >= downDepth -> HealthStatus.DOWN
                        current >= warnDepth -> HealthStatus.DEGRADED
                        else -> HealthStatus.UP
                    }
                HealthCheckResult("queue", status, "depth=$current", checkedAtEpochMs = now)
            }
    }
}

/**
 * SLO / error-budget accounting over a rolling window of good/bad events.
 * Burn rate > 1 consumes budget faster than allowed; multi-window burn
 * (fast + slow) is the standard paging signal, computed here locally.
 */
public class SloTracker(
    public val name: String,
    public val targetFraction: Double,
    private val windowMs: Long,
) {
    init {
        require(targetFraction in 0.0..1.0 && targetFraction < 1.0) { "target must be in [0, 1)" }
        require(windowMs > 0) { "window must be positive" }
    }

    private data class Event(
        val atEpochMs: Long,
        val good: Boolean,
    )

    private val events = ArrayDeque<Event>()

    public fun record(
        good: Boolean,
        atEpochMs: Long,
    ) {
        events.addLast(Event(atEpochMs, good))
        prune(atEpochMs)
    }

    private fun prune(nowEpochMs: Long) {
        val cutoff = nowEpochMs - windowMs
        while (events.isNotEmpty() && events.first().atEpochMs < cutoff) {
            events.removeFirst()
        }
    }

    public fun totalEvents(nowEpochMs: Long): Int {
        prune(nowEpochMs)
        return events.size
    }

    public fun goodFraction(nowEpochMs: Long): Double {
        prune(nowEpochMs)
        if (events.isEmpty()) return 1.0
        return events.count { it.good }.toDouble() / events.size
    }

    public fun errorRate(nowEpochMs: Long): Double = 1.0 - goodFraction(nowEpochMs)

    /** Fraction of the error budget remaining, 1 = full, 0 = exhausted. */
    public fun budgetRemainingFraction(nowEpochMs: Long): Double {
        val allowedError = 1.0 - targetFraction
        if (allowedError <= 0.0) return 0.0
        return (1.0 - errorRate(nowEpochMs) / allowedError).coerceIn(-1.0, 1.0)
    }

    /** Burn rate over a sub-window: observed error rate / allowed error rate. */
    public fun burnRate(
        nowEpochMs: Long,
        subWindowMs: Long,
    ): Double {
        require(subWindowMs > 0) { "sub-window must be positive" }
        prune(nowEpochMs)
        val cutoff = nowEpochMs - subWindowMs
        val inWindow = events.filter { it.atEpochMs >= cutoff }
        if (inWindow.isEmpty()) return 0.0
        val observedError = inWindow.count { !it.good }.toDouble() / inWindow.size
        val allowedError = 1.0 - targetFraction
        return if (allowedError <= 0.0) 0.0 else observedError / allowedError
    }

    /**
     * Multi-window burn alert: page when both the fast window burns at
     * [fastBurn] and the slow window confirms at [slowBurn].
     */
    public fun burnAlert(
        nowEpochMs: Long,
        fastWindowMs: Long = 3_600_000L,
        slowWindowMs: Long = 21_600_000L,
        fastBurn: Double = 14.4,
        slowBurn: Double = 6.0,
    ): Boolean =
        burnRate(nowEpochMs, fastWindowMs) >= fastBurn &&
            burnRate(nowEpochMs, slowWindowMs) >= slowBurn

    public fun toCheckResult(nowEpochMs: Long): CheckResult {
        val remaining = budgetRemainingFraction(nowEpochMs)
        val measurement =
            Measurement(
                "errorBudgetRemaining",
                remaining,
                "",
                ">= 0",
                remaining >= 0.0,
            )
        return if (remaining >= 0.0) {
            CheckResult.pass("slo:$name", "SLO $name", listOf(measurement))
        } else {
            CheckResult.fail(
                "slo:$name",
                "SLO $name",
                "error budget exhausted: good fraction " +
                    "${QaMath.formatFixed(goodFraction(nowEpochMs), 4)} < target $targetFraction",
                Severity.HIGH,
                listOf(measurement),
            )
        }
    }
}

/**
 * Anomaly detection over a metric stream: EWMA z-score plus CUSUM for
 * sustained shifts. Declares warmup honestly (no verdicts before enough
 * samples) instead of alerting on the first data point.
 */
public class AnomalyDetector(
    private val alpha: Double = 0.1,
    private val zThreshold: Double = 4.0,
    private val warmupSamples: Int = 30,
    private val cusumSlack: Double = 0.5,
    private val cusumThreshold: Double = 5.0,
) {
    private val ewma = Ewma(alpha)
    private var cusumHigh = 0.0
    private var cusumLow = 0.0

    public data class Verdict(
        val anomalous: Boolean,
        val zScore: Double,
        val cusumHigh: Double,
        val cusumLow: Double,
        val warmedUp: Boolean,
        val reason: String,
    )

    public fun observe(value: Double): Verdict {
        val warmedUp = ewma.count >= warmupSamples
        val z = if (warmedUp) ewma.zScore(value) else 0.0
        if (warmedUp && ewma.stdDev > 0.0) {
            val standardised = (value - ewma.mean) / ewma.stdDev
            cusumHigh = maxOf(0.0, cusumHigh + standardised - cusumSlack)
            cusumLow = maxOf(0.0, cusumLow - standardised - cusumSlack)
        }
        val spike = warmedUp && abs(z) >= zThreshold
        val shift = warmedUp && (cusumHigh >= cusumThreshold || cusumLow >= cusumThreshold)
        val reason =
            when {
                !warmedUp -> "warming up (${ewma.count}/$warmupSamples)"
                spike -> "spike: z=${QaMath.formatFixed(z, 2)}"
                shift ->
                    "sustained shift: cusumHigh=${QaMath.formatFixed(cusumHigh, 2)} " +
                        "cusumLow=${QaMath.formatFixed(cusumLow, 2)}"
                else -> "normal"
            }
        // Update after judging so the sample does not mask itself; but do not
        // learn from spikes, or the baseline chases the anomaly.
        if (!spike) ewma.update(value)
        if (shift) {
            cusumHigh = 0.0
            cusumLow = 0.0
        }
        return Verdict(spike || shift, z, cusumHigh, cusumLow, warmedUp, reason)
    }

    public val baselineMean: Double get() = ewma.mean
    public val baselineStdDev: Double get() = ewma.stdDev
    public val samplesSeen: Long get() = ewma.count
}
