package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BatchAdaptersTest {
    @Test fun batchParseAndPlan() {
        val nodes =
            BatchParser.parse(
                """
                # plan de la semana
                set account = hazlo-ahora
                each day in 1..3
                  video create dia-${'$'}day --project reels
                  render enqueue dia-${'$'}day
                end
                if ${'$'}account == hazlo-ahora
                  echo listo
                else
                  echo otro
                end
                retry 3 render tick --frames 600
                """.trimIndent(),
            )
        assertEquals(4, nodes.size)
        assertEquals(7, BatchParser.countCommands(nodes)) // 3*2 + retry
        val plan = BatchParser.plan(nodes)
        assertTrue(plan.any { it.contains("each day in 1,2,3") })
        assertTrue(plan.any { it.startsWith("  video create") })
    }

    @Test fun batchParseErrors() {
        for (bad in listOf(
            "each day in 1..3\n  echo x", // unclosed
            "end", // stray end
            "set = value", // bad set
            "retry 99 render tick", // attempts out of range
            "if\n  echo x\nend", // empty condition
        )) {
            var threw = false
            try {
                BatchParser.parse(bad)
            } catch (e: BatchParseException) {
                threw = true
            }
            assertTrue(threw, "expected parse error for: $bad")
        }
    }

    @Test fun batchExecutionWithDispatcher() {
        val factory = InMemoryFactory(seed = 3)
        val dispatcher = Dispatcher(factory, confirmer = { true })
        dispatcher.execute(
            listOf(
                "account",
                "create",
                "hazlo",
                "--plan",
                "creator",
            ),
        )
        dispatcher.execute(listOf("project", "create", "reels", "-a", "hazlo"))
        val script =
            """
            set preset = story-arc
            each day in 1,2,3
              video create dia-${'$'}day --project reels --preset ${'$'}preset
            end
            if ${'$'}preset == story-arc
              echo ok
            else
              echo mal
            end
            """.trimIndent()
        val result =
            Dispatcher(
                factory,
                confirmer = { true },
                readFile = { path -> if (path == "plan.vsbatch") script else null },
            ).execute(listOf("batch", "run", "plan.vsbatch", "--format", "json"))
        assertEquals(0, result.exitCode, result.stdout + result.stderr)
        assertEquals(3, factory.listVideos().valueOrNull()!!.size)
        val data = (Json.parse(result.stdout) as JsonValue.Obj).obj("data")!!
        assertEquals(4L, data.long("succeeded")) // 3 creates + echo
        assertEquals(0L, data.long("failed"))
    }

    @Test fun batchStopsOnErrorAndResumesFromCheckpoint() {
        val calls = mutableListOf<String>()
        var failSecond = true
        val runner =
            BatchRunner(runCommand = { argv ->
                calls.add(argv.joinToString(" "))
                if (failSecond && argv.firstOrNull() == "second") {
                    1 to "boom"
                } else {
                    0 to "ok"
                }
            })
        val nodes = BatchParser.parse("first a\nsecond b\nthird c")
        val report = runner.run(nodes)
        assertEquals(1, report.failed)
        assertTrue(report.stoppedEarly)
        assertEquals(listOf("first a", "second b"), calls)

        // Resume: completed steps are skipped via the checkpoint.
        failSecond = false
        val checkpoint =
            BatchRunner.checkpointToJson(
                setOf("1:first a"),
            )
        val resumed =
            BatchRunner(
                runCommand = { argv ->
                    calls.add(argv.joinToString(" "))
                    0 to "ok"
                },
                completedKeys = BatchRunner.checkpointFromJson(checkpoint),
            )
        val second = resumed.run(nodes)
        assertEquals(1, second.skipped)
        assertEquals(2, second.succeeded)
        assertEquals(0, second.failed)
    }

    @Test fun batchRetryAndContinueOnError() {
        var attempts = 0
        val runner =
            BatchRunner(runCommand = {
                attempts++
                if (attempts < 3) 1 to "flaky" else 0 to "ok"
            })
        val report = runner.run(BatchParser.parse("retry 3 flaky cmd"))
        assertEquals(0, report.failed)
        assertEquals(3, report.steps[0].attempts)

        val continuing =
            BatchRunner(
                runCommand = { argv ->
                    if (argv.firstOrNull() == "bad") 1 to "no" else 0 to "ok"
                },
                continueOnError = true,
            )
        val continued =
            continuing.run(
                BatchParser.parse("bad one\ngood two\nbad three"),
            )
        assertEquals(2, continued.failed)
        assertEquals(1, continued.succeeded)
        assertFalse(continued.stoppedEarly)
    }

    @Test fun batchConditions() {
        val vars = mapOf("account" to "hazlo", "n" to "5")
        assertTrue(BatchCondition.evaluate("\$account == hazlo", vars))
        assertTrue(BatchCondition.evaluate("\$n > 3", vars))
        assertFalse(BatchCondition.evaluate("\$n < 3", vars))
        assertTrue(BatchCondition.evaluate("not \$account == otro", vars))
        assertTrue(BatchCondition.evaluate("exists account", vars))
        assertFalse(BatchCondition.evaluate("exists missing", vars))
        assertEquals("dia-5", BatchCondition.expand("dia-\$n", vars))
        assertEquals("dia-5", BatchCondition.expand("dia-\${n}", vars))
    }

    @Test fun helpRendering() {
        val root = FactoryCommands.root()
        val help = HelpRenderer.render(listOf("vs"), root, width = 80)
        assertTrue(help.contains("Usage: vs <command>"))
        assertTrue(help.contains("Factory:"))
        assertTrue(help.contains("account"))
        assertTrue(help.lines().all { TextUtil.displayWidth(it) <= 82 }, help)
        val leaf = root.find(listOf("render", "enqueue"))!!
        val leafHelp =
            HelpRenderer.render(
                listOf("vs", "render", "enqueue"),
                leaf,
                width = 72,
            )
        assertTrue(leafHelp.contains("--priority"))
        assertTrue(leafHelp.contains("urgent"))
        assertTrue(leafHelp.contains("Examples:"))
        assertTrue(leafHelp.contains("Global options:"))
    }

    @Test fun markdownAndManGeneration() {
        val root = FactoryCommands.root()
        val markdown = HelpRenderer.markdown(root, FactoryCommands.VERSION)
        assertTrue(markdown.contains("## `vs account`"))
        assertTrue(markdown.contains("### `vs render enqueue`"))
        assertTrue(markdown.contains("| `--priority` |"))
        val man =
            HelpRenderer.manPage(
                listOf("vs", "render", "enqueue"),
                root.find(listOf("render", "enqueue"))!!,
                FactoryCommands.VERSION,
            )
        assertTrue(man.contains(".TH VS-RENDER-ENQUEUE 1"))
        assertTrue(man.contains(".SH EXIT STATUS"))
        assertTrue(man.contains("130"))
    }

    @Test fun completionScripts() {
        val root = FactoryCommands.root()
        val bash = CompletionGenerator.generate(root, Shell.BASH)
        assertTrue(bash.contains("complete -F _vs vs"))
        assertTrue(bash.contains("\"render enqueue\""))
        val zsh = CompletionGenerator.generate(root, Shell.ZSH)
        assertTrue(zsh.startsWith("#compdef vs"))
        assertTrue(zsh.contains("'account:"))
        val fish = CompletionGenerator.generate(root, Shell.FISH)
        assertTrue(fish.contains("complete -c vs"))
        assertTrue(fish.contains("-l priority"))
        val ps = CompletionGenerator.generate(root, Shell.POWERSHELL)
        assertTrue(ps.contains("Register-ArgumentCompleter"))
    }

    @Test fun dynamicCompletion() {
        val root = FactoryCommands.root()
        val engine =
            CompletionEngine(root) { name ->
                if (name == "project") {
                    listOf(
                        CompletionCandidate("reels", "Reels", "project"),
                        CompletionCandidate("lab", "Lab", "project"),
                    )
                } else {
                    emptyList()
                }
            }
        assertTrue(
            engine
                .complete(listOf("pro"))
                .any { it.value == "project" },
        )
        assertTrue(
            engine
                .complete(listOf("project", ""))
                .any { it.value == "create" },
        )
        assertTrue(
            engine
                .complete(listOf("project", "list", "--"))
                .any { it.value == "--account" },
        )
        assertTrue(
            engine
                .complete(
                    listOf(
                        "video",
                        "create",
                        "dia-1",
                        "--project",
                        "re",
                    ),
                ).any { it.value == "reels" },
        )
        assertTrue(
            engine
                .complete(
                    listOf(
                        "account",
                        "create",
                        "x",
                        "--plan",
                        "",
                    ),
                ).any { it.value == "creator" },
        )
        assertTrue(
            engine
                .complete(
                    listOf(
                        "video",
                        "create",
                        "dia-1",
                        "--resolution=",
                    ),
                ).any { it.value == "--resolution=1080x1920" },
        )
        // Already-used non-multiple options disappear.
        val afterAccount =
            engine.complete(
                listOf("project", "list", "--account", "hazlo", "--"),
            )
        assertFalse(afterAccount.any { it.value == "--account" })
    }

    @Test fun capabilityProbe() {
        val tty =
            CapabilityProbe.probe(
                mapOf(
                    "TERM" to "xterm-256color",
                    "LANG" to "es_AR.UTF-8",
                    "COLUMNS" to "132",
                ),
                isTty = true,
            )
        assertEquals(256, tty.colorDepth)
        assertTrue(tty.unicode)
        assertEquals(132, tty.width)
        assertTrue(tty.shouldColor(ColorMode.AUTO))
        val noColor =
            CapabilityProbe.probe(
                mapOf("TERM" to "xterm-256color", "NO_COLOR" to "1"),
                isTty = true,
            )
        assertEquals(0, noColor.colorDepth)
        assertFalse(noColor.shouldColor(ColorMode.AUTO))
        assertTrue(noColor.shouldColor(ColorMode.ALWAYS))
        val ci =
            CapabilityProbe.probe(
                mapOf("TERM" to "xterm-256color", "CI" to "true"),
                isTty = true,
            )
        assertTrue(ci.isCi)
        assertFalse(ci.shouldColor(ColorMode.AUTO))
        val dumb = CapabilityProbe.probe(mapOf("TERM" to "dumb"), isTty = true)
        assertEquals(0, dumb.colorDepth)
        val trueColor =
            CapabilityProbe.probe(
                mapOf("COLORTERM" to "truecolor"),
                isTty = true,
            )
        assertEquals(16777216, trueColor.colorDepth)
    }

    @Test fun adapterMappings() {
        val root = FactoryCommands.root()
        val mapped = CliktMapping.mapCommand(root)
        assertEquals("vs", mapped.name)
        assertTrue(CliktMapping.countNodes(mapped) > 60)
        val render = mapped.children.first { it.name == "render" }
        val enqueue = render.children.first { it.name == "enqueue" }
        val priority = enqueue.options.first { "--priority" in it.names }
        assertTrue(priority.type.startsWith("choice("))
        val fake = FakeTerminalAdapter()
        val table =
            Table(
                listOf(TableColumn("a")),
                listOf(listOf("1")),
            )
        fake.renderTable(table, TableStyle.PLAIN, false, 40)
        fake.renderProgress(0.5, "render", 40)
        assertEquals(2, fake.calls.size)
        val tui = BuiltinTuiAdapter()
        assertTrue(tui.enter().contains("1049h"))
        assertTrue(tui.exit().contains("1049l"))
        val plan = KotterMapping.plan(TuiState())
        assertTrue(plan.screens.contains("Dashboard"))
    }

    @Test fun libraryResearchIsDeclared() {
        assertTrue(LibraryResearch.clikt.recommended)
        assertTrue(LibraryResearch.mordant.recommended)
        assertTrue(LibraryResearch.kotter.recommended)
        assertFalse(LibraryResearch.kotlinxCli.recommended)
        assertTrue(
            LibraryResearch.kotlinxCli.weaknesses
                .any { it.contains("obsolete") },
        )
        assertTrue(LibraryResearch.all.all { it.license == "Apache-2.0" })
        assertTrue(LibraryResearch.recommendation().contains("Clikt"))
    }

    @Test fun doctorFindings() {
        val factory = InMemoryFactory(seed = 2)
        val ctx =
            DoctorContext(
                factory,
                CliConfig(),
                CapabilityProbe.probe(emptyMap(), isTty = false),
                accountRef = null,
                nowMs = 0,
            )
        val report = DoctorChecks.run(ctx)
        assertTrue(report.findings.any { it.checkId == "account-selected" })
        assertTrue(report.checksRun >= 10)
        assertTrue(report.renderHuman().contains("doctor:"))

        factory.seedDemo()
        val healthy =
            DoctorChecks.run(
                DoctorContext(
                    factory,
                    CliConfig(mapOf("publish.require-approval" to "true")),
                    CapabilityProbe.probe(
                        mapOf(
                            "TERM" to "xterm-256color",
                            "LANG" to "en_US.UTF-8",
                        ),
                        isTty = true,
                    ),
                    accountRef = "hazlo-ahora",
                    nowMs = 0,
                ),
            )
        assertTrue(healthy.healthy, healthy.renderHuman())
    }

    @Test fun redaction() {
        val text =
            "token=abc123 mail me at jessica@example.com " +
                "Authorization: Bearer xyz.123 home is /home/jessica"
        val redacted = Redactor.redact(text, home = "/home/jessica")
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("jessica@example.com"))
        assertFalse(redacted.contains("/home/jessica"))
        assertTrue(redacted.contains("~"))
        val json =
            Redactor.redactJson(
                jsonObj {
                    "auth" to jsonObj { "token" to "s3cr3t" }
                    "name" to "hazlo"
                },
            )
        assertFalse(Json.write(json).contains("s3cr3t"))
    }

    @Test fun errorCatalogEnrichment() {
        val enriched = ErrorCatalog.enrich(CliError("not-found", "gone"))
        assertEquals(ExitCode.NOT_FOUND, enriched.exit)
        assertTrue(enriched.hint!!.isNotEmpty())
        val unknown = ErrorCatalog.enrich(CliError("weird", "hmm"))
        assertEquals(ExitCode.GENERIC, unknown.exit)
        assertTrue(ErrorCatalog.entries.all { it.remediation.isNotEmpty() })
    }

    @Test fun telemetryLocalOnly() {
        val off = LocalTelemetry(enabled = false)
        off.record("project list", 0, 10)
        assertEquals(0, (off.summary() as JsonValue.Obj).arr("items").size)
        val on = LocalTelemetry(enabled = true)
        repeat(10) { on.record("project list", 0, (it + 1) * 10L) }
        on.record("project list", 1, 500)
        val item = (on.summary() as JsonValue.Obj).arr("items")[0] as JsonValue.Obj
        assertEquals(11L, item.long("runs"))
        assertEquals(10L, item.long("ok"))
        assertEquals(1L, item.long("err"))
        assertTrue(item.long("p95Ms")!! >= item.long("p50Ms")!!)
    }

    @Test fun captionRules() {
        assertTrue(CaptionRules.validate("instagram", "hola #a #b").isEmpty())
        assertTrue(
            CaptionRules
                .validate("threads", "x".repeat(501))
                .isNotEmpty(),
        )
        assertTrue(
            CaptionRules
                .validate("myspace", "hola")
                .any { it.contains("unknown platform") },
        )
        val fitted = CaptionRules.fit("x", "palabra ".repeat(60) + "#tag")
        assertTrue(fitted.length <= 280)
        assertTrue(fitted.endsWith("#tag"))
        assertEquals(listOf("a", "b"), CaptionRules.hashtags("hola #a y #b"))
    }
}
