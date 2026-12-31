package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.GcPolicy
import com.rotalex.videostudio.core.engine.engine2.core.Validator
import com.rotalex.videostudio.core.engine.engine2.encode.EncodePoolConfig
import com.rotalex.videostudio.core.engine.engine2.kernel.GatePolicy
import com.rotalex.videostudio.core.engine.engine2.measure.MeasurementPolicy
import com.rotalex.videostudio.core.engine.engine2.scheduler.ResourceVector
import com.rotalex.videostudio.core.engine.engine2.scheduler.SchedulerConfig
import com.rotalex.videostudio.core.engine.engine2.scheduler.SplitPolicy

/**
 * Engine configuration: one validated value object wiring every residue
 * fix together. Defaults encode the phase-4 corrections (splitting always
 * on, bounded encode pool, reservation capacity, GC budget, strict
 * measurement policy, kernel gate thresholds) so a caller cannot
 * accidentally re-disable them by omission.
 */
data class EngineConfig(
    val engineVersion: String,
    val capacity: ResourceVector,
    val defaultAccountQuota: ResourceVector?,
    val splitPolicy: SplitPolicy,
    val schedulerConfig: SchedulerConfig,
    val encodePoolConfig: EncodePoolConfig,
    val gcPolicy: GcPolicy,
    val measurementPolicy: MeasurementPolicy,
    val gatePolicy: GatePolicy,
    val supportedDensities: List<Density>,
    val gcIntervalMillis: Long,
    val gcByteThreshold: Long,
    val gcEntryThreshold: Int,
) {
    fun validate(): List<String> {
        val v =
            Validator()
                .check(engineVersion.isNotBlank(), "engineVersion blank")
                .check(capacity.cpuSlots >= 1, "capacity.cpuSlots must be >= 1")
                .check(capacity.memoryBytes > 0, "capacity.memoryBytes must be > 0")
                .check(capacity.encodeSlots >= 1, "capacity.encodeSlots must be >= 1")
                .check(supportedDensities.isNotEmpty(), "supportedDensities empty")
                .check(
                    supportedDensities.distinct().size == supportedDensities.size,
                    "supportedDensities has duplicates",
                ).check(gcIntervalMillis > 0, "gcIntervalMillis must be > 0")
                .check(gcByteThreshold >= 0, "gcByteThreshold negative")
                .check(gcEntryThreshold > 0, "gcEntryThreshold must be > 0")
                .check(
                    encodePoolConfig.workers <= capacity.encodeSlots,
                    "encode workers (${encodePoolConfig.workers}) exceed encode capacity (${capacity.encodeSlots})",
                )
        defaultAccountQuota?.let { quota ->
            v.check(capacity.covers(quota), "default account quota exceeds total capacity")
        }
        // Splitting is canonical: there is deliberately no flag to disable
        // it, but guard against a policy that degenerates to one chunk.
        v.check(
            splitPolicy.maxChunks > 1,
            "splitPolicy.maxChunks must be > 1 (canonical splitting)",
        )
        return v.problems()
    }

    companion object {
        /** Factory default for a single render node. */
        fun default(
            engineVersion: String,
            cpuCores: Int,
            ramBytes: Long,
        ): EngineConfig {
            require(cpuCores >= 1 && ramBytes > 0)
            val encodeWorkers = maxOf(1, cpuCores / 2)
            return EngineConfig(
                engineVersion = engineVersion,
                capacity =
                    ResourceVector(
                        cpuSlots = cpuCores,
                        memoryBytes = (ramBytes * 0.8).toLong(),
                        encodeSlots = encodeWorkers,
                        ioSlots = 4,
                    ),
                defaultAccountQuota =
                    ResourceVector(
                        cpuSlots = maxOf(1, cpuCores / 2),
                        memoryBytes = (ramBytes * 0.4).toLong(),
                        encodeSlots = maxOf(1, encodeWorkers / 2),
                        ioSlots = 2,
                    ),
                splitPolicy = SplitPolicy.DEFAULT,
                schedulerConfig = SchedulerConfig(splitPolicy = SplitPolicy.DEFAULT),
                encodePoolConfig =
                    EncodePoolConfig(
                        workers = encodeWorkers,
                        maxQueued = 512,
                        maxInFlightPerAccount = maxOf(1, encodeWorkers / 2),
                    ),
                gcPolicy = GcPolicy.DEFAULT,
                measurementPolicy = MeasurementPolicy.STRICT,
                gatePolicy = GatePolicy(),
                supportedDensities =
                    listOf(
                        Density.of(1, 3),
                        Density.of(1, 2),
                        Density.of(2, 3),
                        Density.X1,
                        Density.of(3, 2),
                        Density.X2,
                        Density.X3,
                    ),
                gcIntervalMillis = 3_600_000,
                gcByteThreshold = GcPolicy.DEFAULT.byteBudget,
                gcEntryThreshold = 100_000,
            )
        }

        /** Small CI/dev node: fewer workers, tighter budgets, same rules. */
        fun ci(engineVersion: String): EngineConfig =
            default(engineVersion, cpuCores = 2, ramBytes = 4L * 1024 * 1024 * 1024).copy(
                gcPolicy = GcPolicy(graceMillis = 0, byteBudget = 2L * 1024 * 1024 * 1024),
                gcIntervalMillis = 600_000,
            )
    }
}
