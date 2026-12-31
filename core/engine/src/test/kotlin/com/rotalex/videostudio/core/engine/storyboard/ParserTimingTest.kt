package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParserTimingTest {
    @Test
    fun `parses title page and scenes`() {
        val result = ScriptParser.parse(Fixtures.sampleScriptText)
        assertEquals("La cocina de Ana", result.script.title)
        assertEquals("Jessica", result.script.author)
        assertEquals("2026-12-30", result.script.metadata["Draft date"])
        assertEquals(3, result.script.sceneCount)
        assertFalse(result.hasErrors)
    }

    @Test
    fun `scene headings parse kind location and time in Spanish`() {
        val script = Fixtures.sampleScript()
        val first = script.scenes[0]
        assertEquals(SceneHeadingKind.INT, first.heading.kind)
        assertEquals("COCINA", first.heading.location)
        assertEquals(TimeOfDay.DAY, first.heading.timeOfDay)
        assertEquals(TimeOfDay.CONTINUOUS, script.scenes[1].heading.timeOfDay)
        assertEquals(SceneHeadingKind.EXT, script.scenes[2].heading.kind)
        assertEquals(TimeOfDay.DUSK, script.scenes[2].heading.timeOfDay)
    }

    @Test
    fun `dialogue cues normalize character names and extensions`() {
        val script = Fixtures.sampleScript()
        assertEquals(
            listOf("ANA", "NARRADOR", "LUIS"),
            script.characters,
        )
        assertEquals(
            "V.O.",
            TextMetrics.characterExtension("NARRADOR (V.O.)"),
        )
        assertTrue(TextMetrics.isVoiceExtension("V.O."))
        assertFalse(TextMetrics.isVoiceExtension("CONT'D"))
    }

    @Test
    fun `transition at end of scene is captured`() {
        val script = Fixtures.sampleScript()
        assertEquals("CORTE A NEGRO:", script.scenes[2].closingTransition)
    }

    @Test
    fun `forced heading and explicit scene number`() {
        val text =
            """
            .UNA HABITACIÓN OSCURA #12A#

            Silencio total.
            """.trimIndent()
        val result = ScriptParser.parse(text)
        assertEquals(1, result.script.sceneCount)
        assertEquals("12A", result.script.scenes[0].explicitNumber)
        assertEquals("12A", result.script.scenes[0].displayNumber)
    }

    @Test
    fun `inline notes are extracted as note elements`() {
        val text =
            """
            INT. OFICINA - DAY

            MARA revisa el informe [[revisar cifra]] con calma.
            """.trimIndent()
        val scene = ScriptParser.parse(text).script.scenes[0]
        val notes = scene.elements.filter { it.kind == ElementKind.NOTE }
        assertEquals(1, notes.size)
        assertEquals("revisar cifra", notes[0].text)
        assertTrue(scene.actionText().contains("revisa el informe"))
        assertFalse(scene.actionText().contains("[["))
    }

    @Test
    fun `parentheticals attach to the speaker`() {
        val text =
            """
            INT. OFICINA - DAY

            MARA
            (susurrando)
            No lo digas en voz alta.
            """.trimIndent()
        val scene = ScriptParser.parse(text).script.scenes[0]
        val paren =
            scene.elements.first {
                it.kind == ElementKind.PARENTHETICAL
            }
        assertEquals("susurrando", paren.text)
        assertEquals("MARA", paren.character)
    }

    @Test
    fun `all caps action line is not a character cue without dialogue`() {
        val text =
            """
            EXT. CALLE - DAY

            LA CIUDAD DUERME.

            Un perro cruza la esquina.
            """.trimIndent()
        val scene = ScriptParser.parse(text).script.scenes[0]
        assertTrue(scene.speakingCharacters.isEmpty())
        assertTrue(scene.actionText().contains("LA CIUDAD DUERME"))
    }

    @Test
    fun `content before first scene is kept with a warning`() {
        val text =
            """
            Una imagen suelta sin encabezado.

            INT. COCINA - DAY

            ANA
            Hola.
            """.trimIndent()
        val result = ScriptParser.parse(text)
        assertEquals(2, result.script.sceneCount)
        assertTrue(
            result.diagnostics.any {
                it.code == "content-before-first-scene"
            },
        )
    }

    @Test
    fun `empty script reports an error instead of throwing`() {
        val result = ScriptParser.parse("")
        assertEquals(0, result.script.sceneCount)
        assertTrue(result.diagnostics.any { it.code == "no-scenes" })
    }

    @Test
    fun `duplicate explicit scene numbers are flagged`() {
        val text =
            """
            INT. A - DAY #1#

            ANA
            Uno.

            INT. B - DAY #1#

            ANA
            Dos.
            """.trimIndent()
        val result = ScriptParser.parse(text)
        assertTrue(
            result.diagnostics.any { it.code == "duplicate-scene-number" },
        )
    }

    @Test
    fun `render round trip preserves scenes and speakers`() {
        val script = Fixtures.sampleScript()
        val rendered = ScriptParser.render(script)
        val reparsed = ScriptParser.parse(rendered).script
        assertEquals(script.sceneCount, reparsed.sceneCount)
        assertEquals(script.characters, reparsed.characters)
        assertEquals(script.title, reparsed.title)
        assertEquals(
            script.scenes.map { it.heading.location },
            reparsed.scenes.map { it.heading.location },
        )
    }

    @Test
    fun `sections and synopses are kept`() {
        val text =
            """
            INT. COCINA - DAY

            # Acto uno

            = Ana decide empezar.

            ANA
            Empiezo.
            """.trimIndent()
        val scene = ScriptParser.parse(text).script.scenes[0]
        assertTrue(scene.elements.any { it.kind == ElementKind.SECTION })
        assertTrue(scene.elements.any { it.kind == ElementKind.SYNOPSIS })
    }

    @Test
    fun `lyrics and centered text parse`() {
        val text =
            """
            INT. ESCENARIO - NIGHT

            ~Cantamos bajo la luna

            >FIN<
            """.trimIndent()
        val scene = ScriptParser.parse(text).script.scenes[0]
        assertTrue(scene.elements.any { it.kind == ElementKind.LYRIC })
        assertTrue(scene.elements.any { it.kind == ElementKind.CENTERED })
    }

    // ---- Timing ----

    @Test
    fun `spanish syllable counting handles diphthongs and hiatus`() {
        val es = NarrationLanguage.SPANISH
        assertEquals(2, NarrationTiming.countSyllables("casa", es))
        assertEquals(3, NarrationTiming.countSyllables("cocina", es))
        assertEquals(2, NarrationTiming.countSyllables("aire", es))
        assertEquals(3, NarrationTiming.countSyllables("poeta", es))
        assertEquals(2, NarrationTiming.countSyllables("día", es))
        assertEquals(2, NarrationTiming.countSyllables("queso", es))
        assertEquals(3, NarrationTiming.countSyllables("guitarra", es))
        assertEquals(1, NarrationTiming.countSyllables("sol", es))
        assertEquals(4, NarrationTiming.countSyllables("murciélago", es))
    }

    @Test
    fun `english syllable counting handles silent e`() {
        val en = NarrationLanguage.ENGLISH
        assertEquals(1, NarrationTiming.countSyllables("cat", en))
        assertEquals(2, NarrationTiming.countSyllables("table", en))
        assertEquals(2, NarrationTiming.countSyllables("hello", en))
        assertEquals(3, NarrationTiming.countSyllables("beautiful", en))
        assertEquals(1, NarrationTiming.countSyllables("make", en))
    }

    @Test
    fun `acronyms count one syllable per letter`() {
        assertEquals(
            3,
            NarrationTiming.countSyllables("KMP", NarrationLanguage.SPANISH),
        )
        assertEquals(
            2,
            NarrationTiming.countSyllables("NASA", NarrationLanguage.SPANISH),
        )
    }

    @Test
    fun `numbers expand to spoken spanish`() {
        val es = NarrationLanguage.SPANISH
        assertEquals("cero", NarrationTiming.speakInteger(0, es))
        assertEquals("dieciséis", NarrationTiming.speakInteger(16, es))
        assertEquals(
            "treinta y uno",
            NarrationTiming.speakInteger(31, es),
        )
        assertEquals("cien", NarrationTiming.speakInteger(100, es))
        assertEquals(
            "ciento veintitrés",
            NarrationTiming.speakInteger(123, es),
        )
        assertEquals("mil", NarrationTiming.speakInteger(1000, es))
        assertEquals(
            "dos mil veintiséis",
            NarrationTiming.speakInteger(2026, es),
        )
        assertEquals(
            "quinientos mil",
            NarrationTiming.speakInteger(500_000, es),
        )
    }

    @Test
    fun `numbers expand to spoken english`() {
        val en = NarrationLanguage.ENGLISH
        assertEquals("forty-two", NarrationTiming.speakInteger(42, en))
        assertEquals(
            "one hundred five",
            NarrationTiming.speakInteger(105, en),
        )
        assertEquals(
            "two thousand twenty-six",
            NarrationTiming.speakInteger(2026, en),
        )
    }

    @Test
    fun `percent and decimals expand`() {
        val expanded =
            NarrationTiming.expandNumbers(
                "Subió 12,5% en 2026",
                NarrationLanguage.SPANISH,
            )
        assertTrue(expanded.contains("por ciento"))
        assertTrue(expanded.contains("coma"))
        assertTrue(expanded.contains("dos mil veintiséis"))
    }

    @Test
    fun `estimate grows with text and respects rate`() {
        val short = NarrationTiming.estimate("Hola mundo.")
        val long =
            NarrationTiming.estimate(
                "Hola mundo, esto es una frase bastante más larga que la otra.",
            )
        assertTrue(long.totalSeconds > short.totalSeconds)
        val fast =
            NarrationTiming.estimate(
                "Hola mundo, esto es una frase de prueba para medir.",
                VoiceProfile.ES_FAST,
            )
        val calm =
            NarrationTiming.estimate(
                "Hola mundo, esto es una frase de prueba para medir.",
                VoiceProfile.ES_CALM,
            )
        assertTrue(fast.totalSeconds < calm.totalSeconds)
        assertEquals(0.0, NarrationTiming.estimate("   ").totalSeconds)
    }

    @Test
    fun `punctuation adds pauses but final period does not`() {
        val profile = VoiceProfile.ES_DEFAULT
        val withComma = NarrationTiming.pauseSeconds("uno, dos", profile)
        assertEquals(profile.clausePauseSeconds, withComma, 1e-9)
        val finalOnly = NarrationTiming.pauseSeconds("uno dos.", profile)
        assertEquals(0.0, finalOnly, 1e-9)
        val ellipsis = NarrationTiming.pauseSeconds("uno… dos", profile)
        assertEquals(profile.ellipsisPauseSeconds, ellipsis, 1e-9)
    }

    @Test
    fun `required wpm solves and rejects impossible targets`() {
        val text =
            "Esta es una frase de narración con varias palabras " +
                "para medir el ritmo de lectura en voz alta."
        val wpm = NarrationTiming.requiredWpm(text, 6.0)
        assertNotNull(wpm)
        val estimate =
            NarrationTiming.estimate(
                text,
                VoiceProfile.ES_DEFAULT.withWpm(wpm!!),
            )
        assertEquals(6.0, estimate.totalSeconds, 0.35)
        assertNull(NarrationTiming.requiredWpm(text, 0.5))
        assertNull(NarrationTiming.requiredWpm("", 5.0))
    }

    @Test
    fun `word delta for target is signed`() {
        val text = (1..40).joinToString(" ") { "palabra" }
        val cut = NarrationTiming.wordDeltaForTarget(text, 5.0)
        assertTrue(cut > 0)
        val room = NarrationTiming.wordDeltaForTarget(text, 60.0)
        assertTrue(room < 0)
    }

    @Test
    fun `caption chunks respect word and char limits`() {
        val text =
            "Primera idea clara, segunda idea también clara, " +
                "y una tercera idea para cerrar el bloque completo."
        val chunks = NarrationTiming.captionChunks(text, maxWords = 5)
        assertTrue(chunks.size >= 3)
        for (chunk in chunks) {
            assertTrue(TextMetrics.wordCount(chunk) <= 5, chunk)
        }
        assertEquals(
            TextMetrics.wordCount(text),
            chunks.sumOf { TextMetrics.wordCount(it) },
        )
    }

    @Test
    fun `word timings cover the whole estimate in order`() {
        val text = "Hola mundo, esto es una prueba."
        val timings = NarrationTiming.wordTimings(text)
        assertEquals(6, timings.size)
        assertEquals(0.0, timings.first().startSeconds, 1e-9)
        for (i in 1 until timings.size) {
            assertTrue(
                timings[i].startSeconds >= timings[i - 1].startSeconds,
            )
            assertTrue(timings[i].endSeconds > timings[i].startSeconds)
        }
        val total = NarrationTiming.estimate(text).totalSeconds
        assertEquals(total, timings.last().endSeconds, 0.01)
    }

    @Test
    fun `scene and script timing aggregate`() {
        val script = Fixtures.sampleScript()
        val timing = NarrationTiming.timeScript(script)
        assertEquals(3, timing.scenes.size)
        assertTrue(timing.totalSeconds > 5.0)
        assertEquals(
            timing.scenes.sumOf { it.totalSeconds },
            timing.totalSeconds,
            0.01,
        )
        val starts = NarrationTiming.sceneStartTimes(timing)
        assertEquals(0.0, starts[1]!!, 1e-9)
        assertTrue(starts[3]!! > starts[2]!!)
    }

    @Test
    fun `timecode format and parse round trip`() {
        assertEquals("0:05.0", StoryboardMath.formatTimecode(5.0))
        assertEquals("1:05.5", StoryboardMath.formatTimecode(65.5))
        assertEquals("1:01:01.0", StoryboardMath.formatTimecode(3661.0))
        assertEquals(65.5, StoryboardMath.parseTimecode("1:05.5")!!, 1e-9)
        assertEquals(90.0, StoryboardMath.parseTimecode("90")!!, 1e-9)
        assertNull(StoryboardMath.parseTimecode("1:99"))
        assertNull(StoryboardMath.parseTimecode("abc"))
    }

    @Test
    fun `ids and slugify are stable`() {
        assertEquals("sc001", StoryboardIds.sceneId(1))
        assertEquals("sc001-b02", StoryboardIds.beatId(1, 2))
        assertEquals("sc012-s03A", StoryboardIds.shotId(12, 3, "A"))
        assertEquals("p0007", StoryboardIds.panelId(7))
        assertEquals(
            "la-cocina-de-ana",
            StoryboardIds.slugify("¡La cocina de Ana!"),
        )
        assertEquals("item", StoryboardIds.slugify("¡¡¡"))
        assertTrue(StoryboardIds.isValid("sc001-s01"))
        assertFalse(StoryboardIds.isValid("con espacios"))
    }

    @Test
    fun `aspect ratio math`() {
        val vertical = AspectRatio(1080, 1920)
        assertEquals("9:16", vertical.toString())
        assertTrue(vertical.isVertical)
        assertEquals(1920, vertical.heightForWidth(1080))
        assertEquals(1080, vertical.widthForHeight(1920))
        assertEquals(AspectRatio(16, 9), AspectRatio.parse("16:9"))
        assertNull(AspectRatio.parse("ancho"))
    }
}
