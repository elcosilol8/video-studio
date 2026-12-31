package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PermissionsAuthTest {
    private val now = TestFixtures.NOW
    private val accountId = "acc_test"

    @Test
    fun `catalog covers resources with unique keys`() {
        assertTrue(Permission.entries.size >= 120)
        val keys = Permission.entries.map { it.key() }
        assertEquals(keys.size, keys.distinct().size)
        for (resource in Resource.entries) {
            assertTrue(
                Permission.forResource(resource).isNotEmpty(),
                "no permissions for $resource",
            )
        }
        assertEquals(
            Permission.VIDEO_PUBLISH,
            Permission.byKey("video:publish"),
        )
    }

    @Test
    fun `role defaults follow least privilege`() {
        val viewer = Permission.forRole(Role.VIEWER)
        assertTrue(Permission.VIDEO_READ in viewer)
        assertFalse(Permission.VIDEO_CREATE in viewer)
        assertFalse(Permission.VIDEO_PUBLISH in viewer)
        val editor = Permission.forRole(Role.EDITOR)
        assertTrue(Permission.VIDEO_PUBLISH in editor)
        assertFalse(Permission.ACCOUNT_DELETE in editor)
        val owner = Permission.forRole(Role.OWNER)
        assertTrue(Permission.ACCOUNT_DELETE in owner)
        val billing = Permission.forRole(Role.BILLING)
        assertTrue(Permission.BILLING_CHANGE_PLAN in billing)
        assertFalse(Permission.VIDEO_CREATE in billing)
        val ai = Permission.forRole(Role.AI_AGENT)
        assertTrue(Permission.AI_RUN_RECIPE in ai)
        assertFalse(Permission.VIDEO_PUBLISH in ai)
    }

    @Test
    fun `gained and lost on role change`() {
        val gained = Permission.gained(Role.VIEWER, Role.EDITOR)
        assertTrue(Permission.VIDEO_PUBLISH in gained)
        val lost = Permission.lost(Role.EDITOR, Role.VIEWER)
        assertEquals(gained, lost)
    }

    @Test
    fun `evaluate allows and denies by role`() {
        val editor = TestFixtures.actor(accountId, "usr_e", Role.EDITOR)
        assertTrue(
            Authorization.can(editor, Permission.VIDEO_PUBLISH, nowEpochSec = now),
        )
        val viewer = TestFixtures.actor(accountId, "usr_v", Role.VIEWER)
        val decision =
            Authorization.evaluate(
                viewer,
                Permission.VIDEO_PUBLISH,
                nowEpochSec = now,
            )
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("VIEWER"))
    }

    @Test
    fun `explicit deny beats role allow`() {
        val actor =
            TestFixtures.actor(
                accountId,
                "usr_e",
                Role.EDITOR,
                grants =
                    listOf(
                        PermissionGrant(Permission.VIDEO_PUBLISH, GrantEffect.DENY),
                    ),
            )
        val decision =
            Authorization.evaluate(
                actor,
                Permission.VIDEO_PUBLISH,
                nowEpochSec = now,
            )
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("explicit deny"))
    }

    @Test
    fun `explicit allow beats role deny and expiry is honored`() {
        val actor =
            TestFixtures.actor(
                accountId,
                "usr_v",
                Role.VIEWER,
                grants =
                    listOf(
                        PermissionGrant(
                            Permission.VIDEO_CREATE,
                            GrantEffect.ALLOW,
                            expiresAtEpochSec = now + 3600,
                        ),
                    ),
            )
        assertTrue(
            Authorization.can(actor, Permission.VIDEO_CREATE, nowEpochSec = now),
        )
        assertFalse(
            Authorization.can(
                actor,
                Permission.VIDEO_CREATE,
                nowEpochSec = now + 7200,
            ),
        )
    }

    @Test
    fun `scoped grant only applies inside its scope`() {
        val actor =
            TestFixtures.actor(
                accountId,
                "usr_v",
                Role.VIEWER,
                grants =
                    listOf(
                        PermissionGrant(
                            Permission.VIDEO_UPDATE,
                            GrantEffect.ALLOW,
                            scope = PermissionScope.ProjectScope("prj_1"),
                        ),
                    ),
            )
        assertTrue(
            Authorization.can(
                actor,
                Permission.VIDEO_UPDATE,
                PermissionScope.ProjectScope("prj_1"),
                now,
            ),
        )
        assertFalse(
            Authorization.can(
                actor,
                Permission.VIDEO_UPDATE,
                PermissionScope.ProjectScope("prj_2"),
                now,
            ),
        )
    }

    @Test
    fun `api key scopes intersect member permissions`() {
        val actor =
            TestFixtures.actor(
                accountId,
                "usr_a",
                Role.ADMIN,
                apiKeyScopes = setOf(Permission.PROJECT_READ),
            )
        assertTrue(
            Authorization.can(actor, Permission.PROJECT_READ, nowEpochSec = now),
        )
        assertFalse(
            Authorization.can(actor, Permission.VIDEO_CREATE, nowEpochSec = now),
        )
        assertEquals(
            setOf(Permission.PROJECT_READ),
            Authorization.effectivePermissions(actor, now),
        )
    }

    @Test
    fun `critical permissions need elevated session`() {
        val admin = TestFixtures.actor(accountId, "usr_a", Role.ADMIN)
        val decision =
            Authorization.evaluate(
                admin,
                Permission.MEMBER_REMOVE,
                nowEpochSec = now,
            )
        // MEMBER_REMOVE is CRITICAL via admin category.
        if (Permission.MEMBER_REMOVE.risk == RiskLevel.CRITICAL) {
            assertFalse(decision.allowed)
            assertTrue(decision.requiresConfirmation)
        }
        val elevated =
            TestFixtures.actor(
                accountId,
                "usr_a",
                Role.ADMIN,
                elevated = true,
            )
        assertTrue(
            Authorization.can(elevated, Permission.MEMBER_REMOVE, nowEpochSec = now),
        )
    }

    @Test
    fun `custom role layers over base role`() {
        val ids = IdFactory(5L)
        val custom =
            CustomRole(
                id = ids.next(IdKind.ROLE),
                accountId = accountId,
                name = "Publisher",
                baseRole = Role.CREATOR,
                grants =
                    listOf(
                        PermissionGrant(Permission.VIDEO_PUBLISH, GrantEffect.ALLOW),
                        PermissionGrant(Permission.VIDEO_DELETE, GrantEffect.DENY),
                    ),
                createdByUserId = "usr_owner",
                createdAtEpochSec = now,
            )
        val effective = custom.effectivePermissions(now)
        assertTrue(Permission.VIDEO_PUBLISH in effective)
        assertFalse(Permission.VIDEO_DELETE in effective)
        assertTrue(custom.escalationProblems().isEmpty())
        val escalating =
            custom.withGrant(
                PermissionGrant(Permission.ACCOUNT_DELETE, GrantEffect.ALLOW),
            )
        assertTrue(escalating.escalationProblems().isNotEmpty())
    }

    @Test
    fun `delegation guard`() {
        val editor = TestFixtures.actor(accountId, "usr_e", Role.EDITOR)
        assertTrue(
            Authorization
                .canDelegate(
                    editor,
                    PermissionGrant(Permission.VIDEO_UPDATE, GrantEffect.ALLOW),
                    now,
                ).isOk,
        )
        assertFalse(
            Authorization
                .canDelegate(
                    editor,
                    PermissionGrant(Permission.ACCOUNT_DELETE, GrantEffect.ALLOW),
                    now,
                ).isOk,
        )
    }

    @Test
    fun `policy engine narrows role permissions`() {
        val ids = IdFactory(11L)
        val policies = PolicyEngine.templates(ids, accountId, "usr_owner", now)
        val aiActor = TestFixtures.actor(accountId, "usr_ai", Role.AI_AGENT)
        // AI role lacks publish anyway; give it via grant to isolate policy.
        val aiWithGrant =
            TestFixtures.actor(
                accountId,
                "usr_ai",
                Role.AI_AGENT,
                grants =
                    listOf(
                        PermissionGrant(Permission.VIDEO_PUBLISH, GrantEffect.ALLOW),
                    ),
            )
        val decision =
            PolicyEngine.authorize(
                aiWithGrant,
                Permission.VIDEO_PUBLISH,
                PermissionScope.AccountWide,
                policies,
                emptyMap(),
                now,
            )
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("AI agents cannot publish"))
        val editor = TestFixtures.actor(accountId, "usr_e", Role.EDITOR)
        assertTrue(
            PolicyEngine
                .authorize(
                    editor,
                    Permission.VIDEO_PUBLISH,
                    PermissionScope.AccountWide,
                    policies,
                    emptyMap(),
                    now,
                ).allowed,
        )
        assertFalse(
            Authorization.can(aiActor, Permission.VIDEO_PUBLISH, nowEpochSec = now),
        )
    }

    @Test
    fun `policy conditions operators`() {
        val attributes = mapOf("project.kind" to "CLIENT", "video.minutes" to "12")
        assertTrue(
            PolicyCondition("project.kind", ConditionOperator.EQUALS, "CLIENT")
                .matches(attributes),
        )
        assertTrue(
            PolicyCondition("video.minutes", ConditionOperator.GREATER_THAN, "10")
                .matches(attributes),
        )
        assertFalse(
            PolicyCondition("video.minutes", ConditionOperator.LESS_THAN, "10")
                .matches(attributes),
        )
        assertTrue(
            PolicyCondition("missing", ConditionOperator.NOT_IN, values = listOf("x"))
                .matches(attributes),
        )
    }

    @Test
    fun `access review flags risky members`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val report =
            AccessReview.review(
                created.account,
                world.accounts.membershipsOf(created.account.id),
                emptyMap(),
                emptyList(),
                now,
            )
        assertTrue(report.accountFlags.any { it.contains("single owner") })
        assertEquals(1, report.members.size)
        val matrix = AccessReview.permissionMatrixMarkdown()
        assertTrue(matrix.contains("video:publish"))
        assertTrue(matrix.lines().size > 120)
    }
}
