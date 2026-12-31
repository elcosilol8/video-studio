package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class ContextTest {
    @Test
    public fun `parses product audience job constraints and tone`() {
        val context = Fixtures.context()
        assertEquals("hazlo-ahora", context.product.accountId)
        assertEquals("Personas que postergan tareas cortas", context.product.audience)
        assertEquals("Convertir intención en una micro-acción hoy", context.product.job)
        assertEquals(listOf("Sin cara en cámara", "Un solo acento por escena"), context.product.constraints)
        assertTrue(context.product.toneWords.contains("directo"))
        assertEquals("es", context.product.language)
        assertTrue(context.hasProductFile)
        assertTrue(context.usedDefaults.isEmpty())
    }

    @Test
    public fun `parses design palette fonts and bans`() {
        val context = Fixtures.context()
        assertEquals(Fixtures.background, context.design.background)
        assertEquals(Fixtures.ink, context.design.ink)
        assertEquals(Fixtures.accent, context.design.accent)
        assertEquals("Archivo", context.design.displayFont)
        assertEquals("JetBrains Mono", context.design.monoFont)
        assertTrue(context.design.bans(DesignBan.GRADIENT_TEXT))
        assertTrue(context.design.bans(DesignBan.NESTED_CARDS))
        assertTrue(context.design.bans(DesignBan.KICKER))
        assertEquals("Noche neón, un acento cálido", context.design.tone)
    }

    @Test
    public fun `missing files fall back to declared defaults`() {
        val context = parseAccountContext("nueva-cuenta", null, null)
        assertFalse(context.hasProductFile)
        assertFalse(context.hasDesignFile)
        assertEquals(2, context.usedDefaults.size)
        assertTrue(context.usedDefaults.any { it.contains("PRODUCT.md missing") })
        assertTrue(context.usedDefaults.any { it.contains("DESIGN.md missing") })
        assertEquals("unspecified audience", context.product.audience)
        assertNull(context.design.displayFont)
    }

    @Test
    public fun `defaults factory matches missing files behavior`() {
        val context = AccountContext.defaults("cuenta-x")
        assertEquals("cuenta-x", context.product.accountId)
        assertEquals(2, context.usedDefaults.size)
    }

    @Test
    public fun `only design missing declares one default`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = "account: hazlo-ahora\n\n## Audience\nGente\n\n## Job\nHacer",
                designMarkdown = null,
            )
        assertTrue(context.hasProductFile)
        assertFalse(context.hasDesignFile)
        assertEquals(1, context.usedDefaults.size)
        assertTrue(context.usedDefaults.single().contains("DESIGN.md"))
    }

    @Test
    public fun `spanish section names are understood`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown =
                    """
                    ## Audiencia
                    Estudiantes

                    ## Trabajo
                    Estudiar en bloques cortos

                    ## Restricciones
                    - Videos de menos de un minuto
                    """.trimIndent(),
                designMarkdown =
                    """
                    ## Paleta
                    - fondo: #101418
                    - tinta: #FAFAFA
                    - acento: #22CC88

                    ## Tipografía
                    - display: Fraunces
                    """.trimIndent(),
            )
        assertEquals("Estudiantes", context.product.audience)
        assertEquals("Estudiar en bloques cortos", context.product.job)
        assertEquals(listOf("Videos de menos de un minuto"), context.product.constraints)
        assertEquals(RgbColor.parse("#101418"), context.design.background)
        assertEquals(RgbColor.parse("#22CC88"), context.design.accent)
        assertEquals("Fraunces", context.design.displayFont)
    }

    @Test
    public fun `key value root form works without sections`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = "audience: Makers\njob: Ship weekly\nplatform: reels",
                designMarkdown = "background: #000000\naccent: #FF0000\ndisplay-font: Space Grotesk",
            )
        assertEquals("Makers", context.product.audience)
        assertEquals("Ship weekly", context.product.job)
        assertEquals("reels", context.product.platform)
        assertEquals(RgbColor.BLACK, context.design.background)
        assertEquals("Space Grotesk", context.design.displayFont)
    }

    @Test
    public fun `bad color is a diagnostic not a crash`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = null,
                designMarkdown = "## Palette\n- accent: not-a-color",
            )
        assertNull(context.design.accent)
        assertTrue(context.diagnostics.any { it.isError && it.message.contains("not-a-color") })
    }

    @Test
    public fun `unknown ban is noted and ignored`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = null,
                designMarkdown = "## Bans\n- sparkles\n- kicker",
            )
        assertTrue(context.design.bans(DesignBan.KICKER))
        assertTrue(context.diagnostics.any { it.message.contains("sparkles") })
    }

    @Test
    public fun `banned colors and fonts parse from ban list`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = null,
                designMarkdown =
                    """
                    ## Bans
                    - color: #7C3AED
                    - font: Comic Sans
                    - #00FF00
                    """.trimIndent(),
            )
        assertTrue(context.design.bansColor(RgbColor.parse("#7C3AED")))
        assertTrue(context.design.bansColor(RgbColor.parse("#00FF00")))
        assertTrue(context.design.bansFont("comic sans"))
        assertFalse(context.design.bansFont("Archivo"))
    }

    @Test
    public fun `default font reason is captured`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = null,
                designMarkdown =
                    """
                    ## Typography
                    - display: Inter
                    - default-font-reason: legibility at small sizes for data scenes
                    """.trimIndent(),
            )
        assertEquals("Inter", context.design.displayFont)
        assertEquals(
            "legibility at small sizes for data scenes",
            context.design.defaultFontReason,
        )
    }

    @Test
    public fun `caption minimum override applies to thresholds`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = null,
                designMarkdown = "caption-min-px: 56",
            )
        assertEquals(56, context.design.captionMinPxOverride)
        assertEquals(56, context.thresholds().captionMinPx)
        assertEquals(48, AccountContext.defaults("x").thresholds().captionMinPx)
    }

    @Test
    public fun `absurd caption override is rejected with diagnostic`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = null,
                designMarkdown = "caption-min-px: 400",
            )
        assertNull(context.design.captionMinPxOverride)
        assertTrue(context.diagnostics.any { it.message.contains("caption-min-px") })
    }

    @Test
    public fun `missing audience and job produce diagnostics`() {
        val context =
            parseAccountContext(
                accountId = "cuenta",
                productMarkdown = "# PRODUCT cuenta\n\nSin secciones útiles.",
                designMarkdown = null,
            )
        assertEquals("unspecified audience", context.product.audience)
        assertTrue(context.diagnostics.any { it.message.contains("no audience") })
        assertTrue(context.diagnostics.any { it.message.contains("no job") })
    }

    @Test
    public fun `ban spellings map to the enum`() {
        assertEquals(DesignBan.GRADIENT_TEXT, DesignBan.parseOrNull("gradient-text"))
        assertEquals(DesignBan.KICKER, DesignBan.parseOrNull("no kicker"))
        assertEquals(DesignBan.KICKER, DesignBan.parseOrNull("eyebrow"))
        assertEquals(DesignBan.BOUNCE_EASING, DesignBan.parseOrNull("bounce"))
        assertEquals(DesignBan.SECOND_ACCENT, DesignBan.parseOrNull("second-accent"))
        assertNull(DesignBan.parseOrNull("drop-shadows"))
    }

    @Test
    public fun `rendered markdown round trips through the parser`() {
        val original = Fixtures.context()
        val reparsed =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = renderProductMarkdown(original),
                designMarkdown = renderDesignMarkdown(original),
            )
        assertEquals(original.product.audience, reparsed.product.audience)
        assertEquals(original.product.job, reparsed.product.job)
        assertEquals(original.product.constraints, reparsed.product.constraints)
        assertEquals(original.design.background, reparsed.design.background)
        assertEquals(original.design.accent, reparsed.design.accent)
        assertEquals(original.design.displayFont, reparsed.design.displayFont)
        assertEquals(original.design.bans, reparsed.design.bans)
    }

    @Test
    public fun `rendered design markdown keeps banned colors and fonts`() {
        val context =
            AccountContext(
                product = ProductContext("cuenta", "Gente", "Hacer"),
                design =
                    DesignContext(
                        accent = RgbColor.parse("#FFC300"),
                        bans = setOf(DesignBan.DECORATIVE_GRID),
                        bannedColors = listOf(RgbColor.parse("#7C3AED")),
                        bannedFonts = listOf("Comic Sans"),
                        captionMinPxOverride = 54,
                    ),
                productSource = "PRODUCT.md",
                designSource = "DESIGN.md",
                usedDefaults = emptyList(),
            )
        val reparsed = parseAccountContext("cuenta", null, renderDesignMarkdown(context))
        assertTrue(reparsed.design.bans(DesignBan.DECORATIVE_GRID))
        assertTrue(reparsed.design.bansColor(RgbColor.parse("#7C3AED")))
        assertTrue(reparsed.design.bansFont("Comic Sans"))
        assertEquals(54, reparsed.design.captionMinPxOverride)
    }
}
