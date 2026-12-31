package com.rotalex.videostudio.core.engine.collab

/**
 * Deterministic text serialization for collab entities, built on
 * [CanonicalCodec]. Byte-stable output enables hashing, diffing and golden
 * tests. A host may replace this with kotlinx.serialization behind the same
 * shapes; the wire format here is intentionally simple and versioned (`v=1`).
 */

object AnchorCodec {
    fun encode(anchor: Anchor): Map<String, String> =
        when (anchor) {
            is Anchor.FrameAnchor -> mapOf("kind" to "frame", "frame" to anchor.frame.toString())
            is Anchor.RangeAnchor ->
                buildMap {
                    put("kind", "range")
                    putRange(anchor.range)
                    anchor.trackId?.let { put("track", it) }
                }
            is Anchor.ClipAnchor ->
                buildMap {
                    put("kind", "clip")
                    put("clip", anchor.clipId)
                    putRange(anchor.range)
                    put("srcOffset", anchor.sourceOffsetFrames.toString())
                }
            is Anchor.TrackAnchor ->
                buildMap {
                    put("kind", "track")
                    put("track", anchor.trackId)
                    anchor.range?.let { putRange(it) }
                }
            is Anchor.ElementAnchor ->
                buildMap {
                    put("kind", "element")
                    put("element", anchor.elementId)
                    anchor.range?.let { putRange(it) }
                    anchor.xPermille?.let { put("x", it.toString()) }
                    anchor.yPermille?.let { put("y", it.toString()) }
                }
            is Anchor.SceneAnchor ->
                buildMap {
                    put("kind", "scene")
                    put("scene", anchor.sceneId)
                    anchor.range?.let { putRange(it) }
                }
            Anchor.GlobalAnchor -> mapOf("kind" to "global")
        }

    private fun MutableMap<String, String>.putRange(range: FrameRange) {
        put("start", range.start.toString())
        put("end", range.endInclusive.toString())
    }

    fun decode(fields: Map<String, String>): Anchor? {
        fun range(): FrameRange? {
            val start = fields["start"]?.toLongOrNull() ?: return null
            val end = fields["end"]?.toLongOrNull() ?: return null
            if (start < 0 || end < start) return null
            return FrameRange(start, end)
        }
        return when (fields["kind"]) {
            "frame" -> fields["frame"]?.toLongOrNull()?.takeIf { it >= 0 }?.let { Anchor.FrameAnchor(it) }
            "range" -> range()?.let { Anchor.RangeAnchor(it, fields["track"]) }
            "clip" -> {
                val clip = fields["clip"] ?: return null
                val r = range() ?: return null
                Anchor.ClipAnchor(clip, r, fields["srcOffset"]?.toLongOrNull() ?: 0L)
            }
            "track" -> fields["track"]?.let { Anchor.TrackAnchor(it, range()) }
            "element" ->
                fields["element"]?.let {
                    Anchor.ElementAnchor(it, range(), fields["x"]?.toIntOrNull(), fields["y"]?.toIntOrNull())
                }
            "scene" -> fields["scene"]?.let { Anchor.SceneAnchor(it, range()) }
            "global" -> Anchor.GlobalAnchor
            else -> null
        }
    }

    fun encodeToString(anchor: Anchor): String = CanonicalCodec.encode(encode(anchor))

    fun decodeFromString(text: String): Anchor? = CanonicalCodec.decode(text)?.let { decode(it) }
}

object CommentCodec {
    fun encode(comment: Comment): String =
        CanonicalCodec.encode(
            buildMap {
                put("v", "1")
                put("id", comment.id.value)
                put("thread", comment.threadId.value)
                put("author", comment.authorId.value)
                put("body", comment.body)
                put("created", comment.createdAtMicros.toString())
                comment.editedAtMicros?.let { put("edited", it.toString()) }
                put("version", comment.version.toString())
                put("deleted", comment.deleted.toString())
                comment.parentCommentId?.let { put("parent", it.value) }
                if (comment.reactions.isNotEmpty()) {
                    put(
                        "reactions",
                        comment.reactions.joinToString(",") {
                            "${it.userId.value}:${CanonicalCodec.escape(it.emoji)}:${it.atMicros}"
                        },
                    )
                }
                if (comment.attachments.isNotEmpty()) {
                    put(
                        "attachments",
                        comment.attachments.joinToString(",") {
                            listOf(
                                it.id.value,
                                CanonicalCodec.escape(it.fileName),
                                it.mimeType,
                                it.sizeBytes.toString(),
                                it.checksumHex,
                            ).joinToString(":")
                        },
                    )
                }
            },
        )

    fun decode(text: String): Comment? {
        val fields = CanonicalCodec.decode(text) ?: return null
        if (fields["v"] != "1") return null
        val body = fields["body"] ?: return null
        val reactions =
            fields["reactions"]?.split(",")?.mapNotNull { part ->
                val pieces = part.split(":")
                if (pieces.size != 3) return@mapNotNull null
                val emoji = CanonicalCodec.unescape(pieces[1]) ?: return@mapNotNull null
                val at = pieces[2].toLongOrNull() ?: return@mapNotNull null
                Reaction(UserId(pieces[0]), emoji, at)
            } ?: emptyList()
        val attachments =
            fields["attachments"]?.split(",")?.mapNotNull { part ->
                val pieces = part.split(":")
                if (pieces.size != 5) return@mapNotNull null
                val name = CanonicalCodec.unescape(pieces[1]) ?: return@mapNotNull null
                Attachment(
                    AttachmentId(pieces[0]),
                    name,
                    pieces[2],
                    pieces[3].toLongOrNull() ?: return@mapNotNull null,
                    pieces[4],
                )
            } ?: emptyList()
        return try {
            Comment(
                id = CommentId(fields["id"] ?: return null),
                threadId = ThreadId(fields["thread"] ?: return null),
                authorId = UserId(fields["author"] ?: return null),
                body = body,
                createdAtMicros = fields["created"]?.toLongOrNull() ?: return null,
                editedAtMicros = fields["edited"]?.toLongOrNull(),
                version = fields["version"]?.toIntOrNull() ?: 1,
                mentions = CommentText.extractMentions(body),
                attachments = attachments,
                reactions = reactions,
                deleted = fields["deleted"] == "true",
                parentCommentId = fields["parent"]?.let { CommentId(it) },
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

object ThreadCodec {
    /** Header line + one comment per following line. */
    fun encode(thread: CommentThread): String {
        val header =
            CanonicalCodec.encode(
                buildMap {
                    put("v", "1")
                    put("id", thread.id.value)
                    put("video", thread.videoId.value)
                    put("anchor", AnchorCodec.encodeToString(thread.anchor))
                    put("title", thread.title)
                    put("kind", thread.kind.name)
                    put("priority", thread.priority.name)
                    put("status", thread.status.name)
                    put("createdBy", thread.createdBy.value)
                    put("created", thread.createdAtMicros.toString())
                    thread.assigneeId?.let { put("assignee", it.value) }
                    thread.dueAtMicros?.let { put("due", it.toString()) }
                    if (thread.tags.isNotEmpty()) put("tags", thread.tags.sorted().joinToString(","))
                    thread.resolvedBy?.let { put("resolvedBy", it.value) }
                    thread.resolvedAtMicros?.let { put("resolvedAt", it.toString()) }
                    thread.roundId?.let { put("round", it.value) }
                    put("orphaned", thread.orphaned.toString())
                    put("version", thread.version.toString())
                },
            )
        return (listOf(header) + thread.comments.map { CommentCodec.encode(it) }).joinToString("\n")
    }

    fun decode(text: String): CommentThread? {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        val fields = CanonicalCodec.decode(lines.first()) ?: return null
        if (fields["v"] != "1") return null
        val anchor = fields["anchor"]?.let { AnchorCodec.decodeFromString(it) } ?: return null
        val comments = lines.drop(1).map { CommentCodec.decode(it) ?: return null }
        return try {
            CommentThread(
                id = ThreadId(fields["id"] ?: return null),
                videoId = VideoId(fields["video"] ?: return null),
                anchor = anchor,
                title = fields["title"] ?: return null,
                kind = CommentKind.entries.firstOrNull { it.name == fields["kind"] } ?: CommentKind.NOTE,
                priority = Priority.parse(fields["priority"] ?: "") ?: Priority.NORMAL,
                status = ThreadStatus.entries.firstOrNull { it.name == fields["status"] } ?: ThreadStatus.OPEN,
                createdBy = UserId(fields["createdBy"] ?: return null),
                createdAtMicros = fields["created"]?.toLongOrNull() ?: return null,
                assigneeId = fields["assignee"]?.let { UserId(it) },
                dueAtMicros = fields["due"]?.toLongOrNull(),
                tags = fields["tags"]?.split(",")?.filter { it.isNotBlank() }?.toSet() ?: emptySet(),
                comments = comments,
                resolvedBy = fields["resolvedBy"]?.let { UserId(it) },
                resolvedAtMicros = fields["resolvedAt"]?.toLongOrNull(),
                roundId = fields["round"]?.let { RoundId(it) },
                orphaned = fields["orphaned"] == "true",
                version = fields["version"]?.toLongOrNull() ?: 1L,
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Stable fingerprint for change detection / CAS keys. */
    fun fingerprint(thread: CommentThread): String = AuditHash.sha256Hex(encode(thread))
}

object RoundCodec {
    fun encode(round: ReviewRound): String =
        CanonicalCodec.encode(
            buildMap {
                put("v", "1")
                put("id", round.id.value)
                put("video", round.videoId.value)
                put("versionLabel", round.versionLabel)
                put("versionHash", round.versionHash)
                put("title", round.title)
                put("status", round.status.name)
                put("createdBy", round.createdBy.value)
                put("created", round.createdAtMicros.toString())
                round.openedAtMicros?.let { put("opened", it.toString()) }
                round.deadlineMicros?.let { put("deadline", it.toString()) }
                round.closedAtMicros?.let { put("closed", it.toString()) }
                put("roundNumber", round.roundNumber.toString())
                round.supersedesRoundId?.let { put("supersedes", it.value) }
                round.gateId?.let { put("gate", it.value) }
                put("instructions", round.instructions)
                if (round.threadIds.isNotEmpty()) {
                    put(
                        "threads",
                        round.threadIds
                            .map { it.value }
                            .sorted()
                            .joinToString(","),
                    )
                }
                if (round.participants.isNotEmpty()) {
                    put(
                        "participants",
                        round.participants.joinToString(",") { p ->
                            listOf(
                                p.userId.value,
                                p.role.name,
                                p.required.toString(),
                                p.invitedAtMicros.toString(),
                                p.decision.name,
                                (p.respondedAtMicros ?: -1).toString(),
                            ).joinToString(":")
                        },
                    )
                }
            },
        )

    fun decode(text: String): ReviewRound? {
        val fields = CanonicalCodec.decode(text) ?: return null
        if (fields["v"] != "1") return null
        val participants =
            fields["participants"]?.split(",")?.mapNotNull { part ->
                val pieces = part.split(":")
                if (pieces.size != 6) return@mapNotNull null
                RoundParticipant(
                    userId = UserId(pieces[0]),
                    role = Role.parse(pieces[1]) ?: Role.REVIEWER,
                    required = pieces[2] == "true",
                    invitedAtMicros = pieces[3].toLongOrNull() ?: 0L,
                    decision =
                        ParticipantDecision.entries.firstOrNull { it.name == pieces[4] }
                            ?: ParticipantDecision.PENDING,
                    respondedAtMicros = pieces[5].toLongOrNull()?.takeIf { it >= 0 },
                )
            } ?: emptyList()
        return try {
            ReviewRound(
                id = RoundId(fields["id"] ?: return null),
                videoId = VideoId(fields["video"] ?: return null),
                versionLabel = fields["versionLabel"] ?: return null,
                versionHash = fields["versionHash"] ?: return null,
                title = fields["title"] ?: return null,
                status = RoundStatus.entries.firstOrNull { it.name == fields["status"] } ?: RoundStatus.DRAFT,
                createdBy = UserId(fields["createdBy"] ?: return null),
                createdAtMicros = fields["created"]?.toLongOrNull() ?: return null,
                openedAtMicros = fields["opened"]?.toLongOrNull(),
                deadlineMicros = fields["deadline"]?.toLongOrNull(),
                closedAtMicros = fields["closed"]?.toLongOrNull(),
                participants = participants,
                threadIds =
                    fields["threads"]
                        ?.split(",")
                        ?.filter { it.isNotBlank() }
                        ?.map { ThreadId(it) }
                        ?.toSet() ?: emptySet(),
                gateId = fields["gate"]?.let { GateId(it) },
                roundNumber = fields["roundNumber"]?.toIntOrNull() ?: 1,
                supersedesRoundId = fields["supersedes"]?.let { RoundId(it) },
                instructions = fields["instructions"] ?: "",
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

object NotificationCodec {
    fun encode(notification: Notification): String =
        CanonicalCodec.encode(
            buildMap {
                put("v", "1")
                put("id", notification.id.value)
                put("recipient", notification.recipientId.value)
                notification.actorId?.let { put("actor", it.value) }
                put("kind", notification.kind.name)
                put("created", notification.createdAtMicros.toString())
                notification.videoId?.let { put("video", it.value) }
                notification.threadId?.let { put("thread", it.value) }
                notification.roundId?.let { put("round", it.value) }
                put("summary", notification.summary)
                put("priority", notification.priority.name)
                notification.readAtMicros?.let { put("read", it.toString()) }
            },
        )

    fun decode(text: String): Notification? {
        val fields = CanonicalCodec.decode(text) ?: return null
        if (fields["v"] != "1") return null
        val kind = NotificationKind.entries.firstOrNull { it.name == fields["kind"] } ?: return null
        return try {
            Notification(
                id = NotificationId(fields["id"] ?: return null),
                recipientId = UserId(fields["recipient"] ?: return null),
                actorId = fields["actor"]?.let { UserId(it) },
                kind = kind,
                createdAtMicros = fields["created"]?.toLongOrNull() ?: return null,
                videoId = fields["video"]?.let { VideoId(it) },
                threadId = fields["thread"]?.let { ThreadId(it) },
                roundId = fields["round"]?.let { RoundId(it) },
                summary = fields["summary"] ?: "",
                priority = Priority.parse(fields["priority"] ?: "") ?: kind.defaultPriority,
                readAtMicros = fields["read"]?.toLongOrNull(),
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/** Markdown export of a review, for sharing outside the studio. */
object ReviewExport {
    fun markdown(
        videoTitle: String,
        threads: List<CommentThread>,
        rate: FrameRate,
        rounds: List<ReviewRound> = emptyList(),
    ): String =
        buildString {
            appendLine("# Review: $videoTitle")
            appendLine()
            val stats = ThreadStats.of(threads, Long.MAX_VALUE / 2)
            appendLine("- Threads: ${stats.total} (${stats.open} open, ${stats.resolved} resolved, ${stats.blockersOpen} blockers)")
            if (rounds.isNotEmpty()) {
                appendLine(
                    "- Rounds: " +
                        rounds.joinToString(", ") {
                            "#${it.roundNumber} ${it.versionLabel} [${it.status}]"
                        },
                )
            }
            appendLine()
            val ordered =
                threads.sortedWith(
                    compareBy<CommentThread> { it.anchor.range?.start ?: Long.MAX_VALUE }
                        .thenBy { it.createdAtMicros },
                )
            for (thread in ordered) {
                val marker =
                    when (thread.status) {
                        ThreadStatus.RESOLVED -> "x"
                        ThreadStatus.ARCHIVED, ThreadStatus.DELETED -> "-"
                        else -> " "
                    }
                appendLine("## [$marker] ${thread.title}")
                appendLine()
                appendLine("- Anchor: ${thread.anchor.describe(rate)}${if (thread.orphaned) " (orphaned)" else ""}")
                appendLine("- Kind: ${thread.kind} · Priority: ${thread.priority} · Status: ${thread.status}")
                thread.assigneeId?.let { appendLine("- Assignee: ${it.value}") }
                if (thread.tags.isNotEmpty()) appendLine("- Tags: ${thread.tags.sorted().joinToString(", ")}")
                appendLine()
                for (comment in thread.visibleComments) {
                    appendLine("**${comment.authorId.value}**: ${comment.body}")
                    appendLine()
                }
            }
        }

    fun csv(
        threads: List<CommentThread>,
        rate: FrameRate,
    ): String =
        buildString {
            appendLine("thread_id,title,kind,priority,status,anchor,assignee,comments,created_micros")
            for (thread in threads.sortedBy { it.id.value }) {
                appendLine(
                    listOf(
                        thread.id.value,
                        csvCell(thread.title),
                        thread.kind.name,
                        thread.priority.name,
                        thread.status.name,
                        csvCell(thread.anchor.describe(rate)),
                        thread.assigneeId?.value ?: "",
                        thread.visibleComments.size.toString(),
                        thread.createdAtMicros.toString(),
                    ).joinToString(","),
                )
            }
        }

    private fun csvCell(raw: String): String =
        if (raw.any { it == ',' || it == '"' || it == '\n' }) {
            "\"" + raw.replace("\"", "\"\"") + "\""
        } else {
            raw
        }
}
