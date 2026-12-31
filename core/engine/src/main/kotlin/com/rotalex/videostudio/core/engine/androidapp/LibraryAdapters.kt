package com.rotalex.videostudio.core.engine.androidapp

/**
 * Library adapter seams (libraries-first rule, 2026-12-30).
 *
 * Every capability that an existing Kotlin/KMP or AndroidX library already
 * solves sits behind a small interface owned by this package, with an
 * in-memory fake for tests. The Android shell provides the real
 * implementations; this package compiles and tests without any of them.
 * The research behind each choice (licence, maintenance, targets,
 * alternatives discarded) is declared in docs/numero-92.md. Nothing here
 * claims an integration that was not verified in this environment.
 *
 * Chosen libraries behind these seams:
 *  - Navigation: AndroidX Navigation 3 (app owns the back stack; our
 *    [NavState] is that stack) — Decompose is the documented fallback.
 *  - Background work: AndroidX WorkManager (constraints, unique work,
 *    expedited + foreground service for renders).
 *  - Persistence: Room (KMP since 2.7) for entities/outbox; DataStore
 *    Preferences for settings. SQLDelight documented as the alternative.
 *  - Networking: Ktor client + kotlinx.serialization.
 *  - Images: Coil 3 (KMP) for thumbnails/covers.
 *  - Playback/transcode: AndroidX Media3 (ExoPlayer + Transformer).
 *  - Async: kotlinx.coroutines Flow/StateFlow in the shell only.
 *  - DI: Koin (KMP) in the shell; this package takes constructor params.
 */

/** WorkManager seam: schedule/cancel unique work, observe by tag. */
public interface WorkScheduler {
    public fun enqueueUnique(
        spec: WorkRequestSpec,
        policy: UniqueWorkPolicy = UniqueWorkPolicy.KEEP,
    ): AppResult<Unit>

    public fun cancelUnique(uniqueName: String)

    public fun cancelByTag(tag: String)

    public fun scheduledNames(): Set<String>
}

/** In-memory WorkManager fake with KEEP/REPLACE/APPEND semantics. */
public class FakeWorkScheduler : WorkScheduler {
    private val scheduled = LinkedHashMap<String, WorkRequestSpec>()
    private val appendChains = HashMap<String, Int>()

    public val enqueueLog: MutableList<Pair<String, UniqueWorkPolicy>> = ArrayList()

    override fun enqueueUnique(
        spec: WorkRequestSpec,
        policy: UniqueWorkPolicy,
    ): AppResult<Unit> {
        enqueueLog += spec.uniqueName to policy
        return when (policy) {
            UniqueWorkPolicy.KEEP -> {
                if (scheduled.containsKey(spec.uniqueName)) {
                    ok(Unit) // kept existing, new request dropped
                } else {
                    scheduled[spec.uniqueName] = spec
                    ok(Unit)
                }
            }
            UniqueWorkPolicy.REPLACE -> {
                scheduled[spec.uniqueName] = spec
                ok(Unit)
            }
            UniqueWorkPolicy.APPEND, UniqueWorkPolicy.APPEND_OR_REPLACE -> {
                val chain = (appendChains[spec.uniqueName] ?: 0) + 1
                appendChains[spec.uniqueName] = chain
                scheduled["${spec.uniqueName}#$chain"] = spec
                ok(Unit)
            }
        }
    }

    override fun cancelUnique(uniqueName: String) {
        scheduled.remove(uniqueName)
        scheduled.keys.removeAll { it.startsWith("$uniqueName#") }
    }

    override fun cancelByTag(tag: String) {
        scheduled.entries.removeAll { tag in it.value.tags }
    }

    override fun scheduledNames(): Set<String> = scheduled.keys.toSet()

    public fun specFor(uniqueName: String): WorkRequestSpec? = scheduled[uniqueName]

    /** Simulates work finishing: removes it so KEEP can schedule again. */
    public fun complete(uniqueName: String) {
        scheduled.remove(uniqueName)
    }
}

/** Room/SQLDelight seam for the outbox and entity persistence. */
public interface OutboxRepository {
    public fun load(): Outbox

    public fun save(outbox: Outbox)

    public fun clearAccount(accountId: AccountId)
}

public class InMemoryOutboxRepository(
    initial: Outbox = Outbox(),
) : OutboxRepository {
    private var stored: Outbox = initial
    public var saveCount: Int = 0
        private set

    override fun load(): Outbox = stored

    override fun save(outbox: Outbox) {
        stored = outbox
        saveCount++
    }

    override fun clearAccount(accountId: AccountId) {
        stored = stored.withoutAccount(accountId)
    }
}

/** DataStore seam for settings. */
public interface SettingsRepository {
    public fun load(): AppSettings

    public fun save(settings: AppSettings)
}

public class InMemorySettingsRepository(
    initial: Map<String, String> = emptyMap(),
) : SettingsRepository {
    private var raw: Map<String, String> = initial

    override fun load(): AppSettings = SettingsCodec.decode(raw)

    override fun save(settings: AppSettings) {
        raw = SettingsCodec.encode(settings)
    }

    public fun rawSnapshot(): Map<String, String> = raw
}

/** Secure token storage seam (Keystore / EncryptedSharedPreferences). */
public interface TokenStore {
    public fun save(
        accountId: AccountId,
        accessToken: String,
        refreshToken: String,
    )

    public fun accessToken(accountId: AccountId): String?

    public fun refreshToken(accountId: AccountId): String?

    public fun clear(accountId: AccountId)

    public fun clearAll()
}

public class InMemoryTokenStore : TokenStore {
    private val tokens = HashMap<AccountId, Pair<String, String>>()

    override fun save(
        accountId: AccountId,
        accessToken: String,
        refreshToken: String,
    ) {
        tokens[accountId] = accessToken to refreshToken
    }

    override fun accessToken(accountId: AccountId): String? = tokens[accountId]?.first

    override fun refreshToken(accountId: AccountId): String? = tokens[accountId]?.second

    override fun clear(accountId: AccountId) {
        tokens.remove(accountId)
    }

    override fun clearAll() = tokens.clear()
}

/** HTTP seam (Ktor in the shell). Requests/responses are plain data. */
public data class HttpRequest(
    public val method: String,
    public val path: String,
    public val headers: Map<String, String> = emptyMap(),
    public val body: String? = null,
    public val idempotencyKey: String? = null,
) {
    public fun withAuth(accessToken: String): HttpRequest = copy(headers = headers + ("Authorization" to "Bearer $accessToken"))
}

public data class HttpResponse(
    public val status: Int,
    public val body: String = "",
    public val headers: Map<String, String> = emptyMap(),
) {
    public val isSuccess: Boolean get() = status in 200..299

    public fun toError(): AppError =
        when (status) {
            401 -> AppError.Unauthorized("token rejected")
            403 -> AppError.Forbidden("api")
            404 -> AppError.NotFound("resource", "")
            409 -> AppError.Conflict(body.take(200))
            429 -> AppError.Network(429, "rate limited")
            else -> AppError.Network(status, body.take(200))
        }
}

public interface HttpClient {
    public fun execute(request: HttpRequest): AppResult<HttpResponse>
}

/** Scriptable HTTP fake: queued responses, records every request. */
public class FakeHttpClient : HttpClient {
    public val requests: MutableList<HttpRequest> = ArrayList()
    private val scripted = ArrayDeque<AppResult<HttpResponse>>()
    public var fallback: AppResult<HttpResponse> = ok(HttpResponse(200, "{}"))

    public fun script(vararg responses: AppResult<HttpResponse>) {
        scripted.addAll(responses)
    }

    override fun execute(request: HttpRequest): AppResult<HttpResponse> {
        requests += request
        return if (scripted.isEmpty()) fallback else scripted.removeFirst()
    }
}

/**
 * API client policy over [HttpClient]: auth header injection, one refresh
 * retry on 401, idempotency keys on mutations. The refresh itself is a
 * callback so this stays synchronous and testable.
 */
public class ApiClient(
    private val http: HttpClient,
    private val tokenStore: TokenStore,
    private val accountId: AccountId,
    private val refreshTokens: () -> AppResult<String>,
) {
    public fun get(path: String): AppResult<HttpResponse> = executeWithAuth(HttpRequest(method = "GET", path = path))

    public fun post(
        path: String,
        body: String,
        idempotencyKey: String?,
    ): AppResult<HttpResponse> =
        executeWithAuth(
            HttpRequest(
                method = "POST",
                path = path,
                headers = mapOf("Content-Type" to "application/json"),
                body = body,
                idempotencyKey = idempotencyKey,
            ),
        )

    private fun executeWithAuth(request: HttpRequest): AppResult<HttpResponse> {
        val token =
            tokenStore.accessToken(accountId)
                ?: return err(AppError.Unauthorized("no access token"))
        val prepared =
            request.withAuth(token).let { req ->
                req.idempotencyKey?.let { key ->
                    req.copy(headers = req.headers + ("Idempotency-Key" to key))
                } ?: req
            }
        val first = http.execute(prepared)
        val response = first.valueOrNull() ?: return first
        if (response.status != 401) return first
        // One refresh + retry; a second 401 is a real sign-out.
        val refreshed = refreshTokens()
        val newToken =
            refreshed.valueOrNull()
                ?: return err(refreshed.errorOrNull() ?: AppError.Unauthorized("refresh failed"))
        return http.execute(prepared.withAuth(newToken))
    }

    /** Pushes a batch of outbox mutations; maps the reply to verdicts. */
    public fun pushMutations(mutations: List<Mutation>): AppResult<List<PushVerdict>> {
        if (mutations.isEmpty()) return ok(emptyList())
        val body =
            mutations.joinToString(prefix = "[", postfix = "]") { mutation ->
                """{"id":"${mutation.id.value}","kind":"${mutation.kind.name}",""" +
                    """"entityId":"${mutation.entityId}","baseVersion":${mutation.baseVersion},""" +
                    """"payload":${mutation.payload}}"""
            }
        val response = post("/sync/push", body, mutations.first().idempotencyKey)
        val httpResponse =
            response.valueOrNull()
                ?: return err(response.errorOrNull() ?: AppError.Internal("push failed"))
        if (!httpResponse.isSuccess) return err(httpResponse.toError())
        return ok(parsePushVerdicts(httpResponse.body, mutations))
    }

    /**
     * Minimal verdict parsing (the shell uses kotlinx.serialization with
     * the real DTOs; this keeps the fake-driven tests honest about shapes).
     * Expected items: {"id":"..","status":"acked|rejected|conflict",...}
     */
    internal fun parsePushVerdicts(
        body: String,
        mutations: List<Mutation>,
    ): List<PushVerdict> {
        val byId = mutations.associateBy { it.id.value }
        val verdicts = ArrayList<PushVerdict>()
        val itemPattern = Regex("\\{[^{}]*\"id\"\\s*:\\s*\"([^\"]+)\"[^{}]*\\}")
        for (match in itemPattern.findAll(body)) {
            val item = match.value
            val id = match.groupValues[1]
            val mutation = byId[id] ?: continue
            val status =
                Regex("\"status\"\\s*:\\s*\"([^\"]+)\"")
                    .find(item)
                    ?.groupValues
                    ?.get(1)
            val version =
                Regex("\"serverVersion\"\\s*:\\s*(\\d+)")
                    .find(item)
                    ?.groupValues
                    ?.get(1)
                    ?.toLongOrNull() ?: 0
            verdicts +=
                when (status) {
                    "acked" -> PushVerdict.Acked(mutation.id, version)
                    "conflict" -> PushVerdict.Conflict(mutation.id, version, item)
                    else ->
                        PushVerdict.Rejected(
                            mutation.id,
                            AppError.Network(null, "rejected by server"),
                        )
                }
        }
        // Mutations missing from the reply are treated as retryable failures.
        val seen =
            verdicts
                .map {
                    when (it) {
                        is PushVerdict.Acked -> it.id
                        is PushVerdict.Rejected -> it.id
                        is PushVerdict.Conflict -> it.id
                    }
                }.toSet()
        for (mutation in mutations) {
            if (mutation.id !in seen) {
                verdicts +=
                    PushVerdict.Rejected(
                        mutation.id,
                        AppError.Network(null, "missing verdict"),
                    )
            }
        }
        return verdicts
    }
}

/** Image loading seam (Coil 3 in the shell). */
public data class ImageRequest(
    public val uri: String,
    public val widthPx: Int,
    public val heightPx: Int,
    public val cacheKey: String,
)

public interface ImageLoader {
    public fun preload(request: ImageRequest)

    public fun evict(cacheKey: String)

    public fun memoryCacheBytes(): Long
}

public class FakeImageLoader : ImageLoader {
    public val preloaded: MutableList<ImageRequest> = ArrayList()
    private val cached = HashSet<String>()

    override fun preload(request: ImageRequest) {
        preloaded += request
        cached += request.cacheKey
    }

    override fun evict(cacheKey: String) {
        cached.remove(cacheKey)
    }

    override fun memoryCacheBytes(): Long = cached.size * 256L * Bytes.KB
}

/** Playback seam (Media3 ExoPlayer in the shell). */
public interface PlayerController {
    public fun load(
        uri: String,
        startMs: Long,
        autoplay: Boolean,
    )

    public fun play()

    public fun pause()

    public fun seekTo(positionMs: Long)

    public fun setSpeed(speed: Float)

    public fun setMuted(muted: Boolean)

    public fun release()

    public val state: PreviewState
}

public class FakePlayerController : PlayerController {
    override var state: PreviewState = PreviewState()
        private set
    public var loadedUri: String? = null
        private set
    public var released: Boolean = false
        private set

    override fun load(
        uri: String,
        startMs: Long,
        autoplay: Boolean,
    ) {
        loadedUri = uri
        released = false
        state =
            state.copy(
                positionMs = startMs,
                playback = if (autoplay) PlaybackState.PLAYING else PlaybackState.PAUSED,
            )
    }

    override fun play() {
        state = state.copy(playback = PlaybackState.PLAYING)
    }

    override fun pause() {
        state = state.copy(playback = PlaybackState.PAUSED)
    }

    override fun seekTo(positionMs: Long) {
        state = state.seekTo(positionMs)
    }

    override fun setSpeed(speed: Float) {
        state = state.copy(speed = speed.coerceIn(0.25f, 2.0f))
    }

    override fun setMuted(muted: Boolean) {
        state = state.copy(muted = muted)
    }

    override fun release() {
        released = true
        state = state.copy(playback = PlaybackState.STOPPED)
    }
}

/** Notification posting seam (NotificationManagerCompat in the shell). */
public interface NotificationPoster {
    public fun post(
        spec: NotificationSpec,
        silent: Boolean,
    )

    public fun cancel(notificationId: Int)

    public fun cancelAll()

    public fun ensureChannels(channels: List<NotificationChannelId>)
}

public class FakeNotificationPoster : NotificationPoster {
    public val posted: MutableList<Pair<NotificationSpec, Boolean>> = ArrayList()
    public val cancelled: MutableList<Int> = ArrayList()
    public var channelsEnsured: List<NotificationChannelId> = emptyList()
        private set

    override fun post(
        spec: NotificationSpec,
        silent: Boolean,
    ) {
        posted.removeAll { it.first.id == spec.id }
        posted += spec to silent
    }

    override fun cancel(notificationId: Int) {
        cancelled += notificationId
        posted.removeAll { it.first.id == notificationId }
    }

    override fun cancelAll() {
        posted.clear()
    }

    override fun ensureChannels(channels: List<NotificationChannelId>) {
        channelsEnsured = channels
    }
}

/** Clock seam for the shell; model code always receives time as a parameter. */
public interface Clock {
    public fun nowMs(): EpochMs
}

public class FixedClock(
    public var now: EpochMs,
) : Clock {
    override fun nowMs(): EpochMs = now

    public fun advance(deltaMs: Long) {
        now += deltaMs
    }
}

/**
 * Composition root description: which adapter implementation backs each
 * seam in production vs tests. Data, so the wiring is reviewable.
 */
public data class AdapterWiring(
    public val workScheduler: String,
    public val outboxRepository: String,
    public val settingsRepository: String,
    public val tokenStore: String,
    public val httpClient: String,
    public val imageLoader: String,
    public val player: String,
    public val notificationPoster: String,
) {
    public companion object {
        public val PRODUCTION: AdapterWiring =
            AdapterWiring(
                workScheduler = "AndroidX WorkManager",
                outboxRepository = "Room (KMP)",
                settingsRepository = "DataStore Preferences",
                tokenStore = "EncryptedSharedPreferences + Keystore",
                httpClient = "Ktor client (OkHttp engine)",
                imageLoader = "Coil 3",
                player = "AndroidX Media3 ExoPlayer",
                notificationPoster = "NotificationManagerCompat",
            )
        public val TEST: AdapterWiring =
            AdapterWiring(
                workScheduler = "FakeWorkScheduler",
                outboxRepository = "InMemoryOutboxRepository",
                settingsRepository = "InMemorySettingsRepository",
                tokenStore = "InMemoryTokenStore",
                httpClient = "FakeHttpClient",
                imageLoader = "FakeImageLoader",
                player = "FakePlayerController",
                notificationPoster = "FakeNotificationPoster",
            )
    }
}
