package com.rotalex.videostudio.core.engine.cli2

/**
 * Diagnostics: `vs doctor` checks, the stable error catalog, redaction for
 * support bundles/logs, and local-only telemetry counters. Everything is
 * computed from injected state; doctor never phones home.
 */
data class DoctorFinding(
    val checkId: String,
    val severity: Severity,
    val message: String,
    val hint: String? = null,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "check" to checkId
            "severity" to severity.name.lowercase()
            "message" to message
            putIf("hint", hint)
        }
}

data class DoctorContext(
    val service: FactoryService,
    val config: CliConfig,
    val capabilities: TerminalCapabilities,
    val accountRef: String?,
    val configErrors: List<String> = emptyList(),
    val nowMs: Long = 0,
)

interface DoctorCheck {
    val id: String
    val title: String

    fun run(ctx: DoctorContext): List<DoctorFinding>
}

object DoctorChecks {
    private fun check(
        checkId: String,
        checkTitle: String,
        body: (DoctorContext) -> List<DoctorFinding>,
    ): DoctorCheck =
        object : DoctorCheck {
            override val id: String = checkId
            override val title: String = checkTitle

            override fun run(ctx: DoctorContext) = body(ctx)
        }

    val all: List<DoctorCheck> =
        listOf(
            check("config-parse", "Config file parses") { ctx ->
                ctx.configErrors.map {
                    DoctorFinding(
                        "config-parse",
                        Severity.ERROR,
                        it,
                        "fix the config file or run vs config validate",
                    )
                }
            },
            check("config-schema", "Config keys are known and typed") { ctx ->
                ConfigSchema.validate(ctx.config.values).map {
                    DoctorFinding(
                        "config-schema",
                        Severity.WARN,
                        it,
                        "run vs config schema to list known keys",
                    )
                }
            },
            check("account-selected", "An account is selected") { ctx ->
                val accounts = ctx.service.listAccounts().valueOrNull() ?: emptyList()
                when {
                    accounts.isEmpty() ->
                        listOf(
                            DoctorFinding(
                                "account-selected",
                                Severity.WARN,
                                "no accounts exist yet",
                                "create one: vs account create <slug>",
                            ),
                        )
                    ctx.accountRef == null && ctx.config["account"] == null ->
                        listOf(
                            DoctorFinding(
                                "account-selected",
                                Severity.WARN,
                                "no default account configured",
                                "set one: vs config set account ${accounts.first().slug}",
                            ),
                        )
                    else -> emptyList()
                }
            },
            check("quota-headroom", "Quota headroom") { ctx ->
                val ref =
                    ctx.accountRef ?: ctx.config["account"]
                        ?: return@check emptyList()
                val quota =
                    ctx.service.quota(ref).valueOrNull()
                        ?: return@check listOf(
                            DoctorFinding(
                                "quota-headroom",
                                Severity.ERROR,
                                "account '$ref' not found",
                            ),
                        )
                quota.rows().filter { it.second >= 0.8 }.map { (label, fraction, text) ->
                    DoctorFinding(
                        "quota-headroom",
                        if (fraction >= 1.0) Severity.ERROR else Severity.WARN,
                        "$label at ${(fraction * 100).toInt()}% ($text)",
                        "archive old work or upgrade the plan",
                    )
                }
            },
            check("queue-health", "Render queue health") { ctx ->
                val renders =
                    ctx.service
                        .listRenders(ctx.accountRef)
                        .valueOrNull() ?: emptyList()
                val findings = mutableListOf<DoctorFinding>()
                val failed = renders.count { it.status == RenderStatus.FAILED }
                if (failed > 0) {
                    findings.add(
                        DoctorFinding(
                            "queue-health",
                            Severity.WARN,
                            "$failed failed render(s) in the queue",
                            "inspect: vs render list --status failed; retry: vs render retry <id>",
                        ),
                    )
                }
                val stuck =
                    renders.filter {
                        it.status == RenderStatus.RUNNING &&
                            ctx.nowMs > 0 &&
                            it.startedAtMs != null &&
                            ctx.nowMs - it.startedAtMs!! > 30 * 60 * 1000
                    }
                if (stuck.isNotEmpty()) {
                    findings.add(
                        DoctorFinding(
                            "queue-health",
                            Severity.ERROR,
                            "${stuck.size} render(s) running for over 30 minutes",
                            "cancel and retry: vs render cancel ${stuck.first().id}",
                        ),
                    )
                }
                val queued = renders.count { it.status == RenderStatus.QUEUED }
                val running = renders.count { it.status == RenderStatus.RUNNING }
                if (queued > 0 && running == 0) {
                    findings.add(
                        DoctorFinding(
                            "queue-health",
                            Severity.INFO,
                            "$queued render(s) queued, none running",
                            "start the local queue: vs render tick",
                        ),
                    )
                }
                findings
            },
            check("schedule-conflicts", "Schedule conflicts") { ctx ->
                val ref =
                    ctx.accountRef ?: ctx.config["account"]
                        ?: return@check emptyList()
                val entries =
                    ctx.service.listSchedule(ref).valueOrNull()
                        ?: return@check emptyList()
                val findings = mutableListOf<DoctorFinding>()
                for (i in entries.indices) {
                    for (j in i + 1 until entries.size) {
                        if (entries[i].overlaps(entries[j])) {
                            findings.add(
                                DoctorFinding(
                                    "schedule-conflicts",
                                    Severity.WARN,
                                    "${entries[i].platform} posts at ${entries[i].sortKey} " +
                                        "and ${entries[j].sortKey} are within 30 minutes",
                                    "space them out or cancel one",
                                ),
                            )
                        }
                    }
                }
                findings
            },
            check("caption-validity", "Scheduled captions fit their platforms") { ctx ->
                val ref =
                    ctx.accountRef ?: ctx.config["account"]
                        ?: return@check emptyList()
                val entries =
                    ctx.service.listSchedule(ref).valueOrNull()
                        ?: return@check emptyList()
                entries.flatMap { entry ->
                    CaptionRules.validate(entry.platform, entry.caption).map {
                        DoctorFinding(
                            "caption-validity",
                            Severity.WARN,
                            "${entry.id} (${entry.platform}): $it",
                            "fit it: vs publish fit --platform ${entry.platform} \"...\"",
                        )
                    }
                }
            },
            check("cache-size", "Render cache size") { ctx ->
                val stats = ctx.service.cacheStats().valueOrNull() as? JsonValue.Obj
                val bytes = stats?.long("bytes") ?: 0
                val limit =
                    ctx.config["render.max-cache"]
                        ?.let { Validate.parseBytes(it) } ?: (5L shl 30)
                if (bytes > limit) {
                    listOf(
                        DoctorFinding(
                            "cache-size",
                            Severity.WARN,
                            "cache is ${Validate.formatBytes(bytes)}, limit ${Validate.formatBytes(limit)}",
                            "clear it: vs cache clear",
                        ),
                    )
                } else {
                    emptyList()
                }
            },
            check("terminal", "Terminal capabilities") { ctx ->
                val caps = ctx.capabilities
                val findings = mutableListOf<DoctorFinding>()
                if (caps.width < 60) {
                    findings.add(
                        DoctorFinding(
                            "terminal",
                            Severity.INFO,
                            "terminal is narrow (${caps.width} cols); " +
                                "tables will truncate",
                            "widen or use --format json",
                        ),
                    )
                }
                if (!caps.unicode) {
                    findings.add(
                        DoctorFinding(
                            "terminal",
                            Severity.INFO,
                            "no UTF-8 locale detected; box drawing may break",
                            "set LANG to a UTF-8 locale",
                        ),
                    )
                }
                if (caps.term == "dumb") {
                    findings.add(
                        DoctorFinding(
                            "terminal",
                            Severity.WARN,
                            "TERM=dumb disables color and the TUI",
                            "use a capable terminal or --format json",
                        ),
                    )
                }
                findings
            },
            check("preset-coverage", "Preset coverage") { ctx ->
                val presets = ctx.service.listPresets().valueOrNull() ?: emptyList()
                if (presets.isEmpty()) {
                    listOf(
                        DoctorFinding(
                            "preset-coverage",
                            Severity.ERROR,
                            "no presets registered",
                            "the factory cannot render without presets",
                        ),
                    )
                } else {
                    emptyList()
                }
            },
            check("publish-approval", "Publish approval policy") { ctx ->
                if (!ctx.config.bool("publish.require-approval", true)) {
                    listOf(
                        DoctorFinding(
                            "publish-approval",
                            Severity.WARN,
                            "publish.require-approval is off; posts go out unreviewed",
                            "re-enable: vs config set publish.require-approval true",
                        ),
                    )
                } else {
                    emptyList()
                }
            },
            check("mcp-mutations", "MCP mutation policy") { ctx ->
                if (ctx.config.bool("mcp.allow-mutations", false)) {
                    listOf(
                        DoctorFinding(
                            "mcp-mutations",
                            Severity.WARN,
                            "MCP clients may mutate factory state",
                            "keep dry-run/approval gates on for AI clients",
                        ),
                    )
                } else {
                    emptyList()
                }
            },
        )

    data class Report(
        val findings: List<DoctorFinding>,
        val checksRun: Int,
    ) {
        val errors: Int get() = findings.count { it.severity == Severity.ERROR }
        val warnings: Int get() = findings.count { it.severity == Severity.WARN }
        val healthy: Boolean get() = errors == 0

        fun toJson(): JsonValue =
            jsonObj {
                "healthy" to healthy
                "checksRun" to checksRun
                "errors" to errors
                "warnings" to warnings
                "items" to JsonValue.Arr(findings.map { it.toJson() })
            }

        fun renderHuman(color: Boolean = false): String {
            if (findings.isEmpty()) return "doctor: all $checksRun checks passed"
            val sb = StringBuilder()
            for (finding in findings) {
                val mark =
                    when (finding.severity) {
                        Severity.ERROR -> "✗"
                        Severity.WARN -> "!"
                        Severity.INFO -> "i"
                        Severity.DEBUG -> "·"
                    }
                val line = "$mark [${finding.checkId}] ${finding.message}"
                sb
                    .append(
                        when {
                            !color -> line
                            finding.severity == Severity.ERROR -> Ansi.error(line)
                            finding.severity == Severity.WARN -> Ansi.warning(line)
                            else -> line
                        },
                    ).append('\n')
                finding.hint?.let { sb.append("    hint: $it\n") }
            }
            sb.append(
                "doctor: $errors error(s), $warnings warning(s) " +
                    "across $checksRun checks",
            )
            return sb.toString()
        }
    }

    fun run(ctx: DoctorContext): Report {
        val findings =
            all
                .flatMap { check ->
                    try {
                        check.run(ctx)
                    } catch (e: Exception) {
                        listOf(
                            DoctorFinding(
                                check.id,
                                Severity.ERROR,
                                "check crashed: ${e.message}",
                            ),
                        )
                    }
                }.sortedByDescending { it.severity.ordinal }
        return Report(findings, all.size)
    }
}

/** Stable error codes with user-facing guidance; codes never change meaning. */
object ErrorCatalog {
    data class Entry(
        val code: String,
        val exit: ExitCode,
        val summary: String,
        val remediation: String,
    )

    val entries: List<Entry> =
        listOf(
            Entry(
                "unknown-command",
                ExitCode.USAGE,
                "Command not recognized",
                "Run vs --help or check the spelling; suggestions are printed.",
            ),
            Entry(
                "unknown-option",
                ExitCode.USAGE,
                "Option not recognized",
                "Run the command with --help to list its options.",
            ),
            Entry(
                "missing-option",
                ExitCode.USAGE,
                "Required option missing",
                "Pass the option or set it in config/env.",
            ),
            Entry(
                "missing-argument",
                ExitCode.USAGE,
                "Required argument missing",
                "See the usage line in --help.",
            ),
            Entry(
                "invalid-value",
                ExitCode.USAGE,
                "Value failed validation",
                "The message names the expected shape; fix and retry.",
            ),
            Entry(
                "conflicting-options",
                ExitCode.USAGE,
                "Options cannot combine",
                "Pick one of the conflicting options.",
            ),
            Entry(
                "invalid-filter",
                ExitCode.USAGE,
                "Filter expression invalid",
                "Example: --filter \"status=ready and views>100\".",
            ),
            Entry(
                "unknown-field",
                ExitCode.USAGE,
                "Unknown list field",
                "Known fields are listed in the hint.",
            ),
            Entry(
                "invalid-cursor",
                ExitCode.USAGE,
                "Pagination cursor mismatch",
                "Restart pagination without --cursor.",
            ),
            Entry(
                "not-found",
                ExitCode.NOT_FOUND,
                "Referenced entity missing",
                "List entities to find the right id/slug.",
            ),
            Entry(
                "conflict",
                ExitCode.CONFLICT,
                "State conflict",
                "Resolve the conflicting state named in the message.",
            ),
            Entry(
                "invalid-transition",
                ExitCode.CONFLICT,
                "Illegal state transition",
                "The hint lists legal next states.",
            ),
            Entry(
                "schedule-conflict",
                ExitCode.CONFLICT,
                "Posts too close together",
                "Move one post at least 30 minutes away.",
            ),
            Entry(
                "permission-denied",
                ExitCode.PERMISSION,
                "Role cannot do this",
                "Ask an owner for the needed role.",
            ),
            Entry(
                "quota-exceeded",
                ExitCode.QUOTA,
                "Plan quota reached",
                "Archive old work or upgrade the plan.",
            ),
            Entry(
                "invalid-caption",
                ExitCode.VALIDATION,
                "Caption breaks platform rules",
                "Use vs publish fit to trim it safely.",
            ),
            Entry(
                "confirmation-required",
                ExitCode.USAGE,
                "Destructive command needs confirmation",
                "Re-run with --yes, or drop --no-input to be prompted.",
            ),
            Entry(
                "not-implemented",
                ExitCode.INTERNAL,
                "Command not wired yet",
                "This surface is declared but its backend is pending.",
            ),
        )
    private val byCode = entries.associateBy { it.code }

    fun lookup(code: String): Entry? = byCode[code]

    fun enrich(error: CliError): CliError {
        val entry = byCode[error.code] ?: return error
        return error.copy(
            hint = error.hint ?: entry.remediation,
            exit = if (error.exit == ExitCode.GENERIC) entry.exit else error.exit,
        )
    }
}

/** Redact secrets/PII from text before it lands in logs or bundles. */
object Redactor {
    private val patterns: List<Pair<Regex, String>> =
        listOf(
            Regex("""(?i)(--?(?:token|secret|password|api[_-]?key|authorization))\s+\S+""")
                to "$1 ***",
            Regex("""(?i)(token|secret|password|api[_-]?key|authorization)\s*[:=]\s*\S+""")
                to "$1=***",
            Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
                to "***@***",
            Regex("""\b(?:sk|ghp|github_pat|xox[baprs])[-_][A-Za-z0-9_-]{8,}\b""")
                to "***",
            Regex("""Bearer\s+[A-Za-z0-9._-]+""") to "Bearer ***",
        )

    fun redact(
        text: String,
        home: String? = null,
    ): String {
        var out = text
        for ((pattern, replacement) in patterns) {
            out = pattern.replace(out, replacement)
        }
        if (!home.isNullOrEmpty()) out = out.replace(home, "~")
        return out
    }

    fun redactJson(
        value: JsonValue,
        home: String? = null,
    ): JsonValue =
        when (value) {
            is JsonValue.Obj ->
                JsonValue.Obj(
                    LinkedHashMap(
                        value.fields.mapValues { (key, v) ->
                            if (CliConfig.isSecretKey(key)) {
                                JsonValue.Str("***")
                            } else {
                                redactJson(v, home)
                            }
                        },
                    ),
                )
            is JsonValue.Arr -> JsonValue.Arr(value.items.map { redactJson(it, home) })
            is JsonValue.Str -> JsonValue.Str(redact(value.value, home))
            else -> value
        }
}

/** Support bundle: everything needed to debug, nothing secret. */
object SupportBundle {
    fun build(
        service: FactoryService,
        config: CliConfig,
        capabilities: TerminalCapabilities,
        accountRef: String?,
        version: String,
        nowMs: Long,
        home: String? = null,
    ): JsonValue {
        val doctor =
            DoctorChecks.run(
                DoctorContext(
                    service,
                    config,
                    capabilities,
                    accountRef,
                    nowMs = nowMs,
                ),
            )
        val bundle =
            jsonObj {
                "version" to version
                "generatedAt" to nowMs
                "terminal" to capabilities.toJson()
                "config" to config.toJson(redactSecrets = true)
                "doctor" to doctor.toJson()
                "accounts" to
                    JsonValue.Arr(
                        (service.listAccounts().valueOrNull() ?: emptyList())
                            .map { it.toJson() },
                    )
                "auditTail" to
                    JsonValue.Arr(
                        (service.auditLog(50).valueOrNull() ?: emptyList())
                            .map { it.toJson() },
                    )
                "libraries" to
                    JsonValue.Arr(
                        LibraryResearch.all.map { lib ->
                            jsonObj {
                                "name" to lib.name
                                "coordinates" to lib.coordinates
                                "license" to lib.license
                                "recommended" to lib.recommended
                            }
                        },
                    )
            }
        return Redactor.redactJson(bundle, home)
    }
}

/**
 * Local-only telemetry: counters the user can inspect and delete.
 * Opt-in via config `telemetry.enabled`; nothing leaves the machine.
 */
class LocalTelemetry(
    val enabled: Boolean,
) {
    private val counters = LinkedHashMap<String, Long>()
    private val durationsMs = LinkedHashMap<String, MutableList<Long>>()

    fun record(
        command: String,
        exitCode: Int,
        durationMs: Long,
    ) {
        if (!enabled) return
        val key = "$command:${if (exitCode == 0) "ok" else "err"}"
        counters[key] = (counters[key] ?: 0) + 1
        durationsMs.getOrPut(command) { mutableListOf() }.add(durationMs)
    }

    fun summary(): JsonValue {
        val commands =
            durationsMs.keys.sorted().map { command ->
                val samples = durationsMs[command]!!.sorted()
                jsonObj {
                    "command" to command
                    "runs" to samples.size
                    "p50Ms" to percentile(samples, 50)
                    "p95Ms" to percentile(samples, 95)
                    "ok" to (counters["$command:ok"] ?: 0)
                    "err" to (counters["$command:err"] ?: 0)
                }
            }
        return jsonObj {
            "enabled" to enabled
            "items" to JsonValue.Arr(commands)
        }
    }

    private fun percentile(
        sorted: List<Long>,
        pct: Int,
    ): Long {
        if (sorted.isEmpty()) return 0
        val idx = ((pct / 100.0) * (sorted.size - 1)).toInt()
        return sorted[idx.coerceIn(0, sorted.lastIndex)]
    }

    fun clear() {
        counters.clear()
        durationsMs.clear()
    }
}
