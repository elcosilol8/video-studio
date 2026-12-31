package com.rotalex.videostudio.core.engine.web

/** Resumable chunked uploads + static asset serving model (#90). */
data class UploadSession(
    val id: String,
    val accountId: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val expectedSha256: String?,
    val chunkSize: Int,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val folder: String = "",
    val received: MutableMap<Int, ByteArray> = mutableMapOf(),
) {
    val chunkCount: Int get() = ((sizeBytes + chunkSize - 1) / chunkSize).toInt()
    val receivedBytes: Long get() = received.values.sumOf { it.size.toLong() }
    val missingChunks: List<Int> get() = (0 until chunkCount).filter { it !in received }
    val isComplete get() = missingChunks.isEmpty() && receivedBytes == sizeBytes

    fun expectedChunkSize(index: Int): Int {
        val start = index.toLong() * chunkSize
        return minOf(chunkSize.toLong(), sizeBytes - start).toInt()
    }

    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "name" to name
            "mimeType" to mimeType
            "sizeBytes" to sizeBytes
            "chunkSize" to chunkSize
            "chunkCount" to chunkCount
            "receivedChunks" to
                received.keys
                    .sorted()
                    .map { it.toString() }
                    .toJsonArray()
            "missingChunks" to missingChunks.map { it.toString() }.toJsonArray()
            "receivedBytes" to receivedBytes
            "complete" to isComplete
            "expiresAt" to expiresAtMs
        }
}

class UploadManager(
    val chunkSize: Int = DEFAULT_CHUNK,
    val ttlMs: Long = 24 * 3600_000L,
    val maxSessionsPerAccount: Int = 20,
) {
    private val sessions = LinkedHashMap<String, UploadSession>()

    fun begin(
        accountId: String,
        name: String,
        mimeType: String,
        sizeBytes: Long,
        sha256: String?,
        nowMs: Long,
        rng: SeededRandom,
        folder: String = "",
    ): UploadSession {
        if (sessions.values.count { it.accountId == accountId } >= maxSessionsPerAccount) {
            throw Problems.conflict("too many open uploads", "too-many-uploads")
        }
        val session =
            UploadSession(
                rng.token("upl_", 12),
                accountId,
                name,
                mimeType,
                sizeBytes,
                sha256,
                chunkSize,
                nowMs,
                nowMs + ttlMs,
                folder,
            )
        sessions[session.id] = session
        return session
    }

    fun get(id: String): UploadSession? = sessions[id]

    fun putChunk(
        id: String,
        index: Int,
        bytes: ByteArray,
        expectedHash: String?,
        nowMs: Long,
    ): UploadSession {
        val session = sessions[id] ?: throw Problems.notFound("upload", id)
        if (nowMs >= session.expiresAtMs) {
            sessions.remove(id)
            throw Problems.conflict("upload session expired", "upload-expired")
        }
        if (index !in 0 until session.chunkCount) {
            throw Problems.validation(
                "index",
                "range",
                "chunk index must be 0..${session.chunkCount - 1}",
            )
        }
        if (bytes.size != session.expectedChunkSize(index)) {
            throw Problems.validation(
                "chunk",
                "length",
                "chunk $index must be ${session.expectedChunkSize(index)} bytes, got ${bytes.size}",
            )
        }
        if (expectedHash != null &&
            !ETags.constantTimeEquals(
                ETags.sha256Hex(bytes),
                expectedHash.lowercase(),
            )
        ) {
            throw Problems.validation("chunk", "checksum", "chunk sha256 mismatch")
        }
        val existing = session.received[index]
        if (existing != null && !existing.contentEquals(bytes)) {
            throw Problems.conflict(
                "chunk $index already received with different content",
                "chunk-conflict",
            )
        }
        session.received[index] = bytes.copyOf()
        return session
    }

    fun assemble(
        id: String,
        nowMs: Long,
    ): ByteArray {
        val session = sessions[id] ?: throw Problems.notFound("upload", id)
        if (nowMs >= session.expiresAtMs) throw Problems.conflict("upload expired", "upload-expired")
        if (!session.isComplete) {
            throw Problems.conflict(
                "upload incomplete: missing chunks ${session.missingChunks}",
                "upload-incomplete",
            )
        }
        val out = ByteArray(session.sizeBytes.toInt())
        var offset = 0
        for (i in 0 until session.chunkCount) {
            val chunk = session.received[i]!!
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        if (session.expectedSha256 != null &&
            !ETags.constantTimeEquals(ETags.sha256Hex(out), session.expectedSha256)
        ) {
            throw Problems.validation("sha256", "checksum", "assembled file sha256 mismatch")
        }
        return out
    }

    fun discard(id: String): Boolean = sessions.remove(id) != null

    fun prune(nowMs: Long): Int {
        val before = sessions.size
        sessions.entries.removeAll { nowMs >= it.value.expiresAtMs }
        return before - sessions.size
    }

    companion object {
        const val DEFAULT_CHUNK = 4 * 1024 * 1024
        const val MAX_ASSET_BYTES = 2L * 1024 * 1024 * 1024
        private val ALLOWED_PREFIXES = listOf("image/", "video/", "audio/", "font/")
        private val ALLOWED_EXACT =
            setOf(
                "application/x-subrip",
                "text/vtt",
                "application/font-woff",
                "application/font-woff2",
                "application/x-font-ttf",
                "application/x-font-otf",
            )

        fun mimeAllowed(mime: String): Boolean {
            val m = mime.lowercase().substringBefore(';').trim()
            return ALLOWED_PREFIXES.any { m.startsWith(it) } || m in ALLOWED_EXACT
        }

        /** Magic-byte sniffing for the formats the factory accepts. */
        fun sniffMime(bytes: ByteArray): String? {
            if (bytes.size < 4) return null

            fun starts(vararg b: Int) = b.indices.all { bytes[it] == b[it].toByte() }

            fun ascii(
                offset: Int,
                s: String,
            ) = bytes.size >= offset + s.length &&
                s.indices.all { bytes[offset + it] == s[it].code.toByte() }
            return when {
                starts(0x89, 0x50, 0x4E, 0x47) -> "image/png"
                starts(0xFF, 0xD8, 0xFF) -> "image/jpeg"
                ascii(0, "GIF8") -> "image/gif"
                ascii(0, "RIFF") && ascii(8, "WEBP") -> "image/webp"
                ascii(0, "RIFF") && ascii(8, "WAVE") -> "audio/wav"
                ascii(4, "ftyp") -> "video/mp4"
                starts(0x1A, 0x45, 0xDF, 0xA3) -> "video/webm"
                ascii(0, "ID3") || starts(0xFF, 0xFB) -> "audio/mpeg"
                ascii(0, "OggS") -> "audio/ogg"
                ascii(0, "wOF2") -> "font/woff2"
                ascii(0, "wOFF") -> "font/woff"
                starts(0x00, 0x01, 0x00, 0x00) -> "font/ttf"
                ascii(0, "OTTO") -> "font/otf"
                ascii(0, "<svg") || ascii(0, "<?xml") -> "image/svg+xml"
                ascii(0, "WEBVTT") -> "text/vtt"
                else -> null
            }
        }

        fun mimeCompatible(
            declared: String,
            sniffed: String,
        ): Boolean {
            val d = declared.lowercase().substringBefore(';').trim()
            if (d == sniffed) return true
            // QuickTime and MP4 share the ftyp box; woff aliases vary by vendor.
            val aliases =
                mapOf(
                    "video/quicktime" to setOf("video/mp4"),
                    "video/x-m4v" to setOf("video/mp4"),
                    "application/font-woff2" to setOf("font/woff2"),
                    "application/font-woff" to setOf("font/woff"),
                    "application/x-font-ttf" to setOf("font/ttf"),
                    "audio/x-wav" to setOf("audio/wav"),
                    "audio/mp3" to setOf("audio/mpeg"),
                )
            return sniffed in (aliases[d] ?: emptySet())
        }
    }
}

/** Multipart/form-data parser for small form posts (avatar, thumbnail). Streaming
 *  large files go through chunked uploads instead; this enforces a hard cap. */
object Multipart {
    data class Part(
        val name: String,
        val filename: String?,
        val contentType: String?,
        val bytes: ByteArray,
    ) {
        val text: String get() = String(bytes, Charsets.UTF_8)

        override fun equals(other: Any?) =
            other is Part &&
                name == other.name &&
                filename == other.filename &&
                bytes.contentEquals(other.bytes)

        override fun hashCode() = name.hashCode() * 31 + bytes.contentHashCode()
    }

    fun boundaryOf(contentType: ContentType?): String? = contentType?.params?.get("boundary")?.takeIf { it.isNotBlank() }

    fun parse(
        body: ByteArray,
        boundary: String,
        maxBytes: Int = 16 * 1024 * 1024,
    ): List<Part> {
        require(body.size <= maxBytes) { "multipart body too large" }
        val marker = "--$boundary".toByteArray(Charsets.UTF_8)
        val parts = mutableListOf<Part>()
        var pos = indexOf(body, marker, 0)
        require(pos >= 0) { "boundary not found" }
        pos += marker.size
        while (pos < body.size) {
            if (body.copyOfRange(pos, minOf(pos + 2, body.size)).contentEquals("--".toByteArray())) {
                break
            }
            // skip CRLF after boundary
            if (pos + 1 < body.size && body[pos] == '\r'.code.toByte()) {
                pos += 2
            } else if (pos < body.size && body[pos] == '\n'.code.toByte()) {
                pos += 1
            }
            val headerEnd = indexOf(body, "\r\n\r\n".toByteArray(), pos)
            require(headerEnd >= 0) { "part headers not terminated" }
            val headers = Headers.parseBlock(String(body, pos, headerEnd - pos, Charsets.UTF_8))
            val disposition = headers["Content-Disposition"] ?: ""
            val name =
                Regex("name=\"([^\"]*)\"").find(disposition)?.groupValues?.get(1)
                    ?: throw IllegalArgumentException("part without name")
            val filename = Regex("filename=\"([^\"]*)\"").find(disposition)?.groupValues?.get(1)
            val dataStart = headerEnd + 4
            val nextBoundary = indexOf(body, marker, dataStart)
            require(nextBoundary >= 0) { "unterminated part" }
            var dataEnd = nextBoundary
            if (dataEnd >= 2 && body[dataEnd - 2] == '\r'.code.toByte()) {
                dataEnd -= 2
            } else if (dataEnd >= 1 && body[dataEnd - 1] == '\n'.code.toByte()) {
                dataEnd -= 1
            }
            parts +=
                Part(
                    name,
                    filename,
                    headers["Content-Type"],
                    body.copyOfRange(dataStart, dataEnd),
                )
            pos = nextBoundary + marker.size
        }
        return parts
    }

    private fun indexOf(
        haystack: ByteArray,
        needle: ByteArray,
        from: Int,
    ): Int {
        outer@ for (i in from..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

data class StaticFile(
    val path: String,
    val bytes: ByteArray,
    val modifiedAtMs: Long,
) {
    val etag: String get() = ETags.strong(bytes)
    val contentType: ContentType get() =
        ContentType.forExtension(path.substringAfterLast('.', ""))
    val isFingerprinted: Boolean get() =
        Regex(".*[-.][0-9a-f]{8,}\\.[^.]+$").matches(path.substringAfterLast('/'))
}

/** SPA/static serving: traversal-safe lookup, fingerprinted-asset caching,
 *  conditional + range responses, HTML fallback only for navigation requests. */
class StaticAssets(
    files: List<StaticFile>,
    val indexPath: String = "index.html",
) {
    private val byPath = files.associateBy { normalize(it.path) }

    fun serve(
        request: HttpRequest,
        nowMs: Long,
    ): HttpResponse? {
        val path = normalize(request.path)
        val file = byPath[path]
        if (file == null) {
            val acceptsHtml = request.accepts("text/html")
            val looksLikeFile = path.substringAfterLast('/').contains('.')
            if (acceptsHtml && !looksLikeFile && request.method == HttpMethod.GET) {
                return byPath[indexPath]?.let { respond(request, it, spaFallback = true) }
            }
            return null
        }
        return respond(request, file, spaFallback = false)
    }

    private fun respond(
        request: HttpRequest,
        file: StaticFile,
        spaFallback: Boolean,
    ): HttpResponse {
        val cache =
            when {
                spaFallback || file.path == indexPath -> CacheControl.PRIVATE_NO_CACHE
                file.isFingerprinted -> CacheControl.immutableAsset()
                else -> CacheControl(maxAgeSeconds = 3600, mustRevalidate = true)
            }
        if (ETags.matches(request.header("If-None-Match"), file.etag)) {
            return HttpResponse.notModified(file.etag).withCacheControl(cache)
        }
        val rangeHeader = request.header("Range")
        if (rangeHeader != null && request.method == HttpMethod.GET) {
            val ifRange = request.header("If-Range")
            if (ifRange == null || ETags.matches(ifRange, file.etag, weakComparison = false)) {
                when (val result = Ranges.parse(rangeHeader, file.bytes.size.toLong())) {
                    is RangeResult.Single -> {
                        val slice = Ranges.slice(file.bytes, result.range)
                        return HttpResponse(
                            HttpStatus.PARTIAL_CONTENT,
                            Headers.of(
                                "Content-Type" to file.contentType.toString(),
                                "Content-Range" to result.range.contentRange(file.bytes.size.toLong()),
                                "Accept-Ranges" to "bytes",
                                "ETag" to file.etag,
                                "Cache-Control" to cache.serialize(),
                            ),
                            slice,
                        )
                    }
                    is RangeResult.Unsatisfiable -> return HttpResponse(
                        HttpStatus.RANGE_NOT_SATISFIABLE,
                        Headers.of("Content-Range" to "bytes */${file.bytes.size}"),
                    )
                    else -> Unit
                }
            }
        }
        val body = if (request.method == HttpMethod.HEAD) ByteArray(0) else file.bytes
        return HttpResponse(
            HttpStatus.OK,
            Headers.of(
                "Content-Type" to file.contentType.toString(),
                "Content-Length" to file.bytes.size.toString(),
                "Accept-Ranges" to "bytes",
                "ETag" to file.etag,
                "Cache-Control" to cache.serialize(),
                "X-Content-Type-Options" to "nosniff",
            ),
            body,
        )
    }

    fun paths(): List<String> = byPath.keys.sorted()

    companion object {
        fun normalize(path: String): String {
            val decoded = PercentCodec.decode(path) ?: path
            val parts = mutableListOf<String>()
            for (part in decoded.replace('\\', '/').split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    else -> parts += part
                }
            }
            return parts.joinToString("/")
        }

        fun isSafeRelative(path: String): Boolean {
            val decoded = PercentCodec.decode(path) ?: return false
            return !decoded.contains('\u0000') &&
                !decoded.startsWith("/") &&
                decoded.split('/').none { it == ".." }
        }
    }
}

/** Render queue model: priority + fairness across accounts, lease/heartbeat for
 *  workers, deterministic chunk planning. The engine executes; this schedules. */
data class QueueEntry(
    val jobId: String,
    val accountId: String,
    val priority: Int,
    val enqueuedAtMs: Long,
    val framesTotal: Long,
)

class RenderQueue(
    val maxPerAccountConcurrent: (String) -> Int,
) {
    private val waiting = mutableListOf<QueueEntry>()
    private val running = mutableMapOf<String, QueueEntry>()
    private val leases = mutableMapOf<String, Long>()

    fun enqueue(entry: QueueEntry) {
        require(waiting.none { it.jobId == entry.jobId } && entry.jobId !in running) {
            "job already queued"
        }
        waiting += entry
    }

    /** Aging: +1 effective priority per minute waited, so low priority still runs. */
    fun effectivePriority(
        entry: QueueEntry,
        nowMs: Long,
    ): Long = entry.priority + (nowMs - entry.enqueuedAtMs) / 60_000

    fun next(nowMs: Long): QueueEntry? {
        val runningByAccount = running.values.groupingBy { it.accountId }.eachCount()
        val eligible =
            waiting.filter {
                (runningByAccount[it.accountId] ?: 0) < maxPerAccountConcurrent(it.accountId)
            }
        val chosen =
            eligible.maxWithOrNull(
                compareBy<QueueEntry> { effectivePriority(it, nowMs) }
                    .thenBy { -it.enqueuedAtMs },
            ) ?: return null
        waiting.remove(chosen)
        running[chosen.jobId] = chosen
        leases[chosen.jobId] = nowMs
        return chosen
    }

    fun heartbeat(
        jobId: String,
        nowMs: Long,
    ): Boolean {
        if (jobId !in running) return false
        leases[jobId] = nowMs
        return true
    }

    fun finish(jobId: String): Boolean {
        leases.remove(jobId)
        return running.remove(jobId) != null
    }

    fun cancelWaiting(jobId: String): Boolean = waiting.removeAll { it.jobId == jobId }

    /** Jobs whose worker stopped heartbeating; caller requeues or fails them. */
    fun expiredLeases(
        nowMs: Long,
        leaseMs: Long,
    ): List<String> = leases.filter { nowMs - it.value > leaseMs }.keys.toList()

    fun positionOf(
        jobId: String,
        nowMs: Long,
    ): Int {
        val sorted =
            waiting.sortedWith(
                compareByDescending<QueueEntry> { effectivePriority(it, nowMs) }
                    .thenBy { it.enqueuedAtMs },
            )
        return sorted.indexOfFirst { it.jobId == jobId }
    }

    fun waitingCount() = waiting.size

    fun runningCount() = running.size

    fun runningFor(accountId: String) = running.values.count { it.accountId == accountId }
}

object ChunkPlanner {
    data class Chunk(
        val index: Int,
        val frameStart: Long,
        val frameEndExclusive: Long,
    ) {
        val frames get() = frameEndExclusive - frameStart
    }

    /** Deterministic split: chunk sizes differ by at most one frame. */
    fun plan(
        framesTotal: Long,
        workers: Int,
        minChunkFrames: Long = 30,
    ): List<Chunk> {
        require(framesTotal >= 0 && workers >= 1)
        if (framesTotal == 0L) return emptyList()
        val count =
            minOf(
                workers.toLong(),
                maxOf(1, framesTotal / maxOf(1, minChunkFrames)),
            ).toInt()
        val base = framesTotal / count
        val extra = (framesTotal % count).toInt()
        val out = mutableListOf<Chunk>()
        var start = 0L
        for (i in 0 until count) {
            val size = base + if (i < extra) 1 else 0
            out += Chunk(i, start, start + size)
            start += size
        }
        return out
    }

    fun aggregateProgress(
        chunks: List<Chunk>,
        doneByChunk: Map<Int, Long>,
    ): Pair<Long, Long> {
        val total = chunks.sumOf { it.frames }
        val done = chunks.sumOf { minOf(it.frames, doneByChunk[it.index] ?: 0) }
        return done to total
    }
}
