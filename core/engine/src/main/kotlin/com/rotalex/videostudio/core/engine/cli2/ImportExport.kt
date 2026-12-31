package com.rotalex.videostudio.core.engine.cli2

/**
 * Import/export: CSV parsing (RFC 4180 subset), bulk import planning with
 * per-row validation before anything is applied, and export manifests
 * with checksums. Import is two-phase on purpose: `plan` shows exactly
 * what would happen, `apply` executes the same plan.
 */
object Csv {
    data class Document(
        val headers: List<String>,
        val rows: List<Map<String, String>>,
    ) {
        fun toJson(): JsonValue =
            jsonObj {
                "headers" to jsonArr(headers)
                "rows" to rows.size
                "items" to
                    JsonValue.Arr(
                        rows.map { row ->
                            JsonValue.Obj(
                                LinkedHashMap(
                                    row.mapValues { JsonValue.Str(it.value) },
                                ),
                            )
                        },
                    )
            }
    }

    class CsvException(
        message: String,
        val line: Int,
    ) : RuntimeException("line $line: $message")

    fun parse(
        text: String,
        delimiter: Char = ',',
    ): Document {
        val records = mutableListOf<List<String>>()
        var i = 0
        var line = 1
        val n = text.length
        while (i < n) {
            // Skip blank lines between records.
            if (text[i] == '\n') {
                i++
                line++
                continue
            }
            if (text[i] == '\r') {
                i++
                continue
            }
            val record = mutableListOf<String>()
            var recordDone = false
            while (!recordDone) {
                if (i >= n) {
                    record.add("")
                    break
                }
                if (text[i] == '"') {
                    val startLine = line
                    i++
                    val sb = StringBuilder()
                    var closed = false
                    while (i < n) {
                        when {
                            text[i] == '"' && text.getOrNull(i + 1) == '"' -> {
                                sb.append('"')
                                i += 2
                            }
                            text[i] == '"' -> {
                                closed = true
                                i++
                                break
                            }
                            else -> {
                                if (text[i] == '\n') line++
                                sb.append(text[i])
                                i++
                            }
                        }
                    }
                    if (!closed) {
                        throw CsvException(
                            "unterminated quoted field",
                            startLine,
                        )
                    }
                    record.add(sb.toString())
                } else {
                    val start = i
                    while (i < n &&
                        text[i] != delimiter &&
                        text[i] != '\n' &&
                        text[i] != '\r'
                    ) {
                        i++
                    }
                    record.add(text.substring(start, i).trim())
                }
                when {
                    i < n && text[i] == delimiter -> i++
                    i < n && text[i] == '\r' -> {
                        i++
                        if (i < n && text[i] == '\n') i++
                        line++
                        recordDone = true
                    }
                    i < n && text[i] == '\n' -> {
                        i++
                        line++
                        recordDone = true
                    }
                    else -> recordDone = true
                }
            }
            if (record.any { it.isNotEmpty() }) records.add(record)
        }
        if (records.isEmpty()) return Document(emptyList(), emptyList())
        val headers = records.first().map { it.trim() }
        val rows =
            records.drop(1).map { record ->
                headers
                    .mapIndexed { idx, header ->
                        header to (record.getOrNull(idx) ?: "")
                    }.toMap()
            }
        return Document(headers, rows)
    }

    fun write(
        headers: List<String>,
        rows: List<Map<String, String>>,
        delimiter: Char = ',',
    ): String {
        fun cell(raw: String): String =
            if (raw.any { it == delimiter || it == '"' || it == '\n' }) {
                "\"" + raw.replace("\"", "\"\"") + "\""
            } else {
                raw
            }
        val sb = StringBuilder()
        sb
            .append(headers.joinToString(delimiter.toString()) { cell(it) })
            .append('\n')
        for (row in rows) {
            sb
                .append(
                    headers.joinToString(delimiter.toString()) {
                        cell(row[it] ?: "")
                    },
                ).append('\n')
        }
        return sb.toString()
    }
}

enum class ImportKind { VIDEOS, PROJECTS, METRICS, SCHEDULE }

data class ImportRowPlan(
    val line: Int,
    val action: String, // create / skip / error
    val summary: String,
    val problems: List<String> = emptyList(),
) {
    fun toJson(): JsonValue =
        jsonObj {
            "line" to line
            "action" to action
            "summary" to summary
            "problems" to jsonArr(problems)
        }
}

data class ImportPlan(
    val kind: ImportKind,
    val rows: List<ImportRowPlan>,
    val document: Csv.Document,
) {
    val creates: Int get() = rows.count { it.action == "create" }
    val skips: Int get() = rows.count { it.action == "skip" }
    val errors: Int get() = rows.count { it.action == "error" }

    fun toJson(): JsonValue =
        jsonObj {
            "kind" to kind.name.lowercase()
            "creates" to creates
            "skips" to skips
            "errors" to errors
            "items" to JsonValue.Arr(rows.map { it.toJson() })
        }
}

object Importer {
    val requiredColumns: Map<ImportKind, List<String>> =
        mapOf(
            ImportKind.VIDEOS to listOf("slug", "project"),
            ImportKind.PROJECTS to listOf("slug"),
            ImportKind.METRICS to listOf("video", "date", "views"),
            ImportKind.SCHEDULE to listOf("video", "platform", "date"),
        )

    fun plan(
        kind: ImportKind,
        document: Csv.Document,
        service: FactoryService,
        accountRef: String,
    ): ImportPlan {
        val missing = requiredColumns[kind]!!.filter { it !in document.headers }
        if (missing.isNotEmpty()) {
            return ImportPlan(
                kind,
                listOf(
                    ImportRowPlan(
                        1,
                        "error",
                        "missing required column(s): ${missing.joinToString(", ")}",
                        listOf("headers found: ${document.headers.joinToString(", ")}"),
                    ),
                ),
                document,
            )
        }
        val rows =
            document.rows.mapIndexed { idx, row ->
                val line = idx + 2 // header is line 1
                val problems = validateRow(kind, row, service, accountRef)
                val summary =
                    when (kind) {
                        ImportKind.VIDEOS -> "video ${row["slug"]} in ${row["project"]}"
                        ImportKind.PROJECTS -> "project ${row["slug"]}"
                        ImportKind.METRICS -> "metrics ${row["video"]} ${row["date"]}"
                        ImportKind.SCHEDULE ->
                            "schedule ${row["video"]} on ${row["platform"]} ${row["date"]}"
                    }
                ImportRowPlan(
                    line,
                    if (problems.isEmpty()) "create" else "error",
                    summary,
                    problems,
                )
            }
        // Duplicate slugs inside the file itself are errors on later rows.
        val seen = mutableSetOf<String>()
        val deduped =
            rows.map { rowPlan ->
                val slug = document.rows[rowPlan.line - 2]["slug"]
                if (slug != null &&
                    kind != ImportKind.METRICS &&
                    kind != ImportKind.SCHEDULE &&
                    !seen.add(slug)
                ) {
                    rowPlan.copy(
                        action = "error",
                        problems = rowPlan.problems + "duplicate slug '$slug' in file",
                    )
                } else {
                    rowPlan
                }
            }
        return ImportPlan(kind, deduped, document)
    }

    private fun validateRow(
        kind: ImportKind,
        row: Map<String, String>,
        service: FactoryService,
        accountRef: String,
    ): List<String> {
        val problems = mutableListOf<String>()
        when (kind) {
            ImportKind.VIDEOS -> {
                val slug = row["slug"].orEmpty()
                if (!Validate.isSlug(slug)) problems.add("invalid slug '$slug'")
                if (service.getProject(row["project"].orEmpty())
                        is ServiceResult.Err
                ) {
                    problems.add("project '${row["project"]}' not found")
                }
                row["preset"]?.takeIf { it.isNotEmpty() }?.let { preset ->
                    if (service.getPreset(preset) is ServiceResult.Err) {
                        problems.add("preset '$preset' not found")
                    }
                }
                row["duration"]?.takeIf { it.isNotEmpty() }?.let { duration ->
                    if (Validate.parseDurationMs(duration) == null) {
                        problems.add("invalid duration '$duration'")
                    }
                }
            }
            ImportKind.PROJECTS -> {
                val slug = row["slug"].orEmpty()
                if (!Validate.isSlug(slug)) problems.add("invalid slug '$slug'")
                val existing =
                    service
                        .listProjects(accountRef)
                        .valueOrNull()
                        ?.any { it.slug == slug } == true
                if (existing) problems.add("project '$slug' already exists")
            }
            ImportKind.METRICS -> {
                if (service.getVideo(row["video"].orEmpty())
                        is ServiceResult.Err
                ) {
                    problems.add("video '${row["video"]}' not found")
                }
                if (!Validate.isValidDate(row["date"].orEmpty())) {
                    problems.add("invalid date '${row["date"]}'")
                }
                for (field in listOf(
                    "views",
                    "likes",
                    "comments",
                    "shares",
                    "saves",
                )) {
                    val raw = row[field]?.takeIf { it.isNotEmpty() } ?: continue
                    if (raw.toLongOrNull() == null || raw.toLong() < 0) {
                        problems.add("$field must be a non-negative integer")
                    }
                }
            }
            ImportKind.SCHEDULE -> {
                if (service.getVideo(row["video"].orEmpty())
                        is ServiceResult.Err
                ) {
                    problems.add("video '${row["video"]}' not found")
                }
                if (row["platform"]?.lowercase() !in CaptionRules.platforms()) {
                    problems.add("unknown platform '${row["platform"]}'")
                }
                if (!Validate.isValidDate(row["date"].orEmpty())) {
                    problems.add("invalid date '${row["date"]}'")
                }
                row["time"]?.takeIf { it.isNotEmpty() }?.let { time ->
                    if (Validate.parseTimeOfDay(time) == null) {
                        problems.add("invalid time '$time'")
                    }
                }
                val caption = row["caption"].orEmpty()
                if (caption.isNotEmpty()) {
                    problems.addAll(
                        CaptionRules.validate(
                            row["platform"].orEmpty(),
                            caption,
                        ),
                    )
                }
            }
        }
        return problems
    }

    /** Apply a previously computed plan; error rows are skipped, not fatal. */
    fun apply(
        plan: ImportPlan,
        service: FactoryService,
        accountRef: String,
    ): JsonValue {
        var applied = 0
        val failures = mutableListOf<String>()
        for (rowPlan in plan.rows) {
            if (rowPlan.action != "create") continue
            val row = plan.document.rows[rowPlan.line - 2]
            val result: ServiceResult<*> =
                when (plan.kind) {
                    ImportKind.VIDEOS ->
                        service.createVideo(
                            row["project"].orEmpty(),
                            row["slug"].orEmpty(),
                            row["title"].orEmpty(),
                            row["preset"]?.takeIf { it.isNotEmpty() },
                            null,
                            row["duration"]?.let { Validate.parseDurationMs(it) }
                                ?: 45_000,
                            row["resolution"]?.let { Resolution.named(it) }
                                ?: Resolution.REEL,
                            row["fps"]?.toDoubleOrNull() ?: 30.0,
                            row["caption"].orEmpty(),
                            row["tags"]
                                .orEmpty()
                                .split(';')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() },
                        )
                    ImportKind.PROJECTS ->
                        service.createProject(
                            accountRef,
                            row["slug"].orEmpty(),
                            row["name"].orEmpty(),
                            row["description"].orEmpty(),
                            row["tags"]
                                .orEmpty()
                                .split(';')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() },
                        )
                    ImportKind.METRICS -> {
                        val video =
                            service
                                .getVideo(row["video"].orEmpty())
                                .valueOrNull()
                        if (video == null) {
                            err("not-found", "video '${row["video"]}' not found")
                        } else {
                            service.recordMetrics(
                                MetricPoint(
                                    video.id,
                                    video.accountId,
                                    row["platform"]?.takeIf { it.isNotEmpty() }
                                        ?: "instagram",
                                    row["date"].orEmpty(),
                                    views = row["views"]?.toLongOrNull() ?: 0,
                                    likes = row["likes"]?.toLongOrNull() ?: 0,
                                    comments = row["comments"]?.toLongOrNull() ?: 0,
                                    shares = row["shares"]?.toLongOrNull() ?: 0,
                                    saves = row["saves"]?.toLongOrNull() ?: 0,
                                ),
                            )
                        }
                    }
                    ImportKind.SCHEDULE ->
                        service.schedule(
                            row["video"].orEmpty(),
                            row["platform"].orEmpty(),
                            row["date"].orEmpty(),
                            row["time"]?.let { Validate.parseTimeOfDay(it) }
                                ?: 19 * 60,
                            row["caption"].orEmpty(),
                        )
                }
            when (result) {
                is ServiceResult.Ok -> applied++
                is ServiceResult.Err ->
                    failures.add("line ${rowPlan.line}: ${result.error.message}")
            }
        }
        return jsonObj {
            "kind" to plan.kind.name.lowercase()
            "applied" to applied
            "skipped" to plan.rows.count { it.action != "create" }
            "failures" to jsonArr(failures)
        }
    }
}

/** Export manifest: what was exported, with per-section checksums. */
object Exporter {
    fun manifest(
        snapshot: JsonValue,
        version: String,
        atMs: Long,
    ): JsonValue {
        val obj = snapshot as? JsonValue.Obj ?: JsonValue.Obj(LinkedHashMap())
        val sections =
            obj.fields.entries.map { (name, value) ->
                jsonObj {
                    "section" to name
                    "count" to ((value as? JsonValue.Arr)?.items?.size ?: 1)
                    "sha256" to Json.sha256Hex(value)
                }
            }
        return jsonObj {
            "version" to version
            "exportedAt" to atMs
            "sections" to JsonValue.Arr(sections)
            "totalSha256" to Json.sha256Hex(snapshot)
        }
    }

    /** CSV export of one snapshot section (flat fields only). */
    fun sectionCsv(
        snapshot: JsonValue,
        section: String,
    ): String? {
        val obj = snapshot as? JsonValue.Obj ?: return null
        val items =
            (obj.fields[section] as? JsonValue.Arr)
                ?.items
                ?.filterIsInstance<JsonValue.Obj>() ?: return null
        if (items.isEmpty()) return ""
        val headers =
            items
                .flatMap { it.fields.keys }
                .distinct()
                .filter { header ->
                    items.all {
                        val v = it.fields[header]
                        v == null || v !is JsonValue.Obj
                    }
                }
        val rows =
            items.map { item ->
                headers.associateWith { item.fields[it]?.display() ?: "" }
            }
        return Csv.write(headers, rows)
    }
}
