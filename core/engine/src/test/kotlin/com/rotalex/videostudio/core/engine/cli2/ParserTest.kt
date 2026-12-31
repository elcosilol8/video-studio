package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParserTest {
    private val root = FactoryCommands.root()

    private fun success(
        argv: List<String>,
        options: ParserOptions = ParserOptions(),
    ): ParsedCommand {
        val result = CliParser.parse(root, argv, options)
        assertTrue(result is ParseResult.Success, "expected success, got $result")
        return (result as ParseResult.Success).parsed
    }

    private fun failure(
        argv: List<String>,
        options: ParserOptions = ParserOptions(),
    ): ParseResult.Failure {
        val result = CliParser.parse(root, argv, options)
        assertTrue(result is ParseResult.Failure, "expected failure, got $result")
        return result as ParseResult.Failure
    }

    @Test fun specTreeIsSound() {
        val problems = validateSpecTree(root)
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun catalogCoversFactorySurfaces() {
        val leaves = root.leafPaths().map { it.joinToString(" ") }
        for (expected in listOf(
            "vs account create",
            "vs account member invite",
            "vs project list",
            "vs video create",
            "vs preset list",
            "vs render enqueue",
            "vs queue stats",
            "vs schedule add",
            "vs publish now",
            "vs analytics summary",
            "vs cache clear",
            "vs config set",
            "vs auth status",
            "vs doctor",
            "vs completion generate",
            "vs batch run",
            "vs mcp tools",
            "vs tui",
            "vs version",
        )) {
            assertTrue(expected in leaves, "missing $expected in $leaves")
        }
        assertTrue(leaves.size >= 55, "catalog too small: ${leaves.size}")
    }

    @Test fun parsesSubcommandOptionsAndPositionals() {
        val parsed =
            success(
                listOf(
                    "video",
                    "create",
                    "dia-7",
                    "--project",
                    "reels",
                    "--preset=story-arc",
                    "--duration",
                    "1m30s",
                    "--tag",
                    "reel",
                    "--tag",
                    "dia",
                ),
            )
        assertEquals(listOf("vs", "video", "create"), parsed.path)
        assertEquals("dia-7", parsed.arg("slug"))
        assertEquals("reels", parsed.string("project"))
        assertEquals("story-arc", parsed.string("preset"))
        assertEquals(90_000L, parsed.durationMs("duration"))
        assertEquals(listOf("reel", "dia"), parsed.strings("tag"))
        assertEquals("human", parsed.string("format")) // default applied
        assertEquals(ValueSource.DEFAULT, parsed.sourceOf("format"))
        assertEquals(ValueSource.CLI, parsed.sourceOf("project"))
    }

    @Test fun globalOptionsWorkBeforeAndAfterSubcommand() {
        val before =
            success(
                listOf(
                    "--format",
                    "json",
                    "project",
                    "list",
                    "-a",
                    "hazlo",
                ),
            )
        assertEquals(OutputFormat.JSON, before.format())
        assertEquals("hazlo", before.string("account"))
        val after =
            success(
                listOf(
                    "project",
                    "list",
                    "-a",
                    "hazlo",
                    "--format=json",
                ),
            )
        assertEquals(OutputFormat.JSON, after.format())
    }

    @Test fun bundledShortFlagsAndAttachedValues() {
        val parsed = success(listOf("project", "list", "-yq", "-ahazlo"))
        assertTrue(parsed.flag("yes"))
        assertTrue(parsed.flag("quiet"))
        assertEquals("hazlo", parsed.string("account"))
        val eq = success(listOf("project", "list", "-a=hazlo"))
        assertEquals("hazlo", eq.string("account"))
    }

    @Test fun aliasesResolve() {
        val parsed = success(listOf("proj", "list", "-a", "hazlo"))
        assertEquals(listOf("vs", "project", "list"), parsed.path)
        val sched = success(listOf("sched", "list", "-a", "hazlo"))
        assertEquals("schedule", sched.path[1])
    }

    @Test fun negationOfNegatableFlags() {
        val on = success(listOf("project", "list", "-a", "h", "--archived"))
        assertTrue(on.flag("archived"))
        val off =
            success(
                listOf(
                    "project",
                    "list",
                    "-a",
                    "h",
                    "--archived",
                    "--no-archived",
                ),
            )
        assertFalse(off.flag("archived"))
    }

    @Test fun terminatorStopsOptionParsing() {
        val parsed = success(listOf("publish", "check", "--", "--not-an-option"))
        assertEquals("--not-an-option", parsed.arg("caption"))
    }

    @Test fun unknownCommandSuggests() {
        val fail = failure(listOf("projet", "list"))
        assertEquals("unknown-command", fail.error.code)
        assertTrue(fail.error.hint!!.contains("project"))
        assertEquals(ExitCode.USAGE, fail.error.exit)
    }

    @Test fun unknownOptionSuggests() {
        val fail = failure(listOf("project", "list", "--acount", "h"))
        assertEquals("unknown-option", fail.error.code)
        assertTrue(fail.error.hint!!.contains("--account"))
    }

    @Test fun missingRequiredOptionAndArgument() {
        val noProject = failure(listOf("video", "create", "dia-1"))
        assertEquals("missing-option", noProject.error.code)
        assertTrue(noProject.error.message.contains("--project"))
        val noSlug = failure(listOf("video", "create", "--project", "reels"))
        assertEquals("missing-argument", noSlug.error.code)
    }

    @Test fun invalidValuesAreRejectedWithShape() {
        val badDuration =
            failure(
                listOf(
                    "video",
                    "create",
                    "dia-1",
                    "--project",
                    "reels",
                    "--duration",
                    "soon",
                ),
            )
        assertEquals("invalid-value", badDuration.error.code)
        assertTrue(badDuration.error.message.contains("duration"))
        val badChoice =
            failure(
                listOf(
                    "account",
                    "create",
                    "x",
                    "--plan",
                    "mega",
                ),
            )
        assertEquals("invalid-value", badChoice.error.code)
        assertTrue(badChoice.error.hint!!.contains("creator"))
        val badRange = failure(listOf("project", "list", "--limit", "5000"))
        assertEquals("invalid-value", badRange.error.code)
        assertTrue(badRange.error.message.contains("1000"))
        val badSlug =
            failure(
                listOf(
                    "project",
                    "create",
                    "Not A Slug",
                    "-a",
                    "h",
                ),
            )
        assertEquals("invalid-value", badSlug.error.code)
    }

    @Test fun conflictingOptionsRejected() {
        val fail =
            failure(
                listOf(
                    "project",
                    "list",
                    "--cursor",
                    "abc",
                    "--offset",
                    "5",
                ),
            )
        assertEquals("conflicting-options", fail.error.code)
        val verboseQuiet = failure(listOf("project", "list", "-v", "-q"))
        assertEquals("conflicting-options", verboseQuiet.error.code)
    }

    @Test fun envAndConfigFallbackWithProvenance() {
        val parsed =
            success(
                listOf("project", "list"),
                ParserOptions(
                    env = mapOf("VS_ACCOUNT" to "from-env"),
                    config =
                        mapOf(
                            "output.format" to "json",
                            "account" to "from-config",
                        ),
                ),
            )
        assertEquals("from-env", parsed.string("account"))
        assertEquals(ValueSource.ENV, parsed.sourceOf("account"))
        assertEquals(OutputFormat.JSON, parsed.format())
        assertEquals(ValueSource.CONFIG, parsed.sourceOf("format"))
        // CLI beats both.
        val cli =
            success(
                listOf("project", "list", "-a", "from-cli"),
                ParserOptions(env = mapOf("VS_ACCOUNT" to "from-env")),
            )
        assertEquals("from-cli", cli.string("account"))
        assertEquals(ValueSource.CLI, cli.sourceOf("account"))
    }

    @Test fun helpAndVersionInterception() {
        assertTrue(CliParser.parse(root, listOf("--help")) is ParseResult.Help)
        assertTrue(CliParser.parse(root, listOf("project")) is ParseResult.Help)
        assertTrue(
            CliParser.parse(root, listOf("project", "list", "--help"))
                is ParseResult.Help,
        )
        assertTrue(CliParser.parse(root, listOf("--version")) is ParseResult.Version)
        val groupHelp = CliParser.parse(root, listOf("render")) as ParseResult.Help
        assertEquals(listOf("vs", "render"), groupHelp.path)
    }

    @Test fun abbreviationsOnlyWhenEnabled() {
        val off = failure(listOf("project", "list", "--acc", "h"))
        assertEquals("unknown-option", off.error.code)
        val on =
            success(
                listOf("project", "list", "--acc", "h"),
                ParserOptions(allowAbbreviations = true),
            )
        assertEquals("h", on.string("account"))
    }

    @Test fun repeatedScalarWarnsAndLastWins() {
        val parsed = success(listOf("project", "list", "-a", "one", "-a", "two"))
        assertEquals("two", parsed.string("account"))
        assertTrue(parsed.warnings.any { it.contains("more than once") })
    }

    @Test fun commaListsExpandForMultipleOptions() {
        val parsed =
            success(
                listOf(
                    "video",
                    "create",
                    "d1",
                    "--project",
                    "r",
                    "--tag",
                    "a,b,c",
                ),
            )
        assertEquals(listOf("a", "b", "c"), parsed.strings("tag"))
    }

    @Test fun negativeNumbersAreValuesNotOptions() {
        val spec =
            command("tool") {
                sub("shift") {
                    opt("by", ValueType.INT, "amount")
                    arg("name")
                }
            }
        val result = CliParser.parse(spec, listOf("shift", "--by", "-5", "x"))
        assertTrue(result is ParseResult.Success, "$result")
        assertEquals(-5, (result as ParseResult.Success).parsed.int("by"))
    }

    @Test fun unexpectedPositionalRejected() {
        val fail = failure(listOf("account", "show", "one", "two"))
        assertEquals("unexpected-argument", fail.error.code)
    }

    @Test fun missingOptionValue() {
        val fail = failure(listOf("project", "list", "--account"))
        assertEquals("missing-value", fail.error.code)
    }

    @Test fun validateTypes() {
        assertNull(ValueType.DURATION.validate("1m30s"))
        assertNotNull(ValueType.DURATION.validate("later"))
        assertNull(ValueType.RESOLUTION.validate("reel"))
        assertNull(ValueType.COLOR.validate("#FFC300"))
        assertNotNull(ValueType.COLOR.validate("red"))
        assertNull(ValueType.DATE.validate("2028-02-29"))
        assertNotNull(ValueType.DATE.validate("2027-02-29"))
        assertNull(ValueType.CRON.validate("0 19 * * 1-5"))
        assertNotNull(ValueType.CRON.validate("99 * * * *"))
    }

    @Test fun durationAndBytesParsing() {
        assertEquals(45_000L, Validate.parseDurationMs("45"))
        assertEquals(45_000L, Validate.parseDurationMs("45s"))
        assertEquals(90_500L, Validate.parseDurationMs("1m30.5s"))
        assertEquals(90_000L, Validate.parseDurationMs("01:30"))
        assertEquals(3_723_000L, Validate.parseDurationMs("1:02:03"))
        assertNull(Validate.parseDurationMs("1:99"))
        assertEquals("1:30", Validate.formatDurationMs(90_000))
        assertEquals(512_000_000L, Validate.parseBytes("512MB"))
        assertEquals(1_610_612_736L, Validate.parseBytes("1.5GiB"))
        assertEquals("1.5 GiB", Validate.formatBytes(1_610_612_736L))
    }

    @Test fun semverOrdering() {
        val a = SemVer.parse("1.2.3")!!
        val b = SemVer.parse("1.2.4")!!
        val pre = SemVer.parse("1.2.4-beta.1")!!
        assertTrue(a < b)
        assertTrue(pre < b)
        assertEquals("2.0.0", a.bumpMajor().toString())
        assertNull(SemVer.parse("1.2"))
    }

    @Test fun cronMatching() {
        assertTrue(Validate.cronMatches("0 19 * * *", 0, 19, 4, 1, 1))
        assertFalse(Validate.cronMatches("0 19 * * *", 30, 19, 4, 1, 1))
        assertTrue(Validate.cronMatches("*/15 * * * *", 45, 3, 4, 1, 1))
        assertFalse(Validate.cronMatches("*/15 * * * *", 46, 3, 4, 1, 1))
        assertTrue(Validate.cronMatches("0 9 * * 1-5", 0, 9, 4, 1, 3))
        assertFalse(Validate.cronMatches("0 9 * * 1-5", 0, 9, 4, 1, 0))
    }

    @Test fun seededRngIsDeterministic() {
        val a = SeededRng(7)
        val b = SeededRng(7)
        assertEquals((1..5).map { a.id("prj") }, (1..5).map { b.id("prj") })
        val shuffled = SeededRng(3).shuffled((1..20).toList())
        assertEquals((1..20).toSet(), shuffled.toSet())
        assertEquals(shuffled, SeededRng(3).shuffled((1..20).toList()))
    }

    @Test fun textUtilWidthWrapSuggest() {
        assertEquals(4, TextUtil.displayWidth("ab\u4E2D")) // wide char counts 2
        assertEquals(3, TextUtil.displayWidth("\u001B[31mabc\u001B[0m"))
        assertEquals("abcd…", TextUtil.truncate("abcdefgh", 5))
        val wrapped = TextUtil.wrap("one two three four five", 9)
        assertTrue(wrapped.all { it.length <= 9 })
        assertEquals(
            listOf("project"),
            TextUtil.suggest(
                "projet",
                listOf("project", "preset", "publish"),
            ),
        )
        assertNotNull(TextUtil.fuzzyScore("prjlst", "project list"))
        assertNull(TextUtil.fuzzyScore("zzz", "project list"))
        assertEquals("dia-7-hola", TextUtil.slugify("Día 7: ¡Hola!"))
        assertEquals("'a b'", TextUtil.shellQuote("a b"))
        assertEquals("plain", TextUtil.shellQuote("plain"))
    }
}
