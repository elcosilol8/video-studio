package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Catalog contract tests: every shipped catalog entry is exercised
 * individually so a bad edit to one entry fails with its name in the test.
 */
class CatalogContractTest {

    @Test
    fun permission_account_view() {
        val permission = FactoryPermissions.require("account.view")
        assertEquals("account.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_account_edit() {
        val permission = FactoryPermissions.require("account.edit")
        assertEquals("account.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_account_manage_billing() {
        val permission = FactoryPermissions.require("account.manage-billing")
        assertEquals("account.manage-billing", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_account_delete() {
        val permission = FactoryPermissions.require("account.delete")
        assertEquals("account.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_account_export() {
        val permission = FactoryPermissions.require("account.export")
        assertEquals("account.export", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_account_transfer_ownership() {
        val permission = FactoryPermissions.require("account.transfer-ownership")
        assertEquals("account.transfer-ownership", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_team_view() {
        val permission = FactoryPermissions.require("team.view")
        assertEquals("team.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_team_invite() {
        val permission = FactoryPermissions.require("team.invite")
        assertEquals("team.invite", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_team_remove_member() {
        val permission = FactoryPermissions.require("team.remove-member")
        assertEquals("team.remove-member", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_team_manage_roles() {
        val permission = FactoryPermissions.require("team.manage-roles")
        assertEquals("team.manage-roles", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_team_delete() {
        val permission = FactoryPermissions.require("team.delete")
        assertEquals("team.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_view() {
        val permission = FactoryPermissions.require("project.view")
        assertEquals("project.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_create() {
        val permission = FactoryPermissions.require("project.create")
        assertEquals("project.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_edit() {
        val permission = FactoryPermissions.require("project.edit")
        assertEquals("project.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_delete() {
        val permission = FactoryPermissions.require("project.delete")
        assertEquals("project.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_duplicate() {
        val permission = FactoryPermissions.require("project.duplicate")
        assertEquals("project.duplicate", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_share() {
        val permission = FactoryPermissions.require("project.share")
        assertEquals("project.share", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_render() {
        val permission = FactoryPermissions.require("project.render")
        assertEquals("project.render", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_project_export() {
        val permission = FactoryPermissions.require("project.export")
        assertEquals("project.export", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_video_view() {
        val permission = FactoryPermissions.require("video.view")
        assertEquals("video.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_video_edit() {
        val permission = FactoryPermissions.require("video.edit")
        assertEquals("video.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_video_delete() {
        val permission = FactoryPermissions.require("video.delete")
        assertEquals("video.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_video_download() {
        val permission = FactoryPermissions.require("video.download")
        assertEquals("video.download", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_video_publish() {
        val permission = FactoryPermissions.require("video.publish")
        assertEquals("video.publish", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_video_schedule() {
        val permission = FactoryPermissions.require("video.schedule")
        assertEquals("video.schedule", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_template_view() {
        val permission = FactoryPermissions.require("template.view")
        assertEquals("template.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_template_create() {
        val permission = FactoryPermissions.require("template.create")
        assertEquals("template.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_template_edit() {
        val permission = FactoryPermissions.require("template.edit")
        assertEquals("template.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_template_delete() {
        val permission = FactoryPermissions.require("template.delete")
        assertEquals("template.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_template_publish() {
        val permission = FactoryPermissions.require("template.publish")
        assertEquals("template.publish", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_preset_view() {
        val permission = FactoryPermissions.require("preset.view")
        assertEquals("preset.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_preset_create() {
        val permission = FactoryPermissions.require("preset.create")
        assertEquals("preset.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_preset_edit() {
        val permission = FactoryPermissions.require("preset.edit")
        assertEquals("preset.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_preset_delete() {
        val permission = FactoryPermissions.require("preset.delete")
        assertEquals("preset.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_preset_install() {
        val permission = FactoryPermissions.require("preset.install")
        assertEquals("preset.install", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_character_view() {
        val permission = FactoryPermissions.require("character.view")
        assertEquals("character.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_character_create() {
        val permission = FactoryPermissions.require("character.create")
        assertEquals("character.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_character_edit() {
        val permission = FactoryPermissions.require("character.edit")
        assertEquals("character.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_character_delete() {
        val permission = FactoryPermissions.require("character.delete")
        assertEquals("character.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_character_export() {
        val permission = FactoryPermissions.require("character.export")
        assertEquals("character.export", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_asset_view() {
        val permission = FactoryPermissions.require("asset.view")
        assertEquals("asset.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_asset_upload() {
        val permission = FactoryPermissions.require("asset.upload")
        assertEquals("asset.upload", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_asset_delete() {
        val permission = FactoryPermissions.require("asset.delete")
        assertEquals("asset.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_asset_license_check() {
        val permission = FactoryPermissions.require("asset.license-check")
        assertEquals("asset.license-check", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_render_enqueue() {
        val permission = FactoryPermissions.require("render.enqueue")
        assertEquals("render.enqueue", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_render_cancel() {
        val permission = FactoryPermissions.require("render.cancel")
        assertEquals("render.cancel", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_render_view_logs() {
        val permission = FactoryPermissions.require("render.view-logs")
        assertEquals("render.view-logs", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_render_priority() {
        val permission = FactoryPermissions.require("render.priority")
        assertEquals("render.priority", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_backup_create() {
        val permission = FactoryPermissions.require("backup.create")
        assertEquals("backup.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_backup_restore() {
        val permission = FactoryPermissions.require("backup.restore")
        assertEquals("backup.restore", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_backup_delete() {
        val permission = FactoryPermissions.require("backup.delete")
        assertEquals("backup.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_backup_download() {
        val permission = FactoryPermissions.require("backup.download")
        assertEquals("backup.download", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_backup_schedule() {
        val permission = FactoryPermissions.require("backup.schedule")
        assertEquals("backup.schedule", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_migration_plan() {
        val permission = FactoryPermissions.require("migration.plan")
        assertEquals("migration.plan", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_migration_apply() {
        val permission = FactoryPermissions.require("migration.apply")
        assertEquals("migration.apply", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_migration_rollback() {
        val permission = FactoryPermissions.require("migration.rollback")
        assertEquals("migration.rollback", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_import_preview() {
        val permission = FactoryPermissions.require("import.preview")
        assertEquals("import.preview", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_import_apply() {
        val permission = FactoryPermissions.require("import.apply")
        assertEquals("import.apply", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_import_overwrite() {
        val permission = FactoryPermissions.require("import.overwrite")
        assertEquals("import.overwrite", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_export_create() {
        val permission = FactoryPermissions.require("export.create")
        assertEquals("export.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_export_download() {
        val permission = FactoryPermissions.require("export.download")
        assertEquals("export.download", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_update_check() {
        val permission = FactoryPermissions.require("update.check")
        assertEquals("update.check", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_update_install() {
        val permission = FactoryPermissions.require("update.install")
        assertEquals("update.install", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_update_rollback() {
        val permission = FactoryPermissions.require("update.rollback")
        assertEquals("update.rollback", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_update_manage_channel() {
        val permission = FactoryPermissions.require("update.manage-channel")
        assertEquals("update.manage-channel", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_api_token_view() {
        val permission = FactoryPermissions.require("api-token.view")
        assertEquals("api-token.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_api_token_create() {
        val permission = FactoryPermissions.require("api-token.create")
        assertEquals("api-token.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_api_token_revoke() {
        val permission = FactoryPermissions.require("api-token.revoke")
        assertEquals("api-token.revoke", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_mcp_connect() {
        val permission = FactoryPermissions.require("mcp.connect")
        assertEquals("mcp.connect", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_mcp_dry_run() {
        val permission = FactoryPermissions.require("mcp.dry-run")
        assertEquals("mcp.dry-run", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_mcp_execute() {
        val permission = FactoryPermissions.require("mcp.execute")
        assertEquals("mcp.execute", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_mcp_approve() {
        val permission = FactoryPermissions.require("mcp.approve")
        assertEquals("mcp.approve", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_audit_view() {
        val permission = FactoryPermissions.require("audit.view")
        assertEquals("audit.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_audit_export() {
        val permission = FactoryPermissions.require("audit.export")
        assertEquals("audit.export", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_audit_verify() {
        val permission = FactoryPermissions.require("audit.verify")
        assertEquals("audit.verify", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_security_view() {
        val permission = FactoryPermissions.require("security.view")
        assertEquals("security.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_security_manage_sessions() {
        val permission = FactoryPermissions.require("security.manage-sessions")
        assertEquals("security.manage-sessions", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_security_manage_keys() {
        val permission = FactoryPermissions.require("security.manage-keys")
        assertEquals("security.manage-keys", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_security_manage_policy() {
        val permission = FactoryPermissions.require("security.manage-policy")
        assertEquals("security.manage-policy", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_publish_connect_channel() {
        val permission = FactoryPermissions.require("publish.connect-channel")
        assertEquals("publish.connect-channel", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_publish_disconnect_channel() {
        val permission = FactoryPermissions.require("publish.disconnect-channel")
        assertEquals("publish.disconnect-channel", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_publish_view_analytics() {
        val permission = FactoryPermissions.require("publish.view-analytics")
        assertEquals("publish.view-analytics", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_design_view_tokens() {
        val permission = FactoryPermissions.require("design.view-tokens")
        assertEquals("design.view-tokens", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_design_edit_tokens() {
        val permission = FactoryPermissions.require("design.edit-tokens")
        assertEquals("design.edit-tokens", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_design_run_check() {
        val permission = FactoryPermissions.require("design.run-check")
        assertEquals("design.run-check", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_design_override_check() {
        val permission = FactoryPermissions.require("design.override-check")
        assertEquals("design.override-check", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_director_view() {
        val permission = FactoryPermissions.require("director.view")
        assertEquals("director.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_director_edit() {
        val permission = FactoryPermissions.require("director.edit")
        assertEquals("director.edit", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_director_auto_direct() {
        val permission = FactoryPermissions.require("director.auto-direct")
        assertEquals("director.auto-direct", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_quota_view() {
        val permission = FactoryPermissions.require("quota.view")
        assertEquals("quota.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_quota_raise() {
        val permission = FactoryPermissions.require("quota.raise")
        assertEquals("quota.raise", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_plugin_view() {
        val permission = FactoryPermissions.require("plugin.view")
        assertEquals("plugin.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_plugin_install() {
        val permission = FactoryPermissions.require("plugin.install")
        assertEquals("plugin.install", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_plugin_remove() {
        val permission = FactoryPermissions.require("plugin.remove")
        assertEquals("plugin.remove", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_plugin_configure() {
        val permission = FactoryPermissions.require("plugin.configure")
        assertEquals("plugin.configure", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_webhook_view() {
        val permission = FactoryPermissions.require("webhook.view")
        assertEquals("webhook.view", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_webhook_create() {
        val permission = FactoryPermissions.require("webhook.create")
        assertEquals("webhook.create", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_webhook_delete() {
        val permission = FactoryPermissions.require("webhook.delete")
        assertEquals("webhook.delete", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun permission_webhook_test() {
        val permission = FactoryPermissions.require("webhook.test")
        assertEquals("webhook.test", permission.id)
        assertTrue(permission.description.isNotBlank())
        if (permission.risk == PermissionRisk.CRITICAL) {
            assertTrue(permission.requiresStepUp)
            assertTrue(permission.audited)
        }
        if (permission.risk.ordinal >= PermissionRisk.HIGH.ordinal) {
            assertTrue(permission.audited)
        }
    }

    @Test
    fun auditEvent_auth_login_success() {
        val type = AuditEventTypes.require("auth.login.success")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.login.success", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_login_failure() {
        val type = AuditEventTypes.require("auth.login.failure")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.login.failure", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_logout() {
        val type = AuditEventTypes.require("auth.logout")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.logout", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_step_up_success() {
        val type = AuditEventTypes.require("auth.step_up.success")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.step_up.success", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_step_up_failure() {
        val type = AuditEventTypes.require("auth.step_up.failure")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.step_up.failure", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_password_changed() {
        val type = AuditEventTypes.require("auth.password.changed")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.password.changed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_password_reset_requested() {
        val type = AuditEventTypes.require("auth.password.reset_requested")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.password.reset_requested", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_session_revoked() {
        val type = AuditEventTypes.require("auth.session.revoked")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.session.revoked", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_token_created() {
        val type = AuditEventTypes.require("auth.token.created")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.token.created", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_token_revoked() {
        val type = AuditEventTypes.require("auth.token.revoked")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.token.revoked", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_auth_token_reuse_detected() {
        val type = AuditEventTypes.require("auth.token.reuse_detected")
        assertEquals("auth", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("auth.token.reuse_detected", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_account_created() {
        val type = AuditEventTypes.require("account.created")
        assertEquals("account", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("account.created", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_account_deleted() {
        val type = AuditEventTypes.require("account.deleted")
        assertEquals("account", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("account.deleted", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_account_plan_changed() {
        val type = AuditEventTypes.require("account.plan.changed")
        assertEquals("account", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("account.plan.changed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_account_ownership_transferred() {
        val type = AuditEventTypes.require("account.ownership.transferred")
        assertEquals("account", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("account.ownership.transferred", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_team_member_invited() {
        val type = AuditEventTypes.require("team.member.invited")
        assertEquals("team", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("team.member.invited", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_team_member_removed() {
        val type = AuditEventTypes.require("team.member.removed")
        assertEquals("team", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("team.member.removed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_team_role_assigned() {
        val type = AuditEventTypes.require("team.role.assigned")
        assertEquals("team", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("team.role.assigned", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_project_created() {
        val type = AuditEventTypes.require("project.created")
        assertEquals("project", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("project.created", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_project_deleted() {
        val type = AuditEventTypes.require("project.deleted")
        assertEquals("project", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("project.deleted", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_project_shared() {
        val type = AuditEventTypes.require("project.shared")
        assertEquals("project", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("project.shared", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_project_exported() {
        val type = AuditEventTypes.require("project.exported")
        assertEquals("project", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("project.exported", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_video_published() {
        val type = AuditEventTypes.require("video.published")
        assertEquals("video", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("video.published", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_video_deleted() {
        val type = AuditEventTypes.require("video.deleted")
        assertEquals("video", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("video.deleted", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_render_enqueued() {
        val type = AuditEventTypes.require("render.enqueued")
        assertEquals("render", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("render.enqueued", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_render_failed() {
        val type = AuditEventTypes.require("render.failed")
        assertEquals("render", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("render.failed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_render_quota_exceeded() {
        val type = AuditEventTypes.require("render.quota_exceeded")
        assertEquals("render", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("render.quota_exceeded", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_backup_created() {
        val type = AuditEventTypes.require("backup.created")
        assertEquals("backup", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("backup.created", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_backup_verified() {
        val type = AuditEventTypes.require("backup.verified")
        assertEquals("backup", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("backup.verified", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_backup_verification_failed() {
        val type = AuditEventTypes.require("backup.verification_failed")
        assertEquals("backup", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("backup.verification_failed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_backup_restored() {
        val type = AuditEventTypes.require("backup.restored")
        assertEquals("backup", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("backup.restored", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_backup_deleted() {
        val type = AuditEventTypes.require("backup.deleted")
        assertEquals("backup", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("backup.deleted", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_migration_planned() {
        val type = AuditEventTypes.require("migration.planned")
        assertEquals("migration", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("migration.planned", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_migration_applied() {
        val type = AuditEventTypes.require("migration.applied")
        assertEquals("migration", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("migration.applied", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_migration_rolled_back() {
        val type = AuditEventTypes.require("migration.rolled_back")
        assertEquals("migration", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("migration.rolled_back", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_migration_failed() {
        val type = AuditEventTypes.require("migration.failed")
        assertEquals("migration", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("migration.failed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_import_previewed() {
        val type = AuditEventTypes.require("import.previewed")
        assertEquals("import", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("import.previewed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_import_applied() {
        val type = AuditEventTypes.require("import.applied")
        assertEquals("import", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("import.applied", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_import_rejected() {
        val type = AuditEventTypes.require("import.rejected")
        assertEquals("import", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("import.rejected", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_export_created() {
        val type = AuditEventTypes.require("export.created")
        assertEquals("export", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("export.created", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_update_checked() {
        val type = AuditEventTypes.require("update.checked")
        assertEquals("update", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("update.checked", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_update_installed() {
        val type = AuditEventTypes.require("update.installed")
        assertEquals("update", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("update.installed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_update_rolled_back() {
        val type = AuditEventTypes.require("update.rolled_back")
        assertEquals("update", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("update.rolled_back", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_update_signature_rejected() {
        val type = AuditEventTypes.require("update.signature_rejected")
        assertEquals("update", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("update.signature_rejected", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_security_policy_changed() {
        val type = AuditEventTypes.require("security.policy.changed")
        assertEquals("security", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("security.policy.changed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_security_key_rotated() {
        val type = AuditEventTypes.require("security.key.rotated")
        assertEquals("security", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("security.key.rotated", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_security_key_retired() {
        val type = AuditEventTypes.require("security.key.retired")
        assertEquals("security", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("security.key.retired", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_security_access_denied() {
        val type = AuditEventTypes.require("security.access_denied")
        assertEquals("security", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("security.access_denied", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_mcp_connected() {
        val type = AuditEventTypes.require("mcp.connected")
        assertEquals("mcp", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("mcp.connected", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_mcp_operation_executed() {
        val type = AuditEventTypes.require("mcp.operation.executed")
        assertEquals("mcp", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("mcp.operation.executed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_mcp_operation_rejected() {
        val type = AuditEventTypes.require("mcp.operation.rejected")
        assertEquals("mcp", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("mcp.operation.rejected", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_plugin_installed() {
        val type = AuditEventTypes.require("plugin.installed")
        assertEquals("plugin", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("plugin.installed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_plugin_removed() {
        val type = AuditEventTypes.require("plugin.removed")
        assertEquals("plugin", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("plugin.removed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_webhook_created() {
        val type = AuditEventTypes.require("webhook.created")
        assertEquals("webhook", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("webhook.created", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_webhook_delivery_failed() {
        val type = AuditEventTypes.require("webhook.delivery_failed")
        assertEquals("webhook", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("webhook.delivery_failed", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_design_check_overridden() {
        val type = AuditEventTypes.require("design.check_overridden")
        assertEquals("design", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("design.check_overridden", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun auditEvent_quota_raised() {
        val type = AuditEventTypes.require("quota.raised")
        assertEquals("quota", type.category)
        assertTrue(type.retentionDays >= 90)
        assertTrue(type.description.isNotBlank())
        val chain = AuditChain()
        val entry = chain.append("quota.raised", "tester", PrincipalKind.USER, "acc", "resource", "r1", 1000L)
        assertTrue(entry.hashMatches())
        assertTrue(chain.verify().intact)
    }

    @Test
    fun gesture_wave_hello() {
        val gesture = Gestures.require("wave-hello")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for wave-hello")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_nod_greeting() {
        val gesture = Gestures.require("nod-greeting")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for nod-greeting")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_bow_slight() {
        val gesture = Gestures.require("bow-slight")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for bow-slight")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_open_palms() {
        val gesture = Gestures.require("open-palms")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for open-palms")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_fist_pump() {
        val gesture = Gestures.require("fist-pump")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for fist-pump")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_count_one() {
        val gesture = Gestures.require("count-one")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for count-one")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_count_two() {
        val gesture = Gestures.require("count-two")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for count-two")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_count_three() {
        val gesture = Gestures.require("count-three")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for count-three")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_point_right() {
        val gesture = Gestures.require("point-right")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for point-right")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_point_left() {
        val gesture = Gestures.require("point-left")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for point-left")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_point_up() {
        val gesture = Gestures.require("point-up")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for point-up")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_point_down() {
        val gesture = Gestures.require("point-down")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for point-down")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_present_both() {
        val gesture = Gestures.require("present-both")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for present-both")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_big_circle() {
        val gesture = Gestures.require("big-circle")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for big-circle")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_small_pinch() {
        val gesture = Gestures.require("small-pinch")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for small-pinch")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_spread_wide() {
        val gesture = Gestures.require("spread-wide")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for spread-wide")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_stack_layers() {
        val gesture = Gestures.require("stack-layers")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for stack-layers")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_rising_graph() {
        val gesture = Gestures.require("rising-graph")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for rising-graph")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_falling_graph() {
        val gesture = Gestures.require("falling-graph")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for falling-graph")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_beat_down() {
        val gesture = Gestures.require("beat-down")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for beat-down")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_beat_side() {
        val gesture = Gestures.require("beat-side")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for beat-side")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_beat_both() {
        val gesture = Gestures.require("beat-both")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for beat-both")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_head_tilt_beat() {
        val gesture = Gestures.require("head-tilt-beat")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for head-tilt-beat")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_celebrate_jump() {
        val gesture = Gestures.require("celebrate-jump")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for celebrate-jump")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_shrug() {
        val gesture = Gestures.require("shrug")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for shrug")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_facepalm() {
        val gesture = Gestures.require("facepalm")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for facepalm")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_thumbs_up() {
        val gesture = Gestures.require("thumbs-up")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for thumbs-up")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_thumbs_down() {
        val gesture = Gestures.require("thumbs-down")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for thumbs-down")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_apology_bow() {
        val gesture = Gestures.require("apology-bow")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for apology-bow")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_weight_shift() {
        val gesture = Gestures.require("weight-shift")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for weight-shift")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_look_around() {
        val gesture = Gestures.require("look-around")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for look-around")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_scratch_head() {
        val gesture = Gestures.require("scratch-head")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for scratch-head")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_stretch() {
        val gesture = Gestures.require("stretch")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for stretch")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_tap_foot() {
        val gesture = Gestures.require("tap-foot")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for tap-foot")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_turn_to_content() {
        val gesture = Gestures.require("turn-to-content")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for turn-to-content")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_turn_to_camera() {
        val gesture = Gestures.require("turn-to-camera")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for turn-to-camera")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_step_aside() {
        val gesture = Gestures.require("step-aside")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for step-aside")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun gesture_lean_in() {
        val gesture = Gestures.require("lean-in")
        assertTrue(gesture.durationSeconds > 0)
        assertNotNull(Expressions.find(gesture.expressionId), "expression for lean-in")
        val clip = gesture.toClip()
        assertEquals(gesture.durationSeconds, clip.durationSeconds, 1e-9)
        val midPose = gesture.poseAt(gesture.durationSeconds / 2)
        assertTrue(midPose.anglesDegrees.values.all { it.isFinite() })
        val skeleton = HumanoidRig.skeleton()
        assertEquals(HumanoidRig.bones.size, forwardKinematics(skeleton, midPose).size)
    }

    @Test
    fun expression_neutral() {
        val expression = Expressions.neutral
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_happy() {
        val expression = Expressions.happy
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_joyful() {
        val expression = Expressions.joyful
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_content() {
        val expression = Expressions.content
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_sad() {
        val expression = Expressions.sad
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_angry() {
        val expression = Expressions.angry
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_surprised() {
        val expression = Expressions.surprised
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_fearful() {
        val expression = Expressions.fearful
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_disgusted() {
        val expression = Expressions.disgusted
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_contempt() {
        val expression = Expressions.contempt
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_thinking() {
        val expression = Expressions.thinking
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_confused() {
        val expression = Expressions.confused
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_determined() {
        val expression = Expressions.determined
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_proud() {
        val expression = Expressions.proud
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_tired() {
        val expression = Expressions.tired
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_focused() {
        val expression = Expressions.focused
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_playful() {
        val expression = Expressions.playful
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_embarrassed() {
        val expression = Expressions.embarrassed
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_skeptical() {
        val expression = Expressions.skeptical
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun expression_relieved() {
        val expression = Expressions.relieved
        assertTrue(expression.weights.values.all { it in 0.0..1.0 })
        assertTrue(expression.valence in -1.0..1.0)
        assertTrue(expression.arousal in -1.0..1.0)
        val face = composeFace(expression, 1.0, Visemes.rest, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.eyeOpenness() in 0.0..1.0)
        assertEquals(expression.id, Expressions.require(expression.id).id)
    }

    @Test
    fun viseme_rest() {
        val viseme = Visemes.rest
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_a() {
        val viseme = Visemes.a
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_e() {
        val viseme = Visemes.e
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_i() {
        val viseme = Visemes.i
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_o() {
        val viseme = Visemes.o
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_u() {
        val viseme = Visemes.u
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_p() {
        val viseme = Visemes.p
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_m() {
        val viseme = Visemes.m
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_f() {
        val viseme = Visemes.f
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_t() {
        val viseme = Visemes.t
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_n() {
        val viseme = Visemes.n
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_l() {
        val viseme = Visemes.l
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_r() {
        val viseme = Visemes.r
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_s() {
        val viseme = Visemes.s
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_k() {
        val viseme = Visemes.k
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun viseme_sil() {
        val viseme = Visemes.sil
        assertTrue(viseme.jawOpen in 0.0..1.0)
        assertTrue(viseme.lipRound in 0.0..1.0)
        assertTrue(viseme.lipPress in 0.0..1.0)
        val blended = viseme.lerpTo(Visemes.rest, 0.5)
        assertTrue(blended.jawOpen in 0.0..1.0)
    }

    @Test
    fun shotType_hook_close_push() {
        val type = ShotTypes.find("hook-close-push")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_hook_medium_static() {
        val type = ShotTypes.find("hook-medium-static")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_problem_medium() {
        val type = ShotTypes.find("problem-medium")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_problem_close_handheld() {
        val type = ShotTypes.find("problem-close-handheld")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_explain_medium_pan() {
        val type = ShotTypes.find("explain-medium-pan")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_explain_wide_content() {
        val type = ShotTypes.find("explain-wide-content")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_example_content_full() {
        val type = ShotTypes.find("example-content-full")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_evidence_close_asset() {
        val type = ShotTypes.find("evidence-close-asset")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_twist_whip() {
        val type = ShotTypes.find("twist-whip")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_twist_dolly_zoom() {
        val type = ShotTypes.find("twist-dolly-zoom")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_payoff_wide_celebrate() {
        val type = ShotTypes.find("payoff-wide-celebrate")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_payoff_close_smile() {
        val type = ShotTypes.find("payoff-close-smile")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_cta_medium_point() {
        val type = ShotTypes.find("cta-medium-point")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_cta_close_direct() {
        val type = ShotTypes.find("cta-close-direct")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_transition_crane() {
        val type = ShotTypes.find("transition-crane")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_recap_medium_track() {
        val type = ShotTypes.find("recap-medium-track")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_orbit_showcase() {
        val type = ShotTypes.find("orbit-showcase")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_tilt_reveal() {
        val type = ShotTypes.find("tilt-reveal")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_extreme_close_detail() {
        val type = ShotTypes.find("extreme-close-detail")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun shotType_establishing_wide() {
        val type = ShotTypes.find("establishing-wide")
        assertNotNull(type)
        assertTrue(type!!.suitableBeats.isNotEmpty())
        assertTrue(type.energy in 0.0..1.0)
        for (beat in type.suitableBeats) {
            assertTrue(ShotTypes.forBeat(beat).contains(type))
        }
    }

    @Test
    fun bundleKind_account_settings() {
        val kind = BundleEntityKinds.require("account-settings")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("account-settings", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_project() {
        val kind = BundleEntityKinds.require("project")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("project", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_video() {
        val kind = BundleEntityKinds.require("video")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("video", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_template() {
        val kind = BundleEntityKinds.require("template")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("template", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_preset() {
        val kind = BundleEntityKinds.require("preset")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("preset", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_preset_pack() {
        val kind = BundleEntityKinds.require("preset-pack")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("preset-pack", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_character() {
        val kind = BundleEntityKinds.require("character")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("character", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_asset_ref() {
        val kind = BundleEntityKinds.require("asset-ref")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("asset-ref", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_design_tokens() {
        val kind = BundleEntityKinds.require("design-tokens")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("design-tokens", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_director_plan() {
        val kind = BundleEntityKinds.require("director-plan")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("director-plan", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_backup_profile() {
        val kind = BundleEntityKinds.require("backup-profile")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("backup-profile", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_update_settings() {
        val kind = BundleEntityKinds.require("update-settings")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("update-settings", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_api_token_meta() {
        val kind = BundleEntityKinds.require("api-token-meta")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("api-token-meta", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_webhook() {
        val kind = BundleEntityKinds.require("webhook")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("webhook", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_plugin_config() {
        val kind = BundleEntityKinds.require("plugin-config")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("plugin-config", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_quota_override() {
        val kind = BundleEntityKinds.require("quota-override")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("quota-override", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_audit_export() {
        val kind = BundleEntityKinds.require("audit-export")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("audit-export", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_publish_calendar() {
        val kind = BundleEntityKinds.require("publish-calendar")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("publish-calendar", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_caption_set() {
        val kind = BundleEntityKinds.require("caption-set")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("caption-set", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun bundleKind_music_license() {
        val kind = BundleEntityKinds.require("music-license")
        assertTrue(kind.label.isNotBlank())
        assertTrue(kind.description.isNotBlank())
        val entity = BundleEntity.of("music-license", "entity-1", 1L, JsonValue.Object(emptyMap()))
        assertTrue(entity.hashMatches())
    }

    @Test
    fun cryptoAlgorithm_sha_256() {
        val algorithm = CryptoAlgorithms.requireKnown("sha-256")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("sha-256"))
        }
    }

    @Test
    fun cryptoAlgorithm_sha_512() {
        val algorithm = CryptoAlgorithms.requireKnown("sha-512")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("sha-512"))
        }
    }

    @Test
    fun cryptoAlgorithm_sha_1() {
        val algorithm = CryptoAlgorithms.requireKnown("sha-1")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("sha-1"))
        }
    }

    @Test
    fun cryptoAlgorithm_md5() {
        val algorithm = CryptoAlgorithms.requireKnown("md5")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("md5"))
        }
    }

    @Test
    fun cryptoAlgorithm_hmac_sha256() {
        val algorithm = CryptoAlgorithms.requireKnown("hmac-sha256")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("hmac-sha256"))
        }
    }

    @Test
    fun cryptoAlgorithm_hkdf_sha256() {
        val algorithm = CryptoAlgorithms.requireKnown("hkdf-sha256")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("hkdf-sha256"))
        }
    }

    @Test
    fun cryptoAlgorithm_pbkdf2_sha256() {
        val algorithm = CryptoAlgorithms.requireKnown("pbkdf2-sha256")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("pbkdf2-sha256"))
        }
    }

    @Test
    fun cryptoAlgorithm_argon2id() {
        val algorithm = CryptoAlgorithms.requireKnown("argon2id")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("argon2id"))
        }
    }

    @Test
    fun cryptoAlgorithm_scrypt() {
        val algorithm = CryptoAlgorithms.requireKnown("scrypt")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("scrypt"))
        }
    }

    @Test
    fun cryptoAlgorithm_bcrypt() {
        val algorithm = CryptoAlgorithms.requireKnown("bcrypt")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("bcrypt"))
        }
    }

    @Test
    fun cryptoAlgorithm_aes_256_gcm() {
        val algorithm = CryptoAlgorithms.requireKnown("aes-256-gcm")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("aes-256-gcm"))
        }
    }

    @Test
    fun cryptoAlgorithm_aes_128_gcm() {
        val algorithm = CryptoAlgorithms.requireKnown("aes-128-gcm")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("aes-128-gcm"))
        }
    }

    @Test
    fun cryptoAlgorithm_chacha20_poly1305() {
        val algorithm = CryptoAlgorithms.requireKnown("chacha20-poly1305")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("chacha20-poly1305"))
        }
    }

    @Test
    fun cryptoAlgorithm_xchacha20_poly1305() {
        val algorithm = CryptoAlgorithms.requireKnown("xchacha20-poly1305")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("xchacha20-poly1305"))
        }
    }

    @Test
    fun cryptoAlgorithm_aes_256_ctr_hmac() {
        val algorithm = CryptoAlgorithms.requireKnown("aes-256-ctr-hmac")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("aes-256-ctr-hmac"))
        }
    }

    @Test
    fun cryptoAlgorithm_ed25519() {
        val algorithm = CryptoAlgorithms.requireKnown("ed25519")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("ed25519"))
        }
    }

    @Test
    fun cryptoAlgorithm_ecdsa_p256() {
        val algorithm = CryptoAlgorithms.requireKnown("ecdsa-p256")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("ecdsa-p256"))
        }
    }

    @Test
    fun cryptoAlgorithm_rsa_3072() {
        val algorithm = CryptoAlgorithms.requireKnown("rsa-3072")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("rsa-3072"))
        }
    }

    @Test
    fun cryptoAlgorithm_x25519() {
        val algorithm = CryptoAlgorithms.requireKnown("x25519")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("x25519"))
        }
    }

    @Test
    fun cryptoAlgorithm_ml_kem_768() {
        val algorithm = CryptoAlgorithms.requireKnown("ml-kem-768")
        assertTrue(algorithm.displayName.isNotBlank())
        assertTrue(algorithm.approvedUse.isNotBlank())
        assertTrue(algorithm.avoidWhen.isNotBlank())
        if (algorithm.status == "forbidden") {
            assertFalse(CryptoAlgorithms.approvedForNewData("ml-kem-768"))
        }
    }

    @Test
    fun backupProfile_personal_local() {
        val profile = BackupProfiles.require("personal-local")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_personal_cloud() {
        val profile = BackupProfiles.require("personal-cloud")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_team_shared() {
        val profile = BackupProfiles.require("team-shared")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_studio_production() {
        val profile = BackupProfiles.require("studio-production")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_archive_cold() {
        val profile = BackupProfiles.require("archive-cold")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_pre_migration() {
        val profile = BackupProfiles.require("pre-migration")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_pre_update() {
        val profile = BackupProfiles.require("pre-update")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_mobile_light() {
        val profile = BackupProfiles.require("mobile-light")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_ci_artifacts() {
        val profile = BackupProfiles.require("ci-artifacts")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun backupProfile_legal_hold() {
        val profile = BackupProfiles.require("legal-hold")
        assertTrue(profile.chunkSizeBytes > 0)
        assertTrue(profile.verifyEveryDays > 0)
        assertTrue(profile.retention.minKeep >= 0)
        val chunks = chunkContent(ByteArray(profile.chunkSizeBytes + 1) { 65 }, profile.chunkSizeBytes)
        assertEquals(2, chunks.size)
    }

    @Test
    fun migrationStep_v002_account_plan() {
        val step = PlatformMigrations.steps.first { it.id == "v002-account-plan" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v003_project_owner() {
        val step = PlatformMigrations.steps.first { it.id == "v003-project-owner" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v004_video_visibility() {
        val step = PlatformMigrations.steps.first { it.id == "v004-video-visibility" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v005_preset_pack() {
        val step = PlatformMigrations.steps.first { it.id == "v005-preset-pack" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v006_character_rig_version() {
        val step = PlatformMigrations.steps.first { it.id == "v006-character-rig-version" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v007_render_priority() {
        val step = PlatformMigrations.steps.first { it.id == "v007-render-priority" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v008_account_email_normalized() {
        val step = PlatformMigrations.steps.first { it.id == "v008-account-email-normalized" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v009_project_fps_int() {
        val step = PlatformMigrations.steps.first { it.id == "v009-project-fps-int" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v010_video_scheduled() {
        val step = PlatformMigrations.steps.first { it.id == "v010-video-scheduled" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v011_template_visibility() {
        val step = PlatformMigrations.steps.first { it.id == "v011-template-visibility" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v012_asset_license() {
        val step = PlatformMigrations.steps.first { it.id == "v012-asset-license" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v013_drop_legacy_thumbs() {
        val step = PlatformMigrations.steps.first { it.id == "v013-drop-legacy-thumbs" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v014_backup_profile() {
        val step = PlatformMigrations.steps.first { it.id == "v014-backup-profile" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v015_update_channel() {
        val step = PlatformMigrations.steps.first { it.id == "v015-update-channel" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v016_director_plan() {
        val step = PlatformMigrations.steps.first { it.id == "v016-director-plan" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v017_design_theme() {
        val step = PlatformMigrations.steps.first { it.id == "v017-design-theme" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v018_character_emotion() {
        val step = PlatformMigrations.steps.first { it.id == "v018-character-emotion" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v019_audit_retention() {
        val step = PlatformMigrations.steps.first { it.id == "v019-audit-retention" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun migrationStep_v020_drop_temp_renders() {
        val step = PlatformMigrations.steps.first { it.id == "v020-drop-temp-renders" }
        assertTrue(step.toVersion > step.fromVersion)
        assertEquals(64, step.checksumHex().length)
        assertEquals(step.checksumHex(), step.checksumHex())
        val empty = DataSnapshot(step.fromVersion, emptyList())
        assertEquals(step.toVersion, step.apply(empty).schemaVersion)
        if (step.transforms.any { it.isDestructive() }) {
            assertTrue(step.requiresBackup)
        }
    }

    @Test
    fun designRule_contrast_aa() {
        val rule = DesignRules.find("contrast-aa")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_min_font_12() {
        val rule = DesignRules.find("min-font-12")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_touch_target_48() {
        val rule = DesignRules.find("touch-target-48")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_safe_zones() {
        val rule = DesignRules.find("safe-zones")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_off_canvas() {
        val rule = DesignRules.find("off-canvas")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_text_overlap() {
        val rule = DesignRules.find("text-overlap")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_grid_4dp() {
        val rule = DesignRules.find("grid-4dp")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_caption_length() {
        val rule = DesignRules.find("caption-length")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_radius_discipline() {
        val rule = DesignRules.find("radius-discipline")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_palette_discipline() {
        val rule = DesignRules.find("palette-discipline")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_type_scale_discipline() {
        val rule = DesignRules.find("type-scale-discipline")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_one_primary() {
        val rule = DesignRules.find("one-primary")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_tokens_valid() {
        val rule = DesignRules.find("tokens-valid")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_no_blank_text() {
        val rule = DesignRules.find("no-blank-text")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun designRule_image_aspect() {
        val rule = DesignRules.find("image-aspect")
        assertNotNull(rule)
        assertTrue(rule!!.description.isNotBlank())
        assertTrue(rule.fix.isNotBlank())
        assertTrue(DesignRules.bySeverity(rule.severity).contains(rule))
    }

    @Test
    fun sceneLayout_presenter_left() {
        val layout = SceneLayouts.require("presenter-left")
        assertTrue(layout.regions.isNotEmpty())
        assertTrue(layout.textRegions().isNotEmpty())
        for (region in layout.regions) {
            assertTrue(region.rect.x >= 0.0 && region.rect.right <= 1.001)
            assertTrue(region.rect.y >= 0.0 && region.rect.bottom <= 1.001)
            assertEquals(region, layout.region(region.id))
        }
    }

    @Test
    fun sceneLayout_presenter_center() {
        val layout = SceneLayouts.require("presenter-center")
        assertTrue(layout.regions.isNotEmpty())
        assertTrue(layout.textRegions().isNotEmpty())
        for (region in layout.regions) {
            assertTrue(region.rect.x >= 0.0 && region.rect.right <= 1.001)
            assertTrue(region.rect.y >= 0.0 && region.rect.bottom <= 1.001)
            assertEquals(region, layout.region(region.id))
        }
    }

    @Test
    fun sceneLayout_content_full() {
        val layout = SceneLayouts.require("content-full")
        assertTrue(layout.regions.isNotEmpty())
        assertTrue(layout.textRegions().isNotEmpty())
        for (region in layout.regions) {
            assertTrue(region.rect.x >= 0.0 && region.rect.right <= 1.001)
            assertTrue(region.rect.y >= 0.0 && region.rect.bottom <= 1.001)
            assertEquals(region, layout.region(region.id))
        }
    }

    @Test
    fun sceneLayout_split_compare() {
        val layout = SceneLayouts.require("split-compare")
        assertTrue(layout.regions.isNotEmpty())
        assertTrue(layout.textRegions().isNotEmpty())
        for (region in layout.regions) {
            assertTrue(region.rect.x >= 0.0 && region.rect.right <= 1.001)
            assertTrue(region.rect.y >= 0.0 && region.rect.bottom <= 1.001)
            assertEquals(region, layout.region(region.id))
        }
    }

    @Test
    fun sceneLayout_list_stack() {
        val layout = SceneLayouts.require("list-stack")
        assertTrue(layout.regions.isNotEmpty())
        assertTrue(layout.textRegions().isNotEmpty())
        for (region in layout.regions) {
            assertTrue(region.rect.x >= 0.0 && region.rect.right <= 1.001)
            assertTrue(region.rect.y >= 0.0 && region.rect.bottom <= 1.001)
            assertEquals(region, layout.region(region.id))
        }
    }

    @Test
    fun sceneLayout_quote_focus() {
        val layout = SceneLayouts.require("quote-focus")
        assertTrue(layout.regions.isNotEmpty())
        assertTrue(layout.textRegions().isNotEmpty())
        for (region in layout.regions) {
            assertTrue(region.rect.x >= 0.0 && region.rect.right <= 1.001)
            assertTrue(region.rect.y >= 0.0 && region.rect.bottom <= 1.001)
            assertEquals(region, layout.region(region.id))
        }
    }

    @Test
    fun bone_hips() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("hips")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("hips").isNotEmpty())
        assertTrue(skeleton.reachTo("hips") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_spine() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("spine")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("spine").isNotEmpty())
        assertTrue(skeleton.reachTo("spine") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_chest() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("chest")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("chest").isNotEmpty())
        assertTrue(skeleton.reachTo("chest") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_neck() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("neck")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("neck").isNotEmpty())
        assertTrue(skeleton.reachTo("neck") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_head() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("head")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("head").isNotEmpty())
        assertTrue(skeleton.reachTo("head") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_shoulder_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("shoulder-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("shoulder-left").isNotEmpty())
        assertTrue(skeleton.reachTo("shoulder-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_upper_arm_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("upper-arm-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("upper-arm-left").isNotEmpty())
        assertTrue(skeleton.reachTo("upper-arm-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_forearm_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("forearm-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("forearm-left").isNotEmpty())
        assertTrue(skeleton.reachTo("forearm-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_hand_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("hand-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("hand-left").isNotEmpty())
        assertTrue(skeleton.reachTo("hand-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_shoulder_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("shoulder-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("shoulder-right").isNotEmpty())
        assertTrue(skeleton.reachTo("shoulder-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_upper_arm_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("upper-arm-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("upper-arm-right").isNotEmpty())
        assertTrue(skeleton.reachTo("upper-arm-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_forearm_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("forearm-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("forearm-right").isNotEmpty())
        assertTrue(skeleton.reachTo("forearm-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_hand_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("hand-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("hand-right").isNotEmpty())
        assertTrue(skeleton.reachTo("hand-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_thigh_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("thigh-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("thigh-left").isNotEmpty())
        assertTrue(skeleton.reachTo("thigh-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_shin_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("shin-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("shin-left").isNotEmpty())
        assertTrue(skeleton.reachTo("shin-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_foot_left() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("foot-left")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("foot-left").isNotEmpty())
        assertTrue(skeleton.reachTo("foot-left") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_thigh_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("thigh-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("thigh-right").isNotEmpty())
        assertTrue(skeleton.reachTo("thigh-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_shin_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("shin-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("shin-right").isNotEmpty())
        assertTrue(skeleton.reachTo("shin-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun bone_foot_right() {
        val skeleton = HumanoidRig.skeleton()
        val bone = skeleton.bone("foot-right")
        assertTrue(bone.length > 0)
        assertTrue(skeleton.chainTo("foot-right").isNotEmpty())
        assertTrue(skeleton.reachTo("foot-right") >= bone.length)
        val clamped = bone.clampAngle(bone.restAngleDegrees + 1000.0)
        assertTrue(angleDeltaDegrees(bone.restAngleDegrees, clamped) in (bone.minOffsetDegrees - 1e-9)..(bone.maxOffsetDegrees + 1e-9))
    }

    @Test
    fun designToken_color_brand_primary() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.brand.primary")
        assertNotNull(token)
        val resolved = tokens.resolve("color.brand.primary")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.brand.primary").isNotBlank())
    }

    @Test
    fun designToken_color_brand_secondary() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.brand.secondary")
        assertNotNull(token)
        val resolved = tokens.resolve("color.brand.secondary")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.brand.secondary").isNotBlank())
    }

    @Test
    fun designToken_color_surface_background() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.surface.background")
        assertNotNull(token)
        val resolved = tokens.resolve("color.surface.background")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.surface.background").isNotBlank())
    }

    @Test
    fun designToken_color_surface_card() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.surface.card")
        assertNotNull(token)
        val resolved = tokens.resolve("color.surface.card")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.surface.card").isNotBlank())
    }

    @Test
    fun designToken_color_text_primary() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.text.primary")
        assertNotNull(token)
        val resolved = tokens.resolve("color.text.primary")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.text.primary").isNotBlank())
    }

    @Test
    fun designToken_color_text_secondary() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.text.secondary")
        assertNotNull(token)
        val resolved = tokens.resolve("color.text.secondary")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.text.secondary").isNotBlank())
    }

    @Test
    fun designToken_color_semantic_success() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.semantic.success")
        assertNotNull(token)
        val resolved = tokens.resolve("color.semantic.success")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.semantic.success").isNotBlank())
    }

    @Test
    fun designToken_color_semantic_warning() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.semantic.warning")
        assertNotNull(token)
        val resolved = tokens.resolve("color.semantic.warning")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.semantic.warning").isNotBlank())
    }

    @Test
    fun designToken_color_semantic_error() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.semantic.error")
        assertNotNull(token)
        val resolved = tokens.resolve("color.semantic.error")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.semantic.error").isNotBlank())
    }

    @Test
    fun designToken_color_action_primary() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.action.primary")
        assertNotNull(token)
        val resolved = tokens.resolve("color.action.primary")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.action.primary").isNotBlank())
    }

    @Test
    fun designToken_color_action_on_primary() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("color.action.on-primary")
        assertNotNull(token)
        val resolved = tokens.resolve("color.action.on-primary")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("color.action.on-primary").isNotBlank())
    }

    @Test
    fun designToken_spacing_xs() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("spacing.xs")
        assertNotNull(token)
        val resolved = tokens.resolve("spacing.xs")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("spacing.xs").isNotBlank())
    }

    @Test
    fun designToken_spacing_sm() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("spacing.sm")
        assertNotNull(token)
        val resolved = tokens.resolve("spacing.sm")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("spacing.sm").isNotBlank())
    }

    @Test
    fun designToken_spacing_md() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("spacing.md")
        assertNotNull(token)
        val resolved = tokens.resolve("spacing.md")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("spacing.md").isNotBlank())
    }

    @Test
    fun designToken_spacing_lg() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("spacing.lg")
        assertNotNull(token)
        val resolved = tokens.resolve("spacing.lg")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("spacing.lg").isNotBlank())
    }

    @Test
    fun designToken_spacing_xl() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("spacing.xl")
        assertNotNull(token)
        val resolved = tokens.resolve("spacing.xl")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("spacing.xl").isNotBlank())
    }

    @Test
    fun designToken_radius_sm() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("radius.sm")
        assertNotNull(token)
        val resolved = tokens.resolve("radius.sm")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("radius.sm").isNotBlank())
    }

    @Test
    fun designToken_radius_md() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("radius.md")
        assertNotNull(token)
        val resolved = tokens.resolve("radius.md")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("radius.md").isNotBlank())
    }

    @Test
    fun designToken_radius_lg() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("radius.lg")
        assertNotNull(token)
        val resolved = tokens.resolve("radius.lg")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("radius.lg").isNotBlank())
    }

    @Test
    fun designToken_font_size_caption() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("font.size.caption")
        assertNotNull(token)
        val resolved = tokens.resolve("font.size.caption")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("font.size.caption").isNotBlank())
    }

    @Test
    fun designToken_font_size_body() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("font.size.body")
        assertNotNull(token)
        val resolved = tokens.resolve("font.size.body")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("font.size.body").isNotBlank())
    }

    @Test
    fun designToken_font_size_title() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("font.size.title")
        assertNotNull(token)
        val resolved = tokens.resolve("font.size.title")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("font.size.title").isNotBlank())
    }

    @Test
    fun designToken_font_size_display() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("font.size.display")
        assertNotNull(token)
        val resolved = tokens.resolve("font.size.display")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("font.size.display").isNotBlank())
    }

    @Test
    fun designToken_font_weight_regular() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("font.weight.regular")
        assertNotNull(token)
        val resolved = tokens.resolve("font.weight.regular")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("font.weight.regular").isNotBlank())
    }

    @Test
    fun designToken_font_weight_bold() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("font.weight.bold")
        assertNotNull(token)
        val resolved = tokens.resolve("font.weight.bold")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("font.weight.bold").isNotBlank())
    }

    @Test
    fun designToken_motion_duration_fast() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("motion.duration.fast")
        assertNotNull(token)
        val resolved = tokens.resolve("motion.duration.fast")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("motion.duration.fast").isNotBlank())
    }

    @Test
    fun designToken_motion_duration_normal() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("motion.duration.normal")
        assertNotNull(token)
        val resolved = tokens.resolve("motion.duration.normal")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("motion.duration.normal").isNotBlank())
    }

    @Test
    fun designToken_motion_duration_slow() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("motion.duration.slow")
        assertNotNull(token)
        val resolved = tokens.resolve("motion.duration.slow")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("motion.duration.slow").isNotBlank())
    }

    @Test
    fun designToken_opacity_disabled() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("opacity.disabled")
        assertNotNull(token)
        val resolved = tokens.resolve("opacity.disabled")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("opacity.disabled").isNotBlank())
    }

    @Test
    fun designToken_opacity_scrim() {
        val tokens = DefaultDesignTokens.tokenSet()
        val token = tokens.find("opacity.scrim")
        assertNotNull(token)
        val resolved = tokens.resolve("opacity.scrim")
        assertTrue(resolved.isNotBlank())
        val light = DefaultDesignTokens.lightTokenSet()
        assertTrue(light.resolve("opacity.scrim").isNotBlank())
    }
}
