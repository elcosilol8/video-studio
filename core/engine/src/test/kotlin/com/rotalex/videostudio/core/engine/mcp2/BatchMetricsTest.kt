package com.rotalex.videostudio.core.engine.mcp2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BatchMetricsTest {
    private val now = 1_700_000_000_000L

    private fun fixture(): Triple<OperationExecutor, DemoSeed, Grant> {
        val executor = OperationExecutor()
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
        return Triple(executor, seed, agent)
    }

    @Test
    fun `batch plan aggregates cost and rejects unbatchable tools`() {
        val (executor, seed, agent) = fixture()
        val batch = BatchExecutor(executor)
        val plan =
            batch.plan(
                BatchRequest(
                    listOf(
                        BatchItem(
                            "videos.create",
                            jObj("projectId" to jStr(seed.projectId), "title" to jStr("Uno")),
                        ),
                        BatchItem(
                            "publish.now",
                            jObj(
                                "projectId" to jStr(seed.projectId),
                                "videoId" to jStr(seed.videoId),
                                "channelId" to jStr(seed.channelId),
                            ),
                        ),
                    ),
                ),
                agent,
                now,
            )
        assertFalse(plan.allOk)
        assertEquals("not_batchable", plan.itemPlans[1].failure!!.code)
        assertTrue(plan.totalEstimatedCostUnits > 0)
    }

    @Test
    fun `best effort batch applies good items and reports bad ones`() {
        val (executor, seed, agent) = fixture()
        val batch = BatchExecutor(executor)
        val before = executor.state.count(Collection.VIDEOS, seed.accountId)
        val report =
            batch
                .apply(
                    BatchRequest(
                        listOf(
                            BatchItem(
                                "videos.create",
                                jObj("projectId" to jStr(seed.projectId), "title" to jStr("Uno")),
                            ),
                            BatchItem(
                                "videos.create",
                                jObj("projectId" to jStr("prj_missing"), "title" to jStr("Dos")),
                            ),
                            BatchItem(
                                "videos.create",
                                jObj("projectId" to jStr(seed.projectId), "title" to jStr("Tres")),
                            ),
                        ),
                    ),
                    agent,
                    now,
                    requirePlan = false,
                ).getOrThrow()
        assertEquals(2, report.succeeded)
        assertEquals(1, report.failed)
        assertFalse(report.rolledBack)
        assertEquals(before + 2, executor.state.count(Collection.VIDEOS, seed.accountId))
    }

    @Test
    fun `atomic batch rolls back state on failure`() {
        val (executor, seed, agent) = fixture()
        val batch = BatchExecutor(executor)
        val before = executor.state.count(Collection.VIDEOS, seed.accountId)
        val report =
            batch
                .apply(
                    BatchRequest(
                        listOf(
                            BatchItem(
                                "videos.create",
                                jObj("projectId" to jStr(seed.projectId), "title" to jStr("Uno")),
                            ),
                            BatchItem(
                                "videos.create",
                                jObj("projectId" to jStr("prj_missing"), "title" to jStr("Dos")),
                            ),
                        ),
                        mode = BatchMode.ATOMIC_STATE,
                    ),
                    agent,
                    now,
                    requirePlan = false,
                ).getOrThrow()
        assertTrue(report.rolledBack)
        assertEquals(before, executor.state.count(Collection.VIDEOS, seed.accountId))
        // Audit still records the attempt.
        assertTrue(executor.audit.all().isNotEmpty())
        assertTrue(executor.audit.verify().valid)
    }

    @Test
    fun `batch with bad plan is refused before applying`() {
        val (executor, seed, agent) = fixture()
        val batch = BatchExecutor(executor)
        val before = executor.state.count(Collection.VIDEOS, seed.accountId)
        val outcome =
            batch.apply(
                BatchRequest(
                    listOf(
                        BatchItem(
                            "videos.create",
                            jObj("projectId" to jStr(seed.projectId), "title" to jStr("Uno")),
                        ),
                        BatchItem("videos.create", jObj("projectId" to jStr(seed.projectId))),
                    ),
                ),
                agent,
                now,
            )
        assertFalse(outcome.isOk)
        assertEquals("batch_plan_failed", outcome.failureOrNull()!!.code)
        assertEquals(before, executor.state.count(Collection.VIDEOS, seed.accountId))
    }

    @Test
    fun `metrics fold audit entries per tool and principal`() {
        val (executor, seed, agent) = fixture()
        executor.call(CallRequest("projects.list", JsonObject.EMPTY, agent, now))
        executor.call(
            CallRequest(
                "videos.list",
                jObj("projectId" to jStr(seed.projectId)),
                agent,
                now,
            ),
        )
        executor.call(CallRequest("publish.now", JsonObject.EMPTY, agent, now)) // invalid args
        val perTool = Metrics.perTool(executor.audit.all())
        val projects = perTool.first { it.toolName == "projects.list" }
        assertEquals(1, projects.calls)
        assertEquals(1, projects.succeeded)
        val publish = perTool.first { it.toolName == "publish.now" }
        assertEquals(1, publish.denied)
        val principals = Metrics.perPrincipal(executor.audit.all())
        assertEquals(1, principals.size)
        assertEquals(3, principals.first().calls)

        val text = Metrics.prometheusText(executor.audit.all(), seed.accountId)
        assertTrue("mcp_tool_calls_total" in text)
        assertTrue("projects.list" in text)
        val summary = Metrics.summaryJson(executor.audit.all(), seed.accountId)
        assertEquals(3L, summary.long("totalCalls"))
    }

    @Test
    fun `percentile uses nearest rank`() {
        val values = (1L..100L).toList()
        assertEquals(95L, Metrics.percentile(values, 95.0))
        assertEquals(50L, Metrics.percentile(values, 50.0))
        assertEquals(0L, Metrics.percentile(emptyList(), 95.0))
    }

    @Test
    fun `health report surfaces chain and quota state`() {
        val (executor, seed, agent) = fixture()
        executor.call(CallRequest("projects.list", JsonObject.EMPTY, agent, now))
        val health = HealthReport.build(executor, seed.accountId, agent.principalId, now)
        assertEquals("ok", health.string("status"))
        assertTrue(health.bool("auditChainValid")!!)
        assertEquals(0L, health.long("pendingApprovals"))
    }
}

class ImportExportTest {
    private val now = 1_700_000_000_000L

    @org.junit.jupiter.api.Test
    fun `bundle export import round trip with conflict modes`() {
        val source = OperationExecutor()
        val seed = source.state.seedDemo(now)
        // Save a recipe into the source account.
        val human =
            Grant.forRole(
                "g",
                seed.accountId,
                "human_1",
                PrincipalKind.HUMAN,
                Role.OWNER,
                issuedAtMs = now - 1,
            )
        source
            .call(
                CallRequest(
                    "recipes.save",
                    jObj(
                        "name" to jStr("audit-review"),
                        "definition" to RecipeCodec.encode(BuiltInRecipes.auditReview),
                    ),
                    human,
                    now,
                ),
            ).getOrThrow()

        val bundle = BundleService.export(source.state, seed.accountId, now)
        assertTrue(bundle.verifyChecksum())
        val decoded = BundleService.decode(bundle.toJson()).getOrThrow()
        assertEquals(bundle.checksum, decoded.checksum)

        val target = FactoryState()
        target.insert(
            Collection.ACCOUNTS,
            "acc_target",
            jObj("name" to jStr("Target")),
            now,
            explicitId = "acc_target",
        )
        val report =
            BundleService
                .import(
                    target,
                    "acc_target",
                    decoded,
                    ImportConflictMode.FAIL,
                    now,
                ).getOrThrow()
        assertEquals(1, report.importedRecipes.size)
        assertEquals(1, report.importedPresets.size)

        // Re-import with FAIL conflicts; SKIP imports nothing; RENAME duplicates.
        assertFalse(
            BundleService.import(target, "acc_target", decoded, ImportConflictMode.FAIL, now).isOk,
        )
        val skipped =
            BundleService
                .import(
                    target,
                    "acc_target",
                    decoded,
                    ImportConflictMode.SKIP,
                    now,
                ).getOrThrow()
        assertEquals(0, skipped.totalImported)
        assertTrue(skipped.skipped.isNotEmpty())
        val renamed =
            BundleService
                .import(
                    target,
                    "acc_target",
                    decoded,
                    ImportConflictMode.RENAME,
                    now,
                ).getOrThrow()
        assertEquals(2, renamed.totalImported)
        assertTrue(renamed.renamed.isNotEmpty())
    }

    @org.junit.jupiter.api.Test
    fun `tampered bundle is rejected`() {
        val source = OperationExecutor()
        val seed = source.state.seedDemo(now)
        val bundle = BundleService.export(source.state, seed.accountId, now)
        val tampered =
            bundle.toJson().with(
                "payload",
                bundle.payloadJson().with("presets", jArr()),
            )
        assertFalse(BundleService.decode(tampered).isOk)
    }
}
