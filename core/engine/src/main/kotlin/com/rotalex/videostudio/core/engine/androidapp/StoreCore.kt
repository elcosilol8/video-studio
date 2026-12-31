package com.rotalex.videostudio.core.engine.androidapp

/**
 * Unidirectional-data-flow store (MVI) as a pure model.
 *
 * Library decision (see docs/numero-92.md): Orbit MVI / MVIKotlin are good
 * KMP options, but the store contract the app needs is tiny — state,
 * intents, one-shot effects, middleware — and keeping it dependency-free in
 * common code lets the same reducers run on Android, desktop and in tests.
 * The Android shell binds this store to StateFlow/SharedFlow; nothing here
 * knows about coroutines. If the team later adopts Orbit, [Store] is the
 * seam: reducers and effects port unchanged.
 */

/** Result of reducing one intent: new state plus effects to perform. */
public data class Reduction<S, E>(
    public val state: S,
    public val effects: List<E> = emptyList(),
)

public fun interface Reducer<S, I, E> {
    public fun reduce(
        state: S,
        intent: I,
    ): Reduction<S, E>
}

/** Middleware may observe, transform or swallow intents before reduction. */
public interface Middleware<S, I, E> {
    public fun before(
        state: S,
        intent: I,
    ): I? = intent

    public fun after(
        previous: S,
        intent: I,
        reduction: Reduction<S, E>,
    ): Reduction<S, E> = reduction
}

/**
 * Synchronous, deterministic store. Effects are collected in an outbox the
 * shell drains; this keeps tests free of async machinery while the shell
 * maps effects onto real work (navigation, WorkManager, network).
 */
public class Store<S, I, E>(
    initialState: S,
    private val reducer: Reducer<S, I, E>,
    private val middlewares: List<Middleware<S, I, E>> = emptyList(),
    private val historyLimit: Int = 100,
) {
    public var state: S = initialState
        private set

    private val pendingEffects = ArrayDeque<E>()
    private val listeners = ArrayList<(S) -> Unit>()
    private val history = ArrayDeque<Pair<I, S>>()

    public var dispatchedCount: Long = 0
        private set
    public var swallowedCount: Long = 0
        private set

    public fun dispatch(intent: I): S {
        var current: I? = intent
        for (middleware in middlewares) {
            val next = current ?: break
            current = middleware.before(state, next)
        }
        if (current == null) {
            swallowedCount++
            return state
        }
        val previous = state
        var reduction = reducer.reduce(state, current)
        for (middleware in middlewares.asReversed()) {
            reduction = middleware.after(previous, current, reduction)
        }
        state = reduction.state
        pendingEffects.addAll(reduction.effects)
        dispatchedCount++
        history.addLast(current to state)
        while (history.size > historyLimit) history.removeFirst()
        if (state != previous) {
            listeners.toList().forEach { it(state) }
        }
        return state
    }

    public fun dispatchAll(intents: Iterable<I>): S {
        intents.forEach { dispatch(it) }
        return state
    }

    /** Drains one-shot effects in dispatch order. */
    public fun drainEffects(): List<E> {
        val out = pendingEffects.toList()
        pendingEffects.clear()
        return out
    }

    public fun peekEffects(): List<E> = pendingEffects.toList()

    public fun subscribe(listener: (S) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    /** Recent (intent, resulting state) pairs, oldest first. For debugging. */
    public fun recentHistory(): List<Pair<I, S>> = history.toList()

    /** Replaces state without dispatching (process-death restore). */
    public fun restore(restored: S) {
        state = restored
        pendingEffects.clear()
        history.clear()
        listeners.toList().forEach { it(state) }
    }
}

/** Logging middleware: records intent names, never payloads with user data. */
public class IntentLogMiddleware<S, I, E>(
    private val nameOf: (I) -> String,
    private val capacity: Int = 200,
) : Middleware<S, I, E> {
    private val entries = ArrayDeque<String>()

    public fun entries(): List<String> = entries.toList()

    override fun before(
        state: S,
        intent: I,
    ): I {
        entries.addLast(nameOf(intent))
        while (entries.size > capacity) entries.removeFirst()
        return intent
    }
}

/** Debounce-by-intent-key middleware: drops repeats inside a time window. */
public class ThrottleMiddleware<S, I, E>(
    private val keyOf: (I) -> String?,
    private val windowMs: Long,
    private val nowMs: () -> EpochMs,
) : Middleware<S, I, E> {
    private val lastSeen = HashMap<String, EpochMs>()

    override fun before(
        state: S,
        intent: I,
    ): I? {
        val key = keyOf(intent) ?: return intent
        val now = nowMs()
        val last = lastSeen[key]
        if (last != null && now - last < windowMs) return null
        lastSeen[key] = now
        return intent
    }
}
