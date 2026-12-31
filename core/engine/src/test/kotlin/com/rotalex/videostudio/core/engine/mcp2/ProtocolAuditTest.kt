package com.rotalex.videostudio.core.engine.mcp2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProtocolAuditTest {
    private val now = 1_700_000_000_000L

    @Test
    fun `json rpc parsing distinguishes requests notifications and errors`() {
        val request =
            JsonRpc
                .parse(
                    """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}""",
                ).getOrThrow()
        assertTrue(request is JsonRpcMessage.Request)
        val notification =
            JsonRpc
                .parse(
                    """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
                ).getOrThrow()
        assertTrue(notification is JsonRpcMessage.Notification)
        assertFalse(JsonRpc.parse("""{"id":1,"method":"x"}""").isOk)
        assertFalse(JsonRpc.parse("not json").isOk)
        assertFalse(JsonRpc.parse("""{"jsonrpc":"2.0"}""").isOk)
    }

    @Test
    fun `conformance scenarios all pass`() {
        val results = ConformanceScenarios.all(now)
        for (result in results) {
            assertTrue(result.passed, result.summary())
        }
    }

    @Test
    fun `requests before initialize are refused`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val grant =
            Grant.forRole(
                "g",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                Role.VIEWER,
                issuedAtMs = now - 1,
            )
        val dispatcher = McpDispatcher(executor)
        val session = McpSession("ses_1", grant, now)
        val response =
            dispatcher.handle(
                session,
                JsonRpcMessage.Request(jNum(1), "tools/list", JsonObject.EMPTY),
                now,
            )!!
        assertEquals("not_initialized", response.obj("error")?.obj("data")?.string("code"))
    }

    @Test
    fun `resources read is grant scoped and templates match`() {
        val template = ResourceRegistry.defaultTemplates().first { it.name == "video" }
        val bindings = template.match("videostudio://videos/vid_123")
        assertEquals("vid_123", bindings?.get("videoId"))
        assertEquals(null, template.match("videostudio://projects/prj_1"))

        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val grant =
            Grant.forRole(
                "g",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                Role.VIEWER,
                issuedAtMs = now - 1,
            )
        val dispatcher = McpDispatcher(executor)
        val client = FakeMcpClient(dispatcher, McpSession("ses_1", grant, now), now)
        client.initialize()
        val read =
            client.request(
                "resources/read",
                jObj("uri" to jStr("videostudio://videos/${seed.videoId}")),
            )
        val contents = read.obj("result")?.arr("contents")
        assertNotNull(contents)
        assertTrue(
            ((contents!!.items.first() as JsonObject).string("text") ?: "")
                .contains(seed.videoId),
        )
        val missing =
            client.request(
                "resources/read",
                jObj("uri" to jStr("videostudio://videos/vid_nope")),
            )
        assertNotNull(missing.obj("error"))
    }

    @Test
    fun `prompts render and require arguments`() {
        val registry = PromptRegistry.default()
        val ok =
            registry.get(
                jObj(
                    "name" to jStr("create-reel"),
                    "arguments" to
                        jObj(
                            "topic" to jStr("procrastinación"),
                            "projectId" to jStr("prj_1"),
                        ),
                ),
            )
        assertTrue(ok.isOk)
        val text =
            ((ok.valueOrNull() as JsonObject).arr("messages")!!.items.first() as JsonObject)
                .obj("content")!!
                .string("text")!!
        assertTrue("procrastinación" in text)
        assertTrue("dry-run" in text)
        val missing = registry.get(jObj("name" to jStr("create-reel"), "arguments" to JsonObject.EMPTY))
        assertFalse(missing.isOk)
    }

    @Test
    fun `elicitation refuses secret fields and validates responses`() {
        val forbidden =
            Elicitation.buildRequest(
                "Give me the password",
                listOf(Elicitation.Field("password", "Password", "string")),
            )
        assertFalse(forbidden.isOk)
        val fields =
            listOf(
                Elicitation.Field("decision", "Decision", "enum", enumValues = listOf("approved", "rejected")),
                Elicitation.Field("note", "Note", "string", required = false),
            )
        val request = Elicitation.buildRequest("Approve?", fields)
        assertTrue(request.isOk)
        assertTrue(
            Elicitation
                .validateResponse(
                    fields,
                    jObj("action" to jStr("accept"), "content" to jObj("decision" to jStr("approved"))),
                ).isOk,
        )
        assertFalse(
            Elicitation
                .validateResponse(
                    fields,
                    jObj("action" to jStr("decline"), "content" to JsonObject.EMPTY),
                ).isOk,
        )
        assertFalse(
            Elicitation
                .validateResponse(
                    fields,
                    jObj("action" to jStr("accept"), "content" to jObj("decision" to jStr("maybe"))),
                ).isOk,
        )
    }

    @Test
    fun `sampling is denied by default and bounded when enabled`() {
        val off = SamplingPolicy()
        assertFalse(off.check("caption_draft", 100, 0, true).isOk)
        val on = SamplingPolicy(enabled = true, maxTokensPerRequest = 500)
        assertTrue(on.check("caption_draft", 100, 0, true).isOk)
        assertFalse(on.check("caption_draft", 5_000, 0, true).isOk)
        assertFalse(on.check("unknown_purpose", 100, 0, true).isOk)
        assertFalse(on.check("caption_draft", 100, 0, false).isOk)
        val built = on.buildRequest("caption_draft", "key is api_key=secret123456", 100)
        assertFalse(built.canonical().contains("secret123456"))
    }

    @Test
    fun `audit chain seals redacts exports and detects tampering`() {
        val log = AuditLog()
        log.append(
            AuditAppendRequest(
                atMs = now,
                accountId = "acc_1",
                principalId = "agent_1",
                principalKind = PrincipalKind.AI_AGENT,
                grantId = "g1",
                toolName = "videos.create",
                outcome = AuditOutcome.ALLOWED,
                riskTier = RiskTier.WRITE,
                arguments = jObj("title" to jStr("x"), "password" to jStr("hunter2")),
                costUnits = 3,
            ),
        )
        log.append(
            AuditAppendRequest(
                atMs = now + 1,
                accountId = "acc_1",
                principalId = "agent_1",
                principalKind = PrincipalKind.AI_AGENT,
                grantId = "g1",
                toolName = "videos.delete",
                outcome = AuditOutcome.DENIED,
                riskTier = RiskTier.DESTRUCTIVE,
                arguments = JsonObject.EMPTY,
                errorCode = "permission_denied",
            ),
        )
        assertTrue(log.verify().valid)
        assertEquals(
            "[REDACTED]",
            log
                .all()
                .first()
                .arguments
                .string("password"),
        )
        val exported = log.exportJsonLines()
        val imported = log.importJsonLines(exported).getOrThrow()
        assertTrue(log.verify(imported).valid)
        val tampered =
            imported.mapIndexed { index, entry ->
                if (index == 1) entry.copy(outcome = AuditOutcome.ALLOWED) else entry
            }
        val check = log.verify(tampered)
        assertFalse(check.valid)
        assertEquals(2L, check.firstBrokenSequence)
        val summary = log.summarize("acc_1", 0, Long.MAX_VALUE)
        assertEquals(2, summary.total)
        assertEquals(1, summary.deniedCount)
        assertEquals(3L, summary.totalCostUnits)
    }

    @Test
    fun `audit archive keeps a verifiable anchor`() {
        val log = AuditLog()
        repeat(5) { i ->
            log.append(
                AuditAppendRequest(
                    atMs = now + i * 1_000,
                    accountId = "acc_1",
                    principalId = "agent_1",
                    principalKind = PrincipalKind.AI_AGENT,
                    grantId = "g1",
                    toolName = "projects.list",
                    outcome = AuditOutcome.ALLOWED,
                    riskTier = RiskTier.READ,
                    arguments = JsonObject.EMPTY,
                ),
            )
        }
        val archive = log.archiveBefore(now + 3_000)
        assertEquals(3, archive.archived.size)
        assertEquals(2, archive.remaining)
        assertTrue(log.verifyFromAnchor(archive.anchorHash, 3).valid)
    }

    @Test
    fun `approval quorum expiry and separation of duties`() {
        val store = ApprovalStore()
        val approval =
            store.create(
                accountId = "acc_1",
                requestedBy = "agent_1",
                requestedByKind = PrincipalKind.AI_AGENT,
                toolName = "account.update",
                arguments = jObj("name" to jStr("X")),
                effects = emptyList(),
                costUnits = 1,
                riskTier = RiskTier.ADMIN,
                reason = "admin change",
                nowMs = now,
                expiryMs = 60_000,
                quorum = 2,
            )
        assertFalse(store.decide("acc_1", approval.id, "agent_1", true, "", now).isOk)
        val first = store.decide("acc_1", approval.id, "human_1", true, "", now).getOrThrow()
        assertEquals(ApprovalStatus.PENDING, first.statusAt(now))
        assertFalse(store.decide("acc_1", approval.id, "human_1", true, "", now).isOk)
        val second = store.decide("acc_1", approval.id, "human_2", true, "", now).getOrThrow()
        assertEquals(ApprovalStatus.APPROVED, second.statusAt(now))
        assertTrue(
            store.consume("acc_1", approval.id, "account.update", jObj("name" to jStr("X")), now).isOk,
        )
        // Consumed approvals cannot execute twice.
        assertFalse(
            store.consume("acc_1", approval.id, "account.update", jObj("name" to jStr("X")), now).isOk,
        )

        val expiring =
            store.create(
                accountId = "acc_1",
                requestedBy = "agent_1",
                requestedByKind = PrincipalKind.AI_AGENT,
                toolName = "videos.delete",
                arguments = JsonObject.EMPTY,
                effects = emptyList(),
                costUnits = 1,
                riskTier = RiskTier.DESTRUCTIVE,
                reason = "delete",
                nowMs = now,
                expiryMs = 1_000,
                quorum = 1,
            )
        assertEquals(ApprovalStatus.EXPIRED, expiring.statusAt(now + 2_000))
        assertFalse(store.decide("acc_1", expiring.id, "human_1", true, "", now + 2_000).isOk)
    }

    @Test
    fun `skill generation reflects grant visibility`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val viewer =
            Grant.forRole(
                "g",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                Role.VIEWER,
                issuedAtMs = now - 1,
            )
        val skill = SkillGenerator.generate(executor.registry, viewer, now)
        assertTrue("videos.list" in skill)
        assertFalse("publish.now" in skill)
        assertTrue("dryRun" in skill)
        val manifest = SkillGenerator.manifest(executor.registry, viewer, now)
        assertTrue((manifest.long("toolCount") ?: 0) < executor.registry.size)
    }

    @Test
    fun `server profiles parse and reject bad config`() {
        assertTrue(ServerProfile.fromConfig(jObj("profile" to jStr("creator"))).isOk)
        assertFalse(ServerProfile.fromConfig(jObj("profile" to jStr("nope"))).isOk)
        assertFalse(
            ServerProfile
                .fromConfig(
                    jObj("profile" to jStr("ci"), "surprise" to jBool(true)),
                ).isOk,
        )
        val profile =
            ServerProfile
                .fromConfig(
                    jObj("profile" to jStr("read-only"), "samplingEnabled" to jBool(true)),
                ).getOrThrow()
        assertTrue(profile.sampling.enabled)
        assertEquals(Role.VIEWER, profile.defaultRole)
    }

    @Test
    fun `anomaly detection flags denial bursts`() {
        val log = AuditLog()
        repeat(12) {
            log.append(
                AuditAppendRequest(
                    atMs = now + it,
                    accountId = "acc_1",
                    principalId = "agent_1",
                    principalKind = PrincipalKind.AI_AGENT,
                    grantId = "g1",
                    toolName = "publish.now",
                    outcome = AuditOutcome.DENIED,
                    riskTier = RiskTier.PUBLISH,
                    arguments = JsonObject.EMPTY,
                ),
            )
        }
        val signals = AuditAnomalies.detect(log.all(), now, now + 1_000)
        assertTrue(signals.any { it.kind == "denial_burst" })
    }
}
