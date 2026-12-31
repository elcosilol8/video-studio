package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * Per-account usage accounting over CAS and render activity: storage by
 * density/kind, render frames, encode seconds, cache hit rate. The
 * numbers behind quotas, GC account budgets and factory reports — derived
 * from the same identity-exact metadata, never estimated.
 */

data class AccountUsage(
    val account: String,
    val storageBytes: Long,
    val entries: Int,
    val bytesByDensity: Map<String, Long>,
    val bytesByKind: Map<String, Long>,
    val framesStored: Long,
) {
    fun render(): String =
        "account=$account storage=${storageBytes}B entries=$entries frames=$framesStored " +
            "byDensity=$bytesByDensity byKind=$bytesByKind"
}

object UsageAccounting {
    fun perAccount(metas: List<CasEntryMeta>): List<AccountUsage> =
        metas
            .groupBy { it.key.components.account.value }
            .entries
            .sortedBy { it.key }
            .map { (account, entries) ->
                AccountUsage(
                    account = account,
                    storageBytes = entries.sumOf { it.sizeBytes },
                    entries = entries.size,
                    bytesByDensity =
                        entries
                            .groupBy {
                                it.key.components.density
                                    .bucket()
                            }.mapValues { (_, v) -> v.sumOf { it.sizeBytes } }
                            .toSortedMap(),
                    bytesByKind =
                        entries
                            .groupBy { it.key.components.kind.code }
                            .mapValues { (_, v) -> v.sumOf { it.sizeBytes } }
                            .toSortedMap(),
                    framesStored = entries.sumOf { it.key.components.frameCount },
                )
            }

    /** Storage growth between two snapshots, per account. */
    fun growth(
        before: List<CasEntryMeta>,
        after: List<CasEntryMeta>,
    ): Map<String, Long> {
        val beforeByAccount = perAccount(before).associate { it.account to it.storageBytes }
        val afterByAccount = perAccount(after).associate { it.account to it.storageBytes }
        val accounts = (beforeByAccount.keys + afterByAccount.keys).sorted()
        return accounts.associateWith { account ->
            (afterByAccount[account] ?: 0L) - (beforeByAccount[account] ?: 0L)
        }
    }

    /** Oldest entries per account: candidates for operator review. */
    fun oldestPerAccount(
        metas: List<CasEntryMeta>,
        now: LogicalTime,
        limit: Int,
    ): Map<String, List<CasEntryMeta>> =
        metas
            .groupBy { it.key.components.account.value }
            .mapValues { (_, entries) ->
                entries.sortedWith(compareBy({ it.lastAccessAt.millis }, { it.key.digest })).take(limit)
            }.toSortedMap()

    /** Dedup savings: bytes that would exist without content addressing. */
    fun dedupSavings(
        metas: List<CasEntryMeta>,
        totalPutBytes: Long,
    ): Long = maxOf(0L, totalPutBytes - metas.sumOf { it.sizeBytes })
}

/**
 * Render activity ledger: frames rendered/reused per account over time,
 * cache hit rate, and encode seconds. Append-only events, windowed sums.
 */
data class RenderActivity(
    val account: AccountId,
    val at: LogicalTime,
    val framesRendered: Long,
    val framesReused: Long,
    val encodeMillis: Long,
    val outputBytes: Long,
)

class ActivityLedger {
    private val events = mutableListOf<RenderActivity>()

    fun record(activity: RenderActivity) {
        events += activity
    }

    fun window(
        account: AccountId,
        from: LogicalTime,
        to: LogicalTime,
    ): List<RenderActivity> = events.filter { it.account == account && it.at >= from && it.at < to }

    data class Summary(
        val renders: Int,
        val framesRendered: Long,
        val framesReused: Long,
        val cacheHitRate: Double,
        val encodeSeconds: Double,
        val outputBytes: Long,
    )

    fun summarize(
        account: AccountId,
        from: LogicalTime,
        to: LogicalTime,
    ): Summary {
        val window = window(account, from, to)
        val rendered = window.sumOf { it.framesRendered }
        val reused = window.sumOf { it.framesReused }
        val total = rendered + reused
        return Summary(
            renders = window.size,
            framesRendered = rendered,
            framesReused = reused,
            cacheHitRate = if (total == 0L) 0.0 else reused.toDouble() / total,
            encodeSeconds = window.sumOf { it.encodeMillis } / 1000.0,
            outputBytes = window.sumOf { it.outputBytes },
        )
    }

    fun accounts(): List<String> = events.map { it.account.value }.distinct().sorted()
}
