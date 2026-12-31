package com.rotalex.videostudio.core.engine.factory

/**
 * In-memory quota engine: ledger + reservations. A render first reserves its
 * estimated minutes, then commits the actuals; abandoned reservations expire
 * so a crashed worker cannot leak quota forever. All decisions are pure
 * functions of (limits, ledger, reservations, now).
 */
class QuotaEngine(
    private val ids: IdFactory,
    val accountId: String,
    var limits: QuotaLimits,
    private val periodAnchorDay: Int = 1,
) {
    private val ledger = mutableListOf<QuotaLedgerEntry>()
    private val reservations = mutableMapOf<String, QuotaReservation>()

    fun periodFor(nowEpochSec: Long): TimeWindow = FactoryTime.anchoredPeriod(nowEpochSec, periodAnchorDay)

    fun ledgerEntries(): List<QuotaLedgerEntry> = ledger.toList()

    fun reservations(): List<QuotaReservation> = reservations.values.toList()

    private fun append(
        dimension: QuotaDimension,
        kind: LedgerEntryKind,
        amount: Long,
        actorUserId: String?,
        resourceId: String?,
        nowEpochSec: Long,
        note: String = "",
    ): QuotaLedgerEntry {
        val entry =
            QuotaLedgerEntry(
                id = ids.next(IdKind.QUOTA_LEDGER),
                accountId = accountId,
                dimension = dimension,
                kind = kind,
                amount = amount,
                actorUserId = actorUserId,
                resourceId = resourceId,
                atEpochSec = nowEpochSec,
                periodStartEpochSec = periodFor(nowEpochSec).startEpochSec,
                note = note,
            )
        ledger += entry
        return entry
    }

    /** Usage inside the current period for PERIOD dims; all-time for gauges. */
    fun used(
        dimension: QuotaDimension,
        nowEpochSec: Long,
    ): Long {
        val periodStart = periodFor(nowEpochSec).startEpochSec
        return ledger
            .filter { it.dimension == dimension }
            .filter {
                dimension.kind != QuotaKind.PERIOD ||
                    it.periodStartEpochSec == periodStart
            }.sumOf { it.signedAmount() }
            .coerceAtLeast(0)
    }

    fun reserved(
        dimension: QuotaDimension,
        nowEpochSec: Long,
    ): Long =
        reservations.values
            .filter { it.dimension == dimension && it.isActive(nowEpochSec) }
            .sumOf { it.amount }

    fun status(
        dimension: QuotaDimension,
        nowEpochSec: Long,
    ): QuotaStatus =
        QuotaStatus(
            dimension = dimension,
            limit = limits.limit(dimension),
            used = used(dimension, nowEpochSec),
            reserved = reserved(dimension, nowEpochSec),
            softThresholdPercent = limits.softThresholdPercent,
        )

    fun allStatuses(nowEpochSec: Long): List<QuotaStatus> = QuotaDimension.entries.map { status(it, nowEpochSec) }

    fun check(
        dimension: QuotaDimension,
        amount: Long,
        nowEpochSec: Long,
    ): FResult<QuotaStatus> {
        require(amount >= 0) { "amount must not be negative" }
        val current = status(dimension, nowEpochSec)
        return if (current.canConsume(amount)) {
            fOk(current)
        } else {
            fErr(
                FactoryErrorCode.QUOTA_EXCEEDED,
                "${dimension.displayName} quota exceeded: ${current.describe()}, " +
                    "requested ${dimension.format(amount)}",
            )
        }
    }

    fun consume(
        dimension: QuotaDimension,
        amount: Long,
        actorUserId: String?,
        resourceId: String?,
        nowEpochSec: Long,
        note: String = "",
    ): FResult<QuotaStatus> {
        val checked = check(dimension, amount, nowEpochSec)
        if (!checked.isOk) return fErr(checked.errorOrNull()!!.code, checked.errorOrNull()!!.message)
        append(dimension, LedgerEntryKind.CONSUME, amount, actorUserId, resourceId, nowEpochSec, note)
        return fOk(status(dimension, nowEpochSec))
    }

    /** Release gauge usage (deleted project frees its slot and storage). */
    fun release(
        dimension: QuotaDimension,
        amount: Long,
        actorUserId: String?,
        resourceId: String?,
        nowEpochSec: Long,
    ): QuotaStatus {
        val releasable = minOf(amount, used(dimension, nowEpochSec))
        if (releasable > 0) {
            append(dimension, LedgerEntryKind.RELEASE, releasable, actorUserId, resourceId, nowEpochSec)
        }
        return status(dimension, nowEpochSec)
    }

    fun reserve(
        dimension: QuotaDimension,
        amount: Long,
        resourceId: String?,
        nowEpochSec: Long,
        ttlSec: Long = 3_600,
    ): FResult<QuotaReservation> {
        require(amount > 0) { "reservation amount must be positive" }
        require(ttlSec > 0) { "reservation ttl must be positive" }
        val checked = check(dimension, amount, nowEpochSec)
        if (!checked.isOk) return fErr(checked.errorOrNull()!!.code, checked.errorOrNull()!!.message)
        val reservation =
            QuotaReservation(
                id = ids.next(IdKind.RESERVATION),
                accountId = accountId,
                dimension = dimension,
                amount = amount,
                resourceId = resourceId,
                createdAtEpochSec = nowEpochSec,
                expiresAtEpochSec = nowEpochSec + ttlSec,
            )
        reservations[reservation.id] = reservation
        append(dimension, LedgerEntryKind.RESERVE, amount, null, resourceId, nowEpochSec)
        return fOk(reservation)
    }

    fun commitReservation(
        reservationId: String,
        actualAmount: Long,
        actorUserId: String?,
        nowEpochSec: Long,
    ): FResult<QuotaStatus> {
        val reservation =
            reservations[reservationId]
                ?: return fErr(FactoryErrorCode.NOT_FOUND, "reservation not found")
        if (!reservation.isActive(nowEpochSec)) {
            return fErr(
                FactoryErrorCode.STATE_TRANSITION,
                "reservation is ${reservation.effectiveStatus(nowEpochSec)}",
            )
        }
        reservations[reservationId] = reservation.commit(actualAmount)
        append(
            reservation.dimension,
            LedgerEntryKind.COMMIT,
            actualAmount,
            actorUserId,
            reservation.resourceId,
            nowEpochSec,
        )
        return fOk(status(reservation.dimension, nowEpochSec))
    }

    fun releaseReservation(
        reservationId: String,
        nowEpochSec: Long,
    ): FResult<Unit> {
        val reservation =
            reservations[reservationId]
                ?: return fErr(FactoryErrorCode.NOT_FOUND, "reservation not found")
        if (!reservation.isActive(nowEpochSec)) {
            return fErr(
                FactoryErrorCode.STATE_TRANSITION,
                "reservation is ${reservation.effectiveStatus(nowEpochSec)}",
            )
        }
        reservations[reservationId] = reservation.release()
        append(
            reservation.dimension,
            LedgerEntryKind.EXPIRE,
            reservation.amount,
            null,
            reservation.resourceId,
            nowEpochSec,
            "released",
        )
        return fOk(Unit)
    }

    /** Sweeps expired reservations; returns how many were reclaimed. */
    fun sweepExpired(nowEpochSec: Long): Int {
        var swept = 0
        for ((id, reservation) in reservations.toMap()) {
            if (reservation.status == ReservationStatus.ACTIVE &&
                nowEpochSec >= reservation.expiresAtEpochSec
            ) {
                reservations[id] = reservation.copy(status = ReservationStatus.EXPIRED)
                append(
                    reservation.dimension,
                    LedgerEntryKind.EXPIRE,
                    reservation.amount,
                    null,
                    reservation.resourceId,
                    nowEpochSec,
                    "expired",
                )
                swept += 1
            }
        }
        return swept
    }

    /** Overage units beyond the limit for overage-allowed dimensions. */
    fun overage(
        dimension: QuotaDimension,
        nowEpochSec: Long,
    ): Long {
        val current = status(dimension, nowEpochSec)
        if (current.unlimited || !dimension.overageAllowed) return 0L
        return maxOf(0L, current.used - current.limit)
    }

    fun overageCharge(
        dimension: QuotaDimension,
        pricePerUnit: Money,
        nowEpochSec: Long,
    ): Money {
        val units = overage(dimension, nowEpochSec)
        return Money(pricePerUnit.minorUnits * units, pricePerUnit.currency)
    }

    data class QuotaAlert(
        val dimension: QuotaDimension,
        val percentUsed: Int,
        val thresholdPercent: Int,
        val message: String,
    )

    /** Alerts for thresholds crossed since [previousPercents] snapshot. */
    fun alerts(
        nowEpochSec: Long,
        thresholds: List<Int>,
        previousPercents: Map<QuotaDimension, Int>,
    ): List<QuotaAlert> {
        val result = mutableListOf<QuotaAlert>()
        for (dimension in QuotaDimension.entries) {
            val current = status(dimension, nowEpochSec)
            if (current.unlimited) continue
            val previous = previousPercents[dimension] ?: 0
            for (threshold in thresholds.sorted()) {
                if (previous < threshold && current.percentUsed >= threshold) {
                    result +=
                        QuotaAlert(
                            dimension,
                            current.percentUsed,
                            threshold,
                            "${dimension.displayName} at ${current.percentUsed}% " +
                                "(${current.describe()})",
                        )
                }
            }
        }
        return result
    }

    /**
     * Linear forecast: at the current daily burn rate inside the period,
     * when does the dimension hit its limit? Null when it will not.
     */
    fun forecastExhaustion(
        dimension: QuotaDimension,
        nowEpochSec: Long,
    ): Long? {
        val current = status(dimension, nowEpochSec)
        if (current.unlimited || current.isAtLimit) {
            return if (current.isAtLimit) nowEpochSec else null
        }
        val period = periodFor(nowEpochSec)
        val elapsed = nowEpochSec - period.startEpochSec
        if (elapsed <= 0 || current.used <= 0) return null
        val ratePerSec = current.used.toDouble() / elapsed
        if (ratePerSec <= 0.0) return null
        val secondsLeft = (current.remaining / ratePerSec).toLong()
        val exhaustion = nowEpochSec + secondsLeft
        return if (exhaustion < period.endEpochSec) exhaustion else null
    }

    fun usageByActor(
        dimension: QuotaDimension,
        nowEpochSec: Long,
    ): Map<String, Long> {
        val periodStart = periodFor(nowEpochSec).startEpochSec
        return ledger
            .filter { it.dimension == dimension && it.actorUserId != null }
            .filter {
                dimension.kind != QuotaKind.PERIOD || it.periodStartEpochSec == periodStart
            }.groupBy { it.actorUserId!! }
            .mapValues { (_, entries) -> entries.sumOf { it.signedAmount() } }
            .filterValues { it != 0L }
    }

    fun usageByResource(dimension: QuotaDimension): Map<String, Long> =
        ledger
            .filter { it.dimension == dimension && it.resourceId != null }
            .groupBy { it.resourceId!! }
            .mapValues { (_, entries) -> entries.sumOf { it.signedAmount() } }
            .filterValues { it != 0L }

    fun snapshot(nowEpochSec: Long): AccountUsageSnapshot =
        AccountUsageSnapshot(
            seats = used(QuotaDimension.SEATS, nowEpochSec).toInt(),
            projects = used(QuotaDimension.PROJECTS, nowEpochSec).toInt(),
            videosThisMonth = used(QuotaDimension.VIDEOS_PER_MONTH, nowEpochSec).toInt(),
            renderMinutesThisMonth = used(QuotaDimension.RENDER_MINUTES_PER_MONTH, nowEpochSec).toInt(),
            storageBytes = used(QuotaDimension.STORAGE_BYTES, nowEpochSec),
            templates = used(QuotaDimension.TEMPLATES, nowEpochSec).toInt(),
            concurrentRenders = reserved(QuotaDimension.CONCURRENT_RENDERS, nowEpochSec).toInt(),
            exportsThisMonth = used(QuotaDimension.EXPORTS_PER_MONTH, nowEpochSec).toInt(),
        )

    /** Administrative correction with a mandatory audit note. */
    fun adjust(
        dimension: QuotaDimension,
        delta: Long,
        actorUserId: String,
        nowEpochSec: Long,
        note: String,
    ): QuotaStatus {
        require(note.isNotBlank()) { "adjustments require a note" }
        if (delta >= 0) {
            append(dimension, LedgerEntryKind.ADJUST, delta, actorUserId, null, nowEpochSec, note)
        } else {
            append(
                dimension,
                LedgerEntryKind.RELEASE,
                -delta,
                actorUserId,
                null,
                nowEpochSec,
                note,
            )
        }
        return status(dimension, nowEpochSec)
    }
}
