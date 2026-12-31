package com.rotalex.videostudio.core.engine.androidapp

/**
 * Conflict resolution for offline edits: vector clocks for causality,
 * field-level three-way merge for project/video metadata, and the policy
 * that decides when the user must choose instead of auto-merging.
 *
 * Timeline documents themselves are versioned snapshots (the editor model
 * owns that merge); here we merge the flat metadata around them.
 */

/** Vector clock over device ids. Immutable; merge is element-wise max. */
public data class VectorClock(
    public val entries: Map<String, Long> = emptyMap(),
) {
    init {
        require(entries.values.all { it >= 0 }) { "negative clock entry" }
    }

    public fun tick(device: DeviceId): VectorClock = copy(entries = entries + (device.value to (entries[device.value] ?: 0) + 1))

    public fun merge(other: VectorClock): VectorClock {
        val keys = entries.keys + other.entries.keys
        return VectorClock(
            keys.associateWith { key ->
                maxOf(entries[key] ?: 0, other.entries[key] ?: 0)
            },
        )
    }

    public enum class Relation { EQUAL, BEFORE, AFTER, CONCURRENT }

    public fun relationTo(other: VectorClock): Relation {
        var less = false
        var greater = false
        for (key in entries.keys + other.entries.keys) {
            val mine = entries[key] ?: 0
            val theirs = other.entries[key] ?: 0
            if (mine < theirs) less = true
            if (mine > theirs) greater = true
        }
        return when {
            less && greater -> Relation.CONCURRENT
            less -> Relation.BEFORE
            greater -> Relation.AFTER
            else -> Relation.EQUAL
        }
    }

    public fun happensBefore(other: VectorClock): Boolean = relationTo(other) == Relation.BEFORE

    public fun isConcurrentWith(other: VectorClock): Boolean = relationTo(other) == Relation.CONCURRENT

    public val totalTicks: Long get() = entries.values.sum()

    /** Compact wire form: `deviceA:3,deviceB:1` sorted by device. */
    public fun encode(): String = entries.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }

    public companion object {
        public fun decode(text: String): VectorClock? {
            if (text.isBlank()) return VectorClock()
            val entries = LinkedHashMap<String, Long>()
            for (part in text.split(',')) {
                val device = part.substringBefore(':', "")
                val ticks = part.substringAfter(':', "").toLongOrNull() ?: return null
                if (!isValidId(device) || ticks < 0) return null
                entries[device] = ticks
            }
            return VectorClock(entries)
        }
    }
}

/** One metadata field with its provenance, for last-writer-wins per field. */
public data class FieldValue<T>(
    public val value: T,
    public val updatedAtMs: EpochMs,
    public val device: DeviceId,
    public val clock: VectorClock = VectorClock(),
)

/**
 * Picks the winning field value: causal order first (vector clock), then
 * wall time, then device id as a deterministic tie-breaker so every device
 * converges on the same winner without coordination.
 */
public fun <T> resolveField(
    local: FieldValue<T>,
    remote: FieldValue<T>,
): FieldValue<T> =
    when (local.clock.relationTo(remote.clock)) {
        VectorClock.Relation.AFTER -> local
        VectorClock.Relation.BEFORE -> remote
        VectorClock.Relation.EQUAL, VectorClock.Relation.CONCURRENT ->
            when {
                local.updatedAtMs != remote.updatedAtMs ->
                    if (local.updatedAtMs > remote.updatedAtMs) local else remote
                else -> if (local.device.value >= remote.device.value) local else remote
            }
    }

/** Flat project metadata that syncs field-by-field. */
public data class ProjectMetadata(
    public val projectId: ProjectId,
    public val title: FieldValue<String>,
    public val description: FieldValue<String>,
    public val favorite: FieldValue<Boolean>,
    public val archived: FieldValue<Boolean>,
    public val tags: FieldValue<List<String>>,
    public val coverVideoId: FieldValue<String?>,
    public val deleted: FieldValue<Boolean>,
    public val version: Long = 0,
) {
    public val isDeleted: Boolean get() = deleted.value
    public val isVisible: Boolean get() = !deleted.value && !archived.value
}

public data class MetadataMerge(
    public val merged: ProjectMetadata,
    /** Fields where both sides changed concurrently to different values. */
    public val contestedFields: List<String>,
    public val needsUserChoice: Boolean,
)

/**
 * Three-way merge against the last synced [base]. A field changed on only
 * one side takes that side; changed on both to the same value is fine;
 * changed on both differently is contested — auto-resolved by
 * [resolveField] for low-stakes fields, escalated for title/deletion.
 */
public fun mergeMetadata(
    base: ProjectMetadata,
    local: ProjectMetadata,
    remote: ProjectMetadata,
): MetadataMerge {
    require(base.projectId == local.projectId && base.projectId == remote.projectId) {
        "merging different projects"
    }
    val contested = ArrayList<String>()

    fun <T> mergeField(
        name: String,
        baseField: FieldValue<T>,
        localField: FieldValue<T>,
        remoteField: FieldValue<T>,
    ): FieldValue<T> {
        val localChanged = localField.value != baseField.value
        val remoteChanged = remoteField.value != baseField.value
        return when {
            !localChanged && !remoteChanged -> baseField
            localChanged && !remoteChanged -> localField
            !localChanged && remoteChanged -> remoteField
            localField.value == remoteField.value -> resolveField(localField, remoteField)
            else -> {
                contested += name
                resolveField(localField, remoteField)
            }
        }
    }

    // Tags merge as a set union of additions minus removals from either side.
    val mergedTags = mergeTags(base.tags, local.tags, remote.tags)
    if (local.tags.value != base.tags.value &&
        remote.tags.value != base.tags.value &&
        local.tags.value.toSet() != remote.tags.value.toSet()
    ) {
        // Tag divergence is expected and safe; not contested.
    }

    val merged =
        ProjectMetadata(
            projectId = base.projectId,
            title = mergeField("title", base.title, local.title, remote.title),
            description =
                mergeField(
                    "description",
                    base.description,
                    local.description,
                    remote.description,
                ),
            favorite = mergeField("favorite", base.favorite, local.favorite, remote.favorite),
            archived = mergeField("archived", base.archived, local.archived, remote.archived),
            tags = mergedTags,
            coverVideoId =
                mergeField(
                    "coverVideoId",
                    base.coverVideoId,
                    local.coverVideoId,
                    remote.coverVideoId,
                ),
            deleted = mergeField("deleted", base.deleted, local.deleted, remote.deleted),
            version = maxOf(local.version, remote.version),
        )

    // Deletion racing an edit always needs a human: resurrecting silently
    // or deleting silently are both data-loss shaped surprises.
    val deleteVsEdit =
        (
            local.deleted.value != base.deleted.value &&
                remote.title.value != base.title.value
        ) ||
            (
                remote.deleted.value != base.deleted.value &&
                    local.title.value != base.title.value
            )
    if (deleteVsEdit && "deleted" !in contested) contested += "deleted"

    val needsChoice = contested.any { it == "title" || it == "deleted" }
    return MetadataMerge(merged, contested, needsChoice)
}

private fun mergeTags(
    base: FieldValue<List<String>>,
    local: FieldValue<List<String>>,
    remote: FieldValue<List<String>>,
): FieldValue<List<String>> {
    val baseSet = base.value.toSet()
    val localSet = local.value.toSet()
    val remoteSet = remote.value.toSet()
    val added = (localSet - baseSet) + (remoteSet - baseSet)
    val removed = (baseSet - localSet) + (baseSet - remoteSet)
    val result = (baseSet + added - removed).sorted()
    val winner = resolveField(local, remote)
    return winner.copy(value = result)
}

/** A conflict presented to the user, with both versions kept intact. */
public data class ConflictCase(
    public val mutationId: OperationId,
    public val entityId: String,
    public val localSummary: String,
    public val remoteSummary: String,
    public val contestedFields: List<String>,
    public val detectedAtMs: EpochMs,
    public val localPayload: String,
    public val remotePayload: String,
    public val remoteVersion: Long,
)

public enum class ConflictChoice { KEEP_MINE, KEEP_THEIRS, MERGED }

/**
 * Applies the user's choice: returns the payload to push (null when keeping
 * theirs — nothing to push, just drop the local mutation).
 */
public fun resolveConflictChoice(
    case: ConflictCase,
    choice: ConflictChoice,
    mergedPayload: String?,
): AppResult<String?> =
    when (choice) {
        ConflictChoice.KEEP_MINE -> ok(case.localPayload)
        ConflictChoice.KEEP_THEIRS -> ok(null)
        ConflictChoice.MERGED ->
            if (mergedPayload.isNullOrBlank()) {
                err(AppError.Validation("mergedPayload", "merged payload required"))
            } else {
                ok(mergedPayload)
            }
    }

/**
 * Tombstone retention: deleted entities stay as tombstones long enough for
 * every device to learn about the deletion, then are purged.
 */
public data class Tombstone(
    public val entityId: String,
    public val deletedAtMs: EpochMs,
    public val deletedBy: DeviceId,
    public val clock: VectorClock = VectorClock(),
)

public class TombstoneStore(
    private val retentionMs: Long = 30L * 24 * 3600 * 1000,
) {
    private val tombstones = LinkedHashMap<String, Tombstone>()

    public fun add(tombstone: Tombstone) {
        val existing = tombstones[tombstone.entityId]
        if (existing == null || tombstone.deletedAtMs >= existing.deletedAtMs) {
            tombstones[tombstone.entityId] = tombstone
        }
    }

    public fun isDeleted(entityId: String): Boolean = tombstones.containsKey(entityId)

    public fun get(entityId: String): Tombstone? = tombstones[entityId]

    /** Removes tombstones past retention; returns how many were purged. */
    public fun purge(nowMs: EpochMs): Int {
        val expired =
            tombstones.values
                .filter { nowMs - it.deletedAtMs > retentionMs }
                .map { it.entityId }
        expired.forEach { tombstones.remove(it) }
        return expired.size
    }

    public fun all(): List<Tombstone> = tombstones.values.sortedBy { it.deletedAtMs }

    public val size: Int get() = tombstones.size
}

/**
 * Lamport timestamp for ordering local events (activity feed, undo stack)
 * where a full vector clock is overkill.
 */
public data class LamportClock(
    public val value: Long = 0,
) {
    public fun tick(): LamportClock = LamportClock(value + 1)

    public fun observe(other: LamportClock): LamportClock = LamportClock(maxOf(value, other.value) + 1)
}

/** Orders two stamped events deterministically: lamport, then device id. */
public data class StampedEvent(
    public val lamport: Long,
    public val device: DeviceId,
    public val atMs: EpochMs,
) : Comparable<StampedEvent> {
    override fun compareTo(other: StampedEvent): Int {
        compareValues(lamport, other.lamport).let { if (it != 0) return it }
        compareValues(device.value, other.device.value).let { if (it != 0) return it }
        return compareValues(atMs, other.atMs)
    }
}
