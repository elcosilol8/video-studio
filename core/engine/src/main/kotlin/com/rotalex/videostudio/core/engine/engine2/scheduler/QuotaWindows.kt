package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.QuotaExceeded

/**
 * Rolling quota windows per account: renders/day, frames/day, bytes/day
 * style limits enforced over sliding windows (not calendar resets that
 * invite boundary bursts). Usage events are recorded with logical time;
 * checks are pure functions of the event history.
 */

enum class QuotaKind { RENDERS, FRAMES, ENCODE_SECONDS, STORAGE_BYTES, API_CALLS }

data class QuotaLimit(
    val kind: QuotaKind,
    val windowMillis: Long,
    val maxAmount: Long,
) {
    init {
        require(windowMillis > 0 && maxAmount >= 0)
    }
}

data class UsageEvent(
    val account: AccountId,
    val kind: QuotaKind,
    val amount: Long,
    val at: LogicalTime,
)

class QuotaWindows(
    private val limits: List<QuotaLimit>,
    private val perAccountLimits: Map<String, List<QuotaLimit>> = emptyMap(),
) {
    private val events = mutableListOf<UsageEvent>()

    private fun limitsFor(account: AccountId): List<QuotaLimit> = perAccountLimits[account.value] ?: limits

    /** Usage of [kind] by [account] inside the window ending at [now]. */
    fun usage(
        account: AccountId,
        kind: QuotaKind,
        windowMillis: Long,
        now: LogicalTime,
    ): Long =
        events
            .filter {
                it.account == account && it.kind == kind && it.at.millis > now.millis - windowMillis && it.at <= now
            }.sumOf { it.amount }

    /**
     * Check whether [amount] of [kind] fits every configured window.
     * Returns the first violated limit as a typed error.
     */
    fun check(
        account: AccountId,
        kind: QuotaKind,
        amount: Long,
        now: LogicalTime,
    ): Outcome<Unit> {
        for (limit in limitsFor(account).filter { it.kind == kind }) {
            val used = usage(account, kind, limit.windowMillis, now)
            if (used + amount > limit.maxAmount) {
                return Outcome.err(
                    QuotaExceeded(
                        account.value,
                        "${kind.name.lowercase()}/${limit.windowMillis}ms",
                        amount,
                        maxOf(0L, limit.maxAmount - used),
                    ),
                )
            }
        }
        return Outcome.ok(Unit)
    }

    /** Check and record atomically (single-threaded contract). */
    fun consume(
        account: AccountId,
        kind: QuotaKind,
        amount: Long,
        now: LogicalTime,
    ): Outcome<Unit> {
        val checked = check(account, kind, amount, now)
        if (checked is Outcome.Err) return checked
        events += UsageEvent(account, kind, amount, now)
        prune(now)
        return Outcome.ok(Unit)
    }

    fun record(
        account: AccountId,
        kind: QuotaKind,
        amount: Long,
        now: LogicalTime,
    ) {
        events += UsageEvent(account, kind, amount, now)
        prune(now)
    }

    /** Remaining headroom for the tightest window of [kind]. */
    fun headroom(
        account: AccountId,
        kind: QuotaKind,
        now: LogicalTime,
    ): Long? {
        val applicable = limitsFor(account).filter { it.kind == kind }
        if (applicable.isEmpty()) return null
        return applicable.minOf { limit ->
            limit.maxAmount - usage(account, kind, limit.windowMillis, now)
        }
    }

    /** When [amount] will fit again; null if it fits now or never can. */
    fun millisUntilFits(
        account: AccountId,
        kind: QuotaKind,
        amount: Long,
        now: LogicalTime,
    ): Long? {
        if (check(account, kind, amount, now).isOk) return 0L
        val applicable = limitsFor(account).filter { it.kind == kind }
        if (applicable.any { amount > it.maxAmount }) return null
        // Earliest time when enough old usage leaves every window: try each
        // event expiry as a candidate, in order.
        val candidates =
            events
                .filter { it.account == account && it.kind == kind }
                .flatMap { event -> applicable.map { limit -> event.at.millis + limit.windowMillis } }
                .filter { it > now.millis }
                .sorted()
        for (candidate in candidates) {
            if (check(account, kind, amount, LogicalTime(candidate)).isOk) {
                return candidate - now.millis
            }
        }
        return null
    }

    private fun prune(now: LogicalTime) {
        val maxWindow =
            (limits + perAccountLimits.values.flatten())
                .maxOfOrNull { it.windowMillis } ?: return
        events.removeAll { it.at.millis <= now.millis - maxWindow }
    }

    fun render(
        account: AccountId,
        now: LogicalTime,
    ): String =
        buildString {
            appendLine("quota account=$account")
            for (limit in limitsFor(account)) {
                val used = usage(account, limit.kind, limit.windowMillis, now)
                appendLine(
                    "  ${limit.kind} window=${limit.windowMillis}ms used=$used/${limit.maxAmount} " +
                        "headroom=${limit.maxAmount - used}",
                )
            }
        }

    companion object {
        /** Factory defaults: generous but bounded per account. */
        fun factoryDefaults(): QuotaWindows =
            QuotaWindows(
                listOf(
                    QuotaLimit(QuotaKind.RENDERS, 86_400_000, 200),
                    QuotaLimit(QuotaKind.FRAMES, 86_400_000, 200L * 3600),
                    QuotaLimit(QuotaKind.ENCODE_SECONDS, 86_400_000, 86_400),
                    QuotaLimit(QuotaKind.API_CALLS, 60_000, 600),
                ),
            )
    }
}
