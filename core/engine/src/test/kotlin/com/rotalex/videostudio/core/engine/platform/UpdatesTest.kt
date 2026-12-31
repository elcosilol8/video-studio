package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class UpdatesTest {
    private val key = ByteArray(32) { 21 }
    private val now = 1_700_000_000_000L

    private fun manifest(
        version: String = "1.1.0",
        channel: UpdateChannel = UpdateChannel.STABLE,
        rollout: Double = 100.0,
        mandatory: Boolean = false,
    ) = UpdateManifest(
        version = SemVer.parse(version),
        channel = channel,
        releasedAtMs = now,
        rolloutPercent = rollout,
        minSupportedVersion = SemVer.parse("1.0.0"),
        schemaVersion = 20,
        requiresRestart = true,
        mandatory = mandatory,
        artifacts =
            listOf(
                UpdateArtifact("linux", "x64", "https://example.com/app.tar.gz", 1000, "a".repeat(64)),
                UpdateArtifact("android", "universal", "https://example.com/app.apk", 2000, "b".repeat(64)),
            ),
        releaseNotes = "## Novedades\n- Algo",
        signatureHex = "",
    ).sign(key)

    private fun prefs(
        channel: UpdateChannel = UpdateChannel.STABLE,
        prerelease: Boolean = false,
    ) = UpdatePreferences(channel, prerelease, autoDownload = true, autoInstall = false, meteredConnection = false)

    @Test
    fun semVerParsingAndOrdering() {
        assertEquals(SemVer(1, 2, 3), SemVer.parse("v1.2.3"))
        assertTrue(SemVer.parse("1.2.3") > SemVer.parse("1.2.3-beta.1"))
        assertTrue(SemVer.parse("1.2.3-beta.2") > SemVer.parse("1.2.3-beta.1"))
        assertTrue(SemVer.parse("2.0.0") > SemVer.parse("1.9.9"))
        assertEquals("1.2.3-beta.1+build.5", SemVer.parse("1.2.3-beta.1+build.5").toString())
        assertThrows(PlatformException::class.java) { SemVer.parse("1.2") }
        assertThrows(PlatformException::class.java) { SemVer.parse("01.2.3") }
        assertNull(SemVer.parseOrNull("nope"))
    }

    @Test
    fun versionRanges() {
        assertTrue(VersionRange("^1.2.3").contains(SemVer.parse("1.9.0")))
        assertFalse(VersionRange("^1.2.3").contains(SemVer.parse("2.0.0")))
        assertTrue(VersionRange("~1.2.3").contains(SemVer.parse("1.2.9")))
        assertFalse(VersionRange("~1.2.3").contains(SemVer.parse("1.3.0")))
        assertTrue(VersionRange(">=1.0.0 <2.0.0").contains(SemVer.parse("1.5.0")))
        assertTrue(VersionRange("1.2.x").contains(SemVer.parse("1.2.7")))
        assertTrue(VersionRange("*").contains(SemVer.parse("9.9.9")))
    }

    @Test
    fun updateAvailableAndUpToDate() {
        val decision = decideUpdate(SemVer.parse("1.0.0"), manifest(), "install-1", "linux", "x64", prefs(), key)
        assertEquals(UpdateDecisionKind.UPDATE_AVAILABLE, decision.kind)
        assertNotNull(decision.artifact)
        val current = decideUpdate(SemVer.parse("1.1.0"), manifest(), "install-1", "linux", "x64", prefs(), key)
        assertEquals(UpdateDecisionKind.UP_TO_DATE, current.kind)
        val downgrade = decideUpdate(SemVer.parse("1.2.0"), manifest(), "install-1", "linux", "x64", prefs(), key)
        assertEquals(UpdateDecisionKind.DOWNGRADE_REFUSED, downgrade.kind)
    }

    @Test
    fun signatureAndChannelGuards() {
        val unsigned = manifest().copy(signatureHex = "0".repeat(64))
        assertEquals(
            UpdateDecisionKind.SIGNATURE_INVALID,
            decideUpdate(SemVer.parse("1.0.0"), unsigned, "i", "linux", "x64", prefs(), key).kind,
        )
        val beta = manifest(channel = UpdateChannel.BETA)
        assertEquals(
            UpdateDecisionKind.WRONG_CHANNEL,
            decideUpdate(SemVer.parse("1.0.0"), beta, "i", "linux", "x64", prefs(), key).kind,
        )
        assertEquals(
            UpdateDecisionKind.UPDATE_AVAILABLE,
            decideUpdate(SemVer.parse("1.0.0"), beta, "i", "linux", "x64", prefs(UpdateChannel.BETA), key).kind,
        )
    }

    @Test
    fun prereleaseAndArtifactGuards() {
        val pre = manifest(version = "1.2.0-beta.1", channel = UpdateChannel.BETA)
        assertEquals(
            UpdateDecisionKind.PRERELEASE_NOT_ALLOWED,
            decideUpdate(SemVer.parse("1.0.0"), pre, "i", "linux", "x64", prefs(UpdateChannel.BETA), key).kind,
        )
        assertEquals(
            UpdateDecisionKind.NO_ARTIFACT_FOR_PLATFORM,
            decideUpdate(SemVer.parse("1.0.0"), manifest(), "i", "windows", "x64", prefs(), key).kind,
        )
        assertNotNull(manifest().artifactFor("android", "arm64"))
    }

    @Test
    fun rolloutIsMonotonic() {
        var previous = emptySet<String>()
        for (percent in listOf(0.0, 1.0, 5.0, 25.0, 50.0, 100.0)) {
            val included =
                (0 until 500)
                    .map { "install-$it" }
                    .filter { install ->
                        decideUpdate(SemVer.parse("1.0.0"), manifest(rollout = percent), install, "linux", "x64", prefs(), key).shouldUpdate
                    }.toSet()
            assertTrue(included.containsAll(previous), "rollout $percent lost installs")
            previous = included
        }
        assertEquals(500, previous.size)
    }

    @Test
    fun mandatoryBypassesRollout() {
        val decision =
            decideUpdate(
                SemVer.parse("1.0.0"),
                manifest(rollout = 0.0, mandatory = true),
                "install-x",
                "linux",
                "x64",
                prefs(),
                key,
            )
        assertEquals(UpdateDecisionKind.MANDATORY_UPDATE, decision.kind)
        assertTrue(shouldAutoDownload(decision, prefs().copy(meteredConnection = true)))
    }

    @Test
    fun rollbackEligibilityRules() {
        assertTrue(rollbackEligibility(SemVer.parse("1.0.0"), SemVer.parse("1.1.0"), 20, 20, false, 1).eligible)
        assertFalse(rollbackEligibility(SemVer.parse("1.0.0"), SemVer.parse("1.1.0"), 19, 20, false, 1).eligible)
        val withBackup = rollbackEligibility(SemVer.parse("1.0.0"), SemVer.parse("1.1.0"), 19, 20, true, 1)
        assertTrue(withBackup.eligible)
        assertTrue(withBackup.dataLossRisk)
        assertFalse(rollbackEligibility(SemVer.parse("1.0.0"), SemVer.parse("1.1.0"), 20, 20, true, 60).eligible)
    }

    @Test
    fun releaseNotesAndSchedules() {
        val sections = parseReleaseNotes("Intro\n## Novedades\n- Uno\n- Dos\n## Arreglos\n- Tres")
        assertEquals(listOf("General", "Novedades", "Arreglos"), sections.map { it.heading })
        assertEquals(2, sections[1].items.size)
        val schedule = UpdateChannels.schedules.getValue("standard")
        assertEquals(5.0, schedule.percentAt(0))
        assertEquals(50.0, schedule.percentAt(3))
        assertEquals(100.0, schedule.percentAt(30))
        assertEquals(7, schedule.fullyRolledOutAtDay())
    }
}
