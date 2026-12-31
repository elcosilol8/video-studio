package com.rotalex.videostudio.core.engine.mcp2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecipesTest {
    private val now = 1_700_000_000_000L

    @Test
    fun `templates keep types for whole placeholders and interpolate embedded`() {
        val scope =
            jObj(
                "count" to jNum(42),
                "name" to jStr("reel"),
                "steps" to jObj("create" to jObj("id" to jStr("vid_1"))),
            )
        assertEquals(jNum(42), Templates.render(jStr("{{count}}"), scope).getOrThrow())
        assertEquals(
            jStr("video vid_1 named reel"),
            Templates.render(jStr("video {{steps.create.id}} named {{name}}"), scope).getOrThrow(),
        )
        assertFalse(Templates.render(jStr("{{missing}}"), scope).isOk)
    }

    @Test
    fun `conditions evaluate comparisons logic and contains`() {
        val scope =
            jObj(
                "views" to jNum(150),
                "status" to jStr("ready"),
                "tags" to jArr(jStr("a"), jStr("b")),
            )
        assertTrue(Conditions.evaluate("views > 100 and status == 'ready'", scope).getOrThrow())
        assertTrue(Conditions.evaluate("not (views < 100)", scope).getOrThrow())
        assertTrue(Conditions.evaluate("tags contains 'b'", scope).getOrThrow())
        assertFalse(Conditions.evaluate("views >= 200 or status == 'draft'", scope).getOrThrow())
        assertFalse(Conditions.evaluate("missing == null", scope).getOrThrow().not())
        assertFalse(Conditions.evaluate("views >>", scope).isOk)
    }

    @Test
    fun `validator catches unknown tools cycles and unbound variables`() {
        val bad =
            Recipe(
                name = "bad",
                steps =
                    listOf(
                        ToolStep("a", "A", "nope.tool", dependsOn = setOf("b")),
                        ToolStep(
                            "b",
                            "B",
                            "videos.create",
                            arguments = jObj("title" to jStr("{{undeclared}}")),
                            dependsOn = setOf("a"),
                        ),
                    ),
            )
        val problems = RecipeValidator.validate(bad, OperationCatalog.registry)
        assertTrue(problems.any { "unknown tool" in it }, problems.toString())
        assertTrue(problems.any { "cycle" in it }, problems.toString())
        assertTrue(problems.any { "not declared" in it }, problems.toString())
    }

    @Test
    fun `publish steps in recipes must require approval`() {
        val recipe =
            Recipe(
                name = "sneaky",
                steps =
                    listOf(
                        ToolStep("pub", "Publish", "publish.now", requiresApproval = false),
                    ),
            )
        val problems = RecipeValidator.validate(recipe, OperationCatalog.registry)
        assertTrue(problems.any { "requiresApproval" in it }, problems.toString())
    }

    @Test
    fun `built in recipes validate against the catalog`() {
        for (recipe in BuiltInRecipes.all) {
            val problems = RecipeValidator.validate(recipe, OperationCatalog.registry)
            assertTrue(problems.isEmpty(), "${recipe.name}: $problems")
        }
    }

    @Test
    fun `recipe codec round trips`() {
        for (recipe in BuiltInRecipes.all) {
            val encoded = RecipeCodec.encode(recipe)
            val decoded = RecipeCodec.decode(encoded, recipe.name).getOrThrow()
            assertEquals(recipe.name, decoded.name)
            assertEquals(recipe.steps.size, decoded.steps.size)
            assertEquals(recipe.variables.size, decoded.variables.size)
            assertEquals(recipe.toolsUsed(), decoded.toolsUsed())
        }
    }

    @Test
    fun `planner estimates cost and flags approval`() {
        val plan =
            RecipePlanner.plan(
                BuiltInRecipes.publishReady,
                jObj(
                    "projectId" to jStr("prj_1"),
                    "videoId" to jStr("vid_1"),
                    "channelId" to jStr("chn_1"),
                    "publishAtMs" to jNum(now + 1000),
                ),
                OperationCatalog.registry,
            )
        assertTrue(plan.requiresApproval)
        assertEquals(RiskTier.PUBLISH, plan.maxRiskTier)
        assertTrue(plan.estimatedCostUnits > 0)
        assertEquals(4, plan.steps.size)
    }

    @Test
    fun `runner executes steps binds outputs and respects conditions`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val human =
            Grant.forRole(
                "grant_human",
                seed.accountId,
                "human_1",
                PrincipalKind.HUMAN,
                Role.OWNER,
                issuedAtMs = now - 1_000,
            )
        val recipe =
            Recipe(
                name = "make-and-check",
                variables = listOf(RecipeVariable("projectId", S.id())),
                steps =
                    listOf(
                        ToolStep(
                            "create",
                            "Create video",
                            "videos.create",
                            arguments =
                                jObj(
                                    "projectId" to jStr("{{projectId}}"),
                                    "title" to jStr("Desde receta"),
                                ),
                            bindAs = "video",
                        ),
                        ToolStep(
                            "validate",
                            "Validate",
                            "videos.validate",
                            arguments =
                                jObj(
                                    "projectId" to jStr("{{projectId}}"),
                                    "videoId" to jStr("{{steps.create.id}}"),
                                ),
                            dependsOn = setOf("create"),
                        ),
                        ToolStep(
                            "never",
                            "Never runs",
                            "videos.delete",
                            arguments =
                                jObj(
                                    "projectId" to jStr("{{projectId}}"),
                                    "videoId" to jStr("{{steps.create.id}}"),
                                ),
                            condition = "steps.validate.valid == true and steps.validate.sceneCount > 100",
                            dependsOn = setOf("validate"),
                        ),
                    ),
            )
        val report =
            RecipeRunner(executor)
                .run(
                    recipe,
                    jObj("projectId" to jStr(seed.projectId)),
                    human,
                    now,
                ).getOrThrow()
        assertEquals(RunStatus.SUCCEEDED, report.status, report.toJson().canonical())
        assertEquals(StepStatus.SKIPPED, report.stepResults.first { it.stepId == "never" }.status)
        assertTrue(report.totalCostUnits > 0)
    }

    @Test
    fun `runner loops over items with bound outputs`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val human =
            Grant.forRole(
                "grant_human",
                seed.accountId,
                "human_1",
                PrincipalKind.HUMAN,
                Role.OWNER,
                issuedAtMs = now - 1_000,
            )
        val recipe =
            Recipe(
                name = "batch",
                variables =
                    listOf(
                        RecipeVariable("projectId", S.id()),
                        RecipeVariable("titles", S.arr(S.text(100), min = 1, max = 10)),
                    ),
                steps =
                    listOf(
                        ForEachStep(
                            id = "each",
                            title = "Each title",
                            itemsTemplate = "{{titles}}",
                            maxIterations = 10,
                            body =
                                listOf(
                                    ToolStep(
                                        "create",
                                        "Create",
                                        "videos.create",
                                        arguments =
                                            jObj(
                                                "projectId" to jStr("{{projectId}}"),
                                                "title" to jStr("{{item}}"),
                                            ),
                                    ),
                                    ToolStep(
                                        "check",
                                        "Check",
                                        "videos.get",
                                        arguments =
                                            jObj(
                                                "projectId" to jStr("{{projectId}}"),
                                                "videoId" to jStr("{{steps.create.id}}"),
                                            ),
                                    ),
                                ),
                        ),
                    ),
            )
        val before = executor.state.count(Collection.VIDEOS, seed.accountId)
        val report =
            RecipeRunner(executor)
                .run(
                    recipe,
                    jObj(
                        "projectId" to jStr(seed.projectId),
                        "titles" to jArr(jStr("Uno"), jStr("Dos"), jStr("Tres")),
                    ),
                    human,
                    now,
                ).getOrThrow()
        assertEquals(RunStatus.SUCCEEDED, report.status, report.toJson().canonical())
        assertEquals(before + 3, executor.state.count(Collection.VIDEOS, seed.accountId))
    }

    @Test
    fun `loop bound is enforced`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val human =
            Grant.forRole(
                "grant_human",
                seed.accountId,
                "human_1",
                PrincipalKind.HUMAN,
                Role.OWNER,
                issuedAtMs = now - 1_000,
            )
        val recipe =
            Recipe(
                name = "too-big",
                variables = listOf(RecipeVariable("titles", S.arr(S.text(10)))),
                steps =
                    listOf(
                        ForEachStep(
                            id = "each",
                            title = "Each",
                            itemsTemplate = "{{titles}}",
                            maxIterations = 2,
                            body = listOf(ToolStep("list", "List", "projects.list")),
                        ),
                    ),
            )
        val report =
            RecipeRunner(executor)
                .run(
                    recipe,
                    jObj("titles" to jArr(jStr("a"), jStr("b"), jStr("c"))),
                    human,
                    now,
                ).getOrThrow()
        assertEquals(RunStatus.FAILED, report.status)
        assertEquals("loop_too_large", report.stepResults.first().errorCode)
    }

    @Test
    fun `failure triggers compensation in reverse order`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val human =
            Grant.forRole(
                "grant_human",
                seed.accountId,
                "human_1",
                PrincipalKind.HUMAN,
                Role.OWNER,
                issuedAtMs = now - 1_000,
            )
        val recipe =
            Recipe(
                name = "compensate",
                variables = listOf(RecipeVariable("projectId", S.id())),
                steps =
                    listOf(
                        ToolStep(
                            "create",
                            "Create",
                            "videos.create",
                            arguments =
                                jObj(
                                    "projectId" to jStr("{{projectId}}"),
                                    "title" to jStr("Temporal"),
                                ),
                            compensationTool = "videos.delete",
                            compensationArguments =
                                jObj(
                                    "projectId" to jStr("{{projectId}}"),
                                    "videoId" to jStr("{{steps.create.id}}"),
                                ),
                        ),
                        ToolStep(
                            "boom",
                            "Fails",
                            "videos.get",
                            arguments =
                                jObj(
                                    "projectId" to jStr("{{projectId}}"),
                                    "videoId" to jStr("vid_missing"),
                                ),
                            dependsOn = setOf("create"),
                        ),
                    ),
            )
        val before = executor.state.count(Collection.VIDEOS, seed.accountId)
        val report =
            RecipeRunner(executor)
                .run(
                    recipe,
                    jObj("projectId" to jStr(seed.projectId)),
                    human,
                    now,
                ).getOrThrow()
        assertEquals(RunStatus.PARTIAL, report.status)
        assertEquals(listOf("create"), report.compensatedStepIds)
        assertEquals(before, executor.state.count(Collection.VIDEOS, seed.accountId))
    }

    @Test
    fun `approval gate pauses and resume completes`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val agent =
            Grant.forRole(
                "grant_agent",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                Role.CREATOR,
                issuedAtMs = now - 1_000,
            )
        val recipe =
            Recipe(
                name = "gated",
                steps =
                    listOf(
                        ToolStep("list", "List", "projects.list"),
                        ApprovalGateStep("gate", "Gate", "Confirm before continuing", dependsOn = setOf("list")),
                        ToolStep("health", "Health", "factory.health", dependsOn = setOf("gate")),
                    ),
            )
        val runner = RecipeRunner(executor)
        val first = runner.run(recipe, JsonObject.EMPTY, agent, now).getOrThrow()
        assertEquals(RunStatus.WAITING_APPROVAL, first.status)
        val approvalId = first.stepResults.first { it.stepId == "gate" }.approvalId!!
        executor.approvals
            .decide(seed.accountId, approvalId, "human_1", true, "ok", now)
            .getOrThrow()
        val resumed =
            runner
                .run(
                    recipe,
                    JsonObject.EMPTY,
                    agent,
                    now,
                    resumeFrom = first.checkpoint,
                    approvalIds = mapOf("gate" to approvalId),
                ).getOrThrow()
        assertEquals(RunStatus.SUCCEEDED, resumed.status, resumed.toJson().canonical())
        assertEquals(
            StepStatus.SKIPPED,
            resumed.stepResults.first { it.stepId == "list" }.status,
        )
    }

    @Test
    fun `variable binding validates types and unknowns`() {
        val recipe = BuiltInRecipes.publishReady
        val missing = RecipePlanner.bindVariables(recipe, jObj("projectId" to jStr("prj_1")))
        assertFalse(missing.isOk)
        val unknown =
            RecipePlanner.bindVariables(
                recipe,
                jObj(
                    "projectId" to jStr("prj_1"),
                    "videoId" to jStr("vid_1"),
                    "channelId" to jStr("chn_1"),
                    "publishAtMs" to jNum(1),
                    "surprise" to jBool(true),
                ),
            )
        assertFalse(unknown.isOk)
        val ok =
            RecipePlanner.bindVariables(
                recipe,
                jObj(
                    "projectId" to jStr("prj_1"),
                    "videoId" to jStr("vid_1"),
                    "channelId" to jStr("chn_1"),
                    "publishAtMs" to jNum(1),
                ),
            )
        assertTrue(ok.isOk)
        // Default caption materialized.
        assertEquals("", ok.valueOrNull()!!.string("caption"))
    }
}
