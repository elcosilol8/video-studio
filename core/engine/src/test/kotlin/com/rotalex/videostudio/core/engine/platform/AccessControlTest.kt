package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AccessControlTest {
    private val engine = FactoryPolicy.engine()
    private val now = 1_700_000_000_000L

    private fun principal(
        roles: Set<String>,
        kind: PrincipalKind = PrincipalKind.USER,
        account: String = "acc-1",
        stepUpAt: Long? = null,
        denies: Set<String> = emptySet(),
    ) = Principal("user-1", kind, account, roles, directDenies = denies, stepUpVerifiedAtMs = stepUpAt)

    private fun resource(
        owner: String = "acc-1",
        attributes: Map<String, String> = emptyMap(),
    ) = ResourceRef("project", "proj-1", owner, attributes)

    @Test
    fun viewerCanViewNotEdit() {
        val viewer = principal(setOf("viewer"))
        assertTrue(engine.isAllowed(viewer, "project.view", resource(), now))
        assertFalse(engine.isAllowed(viewer, "project.edit", resource(), now))
    }

    @Test
    fun editorInheritsViewer() {
        val editor = principal(setOf("editor"))
        assertTrue(engine.isAllowed(editor, "project.view", resource(), now))
        assertTrue(engine.isAllowed(editor, "project.edit", resource(), now))
        assertTrue(engine.isAllowed(editor, "project.render", resource(), now))
        assertFalse(engine.isAllowed(editor, "video.publish", resource(), now))
    }

    @Test
    fun publisherCanPublish() {
        val publisher = principal(setOf("publisher"))
        assertTrue(engine.isAllowed(publisher, "video.publish", resource(), now))
    }

    @Test
    fun crossAccountDeniedByDefault() {
        val editor = principal(setOf("editor"))
        val decision = engine.authorize(editor, "project.view", resource(owner = "acc-2"), now)
        assertFalse(decision.allowed)
        assertTrue(decision.explain().contains("cross-account"))
    }

    @Test
    fun publicTemplateCrossAccountAllowed() {
        val viewer = principal(setOf("viewer"))
        val publicTemplate = ResourceRef("template", "tpl-1", "acc-2", mapOf("visibility" to "public"))
        assertTrue(engine.isAllowed(viewer, "template.view", publicTemplate, now))
        val privateTemplate = ResourceRef("template", "tpl-2", "acc-2", mapOf("visibility" to "private"))
        assertFalse(engine.isAllowed(viewer, "template.view", privateTemplate, now))
    }

    @Test
    fun aiAgentGuardRules() {
        val agent = principal(setOf("ai-agent"), kind = PrincipalKind.AI_AGENT)
        assertTrue(engine.isAllowed(agent, "project.edit", resource(), now))
        assertFalse(engine.isAllowed(agent, "video.publish", resource(), now))
        assertFalse(engine.isAllowed(agent, "project.delete", resource(), now))
        assertFalse(engine.isAllowed(agent, "security.manage-keys", resource(), now))
        assertFalse(engine.isAllowed(agent, "backup.restore", resource(), now))
    }

    @Test
    fun anonymousDeniedEverything() {
        val anon = principal(setOf("owner"), kind = PrincipalKind.ANONYMOUS)
        assertFalse(engine.isAllowed(anon, "project.view", resource(), now))
    }

    @Test
    fun directDenyWinsOverRole() {
        val editor = principal(setOf("editor"), denies = setOf("project.edit"))
        assertFalse(engine.isAllowed(editor, "project.edit", resource(), now))
        assertTrue(engine.isAllowed(editor, "project.view", resource(), now))
    }

    @Test
    fun criticalNeedsStepUp() {
        val owner = principal(setOf("owner"))
        val denied = engine.authorize(owner, "account.delete", resource(), now)
        assertFalse(denied.allowed)
        assertTrue(denied.requiresStepUp)
        val stepped = principal(setOf("owner"), stepUpAt = now - 60_000)
        assertTrue(engine.isAllowed(stepped, "account.delete", resource(), now))
        val stale = principal(setOf("owner"), stepUpAt = now - 10 * 60_000)
        assertFalse(engine.isAllowed(stale, "account.delete", resource(), now))
    }

    @Test
    fun unknownPermissionDeniedAndAudited() {
        val owner = principal(setOf("owner"), stepUpAt = now)
        val decision = engine.authorize(owner, "project.fly", resource(), now)
        assertFalse(decision.allowed)
        assertTrue(decision.audited)
    }

    @Test
    fun catalogShape() {
        assertTrue(FactoryPermissions.all.size >= 90)
        assertEquals(
            FactoryPermissions.all.size,
            FactoryPermissions.all
                .map { it.id }
                .toSet()
                .size,
        )
        assertTrue(FactoryPermissions.atLeastRisk(PermissionRisk.CRITICAL).all { it.requiresStepUp })
        assertTrue(FactoryPermissions.atLeastRisk(PermissionRisk.HIGH).all { it.audited })
    }

    @Test
    fun roleCycleRejected() {
        val permissions = listOf(Permission("x.view", "x", "view", PermissionRisk.LOW, "view", false, false))
        val roles =
            listOf(
                Role("role-a", "A", setOf("x.view"), inherits = "role-b"),
                Role("role-b", "B", setOf("x.view"), inherits = "role-a"),
            )
        assertThrows(PlatformException::class.java) { PolicyEngine(permissions, roles, emptyList()) }
    }

    @Test
    fun conditionsCompose() {
        val condition =
            AllConditions(
                listOf(
                    SameAccountCondition,
                    PrincipalKindIn(setOf(PrincipalKind.USER)),
                    NotCondition(ResourceAttributeEquals("locked", "true")),
                ),
            )
        val user = principal(setOf("editor"))
        assertTrue(condition.evaluate(user, resource(), now))
        assertFalse(condition.evaluate(user, resource(attributes = mapOf("locked" to "true")), now))
        assertFalse(condition.evaluate(user, resource(owner = "acc-2"), now))
    }

    @Test
    fun quotaStatus() {
        val quota = QuotaStatus("renders", used = 80, limit = 100)
        assertEquals(20, quota.remaining)
        assertFalse(quota.exceeded)
        assertTrue(quota.wouldExceed(21))
        assertFalse(quota.wouldExceed(20))
        assertTrue(quota.warnAt(0.75))
        assertEquals(0.8, quota.fractionUsed, 1e-9)
    }

    @Test
    fun filterAllowed() {
        val viewer = principal(setOf("viewer"))
        val allowed =
            engine.filterAllowed(
                viewer,
                listOf("project.view", "project.edit", "video.view"),
                resource(),
                now,
            )
        assertEquals(listOf("project.view", "video.view"), allowed)
    }
}
