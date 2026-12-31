package com.rotalex.videostudio.core.engine.cli2

/**
 * Command dispatch: argv in, [Envelope] + exit code out. Handles help and
 * version, dry-run planning, destructive confirmation, idempotency keys,
 * list querying and every catalog command. The clock, environment, config
 * and confirmer are injected, so dispatch is fully deterministic in tests.
 */
data class DispatchResult(
    val envelope: Envelope,
    val exitCode: Int,
    val stdout: String,
    val stderr: String = "",
)

class Dispatcher(
    val service: FactoryService,
    val config: CliConfig = CliConfig(),
    val env: Map<String, String> = emptyMap(),
    val capabilities: TerminalCapabilities =
        CapabilityProbe.probe(emptyMap(), isTty = false),
    val clock: () -> Long = { 0L },
    val confirmer: (String) -> Boolean = { false },
    val root: CommandSpec = FactoryCommands.root(),
    val readFile: (String) -> String? = { null },
    val telemetry: LocalTelemetry = LocalTelemetry(false),
) {
    val history = CommandHistory()
    private val idempotencyStore = LinkedHashMap<String, DispatchResult>()
    private var configValues: MutableMap<String, String> =
        LinkedHashMap(config.values)

    fun execute(argv: List<String>): DispatchResult {
        val started = clock()
        val result = executeInner(argv)
        telemetry.record(
            result.envelope.command,
            result.exitCode,
            clock() - started,
        )
        history.record(
            argv.joinToString(" "),
            clock(),
            result.exitCode,
            configValues["account"] ?: "",
            clock() - started,
        )
        return result
    }

    private fun executeInner(rawArgv: List<String>): DispatchResult {
        // User aliases expand before parsing; built-ins only apply when
        // the word is not a real command (queue/stats are real groups).
        val userAliases = Aliases.fromConfig(CliConfig(configValues))
        val aliases =
            Aliases.builtin.filterKeys { name ->
                root.child(name) == null
            } + userAliases
        val argv =
            when (val expansion = Aliases.expand(rawArgv, aliases)) {
                is Aliases.Expansion.Ok -> expansion.argv
                is Aliases.Expansion.Err -> return result(
                    Envelope.failure(rawArgv.joinToString(" "), expansion.error),
                    extractFormat(rawArgv),
                )
            }
        val parserOptions =
            ParserOptions(
                env = env,
                config = configValues,
                version = FactoryCommands.VERSION,
            )
        return when (val parsed = CliParser.parse(root, argv, parserOptions)) {
            is ParseResult.Version -> {
                val text = "${FactoryCommands.BINARY} ${FactoryCommands.VERSION}"
                result(
                    Envelope.success(
                        "version",
                        jsonObj {
                            "name" to FactoryCommands.BINARY
                            "version" to FactoryCommands.VERSION
                        },
                    ),
                    OutputFormat.HUMAN,
                    stdoutOverride = text,
                )
            }
            is ParseResult.Help -> {
                val text =
                    HelpRenderer.render(
                        parsed.path,
                        parsed.spec,
                        capabilities.width,
                        capabilities.shouldColor(ColorMode.AUTO),
                    )
                result(
                    Envelope.success(
                        parsed.path.joinToString(" ") + " --help",
                        JsonValue.Str(text),
                    ),
                    OutputFormat.HUMAN,
                    stdoutOverride = text,
                )
            }
            is ParseResult.Failure -> {
                val error = ErrorCatalog.enrich(parsed.error)
                val format = extractFormat(argv)
                val usage =
                    parsed.spec?.let {
                        "\n" + HelpRenderer.usageLine(parsed.path, it)
                    } ?: ""
                result(
                    Envelope.failure(parsed.path.joinToString(" "), error),
                    format,
                    stderrSuffix = usage,
                )
            }
            is ParseResult.Success -> dispatch(parsed.parsed)
        }
    }

    private fun extractFormat(argv: List<String>): OutputFormat {
        val idx = argv.indexOfFirst { it == "--format" || it == "-f" }
        val raw =
            when {
                idx >= 0 -> argv.getOrNull(idx + 1)
                else ->
                    argv
                        .firstOrNull { it.startsWith("--format=") }
                        ?.substringAfter('=')
            }
        return raw?.let { OutputFormat.parse(it) } ?: OutputFormat.HUMAN
    }

    private fun result(
        envelope: Envelope,
        format: OutputFormat,
        stdoutOverride: String? = null,
        stderrSuffix: String = "",
    ): DispatchResult {
        val colorMode =
            config["output.color"]
                ?.let { ColorMode.parse(it) } ?: ColorMode.AUTO
        val rendered =
            stdoutOverride ?: OutputRenderer.render(
                envelope,
                OutputRenderer.Options(
                    format,
                    color =
                        capabilities.shouldColor(colorMode) &&
                            format == OutputFormat.HUMAN,
                    width = capabilities.width,
                    tableStyle =
                        if (capabilities.unicode) {
                            TableStyle.UNICODE
                        } else {
                            TableStyle.ASCII
                        },
                ),
            )
        val exit =
            if (envelope.ok) {
                0
            } else {
                envelope.error?.exit?.code ?: 1
            }
        return if (envelope.ok) {
            DispatchResult(envelope, exit, rendered)
        } else {
            DispatchResult(
                envelope,
                exit,
                if (format == OutputFormat.HUMAN) "" else rendered,
                (if (format == OutputFormat.HUMAN) rendered else "") + stderrSuffix,
            )
        }
    }

    private fun dispatch(parsed: ParsedCommand): DispatchResult {
        val format = parsed.format()
        val command = parsed.commandName
        val warnings = parsed.warnings.toMutableList()

        // Idempotency: a repeated key returns the first result verbatim.
        val idempotencyKey = parsed.string("idempotency-key")
        if (idempotencyKey != null) {
            idempotencyStore["$command:$idempotencyKey"]?.let { return it }
        }

        if (parsed.spec.destructive &&
            !parsed.flag("yes") &&
            !parsed.flag("dry-run")
        ) {
            val question = "Run '$command'? This cannot be undone."
            val confirmed =
                if (parsed.flag("no-input")) {
                    false
                } else {
                    confirmer(question)
                }
            if (!confirmed) {
                val error =
                    ErrorCatalog.enrich(
                        CliError(
                            "confirmation-required",
                            "'$command' is destructive and was not confirmed",
                            exit = ExitCode.USAGE,
                        ),
                    )
                return result(Envelope.failure(command, error, warnings), format)
            }
        }

        if (parsed.flag("dry-run") && parsed.spec.mutating) {
            val plan = dryRunPlan(parsed)
            return result(Envelope.success(command, plan, warnings), format)
        }

        val outcome =
            try {
                route(parsed)
            } catch (e: CliException) {
                ServiceResult.Err(ErrorCatalog.enrich(e.error))
            } catch (e: Exception) {
                ServiceResult.Err(
                    CliError(
                        "internal",
                        "internal error: ${e.message}",
                        exit = ExitCode.INTERNAL,
                    ),
                )
            }
        val dispatchResult =
            when (outcome) {
                is ServiceResult.Ok ->
                    result(
                        Envelope.success(
                            command,
                            outcome.value,
                            warnings,
                            meta = mapOf("durationMs" to JsonValue.Num(0)),
                        ),
                        format,
                    )
                is ServiceResult.Err ->
                    result(
                        Envelope.failure(
                            command,
                            ErrorCatalog.enrich(outcome.error),
                            warnings,
                        ),
                        format,
                    )
            }
        if (idempotencyKey != null && dispatchResult.envelope.ok) {
            idempotencyStore["$command:$idempotencyKey"] = dispatchResult
        }
        return dispatchResult
    }

    /** Human + machine readable plan for --dry-run; nothing is mutated. */
    fun dryRunPlan(parsed: ParsedCommand): JsonValue {
        val effects = mutableListOf<String>()
        val path = parsed.path.drop(1).joinToString(" ")
        effects.add(
            "would run: ${parsed.commandName}" +
                parsed.positionals.values
                    .flatten()
                    .joinToString("") { " $it" },
        )
        parsed.values.entries
            .filter { it.key !in GLOBAL_OPTION_NAMES }
            .forEach { (key, values) ->
                effects.add("  --$key = ${values.joinToString(",")}")
            }
        if (parsed.spec.destructive) effects.add("  destructive: requires --yes")
        if (path.startsWith("render enqueue")) {
            effects.add("  effect: video moves to queued, job enters the queue")
        }
        if (path.startsWith("publish")) {
            effects.add("  effect: post goes out immediately (approval permitting)")
        }
        if (path.startsWith("schedule add")) {
            effects.add("  effect: calendar entry created, conflicts checked")
        }
        return jsonObj {
            "dryRun" to true
            "command" to parsed.commandName
            "plan" to jsonArr(effects)
        }
    }

    // ---- routing helpers ----

    private fun accountRef(parsed: ParsedCommand): String? = parsed.string("account") ?: configValues["account"]

    private fun requireAccount(parsed: ParsedCommand): String =
        accountRef(parsed) ?: cliFail(
            "missing-option",
            "no account selected",
            "pass --account or set config account",
            ExitCode.USAGE,
        )

    private fun listOutcome(
        rows: List<JsonValue.Obj>,
        parsed: ParsedCommand,
        knownFields: Set<String>,
    ): ServiceResult<JsonValue> {
        val spec =
            ListQuery.Spec(
                filter = parsed.string("filter"),
                sort = parsed.string("sort"),
                fields = parsed.strings("fields"),
                page =
                    PageRequest(
                        limit = parsed.intOr("limit", 50),
                        offset = parsed.intOr("offset", 0),
                        cursor = parsed.string("cursor"),
                    ),
            )
        return when (val outcome = ListQuery.run(rows, spec, knownFields)) {
            is ListQuery.Outcome.Ok -> ok(ListQuery.pageToJson(outcome.page))
            is ListQuery.Outcome.Err -> ServiceResult.Err(outcome.error)
        }
    }

    private fun fieldsOf(rows: List<JsonValue.Obj>): Set<String> = rows.flatMap { it.fields.keys }.toSet()

    private fun <T> ServiceResult<T>.toJson(f: (T) -> JsonValue): ServiceResult<JsonValue> = map(f)

    private fun route(parsed: ParsedCommand): ServiceResult<JsonValue> {
        val path = parsed.path.drop(1).joinToString(" ")
        return when (path) {
            // ---- accounts ----
            "account list" ->
                service
                    .listAccounts()
                    .toJson { accounts ->
                        val rows = accounts.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "account show" ->
                service
                    .getAccount(parsed.arg("account")!!)
                    .toJson { it.toJson() }
            "account create" ->
                service
                    .createAccount(
                        parsed.arg("slug")!!,
                        parsed.stringOr("name", ""),
                        AccountPlan.parse(parsed.stringOr("plan", "free")) ?: AccountPlan.FREE,
                    ).toJson { it.toJson() }
            "account update" ->
                service
                    .updateAccount(
                        parsed.arg("account")!!,
                        parsed.string("name"),
                        parsed.string("plan")?.let { AccountPlan.parse(it) },
                    ).toJson { it.toJson() }
            "account archive" ->
                service
                    .archiveAccount(parsed.arg("account")!!)
                    .toJson { it.toJson() }
            "account quota" -> {
                val ref = parsed.arg("account") ?: requireAccount(parsed)
                service.quota(ref).toJson { quota ->
                    val obj = quota.toJson() as JsonValue.Obj
                    val fields = LinkedHashMap(obj.fields)
                    fields["rows"] =
                        JsonValue.Arr(
                            quota.rows().map { (label, fraction, text) ->
                                jsonObj {
                                    "metric" to label
                                    "fraction" to fraction
                                    "usage" to text
                                    "bar" to Progress.bar(fraction, 16)
                                }
                            },
                        )
                    JsonValue.Obj(fields)
                }
            }
            "account member list" ->
                service
                    .listMembers(parsed.arg("account")!!)
                    .toJson { members ->
                        val rows = members.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "account member invite" ->
                service
                    .inviteMember(
                        parsed.arg("account")!!,
                        parsed.arg("email")!!,
                        MemberRole.parse(parsed.stringOr("role", "editor"))
                            ?: MemberRole.EDITOR,
                    ).toJson { it.toJson() }
            "account member remove" ->
                service
                    .removeMember(
                        parsed.arg("account")!!,
                        parsed.arg("email")!!,
                    ).toJson { it.toJson() }

            // ---- projects ----
            "project list" -> {
                val ref = requireAccount(parsed)
                service
                    .listProjects(ref)
                    .toJson { projects ->
                        val visible =
                            if (parsed.flag("archived")) {
                                projects
                            } else {
                                projects.filter { it.status != ProjectStatus.ARCHIVED }
                            }
                        val rows = visible.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            }
            "project show" ->
                service
                    .getProject(parsed.arg("project")!!)
                    .toJson { it.toJson() }
            "project create" -> {
                val created =
                    service.createProject(
                        requireAccount(parsed),
                        parsed.arg("slug")!!,
                        parsed.stringOr("name", ""),
                        parsed.stringOr("description", ""),
                        parsed.strings("tag"),
                    )
                val preset = parsed.string("preset")
                if (created is ServiceResult.Ok && preset != null) {
                    service
                        .updateProject(
                            created.value.slug,
                            null,
                            null,
                            null,
                            preset,
                            null,
                        ).toJson { it.toJson() }
                } else {
                    created.toJson { it.toJson() }
                }
            }
            "project update" ->
                service
                    .updateProject(
                        parsed.arg("project")!!,
                        parsed.string("name"),
                        parsed.string("description"),
                        parsed.string("status")?.let {
                            ProjectStatus.entries.firstOrNull { s -> s.name.equals(it, true) }
                        },
                        parsed.string("preset"),
                        if (parsed.has("tag")) parsed.strings("tag") else null,
                    ).toJson { it.toJson() }
            "project archive" ->
                service
                    .archiveProject(parsed.arg("project")!!)
                    .toJson { it.toJson() }
            "project duplicate" ->
                service
                    .duplicateProject(
                        parsed.arg("project")!!,
                        parsed.string("slug")!!,
                    ).toJson { it.toJson() }

            // ---- videos ----
            "video list" ->
                service
                    .listVideos(
                        parsed.string("project"),
                        accountRef(parsed),
                    ).toJson { videos ->
                        val status = parsed.string("status")
                        val visible =
                            if (status == null) {
                                videos
                            } else {
                                videos.filter { it.status.name.equals(status, true) }
                            }
                        val rows = visible.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "video show" ->
                service
                    .getVideo(parsed.arg("video")!!)
                    .toJson { it.toJson() }
            "video create" ->
                service
                    .createVideo(
                        parsed.string("project")!!,
                        parsed.arg("slug")!!,
                        parsed.stringOr("title", ""),
                        parsed.string("preset"),
                        parsed.string("template"),
                        parsed.durationMs("duration") ?: 45_000,
                        parsed.resolution("resolution") ?: Resolution.REEL,
                        parsed.double("fps") ?: 30.0,
                        parsed.stringOr("caption", ""),
                        parsed.strings("tag"),
                    ).toJson { it.toJson() }
            "video update" ->
                service
                    .updateVideo(
                        parsed.arg("video")!!,
                        parsed.string("title"),
                        parsed.string("caption"),
                        if (parsed.has("tag")) parsed.strings("tag") else null,
                        parsed.string("preset"),
                    ).toJson { it.toJson() }
            "video duplicate" ->
                service
                    .duplicateVideo(
                        parsed.arg("video")!!,
                        parsed.string("slug")!!,
                    ).toJson { it.toJson() }
            "video transition" -> {
                val target =
                    VideoStatus.entries.firstOrNull {
                        it.name.equals(parsed.arg("status"), true)
                    }
                        ?: return err(
                            "invalid-value",
                            "unknown status '${parsed.arg("status")}'",
                        )
                service
                    .transitionVideo(parsed.arg("video")!!, target)
                    .toJson { it.toJson() }
            }
            "video versions" ->
                service
                    .listVersions(parsed.arg("video")!!)
                    .toJson { versions ->
                        val rows = versions.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "video snapshot" ->
                service
                    .snapshotVersion(
                        parsed.arg("video")!!,
                        parsed.stringOr("note", ""),
                    ).toJson { it.toJson() }

            // ---- presets / templates / assets ----
            "preset list" ->
                service
                    .listPresets()
                    .toJson { presets ->
                        var visible = presets
                        parsed.string("family")?.let { family ->
                            visible = visible.filter { it.family == family }
                        }
                        if (parsed.has("builtin")) {
                            visible = visible.filter { it.builtin == parsed.flag("builtin") }
                        }
                        val rows = visible.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "preset show" ->
                service
                    .getPreset(parsed.arg("preset")!!)
                    .toJson { it.toJson() }
            "preset create" -> {
                val params =
                    parsed
                        .strings("param")
                        .mapNotNull { entry ->
                            val eq = entry.indexOf('=')
                            if (eq <= 0) {
                                null
                            } else {
                                entry.substring(0, eq) to entry.substring(eq + 1)
                            }
                        }.toMap()
                service
                    .createPreset(
                        requireAccount(parsed),
                        parsed.arg("slug")!!,
                        parsed.stringOr("name", ""),
                        parsed.stringOr("family", "custom"),
                        parsed.string("from"),
                        params,
                    ).toJson { it.toJson() }
            }
            "template list" ->
                service
                    .listTemplates(requireAccount(parsed))
                    .toJson { templates ->
                        val rows = templates.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "template create" ->
                service
                    .createTemplate(
                        requireAccount(parsed),
                        parsed.arg("slug")!!,
                        parsed.stringOr("name", ""),
                        parsed.string("preset")!!,
                        parsed.stringOr("caption-pattern", ""),
                        parsed.strings("tag"),
                    ).toJson { it.toJson() }
            "asset list" ->
                service
                    .listAssets(requireAccount(parsed))
                    .toJson { assets ->
                        val kind = parsed.string("kind")
                        val visible =
                            if (kind == null) {
                                assets
                            } else {
                                assets.filter { it.kind.name.equals(kind, true) }
                            }
                        val rows = visible.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "asset add" ->
                service
                    .addAsset(
                        requireAccount(parsed),
                        parsed.arg("path")!!,
                        parsed.bytes("size") ?: 0,
                    ).toJson { it.toJson() }
            "asset remove" ->
                service
                    .removeAsset(parsed.arg("asset")!!)
                    .toJson { it.toJson() }

            // ---- renders / queue ----
            "render enqueue" ->
                service
                    .enqueueRender(
                        parsed.arg("video")!!,
                        Priority.parse(parsed.stringOr("priority", "normal"))
                            ?: Priority.NORMAL,
                        parsed.intOr("workers", 2),
                    ).toJson { it.toJson(clock()) }
            "render list" ->
                service
                    .listRenders(accountRef(parsed))
                    .toJson { renders ->
                        val status = parsed.string("status")
                        val visible =
                            if (status == null) {
                                renders
                            } else {
                                renders.filter { it.status.name.equals(status, true) }
                            }
                        val rows = visible.map { it.toJson(clock()) as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "render show" ->
                service
                    .getRender(parsed.arg("render")!!)
                    .toJson { job ->
                        val obj = job.toJson(clock()) as JsonValue.Obj
                        val fields = LinkedHashMap(obj.fields)
                        fields["bar"] = JsonValue.Str(Progress.bar(job.fraction, 24))
                        JsonValue.Obj(fields)
                    }
            "render cancel" ->
                service
                    .cancelRender(parsed.arg("render")!!)
                    .toJson { it.toJson(clock()) }
            "render retry" ->
                service
                    .retryRender(parsed.arg("render")!!)
                    .toJson { it.toJson(clock()) }
            "render tick" ->
                service
                    .tickRenders(
                        parsed.long("frames") ?: 300,
                        parsed.intOr("concurrent", 2),
                    ).toJson { changed ->
                        jsonObj {
                            "advanced" to changed.size
                            "items" to JsonValue.Arr(changed.map { it.toJson(clock()) })
                        }
                    }
            "render watch" ->
                service
                    .listRenders(accountRef(parsed))
                    .toJson { renders ->
                        jsonObj {
                            "items" to
                                JsonValue.Arr(
                                    renders.map { job ->
                                        jsonObj {
                                            "id" to job.id
                                            "status" to job.status.name.lowercase()
                                            "progress" to Progress.bar(job.fraction, 20)
                                            "eta" to (
                                                job
                                                    .etaMs(clock())
                                                    ?.let { Validate.formatDurationMs(it) } ?: "-"
                                            )
                                        }
                                    },
                                )
                            "total" to renders.size
                        }
                    }
            "queue stats" ->
                service
                    .listRenders(accountRef(parsed))
                    .toJson { renders ->
                        jsonObj {
                            "total" to renders.size
                            for (status in RenderStatus.entries) {
                                put(
                                    status.name.lowercase(),
                                    renders.count { it.status == status },
                                )
                            }
                            for (priority in Priority.entries) {
                                put(
                                    "priority.${priority.name.lowercase()}",
                                    renders.count {
                                        it.priority == priority &&
                                            it.status == RenderStatus.QUEUED
                                    },
                                )
                            }
                        }
                    }
            "queue order" -> {
                val factory = service as? InMemoryFactory
                val ordered =
                    factory?.queueOrder()
                        ?: service
                            .listRenders(accountRef(parsed))
                            .valueOrNull()
                            ?.filter { it.status == RenderStatus.QUEUED }
                        ?: emptyList()
                val rows =
                    ordered.mapIndexed { idx, job ->
                        val obj = job.toJson(clock()) as JsonValue.Obj
                        val fields = LinkedHashMap<String, JsonValue>()
                        fields["position"] = JsonValue.Num(idx + 1)
                        fields.putAll(obj.fields)
                        JsonValue.Obj(fields)
                    }
                listOutcome(rows, parsed, fieldsOf(rows))
            }

            // ---- schedule / publish ----
            "schedule list" ->
                service
                    .listSchedule(requireAccount(parsed))
                    .toJson { entries ->
                        var visible = entries
                        parsed.string("platform")?.let { platform ->
                            visible = visible.filter { it.platform == platform }
                        }
                        parsed.string("from")?.let { from ->
                            visible = visible.filter { it.date >= from }
                        }
                        parsed.string("to")?.let { to ->
                            visible = visible.filter { it.date <= to }
                        }
                        val rows = visible.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "schedule add" -> {
                val cron = parsed.string("cron")
                val date = parsed.string("date")
                when {
                    cron != null ->
                        ok(
                            jsonObj {
                                "recurring" to true
                                "cron" to cron
                                "video" to parsed.arg("video")
                                "platform" to parsed.string("platform")
                                "note" to "cron schedules expand at publish time"
                            },
                        )
                    date == null ->
                        err(
                            "missing-option",
                            "schedule add needs --date or --cron",
                            exit = ExitCode.USAGE,
                        )
                    else ->
                        service
                            .schedule(
                                parsed.arg("video")!!,
                                parsed.string("platform")!!,
                                date,
                                parsed.string("time")?.let { Validate.parseTimeOfDay(it) }
                                    ?: 19 * 60,
                                parsed.stringOr("caption", ""),
                            ).toJson { it.toJson() }
                }
            }
            "schedule cancel" ->
                service
                    .cancelSchedule(parsed.arg("entry")!!)
                    .toJson { it.toJson() }
            "schedule calendar" ->
                service
                    .listSchedule(requireAccount(parsed))
                    .toJson { entries ->
                        val month = parsed.string("month")
                        val visible =
                            if (month == null) {
                                entries
                            } else {
                                entries.filter { it.date.startsWith(month) }
                            }
                        jsonObj {
                            "month" to (month ?: "all")
                            "items" to JsonValue.Arr(visible.map { it.toJson() })
                            "total" to visible.size
                            "byDay" to
                                JsonValue.Obj(
                                    LinkedHashMap(
                                        visible
                                            .groupBy { it.date }
                                            .entries
                                            .sortedBy { it.key }
                                            .associate { (day, dayEntries) ->
                                                Pair(day, JsonValue.Num(dayEntries.size))
                                            },
                                    ),
                                )
                        }
                    }
            "publish now" -> {
                val needsApproval =
                    parsed.flag("require-approval") ||
                        config.bool("publish.require-approval", true)
                if (needsApproval && !parsed.flag("yes")) {
                    err(
                        "confirmation-required",
                        "publishing requires approval (publish.require-approval)",
                        "re-run with --yes after reviewing the caption",
                        ExitCode.USAGE,
                    )
                } else {
                    service
                        .publishNow(
                            parsed.arg("video")!!,
                            parsed.string("platform")!!,
                            parsed.stringOr("caption", ""),
                        ).toJson { it.toJson() }
                }
            }
            "publish check" -> {
                val platform = parsed.stringOr("platform", "instagram")
                val caption = parsed.arg("caption")!!
                val problems = CaptionRules.validate(platform, caption)
                ok(
                    jsonObj {
                        "platform" to platform
                        "valid" to problems.isEmpty()
                        "length" to caption.length
                        "hashtags" to jsonArr(CaptionRules.hashtags(caption))
                        "mentions" to jsonArr(CaptionRules.mentions(caption))
                        "problems" to jsonArr(problems)
                    },
                )
            }
            "publish fit" -> {
                val platform = parsed.stringOr("platform", "threads")
                val fitted = CaptionRules.fit(platform, parsed.arg("caption")!!)
                ok(
                    jsonObj {
                        "platform" to platform
                        "caption" to fitted
                        "length" to fitted.length
                        "valid" to CaptionRules.validate(platform, fitted).isEmpty()
                    },
                )
            }

            // ---- analytics ----
            "analytics summary" ->
                service
                    .listMetrics(requireAccount(parsed))
                    .toJson { points ->
                        var visible = points
                        parsed.string("from")?.let { from ->
                            visible = visible.filter { it.date >= from }
                        }
                        parsed.string("to")?.let { to ->
                            visible = visible.filter { it.date <= to }
                        }
                        val groupBy = parsed.stringOr("group-by", "platform")
                        val rows = visible.map { it.toJson() as JsonValue.Obj }
                        val groups =
                            Aggregation.aggregate(
                                rows,
                                groupBy,
                                AggregateOp.SUM,
                                "views",
                            )
                        jsonObj {
                            "groupBy" to groupBy
                            "totalViews" to visible.sumOf { it.views }
                            "totalInteractions" to visible.sumOf { it.interactions }
                            "items" to
                                JsonValue.Arr(
                                    groups.map { group ->
                                        jsonObj {
                                            "group" to group.key
                                            "points" to group.count
                                            "views" to group.value.toLong()
                                        }
                                    },
                                )
                        }
                    }
            "analytics videos" ->
                service
                    .listMetrics(requireAccount(parsed))
                    .toJson { points ->
                        val byVideo = points.groupBy { it.videoId }
                        val rows =
                            byVideo.entries.map { (videoId, pts) ->
                                jsonObj {
                                    "videoId" to videoId
                                    "views" to pts.sumOf { it.views }
                                    "likes" to pts.sumOf { it.likes }
                                    "interactions" to pts.sumOf { it.interactions }
                                    "engagementRate" to
                                        if (pts.sumOf { it.views } == 0L) {
                                            0.0
                                        } else {
                                            pts.sumOf { it.interactions }.toDouble() /
                                                pts.sumOf { it.views }
                                        }
                                }
                            }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "analytics record" -> {
                val video = service.getVideo(parsed.arg("video")!!)
                when (video) {
                    is ServiceResult.Err -> video
                    is ServiceResult.Ok ->
                        service
                            .recordMetrics(
                                MetricPoint(
                                    video.value.id,
                                    video.value.accountId,
                                    parsed.stringOr("platform", "instagram"),
                                    parsed.string("date")!!,
                                    views = parsed.long("views") ?: 0,
                                    likes = parsed.long("likes") ?: 0,
                                    comments = parsed.long("comments") ?: 0,
                                    shares = parsed.long("shares") ?: 0,
                                    saves = parsed.long("saves") ?: 0,
                                ),
                            ).toJson { it.toJson() }
                }
            }
            "analytics trend" ->
                service
                    .listMetrics(requireAccount(parsed))
                    .toJson { points ->
                        val byDate =
                            points
                                .groupBy { it.date }
                                .entries
                                .sortedBy { it.key }
                                .takeLast(parsed.intOr("days", 30))
                        val values =
                            byDate.map {
                                it.value.sumOf { p -> p.views }.toDouble()
                            }
                        jsonObj {
                            "sparkline" to Progress.sparkline(values)
                            "chart" to
                                jsonArr(
                                    Progress.barChart(
                                        byDate.map {
                                            Pair(
                                                it.key,
                                                it.value.sumOf { p -> p.views }.toDouble(),
                                            )
                                        },
                                    ),
                                )
                            "items" to
                                JsonValue.Arr(
                                    byDate.map { (date, pts) ->
                                        jsonObj {
                                            "date" to date
                                            "views" to pts.sumOf { it.views }
                                        }
                                    },
                                )
                        }
                    }

            // ---- cache / config / auth ----
            "cache stats" -> service.cacheStats()
            "cache clear" -> service.clearCache(parsed.durationMs("older-than"))
            "config show" ->
                ok(
                    if (parsed.flag("sources")) {
                        jsonObj {
                            "items" to
                                JsonValue.Arr(
                                    CliConfig(configValues, config.sources).entries().map { e ->
                                        jsonObj {
                                            "key" to e.key
                                            "value" to
                                                if (CliConfig.isSecretKey(e.key)) {
                                                    "***"
                                                } else {
                                                    e.value
                                                }
                                            "source" to e.source.name.lowercase()
                                        }
                                    },
                                )
                        }
                    } else {
                        CliConfig(configValues).toJson(redactSecrets = true)
                    },
                )
            "config get" -> {
                val key = parsed.arg("key")!!
                val value = configValues[key]
                if (value == null) {
                    err(
                        "not-found",
                        "config key '$key' is not set",
                        "list keys: vs config schema",
                        ExitCode.NOT_FOUND,
                    )
                } else {
                    ok(
                        jsonObj {
                            "key" to key
                            "value" to if (CliConfig.isSecretKey(key)) "***" else value
                        },
                    )
                }
            }
            "config set" -> {
                val key = parsed.arg("key")!!
                val value = parsed.arg("value")!!
                val problems =
                    ConfigSchema
                        .validate(mapOf(key to value))
                        .filter { !it.startsWith("unknown") }
                if (problems.isNotEmpty()) {
                    err("invalid-value", problems.joinToString("; "))
                } else {
                    configValues[key] = value
                    ok(
                        jsonObj {
                            "key" to key
                            "value" to if (CliConfig.isSecretKey(key)) "***" else value
                            "fileContent" to ConfigParser.serialize(configValues)
                        },
                    )
                }
            }
            "config unset" -> {
                val key = parsed.arg("key")!!
                val removed = configValues.remove(key)
                if (removed == null) {
                    err(
                        "not-found",
                        "config key '$key' is not set",
                        exit = ExitCode.NOT_FOUND,
                    )
                } else {
                    ok(
                        jsonObj {
                            "key" to key
                            "removed" to true
                            "fileContent" to ConfigParser.serialize(configValues)
                        },
                    )
                }
            }
            "config path" -> {
                val home = env["HOME"] ?: "~"
                val paths = CliPaths.resolve(home, env, env["OS"] ?: "linux")
                ok(
                    jsonObj {
                        "configDir" to paths.configDir
                        "configFile" to paths.configFile
                        "dataDir" to paths.dataDir
                        "cacheDir" to paths.cacheDir
                        "historyFile" to paths.historyFile
                        "auditFile" to paths.auditFile
                    },
                )
            }
            "config validate" -> {
                val problems = ConfigSchema.validate(configValues)
                ok(
                    jsonObj {
                        "valid" to problems.isEmpty()
                        "problems" to jsonArr(problems)
                        "keys" to configValues.size
                    },
                )
            }
            "config schema" -> {
                val rows =
                    ConfigSchema.keys.map { spec ->
                        jsonObj {
                            "key" to spec.key
                            "type" to spec.type.name.lowercase()
                            "default" to (spec.default ?: "")
                            "help" to spec.help
                        }
                    }
                listOutcome(rows, parsed, fieldsOf(rows))
            }
            "auth status" ->
                ok(
                    jsonObj {
                        "authenticated" to (
                            configValues.containsKey("auth.token") ||
                                env.containsKey("VS_TOKEN")
                        )
                        "account" to (accountRef(parsed) ?: "")
                        "role" to (
                            (service as? InMemoryFactory)
                                ?.actorRole
                                ?.name
                                ?.lowercase() ?: "owner"
                        )
                    },
                )
            "auth login" -> {
                val token = parsed.string("token") ?: env["VS_TOKEN"]
                if (token.isNullOrBlank()) {
                    err(
                        "missing-option",
                        "no token given",
                        "pass --token or set VS_TOKEN",
                        ExitCode.USAGE,
                    )
                } else {
                    configValues["auth.token"] = token
                    parsed.string("account")?.let { configValues["account"] = it }
                    ok(
                        jsonObj {
                            "authenticated" to true
                            "account" to (accountRef(parsed) ?: "")
                        },
                    )
                }
            }
            "auth logout" -> {
                configValues.remove("auth.token")
                ok(jsonObj { "authenticated" to false })
            }

            // ---- operations ----
            "doctor" -> {
                val report =
                    DoctorChecks.run(
                        DoctorContext(
                            service,
                            CliConfig(configValues, config.sources),
                            capabilities,
                            accountRef(parsed),
                            nowMs = clock(),
                        ),
                    )
                if (parsed.flag("bundle")) {
                    ok(
                        SupportBundle.build(
                            service,
                            CliConfig(configValues, config.sources),
                            capabilities,
                            accountRef(parsed),
                            FactoryCommands.VERSION,
                            clock(),
                            env["HOME"],
                        ),
                    )
                } else if (parsed.format() == OutputFormat.HUMAN) {
                    ok(
                        JsonValue.Str(
                            report.renderHuman(
                                capabilities.shouldColor(ColorMode.AUTO),
                            ),
                        ),
                    )
                } else {
                    ok(report.toJson())
                }
            }
            "completion generate" -> {
                val shell = Shell.parse(parsed.arg("shell")!!)!!
                ok(JsonValue.Str(CompletionGenerator.generate(root, shell)))
            }
            "completion complete" -> {
                val engine =
                    CompletionEngine(root) { name ->
                        liveValues(name, parsed)
                    }
                val candidates = engine.complete(parsed.args("words"))
                ok(
                    jsonObj {
                        "items" to
                            JsonValue.Arr(
                                candidates.map { c ->
                                    jsonObj {
                                        "value" to c.value
                                        "description" to c.description
                                        "kind" to c.kind
                                    }
                                },
                            )
                        "total" to candidates.size
                    },
                )
            }
            "batch run", "batch plan" -> batchCommand(parsed, path)
            "mcp tools" -> {
                val tools = McpSurface.tools(root)
                val visible =
                    if (parsed.has("mutating")) {
                        tools.filter { it.mutating == parsed.flag("mutating") }
                    } else {
                        tools
                    }
                val rows = visible.map { it.toJson() }
                listOutcome(rows, parsed, fieldsOf(rows))
            }
            "mcp describe" -> {
                val name = parsed.arg("tool")!!
                val tool = McpSurface.tools(root).firstOrNull { it.name == name }
                if (tool == null) {
                    err(
                        "not-found",
                        "MCP tool '$name' not found",
                        "list them: vs mcp tools",
                        ExitCode.NOT_FOUND,
                    )
                } else {
                    ok(tool.toJson(detailed = true))
                }
            }
            "plugin list" -> {
                val rows =
                    LibraryResearch.all.map { lib ->
                        jsonObj {
                            "name" to lib.name
                            "coordinates" to lib.coordinates
                            "version" to lib.versionObserved
                            "license" to lib.license
                            "role" to lib.role
                            "recommended" to lib.recommended
                            "targets" to lib.targets.joinToString(",")
                        }
                    }
                listOutcome(rows, parsed, fieldsOf(rows))
            }
            "search" -> searchCommand(parsed)
            "export" -> {
                val factory = service as? InMemoryFactory
                if (factory != null) {
                    ok(factory.snapshot())
                } else {
                    ok(
                        jsonObj {
                            "accounts" to
                                JsonValue.Arr(
                                    (service.listAccounts().valueOrNull() ?: emptyList())
                                        .map { it.toJson() },
                                )
                        },
                    )
                }
            }
            "audit" ->
                service
                    .auditLog(parsed.intOr("limit", 50))
                    .toJson { entries ->
                        val rows = entries.map { it.toJson() as JsonValue.Obj }
                        listOutcome(rows, parsed, fieldsOf(rows)).valueOrNull()
                            ?: JsonValue.Null
                    }.unwrapList(parsed)
            "tui" -> tuiCommand(parsed)
            "demo" -> {
                val factory =
                    service as? InMemoryFactory
                        ?: return err(
                            "not-implemented",
                            "demo needs the in-memory factory",
                        )
                factory.seedDemo()
                val state = TuiState()
                state.resize(capabilities.width.coerceAtLeast(80), 30)
                TuiData.populate(
                    state,
                    service,
                    "hazlo-ahora",
                    CliConfig(configValues),
                )
                ok(
                    JsonValue.Str(
                        TuiRenderer.render(state).toPlainText(),
                    ),
                )
            }
            "recipe plan", "recipe apply" -> {
                val platforms =
                    parsed
                        .strings("platform")
                        .ifEmpty { listOf("instagram") }
                val presets =
                    parsed
                        .strings("preset")
                        .ifEmpty { listOf("story-arc") }
                val plan =
                    try {
                        RecipeGenerator.generate(
                            RecipeGenerator.Spec(
                                projectSlug = parsed.string("project")!!,
                                startDate = parsed.string("from")!!,
                                days = parsed.intOr("days", 30),
                                perDay = parsed.intOr("per-day", 3),
                                platforms = platforms,
                                presets = presets,
                                topics = parsed.strings("topic"),
                                tags = parsed.strings("tag"),
                            ),
                        )
                    } catch (e: IllegalArgumentException) {
                        return err("invalid-value", e.message ?: "invalid recipe")
                    }
                when {
                    path == "recipe apply" ->
                        ok(RecipeGenerator.apply(plan, service))
                    parsed.flag("script") -> ok(JsonValue.Str(plan.toBatchScript()))
                    else -> ok(plan.toJson())
                }
            }
            "import plan", "import apply" -> {
                val kind =
                    ImportKind.entries.first {
                        it.name.equals(parsed.arg("kind"), true)
                    }
                val text =
                    readFile(parsed.arg("file")!!)
                        ?: return err(
                            "not-found",
                            "import file '${parsed.arg("file")}' not found",
                            exit = ExitCode.NOT_FOUND,
                        )
                val document =
                    try {
                        Csv.parse(text)
                    } catch (e: Csv.CsvException) {
                        return err(
                            "invalid-csv",
                            e.message ?: "csv error",
                            exit = ExitCode.USAGE,
                        )
                    }
                val account = requireAccount(parsed)
                val plan = Importer.plan(kind, document, service, account)
                if (path == "import apply") {
                    if (plan.errors > 0 && plan.creates == 0) {
                        err(
                            "invalid-import",
                            "nothing importable: ${plan.errors} row error(s)",
                            "run vs import plan to see the problems",
                        )
                    } else {
                        ok(Importer.apply(plan, service, account))
                    }
                } else {
                    ok(plan.toJson())
                }
            }
            "history list" -> {
                val rows =
                    history
                        .recent(
                            parsed.intOr("limit", 20),
                            parsed.string("contains"),
                        ).map { it.toJson() as JsonValue.Obj }
                listOutcome(rows, parsed, fieldsOf(rows))
            }
            "history stats" -> ok(history.stats())
            "alias list" -> {
                val user = Aliases.fromConfig(CliConfig(configValues))
                val rows =
                    (Aliases.builtin + user)
                        .entries
                        .sortedBy { it.key }
                        .map { (name, body) ->
                            jsonObj {
                                "name" to name
                                "expansion" to body
                                "source" to if (name in user) "config" else "builtin"
                            }
                        }
                listOutcome(rows, parsed, fieldsOf(rows))
            }
            "alias check" -> {
                val user = Aliases.fromConfig(CliConfig(configValues))
                val problems = Aliases.validate(user, root)
                ok(
                    jsonObj {
                        "valid" to problems.isEmpty()
                        "problems" to jsonArr(problems)
                        "aliases" to user.size
                    },
                )
            }
            "version" ->
                ok(
                    jsonObj {
                        "name" to FactoryCommands.BINARY
                        "version" to FactoryCommands.VERSION
                        "libraries" to LibraryResearch.recommendation()
                    },
                )
            else ->
                err(
                    "not-implemented",
                    "command '${parsed.commandName}' is declared but not wired",
                    exit = ExitCode.INTERNAL,
                )
        }
    }

    /**
     * List routes build their page inside `toJson`; when the page itself
     * failed (bad filter/cursor) the payload is Null and we re-run the
     * query to surface the real error instead of an empty success.
     */
    private fun ServiceResult<JsonValue>.unwrapList(parsed: ParsedCommand): ServiceResult<JsonValue> =
        when {
            this is ServiceResult.Err -> this
            this is ServiceResult.Ok && value == JsonValue.Null -> {
                // Re-validate the filter to produce the precise error.
                val filter = parsed.string("filter")
                val cursor = parsed.string("cursor")
                when {
                    filter != null ->
                        try {
                            FilterParser.parse(filter)
                            err(
                                "invalid-filter",
                                "filter matched no known fields",
                                exit = ExitCode.USAGE,
                            )
                        } catch (e: FilterParseException) {
                            err(
                                "invalid-filter",
                                "invalid --filter: ${e.message} (position ${e.position})",
                                exit = ExitCode.USAGE,
                            )
                        }
                    cursor != null ->
                        err(
                            "invalid-cursor",
                            "cursor does not match this query",
                            exit = ExitCode.USAGE,
                        )
                    else ->
                        ok(
                            jsonObj {
                                "items" to JsonValue.Arr(emptyList())
                                "total" to 0
                            },
                        )
                }
            }
            else -> this
        }

    private fun liveValues(
        name: String,
        parsed: ParsedCommand,
    ): List<CompletionCandidate> {
        val account = accountRef(parsed)
        return when (name) {
            "project" ->
                account?.let {
                    service
                        .listProjects(it)
                        .valueOrNull()
                        ?.map { p -> CompletionCandidate(p.slug, p.name, "project") }
                }
                    ?: emptyList()
            "video" ->
                service
                    .listVideos(accountRef = account)
                    .valueOrNull()
                    ?.map { v -> CompletionCandidate(v.slug, v.title, "video") }
                    ?: emptyList()
            "preset", "from" ->
                service
                    .listPresets()
                    .valueOrNull()
                    ?.map { p -> CompletionCandidate(p.slug, p.name, "preset") }
                    ?: emptyList()
            "account" ->
                service
                    .listAccounts()
                    .valueOrNull()
                    ?.map { a -> CompletionCandidate(a.slug, a.name, "account") }
                    ?: emptyList()
            else -> emptyList()
        }
    }

    private fun searchCommand(parsed: ParsedCommand): ServiceResult<JsonValue> {
        val query = parsed.arg("query")!!.lowercase()
        val kind = parsed.string("kind")
        val hits = mutableListOf<JsonValue.Obj>()

        fun consider(
            kindName: String,
            id: String,
            slug: String,
            text: String,
        ) {
            if (kind != null && kind != kindName) return
            val score =
                TextUtil.fuzzyScore(query, slug)
                    ?: if (text.lowercase().contains(query)) 1 else null
            if (score != null) {
                hits.add(
                    jsonObj {
                        "kind" to kindName
                        "id" to id
                        "slug" to slug
                        "text" to text
                        "score" to score
                    },
                )
            }
        }
        accountRef(parsed)?.let { account ->
            service.listProjects(account).valueOrNull()?.forEach {
                consider("project", it.id, it.slug, it.name + " " + it.description)
            }
            service.listTemplates(account).valueOrNull()?.forEach {
                consider("template", it.id, it.slug, it.name)
            }
        }
        service.listVideos(accountRef = accountRef(parsed)).valueOrNull()?.forEach {
            consider("video", it.id, it.slug, it.title + " " + it.caption)
        }
        service.listPresets().valueOrNull()?.forEach {
            consider("preset", it.id, it.slug, it.name + " " + it.family)
        }
        val sorted =
            hits.sortedByDescending {
                (it.fields["score"] as? JsonValue.Num)?.value ?: 0.0
            }
        return listOutcome(sorted, parsed, fieldsOf(sorted))
    }

    private fun batchCommand(
        parsed: ParsedCommand,
        path: String,
    ): ServiceResult<JsonValue> {
        val scriptPath = parsed.arg("script")!!
        val script =
            readFile(scriptPath)
                ?: return err(
                    "not-found",
                    "batch script '$scriptPath' not found",
                    "pass a readable path",
                    ExitCode.NOT_FOUND,
                )
        val nodes =
            try {
                BatchParser.parse(script)
            } catch (e: BatchParseException) {
                return err(
                    "invalid-batch",
                    e.message ?: "parse error",
                    exit = ExitCode.USAGE,
                )
            }
        val vars =
            parsed
                .strings("var")
                .mapNotNull { entry ->
                    val eq = entry.indexOf('=')
                    if (eq <= 0) null else entry.substring(0, eq) to entry.substring(eq + 1)
                }.toMap()
        if (path == "batch plan") {
            return ok(
                jsonObj {
                    "commands" to BatchParser.countCommands(nodes)
                    "plan" to jsonArr(BatchParser.plan(nodes))
                },
            )
        }
        val checkpointPath = parsed.string("checkpoint")
        val completed =
            checkpointPath
                ?.let { readFile(it) }
                ?.let { BatchRunner.checkpointFromJson(it) } ?: mutableSetOf()
        val runner =
            BatchRunner(
                runCommand = { argv ->
                    val inner = execute(argv)
                    inner.exitCode to inner.stdout.ifBlank { inner.stderr }
                },
                continueOnError = parsed.flag("continue-on-error"),
                completedKeys = completed,
            )
        val report = runner.run(nodes, vars)
        val payload = report.toJson() as JsonValue.Obj
        val fields = LinkedHashMap(payload.fields)
        if (checkpointPath != null) {
            fields["checkpoint"] =
                JsonValue.Str(
                    BatchRunner.checkpointToJson(completed),
                )
        }
        return if (report.failed == 0) {
            ok(JsonValue.Obj(fields))
        } else {
            ServiceResult.Err(
                CliError(
                    "batch-failed",
                    "${report.failed} batch step(s) failed",
                    "see steps in the report; resume with --checkpoint",
                    ExitCode.GENERIC,
                    mapOf("report" to Json.write(JsonValue.Obj(fields))),
                ),
            )
        }
    }

    private fun tuiCommand(parsed: ParsedCommand): ServiceResult<JsonValue> {
        val account =
            accountRef(parsed)
                ?: service
                    .listAccounts()
                    .valueOrNull()
                    ?.firstOrNull()
                    ?.slug
                ?: return err(
                    "not-found",
                    "no account to show in the TUI",
                    "create one first: vs account create <slug> or vs demo",
                    ExitCode.NOT_FOUND,
                )
        val state = TuiState(vimKeys = config.bool("tui.vim-keys", false))
        state.screen = TuiScreen.parse(parsed.stringOr("screen", "dashboard"))
            ?: TuiScreen.DASHBOARD
        state.resize(
            parsed.intOr("width", capabilities.width),
            parsed.intOr("height", capabilities.height),
        )
        TuiData.populate(state, service, account, CliConfig(configValues))
        val theme = TuiTheme.byName(config.stringOr("tui.theme", "dark"))
        val buffer = TuiRenderer.render(state, theme)
        return if (parsed.flag("snapshot") || !capabilities.isTty) {
            ok(JsonValue.Str(buffer.toPlainText()))
        } else {
            ok(
                jsonObj {
                    "screen" to state.screen.name.lowercase()
                    "account" to account
                    "note" to "interactive session is hosted by the terminal adapter"
                    "frame" to buffer.toPlainText()
                },
            )
        }
    }
}

/** MCP operation surface derived from the same spec tree. */
object McpSurface {
    data class Tool(
        val name: String,
        val command: String,
        val description: String,
        val mutating: Boolean,
        val destructive: Boolean,
        val parameters: List<String>,
    ) {
        fun toJson(detailed: Boolean = false): JsonValue.Obj =
            jsonObj {
                "name" to name
                "command" to command
                "description" to description
                "mutating" to mutating
                "destructive" to destructive
                "requiresApproval" to (destructive || mutating)
                if (detailed) {
                    put("parameters", jsonArr(parameters))
                } else {
                    put("parameterCount", parameters.size)
                }
            }
    }

    fun tools(root: CommandSpec): List<Tool> =
        root
            .walk()
            .drop(1)
            .filter { !it.second.hidden && !it.second.isGroup }
            .filter { (path, _) ->
                path.getOrNull(1) !in setOf("tui", "completion", "demo")
            }.map { (path, spec) ->
                Tool(
                    name = path.drop(1).joinToString("."),
                    command = path.joinToString(" "),
                    description = spec.help,
                    mutating = spec.mutating,
                    destructive = spec.destructive,
                    parameters =
                        spec.args.map { "<${it.name}>" } +
                            spec.options.filter { !it.hidden }.map { it.longForm },
                )
            }.sortedBy { it.name }
}
