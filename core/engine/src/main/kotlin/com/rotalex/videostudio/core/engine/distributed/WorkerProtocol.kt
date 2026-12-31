package com.rotalex.videostudio.core.engine.distributed

import com.rotalex.videostudio.core.engine.segments.CasKey

/**
 * Worker protocol messages (idea 75) as data with a canonical text codec.
 * The transport (HTTP, queue, socket) is interchangeable; message shapes,
 * fencing token carriage and strict parsing are defined here. Unknown
 * fields are rejected so protocol drift fails loudly, not silently.
 */

/** Messages between coordinator and workers. */
public sealed interface WorkerMessage {
    /** Worker announces itself and its capacity. */
    public data class Hello(
        public val workerId: String,
        public val maxConcurrentTasks: Int,
        public val hardwareFingerprint: String,
    ) : WorkerMessage

    /** Worker asks for work. */
    public data class RequestWork(
        public val workerId: String,
    ) : WorkerMessage

    /** Coordinator grants a lease. */
    public data class GrantLease(
        public val taskId: String,
        public val segmentIndex: Int,
        public val startFrame: Long,
        public val endFrameExclusive: Long,
        public val expectedKey: CasKey,
        public val fencingToken: Long,
        public val expiresAtCounter: Long,
    ) : WorkerMessage

    /** Coordinator has no work right now. */
    public data class NoWork(
        public val retryAfterMillis: Long,
    ) : WorkerMessage

    /** Worker extends its lease. */
    public data class Heartbeat(
        public val taskId: String,
        public val fencingToken: Long,
    ) : WorkerMessage

    /** Worker reports success; bytes already in the CAS. */
    public data class Complete(
        public val taskId: String,
        public val fencingToken: Long,
        public val resultKey: CasKey,
        public val contentDigestHex: String,
        public val byteSize: Long,
        public val encodeMillis: Long,
    ) : WorkerMessage

    /** Worker reports failure with its error class name. */
    public data class Fail(
        public val taskId: String,
        public val fencingToken: Long,
        public val errorClass: ErrorClass,
        public val message: String,
    ) : WorkerMessage
}

/** Canonical line codec: `type field=value ...`, values percent-escaped. */
public object WorkerProtocolCodec {
    private fun escape(value: String): String =
        value
            .replace("%", "%25")
            .replace(" ", "%20")
            .replace("=", "%3D")
            .replace("\n", "%0A")

    private fun unescape(value: String): String =
        value
            .replace("%0A", "\n")
            .replace("%3D", "=")
            .replace("%20", " ")
            .replace("%25", "%")

    /** Serializes one message to a single line. */
    public fun serialize(message: WorkerMessage): String =
        when (message) {
            is WorkerMessage.Hello ->
                "hello worker=" + escape(message.workerId) +
                    " slots=" + message.maxConcurrentTasks + " hw=" + escape(message.hardwareFingerprint)
            is WorkerMessage.RequestWork -> "request worker=" + escape(message.workerId)
            is WorkerMessage.GrantLease ->
                "grant task=" + escape(message.taskId) +
                    " segment=" + message.segmentIndex + " start=" + message.startFrame +
                    " end=" + message.endFrameExclusive + " key=" + message.expectedKey.text +
                    " token=" + message.fencingToken + " expires=" + message.expiresAtCounter
            is WorkerMessage.NoWork -> "nowork retryAfter=" + message.retryAfterMillis
            is WorkerMessage.Heartbeat -> "heartbeat task=" + escape(message.taskId) + " token=" + message.fencingToken
            is WorkerMessage.Complete ->
                "complete task=" + escape(message.taskId) +
                    " token=" + message.fencingToken + " key=" + message.resultKey.text +
                    " digest=" + message.contentDigestHex + " bytes=" + message.byteSize +
                    " encodeMillis=" + message.encodeMillis
            is WorkerMessage.Fail ->
                "fail task=" + escape(message.taskId) +
                    " token=" + message.fencingToken + " class=" + message.errorClass.name +
                    " message=" + escape(message.message)
        }

    /** Parses one line strictly; throws on unknown type/field or bad values. */
    public fun parse(line: String): WorkerMessage {
        val parts = line.trim().split(' ').filter { it.isNotEmpty() }
        require(parts.isNotEmpty()) { "empty message" }
        val fields = mutableMapOf<String, String>()
        for (part in parts.drop(1)) {
            val eq = part.indexOf('=')
            require(eq > 0) { "malformed field: $part" }
            require(fields.put(part.substring(0, eq), unescape(part.substring(eq + 1))) == null) {
                "duplicate field in: $line"
            }
        }

        fun required(name: String): String = fields[name] ?: throw IllegalArgumentException("missing field $name in: $line")

        fun requireOnly(names: Set<String>) {
            val unknown = fields.keys - names
            require(unknown.isEmpty()) { "unknown fields $unknown in: $line" }
        }

        fun longField(name: String): Long =
            required(name).toLongOrNull()
                ?: throw IllegalArgumentException("bad long field $name")

        fun intField(name: String): Int =
            required(name).toIntOrNull()
                ?: throw IllegalArgumentException("bad int field $name")

        fun keyField(name: String): CasKey =
            CasKey.parse(required(name))
                ?: throw IllegalArgumentException("bad cas key field $name")
        return when (parts[0]) {
            "hello" -> {
                requireOnly(setOf("worker", "slots", "hw"))
                WorkerMessage.Hello(required("worker"), intField("slots"), required("hw"))
            }
            "request" -> {
                requireOnly(setOf("worker"))
                WorkerMessage.RequestWork(required("worker"))
            }
            "grant" -> {
                requireOnly(setOf("task", "segment", "start", "end", "key", "token", "expires"))
                WorkerMessage.GrantLease(
                    required("task"),
                    intField("segment"),
                    longField("start"),
                    longField("end"),
                    keyField("key"),
                    longField("token"),
                    longField("expires"),
                )
            }
            "nowork" -> {
                requireOnly(setOf("retryAfter"))
                WorkerMessage.NoWork(longField("retryAfter"))
            }
            "heartbeat" -> {
                requireOnly(setOf("task", "token"))
                WorkerMessage.Heartbeat(required("task"), longField("token"))
            }
            "complete" -> {
                requireOnly(setOf("task", "token", "key", "digest", "bytes", "encodeMillis"))
                WorkerMessage.Complete(
                    required("task"),
                    longField("token"),
                    keyField("key"),
                    required("digest"),
                    longField("bytes"),
                    longField("encodeMillis"),
                )
            }
            "fail" -> {
                requireOnly(setOf("task", "token", "class", "message"))
                WorkerMessage.Fail(
                    required("task"),
                    longField("token"),
                    ErrorClass.entries.firstOrNull { it.name == required("class") }
                        ?: throw IllegalArgumentException("bad error class"),
                    required("message"),
                )
            }
            else -> throw IllegalArgumentException("unknown message type: ${parts[0]}")
        }
    }
}
