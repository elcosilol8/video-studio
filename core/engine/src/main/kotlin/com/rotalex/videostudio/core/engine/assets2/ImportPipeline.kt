package com.rotalex.videostudio.core.engine.assets2

/**
 * Import pipeline validation: magic-byte sniffing, file-name sanitization,
 * per-kind limits and a staged accept / quarantine / reject decision for
 * single files and batches. Reading bytes and probing are adapter concerns;
 * this file decides whether what arrived may enter the catalog.
 */

/** One magic-byte signature. [offset] allows formats like MP4 `ftyp`. */
data class MagicSignature(
    val name: String,
    val mime: MimeType,
    val offset: Int,
    val bytes: ByteArray,
    val mask: ByteArray? = null,
) {
    fun matches(data: ByteArray): Boolean {
        if (data.size < offset + bytes.size) return false
        for (i in bytes.indices) {
            val expected = bytes[i].toInt() and 0xFF
            val actual = data[offset + i].toInt() and 0xFF
            val maskValue = mask?.get(i)?.toInt()?.and(0xFF) ?: 0xFF
            if ((actual and maskValue) != (expected and maskValue)) return false
        }
        return true
    }
}

private fun magic(
    name: String,
    mime: String,
    offset: Int,
    vararg bytes: Int,
): MagicSignature =
    MagicSignature(
        name,
        MimeType.parse(mime)!!,
        offset,
        ByteArray(bytes.size) { bytes[it].toByte() },
    )

private fun asciiMagic(
    name: String,
    mime: String,
    offset: Int,
    text: String,
): MagicSignature = MagicSignature(name, MimeType.parse(mime)!!, offset, text.toByteArray(Charsets.US_ASCII))

object MagicSniffer {
    val signatures: List<MagicSignature> =
        listOf(
            magic("PNG", "image/png", 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            magic("JPEG", "image/jpeg", 0, 0xFF, 0xD8, 0xFF),
            asciiMagic("GIF87", "image/gif", 0, "GIF87a"),
            asciiMagic("GIF89", "image/gif", 0, "GIF89a"),
            asciiMagic("RIFF", "application/octet-stream", 0, "RIFF"),
            asciiMagic("WEBP", "image/webp", 8, "WEBP"),
            asciiMagic("WAVE", "audio/wav", 8, "WAVE"),
            asciiMagic("AVI", "video/x-msvideo", 8, "AVI "),
            asciiMagic("ftyp", "video/mp4", 4, "ftyp"),
            asciiMagic("ftyp-qt", "video/quicktime", 4, "ftypqt"),
            magic("EBML", "video/webm", 0, 0x1A, 0x45, 0xDF, 0xA3),
            asciiMagic("OggS", "audio/ogg", 0, "OggS"),
            asciiMagic("fLaC", "audio/flac", 0, "fLaC"),
            asciiMagic("ID3", "audio/mpeg", 0, "ID3"),
            magic("MP3-frame", "audio/mpeg", 0, 0xFF, 0xFB),
            asciiMagic("FORM", "audio/aiff", 0, "FORM"),
            asciiMagic("PDF", "application/pdf", 0, "%PDF-"),
            magic("ZIP", "application/zip", 0, 0x50, 0x4B, 0x03, 0x04),
            magic("gzip", "application/gzip", 0, 0x1F, 0x8B),
            magic("TTF", "font/ttf", 0, 0x00, 0x01, 0x00, 0x00),
            asciiMagic("OTF", "font/otf", 0, "OTTO"),
            asciiMagic("WOFF", "font/woff", 0, "wOFF"),
            asciiMagic("WOFF2", "font/woff2", 0, "wOF2"),
            asciiMagic("BMP", "image/bmp", 0, "BM"),
            magic("TIFF-LE", "image/tiff", 0, 0x49, 0x49, 0x2A, 0x00),
            magic("TIFF-BE", "image/tiff", 0, 0x4D, 0x4D, 0x00, 0x2A),
            asciiMagic("FLV", "video/x-flv", 0, "FLV"),
            magic("MPEG-PS", "video/mpeg", 0, 0x00, 0x00, 0x01, 0xBA),
            magic("MPEG-TS", "video/mp2t", 0, 0x47),
            asciiMagic("WEBVTT", "text/vtt", 0, "WEBVTT"),
            magic("PSD", "image/vnd.adobe.photoshop", 0, 0x38, 0x42, 0x50, 0x53),
            magic("ICO", "image/x-icon", 0, 0x00, 0x00, 0x01, 0x00),
            asciiMagic("ftyp-avif", "image/avif", 4, "ftypavif"),
            asciiMagic("ftyp-heic", "image/heic", 4, "ftypheic"),
            asciiMagic("ftyp-m4a", "audio/mp4", 4, "ftypM4A"),
        )

    /**
     * Sniffs the real type from the first bytes. More specific signatures
     * (longer / larger offset) win over generic container ones, so a WebP
     * is not reported as plain RIFF and an M4A is not reported as MP4.
     */
    fun sniff(header: ByteArray): MimeType? {
        val matches = signatures.filter { it.matches(header) }
        if (matches.isEmpty()) {
            return sniffText(header)
        }
        val best =
            matches.maxWithOrNull(
                compareBy<MagicSignature> { it.offset + it.bytes.size }
                    .thenBy { it.bytes.size },
            ) ?: return null
        // RIFF alone is ambiguous; only trust it when nothing else matched.
        if (best.name == "RIFF") return MimeType.OCTET_STREAM
        if (best.name == "ftyp") return refineFtyp(header)
        return best.mime
    }

    /** MP4-family brand refinement from the ftyp box. */
    fun refineFtyp(header: ByteArray): MimeType {
        if (header.size < 12) return MimeType.parse("video/mp4")!!
        val brand = String(header, 8, 4, Charsets.US_ASCII)
        return when {
            brand.startsWith("qt") -> MimeType.parse("video/quicktime")!!
            brand.startsWith("M4A") || brand.startsWith("M4B") ->
                MimeType.parse("audio/mp4")!!
            brand.startsWith("avif") || brand.startsWith("avis") ->
                MimeType.parse("image/avif")!!
            brand.startsWith("heic") ||
                brand.startsWith("heix") ||
                brand.startsWith("mif1") -> MimeType.parse("image/heic")!!
            brand.startsWith("3gp") -> MimeType.parse("video/3gpp")!!
            else -> MimeType.parse("video/mp4")!!
        }
    }

    /** Text formats detectable from content: SVG, SRT, JSON, plain text. */
    fun sniffText(header: ByteArray): MimeType? {
        if (header.isEmpty()) return null
        val text = String(header, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lower = text.lowercase()
        return when {
            lower.startsWith("<svg") || (lower.startsWith("<?xml") && lower.contains("<svg")) ->
                MimeType.parse("image/svg+xml")
            lower.startsWith("webvtt") -> MimeType.parse("text/vtt")
            Regex("^\\d+\\s*\\r?\\n\\d{2}:\\d{2}:\\d{2},\\d{3}\\s*-->").containsMatchIn(text) ->
                MimeType.parse("application/x-subrip")
            lower.startsWith("{") || lower.startsWith("[") ->
                MimeType.parse("application/json")
            ByteAnalysis.looksLikeText(header) -> MimeType.parse("text/plain")
            else -> null
        }
    }

    /** True when the declared type disagrees with the sniffed type. */
    fun isMismatch(
        declared: MimeType,
        sniffed: MimeType?,
    ): Boolean {
        if (sniffed == null) return false
        if (declared == sniffed) return false
        // Equivalent spellings that should not raise alarms.
        val equivalents =
            setOf(
                setOf("audio/wav", "audio/x-wav", "audio/wave"),
                setOf("image/jpeg", "image/jpg"),
                setOf("video/mp4", "video/x-m4v"),
                setOf("audio/mpeg", "audio/mp3"),
                setOf("font/ttf", "application/x-font-ttf"),
                setOf("font/otf", "application/x-font-otf"),
            )
        return equivalents.none { declared.toString() in it && sniffed.toString() in it }
    }
}

object FileNameSanitizer {
    private val RESERVED_WINDOWS =
        setOf(
            "con",
            "prn",
            "aux",
            "nul",
            "com1",
            "com2",
            "com3",
            "com4",
            "com5",
            "com6",
            "com7",
            "com8",
            "com9",
            "lpt1",
            "lpt2",
            "lpt3",
            "lpt4",
            "lpt5",
            "lpt6",
            "lpt7",
            "lpt8",
            "lpt9",
        )

    /** Problems found in a candidate file name. */
    fun problems(name: String): List<String> {
        val problems = ArrayList<String>()
        if (name.isBlank()) problems.add("blank name")
        if (name.contains('/') || name.contains('\\')) problems.add("path separator")
        if (name.contains('\u0000')) problems.add("null byte")
        if (name == "." || name == "..") problems.add("dot entry")
        if (name.startsWith(".")) problems.add("hidden file")
        if (name.endsWith(".") || name.endsWith(" ")) problems.add("trailing dot or space")
        if (name.length > 255) problems.add("longer than 255 characters")
        if (MimeRegistry.stemOf(name).lowercase() in RESERVED_WINDOWS) {
            problems.add("reserved device name")
        }
        val control = name.any { it.code < 0x20 || it.code == 0x7F }
        if (control) problems.add("control characters")
        val dangerous = name.any { it in "<>:\"|?*" }
        if (dangerous) problems.add("characters illegal on Windows")
        return problems
    }

    fun isSafe(name: String): Boolean = problems(name).isEmpty()

    /**
     * Produces a safe display name: strips paths, control and illegal
     * characters, collapses whitespace, caps length keeping the extension.
     */
    fun sanitize(
        name: String,
        maxLength: Int = 200,
    ): String {
        var base = name.substringAfterLast('/').substringAfterLast('\\')
        base = base.filter { it.code >= 0x20 && it.code != 0x7F }
        base = base.replace(Regex("[<>:\"|?*]"), " ")
        base =
            base
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim('.')
                .trim()
        base = base.replace(" .", ".")
        if (base.isEmpty()) base = "asset"
        if (MimeRegistry.stemOf(base).lowercase() in RESERVED_WINDOWS) {
            base = "_" + base
        }
        if (base.length > maxLength) {
            val ext = MimeRegistry.extensionOf(base)
            base =
                if (ext.isEmpty()) {
                    base.substring(0, maxLength).trim()
                } else {
                    val stem = MimeRegistry.stemOf(base)
                    stem.substring(0, maxOf(1, maxLength - ext.length - 1)).trim() + "." + ext
                }
        }
        return base
    }

    /** True when a relative path tries to escape its root. */
    fun isPathTraversal(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        if (normalized.startsWith("/") || Regex("^[a-zA-Z]:").containsMatchIn(normalized)) {
            return true
        }
        var depth = 0
        for (segment in normalized.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    depth--
                    if (depth < 0) return true
                }
                else -> depth++
            }
        }
        return false
    }
}

/** Per-kind import limits. */
data class ImportLimits(
    val maxBytesByKind: Map<MediaKind, Long> =
        mapOf(
            MediaKind.VIDEO to 20L * 1024 * 1024 * 1024,
            MediaKind.AUDIO to 2L * 1024 * 1024 * 1024,
            MediaKind.IMAGE to 200L * 1024 * 1024,
            MediaKind.VECTOR to 50L * 1024 * 1024,
            MediaKind.ANIMATION to 500L * 1024 * 1024,
            MediaKind.FONT to 50L * 1024 * 1024,
            MediaKind.SUBTITLE to 20L * 1024 * 1024,
            MediaKind.DOCUMENT to 200L * 1024 * 1024,
            MediaKind.DATA to 500L * 1024 * 1024,
            MediaKind.OTHER to 100L * 1024 * 1024,
        ),
    val maxDurationMs: Long = 12L * 60 * 60 * 1000,
    val maxPixels: Long = 200_000_000,
    val minDimension: Int = 1,
    val allowedKinds: Set<MediaKind> = MediaKind.entries.toSet() - MediaKind.OTHER,
    val requireLicense: Boolean = false,
    val requireProbe: Boolean = true,
    val rejectMimeMismatch: Boolean = false,
    val allowedExtensions: Set<String>? = null,
) {
    fun maxBytesFor(kind: MediaKind): Long = maxBytesByKind[kind] ?: Long.MAX_VALUE
}

/** Everything known about an incoming file before it enters the catalog. */
data class ImportCandidate(
    val fileName: String,
    val sizeBytes: Long,
    val declaredMime: MimeType?,
    val headerBytes: ByteArray,
    val hash: ContentHash?,
    val probe: MediaProbe?,
    val licenseId: LicenseId?,
    val source: AssetSource = AssetSource.UPLOAD,
    val tags: Set<String> = emptySet(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImportCandidate) return false
        return fileName == other.fileName &&
            sizeBytes == other.sizeBytes &&
            declaredMime == other.declaredMime &&
            headerBytes.contentEquals(other.headerBytes) &&
            hash == other.hash &&
            probe == other.probe &&
            licenseId == other.licenseId &&
            source == other.source &&
            tags == other.tags
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + headerBytes.contentHashCode()
        result = 31 * result + (hash?.hashCode() ?: 0)
        return result
    }
}

enum class ImportDecision { ACCEPT, QUARANTINE, REJECT }

enum class ImportStage {
    NAME,
    SIZE,
    SNIFF,
    HASH,
    PROBE,
    LIMITS,
    LICENSE,
    DUPLICATE,
    SCAN,
}

data class StageResult(
    val stage: ImportStage,
    val passed: Boolean,
    val issues: List<ValidationIssue>,
)

data class ImportVerdict(
    val decision: ImportDecision,
    val sanitizedName: String,
    val detectedMime: MimeType?,
    val detectedKind: MediaKind,
    val stages: List<StageResult>,
    val duplicateOf: AssetId?,
) {
    val allIssues: List<ValidationIssue> get() = stages.flatMap { it.issues }
    val isAccepted: Boolean get() = decision == ImportDecision.ACCEPT
}

object ImportValidator {
    /**
     * Runs every stage and folds findings into a decision:
     * BLOCKER -> REJECT, ERROR -> QUARANTINE, otherwise ACCEPT.
     * [existingHashes] maps content hash to the catalog id that owns it.
     */
    fun validate(
        candidate: ImportCandidate,
        limits: ImportLimits = ImportLimits(),
        existingHashes: Map<ContentHash, AssetId> = emptyMap(),
        scanClean: Boolean? = null,
    ): ImportVerdict {
        val stages = ArrayList<StageResult>()

        // NAME
        val nameIssues = IssueCollector()
        for (problem in FileNameSanitizer.problems(candidate.fileName)) {
            val severity =
                if (problem == "path separator" || problem == "null byte") {
                    IssueSeverity.BLOCKER
                } else {
                    IssueSeverity.WARNING
                }
            nameIssues.addAll(
                ValidationReport(
                    listOf(ValidationIssue(severity, "import.name", "fileName", problem)),
                ),
            )
        }
        val extension = MimeRegistry.extensionOf(candidate.fileName)
        if (limits.allowedExtensions != null && extension !in limits.allowedExtensions) {
            nameIssues.blocker(
                "import.extension",
                "fileName",
                "extension '.$extension' is not allowed",
            )
        }
        if (extension.isEmpty()) {
            nameIssues.warning("import.extension.missing", "fileName", "no file extension")
        }
        stages.add(stage(ImportStage.NAME, nameIssues))

        // SNIFF (before size/kind checks, which depend on the real type)
        val sniffed = MagicSniffer.sniff(candidate.headerBytes)
        val detectedMime =
            sniffed ?: candidate.declaredMime
                ?: MimeRegistry.byExtension(extension) ?: MimeType.OCTET_STREAM
        val detectedKind =
            candidate.probe?.inferredKind()?.takeIf { it != MediaKind.OTHER }
                ?: MediaKind.fromMime(detectedMime)
        val sniffIssues = IssueCollector()
        if (candidate.declaredMime != null && MagicSniffer.isMismatch(candidate.declaredMime, sniffed)) {
            val message = "declared ${candidate.declaredMime} but content looks like $sniffed"
            if (limits.rejectMimeMismatch) {
                sniffIssues.blocker("import.mime.mismatch", "declaredMime", message)
            } else {
                sniffIssues.error("import.mime.mismatch", "declaredMime", message)
            }
        }
        val extensionMime = MimeRegistry.byExtension(extension)
        if (extensionMime != null &&
            sniffed != null &&
            MagicSniffer.isMismatch(extensionMime, sniffed)
        ) {
            sniffIssues.warning(
                "import.extension.mismatch",
                "fileName",
                "extension implies $extensionMime but content looks like $sniffed",
            )
        }
        if (sniffed == null && candidate.headerBytes.isNotEmpty()) {
            sniffIssues.warning("import.sniff.unknown", "headerBytes", "unrecognized file signature")
        }
        if (detectedKind !in limits.allowedKinds) {
            sniffIssues.blocker(
                "import.kind",
                "kind",
                "media kind $detectedKind is not accepted",
            )
        }
        stages.add(stage(ImportStage.SNIFF, sniffIssues))

        // SIZE
        val sizeIssues = IssueCollector()
        if (candidate.sizeBytes <= 0) {
            sizeIssues.blocker("import.size.empty", "sizeBytes", "empty file")
        }
        val maxBytes = limits.maxBytesFor(detectedKind)
        if (candidate.sizeBytes > maxBytes) {
            sizeIssues.blocker(
                "import.size.too-large",
                "sizeBytes",
                "${ByteSize(candidate.sizeBytes).human()} exceeds " +
                    "${ByteSize(maxBytes).human()} limit for $detectedKind",
            )
        }
        stages.add(stage(ImportStage.SIZE, sizeIssues))

        // HASH
        val hashIssues = IssueCollector()
        if (candidate.hash == null) {
            hashIssues.error("import.hash.missing", "hash", "content hash not computed")
        }
        stages.add(stage(ImportStage.HASH, hashIssues))

        // PROBE + LIMITS
        val probeIssues = IssueCollector()
        val limitIssues = IssueCollector()
        val probe = candidate.probe
        if (probe == null) {
            if (limits.requireProbe &&
                detectedKind in
                setOf(
                    MediaKind.VIDEO,
                    MediaKind.AUDIO,
                    MediaKind.IMAGE,
                )
            ) {
                probeIssues.error("import.probe.missing", "probe", "media probe required")
            }
        } else {
            probeIssues.addAll(probe.validate())
            val duration = probe.durationMs
            if (duration != null && duration > limits.maxDurationMs) {
                limitIssues.blocker(
                    "import.duration",
                    "durationMs",
                    "duration ${formatDurationMs(duration)} exceeds limit",
                )
            }
            val dims = probe.dimensions()
            if (dims != null) {
                if (dims.pixels > limits.maxPixels) {
                    limitIssues.blocker(
                        "import.pixels",
                        "dimensions",
                        "$dims exceeds ${limits.maxPixels} pixel limit",
                    )
                }
                if (dims.width < limits.minDimension || dims.height < limits.minDimension) {
                    limitIssues.error("import.dimensions.small", "dimensions", "dimensions too small")
                }
            }
            if (probe.sizeBytes > 0 &&
                candidate.sizeBytes > 0 &&
                probe.sizeBytes != candidate.sizeBytes
            ) {
                probeIssues.warning(
                    "import.probe.size",
                    "probe",
                    "probe size ${probe.sizeBytes} != file size ${candidate.sizeBytes}",
                )
            }
        }
        stages.add(stage(ImportStage.PROBE, probeIssues))
        stages.add(stage(ImportStage.LIMITS, limitIssues))

        // LICENSE
        val licenseIssues = IssueCollector()
        if (candidate.licenseId == null) {
            if (limits.requireLicense) {
                licenseIssues.error("import.license.missing", "licenseId", "license required")
            } else {
                licenseIssues.warning("import.license.missing", "licenseId", "no license recorded")
            }
        }
        stages.add(stage(ImportStage.LICENSE, licenseIssues))

        // DUPLICATE
        val duplicateIssues = IssueCollector()
        val duplicateOf = candidate.hash?.let { existingHashes[it] }
        if (duplicateOf != null) {
            duplicateIssues.warning(
                "import.duplicate",
                "hash",
                "identical content already catalogued as $duplicateOf",
            )
        }
        stages.add(stage(ImportStage.DUPLICATE, duplicateIssues))

        // SCAN
        val scanIssues = IssueCollector()
        when (scanClean) {
            false -> scanIssues.blocker("import.scan", "scan", "malware scan flagged the file")
            null -> scanIssues.info("import.scan.skipped", "scan", "malware scan not run")
            true -> Unit
        }
        stages.add(stage(ImportStage.SCAN, scanIssues))

        val all = stages.flatMap { it.issues }
        val decision =
            when {
                all.any { it.severity == IssueSeverity.BLOCKER } -> ImportDecision.REJECT
                all.any { it.severity == IssueSeverity.ERROR } -> ImportDecision.QUARANTINE
                else -> ImportDecision.ACCEPT
            }
        return ImportVerdict(
            decision = decision,
            sanitizedName = FileNameSanitizer.sanitize(candidate.fileName),
            detectedMime = detectedMime,
            detectedKind = detectedKind,
            stages = stages,
            duplicateOf = duplicateOf,
        )
    }

    private fun stage(
        stage: ImportStage,
        collector: IssueCollector,
    ): StageResult {
        val report = collector.build()
        return StageResult(stage, !report.hasErrors, report.issues)
    }
}

/** Batch import planning: in-batch dedup and name collision resolution. */
data class BatchImportItem(
    val candidate: ImportCandidate,
    val verdict: ImportVerdict,
    val finalName: String,
    val duplicateWithinBatchOf: Int?,
)

data class BatchImportPlan(
    val items: List<BatchImportItem>,
) {
    val accepted: List<BatchImportItem>
        get() = items.filter { it.verdict.decision == ImportDecision.ACCEPT }
    val quarantined: List<BatchImportItem>
        get() = items.filter { it.verdict.decision == ImportDecision.QUARANTINE }
    val rejected: List<BatchImportItem>
        get() = items.filter { it.verdict.decision == ImportDecision.REJECT }
    val totalAcceptedBytes: Long get() = accepted.sumOf { it.candidate.sizeBytes }

    fun summaryLine(): String =
        "${items.size} files: ${accepted.size} accepted, " +
            "${quarantined.size} quarantined, ${rejected.size} rejected, " +
            "${ByteSize(totalAcceptedBytes).human()} to store"
}

object BatchImportPlanner {
    fun plan(
        candidates: List<ImportCandidate>,
        limits: ImportLimits = ImportLimits(),
        existingHashes: Map<ContentHash, AssetId> = emptyMap(),
        existingNames: Set<String> = emptySet(),
        quotaRemainingBytes: Long? = null,
    ): BatchImportPlan {
        val seenHashes = HashMap<ContentHash, Int>()
        val usedNames = existingNames.map { foldAccents(it) }.toMutableSet()
        val items = ArrayList<BatchImportItem>()
        var acceptedBytes = 0L
        for ((index, candidate) in candidates.withIndex()) {
            var verdict = ImportValidator.validate(candidate, limits, existingHashes)
            var duplicateWithinBatchOf: Int? = null
            val hash = candidate.hash
            if (hash != null) {
                val firstIndex = seenHashes[hash]
                if (firstIndex != null) {
                    duplicateWithinBatchOf = firstIndex
                    if (verdict.decision == ImportDecision.ACCEPT) {
                        verdict =
                            verdict.copy(
                                decision = ImportDecision.QUARANTINE,
                                stages =
                                    verdict.stages +
                                        StageResult(
                                            ImportStage.DUPLICATE,
                                            false,
                                            listOf(
                                                ValidationIssue(
                                                    IssueSeverity.ERROR,
                                                    "import.duplicate.batch",
                                                    "hash",
                                                    "duplicates item #$firstIndex in this batch",
                                                ),
                                            ),
                                        ),
                            )
                    }
                } else {
                    seenHashes[hash] = index
                }
            }
            if (quotaRemainingBytes != null &&
                verdict.decision == ImportDecision.ACCEPT &&
                acceptedBytes + candidate.sizeBytes > quotaRemainingBytes
            ) {
                verdict =
                    verdict.copy(
                        decision = ImportDecision.REJECT,
                        stages =
                            verdict.stages +
                                StageResult(
                                    ImportStage.SIZE,
                                    false,
                                    listOf(
                                        ValidationIssue(
                                            IssueSeverity.BLOCKER,
                                            "import.quota",
                                            "sizeBytes",
                                            "batch exceeds remaining quota",
                                        ),
                                    ),
                                ),
                    )
            }
            if (verdict.decision == ImportDecision.ACCEPT) {
                acceptedBytes += candidate.sizeBytes
            }
            val finalName = uniqueBatchName(verdict.sanitizedName, usedNames)
            usedNames.add(foldAccents(finalName))
            items.add(BatchImportItem(candidate, verdict, finalName, duplicateWithinBatchOf))
        }
        return BatchImportPlan(items)
    }

    private fun uniqueBatchName(
        desired: String,
        usedNames: Set<String>,
    ): String {
        if (foldAccents(desired) !in usedNames) return desired
        val stem = MimeRegistry.stemOf(desired)
        val ext = MimeRegistry.extensionOf(desired)
        var n = 2
        while (true) {
            val candidate = if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext"
            if (foldAccents(candidate) !in usedNames) return candidate
            n++
        }
    }
}

/** CSV manifest parsing for bulk imports (name,tags,license,collection). */
object ImportManifest {
    data class Row(
        val fileName: String,
        val tags: Set<String>,
        val licenseTemplateId: String?,
        val collectionName: String?,
        val description: String,
    )

    /** Parses CSV with a header row; quoted fields and commas supported. */
    fun parseCsv(text: String): AssetResult<List<Row>> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            return AssetResult.err(AssetErrorCode.PARSE_ERROR, "empty manifest")
        }
        val header = splitCsvLine(lines.first()).map { it.trim().lowercase() }
        val nameIndex = header.indexOfFirst { it in setOf("file", "filename", "name", "path") }
        if (nameIndex < 0) {
            return AssetResult.err(AssetErrorCode.PARSE_ERROR, "manifest has no file column")
        }
        val tagsIndex = header.indexOf("tags")
        val licenseIndex = header.indexOfFirst { it in setOf("license", "licenseid", "spdx") }
        val collectionIndex = header.indexOfFirst { it in setOf("collection", "folder") }
        val descriptionIndex = header.indexOf("description")
        val rows = ArrayList<Row>()
        for ((lineNumber, line) in lines.drop(1).withIndex()) {
            val cells = splitCsvLine(line)
            val fileName = cells.getOrNull(nameIndex)?.trim().orEmpty()
            if (fileName.isEmpty()) {
                return AssetResult.err(
                    AssetErrorCode.PARSE_ERROR,
                    "manifest line ${lineNumber + 2} has no file name",
                )
            }
            val tags =
                if (tagsIndex >= 0) {
                    normalizeTags(cells.getOrNull(tagsIndex)?.split(';', '|') ?: emptyList())
                } else {
                    emptySet()
                }
            rows.add(
                Row(
                    fileName = fileName,
                    tags = tags,
                    licenseTemplateId =
                        if (licenseIndex >= 0) {
                            cells.getOrNull(licenseIndex)?.trim()?.ifEmpty { null }
                        } else {
                            null
                        },
                    collectionName =
                        if (collectionIndex >= 0) {
                            cells.getOrNull(collectionIndex)?.trim()?.ifEmpty { null }
                        } else {
                            null
                        },
                    description =
                        if (descriptionIndex >= 0) {
                            cells.getOrNull(descriptionIndex)?.trim().orEmpty()
                        } else {
                            ""
                        },
                ),
            )
        }
        return AssetResult.ok(rows)
    }

    /** Splits one CSV line honoring double quotes and escaped quotes. */
    fun splitCsvLine(line: String): List<String> {
        val cells = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                inQuotes && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"')
                    i += 2
                }
                ch == '"' -> {
                    inQuotes = !inQuotes
                    i++
                }
                ch == ',' && !inQuotes -> {
                    cells.add(current.toString())
                    current.clear()
                    i++
                }
                else -> {
                    current.append(ch)
                    i++
                }
            }
        }
        cells.add(current.toString())
        return cells
    }
}
