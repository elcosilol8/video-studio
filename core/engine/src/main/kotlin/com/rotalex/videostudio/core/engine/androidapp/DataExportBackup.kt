package com.rotalex.videostudio.core.engine.androidapp

/**
 * Data export, backup and account-deletion model: project archive
 * manifests, restore validation, and the multi-step deletion flow with
 * its grace period. File writing is the shell's job (SAF); manifests and
 * validation are pure.
 */
public data class ArchiveEntry(
    public val path: String,
    public val sizeBytes: Long,
    public val sha256Hex: String,
    public val kind: ArchiveEntryKind,
)

public enum class ArchiveEntryKind {
    PROJECT_DOCUMENT,
    VIDEO_DOCUMENT,
    ASSET,
    THUMBNAIL,
    RENDER_OUTPUT,
    METADATA,
}

public data class ProjectArchiveManifest(
    public val formatVersion: Int = CURRENT_FORMAT,
    public val projectId: ProjectId,
    public val projectTitle: String,
    public val exportedAtMs: EpochMs,
    public val exportedByAccountId: AccountId,
    public val appVersion: String,
    public val entries: List<ArchiveEntry>,
) {
    public val totalBytes: Long get() = entries.sumOf { it.sizeBytes }
    public val assetCount: Int get() = entries.count { it.kind == ArchiveEntryKind.ASSET }
    public val videoCount: Int
        get() = entries.count { it.kind == ArchiveEntryKind.VIDEO_DOCUMENT }

    public fun validate(): List<String> {
        val problems = ArrayList<String>()
        if (formatVersion > CURRENT_FORMAT) {
            problems += "Archive format $formatVersion is newer than this app supports"
        }
        if (entries.none { it.kind == ArchiveEntryKind.PROJECT_DOCUMENT }) {
            problems += "Archive has no project document"
        }
        val duplicatePaths =
            entries
                .groupBy { it.path }
                .filterValues { it.size > 1 }
                .keys
        if (duplicatePaths.isNotEmpty()) {
            problems += "Duplicate paths: ${duplicatePaths.joinToString(", ")}"
        }
        val unsafePaths =
            entries.filter {
                it.path.startsWith("/") || it.path.contains("..") || it.path.contains('\\')
            }
        if (unsafePaths.isNotEmpty()) {
            problems += "Unsafe paths in archive"
        }
        if (entries.any { it.sha256Hex.length != 64 }) {
            problems += "Entries with malformed checksums"
        }
        return problems
    }

    public fun isValid(): Boolean = validate().isEmpty()

    /** Manifest as line-codec text stored at the archive root. */
    public fun encode(): String {
        val map = LinkedHashMap<String, String>()
        map["formatVersion"] = formatVersion.toString()
        map["projectId"] = projectId.value
        map["projectTitle"] = projectTitle
        map["exportedAtMs"] = exportedAtMs.toString()
        map["accountId"] = exportedByAccountId.value
        map["appVersion"] = appVersion
        map["entryCount"] = entries.size.toString()
        entries.forEachIndexed { index, entry ->
            map["entry.$index.path"] = entry.path
            map["entry.$index.size"] = entry.sizeBytes.toString()
            map["entry.$index.sha256"] = entry.sha256Hex
            map["entry.$index.kind"] = entry.kind.name
        }
        return LineCodec.encodeMap(map)
    }

    public companion object {
        public const val CURRENT_FORMAT: Int = 1
        public const val MANIFEST_PATH: String = "manifest.txt"

        public fun decode(text: String): ProjectArchiveManifest? {
            val map = LineCodec.decodeMap(text) ?: return null
            val projectId = projectIdOrNull(map["projectId"]) ?: return null
            val accountId = accountIdOrNull(map["accountId"]) ?: return null
            val count = map["entryCount"]?.toIntOrNull() ?: return null
            if (count !in 0..100_000) return null
            val entries = ArrayList<ArchiveEntry>(count)
            for (index in 0 until count) {
                val path = map["entry.$index.path"] ?: return null
                val size = map["entry.$index.size"]?.toLongOrNull() ?: return null
                val sha = map["entry.$index.sha256"] ?: return null
                val kind =
                    runCatching {
                        ArchiveEntryKind.valueOf(map["entry.$index.kind"] ?: return null)
                    }.getOrNull() ?: return null
                entries += ArchiveEntry(path, size, sha, kind)
            }
            return ProjectArchiveManifest(
                formatVersion = map["formatVersion"]?.toIntOrNull() ?: return null,
                projectId = projectId,
                projectTitle = map["projectTitle"] ?: "",
                exportedAtMs = map["exportedAtMs"]?.toLongOrNull() ?: 0,
                exportedByAccountId = accountId,
                appVersion = map["appVersion"] ?: "",
                entries = entries,
            )
        }
    }
}

/** Export planning: what goes in, estimated size, storage preflight. */
public data class ExportPlan(
    public val includeRenderOutputs: Boolean,
    public val includeOriginalAssets: Boolean,
    public val estimatedBytes: Long,
    public val entryCount: Int,
)

public fun planExport(
    project: ProjectSummary,
    videos: List<VideoSummary>,
    assets: List<AssetSummary>,
    renderOutputs: List<RenderJob>,
    includeRenderOutputs: Boolean,
    includeOriginalAssets: Boolean,
): ExportPlan {
    var bytes = 64 * Bytes.KB // manifest + project document estimate
    var entries = 1
    bytes += videos.size * 128 * Bytes.KB
    entries += videos.size
    if (includeOriginalAssets) {
        bytes += assets.sumOf { it.sizeBytes }
        entries += assets.size
    } else {
        // Thumbnails only.
        bytes += assets.size * 200 * Bytes.KB
        entries += assets.size
    }
    if (includeRenderOutputs) {
        val completed = renderOutputs.filter { it.phase == RenderPhase.COMPLETED }
        bytes += completed.sumOf { it.outputBytes ?: it.spec.estimatedOutputBytes }
        entries += completed.size
    }
    return ExportPlan(
        includeRenderOutputs = includeRenderOutputs,
        includeOriginalAssets = includeOriginalAssets,
        estimatedBytes = bytes,
        entryCount = entries,
    )
}

/**
 * Account deletion flow: confirm identity, warn about shared projects,
 * grace period with cancel, then irreversible purge. Required by Play
 * policy to be reachable in-app.
 */
public enum class DeletionStep {
    EXPLAIN,
    CONFIRM_IDENTITY,
    FINAL_CONFIRM,
    GRACE_PERIOD,
    PURGED,
}

public data class AccountDeletionState(
    public val step: DeletionStep = DeletionStep.EXPLAIN,
    public val requestedAtMs: EpochMs? = null,
    public val purgeAtMs: EpochMs? = null,
    public val sharedProjectCount: Int = 0,
    public val ownedTeamCount: Int = 0,
) {
    public fun advance(nowMs: EpochMs): AccountDeletionState =
        when (step) {
            DeletionStep.EXPLAIN -> copy(step = DeletionStep.CONFIRM_IDENTITY)
            DeletionStep.CONFIRM_IDENTITY -> copy(step = DeletionStep.FINAL_CONFIRM)
            DeletionStep.FINAL_CONFIRM ->
                copy(
                    step = DeletionStep.GRACE_PERIOD,
                    requestedAtMs = nowMs,
                    purgeAtMs = nowMs + GRACE_PERIOD_MS,
                )
            DeletionStep.GRACE_PERIOD ->
                if (purgeAtMs != null && nowMs >= purgeAtMs) {
                    copy(step = DeletionStep.PURGED)
                } else {
                    this
                }
            DeletionStep.PURGED -> this
        }

    /** Cancelling is possible until the purge actually runs. */
    public fun cancel(): AccountDeletionState? = if (step == DeletionStep.PURGED) null else AccountDeletionState()

    public fun daysUntilPurge(nowMs: EpochMs): Int? {
        val purge = purgeAtMs ?: return null
        val remaining = purge - nowMs
        return if (remaining <= 0) 0 else ((remaining + 86_399_999L) / 86_400_000L).toInt()
    }

    public val warnings: List<String>
        get() {
            val list = ArrayList<String>()
            if (sharedProjectCount > 0) {
                list += "$sharedProjectCount shared project(s) will lose your access"
            }
            if (ownedTeamCount > 0) {
                list += "Transfer ownership of $ownedTeamCount team(s) first, " +
                    "or they will be deleted"
            }
            return list
        }

    public companion object {
        public const val GRACE_PERIOD_MS: Long = 30L * 24 * 3600 * 1000
    }
}

/** Local data wipe checklist executed on sign-out / account switch. */
public enum class WipeTarget {
    OUTBOX,
    RENDER_QUEUE,
    INBOX,
    CACHE,
    TOKENS,
    SAVED_STATE,
    WIDGET,
    SHORTCUTS,
}

public fun wipePlan(reason: WipeReason): List<WipeTarget> =
    when (reason) {
        WipeReason.SIGN_OUT -> WipeTarget.entries.toList()
        WipeReason.ACCOUNT_SWITCH ->
            listOf(
                WipeTarget.OUTBOX,
                WipeTarget.RENDER_QUEUE,
                WipeTarget.INBOX,
                WipeTarget.SAVED_STATE,
                WipeTarget.WIDGET,
            )
        WipeReason.ACCOUNT_DELETED -> WipeTarget.entries.toList()
    }

public enum class WipeReason { SIGN_OUT, ACCOUNT_SWITCH, ACCOUNT_DELETED }
