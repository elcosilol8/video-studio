package com.rotalex.videostudio.core.engine.engine2.engine

/**
 * Structural diff between two engine configurations, for change review:
 * "what exactly changes if we deploy this config?" Identity-relevant
 * changes (engine version, densities) are flagged because they change
 * CAS identity space and therefore cache hit behavior.
 */
object ConfigDiff {
    data class Change(
        val field: String,
        val before: String,
        val after: String,
        val identityRelevant: Boolean,
    ) {
        fun render(): String = "$field: $before -> $after" + if (identityRelevant) " [identity]" else ""
    }

    fun diff(
        before: EngineConfig,
        after: EngineConfig,
    ): List<Change> {
        val changes = mutableListOf<Change>()

        fun compare(
            field: String,
            a: Any?,
            b: Any?,
            identity: Boolean = false,
        ) {
            if (a != b) changes += Change(field, a.toString(), b.toString(), identity)
        }
        compare("engineVersion", before.engineVersion, after.engineVersion, identity = true)
        compare("capacity", before.capacity, after.capacity)
        compare("defaultAccountQuota", before.defaultAccountQuota, after.defaultAccountQuota)
        compare("splitPolicy", before.splitPolicy, after.splitPolicy)
        compare("schedulerConfig", before.schedulerConfig, after.schedulerConfig)
        compare("encodePoolConfig", before.encodePoolConfig, after.encodePoolConfig)
        compare("gcPolicy", before.gcPolicy, after.gcPolicy)
        compare("measurementPolicy", before.measurementPolicy, after.measurementPolicy)
        compare("gatePolicy", before.gatePolicy, after.gatePolicy)
        compare(
            "supportedDensities",
            before.supportedDensities.map { it.toString() }.sorted(),
            after.supportedDensities.map { it.toString() }.sorted(),
            identity = true,
        )
        compare("gcIntervalMillis", before.gcIntervalMillis, after.gcIntervalMillis)
        compare("gcByteThreshold", before.gcByteThreshold, after.gcByteThreshold)
        compare("gcEntryThreshold", before.gcEntryThreshold, after.gcEntryThreshold)
        return changes
    }

    fun render(
        before: EngineConfig,
        after: EngineConfig,
    ): String {
        val changes = diff(before, after)
        if (changes.isEmpty()) return "config diff: no changes"
        return buildString {
            appendLine("config diff: ${changes.size} change(s)")
            for (change in changes) appendLine("  ${change.render()}")
            if (changes.any { it.identityRelevant }) {
                appendLine("  WARNING identity-relevant change: CAS hit behavior will change")
            }
        }.trimEnd()
    }
}
