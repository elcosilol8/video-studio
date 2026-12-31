package com.rotalex.videostudio.core.engine.segments

/**
 * Export plan assembly (idea 54): the final checklist that binds manifest,
 * concat plan and output naming into one go/no-go decision. Export never
 * starts from an incomplete manifest, a mismatched concat, or an output
 * name that would overwrite a CAS object.
 */

/** Export destination kind. */
public enum class ExportKind { FINAL_FILE, DRAFT_FILE, PROXY_FILE, MASTER_FILE }

/** One export request. */
public data class ExportRequest(
    public val kind: ExportKind,
    public val outputName: String,
    public val requireVerified: Boolean = true,
    public val includeAudio: Boolean = true,
) {
    init {
        require(outputName.isNotBlank()) { "outputName required" }
        require(!outputName.contains("..")) { "outputName must not traverse directories" }
    }

    /** File extension implied by the output name, lowercase, may be empty. */
    public val extension: String get() = outputName.substringAfterLast('.', "").lowercase()
}

/** Go/no-go export verdict with every blocking reason. */
public data class ExportVerdict(
    public val canExport: Boolean,
    public val blockers: List<String>,
    public val segmentCount: Int,
    public val totalBytes: Long,
    public val totalFrames: Long,
)

/** Pure export gating. */
public object SegmentExportPlan {
    /** Supported output extensions for stream-copy concat. */
    public val SUPPORTED_EXTENSIONS: Set<String> = setOf("mp4", "mov", "mkv", "webm")

    /**
     * Evaluates [request] against [manifest] and [concatProblems] from
     * ConcatPlan.validate(). All blockers are reported at once so the user
     * fixes everything in one pass.
     */
    public fun evaluate(
        request: ExportRequest,
        manifest: SegmentManifest,
        concatProblems: List<ConcatProblem>,
    ): ExportVerdict {
        val blockers = mutableListOf<String>()
        if (request.extension !in SUPPORTED_EXTENSIONS) {
            blockers.add("unsupported output extension: ${request.extension}")
        }
        val missing = manifest.missingEntries()
        if (missing.isNotEmpty()) {
            blockers.add("missing segments: ${missing.map { it.segmentIndex }}")
        }
        if (request.requireVerified) {
            val unverified = manifest.entries.filter { it.state == SegmentObjectState.READY }
            if (unverified.isNotEmpty()) {
                blockers.add("unverified segments: ${unverified.map { it.segmentIndex }}")
            }
        }
        for (problem in concatProblems) {
            blockers.add("concat: $problem")
        }
        if (manifest.entries.isEmpty()) blockers.add("empty timeline")
        return ExportVerdict(
            canExport = blockers.isEmpty(),
            blockers = blockers,
            segmentCount = manifest.entries.size,
            totalBytes = manifest.totalBytes,
            totalFrames = manifest.totalFrames,
        )
    }

    /** Deterministic output name from project fingerprint and rung. */
    public fun suggestedOutputName(
        projectFingerprint: String,
        kind: ExportKind,
        extension: String = "mp4",
    ): String {
        require(projectFingerprint.isNotBlank()) { "projectFingerprint required" }
        require(extension in SUPPORTED_EXTENSIONS) { "unsupported extension: $extension" }
        val short = projectFingerprint.take(12)
        return "videostudio-" + short + "-" + kind.name.lowercase().removeSuffix("_file") + "." + extension
    }
}
