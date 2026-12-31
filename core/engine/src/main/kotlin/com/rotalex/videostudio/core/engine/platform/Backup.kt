package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — backups: content-addressed chunks, incremental manifests,
 * grandfather-father-son retention and verified restore plans.
 *
 * A backup is a manifest of files; each file is a list of chunk hashes.
 * Chunks are addressed by SHA-256, so unchanged content is stored once
 * across files and across backups (dedup), and an incremental backup only
 * needs the chunks its parent does not already reference. Restore is a
 * plan first: every required chunk is checked for presence and integrity
 * before anything is written.
 */

/** One stored chunk, addressed by the SHA-256 of its content. */
public data class BackupChunk(
    public val hashHex: String,
    public val sizeBytes: Long,
) {
    init {
        platformRequire(
            hashHex.length == 64 &&
                hashHex.all {
                    it in '0'..'9' || it in 'a'..'f'
                },
            "backup.chunk_hash",
            "chunk hash must be sha256 hex",
        )
        platformRequire(sizeBytes >= 0, "backup.chunk_size", "chunk size must not be negative")
    }
}

/** One file inside a backup: path, size, whole-file hash and its chunks in order. */
public data class BackupFileEntry(
    public val path: String,
    public val sizeBytes: Long,
    public val sha256Hex: String,
    public val chunks: List<BackupChunk>,
) {
    init {
        platformRequire(path.isNotBlank() && !path.startsWith("/") && ".." !in path.split('/'), "backup.path", "unsafe backup path '$path'")
        platformRequire(sizeBytes >= 0, "backup.file_size", "file size must not be negative")
        platformRequire(chunks.sumOf { it.sizeBytes } == sizeBytes, "backup.chunk_sum", "chunks of '$path' do not add up to its size")
    }
}

/** Kind of backup; incrementals reference a parent manifest. */
public enum class BackupKind { FULL, INCREMENTAL, SNAPSHOT }

/** Immutable backup manifest. [manifestHashHex] commits to all entries. */
public data class BackupManifest(
    public val backupId: String,
    public val accountId: String,
    public val kind: BackupKind,
    public val createdAtMs: Long,
    public val parentBackupId: String?,
    public val schemaVersion: Int,
    public val appVersion: String,
    public val files: List<BackupFileEntry>,
    public val manifestHashHex: String,
) {
    init {
        PlatformIds.requireValid(backupId, "backup")
        platformRequire(schemaVersion >= 0, "backup.schema", "schema version must not be negative")
        if (kind == BackupKind.INCREMENTAL) {
            platformRequire(parentBackupId != null, "backup.parent", "incremental backup needs a parent")
        }
        val paths = files.map { it.path }
        platformRequire(paths.size == paths.toSet().size, "backup.duplicate_path", "duplicate file path in manifest")
    }

    public val totalBytes: Long get() = files.sumOf { it.sizeBytes }
    public val fileCount: Int get() = files.size
    public val chunkCount: Int get() = files.sumOf { it.chunks.size }

    public fun uniqueChunkHashes(): Set<String> = files.flatMap { it.chunks }.map { it.hashHex }.toSet()

    public fun uniqueChunkBytes(): Long = files.flatMap { it.chunks }.distinctBy { it.hashHex }.sumOf { it.sizeBytes }

    /** Dedup saving versus storing every file byte separately, 0..1. */
    public fun dedupRatio(): Double = if (totalBytes == 0L) 0.0 else 1.0 - uniqueChunkBytes().toDouble() / totalBytes.toDouble()

    public fun computeManifestHashHex(): String {
        val fields = ArrayList<String>()
        fields.add(backupId)
        fields.add(accountId)
        fields.add(kind.name)
        fields.add(createdAtMs.toString())
        fields.add(parentBackupId ?: "")
        fields.add(schemaVersion.toString())
        fields.add(appVersion)
        for (file in files.sortedBy { it.path }) {
            fields.add(file.path)
            fields.add(file.sizeBytes.toString())
            fields.add(file.sha256Hex)
            fields.add(file.chunks.joinToString(",") { it.hashHex })
        }
        return sha256(canonicalFields(*fields.toTypedArray())).toHex()
    }

    public fun hashMatches(): Boolean = constantTimeEquals(computeManifestHashHex(), manifestHashHex.lowercase())

    /** Merkle root over file hashes: one value that commits to the whole tree. */
    public fun treeRootHex(): String = merkleRoot(files.sortedBy { it.path }.map { hexToBytes(it.sha256Hex) }).toHex()
}

/** Splits content into fixed-size chunks and hashes each one. */
public fun chunkContent(
    content: ByteArray,
    chunkSizeBytes: Int,
): List<BackupChunk> {
    platformRequire(chunkSizeBytes > 0, "backup.chunk_size", "chunk size must be positive")
    if (content.isEmpty()) return emptyList()
    val chunks = ArrayList<BackupChunk>()
    var offset = 0
    while (offset < content.size) {
        val length = minOf(chunkSizeBytes, content.size - offset)
        val slice = content.copyOfRange(offset, offset + length)
        chunks.add(BackupChunk(sha256(slice).toHex(), length.toLong()))
        offset += length
    }
    return chunks
}

/**
 * Content-defined chunk boundaries (rolling hash): inserting bytes at the
 * start of a file only disturbs nearby chunks, unlike fixed-size chunking.
 * Returns chunk lengths that sum to [content] size.
 */
public fun contentDefinedChunkLengths(
    content: ByteArray,
    minChunkBytes: Int,
    targetChunkBytes: Int,
    maxChunkBytes: Int,
): List<Int> {
    platformRequire(minChunkBytes > 0, "backup.cdc", "min chunk must be positive")
    platformRequire(targetChunkBytes >= minChunkBytes, "backup.cdc", "target must be >= min")
    platformRequire(maxChunkBytes >= targetChunkBytes, "backup.cdc", "max must be >= target")
    if (content.isEmpty()) return emptyList()
    val mask = (targetChunkBytes - 1).coerceAtLeast(1)
    val lengths = ArrayList<Int>()
    var start = 0
    var rolling = 0
    var i = 0
    while (i < content.size) {
        rolling = (rolling shl 1) + (content[i].toInt() and 0xFF) + 1
        val length = i - start + 1
        val boundary = length >= minChunkBytes && (rolling and mask) == mask
        if (boundary || length >= maxChunkBytes) {
            lengths.add(length)
            start = i + 1
            rolling = 0
        }
        i++
    }
    if (start < content.size) lengths.add(content.size - start)
    return lengths
}

/** Builds a file entry from in-memory content (small files, tests, metadata). */
public fun backupFileEntry(
    path: String,
    content: ByteArray,
    chunkSizeBytes: Int,
): BackupFileEntry = BackupFileEntry(path, content.size.toLong(), sha256(content).toHex(), chunkContent(content, chunkSizeBytes))

/** Assembles a manifest and stamps its hash. */
public fun buildBackupManifest(
    backupId: String,
    accountId: String,
    kind: BackupKind,
    createdAtMs: Long,
    parentBackupId: String?,
    schemaVersion: Int,
    appVersion: String,
    files: List<BackupFileEntry>,
): BackupManifest {
    val draft =
        BackupManifest(
            backupId,
            accountId,
            kind,
            createdAtMs,
            parentBackupId,
            schemaVersion,
            appVersion,
            files.sortedBy { it.path },
            "",
        )
    return draft.copy(manifestHashHex = draft.computeManifestHashHex())
}

/** Difference between two manifests: what an incremental backup must store. */
public data class BackupDiff(
    public val addedPaths: List<String>,
    public val removedPaths: List<String>,
    public val changedPaths: List<String>,
    public val unchangedPaths: List<String>,
    public val newChunkHashes: Set<String>,
    public val newChunkBytes: Long,
    public val obsoleteChunkHashes: Set<String>,
) {
    public val isEmpty: Boolean get() = addedPaths.isEmpty() && removedPaths.isEmpty() && changedPaths.isEmpty()
}

/** Computes the diff from [base] to [next] (either may be a full manifest). */
public fun diffBackups(
    base: BackupManifest,
    next: BackupManifest,
): BackupDiff {
    val baseByPath = base.files.associateBy { it.path }
    val nextByPath = next.files.associateBy { it.path }
    val added = (nextByPath.keys - baseByPath.keys).sorted()
    val removed = (baseByPath.keys - nextByPath.keys).sorted()
    val changed = ArrayList<String>()
    val unchanged = ArrayList<String>()
    for (path in (baseByPath.keys intersect nextByPath.keys).sorted()) {
        if (baseByPath.getValue(path).sha256Hex == nextByPath.getValue(path).sha256Hex) {
            unchanged.add(path)
        } else {
            changed.add(path)
        }
    }
    val baseChunks = base.files.flatMap { it.chunks }.associateBy { it.hashHex }
    val nextChunks = next.files.flatMap { it.chunks }.associateBy { it.hashHex }
    val newHashes = nextChunks.keys - baseChunks.keys
    val obsolete = baseChunks.keys - nextChunks.keys
    return BackupDiff(
        addedPaths = added,
        removedPaths = removed,
        changedPaths = changed,
        unchangedPaths = unchanged,
        newChunkHashes = newHashes,
        newChunkBytes = newHashes.sumOf { nextChunks.getValue(it).sizeBytes },
        obsoleteChunkHashes = obsolete,
    )
}

/** Chunks still referenced by any manifest in [manifests] (GC keep-set). */
public fun referencedChunkHashes(manifests: List<BackupManifest>): Set<String> = manifests.flatMap { it.uniqueChunkHashes() }.toSet()

/** Stored chunks no manifest references anymore; safe to garbage-collect. */
public fun garbageCollectableChunks(
    storedChunkHashes: Set<String>,
    manifests: List<BackupManifest>,
): Set<String> = storedChunkHashes - referencedChunkHashes(manifests)

/** Grandfather-father-son retention: keep N daily, weekly and monthly backups. */
public data class RetentionPolicy(
    public val keepDaily: Int,
    public val keepWeekly: Int,
    public val keepMonthly: Int,
    public val keepYearly: Int,
    public val minKeep: Int,
    public val maxAgeDays: Int?,
) {
    init {
        platformRequire(
            keepDaily >= 0 && keepWeekly >= 0 && keepMonthly >= 0 && keepYearly >= 0,
            "retention.counts",
            "keep counts must not be negative",
        )
        platformRequire(minKeep >= 0, "retention.min", "minKeep must not be negative")
        if (maxAgeDays != null) platformRequire(maxAgeDays > 0, "retention.age", "max age must be positive")
    }
}

/** Which backups to keep and which to delete, with a reason per kept backup. */
public data class RetentionDecision(
    public val keep: List<BackupManifest>,
    public val delete: List<BackupManifest>,
    public val keepReasons: Map<String, String>,
)

/**
 * Applies [policy] at [nowMs]. Buckets are UTC day/week/month/year derived
 * from the timestamp arithmetically (no timezone database in this package):
 * day = epochDay, week = epochDay/7, month = epochDay/30, year = epochDay/365.
 * The newest backup in each of the most recent N buckets survives. Parents
 * of kept incrementals are always kept, and [RetentionPolicy.minKeep]
 * newest backups survive regardless.
 */
public fun applyRetention(
    backups: List<BackupManifest>,
    policy: RetentionPolicy,
    nowMs: Long,
): RetentionDecision {
    val sorted = backups.sortedByDescending { it.createdAtMs }
    val keepReasons = LinkedHashMap<String, String>()

    fun keep(
        backup: BackupManifest,
        reason: String,
    ) {
        if (backup.backupId !in keepReasons) keepReasons[backup.backupId] = reason
    }
    for (backup in sorted.take(policy.minKeep)) keep(backup, "within minKeep=${policy.minKeep}")
    val dayMs = 24L * 60 * 60 * 1000

    fun bucket(
        backup: BackupManifest,
        divisorDays: Long,
    ): Long = (backup.createdAtMs / dayMs) / divisorDays

    fun keepBuckets(
        divisorDays: Long,
        count: Int,
        label: String,
    ) {
        if (count == 0) return
        val seen = HashSet<Long>()
        for (backup in sorted) {
            val key = bucket(backup, divisorDays)
            if (key !in seen) {
                seen.add(key)
                if (seen.size <= count) keep(backup, "newest of $label bucket")
            }
        }
    }
    keepBuckets(1, policy.keepDaily, "daily")
    keepBuckets(7, policy.keepWeekly, "weekly")
    keepBuckets(30, policy.keepMonthly, "monthly")
    keepBuckets(365, policy.keepYearly, "yearly")
    if (policy.maxAgeDays != null) {
        val cutoff = nowMs - policy.maxAgeDays.toLong() * dayMs
        val protectedIds = sorted.take(policy.minKeep).map { it.backupId }.toSet()
        val expired =
            keepReasons.keys.filter { id ->
                id !in protectedIds && sorted.first { it.backupId == id }.createdAtMs < cutoff
            }
        for (id in expired) keepReasons.remove(id)
    }
    val byId = backups.associateBy { it.backupId }
    var expanded = true
    while (expanded) {
        expanded = false
        for (id in keepReasons.keys.toList()) {
            val parentId = byId[id]?.parentBackupId
            if (parentId != null && parentId in byId && parentId !in keepReasons) {
                keepReasons[parentId] = "parent of kept incremental $id"
                expanded = true
            }
        }
    }
    val keepList = sorted.filter { it.backupId in keepReasons }
    val deleteList = sorted.filter { it.backupId !in keepReasons }
    return RetentionDecision(keepList, deleteList, keepReasons)
}

/** Verification outcome for one manifest against a chunk store view. */
public data class BackupVerification(
    public val backupId: String,
    public val manifestHashOk: Boolean,
    public val missingChunkHashes: Set<String>,
    public val corruptChunkHashes: Set<String>,
    public val filesChecked: Int,
) {
    public val ok: Boolean get() = manifestHashOk && missingChunkHashes.isEmpty() && corruptChunkHashes.isEmpty()
}

/**
 * Verifies [manifest] against [chunkContents] (hash -> bytes for chunks the
 * store claims to hold). Missing and corrupt chunks are reported separately
 * because the remedy differs: re-upload versus restore from another copy.
 */
public fun verifyBackup(
    manifest: BackupManifest,
    chunkContents: Map<String, ByteArray>,
): BackupVerification {
    val missing = HashSet<String>()
    val corrupt = HashSet<String>()
    for (hash in manifest.uniqueChunkHashes()) {
        val content = chunkContents[hash]
        if (content == null) {
            missing.add(hash)
        } else if (sha256(content).toHex() != hash) {
            corrupt.add(hash)
        }
    }
    return BackupVerification(
        backupId = manifest.backupId,
        manifestHashOk = manifest.hashMatches(),
        missingChunkHashes = missing,
        corruptChunkHashes = corrupt,
        filesChecked = manifest.fileCount,
    )
}

/** One file to write during restore, with the chunks that compose it. */
public data class RestoreFileStep(
    public val path: String,
    public val sizeBytes: Long,
    public val sha256Hex: String,
    public val chunkHashesInOrder: List<String>,
)

/** A checked restore plan: either ready, or blocked with explicit problems. */
public data class RestorePlan(
    public val backupId: String,
    public val steps: List<RestoreFileStep>,
    public val totalBytes: Long,
    public val problems: List<String>,
) {
    public val ready: Boolean get() = problems.isEmpty()
}

/**
 * Plans restoring [manifest] into an account, refusing cross-account
 * restores, schema downgrades the app cannot read, and incomplete chunk
 * sets — before a single byte is written.
 */
public fun planRestore(
    manifest: BackupManifest,
    targetAccountId: String,
    availableChunkHashes: Set<String>,
    appSchemaVersion: Int,
    allowSchemaDowngrade: Boolean = false,
): RestorePlan {
    val problems = ArrayList<String>()
    if (!manifest.hashMatches()) problems.add("manifest hash mismatch; backup metadata was tampered with or corrupted")
    if (manifest.accountId != targetAccountId) {
        problems.add("backup belongs to account '${manifest.accountId}', not '$targetAccountId'")
    }
    if (manifest.schemaVersion > appSchemaVersion && !allowSchemaDowngrade) {
        problems.add("backup schema ${manifest.schemaVersion} is newer than app schema $appSchemaVersion; update the app first")
    }
    val missing = manifest.uniqueChunkHashes() - availableChunkHashes
    if (missing.isNotEmpty()) {
        problems.add("${missing.size} chunks are missing from the store")
    }
    val steps =
        manifest.files.sortedBy { it.path }.map { file ->
            RestoreFileStep(file.path, file.sizeBytes, file.sha256Hex, file.chunks.map { it.hashHex })
        }
    return RestorePlan(manifest.backupId, steps, manifest.totalBytes, problems)
}

/** Reassembles one file from its chunks and checks the whole-file hash. */
public fun reassembleFile(
    entry: BackupFileEntry,
    chunkContents: Map<String, ByteArray>,
): ByteArray {
    val out = ArrayList<Byte>()
    for (chunk in entry.chunks) {
        val content =
            chunkContents[chunk.hashHex]
                ?: throw PlatformException("backup.missing_chunk", "chunk ${chunk.hashHex} of '${entry.path}' is missing")
        platformRequire(sha256(content).toHex() == chunk.hashHex, "backup.corrupt_chunk", "chunk ${chunk.hashHex} is corrupt")
        for (byte in content) out.add(byte)
    }
    val bytes = ByteArray(out.size) { out[it] }
    platformRequire(bytes.size.toLong() == entry.sizeBytes, "backup.size", "reassembled '${entry.path}' has wrong size")
    platformRequire(sha256(bytes).toHex() == entry.sha256Hex, "backup.file_hash", "reassembled '${entry.path}' hash mismatch")
    return bytes
}

/** Estimated transfer for the next backup given what the store already holds. */
public data class BackupEstimate(
    public val totalBytes: Long,
    public val uploadBytes: Long,
    public val alreadyStoredBytes: Long,
    public val newChunkCount: Int,
)

public fun estimateBackup(
    manifest: BackupManifest,
    storedChunkHashes: Set<String>,
): BackupEstimate {
    val unique = manifest.files.flatMap { it.chunks }.distinctBy { it.hashHex }
    val newChunks = unique.filter { it.hashHex !in storedChunkHashes }
    val upload = newChunks.sumOf { it.sizeBytes }
    return BackupEstimate(
        totalBytes = manifest.totalBytes,
        uploadBytes = upload,
        alreadyStoredBytes = manifest.uniqueChunkBytes() - upload,
        newChunkCount = newChunks.size,
    )
}

/** Backup health summary for a dashboard: age of newest, count, stored bytes. */
public data class BackupHealth(
    public val backupCount: Int,
    public val newestAgeMs: Long?,
    public val storedUniqueBytes: Long,
    public val hasFullBackup: Boolean,
    public val warnings: List<String>,
)

public fun backupHealth(
    backups: List<BackupManifest>,
    nowMs: Long,
    maxNewestAgeMs: Long,
): BackupHealth {
    val warnings = ArrayList<String>()
    if (backups.isEmpty()) warnings.add("no backups exist")
    val newest = backups.maxByOrNull { it.createdAtMs }
    val newestAge = newest?.let { maxOf(0L, nowMs - it.createdAtMs) }
    if (newestAge != null && newestAge > maxNewestAgeMs) {
        warnings.add("newest backup is ${formatDurationMs(newestAge)} old")
    }
    val hasFull = backups.any { it.kind == BackupKind.FULL }
    if (backups.isNotEmpty() && !hasFull) warnings.add("no full backup; restore depends on an incremental chain")
    val stored =
        backups
            .flatMap { it.files }
            .flatMap { it.chunks }
            .distinctBy { it.hashHex }
            .sumOf { it.sizeBytes }
    val brokenParents =
        backups.filter { backup ->
            backup.parentBackupId != null && backups.none { it.backupId == backup.parentBackupId }
        }
    if (brokenParents.isNotEmpty()) {
        warnings.add("${brokenParents.size} incremental backups have a missing parent")
    }
    return BackupHealth(backups.size, newestAge, stored, hasFull, warnings)
}

/** A named backup configuration preset. */
public data class BackupProfile(
    public val id: String,
    public val label: String,
    public val chunkSizeBytes: Int,
    public val retention: RetentionPolicy,
    public val encryptAtRest: Boolean,
    public val verifyEveryDays: Int,
    public val description: String,
)

/** Shipped backup profiles; accounts pick one and may then tune retention. */
public object BackupProfiles {
    public val all: List<BackupProfile> =
        listOf(
            BackupProfile(
                id = "personal-local",
                label = "Personal local",
                chunkSizeBytes = 262144,
                retention =
                    RetentionPolicy(
                        keepDaily = 7,
                        keepWeekly = 4,
                        keepMonthly = 6,
                        keepYearly = 2,
                        minKeep = 3,
                        maxAgeDays = 400,
                    ),
                encryptAtRest = false,
                verifyEveryDays = 7,
                description = "single-user desktop, local disk",
            ),
            BackupProfile(
                id = "personal-cloud",
                label = "Personal cloud",
                chunkSizeBytes = 1048576,
                retention =
                    RetentionPolicy(
                        keepDaily = 14,
                        keepWeekly = 8,
                        keepMonthly = 12,
                        keepYearly = 3,
                        minKeep = 5,
                        maxAgeDays = 800,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 7,
                description = "single-user with encrypted cloud copy",
            ),
            BackupProfile(
                id = "team-shared",
                label = "Team shared",
                chunkSizeBytes = 1048576,
                retention =
                    RetentionPolicy(
                        keepDaily = 14,
                        keepWeekly = 8,
                        keepMonthly = 12,
                        keepYearly = 5,
                        minKeep = 7,
                        maxAgeDays = 1200,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 3,
                description = "team account, shared projects",
            ),
            BackupProfile(
                id = "studio-production",
                label = "Studio production",
                chunkSizeBytes = 4194304,
                retention =
                    RetentionPolicy(
                        keepDaily = 30,
                        keepWeekly = 12,
                        keepMonthly = 24,
                        keepYearly = 10,
                        minKeep = 14,
                        maxAgeDays = 3650,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 1,
                description = "production studio, long retention",
            ),
            BackupProfile(
                id = "archive-cold",
                label = "Cold archive",
                chunkSizeBytes = 8388608,
                retention =
                    RetentionPolicy(
                        keepDaily = 0,
                        keepWeekly = 0,
                        keepMonthly = 12,
                        keepYearly = 20,
                        minKeep = 2,
                        maxAgeDays = 7300,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 30,
                description = "monthly/yearly archive only",
            ),
            BackupProfile(
                id = "pre-migration",
                label = "Pre-migration safety",
                chunkSizeBytes = 524288,
                retention =
                    RetentionPolicy(
                        keepDaily = 3,
                        keepWeekly = 0,
                        keepMonthly = 0,
                        keepYearly = 0,
                        minKeep = 3,
                        maxAgeDays = 30,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 1,
                description = "short-lived safety net around migrations",
            ),
            BackupProfile(
                id = "pre-update",
                label = "Pre-update safety",
                chunkSizeBytes = 524288,
                retention =
                    RetentionPolicy(
                        keepDaily = 3,
                        keepWeekly = 0,
                        keepMonthly = 0,
                        keepYearly = 0,
                        minKeep = 3,
                        maxAgeDays = 30,
                    ),
                encryptAtRest = false,
                verifyEveryDays = 1,
                description = "short-lived safety net around app updates",
            ),
            BackupProfile(
                id = "mobile-light",
                label = "Mobile light",
                chunkSizeBytes = 131072,
                retention =
                    RetentionPolicy(
                        keepDaily = 7,
                        keepWeekly = 2,
                        keepMonthly = 3,
                        keepYearly = 1,
                        minKeep = 2,
                        maxAgeDays = 200,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 14,
                description = "phone with limited storage/bandwidth",
            ),
            BackupProfile(
                id = "ci-artifacts",
                label = "CI artifacts",
                chunkSizeBytes = 2097152,
                retention =
                    RetentionPolicy(
                        keepDaily = 7,
                        keepWeekly = 4,
                        keepMonthly = 0,
                        keepYearly = 0,
                        minKeep = 7,
                        maxAgeDays = 90,
                    ),
                encryptAtRest = false,
                verifyEveryDays = 7,
                description = "build/render artifacts, short lived",
            ),
            BackupProfile(
                id = "legal-hold",
                label = "Legal hold",
                chunkSizeBytes = 4194304,
                retention =
                    RetentionPolicy(
                        keepDaily = 30,
                        keepWeekly = 52,
                        keepMonthly = 120,
                        keepYearly = 50,
                        minKeep = 30,
                        maxAgeDays = null,
                    ),
                encryptAtRest = true,
                verifyEveryDays = 7,
                description = "no expiry while hold is active",
            ),
        )

    private val byId: Map<String, BackupProfile> = all.associateBy { it.id }

    public fun find(id: String): BackupProfile? = byId[id]

    public fun require(id: String): BackupProfile =
        byId[id] ?: throw PlatformException("backup.unknown_profile", "unknown backup profile '$id'")

    public fun encrypted(): List<BackupProfile> = all.filter { it.encryptAtRest }
}
