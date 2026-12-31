package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubtitlesCameraTemplatesEngineTest {
    @Test
    fun `cues from shots cover dialogue without overlap`() {
        val shots = Fixtures.sampleShots()
        val cues = SubtitleEngine.cuesFromShots(shots)
        assertTrue(cues.isNotEmpty())
        for (i in 1 until cues.size) {
            assertTrue(cues[i].startSeconds >= cues[i - 1].startSeconds)
        }
        val findings = SubtitleEngine.validate(cues)
        assertTrue(findings.none { it.code == "caption-overlap" })
    }

    @Test
    fun `srt round trip`() {
        val cues =
            SubtitleEngine.cuesFromNarration(
                "Hola mundo. Esto es una prueba de subtítulos para el video.",
            )
        assertTrue(cues.size >= 2)
        val srt = SubtitleEngine.toSrt(cues)
        assertTrue(srt.contains(" --> "))
        assertTrue(srt.contains(","))
        val parsed = SubtitleEngine.parseSrt(srt)
        assertEquals(cues.size, parsed.size)
        assertEquals(cues[0].text, parsed[0].text)
        assertEquals(cues[0].startSeconds, parsed[0].startSeconds, 0.001)
    }

    @Test
    fun `webvtt has header and voice tags`() {
        val cues = SubtitleEngine.cuesFromShots(Fixtures.sampleShots())
        val vtt = SubtitleEngine.toWebVtt(cues)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("<v "))
    }

    @Test
    fun `cue time format and parse`() {
        assertEquals("00:01:05,500", SubtitleEngine.srtTime(65.5))
        assertEquals("00:01:05.500", SubtitleEngine.vttTime(65.5))
        assertEquals(65.5, SubtitleEngine.parseCueTime("00:01:05,500")!!, 1e-9)
        assertEquals(5.25, SubtitleEngine.parseCueTime("00:05.250")!!, 1e-9)
    }

    @Test
    fun `wrap balances lines`() {
        val style = CaptionStyle(maxCharsPerLine = 20, maxLines = 2)
        val lines =
            SubtitleEngine.wrap(
                "una frase bastante larga para dos líneas",
                style,
            )
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.length <= 24 })
    }

    @Test
    fun `fast captions are flagged`() {
        val cue =
            SubtitleCue(
                index = 1,
                startSeconds = 0.0,
                endSeconds = 0.5,
                lines = listOf("demasiado texto para medio segundo de pantalla"),
            )
        val findings = SubtitleEngine.validate(listOf(cue))
        assertTrue(findings.any { it.code == "caption-too-fast" })
    }

    @Test
    fun `karaoke cues highlight one word at a time`() {
        val cues = SubtitleEngine.karaokeCues("hola mundo otra vez")
        assertEquals(4, cues.size)
        assertTrue(cues[0].text.startsWith("HOLA"))
        assertTrue(cues[1].text.contains("MUNDO"))
    }

    @Test
    fun `shift and scale cues`() {
        val cues = SubtitleEngine.cuesFromNarration("Hola mundo de prueba.")
        val shifted = SubtitleEngine.shift(cues, 10.0)
        assertEquals(cues[0].startSeconds + 10.0, shifted[0].startSeconds, 0.001)
        val scaled = SubtitleEngine.scale(cues, 2.0)
        assertEquals(
            cues[0].durationSeconds * 2,
            scaled[0].durationSeconds,
            0.01,
        )
    }

    // ---- Camera ----

    @Test
    fun `field of view narrows with longer lens`() {
        val sensor = SensorFormat.FULL_FRAME
        val wide = CameraGeometry.horizontalFov(24.0, sensor)
        val tele = CameraGeometry.horizontalFov(85.0, sensor)
        assertTrue(wide > tele)
        assertTrue(wide in 70.0..80.0)
        assertTrue(tele in 20.0..28.0)
    }

    @Test
    fun `distance for shot size is monotonic`() {
        val ews = CameraGeometry.distanceForShotSize(ShotSize.EXTREME_WIDE, 24.0)
        val wide = CameraGeometry.distanceForShotSize(ShotSize.WIDE, 24.0)
        val cu = CameraGeometry.distanceForShotSize(ShotSize.CLOSE_UP, 50.0)
        assertTrue(ews > wide)
        assertTrue(wide > cu)
        // Inverse: lens for that distance returns ~the same focal length.
        val lens = CameraGeometry.lensForDistance(ShotSize.WIDE, wide)
        assertEquals(24.0, lens, 1.5)
    }

    @Test
    fun `framing subject ratio grows when closer`() {
        val far = CameraGeometry.framing(35.0, 6.0)
        val near = CameraGeometry.framing(35.0, 2.0)
        assertTrue(near.subjectHeightRatio > far.subjectHeightRatio)
        assertTrue(near.frameHeightAtSubjectM < far.frameHeightAtSubjectM)
    }

    @Test
    fun `depth of field brackets the focus distance`() {
        val (near, far) = CameraGeometry.depthOfField(50.0, 2.8, 3.0)
        assertTrue(near < 3.0)
        assertTrue(far > 3.0)
        val hyperfocal = CameraGeometry.hyperfocalM(50.0, 8.0)
        assertTrue(hyperfocal > 5.0)
    }

    @Test
    fun `two character coverage stays on one side of the axis`() {
        val a = FloorPoint(0.0, 0.0)
        val b = FloorPoint(2.0, 0.0)
        val positions = AxisPlanner.twoCharacterCoverage(1, a, b, side = 1)
        assertEquals(5, positions.size)
        for (position in positions) {
            assertEquals(
                1,
                AxisPlanner.sideOfAxis(a, b, position.position),
                position.shotId,
            )
            assertTrue(position.distanceM > 0)
        }
        assertTrue(AxisPlanner.validateAxis(a, b, positions).isEmpty())
        val crossed =
            positions +
                CameraPosition(
                    shotId = "sc001-s99",
                    position = FloorPoint(1.0, -3.0),
                    lookAt = a,
                    lensMm = 35,
                    sideOfAxis = -1,
                )
        assertTrue(
            AxisPlanner
                .validateAxis(a, b, crossed)
                .any { it.code == "axis-crossed" },
        )
    }

    @Test
    fun `implied direction flips across the axis`() {
        val a = FloorPoint(0.0, 0.0)
        val b = FloorPoint(2.0, 0.0)
        val north = AxisPlanner.impliedDirection(a, b, FloorPoint(1.0, 4.0))
        val south = AxisPlanner.impliedDirection(a, b, FloorPoint(1.0, -4.0))
        assertEquals(north.opposite(), south)
        assertTrue(north.isLateral)
    }

    // ---- Templates ----

    @Test
    fun `template shares sum to about one`() {
        for (template in FormatTemplates.ALL) {
            assertEquals(1.0, template.shareSum, 0.02, template.id)
            assertEquals(
                template.targetSeconds,
                template.slotSeconds().sum(),
                0.05,
            )
        }
        val listicle = FormatTemplates.listicle(4)
        assertEquals(1.0, listicle.shareSum, 0.02)
        assertEquals(7, listicle.slots.size)
    }

    @Test
    fun `skeleton parses back into scenes per slot`() {
        val template = FormatTemplates.HOOK_PROBLEM_SOLUTION
        val skeleton = FormatTemplates.skeleton(template, title = "Prueba")
        val parsed = ScriptParser.parse(skeleton)
        assertEquals(template.slots.size, parsed.script.sceneCount)
        assertEquals("Prueba", parsed.script.title)
        val timing = NarrationTiming.timeScript(parsed.script)
        // Placeholder narration roughly fills the target duration.
        assertTrue(
            timing.totalSeconds in 25.0..75.0,
            "skeleton duration ${timing.totalSeconds}",
        )
    }

    @Test
    fun `conformance reports missing slots`() {
        val breakdown = Fixtures.sampleBreakdown()
        val results =
            FormatTemplates.conformance(
                FormatTemplates.MYTH_BUSTING,
                breakdown,
            )
        assertEquals(FormatTemplates.MYTH_BUSTING.slots.size, results.size)
        val findings =
            FormatTemplates.conformanceFindings(
                FormatTemplates.MYTH_BUSTING,
                breakdown,
            )
        assertTrue(findings.isNotEmpty())
        val best = FormatTemplates.bestFit(breakdown)
        assertTrue(best.id.isNotBlank())
    }

    @Test
    fun `target words scale with rate`() {
        val calm = FormatTemplates.targetWords(60.0, VoiceProfile.ES_CALM)
        val fast = FormatTemplates.targetWords(60.0, VoiceProfile.ES_FAST)
        assertTrue(fast > calm)
        assertEquals(150, FormatTemplates.targetWords(60.0, VoiceProfile.ES_DEFAULT))
    }

    // ---- Engine facade ----

    @Test
    fun `pipeline produces every artifact`() {
        val pkg =
            StoryboardEngine.run(
                Fixtures.sampleScriptText,
                StoryboardOptions(
                    template = FormatTemplates.HOOK_PROBLEM_SOLUTION,
                    targetSeconds = 45.0,
                ),
            )
        assertEquals(3, pkg.script.sceneCount)
        assertTrue(pkg.shotList.shots.isNotEmpty())
        assertTrue(pkg.panels.isNotEmpty())
        assertTrue(pkg.subtitles.isNotEmpty())
        assertTrue(pkg.schedule.dayCount >= 1)
        assertTrue(pkg.summaryLine().contains("escenas"))
        val artifacts = StoryboardEngine.artifacts(pkg)
        assertEquals(15, artifacts.size)
        assertTrue(artifacts.getValue("storyboard.md").contains("Storyboard"))
        assertTrue(artifacts.getValue("subtitles.srt").contains("-->"))
        // JSON artifacts parse.
        JsonReader.parse(artifacts.getValue("shots.json"))
        JsonReader.parse(artifacts.getValue("report.json"))
    }

    @Test
    fun `pipeline through adapters`() {
        val sink = CollectingSink()
        val (pkg, stored) =
            StoryboardEngine.runAndStore(
                TextScriptSource(Fixtures.sampleScriptText),
                sink,
            )
        assertEquals(1, sink.stored.size)
        assertTrue(stored.contains("storyboard.json"))
        assertEquals(pkg.script.title, sink.stored[0].script.title)
    }

    @Test
    fun `quick estimate triages duration`() {
        val estimate =
            StoryboardEngine.quickEstimate(
                Fixtures.sampleScriptText,
            )
        assertEquals(3, estimate.scenes)
        assertTrue(estimate.estimatedSeconds > 0)
        assertTrue(estimate.fitsWindow(1.0, 300.0))
        assertTrue(estimate.characters.contains("ANA"))
    }

    @Test
    fun `pipeline is deterministic`() {
        val a = StoryboardEngine.run(Fixtures.sampleScriptText)
        val b = StoryboardEngine.run(Fixtures.sampleScriptText)
        assertEquals(a.summaryLine(), b.summaryLine())
        assertEquals(
            StoryboardEngine.artifacts(a),
            StoryboardEngine.artifacts(b),
        )
    }
}
