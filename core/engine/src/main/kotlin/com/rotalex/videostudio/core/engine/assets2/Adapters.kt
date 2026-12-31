package com.rotalex.videostudio.core.engine.assets2

/**
 * Adapter seams for external capabilities (probing, object storage, image
 * decoding, malware scanning, transcode execution) plus deterministic fakes.
 *
 * Library policy (Jessica, 2026-12-30): where a good Kotlin/KMP library
 * exists it plugs in behind these interfaces; the compiled package itself
 * stays dependency-free. Research and justification live in
 * docs/numero-104.md; nothing here pretends an unverified integration.
 */

/** Probes a stored file and returns normalized metadata. */
interface MediaProber {
    val name: String

    fun probe(
        storageKey: String,
        headerBytes: ByteArray,
    ): AssetResult<MediaProbe>
}

/** Object storage for asset bytes, addressed by content hash shard path. */
interface ObjectStorage {
    fun put(
        key: String,
        bytes: ByteArray,
    ): AssetResult<String>

    fun get(key: String): AssetResult<ByteArray>

    fun exists(key: String): Boolean

    fun delete(key: String): AssetResult<Boolean>

    fun sizeOf(key: String): Long?

    fun listKeys(prefix: String): List<String>
}

/** Decodes an image into grayscale pixels for perceptual hashing. */
interface GrayscaleDecoder {
    fun decode(storageKey: String): AssetResult<GrayscaleImage>
}

data class GrayscaleImage(
    val pixels: IntArray,
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0 && pixels.size >= width * height) {
            "invalid grayscale image"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GrayscaleImage) return false
        return width == other.width &&
            height == other.height &&
            pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int = 31 * (31 * width + height) + pixels.contentHashCode()
}

enum class ScanVerdict { CLEAN, INFECTED, SUSPICIOUS, NOT_SCANNED }

data class ScanResult(
    val verdict: ScanVerdict,
    val engine: String,
    val signature: String? = null,
    val scannedAtMs: Long = 0,
) {
    val isClean: Boolean get() = verdict == ScanVerdict.CLEAN
}

interface MalwareScanner {
    val name: String

    fun scan(
        bytes: ByteArray,
        fileName: String,
    ): ScanResult
}

enum class TranscodeState { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

data class TranscodeJobStatus(
    val variantId: String,
    val state: TranscodeState,
    val progressRatio: Double,
    val outputKey: String? = null,
    val error: String? = null,
)

/** Executes a [TranscodePlan]; progress is polled, never pushed. */
interface TranscodeExecutor {
    fun submit(
        sourceKey: String,
        plan: TranscodePlan,
    ): AssetResult<String>

    fun status(jobId: String): AssetResult<List<TranscodeJobStatus>>

    fun cancel(jobId: String): AssetResult<Boolean>
}

/** Storage key conventions: content-addressed, account-scoped. */
object StorageKeys {
    fun originalKey(
        accountId: String,
        hash: ContentHash,
        extension: String,
    ): String {
        val ext = extension.lowercase().removePrefix(".")
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        return "accounts/$accountId/originals/${hash.shardPath()}$suffix"
    }

    fun variantKey(
        accountId: String,
        sourceHash: ContentHash,
        variant: PlannedVariant,
    ): String {
        val ext =
            variant.container?.extension
                ?: variant.imageFormat?.id?.replace("jpeg", "jpg")
                ?: "bin"
        return "accounts/$accountId/variants/${sourceHash.short(16)}/${variant.id}.$ext"
    }

    fun quarantineKey(
        accountId: String,
        hash: ContentHash,
    ): String = "accounts/$accountId/quarantine/${hash.shardPath()}"

    fun trashKey(
        accountId: String,
        assetId: AssetId,
        hash: ContentHash,
    ): String = "accounts/$accountId/trash/${assetId.value}-${hash.short(12)}"

    /** Parses the hash back out of an original key, when present. */
    fun hashFromOriginalKey(key: String): ContentHash? {
        val parts = key.split('/')
        if (parts.size < 5) return null
        val last = parts.last().substringBefore('.')
        return if (ContentHash.isValid(last)) ContentHash(last) else null
    }
}

/** In-memory object storage fake with ETag-style content hashes. */
class InMemoryObjectStorage : ObjectStorage {
    private val objects = LinkedHashMap<String, ByteArray>()

    override fun put(
        key: String,
        bytes: ByteArray,
    ): AssetResult<String> {
        if (key.isBlank() || FileNameSanitizer.isPathTraversal(key)) {
            return AssetResult.err(AssetErrorCode.INVALID_NAME, "unsafe storage key: $key")
        }
        objects[key] = bytes.copyOf()
        return AssetResult.ok(Hashing.sha256Hex(bytes))
    }

    override fun get(key: String): AssetResult<ByteArray> {
        val bytes =
            objects[key]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "object not found: $key")
        return AssetResult.ok(bytes.copyOf())
    }

    override fun exists(key: String): Boolean = objects.containsKey(key)

    override fun delete(key: String): AssetResult<Boolean> = AssetResult.ok(objects.remove(key) != null)

    override fun sizeOf(key: String): Long? = objects[key]?.size?.toLong()

    override fun listKeys(prefix: String): List<String> = objects.keys.filter { it.startsWith(prefix) }.sorted()

    val objectCount: Int get() = objects.size

    fun totalBytes(): Long = objects.values.sumOf { it.size.toLong() }

    /** Moves an object (tier transition in the fake). */
    fun move(
        fromKey: String,
        toKey: String,
    ): AssetResult<Boolean> {
        val bytes =
            objects[fromKey]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "object not found: $fromKey")
        objects[toKey] = bytes
        objects.remove(fromKey)
        return AssetResult.ok(true)
    }
}

/**
 * Prober fake: derives a plausible probe from the sniffed type and the
 * file name, so pipeline tests do not need real media files.
 */
class FakeProber(
    private val canned: Map<String, MediaProbe> = emptyMap(),
) : MediaProber {
    override val name: String = "fake-prober"

    override fun probe(
        storageKey: String,
        headerBytes: ByteArray,
    ): AssetResult<MediaProbe> {
        canned[storageKey]?.let { return AssetResult.ok(it) }
        val mime =
            MagicSniffer.sniff(headerBytes)
                ?: MimeRegistry.byExtension(MimeRegistry.extensionOf(storageKey))
                ?: return AssetResult.err(
                    AssetErrorCode.UNSUPPORTED_FORMAT,
                    "cannot identify $storageKey",
                )
        val kind = MediaKind.fromMime(mime)
        val probe =
            when (kind) {
                MediaKind.VIDEO ->
                    MediaProbe(
                        containerFormat = mime.subtype,
                        durationMs = 60_000,
                        sizeBytes = 0,
                        streams =
                            listOf(
                                VideoStream(
                                    index = 0,
                                    codec = "h264",
                                    dimensions = Dimensions.FHD,
                                    frameRate = Rational.FPS_30,
                                    bitrateBps = 8_000_000,
                                ),
                                AudioStream(
                                    index = 1,
                                    codec = "aac",
                                    sampleRateHz = 48000,
                                    channels = 2,
                                    bitrateBps = 128_000,
                                ),
                            ),
                        probedWith = name,
                    )
                MediaKind.AUDIO ->
                    MediaProbe(
                        containerFormat = mime.subtype,
                        durationMs = 180_000,
                        sizeBytes = 0,
                        streams =
                            listOf(
                                AudioStream(
                                    index = 0,
                                    codec = mime.subtype,
                                    sampleRateHz = 44100,
                                    channels = 2,
                                    bitrateBps = 192_000,
                                ),
                            ),
                        probedWith = name,
                    )
                MediaKind.IMAGE, MediaKind.VECTOR ->
                    MediaProbe(
                        containerFormat = mime.subtype,
                        durationMs = null,
                        sizeBytes = 0,
                        image = ImageInfo(Dimensions(1920, 1080), mime.subtype),
                        probedWith = name,
                    )
                MediaKind.FONT ->
                    MediaProbe(
                        containerFormat = mime.subtype,
                        durationMs = null,
                        sizeBytes = 0,
                        font = FontInfo(familyName = MimeRegistry.stemOf(storageKey)),
                        probedWith = name,
                    )
                MediaKind.SUBTITLE ->
                    MediaProbe(
                        containerFormat = mime.subtype,
                        durationMs = null,
                        sizeBytes = 0,
                        streams = listOf(SubtitleStream(index = 0, codec = mime.subtype)),
                        probedWith = name,
                    )
                else -> return AssetResult.err(
                    AssetErrorCode.UNSUPPORTED_FORMAT,
                    "fake prober cannot handle $mime",
                )
            }
        return AssetResult.ok(probe)
    }
}

/** Scanner fake with an EICAR-style test signature and extension rules. */
class FakeMalwareScanner(
    private val blockedSignatures: List<ByteArray> =
        listOf(
            "EICAR-STANDARD-ANTIVIRUS-TEST-FILE".toByteArray(Charsets.US_ASCII),
        ),
    private val blockedExtensions: Set<String> = setOf("exe", "bat", "scr", "ps1", "vbs"),
) : MalwareScanner {
    override val name: String = "fake-scanner"

    override fun scan(
        bytes: ByteArray,
        fileName: String,
    ): ScanResult {
        val extension = MimeRegistry.extensionOf(fileName)
        if (extension in blockedExtensions) {
            return ScanResult(ScanVerdict.SUSPICIOUS, name, "executable-extension:$extension")
        }
        for (signature in blockedSignatures) {
            if (containsSubsequence(bytes, signature)) {
                return ScanResult(ScanVerdict.INFECTED, name, "test-signature")
            }
        }
        return ScanResult(ScanVerdict.CLEAN, name)
    }

    private fun containsSubsequence(
        data: ByteArray,
        needle: ByteArray,
    ): Boolean {
        if (needle.isEmpty() || needle.size > data.size) return false
        outer@ for (start in 0..data.size - needle.size) {
            for (i in needle.indices) {
                if (data[start + i] != needle[i]) continue@outer
            }
            return true
        }
        return false
    }
}

/** Grayscale decoder fake returning a deterministic gradient. */
class FakeGrayscaleDecoder(
    private val width: Int = 64,
    private val height: Int = 64,
) : GrayscaleDecoder {
    override fun decode(storageKey: String): AssetResult<GrayscaleImage> {
        val seed = Hashing.sha256OfText(storageKey).hex
        val random = SeededRandom(seed.take(12).toLong(16))
        val base = random.nextInt(128)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] = (base + x * 255 / width + y) % 256
            }
        }
        return AssetResult.ok(GrayscaleImage(pixels, width, height))
    }
}

/**
 * Deterministic transcode executor fake: each poll advances every running
 * variant by a fixed step, so tests can drive a job to completion.
 */
class FakeTranscodeExecutor(
    private val stepRatio: Double = 0.34,
    private val failingVariantIds: Set<String> = emptySet(),
) : TranscodeExecutor {
    private class Job(
        val plan: TranscodePlan,
        val sourceKey: String,
    ) {
        var progress: Double = 0.0
        var cancelled: Boolean = false
    }

    private val jobs = LinkedHashMap<String, Job>()
    private var counter = 0

    override fun submit(
        sourceKey: String,
        plan: TranscodePlan,
    ): AssetResult<String> {
        counter++
        val jobId = "job-$counter"
        jobs[jobId] = Job(plan, sourceKey)
        return AssetResult.ok(jobId)
    }

    override fun status(jobId: String): AssetResult<List<TranscodeJobStatus>> {
        val job =
            jobs[jobId]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "job not found: $jobId")
        if (!job.cancelled && job.progress < 1.0) {
            job.progress = minOf(1.0, job.progress + stepRatio)
        }
        val statuses =
            job.plan.variants.map { variant ->
                when {
                    job.cancelled ->
                        TranscodeJobStatus(
                            variant.id,
                            TranscodeState.CANCELLED,
                            job.progress,
                        )
                    variant.id in failingVariantIds && job.progress >= 1.0 ->
                        TranscodeJobStatus(
                            variant.id,
                            TranscodeState.FAILED,
                            1.0,
                            error = "simulated failure",
                        )
                    job.progress >= 1.0 ->
                        TranscodeJobStatus(
                            variant.id,
                            TranscodeState.SUCCEEDED,
                            1.0,
                            outputKey = "variants/${variant.id}",
                        )
                    else ->
                        TranscodeJobStatus(
                            variant.id,
                            TranscodeState.RUNNING,
                            job.progress,
                        )
                }
            }
        return AssetResult.ok(statuses)
    }

    override fun cancel(jobId: String): AssetResult<Boolean> {
        val job =
            jobs[jobId]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "job not found: $jobId")
        job.cancelled = true
        return AssetResult.ok(true)
    }

    /** Completion check without advancing progress (unlike [status]). */
    fun isComplete(jobId: String): Boolean {
        val job = jobs[jobId] ?: return false
        return job.cancelled || job.progress >= 1.0
    }
}

/**
 * Facade wiring the pieces together for the common import flow:
 * store bytes -> hash -> sniff -> probe -> validate -> catalogue.
 * Used by tests as the reference integration; production wiring replaces
 * the fakes with real adapters behind the same interfaces.
 */
class AssetImportService(
    private val catalog: AssetCatalog,
    private val storage: ObjectStorage,
    private val prober: MediaProber,
    private val scanner: MalwareScanner,
    private val limits: ImportLimits = ImportLimits(),
) {
    data class ImportOutcome(
        val verdict: ImportVerdict,
        val asset: AssetRecord?,
        val storageKey: String?,
    )

    fun importBytes(
        accountId: String,
        fileName: String,
        bytes: ByteArray,
        declaredMime: MimeType?,
        licenseId: LicenseId?,
        ownerId: String,
        tags: Set<String>,
        nowMs: Long,
        source: AssetSource = AssetSource.UPLOAD,
    ): ImportOutcome {
        val hash = Hashing.sha256(bytes)
        val header = bytes.copyOf(minOf(bytes.size, 8192))
        val provisionalKey =
            StorageKeys.originalKey(
                accountId,
                hash,
                MimeRegistry.extensionOf(fileName),
            )
        val probe =
            prober
                .probe(provisionalKey, header)
                .getOrNull()
                ?.copy(sizeBytes = bytes.size.toLong(), probedAtMs = nowMs)
        val scan = scanner.scan(bytes, fileName)
        val existingHashes =
            catalog
                .all()
                .filter { it.accountId == accountId }
                .associate { it.hash to it.id }
        val candidate =
            ImportCandidate(
                fileName = fileName,
                sizeBytes = bytes.size.toLong(),
                declaredMime = declaredMime,
                headerBytes = header,
                hash = hash,
                probe = probe,
                licenseId = licenseId,
                source = source,
                tags = tags,
            )
        val verdict =
            ImportValidator.validate(
                candidate,
                limits,
                existingHashes,
                scanClean =
                    when (scan.verdict) {
                        ScanVerdict.CLEAN -> true
                        ScanVerdict.NOT_SCANNED -> null
                        else -> false
                    },
            )
        if (verdict.decision == ImportDecision.REJECT) {
            return ImportOutcome(verdict, null, null)
        }
        val storageKey =
            if (verdict.decision == ImportDecision.QUARANTINE) {
                StorageKeys.quarantineKey(accountId, hash)
            } else {
                provisionalKey
            }
        val putResult = storage.put(storageKey, bytes)
        if (putResult.isErr) {
            return ImportOutcome(verdict, null, null)
        }
        val counter = catalog.size.toLong()
        val asset =
            AssetRecord(
                id = AssetId.derived(hash, counter),
                accountId = accountId,
                name = catalog.uniqueName(accountId, verdict.sanitizedName),
                kind = verdict.detectedKind,
                mime = verdict.detectedMime ?: MimeType.OCTET_STREAM,
                sizeBytes = bytes.size.toLong(),
                hash = hash,
                status =
                    if (verdict.decision == ImportDecision.ACCEPT) {
                        AssetStatus.ACTIVE
                    } else {
                        AssetStatus.QUARANTINED
                    },
                source = source,
                ownerId = ownerId,
                tags = normalizeTags(tags),
                licenseId = licenseId,
                durationMs = probe?.durationMs,
                dimensions = probe?.dimensions(),
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
                metadata = mapOf("storageKey" to storageKey),
            )
        val added = catalog.add(asset, actorId = ownerId)
        return ImportOutcome(verdict, added.getOrNull(), storageKey)
    }
}
