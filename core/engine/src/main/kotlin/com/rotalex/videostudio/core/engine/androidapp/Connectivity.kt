package com.rotalex.videostudio.core.engine.androidapp

/**
 * Connectivity model: what the network looks like, what the app may do with
 * it, and how metered/roaming/data-saver constraints gate heavy work.
 * The Android shell feeds this from ConnectivityManager callbacks; the
 * policy decisions are pure functions of the state.
 */
public enum class Transport { WIFI, CELLULAR, ETHERNET, VPN, BLUETOOTH, NONE }

public sealed interface ConnectivityState {
    public data object Unknown : ConnectivityState

    public data class Offline(
        public val sinceMs: EpochMs = 0,
    ) : ConnectivityState

    public data class Online(
        public val transport: Transport,
        public val metered: Boolean,
        public val roaming: Boolean = false,
        public val validated: Boolean = true,
        public val downstreamKbps: Int? = null,
        public val upstreamKbps: Int? = null,
        public val sinceMs: EpochMs = 0,
    ) : ConnectivityState

    /** Captive portal: associated but not actually reaching the internet. */
    public data class CaptivePortal(
        public val transport: Transport,
    ) : ConnectivityState
}

public val ConnectivityState.isOnline: Boolean
    get() = this is ConnectivityState.Online && validated

public val ConnectivityState.isMetered: Boolean
    get() = (this as? ConnectivityState.Online)?.metered == true

/** User preferences that interact with connectivity. */
public data class NetworkPreferences(
    public val syncOnMetered: Boolean = true,
    public val uploadOnMetered: Boolean = false,
    public val downloadAssetsOnMetered: Boolean = false,
    public val renderUploadOnMetered: Boolean = false,
    public val allowRoaming: Boolean = false,
    public val dataSaverRespected: Boolean = true,
)

public enum class NetworkWorkKind {
    API_CALL,
    SYNC_PUSH,
    SYNC_PULL,
    ASSET_UPLOAD,
    ASSET_DOWNLOAD,
    RENDER_RESULT_UPLOAD,
    THUMBNAIL_FETCH,
    ANALYTICS,
}

public sealed interface NetworkDecision {
    public data object Allowed : NetworkDecision

    public data class Deferred(
        public val reason: String,
    ) : NetworkDecision

    public data class Blocked(
        public val reason: String,
    ) : NetworkDecision
}

/**
 * Decides whether a class of network work may run now. Small API calls and
 * sync pushes are allowed on metered links (they are tiny and user-visible);
 * bulk transfers wait for unmetered unless the user opted in.
 */
public fun networkDecision(
    state: ConnectivityState,
    prefs: NetworkPreferences,
    work: NetworkWorkKind,
    dataSaverOn: Boolean = false,
): NetworkDecision {
    val online =
        state as? ConnectivityState.Online
            ?: return NetworkDecision.Deferred("offline")
    if (!online.validated) return NetworkDecision.Deferred("network not validated")
    if (online.roaming && !prefs.allowRoaming && work != NetworkWorkKind.API_CALL) {
        return NetworkDecision.Deferred("roaming")
    }
    if (dataSaverOn && prefs.dataSaverRespected) {
        return when (work) {
            NetworkWorkKind.API_CALL, NetworkWorkKind.SYNC_PUSH -> NetworkDecision.Allowed
            else -> NetworkDecision.Deferred("data saver")
        }
    }
    if (!online.metered) return NetworkDecision.Allowed
    val allowedOnMetered =
        when (work) {
            NetworkWorkKind.API_CALL -> true
            NetworkWorkKind.SYNC_PUSH, NetworkWorkKind.SYNC_PULL -> prefs.syncOnMetered
            NetworkWorkKind.ASSET_UPLOAD -> prefs.uploadOnMetered
            NetworkWorkKind.ASSET_DOWNLOAD -> prefs.downloadAssetsOnMetered
            NetworkWorkKind.RENDER_RESULT_UPLOAD -> prefs.renderUploadOnMetered
            NetworkWorkKind.THUMBNAIL_FETCH -> true
            NetworkWorkKind.ANALYTICS -> false
        }
    return if (allowedOnMetered) {
        NetworkDecision.Allowed
    } else {
        NetworkDecision.Deferred("metered connection")
    }
}

/** Estimated transfer time; null when bandwidth is unknown. */
public fun estimateTransferMs(
    state: ConnectivityState,
    bytes: Long,
    upload: Boolean,
): Long? {
    val online = state as? ConnectivityState.Online ?: return null
    val kbps = if (upload) online.upstreamKbps else online.downstreamKbps
    if (kbps == null || kbps <= 0) return null
    // kbps -> bytes per second, with a conservative 80% efficiency factor.
    val bytesPerSecond = kbps * 1_000 / 8.0 * 0.8
    return (bytes / bytesPerSecond * 1_000).toLong()
}

/** Coarse quality bucket for adaptive behaviour (thumbnail size, prefetch). */
public enum class NetworkQuality { OFFLINE, POOR, FAIR, GOOD, EXCELLENT }

public fun networkQuality(state: ConnectivityState): NetworkQuality {
    val online = state as? ConnectivityState.Online ?: return NetworkQuality.OFFLINE
    if (!online.validated) return NetworkQuality.OFFLINE
    val down =
        online.downstreamKbps ?: return when (online.transport) {
            Transport.WIFI, Transport.ETHERNET -> NetworkQuality.GOOD
            Transport.CELLULAR -> NetworkQuality.FAIR
            else -> NetworkQuality.FAIR
        }
    return when {
        down < 400 -> NetworkQuality.POOR
        down < 2_000 -> NetworkQuality.FAIR
        down < 10_000 -> NetworkQuality.GOOD
        else -> NetworkQuality.EXCELLENT
    }
}

/**
 * Debounces flapping connectivity: a new state must be stable for
 * [stableMs] before the app reacts (avoids sync storms on weak Wi-Fi).
 * Pure: feed events with timestamps, ask what is effective now.
 */
public class ConnectivityDebouncer(
    private val stableMs: Long = 1_500,
    initial: ConnectivityState = ConnectivityState.Unknown,
) {
    public var effective: ConnectivityState = initial
        private set
    private var candidate: ConnectivityState? = null
    private var candidateSinceMs: EpochMs = 0

    /** Returns the effective state after observing [state] at [atMs]. */
    public fun observe(
        state: ConnectivityState,
        atMs: EpochMs,
    ): ConnectivityState {
        if (sameKind(state, effective)) {
            effective = state
            candidate = null
            return effective
        }
        val pending = candidate
        if (pending == null || !sameKind(state, pending)) {
            candidate = state
            candidateSinceMs = atMs
            // Going offline reacts immediately; coming online must prove stable.
            if (state is ConnectivityState.Offline) {
                effective = state
                candidate = null
            }
            return effective
        }
        if (atMs - candidateSinceMs >= stableMs) {
            effective = state
            candidate = null
        }
        return effective
    }

    public fun hasPendingCandidate(): Boolean = candidate != null

    private fun sameKind(
        a: ConnectivityState,
        b: ConnectivityState,
    ): Boolean =
        when {
            a is ConnectivityState.Online && b is ConnectivityState.Online ->
                a.transport == b.transport && a.metered == b.metered && a.validated == b.validated
            else -> a::class == b::class
        }
}

/** Tracks online/offline periods for diagnostics and sync scheduling. */
public data class ConnectivityHistory(
    public val transitions: List<Transition> = emptyList(),
    public val capacity: Int = 50,
) {
    public data class Transition(
        public val atMs: EpochMs,
        public val online: Boolean,
        public val transport: Transport,
    )

    public fun record(
        state: ConnectivityState,
        atMs: EpochMs,
    ): ConnectivityHistory {
        val online = state.isOnline
        val transport = (state as? ConnectivityState.Online)?.transport ?: Transport.NONE
        val last = transitions.lastOrNull()
        if (last != null && last.online == online && last.transport == transport) return this
        val next = transitions + Transition(atMs, online, transport)
        return copy(transitions = next.takeLast(capacity))
    }

    /** Fraction of [window] spent online, from recorded transitions. */
    public fun onlineFraction(window: TimeWindow): Double {
        if (window.durationMs <= 0) return 0.0
        var onlineMs = 0L
        var cursor = window.startMs
        var online = transitions.lastOrNull { it.atMs <= window.startMs }?.online ?: false
        for (transition in transitions) {
            if (transition.atMs <= window.startMs) continue
            if (transition.atMs >= window.endMs) break
            if (online) onlineMs += transition.atMs - cursor
            cursor = transition.atMs
            online = transition.online
        }
        if (online) onlineMs += window.endMs - cursor
        return onlineMs.toDouble() / window.durationMs
    }

    public fun flapCount(window: TimeWindow): Int = transitions.count { it.atMs in window.startMs until window.endMs }

    public fun isFlapping(
        window: TimeWindow,
        threshold: Int = 6,
    ): Boolean = flapCount(window) >= threshold
}

/**
 * Retry-After / rate-limit handling for API responses: parses the header
 * value (delta-seconds form) and combines it with local backoff.
 */
public fun retryAfterMs(
    headerValue: String?,
    nowMs: EpochMs,
): Long? {
    if (headerValue.isNullOrBlank()) return null
    val seconds = headerValue.trim().toLongOrNull()
    if (seconds != null) return (seconds * 1_000).coerceAtLeast(0)
    // HTTP-date form is intentionally not parsed in common code; the shell
    // converts it. Returning null falls back to local backoff.
    return null
}

public fun effectiveRetryDelayMs(
    attempt: Int,
    policy: BackoffPolicy,
    rng: SeededRng,
    retryAfterHeader: String?,
    nowMs: EpochMs,
): Long {
    val local = policy.delayMs(attempt, rng)
    val server = retryAfterMs(retryAfterHeader, nowMs) ?: return local
    return maxOf(local, server)
}
