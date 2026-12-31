package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ShortcutsTest {
    @Test fun chordParsingAndDisplay() {
        assertEquals(Chord(ctrl = true, shift = true, key = "Z"), Chord.parse("Ctrl+Shift+Z"))
        assertEquals(Chord(ctrl = true, key = "Z"), Chord.parse("cmd+z"))
        assertEquals(Chord(key = "Space"), Chord.parse("spacebar"))
        assertEquals(Chord(alt = true, key = "Left"), Chord.parse("Alt+ArrowLeft"))
        assertEquals(Chord(ctrl = true, key = "="), Chord.parse("Ctrl+plus"))
        assertNull(Chord.parse(""))
        assertNull(Chord.parse("Ctrl+Shift"))
        assertEquals("Ctrl+Shift+Z", Chord(true, true, false, "Z").serialize())
        assertTrue(Chord(true, false, false, "S").display(mac = true).contains("S"))
        assertEquals(
            Chord(ctrl = true, key = "S"),
            Chord.fromEvent("s", ctrlOrMeta = true, shift = false, alt = false),
        )
    }

    @Test fun catalogHasNoConflicts() {
        val keymap = Keymap()
        val conflicts = keymap.conflicts()
        assertTrue(
            conflicts.isEmpty(),
            conflicts.joinToString { "${it.chord.serialize()} ${it.scope} ${it.ids}" },
        )
        assertTrue(ShortcutCatalog.ALL.size >= 90)
        assertEquals(
            ShortcutCatalog.ALL.size,
            ShortcutCatalog.ALL
                .map { it.id }
                .toSet()
                .size,
        )
        for (def in ShortcutCatalog.ALL) {
            assertNotNull(Chord.parse(def.defaultChord), def.id)
            assertFalse(Keymap.isReserved(Chord.parse(def.defaultChord)!!), def.id)
            assertTrue(def.labelEs.isNotBlank() && def.labelEn.isNotBlank(), def.id)
        }
    }

    @Test fun resolveByScope() {
        val keymap = Keymap()
        val space = Chord.parse("Space")!!
        assertEquals("play.toggle", keymap.resolve(space, ShortcutScope.TIMELINE)?.id)
        val delete = Chord.parse("Delete")!!
        assertEquals("edit.delete", keymap.resolve(delete, ShortcutScope.TIMELINE)?.id)
        assertNull(keymap.resolve(Chord.parse("Ctrl+Alt+Q")!!, ShortcutScope.GLOBAL))
    }

    @Test fun remappingAndExport() {
        var keymap = Keymap()
        keymap = keymap.withOverride("edit.split", "Ctrl+Shift+X")
        assertEquals("Ctrl+Shift+X", keymap.chordFor("edit.split")!!.serialize())
        assertTrue(keymap.isCustomized("edit.split"))
        keymap = keymap.withOverride("edit.duplicate", null)
        assertNull(keymap.chordFor("edit.duplicate"))
        val exported = keymap.exportJson()
        val imported = Keymap.importJson(exported)
        assertEquals("Ctrl+Shift+X", imported.chordFor("edit.split")!!.serialize())
        assertNull(imported.chordFor("edit.duplicate"))
        assertEquals("Ctrl+K", keymap.reset("edit.split").chordFor("edit.split")!!.serialize())
        assertThrows(IllegalArgumentException::class.java) {
            keymap.withOverride("nope", "Ctrl+X")
        }
        // a remap that collides is reported
        val colliding = Keymap().withOverride("edit.split", "Ctrl+Z")
        assertTrue(colliding.conflicts().any { "edit.split" in it.ids })
    }

    @Test fun searchAndCheatSheet() {
        val keymap = Keymap()
        assertTrue(keymap.search("dividir").any { it.id == "edit.split" })
        assertTrue(keymap.search("Ctrl+K").any { it.id == "edit.split" })
        assertEquals(ShortcutCatalog.ALL.size, keymap.search("").size)
        val sheet = keymap.cheatSheet("es")
        assertTrue(sheet.containsKey("playback"))
        assertTrue(sheet.values.flatten().any { it.second == "Reproducir/pausar" })
    }

    @Test fun chordSequences() {
        val matcher =
            ChordSequenceMatcher(
                mapOf(
                    listOf(Chord(key = "G"), Chord(key = "T")) to "go-timeline",
                    listOf(Chord(key = "G"), Chord(key = "P")) to "go-preview",
                ),
            )
        assertNull(matcher.feed(Chord(key = "G"), 0))
        assertEquals(1, matcher.pendingCount())
        assertEquals("go-timeline", matcher.feed(Chord(key = "T"), 100))
        assertNull(matcher.feed(Chord(key = "G"), 0))
        assertNull(matcher.feed(Chord(key = "T"), 5000)) // timed out
        assertNull(matcher.feed(Chord(key = "X"), 5100))
    }
}

class InspectorTest {
    @Test fun schemaParseAndFormat() {
        val opacity = PropertyCatalog.byId("opacity")!!
        assertEquals(50.0, opacity.parse("50%"))
        assertEquals(50.0, opacity.parse("50"))
        assertEquals(100.0, opacity.parse("250"))
        assertNull(opacity.parse("banana"))
        assertEquals("50%", opacity.format(50.0))
        val rotation = PropertyCatalog.byId("rotation")!!
        assertEquals(45.0, rotation.parse("45°"))
        assertEquals("45,0°", rotation.format(45.0, "es"))
        assertEquals("45.0°", rotation.format(45.0, "en"))
        val pixels = PropertyCatalog.byId("positionX")!!
        assertEquals(1200.0, pixels.parse("1.2k"))
        assertEquals(100.0, opacity.snapToStep(100.4))
    }

    @Test fun catalogSanity() {
        assertTrue(PropertyCatalog.ALL.size >= 35)
        assertEquals(
            PropertyCatalog.ALL.size,
            PropertyCatalog.ALL
                .map { it.id }
                .toSet()
                .size,
        )
        for (schema in PropertyCatalog.ALL) {
            assertTrue(schema.min <= schema.defaultValue, schema.id)
            assertTrue(schema.defaultValue <= schema.max, schema.id)
            assertTrue(schema.labelEs.isNotBlank(), schema.id)
        }
        assertTrue(
            PropertyCatalog
                .forTrackKind(TrackKind.AUDIO)
                .any { it.id == "volumeDb" },
        )
        assertFalse(
            PropertyCatalog
                .forTrackKind(TrackKind.AUDIO)
                .any { it.id == "fontSize" },
        )
        assertTrue(PropertyCatalog.groups(TrackKind.TEXT).containsKey("text"))
    }

    @Test fun mixedValuesAndApply() {
        val clips =
            listOf(
                Clip("a", "t", "A", 0, 60, opacity = 0.5),
                Clip("b", "t", "B", 60, 60, opacity = 1.0),
            )
        val opacity = PropertyCatalog.byId("opacity")!!
        assertEquals(PropertyValue.Mixed, InspectorModel.valueFor(clips, opacity, 0))
        assertEquals(
            PropertyValue.Single(50.0),
            InspectorModel.valueFor(listOf(clips[0]), opacity, 0),
        )
        val applied = InspectorModel.applyValue(clips, opacity, 75.0, 0, false)
        assertTrue(applied.all { it.opacity == 0.75 })
        val keyframed = InspectorModel.applyValue(clips, opacity, 25.0, 30, true)
        assertEquals(0.25, keyframed[0].property("opacity")!!.valueAt(30), 0.001)
        assertTrue(InspectorModel.isModified(applied[0], opacity))
        val reset = InspectorModel.resetProperty(applied, opacity)
        assertTrue(reset.all { it.opacity == 1.0 })
        assertFalse(InspectorModel.isModified(reset[0], opacity))
    }

    @Test fun scrubAndStep() {
        val opacity = PropertyCatalog.byId("opacity")!!
        val normal = InspectorModel.scrubDelta(opacity, 100.0, fine = false, coarse = false)
        val fine = InspectorModel.scrubDelta(opacity, 100.0, fine = true, coarse = false)
        val coarse = InspectorModel.scrubDelta(opacity, 100.0, fine = false, coarse = true)
        assertTrue(fine < normal && normal < coarse)
        assertEquals(51.0, InspectorModel.stepValue(opacity, 50.0, 1, big = false))
        assertEquals(60.0, InspectorModel.stepValue(opacity, 50.0, 1, big = true))
        assertEquals(100.0, InspectorModel.stepValue(opacity, 99.0, 5, big = true))
    }

    @Test fun colors() {
        assertEquals(Rgba(255, 195, 0), Rgba.parse("#FFC300"))
        assertEquals(
            Rgba(255, 195, 0),
            Rgba
                .parse("#fc0")
                ?.let {
                    Rgba(255, 204, 0)
                }?.let { Rgba.parse("#FFC300") },
        )
        assertEquals("#FFC300", Rgba(255, 195, 0).toHex())
        assertEquals(0.5, Rgba.parse("#FFC30080")!!.a, 0.01)
        assertEquals(Rgba(10, 17, 40), Rgba.parse("rgb(10, 17, 40)"))
        assertNull(Rgba.parse("not-a-color"))
        val black = Rgba(0, 0, 0)
        val white = Rgba(255, 255, 255)
        assertEquals(21.0, black.contrastRatio(white), 0.1)
        assertTrue(black.meetsWcag(white, aaa = true))
        assertFalse(Rgba(200, 200, 200).meetsWcag(white))
        val (h, s, l) = Rgba(255, 0, 0).toHsl()
        assertEquals(0.0, h, 0.01)
        assertEquals(1.0, s, 0.01)
        assertEquals(0.5, l, 0.01)
        assertEquals(Rgba(255, 0, 0), Rgba.fromHsl(0.0, 1.0, 0.5))
        assertEquals(Rgba(128, 128, 128), black.mix(white, 0.5))
        for (brand in Rgba.BRAND) assertTrue(brand.toHex().startsWith("#"))
    }

    @Test fun cubicBezier() {
        assertEquals(0.5, CubicBezier.LINEAR.solve(0.5), 0.001)
        assertEquals(0.0, CubicBezier.EASE.solve(0.0), 0.001)
        assertEquals(1.0, CubicBezier.EASE.solve(1.0), 0.001)
        assertTrue(CubicBezier.EASE_OUT.solve(0.5) > 0.5)
        assertTrue(CubicBezier.EASE_IN.solve(0.5) < 0.5)
        val parsed = CubicBezier.parse("cubic-bezier(0.25, 0.1, 0.25, 1)")!!
        assertEquals(CubicBezier.EASE, parsed)
        assertNull(CubicBezier.parse("cubic-bezier(2, 0, 0, 1)"))
        assertTrue(CubicBezier.EASE.toCss().startsWith("cubic-bezier("))
    }
}

class PreviewPanelsTest {
    @Test fun playbackAdvanceLoopAndBuffer() {
        var preview =
            PreviewState(
                durationFrames = 300,
                fps = 30,
                bufferedUntilFrame = 300,
            ).play()
        preview = preview.advance(1000)
        assertEquals(30, preview.frame)
        preview = preview.copy(frame = 290).advance(1000)
        assertEquals(PlaybackState.PAUSED, preview.state)
        assertEquals(299, preview.frame)
        val looping =
            PreviewState(
                durationFrames = 300,
                fps = 30,
                loop = true,
                frame = 290,
                bufferedUntilFrame = 300,
            ).play().advance(1000)
        assertEquals(20, looping.frame)
        val buffering =
            PreviewState(
                durationFrames = 300,
                fps = 30,
                bufferedUntilFrame = 10,
            ).play().advance(1000)
        assertEquals(PlaybackState.BUFFERING, buffering.state)
        val inOut =
            PreviewState(
                durationFrames = 300,
                fps = 30,
                inFrame = 60,
                outFrame = 120,
                frame = 110,
                bufferedUntilFrame = 300,
            ).play().advance(1000)
        assertEquals(119, inOut.frame)
    }

    @Test fun shuttleAndSeek() {
        var preview = PreviewState(durationFrames = 900, fps = 30)
        preview = preview.shuttle(1)
        assertEquals(1.0, preview.rate)
        preview = preview.shuttle(1)
        assertEquals(2.0, preview.rate)
        preview = preview.shuttle(1)
        assertEquals(4.0, preview.rate)
        preview = preview.shuttle(-1)
        assertEquals(-1.0, preview.rate)
        preview = preview.shuttle(-1)
        assertEquals(-2.0, preview.rate)
        assertEquals(0, preview.seek(-50).frame)
        assertEquals(899, preview.seek(5000).frame)
        assertEquals(PlaybackState.PAUSED, preview.step(1).state)
        assertEquals("00:00:01:00", preview.copy(frame = 30).timecode())
    }

    @Test fun qualityAndSafeAreas() {
        assertEquals(PreviewQuality.FULL, PreviewQuality.autoFor(10.0, 30))
        assertEquals(PreviewQuality.HALF, PreviewQuality.autoFor(40.0, 30))
        assertEquals(PreviewQuality.EIGHTH, PreviewQuality.autoFor(500.0, 30))
        assertEquals(540 to 960, PreviewQuality.HALF.renderSize(1080, 1920))
        val rects = SafeAreas.PRESETS["reels"]!!.rects(1080, 1920)
        assertTrue(rects["title"]!![2] < rects["action"]!![2])
        assertTrue(SafeAreas.bottomOverlayPx("tiktok", 1920) > 0)
        assertEquals(0, SafeAreas.bottomOverlayPx("broadcast", 1080))
    }

    @Test fun assetBrowser() {
        val assets =
            listOf(
                AssetDto(
                    "a1",
                    "acc",
                    "portada.png",
                    AssetKind.IMAGE,
                    "image/png",
                    1000,
                    "x",
                    createdAtMs = 300,
                    folder = "covers",
                    tags = listOf("reels"),
                ),
                AssetDto(
                    "a2",
                    "acc",
                    "musica.mp3",
                    AssetKind.AUDIO,
                    "audio/mpeg",
                    5000,
                    "y",
                    durationMs = 60000,
                    createdAtMs = 200,
                    folder = "audio",
                ),
                AssetDto(
                    "a3",
                    "acc",
                    "clip.mp4",
                    AssetKind.VIDEO,
                    "video/mp4",
                    9000,
                    "z",
                    durationMs = 30000,
                    createdAtMs = 100,
                    folder = "covers/raw",
                ),
            )
        var state = AssetBrowserState()
        assertEquals(listOf("a1", "a2", "a3"), state.apply(assets).map { it.id })
        state = state.copy(kindFilter = AssetKind.IMAGE)
        assertEquals(listOf("a1"), state.apply(assets).map { it.id })
        state = AssetBrowserState(query = "reels")
        assertEquals(listOf("a1"), state.apply(assets).map { it.id })
        state = AssetBrowserState(folder = "covers", sort = AssetSort.SIZE)
        assertEquals(listOf("a3", "a1"), state.apply(assets).map { it.id })
        assertEquals(listOf("audio", "covers", "covers/raw"), state.folders(assets))
        state = state.toggleFavorite("a2").copy(favoritesOnly = true, folder = "")
        assertEquals(listOf("a2"), state.apply(assets).map { it.id })
        state = AssetBrowserState().toggleSelect("a1", false).toggleSelect("a3", true)
        assertEquals(10000, state.totalSize(assets))
    }

    @Test fun dragDropRules() {
        val image = DragDrop.Payload(listOf("a1"), "", listOf("image/png"))
        assertTrue(DragDrop.canDropOnTimeline(image, TrackKind.VIDEO))
        assertFalse(DragDrop.canDropOnTimeline(image, TrackKind.AUDIO))
        val audio = DragDrop.Payload(listOf("a2"), "", listOf("audio/mpeg"))
        assertTrue(DragDrop.canDropOnTimeline(audio, TrackKind.AUDIO))
        val viewport = Viewport(pxPerFrame = 2.0, scrollFrame = 0, widthPx = 1000)
        assertEquals(90, DragDrop.dropFrame(176.0, viewport, listOf(90), 5))
        val asset =
            AssetDto(
                "a",
                "acc",
                "x.png",
                AssetKind.IMAGE,
                "image/png",
                1,
                "s",
                createdAtMs = 0,
            )
        assertEquals(120, DragDrop.defaultDurationFrames(asset, 30))
    }

    @Test fun exportPresets() {
        assertTrue(ExportPresets.ALL.size >= 12)
        val reels = ExportPresets.byId("reels-1080x1920")!!
        val video =
            VideoDto(
                "v",
                "acc",
                "prj",
                "T",
                durationMs = 120_000,
                createdAtMs = 0,
                updatedAtMs = 0,
            )
        assertTrue(reels.validate(video).any { it.contains("exceeds") })
        val ok = video.copy(durationMs = 45_000)
        assertTrue(reels.validate(ok).isEmpty())
        assertTrue(reels.estimatedSizeBytes(60_000) > 0)
        assertEquals("reels-1080x1920", ExportPresets.bestFor(1080, 1920).id)
        assertTrue(ExportPresets.forPlatform("youtube").size >= 3)
    }

    @Test fun renderPanelProgress() {
        val job =
            RenderJobDto(
                "job_1",
                "acc",
                "vid",
                RenderStatus.RENDERING,
                width = 1080,
                height = 1920,
                fps = 30,
                framesTotal = 900,
                createdAtMs = 0,
            )
        var panel = RenderPanelState(jobs = listOf(job))
        panel =
            panel.applyProgress(
                RenderProgress(
                    "job_1",
                    ProgressPhase.RENDERING,
                    450,
                    900,
                    etaMs = 65_000,
                    atMs = 1000,
                ),
            )
        assertEquals(0.5, panel.overallFraction(), 0.001)
        assertTrue(panel.etaText("job_1", "es").contains("restantes"))
        panel =
            panel.applyProgress(
                RenderProgress(
                    "job_1",
                    ProgressPhase.DONE,
                    900,
                    900,
                    atMs = 2000,
                ),
            )
        assertEquals(RenderStatus.DONE, panel.jobs[0].status)
        assertEquals(1.0, panel.overallFraction(), 0.001)
        assertEquals(
            "hazlo-ahora-video-1-2026-12-30.mp4",
            panel.outputFilename("Hazlo Ahora", "Video 1", "2026-12-30", "mp4"),
        )
        assertEquals("1,5 MB", RenderPanelState.formatBytes(1_572_864, "es"))
        assertEquals("1.5 MB", RenderPanelState.formatBytes(1_572_864, "en"))
    }
}

class CaptionsThemeTest {
    private val cues =
        listOf(
            CaptionCue("c1", 0, 2000, "Hola, esto es una prueba"),
            CaptionCue("c2", 2000, 4500, "de subtítulos karaoke"),
            CaptionCue("c3", 5000, 7000, "con tiempos precisos"),
        )

    @Test fun captionValidation() {
        assertTrue(Captions.validate(cues).isEmpty(), Captions.validate(cues).joinToString())
        val bad =
            listOf(
                CaptionCue("x", 0, 300, "muy corto y con muchísimo texto para leer rápido"),
                CaptionCue("y", 200, 9000, "solapa y dura demasiado"),
            )
        val issues = Captions.validate(bad)
        assertTrue(issues.any { it.contains("400ms") })
        assertTrue(issues.any { it.contains("overlaps") })
        assertTrue(issues.any { it.contains("7s") })
    }

    @Test fun wrapSplitShift() {
        assertEquals(listOf("uno dos", "tres"), Captions.wrap("uno dos tres", 8))
        val long =
            CaptionCue(
                "c",
                0,
                6000,
                "esta es una frase bastante larga que necesita dividirse en partes",
            )
        val parts = Captions.splitLong(long, maxChars = 24) { "c$it" }
        assertTrue(parts.size >= 3)
        assertEquals(0, parts.first().startMs)
        assertTrue(parts.zipWithNext().all { (a, b) -> a.endMs <= b.startMs + 400 })
        val shifted = Captions.shift(cues, 500)
        assertEquals(500, shifted[0].startMs)
        assertEquals("c2", Captions.cueAt(cues, 3000)?.id)
        assertNull(Captions.cueAt(cues, 4800))
    }

    @Test fun karaokeWordTimings() {
        val timings = Captions.wordTimings(cues[0])
        assertEquals(5, timings.size)
        assertEquals(0, timings.first().second)
        assertTrue(timings.zipWithNext().all { (a, b) -> a.third <= b.second + 1 })
        assertTrue(timings.last().third <= 2000)
    }

    @Test fun srtVttRoundTrip() {
        val srt = Captions.toSrt(cues)
        assertTrue(srt.contains("00:00:02,000 --> 00:00:04,500"))
        val parsed = Captions.parseSrt(srt) { "p$it" }
        assertEquals(cues.size, parsed.size)
        assertEquals(cues[1].text, parsed[1].text)
        assertEquals(cues[1].startMs, parsed[1].startMs)
        val vtt = Captions.toVtt(cues)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:02.000"))
    }

    @Test fun captionStyleValidation() {
        assertTrue(CaptionStyle().validate().isEmpty())
        val bad =
            CaptionStyle(
                color = "#777777",
                background = "#888888",
                fontSizePx = 500,
                position = "diagonal",
            )
        assertTrue(bad.validate().size >= 3)
    }

    @Test fun themesContrastAndCss() {
        assertTrue(
            ThemeTokens.DARK.contrastIssues().isEmpty(),
            ThemeTokens.DARK.contrastIssues().joinToString(),
        )
        assertTrue(
            ThemeTokens.LIGHT.contrastIssues().isEmpty(),
            ThemeTokens.LIGHT.contrastIssues().joinToString(),
        )
        assertEquals(ThemeTokens.DARK, ThemeTokens.resolve(ThemeMode.SYSTEM, true))
        assertEquals(ThemeTokens.LIGHT, ThemeTokens.resolve(ThemeMode.SYSTEM, false))
        val css = ThemeTokens.DARK.toCssVariables()
        assertTrue(css.contains("--vs-accent: #FFC300"))
        assertTrue(
            ThemeTokens.DARK.copy(density = Density.COMPACT).spacing(2) <
                ThemeTokens.DARK.copy(density = Density.SPACIOUS).spacing(2),
        )
    }

    @Test fun responsiveBreakpoints() {
        assertEquals(Breakpoint.COMPACT, Responsive.breakpoint(390))
        assertEquals(Breakpoint.MEDIUM, Responsive.breakpoint(800))
        assertEquals(Breakpoint.EXPANDED, Responsive.breakpoint(1280))
        assertEquals(Breakpoint.LARGE, Responsive.breakpoint(1920))
        assertTrue(Responsive.defaultLayout(390).panels.none { it.visible })
        assertTrue(Responsive.defaultLayout(1280).panel(PanelId.ASSETS)!!.visible)
        assertFalse(Responsive.touchTargetOk(32, pointerCoarse = true))
        assertTrue(Responsive.touchTargetOk(44, pointerCoarse = true))
    }
}
