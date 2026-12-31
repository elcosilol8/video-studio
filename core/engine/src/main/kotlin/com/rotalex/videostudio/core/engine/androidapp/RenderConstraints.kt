package com.rotalex.videostudio.core.engine.androidapp

/**
 * Device constraints for local rendering: battery, charging, thermal state,
 * storage headroom and user policy. Mirrors the WorkManager Constraints
 * vocabulary (network type, charging, battery/storage not low, idle) plus
 * thermal headroom, which WorkManager does not model — the foreground
 * service enforces that part using this policy.
 */
public enum class ThermalState {
    NONE,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
    EMERGENCY,
    SHUTDOWN,
    ;

    /** Android PowerManager thermal status mapping (API 29+). */
    public companion object {
        public fun fromAndroidStatus(status: Int): ThermalState =
            when (status) {
                0 -> NONE
                1 -> LIGHT
                2 -> MODERATE
                3 -> SEVERE
                4 -> CRITICAL
                5 -> EMERGENCY
                6 -> SHUTDOWN
                else -> MODERATE
            }
    }

    public val allowsHeavyWork: Boolean get() = this <= MODERATE
    public val requiresPause: Boolean get() = this >= SEVERE
}

public data class DeviceConditions(
    public val batteryPercent: Int,
    public val charging: Boolean,
    public val thermal: ThermalState = ThermalState.NONE,
    public val freeStorageBytes: Long = Long.MAX_VALUE,
    public val powerSaveMode: Boolean = false,
    public val deviceIdle: Boolean = false,
    public val connectivity: ConnectivityState = ConnectivityState.Unknown,
) {
    init {
        require(batteryPercent in 0..100) { "battery percent out of range" }
    }

    public val batteryLow: Boolean get() = batteryPercent < 20 && !charging
    public val batteryCritical: Boolean get() = batteryPercent < 10 && !charging
}

public data class RenderPolicy(
    /** Only render locally while charging (user setting). */
    public val requireCharging: Boolean = false,
    public val minBatteryPercent: Int = 20,
    public val pauseOnThermalSevere: Boolean = true,
    /** Keep at least this much free space after the estimated output. */
    public val storageHeadroomBytes: Long = 500 * Bytes.MB,
    public val allowOnMeteredUpload: Boolean = false,
    public val maxConcurrentLocal: Int = 1,
) {
    init {
        require(minBatteryPercent in 0..100) { "battery floor out of range" }
        require(maxConcurrentLocal in 1..4) { "concurrency out of range" }
    }
}

public data class ConstraintDecision(
    public val allowed: Boolean,
    public val reasons: List<String> = emptyList(),
) {
    public val firstReason: String? get() = reasons.firstOrNull()

    public companion object {
        public val ALLOWED: ConstraintDecision = ConstraintDecision(true)

        public fun denied(vararg reasons: String): ConstraintDecision = ConstraintDecision(false, reasons.toList())
    }
}

/**
 * The full constraint check used by [RenderQueueState.startableJobs].
 * Reasons are stable machine strings; the UI maps them to copy.
 */
public class RenderConstraints(
    public val conditions: DeviceConditions,
    public val policy: RenderPolicy = RenderPolicy(),
    public val networkPrefs: NetworkPreferences = NetworkPreferences(),
) {
    public fun allowLocalRender(job: RenderJob): ConstraintDecision {
        val reasons = ArrayList<String>()
        if (policy.requireCharging && !conditions.charging) {
            reasons += "requires_charging"
        }
        if (!conditions.charging && conditions.batteryPercent < policy.minBatteryPercent) {
            reasons += "battery_below_floor"
        }
        if (conditions.batteryCritical) reasons += "battery_critical"
        if (policy.pauseOnThermalSevere && conditions.thermal.requiresPause) {
            reasons += "thermal_${conditions.thermal.name.lowercase()}"
        }
        if (conditions.powerSaveMode &&
            !conditions.charging &&
            job.priority.weight < RenderPriority.HIGH.weight
        ) {
            reasons += "power_save_mode"
        }
        val needed = job.spec.estimatedOutputBytes + policy.storageHeadroomBytes
        if (conditions.freeStorageBytes < needed) {
            reasons += "insufficient_storage"
        }
        return if (reasons.isEmpty()) {
            ConstraintDecision.ALLOWED
        } else {
            ConstraintDecision(false, reasons)
        }
    }

    public fun allowCloudSubmit(job: RenderJob): ConstraintDecision {
        val prefs =
            networkPrefs.copy(
                uploadOnMetered = networkPrefs.uploadOnMetered || policy.allowOnMeteredUpload,
            )
        return when (
            val decision =
                networkDecision(
                    conditions.connectivity,
                    prefs,
                    NetworkWorkKind.ASSET_UPLOAD,
                )
        ) {
            NetworkDecision.Allowed -> ConstraintDecision.ALLOWED
            is NetworkDecision.Deferred -> ConstraintDecision.denied(decision.reason)
            is NetworkDecision.Blocked -> ConstraintDecision.denied(decision.reason)
        }
    }

    /** Whether a running local job should pause right now (thermal/battery). */
    public fun shouldPauseRunning(job: RenderJob): ConstraintDecision {
        val reasons = ArrayList<String>()
        if (policy.pauseOnThermalSevere && conditions.thermal >= ThermalState.CRITICAL) {
            reasons += "thermal_critical"
        }
        if (conditions.batteryCritical && job.priority != RenderPriority.URGENT) {
            reasons += "battery_critical"
        }
        if (conditions.freeStorageBytes < policy.storageHeadroomBytes / 2) {
            reasons += "storage_critical"
        }
        return if (reasons.isEmpty()) {
            ConstraintDecision.ALLOWED
        } else {
            ConstraintDecision(false, reasons)
        }
    }
}

/**
 * WorkManager request description as data. The shell translates this into a
 * OneTimeWorkRequest with Constraints; keeping it as data lets tests pin
 * the exact scheduling contract (unique name, backoff, expedited policy).
 */
public data class WorkRequestSpec(
    public val uniqueName: String,
    public val workerKind: WorkerKind,
    public val input: Map<String, String>,
    public val requiresNetwork: NetworkRequirement = NetworkRequirement.NOT_REQUIRED,
    public val requiresCharging: Boolean = false,
    public val requiresBatteryNotLow: Boolean = false,
    public val requiresStorageNotLow: Boolean = true,
    public val requiresDeviceIdle: Boolean = false,
    public val backoff: BackoffPolicy = BackoffPolicy.SYNC,
    public val expedited: Boolean = false,
    public val initialDelayMs: Long = 0,
    public val tags: Set<String> = emptySet(),
) {
    init {
        require(uniqueName.isNotBlank()) { "unique name required" }
        require(initialDelayMs >= 0) { "negative delay" }
        // WorkManager input Data is capped at 10 KB serialised.
        val inputBytes =
            input.entries.sumOf {
                it.key.encodeToByteArray().size + it.value.encodeToByteArray().size
            }
        require(inputBytes <= 9_500) { "work input exceeds WorkManager Data limit" }
    }
}

public enum class WorkerKind { RENDER, SYNC_PUSH, SYNC_PULL, ASSET_UPLOAD, ASSET_DOWNLOAD, CLEANUP, TOKEN_REFRESH }

public enum class NetworkRequirement { NOT_REQUIRED, CONNECTED, UNMETERED, NOT_ROAMING }

public enum class UniqueWorkPolicy { KEEP, REPLACE, APPEND, APPEND_OR_REPLACE }

public fun renderWorkSpec(
    job: RenderJob,
    policy: RenderPolicy,
): WorkRequestSpec =
    WorkRequestSpec(
        uniqueName = "render-${job.id.value}",
        workerKind = WorkerKind.RENDER,
        input =
            mapOf(
                "jobId" to job.id.value,
                "projectId" to job.projectId.value,
                "videoId" to job.videoId.value,
                "checkpointFrame" to job.checkpointFrame.toString(),
            ),
        requiresNetwork =
            if (job.target == RenderTarget.CLOUD) {
                NetworkRequirement.CONNECTED
            } else {
                NetworkRequirement.NOT_REQUIRED
            },
        requiresCharging = policy.requireCharging,
        requiresBatteryNotLow = !policy.requireCharging,
        requiresStorageNotLow = true,
        backoff = BackoffPolicy.RENDER,
        // User-initiated renders are expedited; background ones are not.
        expedited = job.priority.weight >= RenderPriority.HIGH.weight,
        tags = setOf("render", "account:${job.accountId.value}"),
    )

public fun syncWorkSpec(
    accountId: AccountId,
    prefs: NetworkPreferences,
): WorkRequestSpec =
    WorkRequestSpec(
        uniqueName = "sync-${accountId.value}",
        workerKind = WorkerKind.SYNC_PUSH,
        input = mapOf("accountId" to accountId.value),
        requiresNetwork =
            if (prefs.syncOnMetered) {
                NetworkRequirement.CONNECTED
            } else {
                NetworkRequirement.UNMETERED
            },
        backoff = BackoffPolicy.SYNC,
        tags = setOf("sync"),
    )

public fun periodicCleanupSpec(): WorkRequestSpec =
    WorkRequestSpec(
        uniqueName = "periodic-cleanup",
        workerKind = WorkerKind.CLEANUP,
        input = emptyMap(),
        requiresDeviceIdle = true,
        requiresBatteryNotLow = true,
        tags = setOf("cleanup"),
    )

/**
 * Foreground-service decision: local renders longer than a few seconds run
 * in a foreground service with a progress notification (Android requires
 * this for long-running user-visible work and it protects against Doze).
 */
public enum class ExecutionMode { IN_PROCESS, FOREGROUND_SERVICE, WORK_MANAGER }

public fun executionModeFor(
    job: RenderJob,
    estimatedDurationMs: Long,
    appInForeground: Boolean,
): ExecutionMode =
    when {
        job.target == RenderTarget.CLOUD -> ExecutionMode.WORK_MANAGER
        estimatedDurationMs < 10_000 && appInForeground -> ExecutionMode.IN_PROCESS
        job.priority.weight >= RenderPriority.NORMAL.weight ->
            ExecutionMode.FOREGROUND_SERVICE
        else -> ExecutionMode.WORK_MANAGER
    }

/** Battery cost estimate for a local render, for the "render on battery?" UI. */
public fun estimatedBatteryPercent(
    job: RenderJob,
    device: DeviceProfile,
): Double {
    // Crude but monotonic model: cost units scaled by device efficiency.
    val milliAmpHours = job.spec.costUnits * device.mahPerCostUnit
    return (milliAmpHours / device.batteryCapacityMah * 100).coerceIn(0.0, 100.0)
}

public data class DeviceProfile(
    public val batteryCapacityMah: Int = 4_500,
    public val mahPerCostUnit: Double = 0.002,
    public val hardwareEncoder: Boolean = true,
    public val maxEncodeHeightPx: Int = 2160,
    public val supportedCodecs: Set<String> = setOf("h264", "h265"),
) {
    /** Whether this device can encode the spec locally at all. */
    public fun canRenderLocally(spec: RenderSpec): ConstraintDecision {
        val reasons = ArrayList<String>()
        if (spec.codec !in supportedCodecs) reasons += "codec_unsupported"
        if (spec.heightPx > maxEncodeHeightPx) reasons += "resolution_unsupported"
        return if (reasons.isEmpty()) {
            ConstraintDecision.ALLOWED
        } else {
            ConstraintDecision(false, reasons)
        }
    }

    /** Suggests cloud when local is impossible or would drain the battery. */
    public fun suggestTarget(
        spec: RenderSpec,
        conditions: DeviceConditions,
    ): RenderTarget {
        if (!canRenderLocally(spec).allowed) return RenderTarget.CLOUD
        if (conditions.batteryLow && !conditions.charging) return RenderTarget.CLOUD
        if (conditions.thermal.requiresPause) return RenderTarget.CLOUD
        return RenderTarget.LOCAL_DEVICE
    }
}
