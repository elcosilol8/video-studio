package com.rotalex.videostudio.core.engine.collab

/**
 * Whole-review snapshot: serialise a video's threads, rounds and audit
 * fingerprint into one deterministic text document for backup/transfer,
 * and restore it with integrity checks.
 */

data class ReviewSnapshot(
    val videoId: VideoId,
    val capturedAtMicros: Long,
    val threads: List<CommentThread>,
    val rounds: List<ReviewRound>,
    val auditFingerprint: String,
    val auditSize: Int,
) {
    fun fingerprint(): String =
        AuditHash.sha256Hex(
            threads.sortedBy { it.id.value }.joinToString("\n") { ThreadCodec.fingerprint(it) } +
                "|" + rounds.sortedBy { it.id.value }.joinToString("\n") { RoundCodec.encode(it) },
        )
}

object SnapshotCodec {
    private const val THREAD_MARKER = "==thread=="
    private const val ROUND_MARKER = "==round=="

    fun encode(snapshot: ReviewSnapshot): String =
        buildString {
            appendLine(
                CanonicalCodec.encode(
                    mapOf(
                        "v" to "1",
                        "video" to snapshot.videoId.value,
                        "capturedAt" to snapshot.capturedAtMicros.toString(),
                        "auditFingerprint" to snapshot.auditFingerprint,
                        "auditSize" to snapshot.auditSize.toString(),
                        "fingerprint" to snapshot.fingerprint(),
                    ),
                ),
            )
            for (thread in snapshot.threads.sortedBy { it.id.value }) {
                appendLine(THREAD_MARKER)
                appendLine(ThreadCodec.encode(thread))
            }
            for (round in snapshot.rounds.sortedBy { it.id.value }) {
                appendLine(ROUND_MARKER)
                appendLine(RoundCodec.encode(round))
            }
        }.trimEnd()

    fun decode(text: String): Outcome<ReviewSnapshot> {
        val lines = text.lines()
        if (lines.isEmpty()) return err(CollabError.Validation("snapshot", "empty"))
        val header =
            CanonicalCodec.decode(lines.first())
                ?: return err(CollabError.Validation("snapshot", "bad header"))
        if (header["v"] != "1") {
            return err(CollabError.Validation("snapshot", "unsupported version"))
        }
        val videoId =
            header["video"]?.let { VideoId(it) }
                ?: return err(CollabError.Validation("snapshot", "missing video"))

        val threads = mutableListOf<CommentThread>()
        val rounds = mutableListOf<ReviewRound>()
        var mode: String? = null
        val buffer = mutableListOf<String>()

        fun flush() {
            if (buffer.isEmpty()) return
            val chunk = buffer.joinToString("\n")
            when (mode) {
                THREAD_MARKER ->
                    ThreadCodec.decode(chunk)?.let { threads.add(it) }
                        ?: throw IllegalStateException("bad thread chunk")
                ROUND_MARKER ->
                    RoundCodec.decode(chunk)?.let { rounds.add(it) }
                        ?: throw IllegalStateException("bad round chunk")
            }
            buffer.clear()
        }
        try {
            for (line in lines.drop(1)) {
                if (line == THREAD_MARKER || line == ROUND_MARKER) {
                    flush()
                    mode = line
                } else if (mode != null) {
                    buffer.add(line)
                }
            }
            flush()
        } catch (e: IllegalStateException) {
            return err(CollabError.Validation("snapshot", e.message ?: "corrupt"))
        }

        val snapshot =
            ReviewSnapshot(
                videoId = videoId,
                capturedAtMicros = header["capturedAt"]?.toLongOrNull() ?: 0L,
                threads = threads,
                rounds = rounds,
                auditFingerprint = header["auditFingerprint"] ?: "",
                auditSize = header["auditSize"]?.toIntOrNull() ?: 0,
            )
        val expected = header["fingerprint"]
        if (expected != null && expected != snapshot.fingerprint()) {
            return err(CollabError.Validation("snapshot", "fingerprint mismatch: corrupt or tampered"))
        }
        if (threads.any { it.videoId != videoId }) {
            return err(CollabError.Validation("snapshot", "thread for another video"))
        }
        return ok(snapshot)
    }

    fun capture(
        store: CollabStore,
        audit: AuditLog,
        videoId: VideoId,
        nowMicros: Long,
    ): ReviewSnapshot =
        ReviewSnapshot(
            videoId = videoId,
            capturedAtMicros = nowMicros,
            threads = store.threadsForVideo(videoId),
            rounds = store.roundsForVideo(videoId),
            auditFingerprint = audit.fingerprint(),
            auditSize = audit.size,
        )

    /** Restores into a store; refuses to overwrite differing existing data. */
    fun restoreInto(
        snapshot: ReviewSnapshot,
        store: CollabStore,
        overwrite: Boolean = false,
    ): Outcome<Int> {
        if (!overwrite) {
            for (thread in snapshot.threads) {
                val existing = store.thread(thread.id)
                if (existing != null && existing != thread) {
                    return err(
                        CollabError.Conflict(
                            thread.id.value,
                            "thread",
                            "existing thread differs; pass overwrite=true",
                        ),
                    )
                }
            }
        }
        snapshot.threads.forEach { store.putThread(it) }
        snapshot.rounds.forEach { store.putRound(it) }
        return ok(snapshot.threads.size + snapshot.rounds.size)
    }
}
