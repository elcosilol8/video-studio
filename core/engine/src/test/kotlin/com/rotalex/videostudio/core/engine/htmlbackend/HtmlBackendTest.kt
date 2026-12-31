package com.rotalex.videostudio.core.engine.htmlbackend

import com.rotalex.videostudio.core.engine.mcp.Sha256
import com.rotalex.videostudio.core.engine.script.DrawCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HtmlBackendTest {
    private fun sampleScene(): HtmlScene =
        HtmlScene.verticalReel(
            durationSeconds = 2.0,
            background = 0xFF0A1128,
            elements =
                listOf(
                    HtmlElement.Rect(
                        id = "card",
                        x = 80.0,
                        y = 400.0,
                        width = 920.0,
                        height = 600.0,
                        fill = 0xFF16213E,
                        cornerRadius = 32.0,
                        tracks =
                            listOf(
                                HtmlTrack(
                                    HtmlProperty.Y,
                                    listOf(
                                        HtmlKeyframe(0.0, 600.0, HtmlEasing.EASE_OUT),
                                        HtmlKeyframe(0.5, 400.0),
                                    ),
                                ),
                                HtmlTrack(
                                    HtmlProperty.OPACITY,
                                    listOf(HtmlKeyframe(0.0, 0.0), HtmlKeyframe(0.5, 1.0)),
                                ),
                            ),
                    ),
                    HtmlElement.Text(
                        id = "title",
                        text = "Deterministic <HTML> & friends",
                        x = 80.0,
                        y = 200.0,
                        sizePx = 96.0,
                        fill = 0xFFFFFFFF,
                        bold = true,
                    ),
                    HtmlElement.Ellipse(
                        id = "dot",
                        x = 500.0,
                        y = 1200.0,
                        width = 80.0,
                        height = 80.0,
                        fill = 0xFFFFC300,
                    ),
                    HtmlElement.Line(
                        id = "rule",
                        x1 = 80.0,
                        y1 = 340.0,
                        x2 = 1000.0,
                        y2 = 340.0,
                        stroke = 0xFF4CC9F0,
                        strokeWidth = 4.0,
                    ),
                ),
        )

    @Test
    fun `scene validation catches structural problems`() {
        assertTrue(sampleScene().problems().isEmpty())
        val broken =
            HtmlScene(
                width = 1080,
                height = 1920,
                fps = 30.0,
                durationSeconds = 2.0,
                background = 0xFF000000,
                elements =
                    listOf(
                        HtmlElement.Rect("dup", 0.0, 0.0, -5.0, 10.0, 0xFFFFFFFF),
                        HtmlElement.Rect("dup", 0.0, 0.0, 5.0, 10.0, 0xFFFFFFFF),
                        HtmlElement.Image(
                            "img",
                            "https://example.com/x.png",
                            0.0,
                            0.0,
                            100.0,
                            100.0,
                        ),
                        HtmlElement.Text("bad id!", "", 0.0, 0.0, 48.0, 0xFFFFFFFF),
                    ),
            )
        val problems = broken.problems()
        assertTrue(problems.any { it.contains("duplicate element id") }, problems.toString())
        assertTrue(problems.any { it.contains("negative size") }, problems.toString())
        assertTrue(problems.any { it.contains("remote image") }, problems.toString())
        assertThrows(IllegalArgumentException::class.java) { broken.requireValid() }
        assertThrows(IllegalArgumentException::class.java) { HtmlGenerator.generate(broken) }
    }

    @Test
    fun `track interpolation holds ends and eases`() {
        val track =
            HtmlTrack(
                HtmlProperty.X,
                listOf(
                    HtmlKeyframe(1.0, 100.0, HtmlEasing.LINEAR),
                    HtmlKeyframe(3.0, 300.0),
                ),
            )
        assertEquals(100.0, track.valueAt(0.0))
        assertEquals(200.0, track.valueAt(2.0))
        assertEquals(300.0, track.valueAt(99.0))
        val eased =
            HtmlTrack(
                HtmlProperty.OPACITY,
                listOf(
                    HtmlKeyframe(0.0, 0.0, HtmlEasing.EASE_IN),
                    HtmlKeyframe(1.0, 1.0),
                ),
            )
        assertEquals(0.125, eased.valueAt(0.5), 1e-9)
        assertEquals(0.0, HtmlEasing.STEP.apply(0.99))
        assertEquals(1.0, HtmlEasing.STEP.apply(1.0))
        assertEquals(HtmlEasing.EASE_OUT_BACK, HtmlEasing.fromWire("easeOutBack"))
        assertEquals(null, HtmlEasing.fromWire("bounce"))
    }

    @Test
    fun `generation is byte deterministic and seekable`() {
        val scene = sampleScene()
        val first = HtmlGenerator.generate(scene)
        val second = HtmlGenerator.generate(sampleScene())
        assertEquals(first.html, second.html)
        assertEquals(first.sha256, second.sha256)
        assertEquals(Sha256.hex(first.html), first.sha256)
        assertTrue(first.html.contains("window.__seek"))
        assertTrue(first.html.contains("window.__composition"))
        assertTrue(first.html.contains("id=\"card\""))
        assertTrue(first.html.contains("Deterministic &lt;HTML&gt; &amp; friends"))
        assertFalse(first.html.contains("Math.random"))
        assertFalse(first.html.contains("Date.now"))
        assertFalse(first.html.contains("http://"))
        assertFalse(first.html.contains("https://"))
        val changed = scene.copy(durationSeconds = 3.0)
        assertNotEquals(first.sceneHash, HtmlGenerator.sceneHash(changed))
    }

    @Test
    fun `script canvas commands are baked into the document`() {
        val scene =
            HtmlScene(
                width = 200,
                height = 200,
                fps = 30.0,
                durationSeconds = 1.0,
                background = 0xFF000000,
                elements =
                    listOf(
                        HtmlElement.ScriptCanvas(
                            id = "fx",
                            x = 0.0,
                            y = 0.0,
                            width = 200.0,
                            height = 200.0,
                            scriptHash = "b".repeat(64),
                            commandsByFrame =
                                mapOf(
                                    0L to
                                        listOf(
                                            DrawCommand.Clear(0xFF000000),
                                            DrawCommand.Circle(100.0, 100.0, 40.0, 0xFFFFC300),
                                        ),
                                    15L to
                                        listOf(
                                            DrawCommand.Clear(0xFF000000),
                                            DrawCommand.Rect(10.0, 10.0, 50.0, 50.0, 0xFF4CC9F0),
                                        ),
                                ),
                        ),
                    ),
            )
        val generated = HtmlGenerator.generate(scene)
        assertTrue(generated.html.contains("SCRIPT_FRAMES"))
        assertTrue(generated.html.contains("drawScriptFrame"))
        assertTrue(generated.html.contains("data-script-hash=\"${"b".repeat(64)}\""))
        assertTrue(generated.html.contains("\"circle\""))
    }

    @Test
    fun `pin verification accepts match and rejects mismatch`() {
        val bytes = "fake-bloodmotion-binary".encodeToByteArray()
        val pin = BloodmotionPin.ofBinary("0.5.0", "linux-x64", bytes)
        assertEquals(PinVerification.Match, pin.verify(bytes))
        val mismatch = pin.verify("tampered".encodeToByteArray())
        assertTrue(mismatch is PinVerification.Mismatch)
        assertTrue((mismatch as PinVerification.Mismatch).describe().contains("Refusing"))
        assertEquals(PinVerification.Match, pin.verifyDigest(pin.sha256.uppercase()))
        assertThrows(IllegalArgumentException::class.java) {
            BloodmotionPin("0.5.0", "not-a-hash", "linux-x64")
        }
        val roundTrip = BloodmotionPin.fromJson(pin.toJson())
        assertEquals(pin, roundTrip)
    }

    @Test
    fun `plan argv environment and cache key are stable`() {
        val request =
            HtmlRenderRequest(
                scene = sampleScene(),
                outputFileName = "reel.mp4",
                crf = 18,
                preset = "medium",
            )
        val pin = BloodmotionPin("0.5.0", "c".repeat(64), "linux-x64")
        val plan = BloodmotionPlanner.plan(request, pin, "/opt/bloodmotion")
        assertEquals("/opt/bloodmotion", plan.argv.first())
        assertTrue("render" in plan.argv)
        assertTrue("--json-summary" in plan.argv)
        assertEquals("off", plan.environment["BLOODMOTION_TELEMETRY"])
        assertEquals("1", plan.environment["BLOODMOTION_DETERMINISTIC"])
        assertEquals(60L, plan.expectedFrames)
        assertEquals(plan.cacheKey, BloodmotionPlanner.cacheKey(request, pin))
        assertEquals(64, plan.cacheKey.length)
        assertTrue(plan.describeCommand().contains("--output output/reel.mp4"))
        assertEquals(1, plan.files.size)
        assertTrue(plan.files.single().byteSize > 0)

        val otherCrf = request.copy(crf = 23)
        assertNotEquals(plan.cacheKey, BloodmotionPlanner.cacheKey(otherCrf, pin))
        val otherPin = pin.copy(sha256 = "d".repeat(64))
        assertNotEquals(plan.cacheKey, BloodmotionPlanner.cacheKey(request, otherPin))
        val otherScene = request.copy(scene = sampleScene().copy(durationSeconds = 4.0))
        assertNotEquals(plan.cacheKey, BloodmotionPlanner.cacheKey(otherScene, pin))
    }

    @Test
    fun `request validation rejects unsafe outputs`() {
        assertThrows(IllegalArgumentException::class.java) {
            HtmlRenderRequest(sampleScene(), "../evil.mp4")
        }
        assertThrows(IllegalArgumentException::class.java) {
            HtmlRenderRequest(sampleScene(), "movie.mov")
        }
        assertThrows(IllegalArgumentException::class.java) {
            HtmlRenderRequest(sampleScene(), "ok.mp4", crf = 99)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HtmlRenderRequest(sampleScene(), "ok.mp4", preset = "ludicrous")
        }
    }

    @Test
    fun `summary parsing tolerates logs and rejects garbage`() {
        val stdout =
            """
            bloodmotion 0.5.0
            rendering frame 60/60
            {"ok":true,"framesRendered":60,"width":1080,"height":1920,"fps":30,"durationSeconds":2,"outputBytes":123456,"cacheHit":false,"warnings":["slow"],"futureField":1}
            """.trimIndent()
        val parsed = BloodmotionOutputParser.parse(stdout)
        val summary = (parsed as SummaryParseResult.Parsed).summary
        assertTrue(summary.ok)
        assertEquals(60L, summary.framesRendered)
        assertEquals(listOf("slow"), summary.warnings)
        assertTrue(BloodmotionOutputParser.parse("no json here") is SummaryParseResult.Failed)
        assertTrue(
            BloodmotionOutputParser.parse("""{"ok":true}""") is SummaryParseResult.Failed,
        )
        assertEquals(
            "error: encoder died",
            BloodmotionOutputParser.lastErrorLine("info\nerror: encoder died\n"),
        )
    }

    @Test
    fun `checker names every mismatch`() {
        val request = HtmlRenderRequest(sampleScene(), "reel.mp4")
        val pin = BloodmotionPin("0.5.0", "c".repeat(64), "linux-x64")
        val plan = BloodmotionPlanner.plan(request, pin, "bloodmotion")
        val good =
            BloodmotionSummary(
                ok = true,
                framesRendered = 60,
                width = 1080,
                height = 1920,
                fps = 30.0,
                durationSeconds = 2.0,
                outputBytes = 999,
                cacheHit = false,
                warnings = emptyList(),
                error = null,
            )
        assertTrue(BloodmotionChecker.allPassed(BloodmotionChecker.check(request, plan, good, 0)))

        val bad = good.copy(framesRendered = 59, width = 720, outputBytes = 0)
        val checks = BloodmotionChecker.check(request, plan, bad, 1)
        assertFalse(BloodmotionChecker.allPassed(checks))
        val failed = checks.filter { !it.passed }.map { it.name }
        assertEquals(listOf("exit-code", "frames", "size", "output-nonempty"), failed)
        val report = BloodmotionChecker.reportJson(checks)
        assertTrue(report.contains("\"passed\": false"))

        val missing = BloodmotionChecker.check(request, plan, null, 0)
        assertTrue(missing.any { it.name == "summary-present" && !it.passed })
    }

    @Test
    fun `timeout estimate scales with work and workers`() {
        val small = HtmlRenderRequest(sampleScene(), "a.mp4", workers = 1)
        val parallel = HtmlRenderRequest(sampleScene(), "a.mp4", workers = 8)
        assertTrue(
            BloodmotionPlanner.estimateTimeoutSeconds(parallel) <=
                BloodmotionPlanner.estimateTimeoutSeconds(small),
        )
        assertTrue(BloodmotionPlanner.estimateTimeoutSeconds(small) >= 30)
    }
}
