package com.rotalex.videostudio.core.engine.collab

/**
 * Import of external review comments (CSV exports from other review tools)
 * into native threads. Parsing is strict about structure, lenient about
 * column naming, and every skipped row is reported with a reason.
 */

object CsvParser {
    /** RFC-4180-ish parser: quotes, escaped quotes, embedded newlines. */
    fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0

        fun endCell() {
            row.add(cell.toString())
            cell.clear()
        }

        fun endRow() {
            endCell()
            rows.add(row)
            row = mutableListOf()
        }
        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    cell.append('"')
                    i += 2
                }
                c == '"' -> {
                    inQuotes = !inQuotes
                    i++
                }
                !inQuotes && c == ',' -> {
                    endCell()
                    i++
                }
                !inQuotes && c == '\n' -> {
                    endRow()
                    i++
                }
                !inQuotes && c == '\r' -> {
                    i++
                }
                else -> {
                    cell.append(c)
                    i++
                }
            }
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows.filter { cells -> cells.any { it.isNotBlank() } }
    }

    fun writeRow(cells: List<String>): String =
        cells.joinToString(",") { cell ->
            if (cell.any { it == ',' || it == '"' || it == '\n' }) {
                "\"" + cell.replace("\"", "\"\"") + "\""
            } else {
                cell
            }
        }
}

data class ImportMapping(
    val titleColumn: String = "title",
    val bodyColumn: String = "comment",
    val authorColumn: String = "author",
    val timecodeColumn: String? = "timecode",
    val frameColumn: String? = null,
    val statusColumn: String? = "status",
    val assigneeColumn: String? = "assignee",
)

data class ImportReport(
    val threads: List<CommentThread>,
    val skipped: List<Pair<Int, String>>,
    val totalRows: Int,
) {
    val importedCount: Int get() = threads.size
}

object ReviewImporter {
    /**
     * Imports rows into threads for [videoId]. Unknown authors are kept as
     * ids (sanitised); timecodes resolve through [rate]; resolved statuses
     * in common spellings map to RESOLVED.
     */
    fun importCsv(
        csv: String,
        videoId: VideoId,
        rate: FrameRate,
        nowMicros: Long,
        ids: IdGenerator,
        mapping: ImportMapping = ImportMapping(),
        defaultAuthor: UserId = UserId("imported"),
    ): ImportReport {
        val rows = CsvParser.parse(csv)
        if (rows.isEmpty()) return ImportReport(emptyList(), emptyList(), 0)
        val header = rows.first().map { it.trim().lowercase() }

        fun column(name: String?): Int = name?.let { header.indexOf(it.lowercase()) } ?: -1
        val titleIdx = column(mapping.titleColumn)
        val bodyIdx = column(mapping.bodyColumn)
        val authorIdx = column(mapping.authorColumn)
        val timecodeIdx = column(mapping.timecodeColumn)
        val frameIdx = column(mapping.frameColumn)
        val statusIdx = column(mapping.statusColumn)
        val assigneeIdx = column(mapping.assigneeColumn)
        if (bodyIdx < 0 && titleIdx < 0) {
            return ImportReport(
                emptyList(),
                listOf(0 to "no title/comment column in header $header"),
                rows.size - 1,
            )
        }

        val threads = mutableListOf<CommentThread>()
        val skipped = mutableListOf<Pair<Int, String>>()
        for ((rowIndex, row) in rows.drop(1).withIndex()) {
            fun cell(index: Int): String = if (index in row.indices) row[index].trim() else ""
            val body = cell(bodyIdx)
            val title = cell(titleIdx).ifBlank { CommentText.excerpt(body, 80) }
            if (title.isBlank() && body.isBlank()) {
                skipped.add(rowIndex + 2 to "empty title and body")
                continue
            }
            val author = sanitiseUserId(cell(authorIdx)) ?: defaultAuthor
            val frame =
                when {
                    frameIdx >= 0 -> cell(frameIdx).toLongOrNull()
                    timecodeIdx >= 0 -> rate.parseTimecode(cell(timecodeIdx))
                    else -> null
                }
            val anchor: Anchor =
                if (frame != null && frame >= 0) {
                    Anchor.FrameAnchor(frame)
                } else {
                    Anchor.GlobalAnchor
                }
            val resolved =
                cell(statusIdx).lowercase() in
                    setOf("resolved", "done", "closed", "complete", "completed", "fixed")
            val threadId = ThreadId(ids.next("thread"))
            val commentBody = body.ifBlank { title }
            threads.add(
                CommentThread(
                    id = threadId,
                    videoId = videoId,
                    anchor = anchor,
                    title = title.take(200),
                    status = if (resolved) ThreadStatus.RESOLVED else ThreadStatus.OPEN,
                    createdBy = author,
                    createdAtMicros = nowMicros + rowIndex,
                    assigneeId = sanitiseUserId(cell(assigneeIdx)),
                    tags = setOf("imported"),
                    comments =
                        listOf(
                            Comment(
                                id = CommentId(ids.next("comment")),
                                threadId = threadId,
                                authorId = author,
                                body = commentBody,
                                createdAtMicros = nowMicros + rowIndex,
                                mentions = CommentText.extractMentions(commentBody),
                            ),
                        ),
                    resolvedBy = if (resolved) author else null,
                    resolvedAtMicros = if (resolved) nowMicros + rowIndex else null,
                ),
            )
        }
        return ImportReport(threads, skipped, rows.size - 1)
    }

    /** Turns a display name/email into a valid user id, or null if empty. */
    fun sanitiseUserId(raw: String): UserId? {
        val cleaned =
            raw
                .trim()
                .lowercase()
                .substringBefore('@')
                .replace(Regex("[^a-z0-9._-]"), "-")
                .trim('-', '.')
        if (cleaned.isEmpty()) return null
        return try {
            UserId(cleaned.take(64).trim('-'))
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
