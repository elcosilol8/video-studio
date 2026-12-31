package com.rotalex.videostudio.core.engine.factory

enum class WebhookEventType(
    val eventName: String,
) {
    ACCOUNT_CREATED("account.created"),
    MEMBER_INVITED("member.invited"),
    MEMBER_JOINED("member.joined"),
    MEMBER_REMOVED("member.removed"),
    PLAN_CHANGED("plan.changed"),
    PROJECT_CREATED("project.created"),
    VIDEO_CREATED("video.created"),
    VIDEO_RENDERED("video.rendered"),
    VIDEO_PUBLISHED("video.published"),
    VERSION_CREATED("version.created"),
    TEMPLATE_CREATED("template.created"),
    REVIEW_REQUESTED("review.requested"),
    REVIEW_DECIDED("review.decided"),
    QUOTA_WARNING("quota.warning"),
    QUOTA_EXCEEDED("quota.exceeded"),
    EXPORT_READY("export.ready"),
    ;

    companion object {
        fun fromEventName(name: String): WebhookEventType? = entries.firstOrNull { it.eventName == name }
    }
}

data class WebhookEndpoint(
    val id: String,
    val accountId: String,
    val url: String,
    val events: Set<WebhookEventType>,
    val secretHash: String,
    val enabled: Boolean = true,
    val createdByUserId: String,
    val createdAtEpochSec: Long,
    val consecutiveFailures: Int = 0,
    val lastDeliveryAtEpochSec: Long? = null,
    val description: String = "",
) {
    init {
        require(url.startsWith("https://")) { "webhook url must be https" }
        require(events.isNotEmpty()) { "webhook must subscribe to at least one event" }
        require(!url.contains("localhost") && !url.contains("127.0.0.1")) {
            "webhook url must not point at localhost"
        }
    }

    fun isAutoDisabled(): Boolean = consecutiveFailures >= MAX_FAILURES

    fun shouldDeliver(event: WebhookEventType): Boolean = enabled && !isAutoDisabled() && event in events

    fun recordSuccess(nowEpochSec: Long): WebhookEndpoint = copy(consecutiveFailures = 0, lastDeliveryAtEpochSec = nowEpochSec)

    fun recordFailure(nowEpochSec: Long): WebhookEndpoint =
        copy(
            consecutiveFailures = consecutiveFailures + 1,
            lastDeliveryAtEpochSec = nowEpochSec,
        )

    fun reenable(): WebhookEndpoint = copy(enabled = true, consecutiveFailures = 0)

    companion object {
        const val MAX_FAILURES: Int = 10
    }
}

data class WebhookDelivery(
    val id: String,
    val endpointId: String,
    val event: WebhookEventType,
    val payloadJson: String,
    val attempt: Int,
    val scheduledAtEpochSec: Long,
    val deliveredAtEpochSec: Long? = null,
    val responseStatus: Int? = null,
    val errorMessage: String? = null,
) {
    val succeeded: Boolean
        get() = responseStatus != null && responseStatus in 200..299

    fun nextRetryAt(): Long? =
        if (succeeded || attempt >= MAX_ATTEMPTS) {
            null
        } else {
            scheduledAtEpochSec + Backoff.delaySec(attempt, baseSec = 60)
        }

    companion object {
        const val MAX_ATTEMPTS: Int = 6
    }
}

object WebhookSigner {
    /** HMAC-style signature over timestamp + payload with the shared secret. */
    fun sign(
        secret: String,
        timestampEpochSec: Long,
        payloadJson: String,
    ): String = fnv1a64Hex("$secret.$timestampEpochSec.$payloadJson")

    fun verify(
        secret: String,
        timestampEpochSec: Long,
        payloadJson: String,
        signature: String,
        nowEpochSec: Long,
        toleranceSec: Long = 300,
    ): Boolean {
        if (kotlin.math.abs(nowEpochSec - timestampEpochSec) > toleranceSec) {
            return false
        }
        return constantTimeEquals(
            sign(secret, timestampEpochSec, payloadJson),
            signature,
        )
    }

    fun payload(
        event: WebhookEventType,
        accountId: String,
        resourceId: String?,
        atEpochSec: Long,
        data: Map<String, String>,
    ): String =
        JsonWriter.write(
            jsonObj(
                "event" to jsonStr(event.eventName),
                "accountId" to jsonStr(accountId),
                "resourceId" to (resourceId?.let { jsonStr(it) } ?: JsonValue.Null),
                "at" to jsonStr(FactoryTime.formatEpochSec(atEpochSec)),
                "data" to JsonValue.Obj(data.mapValues { JsonValue.Str(it.value) }),
            ),
        )
}
