package com.rotalex.videostudio.core.engine.publish.adapters

import com.rotalex.videostudio.core.engine.publish.core.CivilClock
import com.rotalex.videostudio.core.engine.publish.core.CivilDateTime
import com.rotalex.videostudio.core.engine.publish.core.FallbackCivilClock
import com.rotalex.videostudio.core.engine.publish.core.GapOverlapPolicy
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.distribution.PlatformPublisher
import com.rotalex.videostudio.core.engine.publish.distribution.PublishOutcome
import com.rotalex.videostudio.core.engine.publish.distribution.PublishRequest
import com.rotalex.videostudio.core.engine.publish.distribution.RemotePostSnapshot
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.reporting.JsonParser
import com.rotalex.videostudio.core.engine.publish.reporting.JsonValue
import com.rotalex.videostudio.core.engine.publish.reporting.asDouble
import com.rotalex.videostudio.core.engine.publish.reporting.asString
import com.rotalex.videostudio.core.engine.publish.reporting.escapeJson
import com.rotalex.videostudio.core.engine.publish.reporting.objField

/**
 * Library adapter ports (library-first rule, docs/numero-95.md).
 *
 * Where a maintained Kotlin/KMP library is the right tool, this package
 * defines the narrow interface it will sit behind, ships a tested fake, and
 * leaves the real binding to integration. Nothing here pretends an unverified
 * integration exists: the fakes are the tested surface in this delivery.
 *
 * - Civil time / IANA zones: kotlinx-datetime (JetBrains, Apache-2.0, KMP).
 * - HTTP to platform APIs: Ktor Client (JetBrains, Apache-2.0, KMP).
 * - JSON payloads/imports: kotlinx-serialization (JetBrains, Apache-2.0, KMP).
 */

/** HTTP port the platform publishers will use; Ktor binds here in production. */
interface HttpTransport {
    fun execute(request: HttpRequest): HttpResponse
}

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val idempotencyKey: String? = null,
) {
    init {
        require(method.isNotBlank()) { "method must not be blank" }
        require(url.startsWith("https://")) { "only https URLs are allowed: $url" }
    }

    /** Headers with credentials redacted, safe for logs and audit trails. */
    fun redactedHeaders(): Map<String, String> =
        headers.mapValues { (name, value) ->
            if (name.lowercase() in SENSITIVE_HEADERS) "•••" else value
        }

    companion object {
        val SENSITIVE_HEADERS: Set<String> =
            setOf(
                "authorization",
                "cookie",
                "x-api-key",
                "x-auth-token",
            )
    }
}

data class HttpResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    val isSuccess: Boolean get() = status in 200..299
    val isRetryableStatus: Boolean get() = status == 429 || status >= 500
}

/** Scripted HTTP fake: queued responses per URL prefix, calls recorded. */
class FakeHttpTransport : HttpTransport {
    private val scripted = mutableMapOf<String, ArrayDeque<HttpResponse>>()
    val calls = mutableListOf<HttpRequest>()

    fun script(
        urlPrefix: String,
        vararg responses: HttpResponse,
    ) {
        scripted.getOrPut(urlPrefix) { ArrayDeque() }.addAll(responses)
    }

    override fun execute(request: HttpRequest): HttpResponse {
        calls += request
        val queue =
            scripted.entries
                .filter { request.url.startsWith(it.key) }
                .maxByOrNull { it.key.length }
                ?.value
        return if (queue.isNullOrEmpty()) {
            HttpResponse(200, "{}")
        } else {
            queue.removeFirst()
        }
    }
}

/**
 * Generic publisher over [HttpTransport]: builds the platform request from a
 * [PublishRequest], classifies failures into the shared taxonomy, and parses
 * the success envelope. Each platform subclass supplies only its endpoint and
 * response field names; the flow (and its tests) is shared.
 */
abstract class HttpPlatformPublisher(
    override val platform: Platform,
    protected val transport: HttpTransport,
    protected val baseUrl: String,
) : PlatformPublisher {
    protected abstract val publishPath: String
    protected abstract val remoteIdField: String

    override fun publish(
        request: PublishRequest,
        nowEpochSecond: Long,
    ): PublishOutcome {
        val body = buildJsonBody(request)
        val response =
            transport.execute(
                HttpRequest(
                    method = "POST",
                    url = baseUrl + publishPath,
                    headers = mapOf("Content-Type" to "application/json"),
                    body = body,
                    idempotencyKey = request.idempotencyKey,
                ),
            )
        if (!response.isSuccess) {
            val error =
                com.rotalex.videostudio.core.engine.publish.distribution
                    .PublishErrors
                    .classify(response.status, response.body)
            return PublishOutcome.Failed(error, response.body.take(500))
        }
        val remoteId =
            extractJsonString(response.body, remoteIdField)
                ?: return PublishOutcome.Failed(
                    com.rotalex.videostudio.core.engine.publish.distribution
                        .PublishErrors
                        .of("unknown"),
                    "success response without $remoteIdField",
                )
        return PublishOutcome.Published(
            remotePostId = remoteId,
            remoteUrl = extractJsonString(response.body, "url"),
            publishedEpochSecond = nowEpochSecond,
        )
    }

    override fun fetchSnapshot(remotePostId: String): RemotePostSnapshot? {
        val response =
            transport.execute(
                HttpRequest("GET", "$baseUrl/posts/$remotePostId"),
            )
        if (!response.isSuccess) return null
        return RemotePostSnapshot(
            remotePostId = remotePostId,
            captionText = extractJsonString(response.body, "caption"),
            coverPresent = extractJsonBoolean(response.body, "cover_present") ?: false,
            visibility = extractJsonString(response.body, "visibility") ?: "public",
            publishedEpochSecond = extractJsonLong(response.body, "published_at"),
        )
    }

    override fun delete(remotePostId: String): Boolean = transport.execute(HttpRequest("DELETE", "$baseUrl/posts/$remotePostId")).isSuccess

    override fun editCaption(
        remotePostId: String,
        newCaption: String,
    ): Boolean =
        transport
            .execute(
                HttpRequest(
                    method = "PATCH",
                    url = "$baseUrl/posts/$remotePostId",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = "{\"caption\":${jsonString(newCaption)}}",
                ),
            ).isSuccess

    protected fun buildJsonBody(request: PublishRequest): String {
        val fields =
            request.fields.joinToString(",") { (name, value) ->
                "${jsonString(name)}:${jsonString(value)}"
            }
        return "{$fields,\"media_asset_id\":${jsonString(request.mediaAssetId)}," +
            "\"idempotency_key\":${jsonString(request.idempotencyKey)}}"
    }

    companion object {
        fun jsonString(value: String): String = "\"" + escapeJson(value) + "\""

        /** Extracts a top-level string field without a full JSON parse. */
        fun extractJsonString(
            json: String,
            field: String,
        ): String? {
            val parsed = JsonParser.parse(json) ?: return null
            return parsed.objField(field)?.asString()
        }

        fun extractJsonBoolean(
            json: String,
            field: String,
        ): Boolean? {
            val parsed = JsonParser.parse(json) ?: return null
            return (parsed.objField(field) as? JsonValue.Bool)?.value
        }

        fun extractJsonLong(
            json: String,
            field: String,
        ): Long? {
            val parsed = JsonParser.parse(json) ?: return null
            return parsed.objField(field)?.asDouble()?.toLong()
        }
    }
}

/**
 * Civil-clock binding point. Production delegates zone lookup to
 * kotlinx-datetime's IANA database and converts its transitions into
 * [ZoneRules]; until that binding is integrated and verified, the fallback
 * registry serves the zones the factory configures explicitly.
 */
class LibraryCivilClock(
    private val fallback: FallbackCivilClock = FallbackCivilClock(),
    private val zoneProvider: (String) -> ZoneRules? = { null },
) : CivilClock {
    override fun zone(id: String): ZoneRules? = zoneProvider(id) ?: fallback.zone(id)

    override fun toCivil(
        epochSecond: Long,
        zoneId: String,
    ): CivilDateTime? = zone(zoneId)?.toCivil(epochSecond)

    override fun toEpochSecond(
        civil: CivilDateTime,
        zoneId: String,
        policy: GapOverlapPolicy,
    ): Long? = zone(zoneId)?.toEpochSecond(civil, policy)
}

/** JSON codec port; kotlinx-serialization binds here in production. */
interface JsonCodec {
    fun encodeStringMap(values: Map<String, String>): String

    fun decodeStringMap(text: String): Map<String, String>?
}

/** Dependency-free codec used in tests and as the offline fallback. */
object FallbackJsonCodec : JsonCodec {
    override fun encodeStringMap(values: Map<String, String>): String =
        com.rotalex.videostudio.core.engine.publish.reporting.JsonValue
            .Obj(
                values.entries.sortedBy { it.key }.map { (key, value) ->
                    key to
                        com.rotalex.videostudio.core.engine.publish.reporting.JsonValue
                            .Str(value)
                },
            ).render()

    override fun decodeStringMap(text: String): Map<String, String>? {
        val parsed =
            com.rotalex.videostudio.core.engine.publish.reporting
                .JsonParser
                .parse(text) ?: return null
        val obj =
            parsed as? com.rotalex.videostudio.core.engine.publish.reporting
                .JsonValue.Obj ?: return null
        val result = mutableMapOf<String, String>()
        for ((key, value) in obj.fields) {
            val string =
                (
                    value as? com.rotalex.videostudio.core.engine.publish.reporting
                        .JsonValue.Str
                )?.value ?: return null
            result[key] = string
        }
        return result
    }
}
