package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.core.CapacityExceeded
import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.QuotaExceeded
import com.rotalex.videostudio.core.engine.engine2.core.ReservationExpired
import com.rotalex.videostudio.core.engine.engine2.core.StateConflict
import com.rotalex.videostudio.core.engine.engine2.core.UnknownEntity

/**
 * Scheduler resource reservation (residue fix).
 *
 * Before this, the scheduler dispatched chunks and hoped the machine had
 * room: encode workers oversubscribed CPU, memory spikes swapped (which
 * also poisoned measurements), and one account could starve the rest.
 * Now a chunk only runs while holding a reservation over every resource it
 * needs, granted atomically against global capacity and per-account quota.
 *
 * Leases expire on logical time so a crashed worker cannot hold capacity
 * forever; expiry is explicit and observable.
 */

data class ResourceVector(
    val cpuSlots: Int = 0,
    val memoryBytes: Long = 0,
    val encodeSlots: Int = 0,
    val ioSlots: Int = 0,
    val gpuSlots: Int = 0,
) {
    // Components may go negative in intermediate arithmetic (free =
    // capacity - inUse); requests and capacities validate non-negativity
    // at their own boundaries via [isNonNegative].
    fun isNonNegative(): Boolean = cpuSlots >= 0 && memoryBytes >= 0 && encodeSlots >= 0 && ioSlots >= 0 && gpuSlots >= 0

    operator fun plus(other: ResourceVector): ResourceVector =
        ResourceVector(
            cpuSlots + other.cpuSlots,
            memoryBytes + other.memoryBytes,
            encodeSlots + other.encodeSlots,
            ioSlots + other.ioSlots,
            gpuSlots + other.gpuSlots,
        )

    operator fun minus(other: ResourceVector): ResourceVector =
        ResourceVector(
            cpuSlots - other.cpuSlots,
            memoryBytes - other.memoryBytes,
            encodeSlots - other.encodeSlots,
            ioSlots - other.ioSlots,
            gpuSlots - other.gpuSlots,
        )

    /** True when [other] fits inside this vector component-wise. */
    fun covers(other: ResourceVector): Boolean =
        cpuSlots >= other.cpuSlots &&
            memoryBytes >= other.memoryBytes &&
            encodeSlots >= other.encodeSlots &&
            ioSlots >= other.ioSlots &&
            gpuSlots >= other.gpuSlots

    fun isZero(): Boolean = cpuSlots == 0 && memoryBytes == 0L && encodeSlots == 0 && ioSlots == 0 && gpuSlots == 0

    /** First component where [other] exceeds this vector, for diagnostics. */
    fun firstShortfall(other: ResourceVector): Pair<String, Pair<Long, Long>>? =
        when {
            other.cpuSlots > cpuSlots -> "cpu_slots" to (other.cpuSlots.toLong() to cpuSlots.toLong())
            other.memoryBytes > memoryBytes -> "memory_bytes" to (other.memoryBytes to memoryBytes)
            other.encodeSlots > encodeSlots -> "encode_slots" to (other.encodeSlots.toLong() to encodeSlots.toLong())
            other.ioSlots > ioSlots -> "io_slots" to (other.ioSlots.toLong() to ioSlots.toLong())
            other.gpuSlots > gpuSlots -> "gpu_slots" to (other.gpuSlots.toLong() to gpuSlots.toLong())
            else -> null
        }

    fun scaled(factor: Int): ResourceVector {
        require(factor >= 0)
        return ResourceVector(
            cpuSlots * factor,
            memoryBytes * factor,
            encodeSlots * factor,
            ioSlots * factor,
            gpuSlots * factor,
        )
    }

    /** Utilization of [capacity] per component in [0,1]; 0 when capacity is 0. */
    fun utilizationOf(capacity: ResourceVector): Map<String, Double> =
        linkedMapOf(
            "cpu_slots" to ratio(cpuSlots.toLong(), capacity.cpuSlots.toLong()),
            "memory_bytes" to ratio(memoryBytes, capacity.memoryBytes),
            "encode_slots" to ratio(encodeSlots.toLong(), capacity.encodeSlots.toLong()),
            "io_slots" to ratio(ioSlots.toLong(), capacity.ioSlots.toLong()),
            "gpu_slots" to ratio(gpuSlots.toLong(), capacity.gpuSlots.toLong()),
        )

    private fun ratio(
        used: Long,
        total: Long,
    ): Double = if (total <= 0) 0.0 else used.toDouble() / total.toDouble()

    companion object {
        val ZERO = ResourceVector()
    }
}

enum class ReservationState { ACTIVE, RELEASED, EXPIRED }

data class Reservation(
    val id: String,
    val account: AccountId,
    val owner: String,
    val resources: ResourceVector,
    val grantedAt: LogicalTime,
    val expiresAt: LogicalTime,
    val state: ReservationState,
) {
    fun isLiveAt(now: LogicalTime): Boolean = state == ReservationState.ACTIVE && now < expiresAt

    fun remainingMillis(now: LogicalTime): Long = maxOf(0L, expiresAt - now)
}

data class ReservationRequest(
    val account: AccountId,
    val owner: String,
    val resources: ResourceVector,
    val leaseMillis: Long,
) {
    init {
        require(owner.isNotBlank())
        require(resources.isNonNegative()) { "requested resources must be >= 0" }
        require(leaseMillis > 0) { "lease must be positive" }
        require(!resources.isZero()) { "reservation of nothing is a bug" }
    }
}

sealed interface ReserveOutcome {
    data class Granted(
        val reservation: Reservation,
    ) : ReserveOutcome

    /** Not granted now; [retryAfterMillis] is a deterministic hint, not a promise. */
    data class Deferred(
        val reason: String,
        val blockingResource: String,
        val retryAfterMillis: Long,
    ) : ReserveOutcome

    data class Rejected(
        val error: com.rotalex.videostudio.core.engine.engine2.core.EngineError,
    ) : ReserveOutcome
}

/**
 * The reservation ledger. All operations take logical time; expiry is
 * applied lazily at each call so state is always consistent with `now`.
 */
class ReservationLedger(
    private val capacity: ResourceVector,
    private val perAccountQuota: Map<String, ResourceVector> = emptyMap(),
    private val defaultAccountQuota: ResourceVector? = null,
) {
    private val reservations = LinkedHashMap<String, Reservation>()
    private var sequence: Long = 0
    private var grantedTotal: Long = 0
    private var deferredTotal: Long = 0
    private var expiredTotal: Long = 0

    fun capacity(): ResourceVector = capacity

    fun quotaFor(account: AccountId): ResourceVector? = perAccountQuota[account.value] ?: defaultAccountQuota

    /** Resources currently held by live reservations (after expiring stale ones). */
    fun inUse(now: LogicalTime): ResourceVector {
        expireStale(now)
        return reservations.values
            .filter { it.state == ReservationState.ACTIVE }
            .fold(ResourceVector.ZERO) { acc, r -> acc + r.resources }
    }

    fun inUseBy(
        account: AccountId,
        now: LogicalTime,
    ): ResourceVector {
        expireStale(now)
        return reservations.values
            .filter { it.state == ReservationState.ACTIVE && it.account == account }
            .fold(ResourceVector.ZERO) { acc, r -> acc + r.resources }
    }

    fun available(now: LogicalTime): ResourceVector = capacity - inUse(now)

    fun tryReserve(
        request: ReservationRequest,
        now: LogicalTime,
    ): ReserveOutcome {
        expireStale(now)
        // A request that can never fit is rejected, not deferred forever.
        capacity.firstShortfall(request.resources)?.let { (resource, amounts) ->
            return ReserveOutcome.Rejected(CapacityExceeded(resource, amounts.first, amounts.second))
        }
        quotaFor(request.account)?.let { quota ->
            // Rejected only if the request alone can never fit the quota;
            // if it fits alone but not alongside current holdings, defer.
            quota.firstShortfall(request.resources)?.let { (resource, amounts) ->
                return ReserveOutcome.Rejected(
                    QuotaExceeded(request.account.value, resource, amounts.first, amounts.second),
                )
            }
            val held = inUseBy(request.account, now)
            val projected = held + request.resources
            quota.firstShortfall(projected)?.let { (resource, _) ->
                deferredTotal++
                return ReserveOutcome.Deferred(
                    reason = "account quota full for $resource",
                    blockingResource = resource,
                    retryAfterMillis = millisUntilNextExpiry(now),
                )
            }
        }
        val free = available(now)
        free.firstShortfall(request.resources)?.let { (resource, _) ->
            deferredTotal++
            return ReserveOutcome.Deferred(
                reason = "insufficient free $resource",
                blockingResource = resource,
                retryAfterMillis = millisUntilNextExpiry(now),
            )
        }
        sequence++
        val reservation =
            Reservation(
                id = Ids.sequential("res", sequence),
                account = request.account,
                owner = request.owner,
                resources = request.resources,
                grantedAt = now,
                expiresAt = now + request.leaseMillis,
                state = ReservationState.ACTIVE,
            )
        reservations[reservation.id] = reservation
        grantedTotal++
        return ReserveOutcome.Granted(reservation)
    }

    fun release(
        id: String,
        now: LogicalTime,
    ): Outcome<Reservation> {
        expireStale(now)
        val current = reservations[id] ?: return Outcome.err(UnknownEntity("reservation", id))
        return when (current.state) {
            ReservationState.RELEASED ->
                Outcome.err(StateConflict(id, "active", "released"))
            ReservationState.EXPIRED ->
                Outcome.err(ReservationExpired(id, current.expiresAt.millis, now.millis))
            ReservationState.ACTIVE -> {
                val updated = current.copy(state = ReservationState.RELEASED)
                reservations[id] = updated
                Outcome.ok(updated)
            }
        }
    }

    /** Extend a live lease; expired leases cannot be resurrected. */
    fun renew(
        id: String,
        extraMillis: Long,
        now: LogicalTime,
    ): Outcome<Reservation> {
        require(extraMillis > 0)
        expireStale(now)
        val current = reservations[id] ?: return Outcome.err(UnknownEntity("reservation", id))
        if (current.state != ReservationState.ACTIVE) {
            return Outcome.err(StateConflict(id, "active", current.state.name.lowercase()))
        }
        val updated = current.copy(expiresAt = current.expiresAt + extraMillis)
        reservations[id] = updated
        return Outcome.ok(updated)
    }

    fun get(
        id: String,
        now: LogicalTime,
    ): Reservation? {
        expireStale(now)
        return reservations[id]
    }

    fun liveReservations(now: LogicalTime): List<Reservation> {
        expireStale(now)
        return reservations.values
            .filter { it.state == ReservationState.ACTIVE }
            .sortedBy { it.id }
    }

    /** Expire stale leases; returns the reservations that just expired. */
    fun expireStale(now: LogicalTime): List<Reservation> {
        val expired = mutableListOf<Reservation>()
        for ((id, reservation) in reservations) {
            if (reservation.state == ReservationState.ACTIVE && now >= reservation.expiresAt) {
                val updated = reservation.copy(state = ReservationState.EXPIRED)
                reservations[id] = updated
                expired += updated
                expiredTotal++
            }
        }
        return expired
    }

    /** Drop terminal records older than [retentionMillis] to bound memory. */
    fun pruneTerminal(
        now: LogicalTime,
        retentionMillis: Long,
    ): Int {
        val before = reservations.size
        reservations.entries.removeAll { (_, r) ->
            r.state != ReservationState.ACTIVE && now - r.expiresAt > retentionMillis
        }
        return before - reservations.size
    }

    fun millisUntilNextExpiry(now: LogicalTime): Long {
        val next =
            reservations.values
                .filter { it.state == ReservationState.ACTIVE }
                .minOfOrNull { it.expiresAt.millis }
        return if (next == null) 0L else maxOf(0L, next - now.millis)
    }

    data class LedgerStats(
        val granted: Long,
        val deferred: Long,
        val expired: Long,
        val live: Int,
        val utilization: Map<String, Double>,
    )

    fun stats(now: LogicalTime): LedgerStats =
        LedgerStats(
            granted = grantedTotal,
            deferred = deferredTotal,
            expired = expiredTotal,
            live = liveReservations(now).size,
            utilization = inUse(now).utilizationOf(capacity),
        )

    fun render(now: LogicalTime): String =
        buildString {
            val s = stats(now)
            appendLine("reservations live=${s.live} granted=${s.granted} deferred=${s.deferred} expired=${s.expired}")
            for ((resource, util) in s.utilization) {
                appendLine("  $resource utilization=${"%.3f".format(util)}")
            }
            for (r in liveReservations(now)) {
                appendLine("  ${r.id} account=${r.account} owner=${r.owner} expires_in=${r.remainingMillis(now)}ms")
            }
        }
}

/**
 * Admission estimator: given a stream of pending requests, decide which
 * prefix can be admitted now without oversubscribing. Deterministic order:
 * caller supplies priority order; the estimator never reorders.
 */
object AdmissionEstimator {
    data class AdmissionPlan(
        val admitted: List<ReservationRequest>,
        val deferred: List<ReservationRequest>,
        val projectedUse: ResourceVector,
    )

    fun plan(
        pendingInPriorityOrder: List<ReservationRequest>,
        free: ResourceVector,
        accountHeadroom: (AccountId) -> ResourceVector?,
    ): AdmissionPlan {
        var remaining = free
        val admitted = mutableListOf<ReservationRequest>()
        val deferred = mutableListOf<ReservationRequest>()
        val accountUse = mutableMapOf<String, ResourceVector>()
        for (request in pendingInPriorityOrder) {
            val headroom = accountHeadroom(request.account)
            val accountProjected = (accountUse[request.account.value] ?: ResourceVector.ZERO) + request.resources
            val fitsGlobal = remaining.covers(request.resources)
            val fitsQuota = headroom == null || headroom.covers(accountProjected)
            if (fitsGlobal && fitsQuota) {
                admitted += request
                remaining -= request.resources
                accountUse[request.account.value] = accountProjected
            } else {
                deferred += request
            }
        }
        return AdmissionPlan(admitted, deferred, free - remaining)
    }
}
