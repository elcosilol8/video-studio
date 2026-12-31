package com.rotalex.videostudio.core.engine.web

/** Server-Sent Events progress channel (#90): wire codec, per-account/job hub with
 *  replay buffer for Last-Event-ID, heartbeat policy, and progress coalescing so a
 *  60 fps render does not flood a browser tab. Transport (Ktor SSE plugin) only
 *  has to write [SseEvent.encode] frames and call [SseHub.subscribe]. */

data class SseEvent(
    val type: String,
    val data: String,
    val id: Long? = null,
    val retryMs: Long? = null,
) {
    fun encode(): String =
        buildString {
            id?.let { append("id: ").append(it).append('\n') }
            if (type.isNotEmpty() && type != "message") append("event: ").append(type).append('\n')
            retryMs?.let { append("retry: ").append(it).append('\n') }
            for (line in data.split('\n')) append("data: ").append(line).append('\n')
            append('\n')
        }

    companion object {
        fun json(
            type: String,
            payload: JsonValue,
            id: Long? = null,
        ) = SseEvent(type, payload.render(), id)

        fun heartbeat(nowMs: Long) = SseEvent("heartbeat", jsonObj { "at" to nowMs }.render())

        fun comment(text: String) = ": $text\n\n"
    }
}

class SseParser {
    private var type = "message"
    private var id: Long? = null
    private var retry: Long? = null
    private val data = StringBuilder()
    private var buffer = ""

    /** Feed arbitrary chunks; returns completed events. Handles CRLF and split frames. */
    fun feed(chunk: String): List<SseEvent> {
        buffer += chunk
        val out = mutableListOf<SseEvent>()
        while (true) {
            val idx = findFrameEnd(buffer) ?: break
            val frame = buffer.substring(0, idx.first)
            buffer = buffer.substring(idx.first + idx.second)
            parseFrame(frame)?.let { out += it }
        }
        return out
    }

    private fun findFrameEnd(s: String): Pair<Int, Int>? {
        val a = s.indexOf("\n\n")
        val b = s.indexOf("\r\n\r\n")
        val c = s.indexOf("\r\r")
        val candidates = listOf(a to 2, b to 4, c to 2).filter { it.first >= 0 }
        return candidates.minByOrNull { it.first }
    }

    private fun parseFrame(frame: String): SseEvent? {
        type = "message"
        retry = null
        data.setLength(0)
        var sawData = false
        for (line in frame.split("\r\n", "\n", "\r")) {
            if (line.isEmpty() || line.startsWith(":")) continue
            val colon = line.indexOf(':')
            val field = if (colon < 0) line else line.substring(0, colon)
            var value = if (colon < 0) "" else line.substring(colon + 1)
            if (value.startsWith(" ")) value = value.substring(1)
            when (field) {
                "event" -> type = value
                "data" -> {
                    if (sawData) data.append('\n')
                    data.append(value)
                    sawData = true
                }
                "id" -> if (!value.contains('\u0000')) id = value.toLongOrNull()
                "retry" -> retry = value.toLongOrNull()
            }
        }
        if (!sawData) return null
        return SseEvent(type, data.toString(), id, retry)
    }

    fun lastEventId(): Long? = id
}

enum class ProgressPhase { QUEUED, PREPARING, RENDERING, ENCODING, UPLOADING, DONE, FAILED, CANCELLED }

data class RenderProgress(
    val jobId: String,
    val phase: ProgressPhase,
    val framesDone: Long,
    val framesTotal: Long,
    val chunkIndex: Int = 0,
    val chunksTotal: Int = 1,
    val message: String = "",
    val etaMs: Long? = null,
    val errorCode: String? = null,
    val atMs: Long = 0,
) {
    val fraction: Double get() =
        if (framesTotal <= 0) 0.0 else (framesDone.toDouble() / framesTotal).coerceIn(0.0, 1.0)
    val isTerminal get() = phase in setOf(ProgressPhase.DONE, ProgressPhase.FAILED, ProgressPhase.CANCELLED)

    fun toJson() =
        jsonObj {
            "jobId" to jobId
            "phase" to phase.name.lowercase()
            "framesDone" to framesDone
            "framesTotal" to framesTotal
            "fraction" to fraction
            "chunkIndex" to chunkIndex
            "chunksTotal" to chunksTotal
            "message" to message
            putIf("etaMs", etaMs?.let { JsonNumber.of(it) })
            putIf("errorCode", errorCode?.let { JsonString(it) })
            "at" to atMs
        }

    companion object {
        fun fromJson(o: JsonObject): RenderProgress? {
            val jobId = o.string("jobId") ?: return null
            val phase =
                ProgressPhase.entries.firstOrNull {
                    it.name.equals(o.string("phase"), true)
                } ?: return null
            return RenderProgress(
                jobId,
                phase,
                o.long("framesDone") ?: 0,
                o.long("framesTotal") ?: 0,
                o.int("chunkIndex") ?: 0,
                o.int("chunksTotal") ?: 1,
                o.string("message") ?: "",
                o.long("etaMs"),
                o.string("errorCode"),
                o.long("at") ?: 0,
            )
        }
    }
}

/** EWMA frame-rate estimator; ETA is null until enough samples exist. */
class EtaEstimator(
    val alpha: Double = 0.25,
    val minSamples: Int = 3,
) {
    private var ratePerMs: Double = 0.0
    private var samples = 0
    private var lastFrames: Long = -1
    private var lastMs: Long = 0

    fun observe(
        framesDone: Long,
        nowMs: Long,
    ) {
        if (lastFrames >= 0 && nowMs > lastMs && framesDone > lastFrames) {
            val instant = (framesDone - lastFrames).toDouble() / (nowMs - lastMs)
            ratePerMs = if (samples == 0) instant else alpha * instant + (1 - alpha) * ratePerMs
            samples++
        }
        lastFrames = framesDone
        lastMs = nowMs
    }

    fun etaMs(
        framesDone: Long,
        framesTotal: Long,
    ): Long? {
        if (samples < minSamples || ratePerMs <= 0 || framesDone >= framesTotal) return null
        return ((framesTotal - framesDone) / ratePerMs).toLong()
    }

    fun reset() {
        ratePerMs = 0.0
        samples = 0
        lastFrames = -1
    }
}

class SseSubscription internal constructor(
    val id: String,
    val topic: String,
    val accountId: String,
    val userId: String,
    val createdAtMs: Long,
    val maxQueue: Int,
) {
    private val queue = ArrayDeque<SseEvent>()
    var dropped: Long = 0
        private set
    var closed: Boolean = false
        private set

    @Synchronized fun offer(
        event: SseEvent,
        coalesceProgress: Boolean,
    ) {
        if (closed) return
        if (coalesceProgress && event.type == "render.progress") {
            val existing =
                queue.indexOfFirst {
                    it.type == "render.progress" &&
                        jobIdOf(it) == jobIdOf(event)
                }
            if (existing >= 0) {
                queue[existing] = event
                return
            }
        }
        if (queue.size >= maxQueue) {
            // Drop oldest progress first; terminal/control events are never dropped silently.
            val idx = queue.indexOfFirst { it.type == "render.progress" }
            if (idx >= 0) {
                queue.removeAt(idx)
                dropped++
            } else if (event.type == "render.progress") {
                dropped++
                return
            } else {
                queue.removeFirst()
                dropped++
            }
        }
        queue.addLast(event)
    }

    private fun jobIdOf(event: SseEvent): String? = JsonParser.parseOrNull(event.data)?.asObject()?.string("jobId")

    @Synchronized fun drain(max: Int = Int.MAX_VALUE): List<SseEvent> {
        val out = mutableListOf<SseEvent>()
        while (queue.isNotEmpty() && out.size < max) out += queue.removeFirst()
        return out
    }

    @Synchronized fun pending(): Int = queue.size

    fun close() {
        closed = true
    }
}

class SseHub(
    val replayCapacityPerTopic: Int = 256,
    val maxSubscriptionsPerUser: Int = 8,
    val maxQueuePerSubscription: Int = 512,
    val heartbeatIntervalMs: Long = 15_000,
) {
    private var nextEventId = 1L
    private var nextSubId = 1L
    private val subscriptions = LinkedHashMap<String, SseSubscription>()
    private val replay = mutableMapOf<String, ArrayDeque<SseEvent>>()
    private val lastProgressAt = mutableMapOf<String, Long>()
    val progressMinIntervalMs: Long = 100

    @Synchronized fun subscribe(
        topic: String,
        accountId: String,
        userId: String,
        nowMs: Long,
        lastEventId: Long? = null,
    ): SseSubscription {
        val mine = subscriptions.values.filter { it.userId == userId && !it.closed }
        if (mine.size >= maxSubscriptionsPerUser) {
            mine.minByOrNull { it.createdAtMs }?.let { unsubscribe(it.id) }
        }
        val sub =
            SseSubscription(
                "sub_${nextSubId++}",
                topic,
                accountId,
                userId,
                nowMs,
                maxQueuePerSubscription,
            )
        subscriptions[sub.id] = sub
        if (lastEventId != null) {
            val buffer = replay[topic]
            if (buffer != null) {
                val missed = buffer.filter { (it.id ?: 0) > lastEventId }
                val gap = buffer.isNotEmpty() && (buffer.first().id ?: 0) > lastEventId + 1
                if (gap) {
                    sub.offer(
                        SseEvent.json(
                            "stream.resync",
                            jsonObj {
                                "topic" to topic
                                "reason" to "replay-gap"
                            },
                        ),
                        false,
                    )
                }
                missed.forEach { sub.offer(it, false) }
            }
        }
        return sub
    }

    @Synchronized fun unsubscribe(id: String) {
        subscriptions.remove(id)?.close()
    }

    @Synchronized fun publish(
        topic: String,
        type: String,
        payload: JsonValue,
        nowMs: Long,
    ): SseEvent {
        if (type == "render.progress") {
            val jobId = payload.asObject()?.string("jobId") ?: topic
            val last = lastProgressAt[jobId]
            val terminal =
                payload.asObject()?.string("phase") in
                    setOf("done", "failed", "cancelled")
            if (!terminal && last != null && nowMs - last < progressMinIntervalMs) {
                // Still deliver to live queues (coalesced there), just do not grow replay.
                val event = SseEvent.json(type, payload, nextEventId++)
                deliver(topic, event, coalesce = true)
                return event
            }
            lastProgressAt[jobId] = nowMs
        }
        val event = SseEvent.json(type, payload, nextEventId++)
        val buffer = replay.getOrPut(topic) { ArrayDeque() }
        buffer.addLast(event)
        while (buffer.size > replayCapacityPerTopic) buffer.removeFirst()
        deliver(topic, event, coalesce = type == "render.progress")
        return event
    }

    private fun deliver(
        topic: String,
        event: SseEvent,
        coalesce: Boolean,
    ) {
        subscriptions.values
            .filter { !it.closed && topicMatches(it.topic, topic) }
            .forEach { it.offer(event, coalesce) }
    }

    /** Topics: account:<id>, job:<id>, account:<id>:jobs. A subscription to an
     *  account receives its job topics; job topics never leak across accounts
     *  because publishing is namespaced by the owning account check upstream. */
    fun topicMatches(
        subscriptionTopic: String,
        eventTopic: String,
    ): Boolean =
        subscriptionTopic == eventTopic ||
            (
                subscriptionTopic.endsWith(":jobs") &&
                    eventTopic.startsWith(subscriptionTopic.removeSuffix(":jobs") + ":job:")
            )

    @Synchronized fun subscriberCount(topic: String? = null): Int =
        subscriptions.values.count {
            !it.closed && (topic == null || it.topic == topic)
        }

    @Synchronized fun replaySize(topic: String): Int = replay[topic]?.size ?: 0

    fun heartbeatDue(
        lastSentMs: Long,
        nowMs: Long,
    ): Boolean = nowMs - lastSentMs >= heartbeatIntervalMs

    companion object {
        fun accountTopic(accountId: String) = "account:$accountId"

        fun jobsTopic(accountId: String) = "account:$accountId:jobs"

        fun jobTopic(
            accountId: String,
            jobId: String,
        ) = "account:$accountId:job:$jobId"

        fun responseHeaders(): Headers =
            Headers.of(
                "Content-Type" to ContentType.EVENT_STREAM.toString(),
                "Cache-Control" to "no-cache, no-transform",
                "Connection" to "keep-alive",
                "X-Accel-Buffering" to "no",
            )
    }
}

/** Client-side reconnect policy (model for the web UI): exponential backoff + jitter
 *  from a seeded RNG, honoring server `retry:` hints, capped attempts optional. */
class SseReconnectPolicy(
    val baseMs: Long = 1_000,
    val maxMs: Long = 30_000,
    val maxAttempts: Int = 0,
) {
    fun delayMs(
        attempt: Int,
        serverRetryMs: Long?,
        rng: SeededRandom,
    ): Long {
        if (maxAttempts > 0 && attempt >= maxAttempts) return -1
        val exp = minOf(maxMs, baseMs shl minOf(attempt, 5))
        val base = maxOf(exp, serverRetryMs ?: 0).coerceAtMost(maxMs * 2)
        val jitter = (base * 0.2 * (rng.nextInt(1000) / 1000.0)).toLong()
        return base + jitter
    }

    fun shouldReset(
        attempt: Int,
        connectedForMs: Long,
    ): Boolean = attempt > 0 && connectedForMs >= 60_000
}
