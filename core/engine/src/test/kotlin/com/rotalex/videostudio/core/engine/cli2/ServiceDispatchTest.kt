package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ServiceDispatchTest {
    private var now = 1_700_000_000_000L
    private lateinit var factory: InMemoryFactory
    private lateinit var dispatcher: Dispatcher

    @BeforeEach fun setUp() {
        now = 1_700_000_000_000L
        factory = InMemoryFactory(seed = 11, clock = { now })
        dispatcher =
            Dispatcher(
                factory,
                clock = { now },
                confirmer = { true },
            )
    }

    private fun run(vararg argv: String): DispatchResult = dispatcher.execute(argv.toList())

    private fun okJson(vararg argv: String): JsonValue.Obj {
        val result = run(*argv, "--format", "json")
        assertEquals(
            0,
            result.exitCode,
            "expected ok for ${argv.joinToString(" ")}: ${result.stderr} ${result.stdout}",
        )
        return (Json.parse(result.stdout) as JsonValue.Obj).obj("data")!!
    }

    private fun seedAccountProject() {
        assertEquals(
            0,
            run(
                "account",
                "create",
                "hazlo",
                "--plan",
                "creator",
            ).exitCode,
        )
        assertEquals(
            0,
            run(
                "project",
                "create",
                "reels",
                "-a",
                "hazlo",
                "--preset",
                "story-arc",
            ).exitCode,
        )
    }

    @Test fun fullFactoryFlow() {
        seedAccountProject()
        val video =
            okJson(
                "video",
                "create",
                "dia-1",
                "--project",
                "reels",
                "--title",
                "Día 1",
                "--duration",
                "45s",
                "--caption",
                "Hola #hazloahora",
                "--tag",
                "reel",
            )
        assertEquals("draft", video.str("status"))
        assertEquals("story-arc", video.str("preset")) // project default
        assertEquals(1350L, video.long("frames"))

        val job = okJson("render", "enqueue", "dia-1", "--priority", "high")
        assertEquals("queued", job.str("status"))
        val jobId = job.str("id")!!

        // Duplicate active render is a conflict.
        val dup = run("render", "enqueue", "dia-1")
        assertEquals(ExitCode.CONFLICT.code, dup.exitCode)

        val ticked = okJson("render", "tick", "--frames", "2000")
        assertEquals(1L, ticked.long("advanced"))
        val done = okJson("render", "show", jobId)
        assertEquals("done", done.str("status"))
        assertEquals("ready", okJson("video", "show", "dia-1").str("status"))

        val scheduled =
            okJson(
                "schedule",
                "add",
                "dia-1",
                "--platform",
                "instagram",
                "--date",
                "2027-01-04",
                "--time",
                "19:00",
            )
        assertEquals("scheduled", scheduled.str("status"))
        // Same slot again conflicts.
        assertEquals(
            ExitCode.CONFLICT.code,
            run(
                "schedule",
                "add",
                "dia-1",
                "--platform",
                "instagram",
                "--date",
                "2027-01-04",
                "--time",
                "19:10",
            ).exitCode,
        )

        val published =
            okJson(
                "publish",
                "now",
                "dia-1",
                "--platform",
                "threads",
                "--yes",
            )
        assertEquals("published", published.str("status"))
        assertEquals(
            "published",
            okJson("video", "show", "dia-1").str("status"),
        )
    }

    @Test fun quotasAndPermissions() {
        assertEquals(0, run("account", "create", "free-acc").exitCode)
        assertEquals(0, run("project", "create", "p1", "-a", "free-acc").exitCode)
        assertEquals(0, run("project", "create", "p2", "-a", "free-acc").exitCode)
        val third = run("project", "create", "p3", "-a", "free-acc")
        assertEquals(ExitCode.QUOTA.code, third.exitCode)
        assertTrue(third.stderr.contains("quota"))

        val viewerFactory = InMemoryFactory(seed = 1, actorRole = MemberRole.VIEWER)
        val viewer = Dispatcher(viewerFactory, confirmer = { true })
        val denied = viewer.execute(listOf("account", "create", "nope"))
        assertEquals(ExitCode.PERMISSION.code, denied.exitCode)
    }

    @Test fun memberLifecycle() {
        seedAccountProject()
        val invited =
            okJson(
                "account",
                "member",
                "invite",
                "hazlo",
                "editor@example.com",
                "--role",
                "editor",
            )
        assertEquals("editor", invited.str("role"))
        assertEquals(false, invited.bool("accepted"))
        val badEmail = run("account", "member", "invite", "hazlo", "nope")
        assertEquals(ExitCode.VALIDATION.code, badEmail.exitCode)
        val removed =
            okJson(
                "account",
                "member",
                "remove",
                "hazlo",
                "editor@example.com",
                "--yes",
            )
        assertEquals("editor@example.com", removed.str("email"))
    }

    @Test fun stateMachineRejectsIllegalTransitions() {
        seedAccountProject()
        run("video", "create", "dia-1", "--project", "reels")
        val illegal = run("video", "transition", "dia-1", "published")
        assertEquals(ExitCode.CONFLICT.code, illegal.exitCode)
        assertTrue(illegal.stderr.contains("queued"))
        assertEquals(0, run("video", "transition", "dia-1", "archived").exitCode)
        assertEquals(0, run("video", "transition", "dia-1", "draft").exitCode)
    }

    @Test fun renderQueueOrderAndRetry() {
        seedAccountProject()
        for (i in 1..3) run("video", "create", "dia-$i", "--project", "reels")
        run("render", "enqueue", "dia-1", "--priority", "low")
        run("render", "enqueue", "dia-2", "--priority", "urgent")
        now += 1000
        run("render", "enqueue", "dia-3", "--priority", "normal")
        val order = okJson("queue", "order")
        val items = order.arr("items").map { (it as JsonValue.Obj).str("videoId") }
        val videos = factory.listVideos().valueOrNull()!!
        val slugById = videos.associate { it.id to it.slug }
        assertEquals(
            listOf("dia-2", "dia-3", "dia-1"),
            items.map { slugById[it] },
        )

        val stats = okJson("queue", "stats")
        assertEquals(3L, stats.long("queued"))
        assertEquals(1L, stats.long("priority.urgent"))

        // Cancel + retry round trip.
        val firstJob = (order.arr("items")[0] as JsonValue.Obj).str("id")!!
        assertEquals(
            "cancelled",
            okJson("render", "cancel", firstJob, "--yes").str("status"),
        )
        val retried = okJson("render", "retry", firstJob)
        assertEquals("queued", retried.str("status"))
        assertEquals(2L, retried.long("attempt"))
    }

    @Test fun listFilteringSortingPaginationThroughCli() {
        seedAccountProject()
        for (i in 1..5) {
            run(
                "video",
                "create",
                "dia-$i",
                "--project",
                "reels",
                "--duration",
                "${30 + i * 5}s",
            )
        }
        val page =
            okJson(
                "video",
                "list",
                "--project",
                "reels",
                "--filter",
                "durationMs>=40000",
                "--sort",
                "-durationMs",
                "--limit",
                "2",
                "--fields",
                "slug,durationMs",
            )
        assertEquals(4L, page.long("total"))
        val items = page.arr("items").map { it as JsonValue.Obj }
        assertEquals("dia-5", items[0].str("slug"))
        assertEquals(setOf("slug", "durationMs"), items[0].fields.keys)
        val cursor = page.str("nextCursor")!!
        val next =
            okJson(
                "video",
                "list",
                "--project",
                "reels",
                "--filter",
                "durationMs>=40000",
                "--sort",
                "-durationMs",
                "--limit",
                "2",
                "--cursor",
                cursor,
            )
        assertEquals(2, next.arr("items").size)
        val badFilter = run("video", "list", "--filter", "stats=draft")
        assertEquals(ExitCode.USAGE.code, badFilter.exitCode)
    }

    @Test fun dryRunDoesNotMutate() {
        seedAccountProject()
        val plan =
            okJson(
                "video",
                "create",
                "dia-9",
                "--project",
                "reels",
                "--dry-run",
            )
        assertEquals(true, plan.bool("dryRun"))
        assertTrue(plan.arr("plan").isNotEmpty())
        assertEquals(
            ExitCode.NOT_FOUND.code,
            run("video", "show", "dia-9").exitCode,
        )
    }

    @Test fun destructiveNeedsConfirmation() {
        seedAccountProject()
        val noInput =
            Dispatcher(
                factory,
                clock = { now },
                confirmer = { true },
            )
        val refused =
            noInput.execute(
                listOf(
                    "project",
                    "archive",
                    "reels",
                    "--no-input",
                ),
            )
        assertEquals(ExitCode.USAGE.code, refused.exitCode)
        assertTrue(refused.stderr.contains("confirmation"))
        val confirmed =
            noInput.execute(
                listOf(
                    "project",
                    "archive",
                    "reels",
                    "--yes",
                ),
            )
        assertEquals(0, confirmed.exitCode)
    }

    @Test fun idempotencyKeyDedupes() {
        seedAccountProject()
        run("video", "create", "dia-1", "--project", "reels")
        val first =
            okJson(
                "render",
                "enqueue",
                "dia-1",
                "--idempotency-key",
                "abc-123",
            )
        val second =
            okJson(
                "render",
                "enqueue",
                "dia-1",
                "--idempotency-key",
                "abc-123",
            )
        assertEquals(first.str("id"), second.str("id"))
        assertEquals(1, factory.listRenders().valueOrNull()!!.size)
    }

    @Test fun captionRulesThroughCli() {
        val check =
            okJson(
                "publish",
                "check",
                "hola " + "x".repeat(600) + " #a #a",
                "--platform",
                "threads",
            )
        assertEquals(false, check.bool("valid"))
        assertTrue(check.arr("problems").size >= 2)
        val fitted =
            okJson(
                "publish",
                "fit",
                "palabra ".repeat(100) + "#hazloahora",
                "--platform",
                "threads",
            )
        assertEquals(true, fitted.bool("valid"))
        assertTrue(fitted.str("caption")!!.contains("#hazloahora"))
        assertTrue(fitted.long("length")!! <= 500)
    }

    @Test fun analyticsFlow() {
        seedAccountProject()
        run("video", "create", "dia-1", "--project", "reels")
        okJson(
            "analytics",
            "record",
            "dia-1",
            "--date",
            "2027-01-04",
            "--views",
            "1000",
            "--likes",
            "50",
            "--comments",
            "10",
            "--shares",
            "5",
            "--saves",
            "20",
        )
        okJson(
            "analytics",
            "record",
            "dia-1",
            "--date",
            "2027-01-05",
            "--platform",
            "threads",
            "--views",
            "200",
            "--likes",
            "30",
        )
        val summary = okJson("analytics", "summary", "-a", "hazlo")
        assertEquals(1200L, summary.long("totalViews"))
        assertEquals(115L, summary.long("totalInteractions"))
        val trend = okJson("analytics", "trend", "-a", "hazlo")
        assertTrue(trend.str("sparkline")!!.isNotEmpty())
        val videos = okJson("analytics", "videos", "-a", "hazlo")
        assertEquals(
            1200L,
            (videos.arr("items")[0] as JsonValue.Obj).long("views"),
        )
    }

    @Test fun configCommands() {
        val set = okJson("config", "set", "output.format", "json")
        assertEquals("json", set.str("value"))
        assertTrue(set.str("fileContent")!!.contains("format = \"json\""))
        assertEquals("json", okJson("config", "get", "output.format").str("value"))
        val invalid = run("config", "set", "output.format", "banana")
        assertEquals(ExitCode.VALIDATION.code, invalid.exitCode)
        val schema = okJson("config", "schema", "--limit", "100")
        assertTrue(schema.long("total")!! >= 15)
        val validate = okJson("config", "validate")
        assertNotNull(validate.bool("valid"))
        val path = okJson("config", "path")
        assertTrue(path.str("configFile")!!.endsWith("config.toml"))
    }

    @Test fun doctorAndBundle() {
        factory.seedDemo()
        val report = okJson("doctor", "-a", "hazlo-ahora")
        assertNotNull(report.bool("healthy"))
        assertTrue(report.long("checksRun")!! >= 10)
        val bundle = okJson("doctor", "-a", "hazlo-ahora", "--bundle")
        assertEquals(FactoryCommands.VERSION, bundle.str("version"))
        assertNotNull(bundle.obj("config"))
        assertNotNull(bundle.obj("doctor"))
        val human = run("doctor", "-a", "hazlo-ahora")
        assertTrue(human.stdout.contains("doctor:"))
    }

    @Test fun completionAndSearchAndMcp() {
        factory.seedDemo()
        val script = run("completion", "generate", "bash")
        assertEquals(0, script.exitCode)
        assertTrue(script.stdout.contains("complete -F _vs vs"))
        val candidates = okJson("completion", "complete", "video", "cr")
        val values =
            candidates
                .arr("items")
                .map { (it as JsonValue.Obj).str("value") }
        assertTrue("create" in values, values.toString())
        val search = okJson("search", "dia", "-a", "hazlo-ahora")
        assertTrue(search.long("total")!! >= 6)
        val tools = okJson("mcp", "tools", "--mutating", "--limit", "100")
        assertTrue(tools.long("total")!! > 10)
        val described = okJson("mcp", "describe", "render.enqueue")
        assertEquals(true, described.bool("mutating"))
        assertTrue(described.arr("parameters").isNotEmpty())
    }

    @Test fun tuiSnapshotAndDemo() {
        factory.seedDemo()
        val snapshot =
            run(
                "tui",
                "--snapshot",
                "--screen",
                "renders",
                "--width",
                "100",
                "--height",
                "24",
            )
        assertEquals(0, snapshot.exitCode, snapshot.stderr)
        assertTrue(snapshot.stdout.contains("Renders"))
        assertTrue(snapshot.stdout.contains("Dashboard"))
        val demoFactory = InMemoryFactory(seed = 5, clock = { now })
        val demo =
            Dispatcher(demoFactory, clock = { now })
                .execute(listOf("demo"))
        assertEquals(0, demo.exitCode, demo.stderr)
        assertTrue(demo.stdout.contains("video-studio"))
    }

    @Test fun helpVersionAndErrors() {
        val help = run("--help")
        assertEquals(0, help.exitCode)
        assertTrue(help.stdout.contains("Usage: vs"))
        assertTrue(help.stdout.contains("account"))
        val cmdHelp = run("render", "enqueue", "--help")
        assertTrue(cmdHelp.stdout.contains("--priority"))
        assertTrue(cmdHelp.stdout.contains("Examples:"))
        val version = run("--version")
        assertTrue(version.stdout.contains(FactoryCommands.VERSION))
        val unknown = run("frobnicate")
        assertEquals(ExitCode.USAGE.code, unknown.exitCode)
        assertTrue(unknown.stderr.contains("unknown command"))
        val notFound = run("video", "show", "nope", "--format", "json")
        assertEquals(ExitCode.NOT_FOUND.code, notFound.exitCode)
        val parsed = Json.parse(notFound.stdout) as JsonValue.Obj
        assertEquals(false, parsed.bool("ok"))
    }

    @Test fun humanTableOutput() {
        factory.seedDemo()
        val human = run("video", "list", "-a", "hazlo-ahora")
        assertEquals(0, human.exitCode, human.stderr)
        assertTrue(human.stdout.contains("dia-1"))
        assertTrue(human.stdout.contains("slug"))
        val csv = run("video", "list", "-a", "hazlo-ahora", "--format", "csv")
        assertTrue(
            csv.stdout
                .lines()
                .first()
                .contains("slug"),
        )
        val yaml = run("account", "show", "hazlo-ahora", "--format", "yaml")
        assertTrue(yaml.stdout.contains("slug: hazlo-ahora"))
    }

    @Test fun auditTrailRecordsMutations() {
        seedAccountProject()
        run("video", "create", "dia-1", "--project", "reels")
        val audit = okJson("audit", "--limit", "10")
        val actions =
            audit
                .arr("items")
                .map { (it as JsonValue.Obj).str("action") }
        assertTrue("account.create" in actions)
        assertTrue("video.create" in actions)
    }

    @Test fun exportSnapshot() {
        factory.seedDemo()
        val snapshot = okJson("export")
        assertEquals(1, snapshot.arr("accounts").size)
        assertEquals(6, snapshot.arr("videos").size)
        assertTrue(snapshot.arr("presets").size >= 10)
    }

    @Test fun publishApprovalGate() {
        seedAccountProject()
        run("video", "create", "dia-1", "--project", "reels")
        run("render", "enqueue", "dia-1")
        run("render", "tick", "--frames", "5000")
        // require-approval defaults on: without --yes it must refuse,
        // even though publish now is destructive and confirmer says yes.
        val refused = run("publish", "now", "dia-1", "--platform", "instagram")
        assertEquals(ExitCode.USAGE.code, refused.exitCode)
        assertTrue(refused.stderr.contains("approval"))
        assertEquals(
            0,
            run(
                "publish",
                "now",
                "dia-1",
                "--platform",
                "instagram",
                "--yes",
            ).exitCode,
        )
    }

    @Test fun versionsAndSnapshot() {
        seedAccountProject()
        run("video", "create", "dia-1", "--project", "reels")
        val snap = okJson("video", "snapshot", "dia-1", "--note", "antes del hook")
        assertEquals(2L, snap.long("number"))
        assertTrue(snap.str("contentHash")!!.isNotEmpty())
        val versions = okJson("video", "versions", "dia-1")
        assertEquals(2L, versions.long("total"))
    }
}
