package com.rotalex.videostudio.core.engine.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoiceScriptTest {
    @Test
    fun `sentence splitting respects abbreviations`() {
        val sentences =
            VoiceScript.splitSentences(
                "El Dr. Pérez llegó tarde. Trajo los documentos, etc. y se sentó. ¿Todo bien?",
                Locales.ES_AR,
            )
        assertEquals(3, sentences.size)
        assertTrue(sentences[0].startsWith("El Dr. Pérez"))
        assertEquals("¿Todo bien?", sentences[2])
    }

    @Test
    fun `sentence splitting decimals initials ellipses`() {
        val sentences =
            VoiceScript.splitSentences(
                "El valor es 3.5 millones. J. R. R. Tolkien lo escribió... Nadie lo creyó.",
                Locales.ES_AR,
            )
        assertEquals(3, sentences.size)
        assertTrue(sentences[0].contains("3.5"))
        assertTrue(sentences[1].contains("Tolkien"))
    }

    @Test
    fun `paragraph breaks split`() {
        val sentences =
            VoiceScript.splitSentences(
                "Primera parte sin punto\n\nSegunda parte",
                Locales.ES_AR,
            )
        assertEquals(2, sentences.size)
    }

    @Test
    fun `segmentation packs and respects limit`() {
        val text =
            "Hola mundo. Esto es una prueba de segmentación para voz. " +
                "Cada segmento debe entrar en el límite del motor de síntesis."
        val segments = VoiceScript.segment(text, Locales.ES_AR, maxChars = 60)
        assertTrue(segments.isNotEmpty())
        assertTrue(
            segments.all { TextMetrics.graphemeCount(it.text) <= 60 },
            segments.map { it.text }.toString(),
        )
        assertEquals(0, segments.last().pauseAfterMs)
        assertTrue(segments.dropLast(1).all { it.pauseAfterMs > 0 })
    }

    @Test
    fun `long sentence breath groups`() {
        val sentence =
            "Primero hacemos una cosa muy importante, después hacemos " +
                "otra cosa también importante; finalmente cerramos con una conclusión clara."
        val groups = VoiceScript.breathGroups(sentence, maxChars = 50)
        assertTrue(groups.size >= 2, groups.toString())
        val segments = VoiceScript.segment(sentence, Locales.ES_AR, maxChars = 50)
        assertTrue(segments.all { TextMetrics.graphemeCount(it.text) <= 50 })
    }

    @Test
    fun `dialogue parsing with speakers and pauses`() {
        val script =
            """
            # guion de prueba
            ANA: Hola a todos, bienvenidos.
            [pause 500]
            BETO: Gracias, Ana. Empecemos.
            Una línea sin etiqueta sigue con Beto.
            """.trimIndent()
        val document = VoiceScript.parseDialogue(script, Locales.ES_AR)
        assertEquals(listOf("Ana", "Beto"), document.speakers())
        assertEquals(3, document.segments.size)
        assertEquals(500, document.segments[0].pauseAfterMs)
        assertEquals("Beto", document.segments[2].speaker)
        assertTrue(document.estimatedTotalMs() > 0)
    }

    @Test
    fun `expand for speech`() {
        val expanded =
            VoiceScript.expandForSpeech(
                "El Dr. ganó \$5 con un 50% de descuento, ver https://example.com/x",
                Locales.ES_AR,
            )
        assertTrue(expanded.contains("Doctor"), expanded)
        assertTrue(expanded.contains("5 dólares"), expanded)
        assertTrue(expanded.contains("50 por ciento"), expanded)
        assertTrue(expanded.contains("enlace"), expanded)
        assertFalse(expanded.contains("http"), expanded)
        val english = VoiceScript.expandForSpeech("Mr. Smith paid €10", Locales.EN_US)
        assertTrue(english.contains("Mister"), english)
        assertTrue(english.contains("10 euros"), english)
    }

    @Test
    fun `spell numbers in script`() {
        assertEquals(
            "tengo veinticinco videos",
            VoiceScript.spellNumbers("tengo 25 videos", Locales.ES_AR),
        )
        // Decimals and unsupported languages are left alone.
        assertEquals(
            "vale 3.5",
            VoiceScript.spellNumbers("vale 3.5", Locales.ES_AR),
        )
        assertEquals(
            "j'ai 25 vidéos",
            VoiceScript.spellNumbers("j'ai 25 vidéos", Locales.FR),
        )
    }

    @Test
    fun `duration estimation`() {
        val profile = LocaleProfiles.resolve(Locales.ES_AR)
        // ~155 wpm: 155 words ≈ 60 s plus punctuation.
        val minute = (1..155).joinToString(" ") { "palabra" }
        val estimate = VoiceScript.estimateMs(minute, profile)
        assertTrue(estimate in 58_000..63_000, "estimate=$estimate")
        val faster = VoiceScript.estimateMs(minute, profile, rate = 2.0)
        assertTrue(faster < estimate)
        val jaProfile = LocaleProfiles.resolve(Locales.JA)
        assertTrue(VoiceScript.estimateMs("こんにちは世界", jaProfile) > 0)
        assertTrue(VoiceScript.maxWordsForSlot(60_000, profile) in 140..170)
        assertTrue(
            VoiceScript.estimateScriptMs("Hola mundo. Chau mundo.", Locales.ES_AR) > 0,
        )
    }

    @Test
    fun `ssml generation and stripping`() {
        val segment =
            VoiceSegment(
                text = "Hola <mundo> & todos",
                locale = Locales.ES_AR,
                prosody = Prosody(rate = 1.1, pitchSemitones = 2.0),
                pauseAfterMs = 400,
                emphasis = listOf(EmphasisSpan(0, 4, EmphasisSpan.Level.STRONG)),
            )
        val ssml = VoiceScript.toSsml(segment)
        assertTrue(ssml.startsWith("<speak xml:lang=\"es-AR\">"))
        assertTrue(ssml.contains("<prosody rate=\"110%\" pitch=\"+2.0st\">"))
        assertTrue(ssml.contains("<emphasis level=\"strong\">Hola</emphasis>"))
        assertTrue(ssml.contains("&lt;mundo&gt; &amp;"))
        assertTrue(ssml.contains("<break time=\"400ms\"/>"))
        assertEquals("Hola <mundo> & todos", VoiceScript.stripSsml(ssml))
        assertEquals(
            "<say-as interpret-as=\"ordinal\">1</say-as>",
            VoiceScript.sayAs("1", "ordinal"),
        )
    }

    @Test
    fun `pronunciation lexicon`() {
        val lexicon = PronunciationLexicon(Locales.ES_AR)
        lexicon.put("video-studio", "ˈbiðeo ˈstuðio")
        lexicon.put("Kotlin", "ˈkɒtlɪn")
        assertEquals("ˈkɒtlɪn", lexicon.phoneme("kotlin"))
        assertNull(lexicon.phoneme("java"))
        val ssml = lexicon.applySsml("Hecho con Kotlin")
        assertTrue(ssml.contains("<phoneme alphabet=\"ipa\" ph=\"ˈkɒtlɪn\">Kotlin</phoneme>"))
        assertEquals(
            "Hecho con ˈkɒtlɪn",
            lexicon.applyRespelling("Hecho con Kotlin"),
        )
        val pls = lexicon.toPlsXml()
        assertTrue(pls.contains("<lexicon"))
        val reparsed = PronunciationLexicon.fromPlsXml(pls, Locales.ES_AR)
        assertEquals(2, reparsed.size)
        assertEquals("ˈkɒtlɪn", reparsed.phoneme("Kotlin"))
    }

    @Test
    fun `voice timeline to subtitles`() {
        val document =
            VoiceScript.parseDialogue(
                "ANA: Hola a todos.\nBETO: Bienvenidos al canal.",
                Locales.ES_AR,
            )
        val layout = VoiceTimeline.layout(document)
        assertEquals(2, layout.size)
        assertEquals(0, layout[0].startMs)
        assertTrue(layout[1].startMs > layout[0].endMs)
        val track = VoiceTimeline.toSubtitleTrack(document)
        assertEquals(2, track.size)
        assertEquals("Ana", track.cues[0].speaker)
        assertEquals(1.0, VoiceTimeline.rateToFit(document, 60_000))
        assertTrue(VoiceTimeline.rateToFit(document, 1000) > 1.0)
    }
}

class TranslationMemoryTest {
    private fun memory(): TranslationMemory =
        TranslationMemory(
            listOf(
                TmUnit("Hola mundo", "Hello world", Locales.ES, Locales.EN),
                TmUnit("Hola mundo cruel", "Hello cruel world", Locales.ES, Locales.EN),
                TmUnit("Gracias por ver el video", "Thanks for watching", Locales.ES, Locales.EN),
                TmUnit("Bonjour le monde", "Hello world", Locales.FR, Locales.EN),
            ),
        )

    @Test
    fun `edit distance primitives`() {
        assertEquals(3, TextSimilarity.levenshtein("kitten", "sitting"))
        assertEquals(0, TextSimilarity.levenshtein("hola", "hola"))
        assertEquals(4, TextSimilarity.levenshtein("", "hola"))
        assertEquals(1, TextSimilarity.damerauLevenshtein("hola", "hloa"))
        assertEquals(2, TextSimilarity.levenshtein("hola", "hloa"))
        assertEquals(3, TextSimilarity.longestCommonSubsequence("abcde", "ace"))
        assertEquals(1.0, TextSimilarity.editSimilarity("hola", "hola"))
        assertTrue(TextSimilarity.tokenDice("hola mundo", "hola mundo cruel") in 0.7..0.9)
        assertEquals(
            listOf("3", "50", "2026"),
            TextSimilarity.numbersIn("hay 3 de 50 en 2026"),
        )
        assertEquals(
            setOf("count", "name"),
            TextSimilarity.placeholdersIn("{count} para {name}"),
        )
    }

    @Test
    fun `fuzzy score penalises number changes`() {
        val same = TextSimilarity.fuzzyScore("Hay 3 videos", "Hay 3 videos nuevos")
        val changed = TextSimilarity.fuzzyScore("Hay 3 videos", "Hay 5 videos nuevos")
        assertTrue(same > changed, "$same vs $changed")
        assertEquals(1.0, TextSimilarity.fuzzyScore("Hola", "Hola"))
        assertTrue(TextSimilarity.fuzzyScore("Hola mundo", "Chau planeta") < 0.5)
    }

    @Test
    fun `exact and fuzzy search`() {
        val memory = memory()
        assertEquals(
            "Hello world",
            memory.exact("Hola mundo", Locales.ES_AR, Locales.EN_US)?.target,
        )
        assertNull(memory.exact("Hola mundo", Locales.ES, Locales.FR))
        val matches = memory.search("Hola mundo cruel!", Locales.ES, Locales.EN)
        assertTrue(matches.isNotEmpty())
        assertEquals("Hello cruel world", matches[0].unit.target)
        assertTrue(matches[0].score > 0.85)
        assertTrue(matches[0].band in setOf("85-94", "95-99", "100"))
        // Other language pairs never leak into results.
        val french = memory.search("Bonjour le monde", Locales.ES, Locales.EN)
        assertTrue(french.none { it.unit.sourceLocale == Locales.FR })
    }

    @Test
    fun `add replaces and leverage bands`() {
        val memory = memory()
        memory.add(TmUnit("Hola mundo", "Hi world", Locales.ES, Locales.EN))
        assertEquals(4, memory.size)
        assertEquals("Hi world", memory.exact("Hola mundo", Locales.ES, Locales.EN)?.target)
        val leverage =
            memory.leverage(
                listOf("Hola mundo", "Texto completamente nuevo sin relación"),
                Locales.ES,
                Locales.EN,
            )
        assertEquals(1, leverage.getValue("100"))
        assertEquals(2, leverage.values.sum())
        assertEquals(listOf("es->en", "fr->en"), memory.pairs())
    }

    @Test
    fun `tmx round trip`() {
        val memory = memory()
        val tmx = memory.toTmx()
        assertTrue(tmx.contains("<tmx version=\"1.4\">"))
        assertTrue(tmx.contains("xml:lang=\"es\""))
        val reparsed = TranslationMemory.fromTmx(tmx)
        assertEquals(memory.size, reparsed.size)
        assertEquals(
            "Hello world",
            reparsed.exact("Hola mundo", Locales.ES, Locales.EN)?.target,
        )
    }

    @Test
    fun `merge keeps existing translations`() {
        val base = memory()
        val other =
            TranslationMemory(
                listOf(
                    TmUnit("Hola mundo", "Hey world", Locales.ES, Locales.EN),
                    TmUnit("Nuevo texto", "New text", Locales.ES, Locales.EN),
                ),
            )
        val merged = base.merge(other)
        assertEquals(5, merged.size)
        assertEquals(
            "Hello world",
            merged.exact("Hola mundo", Locales.ES, Locales.EN)?.target,
        )
    }
}

class GlossaryQaTest {
    private fun glossary(): Glossary =
        Glossary(
            Locales.ES,
            Locales.EN,
            listOf(
                GlossaryTerm(
                    "subtítulos",
                    "subtitles",
                    forbiddenTargets = listOf("captions", "subs"),
                ),
                GlossaryTerm("video-studio", "video-studio", caseSensitive = true),
            ),
        )

    @Test
    fun `glossary checks`() {
        val glossary = glossary()
        assertTrue(
            glossary.check("Activá los subtítulos", "Turn on the subtitles").isEmpty(),
        )
        val forbidden = glossary.check("Activá los subtítulos", "Turn on the captions")
        assertTrue(forbidden.any { it.code == "forbidden-term" })
        assertTrue(forbidden.any { it.code == "approved-term-missing" })
        assertEquals(
            "Turn on the subtitles",
            glossary.enforce("Turn on the captions"),
        )
        assertEquals(1, glossary.applicableTerms("los subtítulos nuevos").size)
        assertNotNull(glossary.lookup("SUBTÍTULOS"))
    }

    @Test
    fun `glossary tsv round trip`() {
        val glossary = glossary()
        val tsv = glossary.toTsv()
        val reparsed = Glossary.fromTsv(tsv, Locales.ES, Locales.EN)
        assertEquals(2, reparsed.size)
        assertEquals("subtitles", reparsed.lookup("subtítulos")?.approvedTarget)
        assertEquals(
            listOf("captions", "subs"),
            reparsed.lookup("subtítulos")?.forbiddenTargets,
        )
    }

    @Test
    fun `translation qa catches defects`() {
        val issues =
            TranslationQa.check(
                "Tenés {count} videos nuevos.",
                "You have videos",
                Locales.ES,
                Locales.EN,
            )
        val codes = issues.map { it.code }
        assertTrue("placeholder-mismatch" in codes, codes.toString())
        assertTrue("terminal-punctuation" in codes, codes.toString())

        val numbers =
            TranslationQa.check(
                "Hay 3 videos de 2026",
                "There are 5 videos from 2026",
                Locales.ES,
                Locales.EN,
            )
        assertTrue(numbers.any { it.code == "number-mismatch" })

        // Reformatted numbers are not a defect.
        val reformatted =
            TranslationQa.check(
                "Son 1.000 videos",
                "There are 1,000 videos",
                Locales.ES,
                Locales.EN,
            )
        assertFalse(reformatted.any { it.code == "number-mismatch" })

        val identical =
            TranslationQa.check(
                "Este texto no fue traducido todavía",
                "Este texto no fue traducido todavía",
                Locales.ES,
                Locales.EN,
            )
        assertTrue(identical.any { it.code == "identical-to-source" })

        val repeated =
            TranslationQa.check(
                "El video nuevo",
                "The the new video",
                Locales.ES,
                Locales.EN,
            )
        assertTrue(repeated.any { it.code == "repeated-word" })

        assertTrue(
            TranslationQa.passes(
                "Hola mundo.",
                "Hello world.",
                Locales.ES,
                Locales.EN,
            ),
        )
        assertFalse(
            TranslationQa.passes("Hola {name}", "Hello", Locales.ES, Locales.EN),
        )
    }

    @Test
    fun `length ratio expectations`() {
        val esEn = TranslationQa.expectedRatioRange(Locales.ES, Locales.EN)
        val enJa = TranslationQa.expectedRatioRange(Locales.EN, Locales.JA)
        val jaEn = TranslationQa.expectedRatioRange(Locales.JA, Locales.EN)
        assertTrue(enJa.endInclusive < esEn.endInclusive)
        assertTrue(jaEn.start > 1.0)
        val truncated =
            TranslationQa.check(
                "Este es un texto bastante largo que explica muchas cosas importantes",
                "Short",
                Locales.ES,
                Locales.EN,
            )
        assertTrue(truncated.any { it.code == "length-ratio" })
    }
}

class AdaptersTest {
    @Test
    fun `fake tts is deterministic with word timings`() {
        val engine = FakeTtsEngine()
        assertTrue(engine.supportsSsml())
        val voices = engine.voices(Locales.ES_AR)
        assertTrue(voices.isNotEmpty())
        assertEquals(Locales.ES_AR, voices.first().locale)
        val segment = VoiceSegment("Hola mundo cruel", Locales.ES_AR)
        val result = engine.synthesize(TtsRequest(segment, voices.first().id))
        assertTrue(result.durationMs > 0)
        assertEquals(3, result.words.size)
        assertEquals(0, result.words.first().startMs)
        assertEquals(result.durationMs, result.words.last().endMs)
        val again = engine.synthesize(TtsRequest(segment, voices.first().id))
        assertEquals(result, again)
        val picked =
            VoiceSelector.select(
                engine,
                Locales.ES_AR,
                preferredGender = GrammaticalGender.FEMININE,
                preferOffline = true,
            )
        assertEquals("fake-es-ar-f", picked?.id)
        assertNull(VoiceSelector.select(engine, Locales.JA.copy(language = "tlh")))
    }

    @Test
    fun `dictionary mt fake`() {
        val provider =
            DictionaryMtProvider(
                mapOf("hola" to "hello", "mundo" to "world"),
            )
        val result =
            provider.translate(
                MtRequest("Hola mundo desconocido", Locales.ES, Locales.EN),
            )
        assertEquals("Hello world desconocido", result.text)
        assertTrue((result.confidence ?: 0.0) in 0.6..0.7)
        assertEquals(2, provider.supportedPairs().size)
    }

    @Test
    fun `pipeline prefers tm then fuzzy then mt`() {
        val memory =
            TranslationMemory(
                listOf(
                    TmUnit("Hola mundo", "Hello world", Locales.ES, Locales.EN),
                    TmUnit("Gracias por ver el video", "Thanks for watching", Locales.ES, Locales.EN),
                ),
            )
        val mt = DictionaryMtProvider(mapOf("chau" to "bye"))
        val pipeline = TranslationPipeline(memory, mt)

        val exact = pipeline.translate("Hola mundo", Locales.ES, Locales.EN)
        assertEquals(TranslationSource.TM_EXACT, exact.source)
        assertFalse(exact.needsReview)

        val fuzzy = pipeline.translate("Gracias por ver el video!", Locales.ES, Locales.EN)
        assertEquals(TranslationSource.TM_FUZZY, fuzzy.source)

        val machine = pipeline.translate("chau", Locales.ES, Locales.EN)
        assertEquals(TranslationSource.MACHINE, machine.source)
        assertEquals("bye", machine.text)

        val noMt = TranslationPipeline(memory)
        val untranslated = noMt.translate("texto nuevo", Locales.ES, Locales.EN)
        assertEquals(TranslationSource.UNTRANSLATED, untranslated.source)
        assertTrue(untranslated.needsReview)
    }

    @Test
    fun `pipeline translates track and catalog`() {
        val memory =
            TranslationMemory(
                listOf(TmUnit("Hola mundo", "Hello world", Locales.ES, Locales.EN)),
            )
        val pipeline = TranslationPipeline(memory)
        val track =
            SubtitleTrack(
                Locales.ES,
                listOf(SubtitleCue(0, 2000, "Hola mundo")),
            )
        val translated = pipeline.translateTrack(track, Locales.EN)
        assertEquals(Locales.EN, translated.locale)
        assertEquals("Hello world", translated.cues[0].text)
        assertEquals(2000, translated.cues[0].endMs)

        val catalog =
            StringCatalog
                .Builder(Locales.ES)
                .entry("home.title", "es" to "Hola mundo")
                .entry("other.key", "es" to "Sin traducción", "en" to "Existing")
                .build()
        val filled = pipeline.translateCatalog(catalog, Locales.EN)
        assertEquals("Hello world", filled.format("home.title", Locales.EN))
        // Existing translations are never overwritten.
        assertEquals("Existing", filled.format("other.key", Locales.EN))
    }

    @Test
    fun `built in providers`() {
        assertEquals(
            "ARS",
            BuiltInLocaleData.profile(Locales.ES_AR).currencyCode,
        )
        assertTrue(BuiltInLocaleData.supports(Locales.ES_AR))
        assertTrue(BuiltInLocaleData.supportedTags().size > 40)
        assertEquals(
            "Hola Ana",
            BuiltInMessageEngine.format("Hola {name}", Locales.ES, mapOf("name" to "Ana")),
        )
        assertTrue(BuiltInMessageEngine.isValid("Hola {name}"))
        assertEquals(setOf("name"), BuiltInMessageEngine.placeholders("Hola {name}"))
    }
}
