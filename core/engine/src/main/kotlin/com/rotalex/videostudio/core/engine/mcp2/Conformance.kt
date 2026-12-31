package com.rotalex.videostudio.core.engine.mcp2

/**
 * Conformance harness: a fake MCP client that drives the dispatcher exactly
 * as a real client would, plus scenario assertions.
 *
 * This is the contract test for the surface: initialize handshake, tool
 * discovery filtered by grant, dry-run/apply, approval flow, error shapes.
 * The same harness runs against the SDK transport adapter when it lands, so
 * protocol regressions surface as scenario failures, not production surprises.
 */
class FakeMcpClient(
    private val dispatcher: McpDispatcher,
    val session: McpSession,
    private var nowMs: Long,
) {
    private var nextId = 1L
    val notifications = ArrayList<JsonObject>()

    fun advanceTime(deltaMs: Long) {
        nowMs += deltaMs
    }

    fun now(): Long = nowMs

    fun request(
        method: String,
        params: JsonObject = JsonObject.EMPTY,
    ): JsonObject {
        val id = jNum(nextId++)
        val message = JsonRpcMessage.Request(id, method, params)
        return dispatcher.handle(session, message, nowMs)
            ?: throw IllegalStateException("dispatcher returned no response for $method")
    }

    fun notify(
        method: String,
        params: JsonObject = JsonObject.EMPTY,
    ) {
        dispatcher.handle(session, JsonRpcMessage.Notification(method, params), nowMs)
    }

    fun initialize(clientName: String = "fake-client"): JsonObject {
        val response =
            request(
                "initialize",
                jObj(
                    "protocolVersion" to jStr("2025-06-18"),
                    "capabilities" to
                        jObj(
                            "elicitation" to JsonObject.EMPTY,
                            "roots" to JsonObject.EMPTY,
                        ),
                    "clientInfo" to jObj("name" to jStr(clientName), "version" to jStr("0.1.0")),
                ),
            )
        notify("notifications/initialized")
        return response
    }

    fun listTools(): List<JsonObject> {
        val tools = ArrayList<JsonObject>()
        var cursor: String? = null
        do {
            val params = if (cursor == null) JsonObject.EMPTY else jObj("cursor" to jStr(cursor))
            val result = request("tools/list", params).obj("result") ?: JsonObject.EMPTY
            result.arr("tools")?.items?.forEach { tools.add(it as JsonObject) }
            cursor = result.string("nextCursor")
        } while (cursor != null)
        return tools
    }

    fun callTool(
        name: String,
        arguments: JsonObject = JsonObject.EMPTY,
        meta: JsonObject = JsonObject.EMPTY,
    ): ToolCallOutcome {
        val params =
            jObj(
                "name" to jStr(name),
                "arguments" to arguments,
                "_meta" to meta,
            )
        val response = request("tools/call", params)
        val error = response.obj("error")
        if (error != null) {
            return ToolCallOutcome.ProtocolError(error)
        }
        val result = response.obj("result") ?: JsonObject.EMPTY
        val isError = result.bool("isError") ?: false
        val structured = result.obj("structuredContent") ?: JsonObject.EMPTY
        return if (isError) {
            ToolCallOutcome.ToolError(structured)
        } else {
            ToolCallOutcome.Success(structured, result)
        }
    }

    sealed interface ToolCallOutcome {
        data class Success(
            val structured: JsonObject,
            val raw: JsonObject,
        ) : ToolCallOutcome

        data class ToolError(
            val structured: JsonObject,
        ) : ToolCallOutcome {
            val code: String? get() = structured.string("code")
            val message: String? get() = structured.string("message")
        }

        data class ProtocolError(
            val error: JsonObject,
        ) : ToolCallOutcome {
            val code: Int? get() = error.int("code")
        }

        val isSuccess: Boolean get() = this is Success

        fun structuredOrNull(): JsonObject? = (this as? Success)?.structured
    }
}

data class ScenarioResult(
    val name: String,
    val passed: Boolean,
    val checks: List<Check>,
) {
    data class Check(
        val description: String,
        val passed: Boolean,
        val detail: String = "",
    )

    fun summary(): String =
        "${if (passed) "PASS" else "FAIL"} $name (${checks.count { it.passed }}/${checks.size} checks)" +
            checks.filter { !it.passed }.joinToString("") { "\n  - ${it.description}: ${it.detail}" }
}

/** Builder for scenario checks with readable failure details. */
class ScenarioBuilder(
    private val name: String,
) {
    private val checks = ArrayList<ScenarioResult.Check>()

    fun check(
        description: String,
        condition: Boolean,
        detail: String = "",
    ) {
        checks.add(ScenarioResult.Check(description, condition, detail))
    }

    fun <T> checkEquals(
        description: String,
        expected: T,
        actual: T,
    ) {
        checks.add(
            ScenarioResult.Check(
                description,
                expected == actual,
                "expected=$expected actual=$actual",
            ),
        )
    }

    fun build(): ScenarioResult = ScenarioResult(name, checks.all { it.passed }, checks)
}

/**
 * The standard conformance scenarios. Each builds a fresh factory so they
 * are independent and deterministic.
 */
object ConformanceScenarios {
    private fun newFactory(nowMs: Long): Triple<OperationExecutor, DemoSeed, Grant> {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(nowMs)
        val grant =
            Grant.forRole(
                id = "grant_agent",
                accountId = seed.accountId,
                principalId = "agent_1",
                principalKind = PrincipalKind.AI_AGENT,
                role = Role.PUBLISHER,
                issuedAtMs = nowMs - 1_000,
                purpose = "conformance",
            )
        return Triple(executor, seed, grant)
    }

    fun handshakeAndDiscovery(nowMs: Long = 1_700_000_000_000L): ScenarioResult {
        val (executor, _, grant) = newFactory(nowMs)
        val dispatcher = McpDispatcher(executor)
        val session = McpSession("ses_test", grant, nowMs)
        val client = FakeMcpClient(dispatcher, session, nowMs)
        val scenario = ScenarioBuilder("handshake-and-discovery")

        val init = client.initialize()
        val result = init.obj("result")
        scenario.check("initialize returns a result", result != null, init.canonical())
        scenario.checkEquals(
            "protocol version negotiated",
            "2025-06-18",
            result?.string("protocolVersion"),
        )
        scenario.check(
            "server declares tools capability",
            result?.obj("capabilities")?.obj("tools") != null,
        )
        val tools = client.listTools()
        scenario.check("tools/list returns tools", tools.isNotEmpty(), "count=${tools.size}")
        scenario.check(
            "every tool has an input schema",
            tools.all { it.obj("inputSchema") != null },
        )
        scenario.check(
            "every tool has annotations",
            tools.all { it.obj("annotations") != null },
        )
        val ping = client.request("ping")
        scenario.check("ping responds", ping.obj("result") != null)
        val unknown = client.request("nope/method")
        scenario.checkEquals(
            "unknown method is a protocol error",
            -32601,
            unknown.obj("error")?.int("code"),
        )
        return scenario.build()
    }

    fun dryRunThenApply(nowMs: Long = 1_700_000_000_000L): ScenarioResult {
        val (executor, seed, grant) = newFactory(nowMs)
        val dispatcher = McpDispatcher(executor)
        val client = FakeMcpClient(dispatcher, McpSession("ses_test", grant, nowMs), nowMs)
        val scenario = ScenarioBuilder("dry-run-then-apply")
        client.initialize()

        val args =
            jObj(
                "projectId" to jStr(seed.projectId),
                "title" to jStr("Reel de prueba"),
            )
        val before = executor.state.count(Collection.VIDEOS, seed.accountId)
        val planOutcome = client.callTool("videos.create", args, jObj("dryRun" to jBool(true)))
        scenario.check("dry-run succeeds", planOutcome.isSuccess, planOutcome.toString())
        val plan = planOutcome.structuredOrNull()
        scenario.check("plan carries a token", plan?.string("planToken") != null)
        scenario.checkEquals(
            "dry-run changed nothing",
            before,
            executor.state.count(Collection.VIDEOS, seed.accountId),
        )
        val applied =
            client.callTool(
                "videos.create",
                args,
                jObj("planToken" to jStr(plan?.string("planToken") ?: "")),
            )
        scenario.check("apply with plan token succeeds", applied.isSuccess, applied.toString())
        scenario.checkEquals(
            "video was created",
            before + 1,
            executor.state.count(Collection.VIDEOS, seed.accountId),
        )
        val replayedToken =
            client.callTool(
                "videos.create",
                args,
                jObj("planToken" to jStr(plan?.string("planToken") ?: "")),
            )
        scenario.check("plan token cannot be reused", !replayedToken.isSuccess)
        return scenario.build()
    }

    fun approvalGate(nowMs: Long = 1_700_000_000_000L): ScenarioResult {
        val (executor, seed, grant) = newFactory(nowMs)
        val dispatcher = McpDispatcher(executor)
        val client = FakeMcpClient(dispatcher, McpSession("ses_test", grant, nowMs), nowMs)
        val scenario = ScenarioBuilder("approval-gate")
        client.initialize()

        val args = jObj("projectId" to jStr(seed.projectId), "videoId" to jStr(seed.videoId))
        // Plan first (grant requires dry-run), then attempt the delete.
        val plan =
            client
                .callTool("videos.delete", args, jObj("dryRun" to jBool(true)))
                .structuredOrNull()
        val attempt =
            client.callTool(
                "videos.delete",
                args,
                jObj("planToken" to jStr(plan?.string("planToken") ?: "")),
            )
        scenario.check("destructive call is gated", attempt is FakeMcpClient.ToolCallOutcome.ToolError)
        val approvalId =
            (attempt as? FakeMcpClient.ToolCallOutcome.ToolError)
                ?.structured
                ?.obj("details")
                ?.string("approvalId")
        scenario.check("gate returns an approval id", approvalId != null, attempt.toString())
        scenario.check(
            "video still exists while pending",
            executor.state.get(Collection.VIDEOS, seed.accountId, seed.videoId) != null,
        )

        // The agent cannot approve its own request.
        val selfApprove =
            executor.approvals.decide(
                seed.accountId,
                approvalId ?: "",
                "agent_1",
                true,
                "",
                nowMs,
            )
        scenario.check("self-approval is refused", !selfApprove.isOk)

        val decided =
            executor.approvals.decide(
                seed.accountId,
                approvalId ?: "",
                "human_1",
                true,
                "ok",
                nowMs,
            )
        scenario.check("human approval succeeds", decided.isOk)

        // State moved? No: approval planning used a snapshot. But the first
        // plan token was consumed by the gated attempt path only if it got
        // that far; re-plan to be safe, then apply with approval.
        val plan2 =
            client
                .callTool("videos.delete", args, jObj("dryRun" to jBool(true)))
                .structuredOrNull()
        val applied =
            client.callTool(
                "videos.delete",
                args,
                jObj(
                    "planToken" to jStr(plan2?.string("planToken") ?: ""),
                    "approvalId" to jStr(approvalId ?: ""),
                ),
            )
        scenario.check("approved delete executes", applied.isSuccess, applied.toString())
        scenario.check(
            "video is gone",
            executor.state.get(Collection.VIDEOS, seed.accountId, seed.videoId) == null,
        )
        return scenario.build()
    }

    fun permissionFiltering(nowMs: Long = 1_700_000_000_000L): ScenarioResult {
        val (executor, seed, _) = newFactory(nowMs)
        val viewerGrant =
            Grant.forRole(
                id = "grant_viewer",
                accountId = seed.accountId,
                principalId = "viewer_1",
                principalKind = PrincipalKind.AI_AGENT,
                role = Role.VIEWER,
                issuedAtMs = nowMs - 1_000,
            )
        val dispatcher = McpDispatcher(executor)
        val client = FakeMcpClient(dispatcher, McpSession("ses_test", viewerGrant, nowMs), nowMs)
        val scenario = ScenarioBuilder("permission-filtering")
        client.initialize()

        val tools = client.listTools().mapNotNull { it.string("name") }
        scenario.check("viewer sees read tools", "videos.list" in tools, tools.toString())
        scenario.check("viewer does not see write tools", "videos.create" !in tools)
        scenario.check("viewer does not see publish tools", "publish.now" !in tools)

        val writeAttempt =
            client.callTool(
                "videos.create",
                jObj("projectId" to jStr(seed.projectId), "title" to jStr("Nope")),
            )
        scenario.check("viewer write is denied", !writeAttempt.isSuccess)
        val code = (writeAttempt as? FakeMcpClient.ToolCallOutcome.ToolError)?.code
        scenario.checkEquals("denial code is permission_denied", "permission_denied", code)
        return scenario.build()
    }

    fun auditChain(nowMs: Long = 1_700_000_000_000L): ScenarioResult {
        val (executor, seed, grant) = newFactory(nowMs)
        val dispatcher = McpDispatcher(executor)
        val client = FakeMcpClient(dispatcher, McpSession("ses_test", grant, nowMs), nowMs)
        val scenario = ScenarioBuilder("audit-chain")
        client.initialize()

        client.callTool("projects.list")
        client.callTool("videos.list", jObj("projectId" to jStr(seed.projectId)))
        client.callTool("videos.create", jObj("projectId" to jStr(seed.projectId))) // invalid: no title
        val verification = executor.audit.verify()
        scenario.check("audit chain verifies", verification.valid, verification.problem ?: "")
        scenario.check(
            "denied calls are audited too",
            executor.audit.all().any { it.outcome == AuditOutcome.DENIED },
        )
        // Tamper detection.
        val tampered =
            executor.audit.all().mapIndexed { index, entry ->
                if (index == 0) entry.copy(toolName = "videos.delete") else entry
            }
        val tamperCheck = executor.audit.verify(tampered)
        scenario.check("tampering is detected", !tamperCheck.valid)
        return scenario.build()
    }

    fun all(nowMs: Long = 1_700_000_000_000L): List<ScenarioResult> =
        listOf(
            handshakeAndDiscovery(nowMs),
            dryRunThenApply(nowMs),
            approvalGate(nowMs),
            permissionFiltering(nowMs),
            auditChain(nowMs),
        )
}
