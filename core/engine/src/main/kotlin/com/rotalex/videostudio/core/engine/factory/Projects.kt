package com.rotalex.videostudio.core.engine.factory

enum class ProjectKind {
    SOCIAL_SERIES,
    AD_CAMPAIGN,
    EXPLAINER,
    TUTORIAL,
    PODCAST_CLIPS,
    PRODUCT_DEMO,
    MUSIC_VIDEO,
    NEWS,
    EDUCATION,
    CLIENT_WORK,
    PERSONAL,
    OTHER,
}

enum class ProjectStatus {
    DRAFT,
    ACTIVE,
    IN_REVIEW,
    PAUSED,
    COMPLETED,
    ARCHIVED,
    TRASHED,
    ;

    companion object {
        private val transitions: Map<ProjectStatus, Set<ProjectStatus>> =
            mapOf(
                DRAFT to setOf(ACTIVE, ARCHIVED, TRASHED),
                ACTIVE to setOf(IN_REVIEW, PAUSED, COMPLETED, ARCHIVED, TRASHED),
                IN_REVIEW to setOf(ACTIVE, COMPLETED, PAUSED),
                PAUSED to setOf(ACTIVE, ARCHIVED, TRASHED),
                COMPLETED to setOf(ACTIVE, ARCHIVED, TRASHED),
                ARCHIVED to setOf(ACTIVE, TRASHED),
                TRASHED to setOf(DRAFT, ARCHIVED),
            )

        fun canTransition(
            from: ProjectStatus,
            to: ProjectStatus,
        ): Boolean = from == to || transitions[from]?.contains(to) == true
    }
}

enum class AspectRatio(
    val width: Int,
    val height: Int,
    val label: String,
) {
    VERTICAL_9_16(1080, 1920, "9:16"),
    SQUARE_1_1(1080, 1080, "1:1"),
    PORTRAIT_4_5(1080, 1350, "4:5"),
    LANDSCAPE_16_9(1920, 1080, "16:9"),
    LANDSCAPE_4_3(1440, 1080, "4:3"),
    CINEMA_21_9(2560, 1080, "21:9"),
    ;

    fun ratio(): Double = width.toDouble() / height

    fun isVertical(): Boolean = height > width

    fun scaledToWidth(targetWidth: Int): Pair<Int, Int> {
        require(targetWidth > 0) { "width must be positive" }
        val scaledHeight = (targetWidth / ratio()).toInt()
        return targetWidth to (scaledHeight / 2 * 2).coerceAtLeast(2)
    }

    companion object {
        fun fromLabel(label: String): AspectRatio? = entries.firstOrNull { it.label == label }

        fun closest(
            width: Int,
            height: Int,
        ): AspectRatio {
            require(width > 0 && height > 0) { "dimensions must be positive" }
            val target = width.toDouble() / height
            return entries.minBy { kotlin.math.abs(it.ratio() - target) }
        }
    }
}

data class Project(
    val id: String,
    val accountId: String,
    val name: String,
    val slug: String,
    val description: String = "",
    val kind: ProjectKind = ProjectKind.OTHER,
    val status: ProjectStatus = ProjectStatus.DRAFT,
    val folderId: String? = null,
    val tags: Set<String> = emptySet(),
    val defaultAspectRatio: AspectRatio = AspectRatio.VERTICAL_9_16,
    val brandKitOverride: BrandKit? = null,
    val templateId: String? = null,
    val ownerUserId: String,
    val memberUserIds: Set<String> = emptySet(),
    val createdAtEpochSec: Long,
    val updatedAtEpochSec: Long,
    val archivedAtEpochSec: Long? = null,
    val trashedAtEpochSec: Long? = null,
    val videoCount: Int = 0,
    val storageBytes: Long = 0,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.PROJECT)) { "malformed project id" }
        require(name.isNotBlank() && name.length <= 160) { "invalid project name" }
        require(TextRules.isSlug(slug)) { "invalid project slug" }
        require(description.length <= 2000) { "description too long" }
        require(tags.all { TagRules.isValid(it) }) { "invalid tag in $tags" }
        require(videoCount >= 0 && storageBytes >= 0) { "counts must not be negative" }
        require(updatedAtEpochSec >= createdAtEpochSec) { "updated before created" }
    }

    fun transitionTo(
        target: ProjectStatus,
        nowEpochSec: Long,
    ): Project {
        if (!ProjectStatus.canTransition(status, target)) {
            throw FactoryException(
                FactoryErrorCode.STATE_TRANSITION,
                "project cannot move from $status to $target",
            )
        }
        return copy(
            status = target,
            updatedAtEpochSec = nowEpochSec,
            archivedAtEpochSec = if (target == ProjectStatus.ARCHIVED) nowEpochSec else archivedAtEpochSec,
            trashedAtEpochSec = if (target == ProjectStatus.TRASHED) nowEpochSec else null,
            revision = revision.next(),
        )
    }

    fun rename(
        newName: String,
        nowEpochSec: Long,
    ): Project {
        require(newName.isNotBlank() && newName.length <= 160) { "invalid project name" }
        return copy(
            name = newName.trim(),
            slug = TextRules.slugify(newName),
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun withTags(
        tags: Set<String>,
        nowEpochSec: Long,
    ): Project {
        val normalized = tags.map { TagRules.normalize(it) }.toSet()
        require(normalized.size <= TagRules.MAX_TAGS_PER_RESOURCE) { "too many tags" }
        return copy(tags = normalized, updatedAtEpochSec = nowEpochSec, revision = revision.next())
    }

    fun addTag(
        tag: String,
        nowEpochSec: Long,
    ): Project = withTags(tags + TagRules.normalize(tag), nowEpochSec)

    fun removeTag(
        tag: String,
        nowEpochSec: Long,
    ): Project = withTags(tags - TagRules.normalize(tag), nowEpochSec)

    fun moveToFolder(
        folderId: String?,
        nowEpochSec: Long,
    ): Project = copy(folderId = folderId, updatedAtEpochSec = nowEpochSec, revision = revision.next())

    fun withCounts(
        videoCount: Int,
        storageBytes: Long,
        nowEpochSec: Long,
    ): Project =
        copy(
            videoCount = videoCount,
            storageBytes = storageBytes,
            updatedAtEpochSec = maxOf(nowEpochSec, updatedAtEpochSec),
            revision = revision.next(),
        )

    fun isVisibleTo(
        userId: String,
        role: Role,
    ): Boolean =
        when {
            status == ProjectStatus.TRASHED -> role.power >= Role.ADMIN.power
            ownerUserId == userId -> true
            userId in memberUserIds -> true
            else -> role.power >= Role.VIEWER.power && role != Role.GUEST
        }

    fun summaryLine(): String = "$name · $kind · $status · $videoCount videos · ${TextRules.humanBytes(storageBytes)}"
}

object TagRules {
    const val MAX_TAGS_PER_RESOURCE: Int = 32
    const val MAX_TAG_LENGTH: Int = 48
    private val pattern = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

    fun normalize(raw: String): String = TextRules.slugify(raw, MAX_TAG_LENGTH)

    fun isValid(tag: String): Boolean = tag.length in 2..MAX_TAG_LENGTH && pattern.matches(tag)

    fun parseList(raw: String): Set<String> =
        raw
            .split(',', ';', '\n')
            .map { normalize(it.trim()) }
            .filter { isValid(it) }
            .toSet()

    /** Suggests existing tags close to a typo'd input. */
    fun suggest(
        input: String,
        existing: Set<String>,
        limit: Int = 5,
    ): List<String> {
        val normalized = normalize(input)
        return existing
            .map { it to TextRules.similarity(normalized, it) }
            .filter { it.second >= 0.6 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    fun coOccurrence(tagSets: List<Set<String>>): Map<Pair<String, String>, Int> {
        val counts = mutableMapOf<Pair<String, String>, Int>()
        for (tags in tagSets) {
            val sorted = tags.sorted()
            for (i in sorted.indices) {
                for (j in i + 1 until sorted.size) {
                    val pair = sorted[i] to sorted[j]
                    counts[pair] = (counts[pair] ?: 0) + 1
                }
            }
        }
        return counts
    }

    fun relatedTags(
        tag: String,
        tagSets: List<Set<String>>,
        limit: Int = 8,
    ): List<String> =
        coOccurrence(tagSets)
            .filterKeys { it.first == tag || it.second == tag }
            .entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { if (it.key.first == tag) it.key.second else it.key.first }
}

data class Folder(
    val id: String,
    val accountId: String,
    val name: String,
    val parentId: String? = null,
    val color: String? = null,
    val createdAtEpochSec: Long,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.FOLDER)) { "malformed folder id" }
        require(name.isNotBlank() && name.length <= 80) { "invalid folder name" }
        require(color == null || TextRules.isHexColor(color)) { "invalid folder color" }
        require(parentId != id) { "folder cannot be its own parent" }
    }
}

/** Folder tree operations with cycle and depth guards. */
object FolderTree {
    const val MAX_DEPTH: Int = 8

    fun childrenOf(
        folders: List<Folder>,
        parentId: String?,
    ): List<Folder> = folders.filter { it.parentId == parentId }.sortedBy { it.name.lowercase() }

    fun roots(folders: List<Folder>): List<Folder> = childrenOf(folders, null)

    fun pathOf(
        folders: List<Folder>,
        folderId: String,
    ): List<Folder> {
        val byId = folders.associateBy { it.id }
        val path = mutableListOf<Folder>()
        var current = byId[folderId]
        val seen = mutableSetOf<String>()
        while (current != null) {
            if (!seen.add(current.id)) {
                throw FactoryException(
                    FactoryErrorCode.CYCLE_DETECTED,
                    "folder cycle at ${current.id}",
                )
            }
            path += current
            current = current.parentId?.let { byId[it] }
        }
        return path.reversed()
    }

    fun pathString(
        folders: List<Folder>,
        folderId: String,
    ): String = pathOf(folders, folderId).joinToString(" / ") { it.name }

    fun depthOf(
        folders: List<Folder>,
        folderId: String,
    ): Int = pathOf(folders, folderId).size - 1

    fun descendants(
        folders: List<Folder>,
        folderId: String,
    ): List<Folder> {
        val result = mutableListOf<Folder>()
        val queue = ArrayDeque<String>()
        queue.addLast(folderId)
        val seen = mutableSetOf(folderId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (child in childrenOf(folders, current)) {
                if (seen.add(child.id)) {
                    result += child
                    queue.addLast(child.id)
                }
            }
        }
        return result
    }

    fun validateMove(
        folders: List<Folder>,
        folderId: String,
        newParentId: String?,
    ): FResult<Unit> {
        val folder =
            folders.firstOrNull { it.id == folderId }
                ?: return fErr(FactoryErrorCode.NOT_FOUND, "folder not found")
        if (newParentId == folderId) {
            return fErr(FactoryErrorCode.CYCLE_DETECTED, "folder cannot parent itself")
        }
        if (newParentId != null) {
            if (folders.none { it.id == newParentId }) {
                return fErr(FactoryErrorCode.NOT_FOUND, "parent folder not found")
            }
            if (descendants(folders, folderId).any { it.id == newParentId }) {
                return fErr(
                    FactoryErrorCode.CYCLE_DETECTED,
                    "cannot move a folder into its own descendant",
                )
            }
            val subtreeHeight = subtreeHeight(folders, folderId)
            val parentDepth = depthOf(folders, newParentId)
            if (parentDepth + 1 + subtreeHeight > MAX_DEPTH) {
                return fErr(
                    FactoryErrorCode.VALIDATION,
                    "folder depth would exceed $MAX_DEPTH",
                )
            }
        }
        if (folder.parentId == newParentId) return fOk(Unit)
        val siblings =
            childrenOf(folders, newParentId)
                .filter { it.id != folderId }
        if (siblings.any { it.name.equals(folder.name, ignoreCase = true) }) {
            return fErr(
                FactoryErrorCode.DUPLICATE,
                "a folder named '${folder.name}' already exists there",
            )
        }
        return fOk(Unit)
    }

    fun subtreeHeight(
        folders: List<Folder>,
        folderId: String,
    ): Int {
        val children = childrenOf(folders, folderId)
        if (children.isEmpty()) return 0
        return 1 + children.maxOf { subtreeHeight(folders, it.id) }
    }

    /** Flattened tree with depths, for rendering pickers. */
    fun flatten(folders: List<Folder>): List<Pair<Folder, Int>> {
        val result = mutableListOf<Pair<Folder, Int>>()

        fun visit(
            parentId: String?,
            depth: Int,
        ) {
            for (folder in childrenOf(folders, parentId)) {
                result += folder to depth
                visit(folder.id, depth + 1)
            }
        }
        visit(null, 0)
        return result
    }

    fun integrityProblems(folders: List<Folder>): List<String> {
        val problems = mutableListOf<String>()
        val ids = folders.map { it.id }.toSet()
        for (folder in folders) {
            if (folder.parentId != null && folder.parentId !in ids) {
                problems += "folder ${folder.id} parent ${folder.parentId} missing"
            }
            runCatching { pathOf(folders, folder.id) }
                .onFailure { problems += "folder ${folder.id}: ${it.message}" }
            if (folder.parentId != null &&
                folders.firstOrNull { it.id == folder.parentId }?.accountId != folder.accountId
            ) {
                problems += "folder ${folder.id} parent in another account"
            }
        }
        return problems
    }
}
