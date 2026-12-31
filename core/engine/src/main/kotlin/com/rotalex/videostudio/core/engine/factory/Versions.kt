package com.rotalex.videostudio.core.engine.factory

/**
 * Immutable video versions forming a DAG: each version points at its parent,
 * branches fork from any version, tags name important points. Content is a
 * metadata map (scene parameters, caption, spec fields) so diffs and
 * three-way merges are computable without the render engine.
 */
data class VideoVersion(
    val id: String,
    val accountId: String,
    val videoId: String,
    val number: Int,
    val parentVersionId: String?,
    val branch: String = "main",
    val label: String = "",
    val changeSummary: String = "",
    val metadata: Map<String, String> = emptyMap(),
    val contentHash: String,
    val createdByUserId: String,
    val createdAtEpochSec: Long,
    val tags: Set<String> = emptySet(),
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.VERSION)) { "malformed version id" }
        require(number >= 1) { "version number starts at 1" }
        require(branch.isNotBlank() && TextRules.isSlug(branch)) { "invalid branch name" }
        require(contentHash.isNotBlank()) { "content hash required" }
    }

    fun displayName(): String = "v$number" + if (branch == "main") "" else " ($branch)"

    fun withTag(tag: String): VideoVersion = copy(tags = tags + TagRules.normalize(tag))

    fun withoutTag(tag: String): VideoVersion = copy(tags = tags - TagRules.normalize(tag))

    companion object {
        fun hashOf(metadata: Map<String, String>): String =
            fnv1a64Hex(
                metadata.entries
                    .sortedBy { it.key }
                    .joinToString("\n") { "${it.key}=${it.value}" },
            )
    }
}

data class MetadataDiff(
    val added: Map<String, String>,
    val removed: Map<String, String>,
    val changed: Map<String, Pair<String, String>>,
) {
    val isEmpty: Boolean get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty()
    val changeCount: Int get() = added.size + removed.size + changed.size

    fun describe(): List<String> {
        val lines = mutableListOf<String>()
        for ((key, value) in added.toSortedMap()) lines += "+ $key = $value"
        for ((key, value) in removed.toSortedMap()) lines += "- $key = $value"
        for ((key, pair) in changed.toSortedMap()) {
            lines += "~ $key: ${pair.first} -> ${pair.second}"
        }
        return lines
    }
}

object MetadataDiffer {
    fun diff(
        from: Map<String, String>,
        to: Map<String, String>,
    ): MetadataDiff {
        val added = to.filterKeys { it !in from }
        val removed = from.filterKeys { it !in to }
        val changed =
            from.keys
                .intersect(to.keys)
                .filter { from[it] != to[it] }
                .associateWith { from.getValue(it) to to.getValue(it) }
        return MetadataDiff(added, removed, changed)
    }

    data class MergeConflict(
        val key: String,
        val base: String?,
        val ours: String?,
        val theirs: String?,
    )

    data class MergeResult(
        val merged: Map<String, String>,
        val conflicts: List<MergeConflict>,
    ) {
        val isClean: Boolean get() = conflicts.isEmpty()
    }

    /** Three-way merge; conflicting keys keep [ours] and are reported. */
    fun merge(
        base: Map<String, String>,
        ours: Map<String, String>,
        theirs: Map<String, String>,
    ): MergeResult {
        val keys = base.keys + ours.keys + theirs.keys
        val merged = mutableMapOf<String, String>()
        val conflicts = mutableListOf<MergeConflict>()
        for (key in keys.sorted()) {
            val b = base[key]
            val o = ours[key]
            val t = theirs[key]
            when {
                o == t -> if (o != null) merged[key] = o
                o == b -> if (t != null) merged[key] = t
                t == b -> if (o != null) merged[key] = o
                else -> {
                    conflicts += MergeConflict(key, b, o, t)
                    if (o != null) merged[key] = o
                }
            }
        }
        return MergeResult(merged, conflicts)
    }
}

/** Version graph queries over the versions of one video. */
class VersionGraph(
    private val versions: List<VideoVersion>,
) {
    private val byId: Map<String, VideoVersion> = versions.associateBy { it.id }

    fun version(id: String): VideoVersion? = byId[id]

    fun all(): List<VideoVersion> = versions.sortedBy { it.number }

    fun branches(): Set<String> = versions.map { it.branch }.toSet()

    fun headOf(branch: String): VideoVersion? = versions.filter { it.branch == branch }.maxByOrNull { it.number }

    fun latest(): VideoVersion? = versions.maxByOrNull { it.number }

    fun tagged(tag: String): List<VideoVersion> = versions.filter { TagRules.normalize(tag) in it.tags }

    fun ancestors(versionId: String): List<VideoVersion> {
        val result = mutableListOf<VideoVersion>()
        var current = byId[versionId]?.parentVersionId?.let { byId[it] }
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current.id)) {
            result += current
            current = current.parentVersionId?.let { byId[it] }
        }
        return result
    }

    fun history(versionId: String): List<VideoVersion> {
        val self = byId[versionId] ?: return emptyList()
        return (ancestors(versionId) + self).sortedBy { it.number }
    }

    fun childrenOf(versionId: String): List<VideoVersion> = versions.filter { it.parentVersionId == versionId }.sortedBy { it.number }

    fun isAncestor(
        maybeAncestorId: String,
        versionId: String,
    ): Boolean = ancestors(versionId).any { it.id == maybeAncestorId }

    /** Lowest common ancestor by version number, or null for disjoint roots. */
    fun commonAncestor(
        firstId: String,
        secondId: String,
    ): VideoVersion? {
        val firstAncestors =
            (ancestors(firstId) + listOfNotNull(byId[firstId]))
                .map { it.id }
                .toSet()
        val candidates =
            (ancestors(secondId) + listOfNotNull(byId[secondId]))
                .filter { it.id in firstAncestors }
        return candidates.maxByOrNull { it.number }
    }

    fun diffBetween(
        fromId: String,
        toId: String,
    ): MetadataDiff {
        val from =
            byId[fromId] ?: throw FactoryException(
                FactoryErrorCode.NOT_FOUND,
                "version not found: $fromId",
            )
        val to =
            byId[toId] ?: throw FactoryException(
                FactoryErrorCode.NOT_FOUND,
                "version not found: $toId",
            )
        return MetadataDiffer.diff(from.metadata, to.metadata)
    }

    /** Next number is global per video, so numbers never collide across branches. */
    fun nextNumber(): Int = (versions.maxOfOrNull { it.number } ?: 0) + 1

    fun createVersion(
        ids: IdFactory,
        accountId: String,
        videoId: String,
        parentVersionId: String?,
        branch: String,
        label: String,
        changeSummary: String,
        metadata: Map<String, String>,
        createdByUserId: String,
        nowEpochSec: Long,
    ): VideoVersion {
        if (parentVersionId != null && parentVersionId !in byId) {
            throw FactoryException(
                FactoryErrorCode.NOT_FOUND,
                "parent version not found",
            )
        }
        return VideoVersion(
            id = ids.next(IdKind.VERSION),
            accountId = accountId,
            videoId = videoId,
            number = nextNumber(),
            parentVersionId = parentVersionId,
            branch = branch,
            label = label,
            changeSummary = changeSummary,
            metadata = metadata,
            contentHash = VideoVersion.hashOf(metadata),
            createdByUserId = createdByUserId,
            createdAtEpochSec = nowEpochSec,
        )
    }

    /** Identical content already exists: returns the earlier version. */
    fun findByContentHash(hash: String): VideoVersion? = versions.filter { it.contentHash == hash }.minByOrNull { it.number }

    fun integrityProblems(): List<String> {
        val problems = mutableListOf<String>()
        val numbers = versions.map { it.number }
        if (numbers.distinct().size != numbers.size) {
            problems += "duplicate version numbers"
        }
        for (version in versions) {
            val parent = version.parentVersionId
            if (parent != null && parent !in byId) {
                problems += "version ${version.id} parent missing"
            }
            if (parent != null && byId[parent]!!.number >= version.number) {
                problems += "version ${version.id} parent number not smaller"
            }
            if (version.contentHash != VideoVersion.hashOf(version.metadata)) {
                problems += "version ${version.id} content hash mismatch"
            }
        }
        return problems
    }
}

/** Retention for versions: keep tagged + recent + branch heads. */
object VersionRetention {
    fun prunable(
        versions: List<VideoVersion>,
        keepRecent: Int,
        nowEpochSec: Long,
        minAgeDays: Long = 90,
    ): List<VideoVersion> {
        require(keepRecent >= 1) { "keep at least one version" }
        val graph = VersionGraph(versions)
        val protectedIds = mutableSetOf<String>()
        versions
            .sortedByDescending { it.number }
            .take(keepRecent)
            .forEach { protectedIds += it.id }
        versions.filter { it.tags.isNotEmpty() }.forEach { protectedIds += it.id }
        graph.branches().forEach { branch ->
            graph.headOf(branch)?.let { protectedIds += it.id }
        }
        val cutoff = nowEpochSec - minAgeDays * 86_400L
        return versions
            .filter {
                it.id !in protectedIds && it.createdAtEpochSec < cutoff
            }.sortedBy { it.number }
    }
}
