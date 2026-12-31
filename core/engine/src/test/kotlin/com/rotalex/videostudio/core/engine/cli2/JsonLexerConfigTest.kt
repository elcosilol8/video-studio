package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonLexerConfigTest {
    @Test fun jsonRoundTrip() {
        val source =
            """{"name":"día","n":42,"f":1.5,"ok":true,"nil":null,""" +
                """"list":[1,"two",false],"nested":{"a":{"b":[3]}}}"""
        val parsed = Json.parse(source)
        assertEquals(source, Json.write(parsed))
        val pretty = Json.write(parsed, pretty = true)
        assertEquals(parsed, Json.parse(pretty))
        val obj = parsed as JsonValue.Obj
        assertEquals("día", obj.str("name"))
        assertEquals(42L, obj.long("n"))
        assertEquals(true, obj.bool("ok"))
    }

    @Test fun jsonEscapesAndUnicode() {
        val parsed = Json.parse(""" "a\nb\"c\\dA😀" """.trim()) as JsonValue.Str
        assertEquals("a\nb\"c\\dA😀", parsed.value)
        assertEquals("\"a\\nb\"", Json.quote("a\nb"))
    }

    @Test fun jsonErrorsCarryPosition() {
        val e =
            assertThrows(JsonParseException::class.java) {
                Json.parse("{\n  \"a\": }")
            }
        assertEquals(2, e.line)
        assertThrows(JsonParseException::class.java) { Json.parse("[1,") }
        assertThrows(JsonParseException::class.java) { Json.parse("{} extra") }
        assertNull(Json.parseOrNull("not json"))
    }

    @Test fun jsonNumbersKeepIntegerShape() {
        assertEquals("42", Json.write(JsonValue.Num(42)))
        assertEquals("1.5", Json.write(JsonValue.Num(1.5)))
        val parsed = Json.parse("[1e3, -0.5]") as JsonValue.Arr
        assertEquals(1000.0, (parsed.items[0] as JsonValue.Num).value)
    }

    @Test fun jsonPathQuery() {
        val doc =
            Json.parse(
                """{"account":{"plan":"creator"},"items":[{"id":"a"},{"id":"b"}]}""",
            )
        assertEquals("creator", Json.query(doc, "$.account.plan")?.display())
        assertEquals("b", Json.query(doc, "items[1].id")?.display())
        assertEquals("b", Json.query(doc, "items[-1].id")?.display())
        val ids = Json.query(doc, "items[*].id") as JsonValue.Arr
        assertEquals(listOf("a", "b"), ids.items.map { it.display() })
        assertNull(Json.query(doc, "missing.deep"))
    }

    @Test fun jsonMergeDiffFlattenCanonical() {
        val base = Json.parse("""{"a":1,"b":{"x":1,"y":2}}""")
        val overlay = Json.parse("""{"b":{"y":3,"z":4},"c":5}""")
        val merged = Json.merge(base, overlay)
        assertEquals(
            """{"a":1,"b":{"x":1,"y":3,"z":4},"c":5}""",
            Json.canonical(merged),
        )
        val diff = Json.diff(base, merged)
        assertTrue(diff.any { it.path == "$.b.y" && it.kind == "changed" })
        assertTrue(diff.any { it.path == "$.c" && it.kind == "added" })
        assertEquals(emptyList<Json.DiffEntry>(), Json.diff(base, base))
        val flat = Json.flatten(merged)
        assertEquals(3.0, (flat["b.y"] as JsonValue.Num).value)
        // Canonical form is key-order independent.
        assertEquals(
            Json.sha256Hex(Json.parse("""{"a":1,"b":2}""")),
            Json.sha256Hex(Json.parse("""{"b":2,"a":1}""")),
        )
    }

    @Test fun lexerQuotingAndExpansion() {
        val env = mapOf("ACCOUNT" to "hazlo", "EMPTY" to "")
        val argv =
            ShellLexer.argv(
                """video create "día 7" --project 'my proj' -a ${'$'}ACCOUNT --x=${'$'}{MISSING:-fallback} --y=${'$'}{EMPTY:-def}""",
                env,
            )
        assertEquals(
            listOf(
                "video",
                "create",
                "día 7",
                "--project",
                "my proj",
                "-a",
                "hazlo",
                "--x=fallback",
                "--y=def",
            ),
            argv,
        )
        val home = ShellLexer.argv("asset add ~/img.png", home = "/home/j")
        assertEquals("/home/j/img.png", home[2])
        val comment = ShellLexer.argv("project list # trailing")
        assertEquals(listOf("project", "list"), comment)
        val escaped = ShellLexer.argv("""echo a\ b \"q\"""")
        assertEquals(listOf("echo", "a b", "\"q\""), escaped)
    }

    @Test fun lexerOperatorsAndStages() {
        val tokens = ShellLexer.tokenize("render list --format json | grep done && echo ok > out.txt")
        val stages = ShellLexer.stages(tokens)
        assertEquals(3, stages.size)
        assertEquals(listOf("render", "list", "--format", "json"), stages[0].argv)
        assertEquals(TokenKind.PIPE, stages[1].joinerBefore)
        assertEquals(TokenKind.AND_IF, stages[2].joinerBefore)
        assertEquals(listOf(TokenKind.REDIRECT_OUT to "out.txt"), stages[2].redirects)
    }

    @Test fun lexerErrors() {
        assertThrows(LexException::class.java) { ShellLexer.argv("echo 'open") }
        assertThrows(LexException::class.java) { ShellLexer.argv("echo \"open") }
        assertThrows(LexException::class.java) { ShellLexer.argv("echo \${OPEN") }
    }

    @Test fun globMatching() {
        assertTrue(ShellLexer.globMatch("dia-*", "dia-7"))
        assertTrue(ShellLexer.globMatch("dia-?", "dia-7"))
        assertFalse(ShellLexer.globMatch("dia-?", "dia-77"))
        assertTrue(ShellLexer.globMatch("[a-c]at", "bat"))
        assertFalse(ShellLexer.globMatch("[!a-c]at", "bat"))
        assertTrue(ShellLexer.hasGlob("*.png"))
        assertFalse(ShellLexer.hasGlob("plain.png"))
    }

    @Test fun logicalLinesJoinContinuations() {
        val script = "video create dia-1 \\\n  --project reels\necho done"
        val lines = ShellLexer.logicalLines(script)
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("--project"))
    }

    @Test fun configParseProfilesAndErrors() {
        val parsed =
            ConfigParser.parse(
                """
                # comment
                account = "hazlo-ahora"
                [output]
                format = "json"
                width = 120
                [publish]
                default-platforms = ["instagram", "threads"]
                [profile.work]
                account = "rotalexdev"
                [profile.work.output]
                format = "yaml"
                broken line here
                """.trimIndent(),
            )
        assertEquals("hazlo-ahora", parsed.values["account"])
        assertEquals("json", parsed.values["output.format"])
        assertEquals("120", parsed.values["output.width"])
        assertEquals("instagram,threads", parsed.values["publish.default-platforms"])
        assertEquals("rotalexdev", parsed.profiles["work"]?.get("account"))
        assertEquals("yaml", parsed.profiles["work"]?.get("output.format"))
        assertTrue(parsed.errors.any { it.contains("broken") || it.contains("expected") })
    }

    @Test fun configLayeringPrecedence() {
        val file =
            """
            account = "from-file"
            [output]
            format = "json"
            [profile.work]
            account = "from-profile"
            """.trimIndent()
        val resolved =
            resolveConfig(
                file,
                profile = "work",
                env = mapOf("VS_OUTPUT_FORMAT" to "yaml"),
            )
        assertEquals("from-profile", resolved["account"])
        assertEquals(ValueSource.PROFILE, resolved.sourceOfOrDefault("account"))
        assertEquals("yaml", resolved["output.format"])
        assertEquals(ValueSource.ENV, resolved.sources["output.format"])
        // Defaults fill the rest.
        assertEquals("auto", resolved["output.color"])
        assertEquals(ValueSource.DEFAULT, resolved.sources["output.color"])
    }

    private fun CliConfig.sourceOfOrDefault(key: String): ValueSource = sources[key] ?: ValueSource.DEFAULT

    @Test fun configSerializeRoundTrip() {
        val values =
            mapOf(
                "account" to "hazlo",
                "output.format" to "json",
                "output.width" to "120",
                "publish.require-approval" to "true",
                "publish.default-platforms" to "instagram,threads",
            )
        val text = ConfigParser.serialize(values)
        val reparsed = ConfigParser.parse(text)
        assertEquals(values, reparsed.values)
        assertTrue(reparsed.errors.isEmpty(), reparsed.errors.toString())
    }

    @Test fun configSchemaValidation() {
        val problems =
            ConfigSchema.validate(
                mapOf(
                    "output.format" to "banana",
                    "unknown.key" to "x",
                    "render.workers" to "4",
                ),
            )
        assertEquals(2, problems.size)
        assertTrue(problems.any { it.contains("output.format") })
        assertTrue(problems.any { it.contains("unknown.key") })
    }

    @Test fun configSecretsRedacted() {
        val config = CliConfig(mapOf("auth.token" to "s3cr3t", "account" to "h"))
        val json = Json.write(config.toJson())
        assertFalse(json.contains("s3cr3t"))
        assertTrue(json.contains("***"))
        assertTrue(CliConfig.isSecretKey("auth.token"))
        assertFalse(CliConfig.isSecretKey("account"))
    }

    @Test fun configMigrationRenamesLegacyKeys() {
        val result =
            ConfigMigration.migrate(
                mapOf(
                    "format" to "json",
                    "workers" to "4",
                    "account" to "h",
                ),
            )
        assertEquals("json", result.values["output.format"])
        assertEquals("4", result.values["render.workers"])
        assertEquals(2, result.notes.size)
        // Existing new key wins over legacy.
        val clash =
            ConfigMigration.migrate(
                mapOf(
                    "format" to "json",
                    "output.format" to "yaml",
                ),
            )
        assertEquals("yaml", clash.values["output.format"])
    }

    @Test fun xdgPaths() {
        val linux = CliPaths.resolve("/home/j", emptyMap(), "linux")
        assertEquals("/home/j/.config/video-studio/config.toml", linux.configFile)
        val xdg =
            CliPaths.resolve(
                "/home/j",
                mapOf("XDG_CONFIG_HOME" to "/cfg"),
                "linux",
            )
        assertEquals("/cfg/video-studio/config.toml", xdg.configFile)
        val mac = CliPaths.resolve("/Users/j", emptyMap(), "darwin")
        assertTrue(mac.configDir.contains("Application Support"))
        val win =
            CliPaths.resolve(
                "C:/Users/j",
                mapOf("APPDATA" to "C:/Users/j/AppData/Roaming"),
                "windows",
            )
        assertTrue(win.configDir.contains("video-studio"))
    }
}
