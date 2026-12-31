package com.rotalex.videostudio.core.engine.assets2

/** Lifecycle status of a catalogued asset. */
enum class AssetStatus {
    /** Freshly imported, not yet validated. */
    PENDING,

    /** Validated and usable in projects. */
    ACTIVE,

    /** Held back by import validation or a license problem. */
    QUARANTINED,

    /** Moved to cold storage; restorable. */
    ARCHIVED,

    /** Soft-deleted, inside the trash grace window. */
    TRASHED,

    /** Permanently deleted; only the tombstone record remains. */
    PURGED,

    ;

    val isUsable: Boolean get() = this == ACTIVE
    val isTerminal: Boolean get() = this == PURGED

    /** Legal status transitions; anything else is rejected by the catalog. */
    fun canTransitionTo(next: AssetStatus): Boolean =
        when (this) {
            PENDING -> next in setOf(ACTIVE, QUARANTINED, TRASHED)
            ACTIVE -> next in setOf(QUARANTINED, ARCHIVED, TRASHED)
            QUARANTINED -> next in setOf(ACTIVE, TRASHED)
            ARCHIVED -> next in setOf(ACTIVE, TRASHED)
            TRASHED -> next in setOf(ACTIVE, PURGED)
            PURGED -> false
        }
}

/** Where an asset came from. */
enum class AssetSource {
    UPLOAD,
    IMPORT_URL,
    IMPORT_FOLDER,
    GENERATED,
    STOCK_PROVIDER,
    DERIVED_VARIANT,
    RECORDED,
    SHARED_BY_TEAM,
    MIGRATED,
}

/** Visibility of an asset inside an account. */
enum class AssetVisibility { PRIVATE, TEAM, ACCOUNT, PUBLIC_LINK }

/** Role an asset plays relative to its parent asset, if any. */
enum class AssetRole {
    ORIGINAL,
    PROXY,
    THUMBNAIL,
    POSTER,
    WAVEFORM,
    SPRITE,
    TRANSCODE,
    CAPTION_TRACK,
    AUDIO_STEM,
    COLOR_LUT,
    MASK,
    PREVIEW,
}

/**
 * One catalogued media asset. Immutable; the catalog stores copies with a
 * monotonically increasing [version] for optimistic concurrency.
 */
data class AssetRecord(
    val id: AssetId,
    val accountId: String,
    val name: String,
    val kind: MediaKind,
    val mime: MimeType,
    val sizeBytes: Long,
    val hash: ContentHash,
    val status: AssetStatus = AssetStatus.PENDING,
    val source: AssetSource = AssetSource.UPLOAD,
    val visibility: AssetVisibility = AssetVisibility.TEAM,
    val role: AssetRole = AssetRole.ORIGINAL,
    val parentId: AssetId? = null,
    val ownerId: String = "",
    val description: String = "",
    val tags: Set<String> = emptySet(),
    val collectionIds: Set<CollectionId> = emptySet(),
    val projectIds: Set<String> = emptySet(),
    val licenseId: LicenseId? = null,
    val durationMs: Long? = null,
    val dimensions: Dimensions? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val lastAccessedAtMs: Long = createdAtMs,
    val accessCount: Long = 0,
    val pinned: Boolean = false,
    val legalHold: Boolean = false,
    val metadata: Map<String, String> = emptyMap(),
    val version: Long = 1,
) {
    val size: ByteSize get() = ByteSize(sizeBytes)
    val extension: String get() = MimeRegistry.extensionOf(name)
    val stem: String get() = MimeRegistry.stemOf(name)
    val isOriginal: Boolean get() = role == AssetRole.ORIGINAL && parentId == null

    /** Age in whole days at [nowMs]. */
    fun ageDays(nowMs: Long): Long = daysBetween(createdAtMs, nowMs)

    /** Whole days since last access at [nowMs]. */
    fun idleDays(nowMs: Long): Long = daysBetween(lastAccessedAtMs, nowMs)

    /** Average bitrate in bits per second when duration is known. */
    fun averageBitrateBps(): Long? {
        val duration = durationMs ?: return null
        if (duration <= 0) return null
        return sizeBytes * 8 * 1000 / duration
    }

    fun withTag(tag: String): AssetRecord {
        val normalized = normalizeTag(tag) ?: return this
        return copy(tags = tags + normalized)
    }

    fun withoutTag(tag: String): AssetRecord {
        val normalized = normalizeTag(tag) ?: return this
        return copy(tags = tags - normalized)
    }

    /** Structural validation independent of catalog state. */
    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (accountId.isBlank()) issues.error("account.blank", "accountId", "account id is blank")
        if (name.isBlank()) issues.error("name.blank", "name", "name is blank")
        if (name.length > 255) issues.error("name.long", "name", "name longer than 255 chars")
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
            issues.error("name.path", "name", "name contains path separators")
        }
        if (sizeBytes < 0) issues.error("size.negative", "sizeBytes", "negative size")
        if (sizeBytes == 0L && status != AssetStatus.PURGED) {
            issues.warning("size.zero", "sizeBytes", "zero-byte asset")
        }
        if (durationMs != null && durationMs < 0) {
            issues.error("duration.negative", "durationMs", "negative duration")
        }
        if (kind.isTimed && durationMs == null && status == AssetStatus.ACTIVE) {
            issues.warning("duration.missing", "durationMs", "timed asset without duration")
        }
        if (kind.isVisual && dimensions == null && status == AssetStatus.ACTIVE) {
            issues.warning("dimensions.missing", "dimensions", "visual asset without dimensions")
        }
        if (updatedAtMs < createdAtMs) {
            issues.error("time.order", "updatedAtMs", "updated before created")
        }
        if (lastAccessedAtMs < createdAtMs) {
            issues.warning("time.access", "lastAccessedAtMs", "accessed before created")
        }
        if (accessCount < 0) issues.error("access.negative", "accessCount", "negative access count")
        if (parentId == id) issues.error("parent.self", "parentId", "asset is its own parent")
        if (role != AssetRole.ORIGINAL && parentId == null) {
            issues.warning("parent.missing", "parentId", "derived role without parent")
        }
        if (description.length > 4000) {
            issues.warning("description.long", "description", "description longer than 4000 chars")
        }
        for (tag in tags) {
            if (normalizeTag(tag) != tag) {
                issues.warning("tag.unnormalized", "tags", "tag '$tag' is not normalized")
            }
        }
        for ((key, value) in metadata) {
            if (key.isBlank() || key.length > 64) {
                issues.error("metadata.key", "metadata", "invalid metadata key '$key'")
            }
            if (value.length > 2048) {
                issues.warning("metadata.value", "metadata", "metadata value for '$key' too long")
            }
        }
        val expectedKind = MediaKind.fromMime(mime)
        if (expectedKind != MediaKind.OTHER &&
            expectedKind != kind &&
            !(kind == MediaKind.ANIMATION && expectedKind == MediaKind.IMAGE)
        ) {
            issues.warning("kind.mime", "kind", "kind $kind disagrees with mime $mime")
        }
        return issues.build()
    }
}

/** A named grouping of assets (folder, bin, album). Nestable via [parentId]. */
data class AssetCollection(
    val id: CollectionId,
    val accountId: String,
    val name: String,
    val parentId: CollectionId? = null,
    val description: String = "",
    val colorHex: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val version: Long = 1,
) {
    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (name.isBlank()) issues.error("collection.name", "name", "blank collection name")
        if (name.length > 120) issues.error("collection.name.long", "name", "name too long")
        if (parentId == id) issues.error("collection.parent.self", "parentId", "own parent")
        if (colorHex != null && !Regex("#[0-9a-fA-F]{6}").matches(colorHex)) {
            issues.error("collection.color", "colorHex", "color must be #RRGGBB")
        }
        return issues.build()
    }
}

/** Sort orders supported by catalog queries. */
enum class AssetSort {
    NAME_ASC,
    NAME_DESC,
    CREATED_DESC,
    CREATED_ASC,
    UPDATED_DESC,
    SIZE_DESC,
    SIZE_ASC,
    DURATION_DESC,
    LAST_ACCESSED_DESC,
    ACCESS_COUNT_DESC,
    ;

    fun comparator(): Comparator<AssetRecord> =
        when (this) {
            NAME_ASC -> compareBy({ foldAccents(it.name) }, { it.id.value })
            NAME_DESC -> compareByDescending<AssetRecord> { foldAccents(it.name) }.thenBy { it.id.value }
            CREATED_DESC -> compareByDescending<AssetRecord> { it.createdAtMs }.thenBy { it.id.value }
            CREATED_ASC -> compareBy({ it.createdAtMs }, { it.id.value })
            UPDATED_DESC -> compareByDescending<AssetRecord> { it.updatedAtMs }.thenBy { it.id.value }
            SIZE_DESC -> compareByDescending<AssetRecord> { it.sizeBytes }.thenBy { it.id.value }
            SIZE_ASC -> compareBy({ it.sizeBytes }, { it.id.value })
            DURATION_DESC -> compareByDescending<AssetRecord> { it.durationMs ?: -1L }.thenBy { it.id.value }
            LAST_ACCESSED_DESC -> compareByDescending<AssetRecord> { it.lastAccessedAtMs }.thenBy { it.id.value }
            ACCESS_COUNT_DESC -> compareByDescending<AssetRecord> { it.accessCount }.thenBy { it.id.value }
        }
}

/** Declarative filter for catalog queries; null fields match everything. */
data class AssetQuery(
    val accountId: String? = null,
    val kinds: Set<MediaKind>? = null,
    val statuses: Set<AssetStatus>? = null,
    val sources: Set<AssetSource>? = null,
    val roles: Set<AssetRole>? = null,
    val tagsAll: Set<String> = emptySet(),
    val tagsAny: Set<String> = emptySet(),
    val tagsNone: Set<String> = emptySet(),
    val collectionId: CollectionId? = null,
    val projectId: String? = null,
    val ownerId: String? = null,
    val parentId: AssetId? = null,
    val onlyOriginals: Boolean = false,
    val nameContains: String? = null,
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
    val minDurationMs: Long? = null,
    val maxDurationMs: Long? = null,
    val createdAfterMs: Long? = null,
    val createdBeforeMs: Long? = null,
    val accessedBeforeMs: Long? = null,
    val pinnedOnly: Boolean = false,
    val withoutLicense: Boolean = false,
    val sort: AssetSort = AssetSort.CREATED_DESC,
    val offset: Int = 0,
    val limit: Int = 100,
) {
    init {
        require(offset >= 0) { "negative offset" }
        require(limit in 1..10_000) { "limit out of range" }
    }

    fun matches(asset: AssetRecord): Boolean {
        if (accountId != null && asset.accountId != accountId) return false
        if (kinds != null && asset.kind !in kinds) return false
        if (statuses != null && asset.status !in statuses) return false
        if (sources != null && asset.source !in sources) return false
        if (roles != null && asset.role !in roles) return false
        if (!asset.tags.containsAll(tagsAll)) return false
        if (tagsAny.isNotEmpty() && asset.tags.intersect(tagsAny).isEmpty()) return false
        if (asset.tags.intersect(tagsNone).isNotEmpty()) return false
        if (collectionId != null && collectionId !in asset.collectionIds) return false
        if (projectId != null && projectId !in asset.projectIds) return false
        if (ownerId != null && asset.ownerId != ownerId) return false
        if (parentId != null && asset.parentId != parentId) return false
        if (onlyOriginals && !asset.isOriginal) return false
        if (nameContains != null &&
            !foldAccents(asset.name).contains(foldAccents(nameContains))
        ) {
            return false
        }
        if (minSizeBytes != null && asset.sizeBytes < minSizeBytes) return false
        if (maxSizeBytes != null && asset.sizeBytes > maxSizeBytes) return false
        if (minDurationMs != null && (asset.durationMs ?: -1) < minDurationMs) return false
        if (maxDurationMs != null && (asset.durationMs ?: Long.MAX_VALUE) > maxDurationMs) return false
        if (createdAfterMs != null && asset.createdAtMs <= createdAfterMs) return false
        if (createdBeforeMs != null && asset.createdAtMs >= createdBeforeMs) return false
        if (accessedBeforeMs != null && asset.lastAccessedAtMs >= accessedBeforeMs) return false
        if (pinnedOnly && !asset.pinned) return false
        if (withoutLicense && asset.licenseId != null) return false
        return true
    }
}

/** One page of query results plus the unpaged total. */
data class AssetPage(
    val items: List<AssetRecord>,
    val total: Int,
    val offset: Int,
    val limit: Int,
) {
    val hasMore: Boolean get() = offset + items.size < total
    val pageIndex: Int get() = if (limit == 0) 0 else offset / limit
    val pageCount: Int get() = if (total == 0) 0 else (total + limit - 1) / limit
}

/** Audit entry recorded for every catalog mutation. */
data class CatalogAuditEntry(
    val sequence: Long,
    val atMs: Long,
    val actorId: String,
    val action: String,
    val assetId: AssetId?,
    val detail: String,
)

/** Aggregate statistics over a set of assets. */
data class CatalogStats(
    val assetCount: Int,
    val totalBytes: Long,
    val byKind: Map<MediaKind, Int>,
    val byStatus: Map<AssetStatus, Int>,
    val bytesByKind: Map<MediaKind, Long>,
    val totalDurationMs: Long,
    val uniqueHashes: Int,
    val duplicateBytes: Long,
    val taggedCount: Int,
    val licensedCount: Int,
) {
    val averageBytes: Long get() = if (assetCount == 0) 0 else totalBytes / assetCount
    val dedupRatio: Double
        get() = if (totalBytes == 0L) 0.0 else duplicateBytes.toDouble() / totalBytes
}

/** How [AssetCatalog.add] reacts when the content hash already exists. */
enum class DuplicatePolicy {
    /** Reject the new asset. */
    REJECT,

    /** Keep both records (same bytes, two catalog entries). */
    ALLOW,

    /** Return the existing record instead of inserting. */
    RETURN_EXISTING,
}

/**
 * In-memory asset catalog for one deployment. Deterministic: iteration order
 * is insertion order and every mutation takes an explicit timestamp.
 *
 * Persistence is out of scope here; [snapshot]/[restore] plus the JSON codec
 * in `JsonCodec.kt` are the hand-off to storage adapters.
 */
class AssetCatalog {
    private val assets = LinkedHashMap<AssetId, AssetRecord>()
    private val collections = LinkedHashMap<CollectionId, AssetCollection>()
    private val hashIndex = HashMap<ContentHash, MutableSet<AssetId>>()
    private val audit = ArrayList<CatalogAuditEntry>()
    private var auditSequence = 0L

    val size: Int get() = assets.size
    val collectionCount: Int get() = collections.size

    private fun log(
        atMs: Long,
        actorId: String,
        action: String,
        assetId: AssetId?,
        detail: String,
    ) {
        auditSequence++
        audit.add(CatalogAuditEntry(auditSequence, atMs, actorId, action, assetId, detail))
    }

    fun auditLog(): List<CatalogAuditEntry> = audit.toList()

    fun auditFor(assetId: AssetId): List<CatalogAuditEntry> = audit.filter { it.assetId == assetId }

    /**
     * Inserts [asset]. Fails on duplicate id, structural validation errors,
     * or (depending on [duplicatePolicy]) duplicate content in the account.
     */
    fun add(
        asset: AssetRecord,
        actorId: String = "",
        duplicatePolicy: DuplicatePolicy = DuplicatePolicy.ALLOW,
    ): AssetResult<AssetRecord> {
        if (assets.containsKey(asset.id)) {
            return AssetResult.err(AssetErrorCode.ALREADY_EXISTS, "asset id already exists: ${asset.id}")
        }
        val report = asset.validate()
        if (report.hasErrors) {
            return AssetResult.err(
                AssetErrorCode.VALIDATION_FAILED,
                "asset failed validation",
                report.errors.map { "${it.field}: ${it.message}" },
            )
        }
        val sameHash = findByHash(asset.hash).filter { it.accountId == asset.accountId }
        if (sameHash.isNotEmpty()) {
            when (duplicatePolicy) {
                DuplicatePolicy.REJECT -> return AssetResult.err(
                    AssetErrorCode.DUPLICATE_CONTENT,
                    "content already catalogued as ${sameHash.first().id}",
                )
                DuplicatePolicy.RETURN_EXISTING -> return AssetResult.ok(sameHash.first())
                DuplicatePolicy.ALLOW -> Unit
            }
        }
        val stored = asset.copy(tags = normalizeTags(asset.tags))
        assets[stored.id] = stored
        hashIndex.getOrPut(stored.hash) { LinkedHashSet() }.add(stored.id)
        log(stored.createdAtMs, actorId, "add", stored.id, stored.name)
        return AssetResult.ok(stored)
    }

    fun get(id: AssetId): AssetRecord? = assets[id]

    fun require(id: AssetId): AssetResult<AssetRecord> =
        assets[id]?.let { AssetResult.ok(it) }
            ?: AssetResult.err(AssetErrorCode.NOT_FOUND, "asset not found: $id")

    fun contains(id: AssetId): Boolean = assets.containsKey(id)

    fun all(): List<AssetRecord> = assets.values.toList()

    /** Assets sharing a content hash, oldest first. */
    fun findByHash(hash: ContentHash): List<AssetRecord> =
        (hashIndex[hash] ?: emptySet())
            .mapNotNull { assets[it] }
            .sortedWith(compareBy({ it.createdAtMs }, { it.id.value }))

    /**
     * Replaces an asset if [expectedVersion] matches the stored version.
     * The stored copy gets `version + 1` and [nowMs] as update time.
     */
    fun update(
        updated: AssetRecord,
        expectedVersion: Long,
        nowMs: Long,
        actorId: String = "",
    ): AssetResult<AssetRecord> {
        val current =
            assets[updated.id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "asset not found: ${updated.id}")
        if (current.version != expectedVersion) {
            return AssetResult.err(
                AssetErrorCode.VERSION_CONFLICT,
                "expected version $expectedVersion but found ${current.version}",
            )
        }
        if (current.status == AssetStatus.PURGED) {
            return AssetResult.err(AssetErrorCode.ILLEGAL_STATE, "purged asset cannot be updated")
        }
        if (updated.hash != current.hash ||
            updated.accountId != current.accountId ||
            updated.createdAtMs != current.createdAtMs
        ) {
            return AssetResult.err(
                AssetErrorCode.VALIDATION_FAILED,
                "hash, account and creation time are immutable",
            )
        }
        val report = updated.validate()
        if (report.hasErrors) {
            return AssetResult.err(
                AssetErrorCode.VALIDATION_FAILED,
                "asset failed validation",
                report.errors.map { "${it.field}: ${it.message}" },
            )
        }
        val stored =
            updated.copy(
                tags = normalizeTags(updated.tags),
                updatedAtMs = nowMs,
                version = current.version + 1,
            )
        assets[stored.id] = stored
        log(nowMs, actorId, "update", stored.id, "version ${stored.version}")
        return AssetResult.ok(stored)
    }

    /** Convenience mutation with optimistic concurrency handled internally. */
    fun mutate(
        id: AssetId,
        nowMs: Long,
        actorId: String = "",
        change: (AssetRecord) -> AssetRecord,
    ): AssetResult<AssetRecord> {
        val current =
            assets[id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "asset not found: $id")
        return update(change(current), current.version, nowMs, actorId)
    }

    /** Transitions status if the transition is legal. */
    fun transition(
        id: AssetId,
        next: AssetStatus,
        nowMs: Long,
        actorId: String = "",
        reason: String = "",
    ): AssetResult<AssetRecord> {
        val current =
            assets[id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "asset not found: $id")
        if (current.status == next) return AssetResult.ok(current)
        if (!current.status.canTransitionTo(next)) {
            return AssetResult.err(
                AssetErrorCode.ILLEGAL_STATE,
                "cannot move ${current.status} -> $next",
            )
        }
        if (next == AssetStatus.TRASHED && current.legalHold) {
            return AssetResult.err(AssetErrorCode.ILLEGAL_STATE, "asset is under legal hold")
        }
        val stored = current.copy(status = next, updatedAtMs = nowMs, version = current.version + 1)
        assets[id] = stored
        log(nowMs, actorId, "transition", id, "${current.status} -> $next $reason".trim())
        return AssetResult.ok(stored)
    }

    /** Records an access, bumping count and last-access time (no version bump). */
    fun touch(
        id: AssetId,
        nowMs: Long,
    ): AssetRecord? {
        val current = assets[id] ?: return null
        val stored =
            current.copy(
                lastAccessedAtMs = maxOf(current.lastAccessedAtMs, nowMs),
                accessCount = current.accessCount + 1,
            )
        assets[id] = stored
        return stored
    }

    /**
     * Hard-removes a record. Refuses when other assets derive from it or it
     * is under legal hold, unless [force] is set.
     */
    fun remove(
        id: AssetId,
        nowMs: Long,
        actorId: String = "",
        force: Boolean = false,
    ): AssetResult<AssetRecord> {
        val current =
            assets[id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "asset not found: $id")
        if (current.legalHold && !force) {
            return AssetResult.err(AssetErrorCode.ILLEGAL_STATE, "asset is under legal hold")
        }
        val children = assets.values.filter { it.parentId == id }
        if (children.isNotEmpty() && !force) {
            return AssetResult.err(
                AssetErrorCode.REFERENCED,
                "asset has ${children.size} derived asset(s)",
                children.map { it.id.value },
            )
        }
        assets.remove(id)
        hashIndex[current.hash]?.remove(id)
        if (hashIndex[current.hash]?.isEmpty() == true) hashIndex.remove(current.hash)
        log(nowMs, actorId, "remove", id, current.name)
        return AssetResult.ok(current)
    }

    /** Runs a declarative query with sorting and paging. */
    fun query(query: AssetQuery): AssetPage {
        val matched =
            assets.values
                .filter { query.matches(it) }
                .sortedWith(query.sort.comparator())
        val page = matched.drop(query.offset).take(query.limit)
        return AssetPage(page, matched.size, query.offset, query.limit)
    }

    fun count(query: AssetQuery): Int = assets.values.count { query.matches(it) }

    /** Children (variants, thumbnails, ...) of an asset, oldest first. */
    fun childrenOf(id: AssetId): List<AssetRecord> =
        assets.values
            .filter { it.parentId == id }
            .sortedWith(compareBy({ it.createdAtMs }, { it.id.value }))

    /** Ancestor chain from the asset up to its root original. Cycle-safe. */
    fun lineage(id: AssetId): List<AssetRecord> {
        val chain = ArrayList<AssetRecord>()
        val seen = HashSet<AssetId>()
        var current = assets[id]
        while (current != null && seen.add(current.id)) {
            chain.add(current)
            current = current.parentId?.let { assets[it] }
        }
        return chain
    }

    /** Root original of an asset (itself when it has no parent). */
    fun rootOf(id: AssetId): AssetRecord? = lineage(id).lastOrNull()

    // -- collections -------------------------------------------------------

    fun addCollection(
        collection: AssetCollection,
        actorId: String = "",
    ): AssetResult<AssetCollection> {
        if (collections.containsKey(collection.id)) {
            return AssetResult.err(AssetErrorCode.ALREADY_EXISTS, "collection exists: ${collection.id}")
        }
        val report = collection.validate()
        if (report.hasErrors) {
            return AssetResult.err(
                AssetErrorCode.VALIDATION_FAILED,
                "collection failed validation",
                report.errors.map { "${it.field}: ${it.message}" },
            )
        }
        if (collection.parentId != null && !collections.containsKey(collection.parentId)) {
            return AssetResult.err(AssetErrorCode.NOT_FOUND, "parent collection not found")
        }
        collections[collection.id] = collection
        log(collection.createdAtMs, actorId, "collection.add", null, collection.name)
        return AssetResult.ok(collection)
    }

    fun getCollection(id: CollectionId): AssetCollection? = collections[id]

    fun allCollections(): List<AssetCollection> = collections.values.toList()

    /** Moves a collection under a new parent, rejecting cycles. */
    fun reparentCollection(
        id: CollectionId,
        newParentId: CollectionId?,
        nowMs: Long,
        actorId: String = "",
    ): AssetResult<AssetCollection> {
        val current =
            collections[id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "collection not found: $id")
        if (newParentId != null) {
            if (!collections.containsKey(newParentId)) {
                return AssetResult.err(AssetErrorCode.NOT_FOUND, "parent collection not found")
            }
            var cursor: CollectionId? = newParentId
            val seen = HashSet<CollectionId>()
            while (cursor != null && seen.add(cursor)) {
                if (cursor == id) {
                    return AssetResult.err(AssetErrorCode.VALIDATION_FAILED, "collection cycle")
                }
                cursor = collections[cursor]?.parentId
            }
        }
        val stored = current.copy(parentId = newParentId, updatedAtMs = nowMs, version = current.version + 1)
        collections[id] = stored
        log(nowMs, actorId, "collection.reparent", null, "$id -> $newParentId")
        return AssetResult.ok(stored)
    }

    /** Removes a collection; assets keep existing, membership is stripped. */
    fun removeCollection(
        id: CollectionId,
        nowMs: Long,
        actorId: String = "",
    ): AssetResult<AssetCollection> {
        val current =
            collections[id]
                ?: return AssetResult.err(AssetErrorCode.NOT_FOUND, "collection not found: $id")
        val childCollections = collections.values.filter { it.parentId == id }
        if (childCollections.isNotEmpty()) {
            return AssetResult.err(
                AssetErrorCode.REFERENCED,
                "collection has ${childCollections.size} child collection(s)",
            )
        }
        collections.remove(id)
        for ((assetId, asset) in assets.entries.toList()) {
            if (id in asset.collectionIds) {
                assets[assetId] = asset.copy(collectionIds = asset.collectionIds - id)
            }
        }
        log(nowMs, actorId, "collection.remove", null, current.name)
        return AssetResult.ok(current)
    }

    /** Path of collection names from root to [id], e.g. `B-roll / Drones`. */
    fun collectionPath(id: CollectionId): String {
        val names = ArrayList<String>()
        val seen = HashSet<CollectionId>()
        var cursor = collections[id]
        while (cursor != null && seen.add(cursor.id)) {
            names.add(cursor.name)
            cursor = cursor.parentId?.let { collections[it] }
        }
        return names.reversed().joinToString(" / ")
    }

    /** Assets directly in a collection (not descendants). */
    fun assetsInCollection(id: CollectionId): List<AssetRecord> =
        assets.values
            .filter { id in it.collectionIds }
            .sortedWith(AssetSort.NAME_ASC.comparator())

    /** Collection ids of a subtree including the root itself. */
    fun collectionSubtree(id: CollectionId): Set<CollectionId> {
        val result = LinkedHashSet<CollectionId>()
        val queue = ArrayDeque<CollectionId>()
        queue.add(id)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!result.add(current)) continue
            for (child in collections.values) {
                if (child.parentId == current) queue.add(child.id)
            }
        }
        return result
    }

    // -- tags --------------------------------------------------------------

    /** Tag usage counts across the catalog, most used first. */
    fun tagCounts(accountId: String? = null): List<Pair<String, Int>> {
        val counts = HashMap<String, Int>()
        for (asset in assets.values) {
            if (accountId != null && asset.accountId != accountId) continue
            for (tag in asset.tags) counts[tag] = (counts[tag] ?: 0) + 1
        }
        return counts.entries
            .map { it.key to it.value }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
    }

    /** Renames a tag everywhere; merges when the target already exists. Returns affected count. */
    fun renameTag(
        from: String,
        to: String,
        nowMs: Long,
        actorId: String = "",
    ): AssetResult<Int> {
        val source =
            normalizeTag(from)
                ?: return AssetResult.err(AssetErrorCode.INVALID_NAME, "invalid source tag")
        val target =
            normalizeTag(to)
                ?: return AssetResult.err(AssetErrorCode.INVALID_NAME, "invalid target tag")
        if (source == target) return AssetResult.ok(0)
        var affected = 0
        for ((id, asset) in assets.entries.toList()) {
            if (source in asset.tags) {
                assets[id] =
                    asset.copy(
                        tags = (asset.tags - source) + target,
                        updatedAtMs = nowMs,
                        version = asset.version + 1,
                    )
                affected++
            }
        }
        log(nowMs, actorId, "tag.rename", null, "$source -> $target ($affected)")
        return AssetResult.ok(affected)
    }

    /** Adds tags to many assets at once. Returns how many actually changed. */
    fun bulkTag(
        ids: Collection<AssetId>,
        tags: Collection<String>,
        nowMs: Long,
        actorId: String = "",
    ): Int {
        val normalized = normalizeTags(tags)
        if (normalized.isEmpty()) return 0
        var changed = 0
        for (id in ids) {
            val asset = assets[id] ?: continue
            val merged = asset.tags + normalized
            if (merged != asset.tags) {
                assets[id] = asset.copy(tags = merged, updatedAtMs = nowMs, version = asset.version + 1)
                changed++
            }
        }
        log(nowMs, actorId, "tag.bulk", null, "${normalized.joinToString(",")} on $changed")
        return changed
    }

    /** Suggests a unique display name inside an account by appending ` (n)`. */
    fun uniqueName(
        accountId: String,
        desiredName: String,
    ): String {
        val existing =
            assets.values
                .filter { it.accountId == accountId }
                .map { foldAccents(it.name) }
                .toSet()
        if (foldAccents(desiredName) !in existing) return desiredName
        val stem = MimeRegistry.stemOf(desiredName)
        val ext = MimeRegistry.extensionOf(desiredName)
        var n = 2
        while (true) {
            val candidate = if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext"
            if (foldAccents(candidate) !in existing) return candidate
            n++
        }
    }

    // -- statistics / snapshot ---------------------------------------------

    fun stats(accountId: String? = null): CatalogStats {
        val scope = assets.values.filter { accountId == null || it.accountId == accountId }
        val byKind = scope.groupingBy { it.kind }.eachCount()
        val byStatus = scope.groupingBy { it.status }.eachCount()
        val bytesByKind = HashMap<MediaKind, Long>()
        for (asset in scope) {
            bytesByKind[asset.kind] = (bytesByKind[asset.kind] ?: 0L) + asset.sizeBytes
        }
        val hashGroups = scope.groupBy { it.hash }
        var duplicateBytes = 0L
        for ((_, group) in hashGroups) {
            if (group.size > 1) {
                duplicateBytes += group.drop(1).sumOf { it.sizeBytes }
            }
        }
        return CatalogStats(
            assetCount = scope.size,
            totalBytes = scope.sumOf { it.sizeBytes },
            byKind = byKind,
            byStatus = byStatus,
            bytesByKind = bytesByKind,
            totalDurationMs = scope.sumOf { it.durationMs ?: 0L },
            uniqueHashes = hashGroups.size,
            duplicateBytes = duplicateBytes,
            taggedCount = scope.count { it.tags.isNotEmpty() },
            licensedCount = scope.count { it.licenseId != null },
        )
    }

    /** Largest assets, for quota triage. */
    fun largest(
        limit: Int,
        accountId: String? = null,
    ): List<AssetRecord> =
        assets.values
            .filter { accountId == null || it.accountId == accountId }
            .sortedWith(AssetSort.SIZE_DESC.comparator())
            .take(limit)

    /** Assets idle since before [beforeMs] and not pinned/held. */
    fun idleAssets(beforeMs: Long): List<AssetRecord> =
        assets.values
            .filter {
                it.lastAccessedAtMs < beforeMs &&
                    !it.pinned &&
                    !it.legalHold &&
                    it.status == AssetStatus.ACTIVE
            }.sortedBy { it.lastAccessedAtMs }

    data class Snapshot(
        val assets: List<AssetRecord>,
        val collections: List<AssetCollection>,
    )

    fun snapshot(): Snapshot = Snapshot(all(), allCollections())

    /** Replaces all content; used by import/restore paths. */
    fun restore(
        snapshot: Snapshot,
        nowMs: Long,
        actorId: String = "",
    ) {
        assets.clear()
        collections.clear()
        hashIndex.clear()
        for (collection in snapshot.collections) collections[collection.id] = collection
        for (asset in snapshot.assets) {
            assets[asset.id] = asset
            hashIndex.getOrPut(asset.hash) { LinkedHashSet() }.add(asset.id)
        }
        log(nowMs, actorId, "restore", null, "${snapshot.assets.size} assets")
    }
}
