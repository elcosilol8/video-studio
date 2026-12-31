package com.rotalex.videostudio.core.engine.engine2.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConfigDiffTest {

    @Test
    fun identicalConfigsNoChanges() {
        val config = EngineConfig.default("2.0.0", cpuCores = 4, ramBytes = 8L * 1024 * 1024 * 1024)
        assertEquals(emptyList<ConfigDiff.Change>(), ConfigDiff.diff(config, config))
        assertTrue(ConfigDiff.render(config, config).contains("no changes"))
        assertEquals(emptyList<String>(), config.validate())
    }

    @Test
    fun identityChangesFlagged() {
        val before = EngineConfig.default("2.0.0", cpuCores = 4, ramBytes = 8L * 1024 * 1024 * 1024)
        val after = before.copy(engineVersion = "2.1.0", gcIntervalMillis = 60_000)
        val changes = ConfigDiff.diff(before, after)
        assertEquals(2, changes.size)
        assertTrue(changes.first { it.field == "engineVersion" }.identityRelevant)
        assertTrue(!changes.first { it.field == "gcIntervalMillis" }.identityRelevant)
        assertTrue(ConfigDiff.render(before, after).contains("WARNING identity"))
    }

    @Test
    fun ciConfigValid() {
        val ci = EngineConfig.ci("2.0.0")
        assertEquals(emptyList<String>(), ci.validate())
    }
}
