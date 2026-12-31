package com.rotalex.videostudio.core.engine.encode

import com.rotalex.videostudio.core.engine.segments.Sha256

/**
 * Hardware fingerprint (idea 72): a stable identity of the encode machine
 * class, used to key measured speed calibrations and to decide whether a
 * cached segment from another machine is trustworthy. Deliberately coarse:
 * CPU model class, core count bucket, SIMD level, GPU encoder presence.
 * Serial numbers and hostnames never enter the fingerprint.
 */

/** SIMD capability level relevant to x264/SVT kernels. */
public enum class SimdLevel { NONE, SSE2, SSSE3, SSE4, AVX2, AVX512, NEON, SVE }

/** Hardware encoder availability. */
public enum class HardwareEncoder { NONE, NVENC, QUICKSYNC, VAAPI, VIDEOTOOLBOX, AMF }

/** Raw machine description as probed by the platform layer. */
public data class MachineDescription(
    public val cpuModel: String,
    public val physicalCores: Int,
    public val logicalCores: Int,
    public val simd: SimdLevel,
    public val hardwareEncoder: HardwareEncoder = HardwareEncoder.NONE,
    public val totalMemoryBytes: Long = 0L,
    public val osFamily: String = "",
) {
    init {
        require(cpuModel.isNotBlank()) { "cpuModel required" }
        require(physicalCores > 0) { "physicalCores must be positive" }
        require(logicalCores >= physicalCores) { "logicalCores below physicalCores" }
        require(totalMemoryBytes >= 0L) { "totalMemoryBytes must not be negative" }
    }

    /** Core-count bucket: small / medium / large / huge. */
    public val coreBucket: String
        get() =
            when {
                physicalCores <= 4 -> "small"
                physicalCores <= 8 -> "medium"
                physicalCores <= 16 -> "large"
                else -> "huge"
            }

    /** Memory bucket in whole GiB, capped so tiny differences do not split calibrations. */
    public val memoryBucketGiB: Long
        get() =
            when {
                totalMemoryBytes == 0L -> 0L
                totalMemoryBytes <= 8L * 1073741824L -> 8L
                totalMemoryBytes <= 16L * 1073741824L -> 16L
                totalMemoryBytes <= 32L * 1073741824L -> 32L
                else -> 64L
            }
}

/** Fingerprint derivation and calibration keying. */
public object HardwareFingerprint {
    /** Normalizes a CPU model string: lowercase, collapsed spaces, no clock suffix. */
    public fun normalizeCpuModel(model: String): String {
        val lowered = model.lowercase().replace(Regex("\\s+"), " ").trim()
        val atIndex = lowered.indexOf(" @ ")
        val withoutClock = if (atIndex > 0) lowered.substring(0, atIndex) else lowered
        return withoutClock.removeSuffix(" cpu").trim()
    }

    /** Stable fingerprint hex for [machine]. */
    public fun fingerprint(machine: MachineDescription): String {
        val hasher = Sha256.Hasher()
        hasher.updateField("videostudio-hardware")
        hasher.updateField(normalizeCpuModel(machine.cpuModel))
        hasher.updateField(machine.coreBucket)
        hasher.updateField(machine.simd.name)
        hasher.updateField(machine.hardwareEncoder.name)
        hasher.updateLong(machine.memoryBucketGiB)
        hasher.updateField(machine.osFamily.lowercase())
        return hasher.hexDigest()
    }

    /** Short human label, e.g. `medium/avx2/nvenc`. */
    public fun label(machine: MachineDescription): String =
        machine.coreBucket + "/" + machine.simd.name.lowercase() + "/" + machine.hardwareEncoder.name.lowercase()

    /**
     * Whether two machines are calibration-compatible: same SIMD level and
     * core bucket. CPU model may differ; measured factors transfer within
     * the class, which is the point of bucketing.
     */
    public fun calibrationCompatible(
        a: MachineDescription,
        b: MachineDescription,
    ): Boolean = a.simd == b.simd && a.coreBucket == b.coreBucket && a.hardwareEncoder == b.hardwareEncoder

    /** Suggested encoder thread count: physical cores, capped for memory. */
    public fun suggestedThreads(
        machine: MachineDescription,
        width: Int,
        height: Int,
    ): Int {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        val pixels = width.toLong() * height.toLong()
        val byResolution =
            when {
                pixels <= 640L * 360L -> 4
                pixels <= 1280L * 720L -> 8
                pixels <= 1920L * 1080L -> 16
                else -> 32
            }
        return minOf(machine.physicalCores, byResolution).coerceAtLeast(1)
    }
}

/** Measured encode speed for one machine class + profile, frames/second. */
public data class SpeedCalibration(
    public val hardwareFingerprint: String,
    public val profileFingerprint: String,
    public val width: Int,
    public val height: Int,
    public val framesPerSecond: Double,
    public val sampleFrames: Long,
) {
    init {
        require(hardwareFingerprint.isNotBlank() && profileFingerprint.isNotBlank()) { "fingerprints required" }
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(framesPerSecond > 0.0) { "framesPerSecond must be positive" }
        require(sampleFrames > 0L) { "sampleFrames must be positive" }
    }

    /** Seconds to encode [frames] at the calibrated rate. */
    public fun secondsFor(frames: Long): Double {
        require(frames >= 0L) { "frames must not be negative" }
        return frames / framesPerSecond
    }

    /** Calibration scaled to another resolution by pixel ratio. */
    public fun scaledTo(
        newWidth: Int,
        newHeight: Int,
    ): SpeedCalibration {
        require(newWidth > 0 && newHeight > 0) { "dimensions must be positive" }
        val ratio = (width.toLong() * height) / (newWidth.toLong() * newHeight).toDouble()
        return copy(width = newWidth, height = newHeight, framesPerSecond = framesPerSecond * ratio)
    }
}
