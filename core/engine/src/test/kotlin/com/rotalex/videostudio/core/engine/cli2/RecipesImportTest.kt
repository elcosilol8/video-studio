package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecipesImportTest {
    @Test fun dateMath() {
        assertEquals("2027-01-05", DateMath.addDays("2027-01-04", 1))
        assertEquals("2027-02-01", DateMath.addDays("2027-01-31", 1))
        assertEquals("2028-02-29", DateMath.addDays("2028-02-28", 1))
        assertEquals("2027-12-31", DateMath.addDays("2028-01-01", -1))
        assertEquals("2027-03-01", DateMath.addDays("2027-01-30", 30))
        // 2027-01-04 is a Monday.
        assertEquals(1, DateMath.weekday("2027-01-04"))
        assertEquals("monday", DateMath.weekdayName("2027-01-04"))
        assertEquals(0, DateMath.weekday("2027-01-03")) // Sunday
        assertEquals(7, DateMath.range("2027-01-01", "2027-01-07").size)
    }

    @Test fun recipePlanThirtyByThree() {
        val plan =
            RecipeGenerator.generate(
                RecipeGenerator.Spec(
                    projectSlug = "reels",
                    startDate = "2027-01-04",
                    days = 30,
                    perDay = 3,
                    platforms = listOf("instagram", "threads"),
                    presets = listOf("story-arc", "kinetic-type", "neon-night"),
                    topics = listOf("foco", "hábitos"),
                    tags = listOf("reel"),
                ),
            )
        assertEquals(90, plan.slots.size)
        assertEquals("dia-1-1", plan.slots.first().slug)
        assertEquals("dia-30-3", plan.slots.last().slug)
        assertEquals("2027-01-04", plan.slots.first().date)
        assertEquals("2027-02-02", plan.slots.last().date)
        // Presets and platforms rotate.
        assertEquals("story-arc", plan.slots[0].preset)
        assertEquals("kinetic-type", plan.slots[1].preset)
        assertEquals("threads", plan.slots[1].platform)
        // Captions fit their platform.
        for (slot in plan.slots) {
            assertTrue(
                CaptionRules
                    .validate(slot.platform, slot.caption)
                    .isEmpty(),
                slot.caption,
            )
        }
        val script = plan.toBatchScript()
        assertTrue(script.contains("video create dia-1-1"))
        assertTrue(script.contains("schedule add dia-30-3"))
        // The generated script must parse as a batch.
        val nodes = BatchParser.parse(script)
        assertEquals(180, BatchParser.countCommands(nodes))
    }

    @Test fun recipeSkipWeekends() {
        val plan =
            RecipeGenerator.generate(
                RecipeGenerator.Spec(
                    projectSlug = "reels",
                    startDate = "2027-01-01", // Friday
                    days = 5,
                    perDay = 1,
                    skipWeekdays = setOf(0, 6),
                ),
            )
        assertEquals(5, plan.slots.size)
        assertTrue(
            plan.slots.none {
                DateMath.weekday(it.date) in setOf(0, 6)
            },
        )
        assertEquals("2027-01-01", plan.slots[0].date)
        assertEquals("2027-01-04", plan.slots[1].date) // Monday
    }

    @Test fun recipeApplyThroughCli() {
        val factory = InMemoryFactory(seed = 4)
        val dispatcher = Dispatcher(factory, confirmer = { true })
        dispatcher.execute(
            listOf(
                "account",
                "create",
                "hazlo",
                "--plan",
                "studio",
            ),
        )
        dispatcher.execute(listOf("project", "create", "reels", "-a", "hazlo"))
        val planned =
            dispatcher.execute(
                listOf(
                    "recipe",
                    "plan",
                    "--project",
                    "reels",
                    "--from",
                    "2027-01-04",
                    "--days",
                    "7",
                    "--per-day",
                    "2",
                    "--format",
                    "json",
                ),
            )
        assertEquals(0, planned.exitCode, planned.stderr)
        val planData =
            (Json.parse(planned.stdout) as JsonValue.Obj)
                .obj("data")!!
        assertEquals(14L, planData.long("total"))
        assertEquals(0, factory.listVideos().valueOrNull()!!.size)

        val applied =
            dispatcher.execute(
                listOf(
                    "recipe",
                    "apply",
                    "--project",
                    "reels",
                    "--from",
                    "2027-01-04",
                    "--days",
                    "7",
                    "--per-day",
                    "2",
                    "--format",
                    "json",
                ),
            )
        assertEquals(0, applied.exitCode, applied.stderr)
        val data = (Json.parse(applied.stdout) as JsonValue.Obj).obj("data")!!
        assertEquals(14L, data.long("created"))
        assertEquals(14L, data.long("scheduled"))
        assertEquals(14, factory.listVideos().valueOrNull()!!.size)
        assertEquals(14, factory.listSchedule("hazlo").valueOrNull()!!.size)
    }

    @Test fun slotOptimizer() {
        val existing =
            listOf(
                ScheduleEntry(
                    "s1",
                    "v1",
                    "a1",
                    "instagram",
                    "2027-01-04",
                    9 * 60,
                ),
                ScheduleEntry(
                    "s2",
                    "v2",
                    "a1",
                    "instagram",
                    "2027-01-04",
                    13 * 60,
                ),
            )
        val suggestions =
            SlotOptimizer.suggest(
                existing,
                "2027-01-04",
                "instagram",
                count = 3,
            )
        assertEquals(3, suggestions.size)
        for (suggestion in suggestions) {
            for (taken in listOf(9 * 60, 13 * 60)) {
                assertTrue(kotlin.math.abs(suggestion - taken) >= 120)
            }
        }
    }

    @Test fun csvParsingQuoting() {
        val doc =
            Csv.parse(
                "slug,title,note\n" +
                    "dia-1,\"Hola, mundo\",\"dijo \"\"sí\"\"\"\n" +
                    "dia-2,Simple,\n" +
                    "dia-3,\"multi\nline\",x\n",
            )
        assertEquals(listOf("slug", "title", "note"), doc.headers)
        assertEquals(3, doc.rows.size)
        assertEquals("Hola, mundo", doc.rows[0]["title"])
        assertEquals("dijo \"sí\"", doc.rows[0]["note"])
        assertEquals("", doc.rows[1]["note"])
        assertEquals("multi\nline", doc.rows[2]["title"])
        val written = Csv.write(doc.headers, doc.rows)
        assertEquals(doc.rows, Csv.parse(written).rows)
    }

    @Test fun importPlanAndApply() {
        val factory = InMemoryFactory(seed = 6)
        factory.createAccount("hazlo", "Hazlo", AccountPlan.CREATOR)
        factory.createProject("hazlo", "reels", "Reels", "", emptyList())
        val csv =
            """
            slug,project,title,preset,duration
            dia-1,reels,Día 1,story-arc,45s
            dia-2,reels,Día 2,neon-night,30s
            dia-2,reels,Duplicado,story-arc,45s
            MAL SLUG,reels,Roto,story-arc,45s
            dia-5,no-existe,Huérfano,story-arc,45s
            """.trimIndent()
        val dispatcher =
            Dispatcher(
                factory,
                confirmer = { true },
                readFile = { if (it == "videos.csv") csv else null },
            )
        dispatcher.execute(listOf("config", "set", "account", "hazlo"))
        val planned =
            dispatcher.execute(
                listOf(
                    "import",
                    "plan",
                    "videos",
                    "videos.csv",
                    "--format",
                    "json",
                ),
            )
        assertEquals(0, planned.exitCode, planned.stderr)
        val plan = (Json.parse(planned.stdout) as JsonValue.Obj).obj("data")!!
        assertEquals(2L, plan.long("creates"))
        assertEquals(3L, plan.long("errors"))
        assertEquals(0, factory.listVideos().valueOrNull()!!.size)

        val applied =
            dispatcher.execute(
                listOf(
                    "import",
                    "apply",
                    "videos",
                    "videos.csv",
                    "--format",
                    "json",
                ),
            )
        assertEquals(0, applied.exitCode, applied.stderr)
        val data = (Json.parse(applied.stdout) as JsonValue.Obj).obj("data")!!
        assertEquals(2L, data.long("applied"))
        assertEquals(2, factory.listVideos().valueOrNull()!!.size)
    }

    @Test fun importMetricsAndMissingColumns() {
        val factory = InMemoryFactory(seed = 6)
        factory.seedDemo()
        val missing =
            Importer.plan(
                ImportKind.METRICS,
                Csv.parse("video,views\ndia-1,10"),
                factory,
                "hazlo-ahora",
            )
        assertEquals(1, missing.errors)
        assertTrue(missing.rows[0].summary.contains("date"))

        val doc =
            Csv.parse(
                "video,date,views,likes\ndia-1,2027-01-04,500,25",
            )
        val plan =
            Importer.plan(
                ImportKind.METRICS,
                doc,
                factory,
                "hazlo-ahora",
            )
        assertEquals(1, plan.creates)
        val applied = Importer.apply(plan, factory, "hazlo-ahora")
        assertEquals(1L, (applied as JsonValue.Obj).long("applied"))
    }

    @Test fun exportManifestAndCsv() {
        val factory = InMemoryFactory(seed = 6)
        factory.seedDemo()
        val snapshot = factory.snapshot()
        val manifest = Exporter.manifest(snapshot, "0.9.0", 1234) as JsonValue.Obj
        val sections =
            manifest
                .arr("sections")
                .map { (it as JsonValue.Obj).str("section") }
        assertTrue("videos" in sections)
        assertTrue(manifest.str("totalSha256")!!.length == 64)
        val csv = Exporter.sectionCsv(snapshot, "videos")!!
        assertTrue(csv.lines().first().contains("slug"))
        assertEquals(7, csv.lines().count { it.isNotEmpty() })
    }

    @Test fun historyFrecencyAndRedaction() {
        val history = CommandHistory(capacity = 100)
        val hour = 3_600_000L
        history.record("project list -a hazlo", 0, 0, "hazlo")
        history.record("project list -a hazlo", hour, 0, "hazlo")
        history.record("doctor", hour, 0, "hazlo")
        history.record("auth login --token s3cr3t", hour, 0, "hazlo")
        assertFalse(history.all().any { it.command.contains("s3cr3t") })
        val ranked = history.frecency(nowMs = 2 * hour)
        assertEquals("project list -a hazlo", ranked.first().first)
        assertEquals(
            listOf("project list -a hazlo"),
            history.searchPrefix("project"),
        )
        val stats = history.stats() as JsonValue.Obj
        assertEquals(4L, stats.long("total"))
        // Serialize/load round trip.
        val restored = CommandHistory()
        restored.load(history.serialize())
        assertEquals(history.size, restored.size)
    }

    @Test fun aliasesExpandAndValidate() {
        val aliases = mapOf("ls" to "project list", "mine" to "ls -a hazlo")
        val expanded =
            Aliases.expand(
                listOf("mine", "--format", "json"),
                aliases,
            )
        assertTrue(expanded is Aliases.Expansion.Ok)
        assertEquals(
            listOf(
                "project",
                "list",
                "-a",
                "hazlo",
                "--format",
                "json",
            ),
            (expanded as Aliases.Expansion.Ok).argv,
        )
        val cycle =
            Aliases.expand(
                listOf("a"),
                mapOf("a" to "b", "b" to "a"),
            )
        assertTrue(cycle is Aliases.Expansion.Err)
        val problems =
            Aliases.validate(
                mapOf("project" to "video list", "bad" to "frobnicate x"),
                FactoryCommands.root(),
            )
        assertEquals(2, problems.size)
        assertTrue(
            Aliases
                .validate(
                    mapOf("mine" to "project list -a hazlo"),
                    FactoryCommands.root(),
                ).isEmpty(),
        )
    }

    @Test fun aliasThroughDispatcher() {
        val factory = InMemoryFactory(seed = 6)
        factory.seedDemo()
        val dispatcher =
            Dispatcher(
                factory,
                config =
                    CliConfig(
                        mapOf(
                            "account" to "hazlo-ahora",
                            "alias.mine" to "video list -a hazlo-ahora",
                        ),
                    ),
            )
        val result = dispatcher.execute(listOf("mine", "--format", "json"))
        assertEquals(0, result.exitCode, result.stderr)
        val data = (Json.parse(result.stdout) as JsonValue.Obj).obj("data")!!
        assertEquals(6L, data.long("total"))
        val listed =
            dispatcher.execute(
                listOf(
                    "alias",
                    "list",
                    "--format",
                    "json",
                ),
            )
        assertEquals(0, listed.exitCode)
        val history =
            dispatcher.execute(
                listOf(
                    "history",
                    "list",
                    "--format",
                    "json",
                ),
            )
        assertEquals(0, history.exitCode, history.stderr)
    }

    @Test fun eventCoalescing() {
        val coalescer = EventCoalescer(minIntervalMs = 250)
        val emitted = mutableListOf<CliEvent>()
        for (tick in 0..10) {
            emitted.addAll(
                coalescer.offer(
                    CliEvent(
                        EventKind.PROGRESS,
                        tick * 100L,
                        "rnd_1",
                        fraction = tick / 10.0,
                    ),
                ),
            )
        }
        emitted.addAll(
            coalescer.offer(
                CliEvent(
                    EventKind.DONE,
                    1100,
                    "rnd_1",
                    fraction = 1.0,
                ),
            ),
        )
        // Progress at 0,300,600,900 + final 1.0 + done; rest coalesced.
        assertTrue(emitted.size <= 7, emitted.toString())
        assertEquals(EventKind.DONE, emitted.last().kind)
        assertTrue(coalescer.dropped > 0)
        val ndjson = emitted.joinToString("\n") { it.toNdjson() }
        assertEquals(emitted.size, CliEvent.parseNdjson(ndjson).size)
    }

    @Test fun renderEventTracker() {
        val tracker = RenderEventTracker()
        val queued =
            RenderJob(
                "rnd_1",
                "vid_1",
                "acc_1",
                status = RenderStatus.QUEUED,
                totalFrames = 100,
            )
        assertTrue(tracker.observe(listOf(queued), 0).isEmpty())
        val running =
            queued.copy(
                status = RenderStatus.RUNNING,
                progressFrames = 10,
            )
        val started = tracker.observe(listOf(running), 100)
        assertEquals(EventKind.STARTED, started.first().kind)
        val progress =
            tracker.observe(
                listOf(running.copy(progressFrames = 50)),
                200,
            )
        assertEquals(EventKind.PROGRESS, progress.first().kind)
        val done =
            tracker.observe(
                listOf(
                    running.copy(
                        status = RenderStatus.DONE,
                        progressFrames = 100,
                    ),
                ),
                300,
            )
        assertEquals(EventKind.DONE, done.first().kind)
        val summary =
            tracker.summary(
                listOf(
                    running.copy(
                        status = RenderStatus.DONE,
                        progressFrames = 100,
                    ),
                ),
            )
        assertEquals(1L, (summary as JsonValue.Obj).long("done"))
    }

    @Test fun logTail() {
        val tail = LogTail(capacity = 5)
        for (i in 1..8) tail.append("line $i")
        assertEquals(5, tail.size)
        assertEquals(listOf("line 7", "line 8"), tail.tail(2))
        assertEquals(listOf("line 8"), tail.tail(5, contains = "8"))
        val (since, offset) = tail.since(6)
        assertEquals(listOf("line 7", "line 8"), since)
        assertEquals(8L, offset)
    }

    @Test fun keymapResolve() {
        val result = Keymap.resolve("x=quit,space=open,bad=fly")
        assertEquals("quit", result.bindings["x"])
        assertEquals("open", result.bindings["space"])
        assertEquals(1, result.problems.size)
        assertTrue(result.problems[0].contains("fly"))
        assertEquals(
            "quit",
            Keymap.actionFor(
                result.bindings,
                KeyEvent.CharKey('x'),
            ),
        )
        assertEquals(
            "move-down",
            Keymap.actionFor(
                result.bindings,
                KeyEvent.Special(Key.DOWN),
            ),
        )
        assertTrue(Keymap.resolve(null).problems.isEmpty())
    }
}
