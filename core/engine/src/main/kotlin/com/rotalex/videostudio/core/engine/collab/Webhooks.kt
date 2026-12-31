package com.rotalex.videostudio.core.engine.collab

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Outbound webhooks for review events: canonical payload, HMAC-SHA256
 * signing, and a deterministic retry schedule. Transport itself is a port;
 * this module decides what is sent and when retries happen.
 */

enum class WebhookEventKind {
    THREAD_CREATED,
    THREAD_RESOLVED,
    COMMENT_POSTED,
    ROUND_OPENED,
    ROUND_APPROVED,
    CHANGES_REQUESTED,
    GATE_PASSED,
    GATE_BLOCKED,
    CONFLICT_DETECTED,
    DEADLINE_SOON,
}

data class WebhookSubscription(
    val id: String,
    val videoId: VideoId? = null,
    val url: String,
    val secret: String,
    val kinds: Set<WebhookEventKind> = WebhookEventKind.entries.toSet(),
    val active: Boolean = true,
    val createdAtMicros: Long = 0L,
) {
    init {
        require(id.isNotBlank()) { "subscription id required" }
        require(url.startsWith("https://") || url.startsWith("http://localhost")) {
            "webhook url must be https (localhost http allowed for dev)"
        }
        require(secret.length >= 16) { "webhook secret too short" }
    }

    fun accepts(
        kind: WebhookEventKind,
        eventVideoId: VideoId,
    ): Boolean = active && kind in kinds && (videoId == null || videoId == eventVideoId)
}

data class WebhookDelivery(
    val id: String,
    val subscriptionId: String,
    val kind: WebhookEventKind,
    val payload: String,
    val signatureHex: String,
    val attempt: Int = 1,
    val scheduledAtMicros: Long,
    val deliveredAtMicros: Long? = null,
    val responseCode: Int? = null,
) {
    val succeeded: Boolean get() = responseCode != null && responseCode in 200..299
    val failed: Boolean get() = responseCode != null && !succeeded
}

object WebhookSigner {
    fun sign(
        secret: String,
        payload: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.encodeToByteArray(), "HmacSHA256"))
        return mac
            .doFinal(payload.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun verify(
        secret: String,
        payload: String,
        signatureHex: String,
    ): Boolean = ShareLinkStore.constantTimeEquals(sign(secret, payload), signatureHex.lowercase())
}

object WebhookPayloads {
    /** Canonical key=value payload (same codec as persistence). */
    fun build(
        kind: WebhookEventKind,
        videoId: VideoId,
        atMicros: Long,
        fields: Map<String, String>,
    ): String =
        CanonicalCodec.encode(
            mapOf(
                "v" to "1",
                "kind" to kind.name,
                "video" to videoId.value,
                "at" to atMicros.toString(),
            ) + fields,
        )

    fun forThread(
        kind: WebhookEventKind,
        thread: CommentThread,
        atMicros: Long,
    ): String =
        build(
            kind,
            thread.videoId,
            atMicros,
            mapOf(
                "thread" to thread.id.value,
                "title" to thread.title,
                "status" to thread.status.name,
                "threadKind" to thread.kind.name,
            ),
        )

    fun forRound(
        kind: WebhookEventKind,
        round: ReviewRound,
        atMicros: Long,
    ): String =
        build(
            kind,
            round.videoId,
            atMicros,
            mapOf(
                "round" to round.id.value,
                "version" to round.versionLabel,
                "status" to round.status.name,
                "roundNumber" to round.roundNumber.toString(),
            ),
        )
}

/** Exponential backoff with deterministic jitter from the delivery id. */
object RetrySchedule {
    const val MAX_ATTEMPTS: Int = 6
    private val baseDelaysMicros =
        listOf(
            TimeUnits.minutes(1),
            TimeUnits.minutes(5),
            TimeUnits.minutes(15),
            TimeUnits.hours(1),
            TimeUnits.hours(4),
            TimeUnits.hours(12),
        )

    fun delayMicros(
        deliveryId: String,
        attempt: Int,
    ): Long? {
        if (attempt < 1 || attempt > MAX_ATTEMPTS) return null
        val base = baseDelaysMicros[attempt - 1]
        val jitterPermille = StableHash.bucket("$deliveryId:$attempt", 200) // 0..199
        return base + base * jitterPermille / 1000
    }

    fun nextAttempt(
        delivery: WebhookDelivery,
        nowMicros: Long,
    ): WebhookDelivery? {
        if (delivery.succeeded) return null
        val delay = delayMicros(delivery.id, delivery.attempt) ?: return null
        return delivery.copy(
            attempt = delivery.attempt + 1,
            scheduledAtMicros = nowMicros + delay,
            deliveredAtMicros = null,
            responseCode = null,
        )
    }

    fun isExhausted(delivery: WebhookDelivery): Boolean = delivery.failed && delivery.attempt >= MAX_ATTEMPTS
}

class WebhookDispatcher(
    private val ids: IdGenerator = SequentialIdGenerator(),
) {
    private val subscriptions = LinkedHashMap<String, WebhookSubscription>()
    private val deliveries = mutableListOf<WebhookDelivery>()

    fun subscribe(subscription: WebhookSubscription): Outcome<WebhookSubscription> {
        if (subscriptions.containsKey(subscription.id)) {
            return err(CollabError.Duplicate("webhook", subscription.id))
        }
        subscriptions[subscription.id] = subscription
        return ok(subscription)
    }

    fun unsubscribe(id: String): Boolean = subscriptions.remove(id) != null

    /** Plans deliveries for an event; sending is the host's job. */
    fun plan(
        kind: WebhookEventKind,
        videoId: VideoId,
        payload: String,
        nowMicros: Long,
    ): List<WebhookDelivery> {
        val planned =
            subscriptions.values
                .filter { it.accepts(kind, videoId) }
                .map { subscription ->
                    WebhookDelivery(
                        id = ids.next("delivery"),
                        subscriptionId = subscription.id,
                        kind = kind,
                        payload = payload,
                        signatureHex = WebhookSigner.sign(subscription.secret, payload),
                        scheduledAtMicros = nowMicros,
                    )
                }
        deliveries.addAll(planned)
        return planned
    }

    fun recordResult(
        deliveryId: String,
        responseCode: Int,
        nowMicros: Long,
    ): WebhookDelivery? {
        // Retries share the delivery id; target the latest undelivered attempt.
        var index = deliveries.indexOfLast { it.id == deliveryId && it.deliveredAtMicros == null }
        if (index < 0) index = deliveries.indexOfLast { it.id == deliveryId }
        if (index < 0) return null
        val updated =
            deliveries[index].copy(
                deliveredAtMicros = nowMicros,
                responseCode = responseCode,
            )
        deliveries[index] = updated
        if (updated.failed) {
            RetrySchedule.nextAttempt(updated, nowMicros)?.let { deliveries.add(it) }
        }
        return updated
    }

    fun dueDeliveries(nowMicros: Long): List<WebhookDelivery> =
        deliveries
            .filter { it.deliveredAtMicros == null && it.scheduledAtMicros <= nowMicros }
            .sortedBy { it.scheduledAtMicros }

    fun exhausted(): List<WebhookDelivery> = deliveries.filter { RetrySchedule.isExhausted(it) }

    fun allDeliveries(): List<WebhookDelivery> = deliveries.toList()

    fun subscriptionCount(): Int = subscriptions.size
}
