package com.rotalex.videostudio.core.engine.publish.captions

import com.rotalex.videostudio.core.engine.publish.core.graphemeCount
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CaptionsTest {
    @Test
    fun `parser extracts hashtags mentions and links`() {
        val parsed =
            CaptionParser.parse(
                "Hola @hazlo.ahora._ mirá https://example.com/guia. #Productividad #hábitos",
            )
        assertEquals(listOf("#Productividad", "#hábitos"), parsed.hashtags)
        assertEquals(listOf("@hazlo.ahora._"), parsed.mentions)
        assertEquals(listOf("https://example.com/guia"), parsed.links)
        assertEquals(listOf("productividad", "habitos"), CaptionParser.normalisedHashtags(parsed.text))
        assertFalse(parsed.bodyWithoutHashtags.contains("#"))
    }

    @Test
    fun `hashtag selection ranks dedupes and caps`() {
        val candidates =
            listOf(
                HashtagCandidate("productividad", 0.9, 0.8, 0.3),
                HashtagCandidate("Productividad", 0.9, 0.8, 0.3),
                HashtagCandidate("viral", 0.2, 0.1, 0.95),
                HashtagCandidate("habitos", 0.85, 0.6, 0.2),
                HashtagCandidate("banned", 1.0, 1.0, 0.0, banned = true),
            )
        val selected =
            HashtagSelector.select(
                candidates,
                PlatformProfiles.of(Platform.THREADS),
            )
        // Threads allows a single hashtag: the best ranked one wins.
        assertEquals(1, selected.size)
        assertEquals("#productividad", selected.first())
        val reels =
            HashtagSelector.select(
                candidates,
                PlatformProfiles.of(Platform.INSTAGRAM_REELS),
            )
        assertFalse(reels.any { it == "#banned" })
        assertEquals(reels.size, reels.map { it.lowercase() }.distinct().size)
        assertTrue(
            HashtagSelector.select(candidates, PlatformProfiles.of(Platform.WHATSAPP_STATUS)).isEmpty(),
        )
    }

    @Test
    fun `hashtag from phrase`() {
        assertEquals("#DejarDePostergar", HashtagSelector.fromPhrase("dejar de postergar"))
        assertEquals("#HabitosAtomicos", HashtagSelector.fromPhrase("hábitos atómicos"))
        assertNull(HashtagSelector.fromPhrase("12345"))
        assertNull(HashtagSelector.fromPhrase("!!!"))
        assertTrue(HashtagSelector.isValid("#kotlin"))
        assertFalse(HashtagSelector.isValid("#123"))
        assertFalse(HashtagSelector.isValid("kotlin"))
    }

    @Test
    fun `draft assembly order`() {
        val draft =
            CaptionDraft(
                hook = "Hook",
                body = "Body",
                callToAction = "Guardalo",
                hashtags = listOf("#a", "#b"),
                link = "https://example.com",
            )
        val assembled = draft.assemble()
        assertTrue(assembled.startsWith("Hook"))
        assertTrue(assembled.endsWith("#a #b"))
        assertTrue(assembled.indexOf("Guardalo") < assembled.indexOf("https://"))
    }

    @Test
    fun `adaptation moves hashtags to first comment on long reels captions`() {
        val draft =
            CaptionDraft(
                hook = "Hook corto",
                body = "x".repeat(1500),
                hashtags = listOf("#uno", "#dos"),
            )
        val adapted = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.INSTAGRAM_REELS))
        assertEquals("#uno #dos", adapted.firstComment)
        assertFalse(adapted.text.contains("#uno"))
    }

    @Test
    fun `adaptation rewrites links where not clickable`() {
        val draft =
            CaptionDraft(
                hook = "Hook",
                callToAction = "Probalo hoy",
                link = "https://example.com/guia",
                language = "es",
            )
        val reels = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.INSTAGRAM_REELS))
        assertTrue(reels.linkRewritten)
        assertFalse(reels.text.contains("https://"))
        assertTrue(reels.text.contains("bio", ignoreCase = true))
        val threads = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.THREADS))
        assertFalse(threads.linkRewritten)
        assertTrue(threads.text.contains("https://example.com/guia"))
    }

    @Test
    fun `adaptation truncates to the threads limit at a boundary`() {
        val draft =
            CaptionDraft(
                hook = "Primera frase completa. " + "palabra ".repeat(120),
            )
        val adapted = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.THREADS))
        assertTrue(adapted.truncated)
        assertTrue(graphemeCount(adapted.text) <= 500, "was ${graphemeCount(adapted.text)}")
        assertTrue(adapted.text.endsWith("…"))
    }

    @Test
    fun `adaptation drops hashtags above the platform limit`() {
        val draft =
            CaptionDraft(
                hook = "Hook",
                hashtags = (1..40).map { "#tag$it" },
            )
        val adapted = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.INSTAGRAM_REELS))
        assertEquals(10, adapted.droppedHashtags.size)
    }

    @Test
    fun `title platforms get a truncated title`() {
        val draft = CaptionDraft(hook = "h".repeat(150), title = "Título del video")
        val adapted = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.YOUTUBE_SHORTS))
        assertEquals("Título del video", adapted.title)
        val reels = CaptionAdapter.adapt(draft, PlatformProfiles.of(Platform.INSTAGRAM_REELS))
        assertNull(reels.title)
    }

    @Test
    fun `truncate prefers sentence boundaries`() {
        val text = "Primera frase que importa. Segunda frase que sobra y sigue hablando mucho."
        val (truncated, wasTruncated) = CaptionAdapter.truncateToFit(text, 40)
        assertTrue(wasTruncated)
        assertTrue(truncated.startsWith("Primera frase que importa."))
        val (same, notTruncated) = CaptionAdapter.truncateToFit("corto", 40)
        assertEquals("corto", same)
        assertFalse(notTruncated)
    }

    @Test
    fun `templates render in three languages with placeholders`() {
        assertEquals(
            "Guardalo para cuando lo necesites.",
            CaptionTemplates.render("cta.save", "es"),
        )
        assertEquals(
            "Save this for when you need it.",
            CaptionTemplates.render("cta.save", "en"),
        )
        assertEquals(
            "Parte 2 de 5.",
            CaptionTemplates.render("series.part", "es", mapOf("part" to "2", "total" to "5")),
        )
        assertEquals("", CaptionTemplates.render("no.such.key", "es"))
        assertTrue(CaptionTemplates.missingTranslations("es").isEmpty())
        assertTrue(CaptionTemplates.missingTranslations("en").isEmpty())
        assertTrue(CaptionTemplates.missingTranslations("pt").isEmpty())
    }

    @Test
    fun `linter flags blockers and warnings`() {
        val profile = PlatformProfiles.of(Platform.INSTAGRAM_REELS)
        val empty = CaptionLinter.lint("", profile)
        assertFalse(empty.isPublishable)
        assertTrue(empty.blockers.any { it.code == "caption.empty" })

        val sponsored =
            CaptionLinter.lint(
                "Probá este producto increíble",
                profile,
                LintContext(sponsored = true),
            )
        assertTrue(sponsored.blockers.any { it.code == "caption.missingDisclosure" })
        val disclosed =
            CaptionLinter.lint(
                "Probá este producto. Contenido patrocinado.",
                profile,
                LintContext(sponsored = true),
            )
        assertFalse(disclosed.blockers.any { it.code == "caption.missingDisclosure" })

        val placeholder = CaptionLinter.lint("Hola {nombre}", profile)
        assertTrue(placeholder.blockers.any { it.code == "caption.unresolvedPlaceholder" })

        val shouting = CaptionLinter.lint("ESTO ES MUY IMPORTANTE PARA VOS", profile)
        assertTrue(shouting.warnings.any { it.code == "caption.allCaps" })

        val clean =
            CaptionLinter.lint(
                "Dejar de postergar no es fuerza de voluntad.\n\nGuardalo para hoy. #habitos",
                profile,
                LintContext(requireCallToAction = true),
            )
        assertTrue(clean.isPublishable, clean.findings.toString())
    }

    @Test
    fun `linter respects disabled codes`() {
        val profile = PlatformProfiles.of(Platform.TIKTOK)
        val report =
            CaptionLinter.lint(
                "TODO terminar esto",
                profile,
                disabledCodes = setOf("caption.todoMarker"),
            )
        assertFalse(report.findings.any { it.code == "caption.todoMarker" })
        val enabled = CaptionLinter.lint("TODO terminar esto", profile)
        assertTrue(enabled.blockers.any { it.code == "caption.todoMarker" })
    }

    @Test
    fun `variant expansion caps combinations`() {
        val base = CaptionDraft(hook = "base")
        val variants =
            CaptionVariants.expand(
                base,
                hooks = listOf("h1", "h2", "h3"),
                callToActions = listOf("c1", "c2"),
                maxVariants = 4,
            )
        assertEquals(4, variants.size)
        assertEquals("h1c1", variants.first().id)
        assertEquals(
            "como-dejar-de-postergar",
            CaptionVariants.slugFor(
                CaptionDraft(hook = "¿Cómo dejar de postergar?"),
            ),
        )
    }
}
