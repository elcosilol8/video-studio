package com.rotalex.videostudio.core.engine.cli2

/**
 * Layered configuration: built-in defaults < config file < profile section
 * < environment < CLI flags. The file format is a TOML subset (sections,
 * strings, numbers, booleans, string arrays) parsed here so core/engine
 * needs no serialization dependency; the same model serializes back out
 * for `vs config set` and support bundles (secrets redacted).
 */
data class ConfigEntry(
    val key: String,
    val value: String,
    val source: ValueSource,
    val line: Int? = null,
)

class CliConfig(
    val values: Map<String, String> = emptyMap(), // dotted key -> raw
    val sources: Map<String, ValueSource> = emptyMap(),
    val profile: String? = null,
    val path: String? = null,
) {
    operator fun get(key: String): String? = values[key]

    fun stringOr(
        key: String,
        fallback: String,
    ): String = values[key] ?: fallback

    fun bool(
        key: String,
        fallback: Boolean = false,
    ): Boolean = values[key]?.let { ValueType.parseBool(it) } ?: fallback

    fun int(
        key: String,
        fallback: Int,
    ): Int = values[key]?.toIntOrNull() ?: fallback

    fun list(key: String): List<String> = values[key]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    fun keysWithPrefix(prefix: String): List<String> = values.keys.filter { it.startsWith("$prefix.") }.sorted()

    fun entries(): List<ConfigEntry> =
        values.entries
            .sortedBy { it.key }
            .map { ConfigEntry(it.key, it.value, sources[it.key] ?: ValueSource.CONFIG) }

    fun toJson(redactSecrets: Boolean = true): JsonValue =
        JsonValue.Obj(
            LinkedHashMap(
                entries().associate { e ->
                    e.key to
                        JsonValue.Str(
                            if (redactSecrets && isSecretKey(e.key)) "***" else e.value,
                        )
                },
            ),
        )

    companion object {
        private val secretHints =
            listOf(
                "token",
                "secret",
                "password",
                "api-key",
                "apikey",
                "credential",
                "auth",
            )

        fun isSecretKey(key: String): Boolean = secretHints.any { key.lowercase().contains(it) }
    }
}

object ConfigParser {
    data class Parsed(
        val values: Map<String, String>,
        val profiles: Map<String, Map<String, String>>,
        val errors: List<String>,
    )

    /**
     * Parse the TOML subset:
     * ```
     * # comment
     * account = "hazlo-ahora"
     * [output]
     * format = "json"
     * [profile.work]
     * account = "rotalexdev"
     * ```
     * Keys flatten to dotted form (`output.format`). `[profile.<name>]`
     * sections land in [Parsed.profiles] instead of the base map.
     */
    fun parse(text: String): Parsed {
        val values = LinkedHashMap<String, String>()
        val profiles = LinkedHashMap<String, MutableMap<String, String>>()
        val errors = mutableListOf<String>()
        var section = ""
        text.lines().forEachIndexed { index, rawLine ->
            val lineNo = index + 1
            val line = stripComment(rawLine).trim()
            if (line.isEmpty()) return@forEachIndexed
            if (line.startsWith("[")) {
                if (!line.endsWith("]") || line.length < 3) {
                    errors.add("line $lineNo: malformed section header")
                    return@forEachIndexed
                }
                section = line.substring(1, line.length - 1).trim()
                if (!Regex("""[A-Za-z0-9_.-]+""").matches(section)) {
                    errors.add("line $lineNo: invalid section name '$section'")
                }
                return@forEachIndexed
            }
            val eq = line.indexOf('=')
            if (eq <= 0) {
                errors.add("line $lineNo: expected key = value")
                return@forEachIndexed
            }
            val key = line.substring(0, eq).trim()
            val rawValue = line.substring(eq + 1).trim()
            if (!Regex("""[A-Za-z0-9_-]+""").matches(key)) {
                errors.add("line $lineNo: invalid key '$key'")
                return@forEachIndexed
            }
            val value = parseValue(rawValue)
            if (value == null) {
                errors.add("line $lineNo: cannot parse value '$rawValue'")
                return@forEachIndexed
            }
            val dotted = if (section.isEmpty()) key else "$section.$key"
            if (section.startsWith("profile.")) {
                val profileName = section.removePrefix("profile.").substringBefore('.')
                val rest =
                    section
                        .removePrefix("profile.$profileName")
                        .removePrefix(".")
                val profileKey = if (rest.isEmpty()) key else "$rest.$key"
                profiles.getOrPut(profileName) { LinkedHashMap() }[profileKey] = value
            } else {
                if (values.containsKey(dotted)) {
                    errors.add("line $lineNo: duplicate key '$dotted' (last wins)")
                }
                values[dotted] = value
            }
        }
        return Parsed(values, profiles, errors)
    }

    private fun stripComment(line: String): String {
        var inString = false
        var i = 0
        while (i < line.length) {
            when (line[i]) {
                '"' -> if (i == 0 || line[i - 1] != '\\') inString = !inString
                '#' -> if (!inString) return line.substring(0, i)
            }
            i++
        }
        return line
    }

    private fun parseValue(raw: String): String? =
        when {
            raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2 ->
                unescape(raw.substring(1, raw.length - 1))
            raw.startsWith("'") && raw.endsWith("'") && raw.length >= 2 ->
                raw.substring(1, raw.length - 1)
            raw == "true" || raw == "false" -> raw
            raw.toLongOrNull() != null -> raw
            raw.toDoubleOrNull() != null && raw.any { it.isDigit() } -> raw
            raw.startsWith("[") && raw.endsWith("]") -> {
                val inside = raw.substring(1, raw.length - 1).trim()
                if (inside.isEmpty()) {
                    ""
                } else {
                    inside
                        .split(',')
                        .map { item ->
                            val t = item.trim()
                            when {
                                t.startsWith("\"") && t.endsWith("\"") -> unescape(t.substring(1, t.length - 1))
                                t.startsWith("'") && t.endsWith("'") -> t.substring(1, t.length - 1)
                                else -> t
                            }
                        }.joinToString(",")
                }
            }
            Regex("""[A-Za-z0-9_./:@-]+""").matches(raw) -> raw // bare word tolerated
            else -> null
        }

    private fun unescape(s: String): String =
        buildString {
            var i = 0
            while (i < s.length) {
                if (s[i] == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        'n' -> append('\n')
                        't' -> append('\t')
                        'r' -> append('\r')
                        '"' -> append('"')
                        '\\' -> append('\\')
                        else -> {
                            append(s[i])
                            append(s[i + 1])
                        }
                    }
                    i += 2
                } else {
                    append(s[i])
                    i++
                }
            }
        }

    /** Serialize back to the TOML subset, grouped by section, keys sorted. */
    fun serialize(values: Map<String, String>): String {
        val bySection = sortedMapOf<String, MutableList<Pair<String, String>>>()
        for ((key, value) in values.entries.sortedBy { it.key }) {
            val dot = key.lastIndexOf('.')
            val section = if (dot < 0) "" else key.substring(0, dot)
            val leaf = if (dot < 0) key else key.substring(dot + 1)
            bySection.getOrPut(section) { mutableListOf() }.add(leaf to value)
        }
        val sb = StringBuilder()
        for ((section, entries) in bySection) {
            if (section.isNotEmpty()) sb.append("\n[$section]\n")
            for ((leaf, value) in entries) {
                val rendered =
                    when {
                        value == "true" || value == "false" -> value
                        value.toLongOrNull() != null -> value
                        value.contains(',') ->
                            value
                                .split(',')
                                .joinToString(", ", "[", "]") { "\"${escape(it.trim())}\"" }
                        else -> "\"${escape(value)}\""
                    }
                sb.append("$leaf = $rendered\n")
            }
        }
        return sb.toString().trimStart('\n')
    }

    private fun escape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
}

/** Known configuration keys with types; unknown keys warn, wrong types fail. */
object ConfigSchema {
    data class KeySpec(
        val key: String,
        val type: ValueType,
        val help: String,
        val choices: List<String> = emptyList(),
        val default: String? = null,
    )

    val keys: List<KeySpec> =
        listOf(
            KeySpec("account", ValueType.STRING, "Default account id or slug"),
            KeySpec("profile", ValueType.SLUG, "Default profile"),
            KeySpec(
                "output.format",
                ValueType.ENUM,
                "Default output format",
                listOf("human", "json", "ndjson", "csv", "tsv", "yaml"),
                "human",
            ),
            KeySpec(
                "output.color",
                ValueType.ENUM,
                "Color mode",
                listOf("auto", "always", "never"),
                "auto",
            ),
            KeySpec("output.width", ValueType.INT, "Force terminal width (0 = auto)", default = "0"),
            KeySpec("output.pager", ValueType.BOOL, "Page long human output", default = "false"),
            KeySpec("render.workers", ValueType.INT, "Parallel render workers", default = "2"),
            KeySpec("render.default-preset", ValueType.SLUG, "Preset used when none is named"),
            KeySpec("render.output-dir", ValueType.PATH, "Where rendered files land"),
            KeySpec("render.cache-dir", ValueType.PATH, "Render cache directory"),
            KeySpec("render.max-cache", ValueType.BYTES, "Cache size ceiling", default = "5GiB"),
            KeySpec(
                "queue.priority",
                ValueType.ENUM,
                "Default queue priority",
                listOf("low", "normal", "high", "urgent"),
                "normal",
            ),
            KeySpec(
                "publish.require-approval",
                ValueType.BOOL,
                "Require approval before publishing",
                default = "true",
            ),
            KeySpec(
                "publish.default-platforms",
                ValueType.STRING,
                "Comma list of platforms",
                default = "instagram,threads",
            ),
            KeySpec(
                "tui.theme",
                ValueType.ENUM,
                "TUI theme",
                listOf("dark", "light", "mono"),
                "dark",
            ),
            KeySpec("tui.vim-keys", ValueType.BOOL, "Vim navigation in the TUI", default = "false"),
            KeySpec("tui.refresh-ms", ValueType.INT, "TUI refresh interval", default = "1000"),
            KeySpec(
                "telemetry.enabled",
                ValueType.BOOL,
                "Local-only usage counters (never uploaded)",
                default = "false",
            ),
            KeySpec("auth.token", ValueType.STRING, "API token (prefer the OS keyring)"),
            KeySpec(
                "mcp.allow-mutations",
                ValueType.BOOL,
                "Allow MCP clients to mutate state",
                default = "false",
            ),
        )
    private val byKey = keys.associateBy { it.key }

    fun validate(values: Map<String, String>): List<String> {
        val problems = mutableListOf<String>()
        for ((key, value) in values) {
            val spec = byKey[key]
            if (spec == null) {
                val near = TextUtil.suggest(key, byKey.keys)
                problems.add(
                    "unknown config key '$key'" +
                        if (near.isNotEmpty()) " (did you mean ${near.joinToString(", ")}?)" else "",
                )
            } else {
                spec.type.validate(value, spec.choices)?.let {
                    problems.add("config '$key': $it")
                }
            }
        }
        return problems
    }

    fun defaults(): Map<String, String> = keys.mapNotNull { k -> k.default?.let { k.key to it } }.toMap()
}

/**
 * Resolve the effective config. [env] is injected; recognized variables are
 * `VS_<KEY>` with dots/dashes as underscores (`VS_OUTPUT_FORMAT`), plus the
 * explicit option env vars handled by the parser.
 */
fun resolveConfig(
    fileText: String?,
    profile: String?,
    env: Map<String, String>,
    path: String? = null,
): CliConfig {
    val values = LinkedHashMap<String, String>()
    val sources = LinkedHashMap<String, ValueSource>()
    for ((k, v) in ConfigSchema.defaults()) {
        values[k] = v
        sources[k] = ValueSource.DEFAULT
    }
    var chosenProfile = profile ?: env["VS_PROFILE"]
    if (fileText != null) {
        val parsed = ConfigParser.parse(fileText)
        for ((k, v) in parsed.values) {
            values[k] = v
            sources[k] = ValueSource.CONFIG
        }
        if (chosenProfile == null) chosenProfile = parsed.values["profile"]
        chosenProfile?.let { name ->
            parsed.profiles[name]?.forEach { (k, v) ->
                values[k] = v
                sources[k] = ValueSource.PROFILE
            }
        }
    }
    for ((envKey, envValue) in env) {
        if (!envKey.startsWith("VS_") || envKey in setOf("VS_PROFILE", "VS_CONFIG")) continue
        val dotted = envKey.removePrefix("VS_").lowercase().replace('_', '.')
        // Only map env vars that correspond to a known key (or its prefix form).
        val match =
            ConfigSchema.keys.firstOrNull {
                it.key == dotted || it.key.replace('-', '.') == dotted
            }
        if (match != null) {
            values[match.key] = envValue
            sources[match.key] = ValueSource.ENV
        }
    }
    return CliConfig(values, sources, chosenProfile, path)
}

/** XDG-style locations, computed from injected home/env (no filesystem). */
data class CliPaths(
    val configDir: String,
    val dataDir: String,
    val cacheDir: String,
) {
    val configFile: String get() = "$configDir/config.toml"
    val historyFile: String get() = "$dataDir/history"
    val auditFile: String get() = "$dataDir/audit.ndjson"

    companion object {
        fun resolve(
            home: String,
            env: Map<String, String>,
            os: String = "linux",
        ): CliPaths {
            fun join(vararg parts: String) =
                parts
                    .joinToString("/")
                    .replace(Regex("""/+"""), "/")
            return when {
                os.startsWith("win", true) -> {
                    val appData = env["APPDATA"] ?: join(home, "AppData", "Roaming")
                    val local = env["LOCALAPPDATA"] ?: join(home, "AppData", "Local")
                    CliPaths(
                        join(appData, "video-studio"),
                        join(local, "video-studio", "data"),
                        join(local, "video-studio", "cache"),
                    )
                }
                os.startsWith("mac", true) || os == "darwin" ->
                    CliPaths(
                        join(home, "Library", "Application Support", "video-studio"),
                        join(home, "Library", "Application Support", "video-studio", "data"),
                        join(home, "Library", "Caches", "video-studio"),
                    )
                else ->
                    CliPaths(
                        join(env["XDG_CONFIG_HOME"] ?: join(home, ".config"), "video-studio"),
                        join(env["XDG_DATA_HOME"] ?: join(home, ".local", "share"), "video-studio"),
                        join(env["XDG_CACHE_HOME"] ?: join(home, ".cache"), "video-studio"),
                    )
            }
        }
    }
}

/** v1 -> v2 key renames, applied when an old config file is loaded. */
object ConfigMigration {
    val renames: Map<String, String> =
        mapOf(
            "format" to "output.format",
            "color" to "output.color",
            "workers" to "render.workers",
            "preset" to "render.default-preset",
            "out" to "render.output-dir",
            "cache" to "render.cache-dir",
            "theme" to "tui.theme",
        )

    data class Result(
        val values: Map<String, String>,
        val notes: List<String>,
    )

    fun migrate(values: Map<String, String>): Result {
        val out = LinkedHashMap(values)
        val notes = mutableListOf<String>()
        for ((old, new) in renames) {
            val v = out.remove(old) ?: continue
            if (out.containsKey(new)) {
                notes.add("dropped legacy '$old' (kept '$new')")
            } else {
                out[new] = v
                notes.add("renamed '$old' to '$new'")
            }
        }
        return Result(out, notes)
    }
}
