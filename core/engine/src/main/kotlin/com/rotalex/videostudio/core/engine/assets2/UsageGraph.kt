package com.rotalex.videostudio.core.engine.assets2

/**
 * Usage / dependency graph: which projects and renders reference which
 * assets, what breaks if an asset is deleted, and which assets are orphans.
 * This is the safety net in front of every destructive lifecycle action.
 */

enum class ReferenceKind {
    PROJECT_TIMELINE,
    RENDER_OUTPUT,
    TEMPLATE,
    PRESET,
    DERIVED_FROM,
    THUMBNAIL_OF,
    CAPTION_FOR,
    AUDIO_FOR,
    EMBEDDED_IN,
}

/** One directed reference: [fromId] (project/render/asset) uses [assetId]. */
data class AssetReference(
    val fromId: String,
    val fromKind: String,
    val assetId: AssetId,
    val kind: ReferenceKind,
    val createdAtMs: Long,
    val detail: String = "",
)

class UsageGraph {
    private val references = ArrayList<AssetReference>()
    private val byAsset = HashMap<AssetId, MutableList<AssetReference>>()
    private val bySource = HashMap<String, MutableList<AssetReference>>()

    val referenceCount: Int get() = references.size

    fun add(reference: AssetReference) {
        references.add(reference)
        byAsset.getOrPut(reference.assetId) { ArrayList() }.add(reference)
        bySource.getOrPut(reference.fromId) { ArrayList() }.add(reference)
    }

    fun addAll(refs: Collection<AssetReference>) {
        for (ref in refs) add(ref)
    }

    /** Removes every reference coming from [fromId] (project deleted). */
    fun removeFrom(fromId: String): Int {
        val removed = bySource.remove(fromId) ?: return 0
        references.removeAll(removed.toSet())
        for (ref in removed) byAsset[ref.assetId]?.remove(ref)
        return removed.size
    }

    /** Removes every reference to [assetId]; returns how many there were. */
    fun removeTo(assetId: AssetId): Int {
        val removed = byAsset.remove(assetId) ?: return 0
        references.removeAll(removed.toSet())
        for (ref in removed) bySource[ref.fromId]?.remove(ref)
        return removed.size
    }

    fun referencesTo(assetId: AssetId): List<AssetReference> = byAsset[assetId]?.toList() ?: emptyList()

    fun referencesFrom(fromId: String): List<AssetReference> = bySource[fromId]?.toList() ?: emptyList()

    fun referenceCountOf(assetId: AssetId): Int = byAsset[assetId]?.size ?: 0

    fun isReferenced(assetId: AssetId): Boolean = referenceCountOf(assetId) > 0

    /** Distinct projects referencing an asset. */
    fun projectsUsing(assetId: AssetId): Set<String> =
        referencesTo(assetId)
            .filter { it.kind == ReferenceKind.PROJECT_TIMELINE }
            .map { it.fromId }
            .toSet()

    /** Assets used by one project/render, de-duplicated. */
    fun assetsUsedBy(fromId: String): Set<AssetId> = referencesFrom(fromId).map { it.assetId }.toSet()

    /** Most referenced assets, for "popular media" views. */
    fun mostUsed(limit: Int = 20): List<Pair<AssetId, Int>> =
        byAsset.entries
            .map { it.key to it.value.size }
            .sortedWith(compareByDescending<Pair<AssetId, Int>> { it.second }.thenBy { it.first.value })
            .take(limit)

    /** Assets with no references at all (candidates for review, not auto-delete). */
    fun orphans(catalog: AssetCatalog): List<AssetRecord> =
        catalog
            .all()
            .filter {
                !isReferenced(it.id) && it.status == AssetStatus.ACTIVE && it.isOriginal
            }.sortedBy { it.lastAccessedAtMs }

    companion object {
        /**
         * Builds a graph from catalog structure alone: project memberships
         * and parent/derived relationships.
         */
        fun fromCatalog(catalog: AssetCatalog): UsageGraph {
            val graph = UsageGraph()
            for (asset in catalog.all()) {
                for (projectId in asset.projectIds) {
                    graph.add(
                        AssetReference(
                            fromId = projectId,
                            fromKind = "project",
                            assetId = asset.id,
                            kind = ReferenceKind.PROJECT_TIMELINE,
                            createdAtMs = asset.createdAtMs,
                        ),
                    )
                }
                val parentId = asset.parentId
                if (parentId != null) {
                    graph.add(
                        AssetReference(
                            fromId = asset.id.value,
                            fromKind = "asset",
                            assetId = parentId,
                            kind = ReferenceKind.DERIVED_FROM,
                            createdAtMs = asset.createdAtMs,
                            detail = asset.role.name,
                        ),
                    )
                }
            }
            return graph
        }
    }
}

/** Impact report for deleting or archiving one asset. */
data class DeletionImpact(
    val assetId: AssetId,
    val blockingReferences: List<AssetReference>,
    val derivedAssets: List<AssetId>,
    val projectsAffected: Set<String>,
    val bytesFreed: Long,
    val safeToDelete: Boolean,
    val reasons: List<String>,
)

object ImpactAnalysis {
    fun deletionImpact(
        asset: AssetRecord,
        catalog: AssetCatalog,
        graph: UsageGraph,
    ): DeletionImpact {
        val reasons = ArrayList<String>()
        val references = graph.referencesTo(asset.id)
        val blocking =
            references.filter {
                it.kind in
                    setOf(
                        ReferenceKind.PROJECT_TIMELINE,
                        ReferenceKind.TEMPLATE,
                        ReferenceKind.PRESET,
                        ReferenceKind.EMBEDDED_IN,
                    )
            }
        val derived = catalog.childrenOf(asset.id).map { it.id }
        val projects = graph.projectsUsing(asset.id) + asset.projectIds
        if (asset.legalHold) reasons.add("under legal hold")
        if (asset.pinned) reasons.add("pinned")
        if (blocking.isNotEmpty()) reasons.add("${blocking.size} blocking reference(s)")
        if (derived.isNotEmpty()) reasons.add("${derived.size} derived asset(s) depend on it")
        if (projects.isNotEmpty()) reasons.add("used by ${projects.size} project(s)")
        val safe = !asset.legalHold && blocking.isEmpty() && derived.isEmpty()
        return DeletionImpact(
            assetId = asset.id,
            blockingReferences = blocking,
            derivedAssets = derived,
            projectsAffected = projects,
            bytesFreed = asset.sizeBytes,
            safeToDelete = safe,
            reasons = reasons,
        )
    }

    /**
     * Transitive dependents of an asset through derived-from edges
     * (variants of variants), breadth-first, cycle-safe.
     */
    fun transitiveDependents(
        rootId: AssetId,
        catalog: AssetCatalog,
    ): List<AssetId> {
        val result = ArrayList<AssetId>()
        val seen = HashSet<AssetId>()
        val queue = ArrayDeque<AssetId>()
        queue.add(rootId)
        seen.add(rootId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (child in catalog.childrenOf(current)) {
                if (seen.add(child.id)) {
                    result.add(child.id)
                    queue.add(child.id)
                }
            }
        }
        return result
    }

    /** Total bytes of an asset plus everything derived from it. */
    fun subtreeBytes(
        rootId: AssetId,
        catalog: AssetCatalog,
    ): Long {
        val root = catalog.get(rootId) ?: return 0L
        val dependents = transitiveDependents(rootId, catalog)
        return root.sizeBytes + dependents.sumOf { catalog.get(it)?.sizeBytes ?: 0L }
    }

    /** Detects parent cycles in the catalog (corrupt lineage). */
    fun findLineageCycles(catalog: AssetCatalog): List<List<AssetId>> {
        val cycles = ArrayList<List<AssetId>>()
        val reported = HashSet<AssetId>()
        for (asset in catalog.all()) {
            val path = ArrayList<AssetId>()
            val positions = HashMap<AssetId, Int>()
            var cursor: AssetRecord? = asset
            while (cursor != null) {
                val existing = positions[cursor.id]
                if (existing != null) {
                    val cycle = path.subList(existing, path.size).toList()
                    if (cycle.none { it in reported }) {
                        cycles.add(cycle)
                        reported.addAll(cycle)
                    }
                    break
                }
                positions[cursor.id] = path.size
                path.add(cursor.id)
                cursor = cursor.parentId?.let { catalog.get(it) }
            }
        }
        return cycles
    }

    /**
     * Assets whose parent no longer exists (broken lineage), which usually
     * means a forced delete happened upstream.
     */
    fun brokenLineage(catalog: AssetCatalog): List<AssetRecord> =
        catalog.all().filter { asset ->
            val parentId = asset.parentId
            parentId != null && catalog.get(parentId) == null
        }

    /** Topological order of derived assets (parents before children). */
    fun topologicalOrder(assets: List<AssetRecord>): AssetResult<List<AssetRecord>> {
        val byId = assets.associateBy { it.id }
        val inDegree = HashMap<AssetId, Int>()
        val children = HashMap<AssetId, MutableList<AssetId>>()
        for (asset in assets) {
            inDegree[asset.id] = 0
        }
        for (asset in assets) {
            val parent = asset.parentId
            if (parent != null && parent in byId) {
                children.getOrPut(parent) { ArrayList() }.add(asset.id)
                inDegree[asset.id] = (inDegree[asset.id] ?: 0) + 1
            }
        }
        val queue = ArrayDeque<AssetId>()
        for (asset in assets.sortedBy { it.id.value }) {
            if ((inDegree[asset.id] ?: 0) == 0) queue.add(asset.id)
        }
        val ordered = ArrayList<AssetRecord>()
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            ordered.add(byId[id]!!)
            for (child in children[id]?.sortedBy { it.value } ?: emptyList()) {
                val remaining = (inDegree[child] ?: 0) - 1
                inDegree[child] = remaining
                if (remaining == 0) queue.add(child)
            }
        }
        if (ordered.size != assets.size) {
            return AssetResult.err(
                AssetErrorCode.CORRUPT_DATA,
                "lineage cycle prevents topological order",
            )
        }
        return AssetResult.ok(ordered)
    }
}

/** Per-project asset usage summary for quota attribution. */
data class ProjectUsage(
    val projectId: String,
    val assetCount: Int,
    val totalBytes: Long,
    val byKind: Map<MediaKind, Int>,
)

object ProjectAccounting {
    fun usageByProject(
        catalog: AssetCatalog,
        graph: UsageGraph,
    ): List<ProjectUsage> {
        val projectIds = catalog.all().flatMap { it.projectIds }.toSet()
        return projectIds
            .map { projectId ->
                val assets =
                    graph
                        .assetsUsedBy(projectId)
                        .mapNotNull { catalog.get(it) }
                        .ifEmpty {
                            catalog.all().filter { projectId in it.projectIds }
                        }
                ProjectUsage(
                    projectId = projectId,
                    assetCount = assets.size,
                    totalBytes = assets.sumOf { it.sizeBytes },
                    byKind = assets.groupingBy { it.kind }.eachCount(),
                )
            }.sortedByDescending { it.totalBytes }
    }

    /** Assets shared by more than one project (dedup wins). */
    fun sharedAssets(catalog: AssetCatalog): List<Pair<AssetRecord, Int>> =
        catalog
            .all()
            .filter { it.projectIds.size > 1 }
            .map { it to it.projectIds.size }
            .sortedByDescending { it.second }
}
