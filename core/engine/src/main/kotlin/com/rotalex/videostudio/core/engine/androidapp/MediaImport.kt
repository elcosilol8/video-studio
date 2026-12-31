package com.rotalex.videostudio.core.engine.androidapp

/**
 * Media import model: picker results, validation, copy/transcode planning,
 * duplicate detection and storage checks. The shell uses the Android Photo
 * Picker / SAF and Media3 Transformer for transcoding; the decisions about
 * what is acceptable and what work is needed are made here.
 */
public enum class MediaKind { VIDEO, AUDIO, IMAGE, FONT, UNKNOWN }

public data class PickedMedia(
    public val uri: String,
    public val displayName: String,
    public val mimeType: String?,
    public val sizeBytes: Long,
    public val durationMs: Long? = null,
    public val widthPx: Int? = null,
    public val heightPx: Int? = null,
    public val rotationDegrees: Int = 0,
    public val contentHash: String? = null,
) {
    public val kind: MediaKind get() = mediaKindFor(mimeType, displayName)
    public val extension: String
        get() = displayName.substringAfterLast('.', "").lowercase()

    /** Dimensions after applying container rotation metadata. */
    public val displayWidthPx: Int?
        get() = if (rotationDegrees % 180 == 0) widthPx else heightPx
    public val displayHeightPx: Int?
        get() = if (rotationDegrees % 180 == 0) heightPx else widthPx
}

public fun mediaKindFor(
    mimeType: String?,
    fileName: String,
): MediaKind {
    val mime = mimeType?.lowercase()
    if (mime != null) {
        return when {
            mime.startsWith("video/") -> MediaKind.VIDEO
            mime.startsWith("audio/") -> MediaKind.AUDIO
            mime.startsWith("image/") -> MediaKind.IMAGE
            mime.startsWith("font/") || mime == "application/x-font-ttf" -> MediaKind.FONT
            else -> MediaKind.UNKNOWN
        }
    }
    return when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4", "mov", "mkv", "webm", "avi", "m4v", "3gp" -> MediaKind.VIDEO
        "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" -> MediaKind.AUDIO
        "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "bmp" -> MediaKind.IMAGE
        "ttf", "otf", "woff", "woff2" -> MediaKind.FONT
        else -> MediaKind.UNKNOWN
    }
}

public data class ImportLimits(
    public val maxFileBytes: Long = 2 * Bytes.GB,
    public val maxVideoDurationMs: Long = 60L * 60 * 1000,
    public val maxImagePixels: Long = 50_000_000,
    public val maxBatchCount: Int = 50,
    public val allowedKinds: Set<MediaKind> =
        setOf(
            MediaKind.VIDEO,
            MediaKind.AUDIO,
            MediaKind.IMAGE,
            MediaKind.FONT,
        ),
) {
    public companion object {
        public fun forPlan(plan: PlanTier): ImportLimits =
            when (plan) {
                PlanTier.FREE -> ImportLimits(maxFileBytes = 500 * Bytes.MB)
                PlanTier.CREATOR -> ImportLimits(maxFileBytes = 2 * Bytes.GB)
                PlanTier.PRO, PlanTier.TEAM -> ImportLimits(maxFileBytes = 8 * Bytes.GB)
            }
    }
}

public sealed interface ImportVerdict {
    public data class Accepted(
        public val plan: ImportPlan,
    ) : ImportVerdict

    public data class Rejected(
        public val reason: String,
        public val detail: String,
    ) : ImportVerdict

    public data class Duplicate(
        public val existingAssetId: AssetId,
    ) : ImportVerdict
}

public enum class ImportAction {
    COPY_AS_IS,

    /** Rewrap container without re-encoding (e.g. MOV -> MP4). */
    REMUX,

    /** Re-encode to the editing-friendly intermediate format. */
    TRANSCODE,

    /** Generate a proxy for editing, keep the original. */
    GENERATE_PROXY,
    EXTRACT_AUDIO_WAVEFORM,
    GENERATE_THUMBNAIL,
}

public data class ImportPlan(
    public val media: PickedMedia,
    public val actions: List<ImportAction>,
    public val estimatedStoredBytes: Long,
    public val targetFileName: String,
)

private val EDIT_FRIENDLY_VIDEO = setOf("mp4", "m4v")
private val REMUXABLE_VIDEO = setOf("mov", "mkv", "webm")
private val EDIT_FRIENDLY_AUDIO = setOf("wav", "m4a", "mp3")
private val EDIT_FRIENDLY_IMAGE = setOf("jpg", "jpeg", "png", "webp")

/**
 * Validates one picked item and plans the import work. [existingHashes]
 * maps content hash -> asset id for duplicate detection.
 */
public fun planImport(
    media: PickedMedia,
    limits: ImportLimits,
    existingHashes: Map<String, AssetId> = emptyMap(),
    freeStorageBytes: Long = Long.MAX_VALUE,
): ImportVerdict {
    if (media.kind == MediaKind.UNKNOWN || media.kind !in limits.allowedKinds) {
        return ImportVerdict.Rejected("unsupported_type", media.mimeType ?: media.extension)
    }
    if (media.sizeBytes <= 0) {
        return ImportVerdict.Rejected("empty_file", media.displayName)
    }
    if (media.sizeBytes > limits.maxFileBytes) {
        return ImportVerdict.Rejected(
            "file_too_large",
            "${Bytes.format(media.sizeBytes)} > ${Bytes.format(limits.maxFileBytes)}",
        )
    }
    if (media.kind == MediaKind.VIDEO &&
        (media.durationMs ?: 0) > limits.maxVideoDurationMs
    ) {
        return ImportVerdict.Rejected("video_too_long", Timecode.formatShort(media.durationMs ?: 0))
    }
    if (media.kind == MediaKind.IMAGE) {
        val pixels = (media.widthPx ?: 0).toLong() * (media.heightPx ?: 0)
        if (pixels > limits.maxImagePixels) {
            return ImportVerdict.Rejected("image_too_large", "$pixels pixels")
        }
    }
    val hash = media.contentHash
    if (hash != null) {
        existingHashes[hash]?.let { return ImportVerdict.Duplicate(it) }
    }

    val actions = ArrayList<ImportAction>()
    var storedBytes = media.sizeBytes
    when (media.kind) {
        MediaKind.VIDEO -> {
            when (media.extension) {
                in EDIT_FRIENDLY_VIDEO -> actions += ImportAction.COPY_AS_IS
                in REMUXABLE_VIDEO -> actions += ImportAction.REMUX
                else -> actions += ImportAction.TRANSCODE
            }
            // 4K+ sources get an editing proxy on typical phones.
            if ((media.displayHeightPx ?: 0) > 1440) {
                actions += ImportAction.GENERATE_PROXY
                storedBytes += media.sizeBytes / 8
            }
            actions += ImportAction.GENERATE_THUMBNAIL
            actions += ImportAction.EXTRACT_AUDIO_WAVEFORM
        }
        MediaKind.AUDIO -> {
            actions +=
                if (media.extension in EDIT_FRIENDLY_AUDIO) {
                    ImportAction.COPY_AS_IS
                } else {
                    ImportAction.TRANSCODE
                }
            actions += ImportAction.EXTRACT_AUDIO_WAVEFORM
        }
        MediaKind.IMAGE -> {
            actions +=
                if (media.extension in EDIT_FRIENDLY_IMAGE) {
                    ImportAction.COPY_AS_IS
                } else {
                    ImportAction.TRANSCODE
                }
            actions += ImportAction.GENERATE_THUMBNAIL
        }
        MediaKind.FONT -> actions += ImportAction.COPY_AS_IS
        MediaKind.UNKNOWN -> Unit
    }

    if (storedBytes > freeStorageBytes) {
        return ImportVerdict.Rejected(
            "insufficient_storage",
            "needs ${Bytes.format(storedBytes)}, ${Bytes.format(freeStorageBytes)} free",
        )
    }

    return ImportVerdict.Accepted(
        ImportPlan(
            media = media,
            actions = actions,
            estimatedStoredBytes = storedBytes,
            targetFileName = sanitiseFileName(media.displayName),
        ),
    )
}

/** Batch planning: applies per-file rules plus batch count/storage totals. */
public data class BatchImportPlan(
    public val accepted: List<ImportPlan>,
    public val rejected: List<Pair<PickedMedia, String>>,
    public val duplicates: List<Pair<PickedMedia, AssetId>>,
    public val totalStoredBytes: Long,
)

public fun planBatchImport(
    items: List<PickedMedia>,
    limits: ImportLimits,
    existingHashes: Map<String, AssetId> = emptyMap(),
    freeStorageBytes: Long = Long.MAX_VALUE,
): BatchImportPlan {
    val accepted = ArrayList<ImportPlan>()
    val rejected = ArrayList<Pair<PickedMedia, String>>()
    val duplicates = ArrayList<Pair<PickedMedia, AssetId>>()
    var remainingStorage = freeStorageBytes
    // Duplicates inside the batch itself collapse too.
    val seenHashes = HashMap(existingHashes)
    items.forEachIndexed { index, media ->
        if (index >= limits.maxBatchCount) {
            rejected += media to "batch_limit"
            return@forEachIndexed
        }
        when (val verdict = planImport(media, limits, seenHashes, remainingStorage)) {
            is ImportVerdict.Accepted -> {
                accepted += verdict.plan
                remainingStorage -= verdict.plan.estimatedStoredBytes
                media.contentHash?.let { hash ->
                    seenHashes[hash] = AssetId("pending-${accepted.size}")
                }
            }
            is ImportVerdict.Rejected -> rejected += media to verdict.reason
            is ImportVerdict.Duplicate -> duplicates += media to verdict.existingAssetId
        }
    }
    return BatchImportPlan(
        accepted = accepted,
        rejected = rejected,
        duplicates = duplicates,
        totalStoredBytes = accepted.sumOf { it.estimatedStoredBytes },
    )
}

/** File names safe for internal storage and sharing intents. */
public fun sanitiseFileName(name: String): String {
    val cleaned =
        name
            .trim()
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
    val base = if (cleaned.none { it.isLetterOrDigit() }) "media" else cleaned
    return if (base.length <= 120) {
        base
    } else {
        val ext = base.substringAfterLast('.', "")
        val stem = base.substringBeforeLast('.').take(120 - ext.length - 1)
        if (ext.isEmpty()) stem else "$stem.$ext"
    }
}

/** Upload planning for imported assets: chunked, resumable. */
public data class UploadChunk(
    public val index: Int,
    public val offsetBytes: Long,
    public val sizeBytes: Long,
)

public fun planUploadChunks(
    totalBytes: Long,
    chunkBytes: Long = 5 * Bytes.MB,
    alreadyUploadedBytes: Long = 0,
): List<UploadChunk> {
    require(totalBytes >= 0) { "negative size" }
    require(chunkBytes > 0) { "chunk size must be positive" }
    val start = alreadyUploadedBytes.coerceIn(0, totalBytes)
    val chunks = ArrayList<UploadChunk>()
    var offset = start
    var index = (start / chunkBytes).toInt()
    while (offset < totalBytes) {
        val size = minOf(chunkBytes, totalBytes - offset)
        chunks += UploadChunk(index, offset, size)
        offset += size
        index++
    }
    return chunks
}

public data class UploadProgress(
    public val uploadedBytes: Long,
    public val totalBytes: Long,
    public val startedAtMs: EpochMs,
) {
    public val fraction: Progress get() = Progress.of(uploadedBytes, totalBytes)

    public fun etaMs(nowMs: EpochMs): Long? {
        if (uploadedBytes <= 0) return null
        val elapsed = nowMs - startedAtMs
        if (elapsed <= 0) return null
        val bytesPerMs = uploadedBytes.toDouble() / elapsed
        return ((totalBytes - uploadedBytes) / bytesPerMs).toLong()
    }
}
