package com.rotalex.videostudio.core.engine.mcp2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExecutorTest {
    private val now = 1_700_000_000_000L

    private class Fixture(
        val executor: OperationExecutor,
        val seed: DemoSeed,
        val agent: Grant,
        val human: Grant,
    )

    private fun fixture(role: Role = Role.PUBLISHER): Fixture {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val agent =
            Grant.forRole(
                "grant_agent",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                role,
                issuedAtMs = now - 1_000,
            )
        val human =
            Grant.forRole(
                "grant_human",
                seed.accountId,
                "human_1",
                PrincipalKind.HUMAN,
                Role.OWNER,
                issuedAtMs = now - 1_000,
            )
        return Fixture(executor, seed, agent, human)
    }

    private fun call(
        f: Fixture,
        tool: String,
        args: JsonObject = JsonObject.EMPTY,
        grant: Grant = f.agent,
        dryRun: Boolean = false,
        planToken: String? = null,
        approvalId: String? = null,
        idempotencyKey: String? = null,
        atMs: Long = now,
    ): Outcome<CallResult> =
        f.executor.call(
            CallRequest(tool, args, grant, atMs, dryRun, planToken, approvalId, idempotencyKey),
        )

    /** Dry-run then apply with the plan token; returns the apply outcome. */
    private fun plannedCall(
        f: Fixture,
        tool: String,
        args: JsonObject,
        grant: Grant = f.agent,
        approvalId: String? = null,
        atMs: Long = now,
    ): Outcome<CallResult> {
        val plan = call(f, tool, args, grant, dryRun = true, atMs = atMs)
        if (!plan.isOk) return plan
        val token = plan.valueOrNull()!!.plan!!.token
        return call(f, tool, args, grant, planToken = token, approvalId = approvalId, atMs = atMs)
    }

    @Test
    fun `unknown tool suggests close matches`() {
        val f = fixture()
        val outcome = call(f, "videos.creat", jObj("projectId" to jStr(f.seed.projectId)))
        assertFalse(outcome.isOk)
        val failure = outcome.failureOrNull()!!
        assertEquals("unknown_tool", failure.code)
        assertTrue(failure.details.stringList("suggestions")!!.contains("videos.create"))
    }

    @Test
    fun `validation failure lists fields and does not execute`() {
        val f = fixture()
        val before = f.executor.state.count(Collection.VIDEOS, f.seed.accountId)
        val outcome = call(f, "videos.create", jObj("projectId" to jStr(f.seed.projectId)))
        assertEquals("validation_failed", outcome.failureOrNull()!!.code)
        assertEquals(before, f.executor.state.count(Collection.VIDEOS, f.seed.accountId))
        assertTrue(
            f.executor.audit
                .all()
                .any { it.outcome == AuditOutcome.DENIED },
        )
    }

    @Test
    fun `agent writes require dry run plan`() {
        val f = fixture()
        val args = jObj("projectId" to jStr(f.seed.projectId), "title" to jStr("Nuevo"))
        val direct = call(f, "videos.create", args)
        assertEquals("dry_run_required", direct.failureOrNull()!!.code)
        val applied = plannedCall(f, "videos.create", args)
        assertTrue(applied.isOk, applied.failureOrNull()?.message ?: "")
        assertEquals("Nuevo", applied.valueOrNull()!!.payload.string("title"))
    }

    @Test
    fun `plan token is bound to arguments and state`() {
        val f = fixture()
        val args = jObj("projectId" to jStr(f.seed.projectId), "title" to jStr("A"))
        val plan = call(f, "videos.create", args, dryRun = true).getOrThrow()
        val token = plan.plan!!.token
        val mismatched =
            call(
                f,
                "videos.create",
                jObj("projectId" to jStr(f.seed.projectId), "title" to jStr("B")),
                planToken = token,
            )
        assertEquals("plan_token_mismatch", mismatched.failureOrNull()!!.code)

        // Mutate state, then the original token is stale.
        val plan2 = call(f, "videos.create", args, dryRun = true).getOrThrow()
        plannedCall(
            f,
            "projects.create",
            jObj("name" to jStr("Otro"), "slug" to jStr("otro")),
        ).getOrThrow()
        val stale = call(f, "videos.create", args, planToken = plan2.plan!!.token)
        assertEquals("plan_state_stale", stale.failureOrNull()!!.code)
    }

    @Test
    fun `full creator flow create scenes validate render publish`() {
        val f = fixture()
        val video =
            plannedCall(
                f,
                "videos.create",
                jObj("projectId" to jStr(f.seed.projectId), "title" to jStr("Flujo completo")),
            ).getOrThrow().payload
        val videoId = video.string("id")!!
        val scenes =
            listOf(
                Triple("Hook", 0L, 5_000L),
                Triple("Problema", 5_000L, 20_000L),
                Triple("Micro-acción", 20_000L, 45_000L),
            )
        for ((name, start, end) in scenes) {
            plannedCall(
                f,
                "scenes.add",
                jObj(
                    "projectId" to jStr(f.seed.projectId),
                    "videoId" to jStr(videoId),
                    "name" to jStr(name),
                    "kind" to jStr("kinetic"),
                    "startMs" to jNum(start),
                    "endMs" to jNum(end),
                ),
            ).getOrThrow()
        }
        plannedCall(
            f,
            "videos.set_script",
            jObj(
                "projectId" to jStr(f.seed.projectId),
                "videoId" to jStr(videoId),
                "script" to jStr("Si tarda menos de dos minutos hacelo ahora mismo"),
            ),
        ).getOrThrow()
        val validation =
            call(
                f,
                "videos.validate",
                jObj("projectId" to jStr(f.seed.projectId), "videoId" to jStr(videoId)),
            ).getOrThrow().payload
        assertTrue(validation.bool("valid")!!, validation.canonical())

        val render =
            plannedCall(
                f,
                "renders.enqueue",
                jObj("projectId" to jStr(f.seed.projectId), "videoId" to jStr(videoId)),
            ).getOrThrow().payload
        val renderId = render.string("id")!!

        // Publish before the render finishes must fail with a precondition.
        val earlyPublish =
            plannedCall(
                f,
                "publish.schedule",
                jObj(
                    "projectId" to jStr(f.seed.projectId),
                    "videoId" to jStr(videoId),
                    "channelId" to jStr(f.seed.channelId),
                    "publishAtMs" to jNum(now + 86_400_000),
                ),
                atMs = now + 1_000,
            )
        assertFalse(earlyPublish.isOk)

        val finished =
            call(
                f,
                "renders.get",
                jObj("renderId" to jStr(renderId)),
                atMs = now + FactoryHandlers.RENDER_SIMULATION_MS + 1,
            ).getOrThrow().payload
        assertEquals("succeeded", finished.string("status"))

        // Scheduling needs approval for the agent grant.
        val scheduleArgs =
            jObj(
                "projectId" to jStr(f.seed.projectId),
                "videoId" to jStr(videoId),
                "channelId" to jStr(f.seed.channelId),
                "publishAtMs" to jNum(now + 86_400_000),
                "caption" to jStr("La regla de los dos minutos"),
            )
        val gated =
            plannedCall(
                f,
                "publish.schedule",
                scheduleArgs,
                atMs = now + FactoryHandlers.RENDER_SIMULATION_MS + 2,
            )
        assertEquals("approval_required", gated.failureOrNull()!!.code)
        val approvalId = gated.failureOrNull()!!.details.string("approvalId")!!
        f.executor.approvals
            .decide(f.seed.accountId, approvalId, "human_1", true, "dale", now)
            .getOrThrow()
        val scheduled =
            plannedCall(
                f,
                "publish.schedule",
                scheduleArgs,
                approvalId = approvalId,
                atMs = now + FactoryHandlers.RENDER_SIMULATION_MS + 3,
            )
        assertTrue(scheduled.isOk, scheduled.failureOrNull()?.message ?: "")
        assertEquals("scheduled", scheduled.valueOrNull()!!.payload.string("status"))
        assertTrue(
            f.executor.audit
                .verify()
                .valid,
        )
    }

    @Test
    fun `approval cannot be replayed for different arguments`() {
        val f = fixture()
        val args = jObj("projectId" to jStr(f.seed.projectId), "videoId" to jStr(f.seed.videoId))
        val gated = plannedCall(f, "videos.delete", args)
        val approvalId = gated.failureOrNull()!!.details.string("approvalId")!!
        f.executor.approvals
            .decide(f.seed.accountId, approvalId, "human_1", true, "", now)
            .getOrThrow()
        // Different video id with the same approval must be refused.
        val other =
            plannedCall(
                f,
                "videos.create",
                jObj("projectId" to jStr(f.seed.projectId), "title" to jStr("Otro")),
            ).getOrThrow().payload
        val replay =
            plannedCall(
                f,
                "videos.delete",
                jObj("projectId" to jStr(f.seed.projectId), "videoId" to jStr(other.string("id")!!)),
                approvalId = approvalId,
            )
        assertEquals("approval_mismatch", replay.failureOrNull()!!.code)
    }

    @Test
    fun `idempotent retry replays instead of duplicating`() {
        val f = fixture()
        val args = jObj("projectId" to jStr(f.seed.projectId), "title" to jStr("Una vez"))
        val plan = call(f, "videos.create", args, dryRun = true).getOrThrow()
        val first =
            call(
                f,
                "videos.create",
                args,
                planToken = plan.plan!!.token,
                idempotencyKey = "create-once-001",
            ).getOrThrow()
        val before = f.executor.state.count(Collection.VIDEOS, f.seed.accountId)
        val second =
            call(
                f,
                "videos.create",
                args,
                idempotencyKey = "create-once-001",
            ).getOrThrow()
        assertTrue(second.replayed)
        assertEquals(first.payload.string("id"), second.payload.string("id"))
        assertEquals(before, f.executor.state.count(Collection.VIDEOS, f.seed.accountId))
    }

    @Test
    fun `cross account access is invisible`() {
        val f = fixture()
        val otherGrant =
            Grant.forRole(
                "grant_other",
                "acc_other",
                "agent_9",
                PrincipalKind.AI_AGENT,
                Role.OWNER,
                issuedAtMs = now - 1_000,
            )
        val outcome =
            call(
                f,
                "projects.get",
                jObj("projectId" to jStr(f.seed.projectId)),
                grant = otherGrant,
            )
        assertEquals("not_found", outcome.failureOrNull()!!.code)
    }

    @Test
    fun `optimistic concurrency conflict is explicit`() {
        val f = fixture()
        val project =
            call(
                f,
                "projects.get",
                jObj("projectId" to jStr(f.seed.projectId)),
            ).getOrThrow().payload
        val version = project.long("version")!!
        plannedCall(
            f,
            "projects.update",
            jObj(
                "projectId" to jStr(f.seed.projectId),
                "name" to jStr("Renombrado"),
                "expectedVersion" to jNum(version),
            ),
        ).getOrThrow()
        val stale =
            plannedCall(
                f,
                "projects.update",
                jObj(
                    "projectId" to jStr(f.seed.projectId),
                    "name" to jStr("Otro nombre"),
                    "expectedVersion" to jNum(version),
                ),
            )
        assertEquals("conflict", stale.failureOrNull()!!.code)
    }

    @Test
    fun `scene overlap and reorder rules`() {
        val f = fixture()
        val overlap =
            plannedCall(
                f,
                "scenes.add",
                jObj(
                    "projectId" to jStr(f.seed.projectId),
                    "videoId" to jStr(f.seed.videoId),
                    "name" to jStr("Solapada"),
                    "kind" to jStr("card"),
                    "startMs" to jNum(1_000),
                    "endMs" to jNum(2_000),
                ),
            )
        assertEquals("conflict", overlap.failureOrNull()!!.code)

        val reversed = f.seed.sceneIds.reversed()
        val reordered =
            plannedCall(
                f,
                "scenes.reorder",
                jObj(
                    "projectId" to jStr(f.seed.projectId),
                    "videoId" to jStr(f.seed.videoId),
                    "sceneIds" to reversed.toJsonArray(),
                ),
            ).getOrThrow().payload
        assertEquals(45_000L, reordered.long("timelineEndMs"))
        val firstScene = reordered.arr("items")!!.items.first() as JsonObject
        assertEquals(0L, firstScene.long("startMs"))
    }

    @Test
    fun `asset import guards and delete protection`() {
        val f = fixture()
        val ssrf =
            plannedCall(
                f,
                "assets.import_url",
                jObj(
                    "url" to jStr("https://169.254.169.254/latest/meta-data"),
                    "kind" to jStr("video"),
                    "license" to jStr("unknown"),
                ),
            )
        assertEquals("invalid_url", ssrf.failureOrNull()!!.code)

        val traversal =
            plannedCall(
                f,
                "assets.register",
                jObj("path" to jStr("../fuera.png"), "kind" to jStr("image")),
            )
        assertEquals("invalid_path", traversal.failureOrNull()!!.code)

        val ok =
            plannedCall(
                f,
                "assets.register",
                jObj("path" to jStr("media/hook.png"), "kind" to jStr("image"), "license" to jStr("CC0")),
            ).getOrThrow().payload
        assertNotNull(ok.string("id"))
    }

    @Test
    fun `quota exhaustion blocks expensive calls`() {
        val executor =
            OperationExecutor(
                quotas =
                    QuotaManager(
                        listOf(
                            QuotaLimit(QuotaScope.COST_UNITS, limit = 5, windowMs = 60_000),
                            QuotaLimit(QuotaScope.TOOL_CALLS, limit = 1_000, windowMs = 60_000),
                        ),
                    ),
            )
        val seed = executor.state.seedDemo(now)
        val agent =
            Grant.forRole(
                "grant_agent",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                Role.PUBLISHER,
                issuedAtMs = now - 1_000,
            )
        val f = Fixture(executor, seed, agent, agent)
        val outcome =
            plannedCall(
                f,
                "renders.enqueue",
                jObj("projectId" to jStr(seed.projectId), "videoId" to jStr(seed.videoId)),
            )
        assertEquals("quota_exceeded", outcome.failureOrNull()!!.code)
    }

    @Test
    fun `catalog and handlers are in parity and registry is clean`() {
        assertTrue(FactoryHandlers.parityProblems().isEmpty(), FactoryHandlers.parityProblems().toString())
        val report = OperationCatalog.registry.integrityReport()
        assertTrue(report.isClean, report.problems.toString())
        assertTrue(report.operationCount >= 60)
    }

    @Test
    fun `every catalog example plans or fails with a domain error not a crash`() {
        val f = fixture(Role.OWNER)
        for (op in OperationCatalog.operations) {
            val example = op.exampleArgs ?: continue
            val outcome = call(f, op.name, example, grant = f.human, dryRun = true)
            // Domain failures (not_found for example ids, preconditions) are
            // fine; internal errors are not.
            val code = outcome.failureOrNull()?.code
            assertFalse(code == "internal_error", "${op.name} crashed: ${outcome.failureOrNull()?.message}")
        }
    }
}
