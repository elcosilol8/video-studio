package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MigrationsTest {
    @Test
    fun transformsApply() {
        val record = DataRecord("projects", "p1", mapOf("owner" to "acc-1", "fps" to "30.0", "email" to "  A@B.COM "))
        assertEquals("acc-1", RenameField("projects", "owner", "owner_account_id").apply(record).field("owner_account_id"))
        assertEquals("30", CoerceIntField("projects", "fps", 24).apply(record).field("fps"))
        assertEquals("a@b.com", NormalizeTextField("projects", "email", true).apply(record).field("email"))
        assertEquals("free", AddFieldWithDefault("projects", "plan", "free").apply(record).field("plan"))
        assertNull(DropField("projects", "fps").apply(record).field("fps"))
        val other = DataRecord("videos", "v1", mapOf("owner" to "x"))
        assertEquals(other, RenameField("projects", "owner", "owner_account_id").apply(other))
    }

    @Test
    fun splitMergeMapBoolean() {
        val record = DataRecord("accounts", "a1", mapOf("name" to "Ana Maria", "active" to "si", "plan" to "pro"))
        val split = SplitField("accounts", "name", "first", "last", " ").apply(record)
        assertEquals("Ana", split.field("first"))
        assertEquals("Maria", split.field("last"))
        val merged = MergeFields("accounts", "first", "last", "name", " ").apply(split)
        assertEquals("Ana Maria", merged.field("name"))
        assertEquals("true", CoerceBooleanField("accounts", "active", false).apply(record).field("active"))
        assertEquals("professional", MapFieldValues("accounts", "plan", mapOf("pro" to "professional")).apply(record).field("plan"))
    }

    @Test
    fun planPathAndImpossible() {
        val registry = PlatformMigrations.registry
        val planned = registry.plan(1, 20)
        assertTrue(planned is MigrationPlanResult.Planned)
        assertEquals(19, (planned as MigrationPlanResult.Planned).plan.steps.size)
        assertTrue(registry.plan(20, 1) is MigrationPlanResult.Impossible)
        assertTrue(registry.plan(1, 99) is MigrationPlanResult.Impossible)
        val same = registry.plan(5, 5)
        assertTrue(same is MigrationPlanResult.Planned)
        assertTrue((same as MigrationPlanResult.Planned).plan.steps.isEmpty())
    }

    @Test
    fun executeFullChain() {
        val snapshot =
            DataSnapshot(
                1,
                listOf(
                    DataRecord("accounts", "a1", mapOf("email" to "  ANA@EXAMPLE.COM ")),
                    DataRecord("projects", "p1", mapOf("owner" to "acc-1", "fps" to "29.97")),
                    DataRecord("videos", "v1", mapOf("legacy_thumb_path" to "/tmp/x.png")),
                    DataRecord("temp_renders", "t1", mapOf("path" to "/tmp/y")),
                ),
            )
        val plan = (PlatformMigrations.registry.plan(1, 20) as MigrationPlanResult.Planned).plan
        assertTrue(plan.requiresBackup)
        assertThrows(PlatformException::class.java) {
            executeMigration(snapshot, plan, backupTaken = false, dryRun = false)
        }
        val (migrated, report) = executeMigration(snapshot, plan, backupTaken = true, dryRun = false)
        assertEquals(20, migrated.schemaVersion)
        assertEquals("ana@example.com", migrated.table("accounts")[0].field("email"))
        assertEquals("free", migrated.table("accounts")[0].field("plan"))
        assertEquals("acc-1", migrated.table("projects")[0].field("owner_account_id"))
        assertEquals("29", migrated.table("projects")[0].field("fps"))
        assertNull(migrated.table("videos")[0].field("legacy_thumb_path"))
        assertTrue(migrated.table("temp_renders").isEmpty())
        assertEquals(19, report.appliedStepIds.size)
        assertNotEquals(report.contentHashBefore, report.contentHashAfter)
    }

    @Test
    fun dryRunDoesNotRequireBackup() {
        val snapshot = DataSnapshot(12, listOf(DataRecord("videos", "v1", mapOf("legacy_thumb_path" to "x"))))
        val plan = (PlatformMigrations.registry.plan(12, 13) as MigrationPlanResult.Planned).plan
        val (_, report) = executeMigration(snapshot, plan, backupTaken = false, dryRun = true)
        assertTrue(report.dryRun)
        assertTrue(report.warnings.isNotEmpty())
    }

    @Test
    fun checksumTamperDetection() {
        val registry = PlatformMigrations.registry
        val applied = PlatformMigrations.steps.associate { it.id to it.checksumHex() }
        assertTrue(registry.tamperedSteps(applied).isEmpty())
        val tampered = applied + ("v002-account-plan" to "0".repeat(64))
        assertEquals(listOf("v002-account-plan"), registry.tamperedSteps(tampered))
        assertEquals(listOf("v999-nope"), registry.unknownAppliedSteps(setOf("v999-nope")))
    }

    @Test
    fun rollbackStrategy() {
        val registry = PlatformMigrations.registry
        assertTrue(rollbackStrategy(registry, 10, 10) is RollbackStrategy.AlreadyThere)
        assertTrue(rollbackStrategy(registry, 5, 3) is RollbackStrategy.ReverseSteps)
        assertTrue(rollbackStrategy(registry, 20, 12) is RollbackStrategy.RestoreBackup)
    }

    @Test
    fun snapshotValidation() {
        val snapshot =
            DataSnapshot(
                20,
                listOf(
                    DataRecord("accounts", "a1", mapOf("email" to "a@b.c")),
                    DataRecord("projects", "p1", mapOf("owner_account_id" to "acc", "fps" to "30")),
                ),
            )
        val issues = validateSnapshot(snapshot, PlatformMigrations.requiredFieldsLatest)
        assertEquals(1, issues.size)
        assertEquals("accounts", issues[0].table)
        assertTrue(issues[0].problem.contains("plan"))
    }

    @Test
    fun destructiveStepMustRequireBackup() {
        assertThrows(PlatformException::class.java) {
            MigrationStep("x-drop", 1, 2, "drop", listOf(DropField("t", "f")), reversible = false, requiresBackup = false)
        }
    }
}
