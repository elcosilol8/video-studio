package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class RecipeCliTokensTest {
    private val cleanRecipe =
        """
        video: hazlo-d01
        account: hazlo-ahora
        canvas: 1080x1920
        palette: background #0A1128, ink #FFFFFF, accent #FFC300, neutral-1 #3F454F neutral
        typography: display=Archivo, body=Archivo, mono=JetBrains Mono, display-size=100, support-size=40, caption-size=52

        scene: s1 duration=4500
          idea: Empezar cuesta menos que seguir postergando
          beat: El contador pasa de cero a tres minutos
          hook: Hacé esto hoy
          text: display "Hacé esto hoy" id=title size=100 color=#FFFFFF bold
          text: support "Tres minutos alcanzan" id=support size=40 color=#DCE6F5
          caption: size=52 band=80,1320,920,180 karaoke
          motion: easing=exponential-out target=title declared
          motion: moments=1 reduced-motion
          background: solid
          containers: card radius=24 title=title
        end
        """.trimIndent()

    private val productMd =
        """
        # PRODUCT hazlo-ahora
        account: hazlo-ahora

        ## Audience
        Personas que postergan

        ## Job
        Una micro-acción hoy
        """.trimIndent()

    private val designMd =
        """
        # DESIGN hazlo-ahora

        ## Palette
        - background: #0A1128
        - ink: #FFFFFF
        - accent: #FFC300

        ## Typography
        - display: Archivo
        - body: Archivo
        - mono: JetBrains Mono

        ## Bans
        - gradient-text
        - nested-cards
        - kicker
        """.trimIndent()

    private fun command(files: Map<String, String>): DesignCheckCommand = DesignCheckCommand(MapDesignCliIo(files))

    private fun baseFiles(recipe: String = cleanRecipe): Map<String, String> =
        mapOf(
            "recipe.txt" to recipe,
            "PRODUCT.md" to productMd,
            "DESIGN.md" to designMd,
        )

    // Recipe parser --------------------------------------------------------

    @Test
    public fun `parses a full clean recipe`() {
        val result = parseRecipe(cleanRecipe)
        assertTrue(result.isUsable, result.diagnostics.toString())
        val design = result.design!!
        assertEquals("hazlo-d01", design.id)
        assertEquals("hazlo-ahora", design.accountId)
        assertEquals(1, design.scenes.size)
        val scene = design.scenes.single()
        assertEquals(4500, scene.durationMs)
        assertEquals("Hacé esto hoy", scene.hookText)
        assertEquals(2, scene.texts.size)
        assertEquals(52, scene.captions!!.sizePx)
        assertEquals(
            EasingKind.EXPONENTIAL_OUT,
            scene.motion.easings
                .single()
                .kind,
        )
        assertTrue(scene.motion.hasReducedMotionVariant)
        assertEquals(1, scene.containers.maxCardDepth())
    }

    @Test
    public fun `parsed clean recipe passes the checker`() {
        val design = parseRecipe(cleanRecipe).design!!
        val report = Fixtures.check(design, measurements = null)
        assertEquals(0, report.exitCode, renderHumanReport(report))
    }

    @Test
    public fun `recipe round trip preserves the checked design`() {
        val design = parseRecipe(cleanRecipe).design!!
        val rendered = renderRecipe(design)
        val reparsed = parseRecipe(rendered)
        assertTrue(reparsed.isUsable, reparsed.diagnostics.toString())
        val reportBefore = Fixtures.check(design, measurements = null)
        val reportAfter = Fixtures.check(reparsed.design!!, measurements = null)
        assertEquals(reportBefore.exitCode, reportAfter.exitCode)
        assertEquals(reportBefore.score!!.score, reportAfter.score!!.score)
        assertEquals(
            design.scenes
                .single()
                .texts.size,
            reparsed.design.scenes
                .single()
                .texts.size,
        )
    }

    @Test
    public fun `unknown keys are errors with line numbers`() {
        val recipe = cleanRecipe.replace("hook:", "hock:")
        val result = parseRecipe(recipe)
        assertFalse(result.isUsable)
        assertTrue(result.errors.any { it.message.contains("unknown key 'hock'") && it.line > 1 })
    }

    @Test
    public fun `missing video or account id is an error`() {
        val result = parseRecipe("scene: s1 duration=1000\nend")
        assertNull(result.design)
        assertTrue(result.errors.any { it.message.contains("video") })
        assertTrue(result.errors.any { it.message.contains("account") })
    }

    @Test
    public fun `unclosed scene is an error but still builds`() {
        val recipe = cleanRecipe.removeSuffix("end")
        val result = parseRecipe(recipe)
        assertTrue(result.errors.any { it.message.contains("missing its closing 'end'") })
        assertNotNull(result.design)
    }

    @Test
    public fun `waivers parse with scope and reason`() {
        val recipe =
            cleanRecipe.replace(
                "scene: s1",
                "waiver: D-02 scene=s1 element=accent-2 reason=data series color\n\nscene: s1",
            )
        val design = parseRecipe(recipe).design!!
        val waiver = design.waivers.single()
        assertEquals("D-02", waiver.ruleId)
        assertEquals(WaiverScope.ElementScope("s1", "accent-2"), waiver.scope)
        assertEquals("data series color", waiver.reason)
    }

    @Test
    public fun `defects declared in recipe text are caught by rules`() {
        val recipe =
            """
            video: slop-01
            account: hazlo-ahora
            palette: background #111111, ink #FFFFFF, accent #7C3AED, accent-2 #2563EB accent
            typography: display=Inter, body=Inter, mono=JetBrains Mono, display-size=96, support-size=40, caption-size=36

            scene: s1 duration=4000
              text: kicker "PRODUCTIVIDAD" size=28 color=#7C3AED uppercase tracking=0.18
              text: display "Gradient headline" size=96 color=#FFFFFF gradient=#7C3AED..#2563EB
              caption: size=36 band=80,1600,920,180
              motion: easing=bounce target=title
              background: gradient gradient=#7C3AED..#2563EB
              containers: card > card
            end
            """.trimIndent()
        val design = parseRecipe(recipe).design!!
        val report = Fixtures.check(design, measurements = null)
        assertEquals(1, report.exitCode)
        val failing =
            report.ruleResults
                .filter { it.status == FindingStatus.FAIL }
                .map { it.rule.code }
        assertTrue("D-01" in failing, failing.toString())
        assertTrue("D-03" in failing, failing.toString())
        assertTrue("D-04" in failing, failing.toString())
        assertTrue("D-08" in failing, failing.toString())
        assertTrue("D-11" in failing, failing.toString())
    }

    @Test
    public fun `measurement grid background parses as declared`() {
        val recipe =
            cleanRecipe.replace(
                "background: solid",
                "background: grid-measurement cell=48 measurement",
            )
        val design = parseRecipe(recipe).design!!
        val background = design.scenes.single().background
        assertEquals(BackgroundKind.GRID_MEASUREMENT, background.kind)
        assertTrue(background.gridDeclaredAsMeasurement)
        assertEquals(48, background.gridCellPx)
    }

    // CLI ------------------------------------------------------------------

    @Test
    public fun `cli check clean recipe exits 0`() {
        val result =
            command(baseFiles()).run(
                listOf("check", "--recipe", "recipe.txt", "--product", "PRODUCT.md", "--design", "DESIGN.md"),
            )
        assertEquals(0, result.exitCode, result.stdout + result.stderr)
        assertTrue(result.stdout.contains("verdict: OK"))
    }

    @Test
    public fun `cli check findings exit 1 and json parses`() {
        val broken = cleanRecipe.replace("idea: Empezar cuesta menos que seguir postergando", "")
        val result =
            command(baseFiles(broken)).run(
                listOf("check", "--recipe", "recipe.txt", "--design", "DESIGN.md", "--json"),
            )
        assertEquals(1, result.exitCode)
        val json = parseJson(result.stdout) as JsonValue.Obj
        assertEquals(1.0, (json["exitCode"] as JsonValue.Num).value)
    }

    @Test
    public fun `cli unreadable recipe exits 2`() {
        val result = command(emptyMap()).run(listOf("check", "--recipe", "nope.txt"))
        assertEquals(2, result.exitCode)
        assertTrue(result.stderr.contains("cannot read recipe"))
    }

    @Test
    public fun `cli bad arguments exit 2 with usage`() {
        val unknown = command(baseFiles()).run(listOf("check", "--frobnicate"))
        assertEquals(2, unknown.exitCode)
        assertTrue(unknown.stderr.contains("unknown flag"))
        val noRecipe = command(baseFiles()).run(listOf("check"))
        assertEquals(2, noRecipe.exitCode)
        val badVerb =
            command(baseFiles()).run(
                listOf("adjust", "--recipe", "recipe.txt", "--verb", "sparkle"),
            )
        assertEquals(2, badVerb.exitCode)
    }

    @Test
    public fun `cli help exits 0`() {
        val result = command(emptyMap()).run(listOf("--help"))
        assertEquals(0, result.exitCode)
        assertTrue(result.stdout.contains("design-check"))
        assertTrue(result.stdout.contains("exit codes: 0 ok, 1 findings, 2 could not check"))
    }

    @Test
    public fun `cli gate flag reports decision and exit code`() {
        val broken = cleanRecipe.replace("beat: El contador pasa de cero a tres minutos", "")
        val result =
            command(baseFiles(broken)).run(
                listOf("check", "--recipe", "recipe.txt", "--gate"),
            )
        assertEquals(1, result.exitCode)
        assertTrue(result.stdout.contains("gate: fail"))
    }

    @Test
    public fun `cli without context files declares defaults`() {
        val result =
            command(mapOf("recipe.txt" to cleanRecipe)).run(
                listOf("check", "--recipe", "recipe.txt"),
            )
        assertTrue(result.stdout.contains("PRODUCT.md missing"))
        assertTrue(result.stdout.contains("DESIGN.md missing"))
    }

    @Test
    public fun `cli score prints summary line and json`() {
        val human = command(baseFiles()).run(listOf("score", "--recipe", "recipe.txt"))
        assertEquals(0, human.exitCode)
        assertTrue(human.stdout.contains("hazlo-d01:"))
        assertTrue(human.stdout.contains("(A)"))
        val json = command(baseFiles()).run(listOf("score", "--recipe", "recipe.txt", "--json"))
        val parsed = parseJson(json.stdout) as JsonValue.Obj
        assertEquals(100.0, (parsed["score"] as JsonValue.Num).value)
    }

    @Test
    public fun `cli adjust prints changes and adjusted recipe`() {
        val sloppy =
            cleanRecipe.replace(
                "motion: easing=exponential-out target=title declared",
                "motion: easing=bounce target=title",
            )
        val result =
            command(baseFiles(sloppy)).run(
                listOf("adjust", "--recipe", "recipe.txt", "--verb", "animate", "--design", "DESIGN.md"),
            )
        assertEquals(0, result.exitCode, result.stderr)
        assertTrue(result.stdout.contains("animate:"))
        assertTrue(result.stdout.contains("exponential ease-out"))
        assertTrue(result.stdout.contains("scene: s1"))
        assertFalse(result.stdout.contains("easing=bounce"))
    }

    @Test
    public fun `cli adjust json carries recipe and score after`() {
        val result =
            command(baseFiles()).run(
                listOf("adjust", "--recipe", "recipe.txt", "--verb", "bolder", "--json"),
            )
        assertEquals(0, result.exitCode)
        val json = parseJson(result.stdout) as JsonValue.Obj
        assertNotNull(json["recipe"])
        assertNotNull(json["changes"])
        assertEquals(100.0, (json["scoreAfter"] as JsonValue.Num).value)
    }

    @Test
    public fun `cli tokens formats json css kotlin`() {
        val json = command(baseFiles()).run(listOf("tokens", "--recipe", "recipe.txt"))
        assertEquals(0, json.exitCode)
        val parsed = parseJson(json.stdout) as JsonValue.Obj
        assertEquals("hazlo-d01", (parsed["sourceVideo"] as JsonValue.Str).value)
        val css =
            command(baseFiles()).run(
                listOf("tokens", "--recipe", "recipe.txt", "--format", "css"),
            )
        assertTrue(css.stdout.contains("--color-accent: #FFC300;"))
        val kotlin =
            command(baseFiles()).run(
                listOf("tokens", "--recipe", "recipe.txt", "--format", "kotlin"),
            )
        assertTrue(kotlin.stdout.contains("COLOR_ACCENT"))
        assertTrue(kotlin.stdout.contains("#FFC300"))
    }

    @Test
    public fun `arg parser handles equals form and defaults`() {
        val parsed = parseDesignArgs(listOf("--recipe=r.txt", "--json", "--verb=polish"))
        assertEquals("r.txt", parsed.recipePath)
        assertTrue(parsed.json)
        assertEquals(listOf(AdjustVerb.POLISH), parsed.adjustVerbs)
        assertNull(parsed.error)
        val positional = parseDesignArgs(listOf("tokens", "r.txt"))
        assertEquals("tokens", positional.subcommand)
        assertEquals("r.txt", positional.recipePath)
    }

    // Tokens ---------------------------------------------------------------

    @Test
    public fun `extracts named deduplicated tokens`() {
        val tokens = extractTokens(Fixtures.design(), Fixtures.check().score)
        assertEquals("hazlo-d01", tokens.sourceVideoId)
        assertEquals(100, tokens.sourceScore)
        assertEquals("#FFC300", tokens.tokenNamed("color-accent")!!.value)
        assertEquals("#0A1128", tokens.tokenNamed("color-background")!!.value)
        assertEquals("Archivo", tokens.tokenNamed("font-display")!!.value)
        assertEquals("52px", tokens.tokenNamed("caption-size")!!.value)
        assertEquals("220px", tokens.tokenNamed("safe-top")!!.value)
        assertEquals("420px", tokens.tokenNamed("safe-bottom")!!.value)
        val names = tokens.all.map { it.name }
        assertEquals(names.size, names.distinct().size)
    }

    @Test
    public fun `token exports render in all formats`() {
        val tokens = extractTokens(Fixtures.design())
        val json = tokensToJson(tokens)
        assertNotNull(json["colors"])
        val css = renderTokensCss(tokens)
        assertTrue(css.startsWith("/* design tokens from hazlo-d01"))
        assertTrue(css.contains(":root {"))
        val kotlin = renderTokensKotlin(tokens, objectName = "HazloTokens")
        assertTrue(kotlin.contains("public object HazloTokens"))
        assertTrue(kotlin.contains("FONT_DISPLAY"))
    }

    @Test
    public fun `tokens refuse structurally broken designs`() {
        assertThrows(IllegalArgumentException::class.java) {
            extractTokens(Fixtures.design(scenes = emptyList()))
        }
    }

    @Test
    public fun `context from tokens closes the loop`() {
        val tokens = extractTokens(Fixtures.design())
        val context = contextFromTokens(tokens, bans = setOf(DesignBan.KICKER))
        assertEquals(Fixtures.accent, context.accent)
        assertEquals("Archivo", context.displayFont)
        assertEquals(52, context.captionMinPxOverride)
        assertTrue(context.bans(DesignBan.KICKER))
    }
}
