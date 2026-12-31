package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class LottieAdapterTest {
    private val sampleJson =
        """
        {
          "v": "5.7.4", "nm": "sample", "fr": 30, "ip": 0, "op": 60, "w": 200, "h": 100,
          "assets": [
            {"id": "img1", "w": 50, "h": 50, "u": "images/", "p": "logo.png"},
            {"id": "pre1", "layers": [
              {"ind": 10, "nm": "inner", "ty": 4, "ip": 0, "op": 60,
               "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0},
                      "p": {"a": 0, "k": [10, 10, 0]}, "a": {"a": 0, "k": [0, 0, 0]},
                      "s": {"a": 0, "k": [100, 100, 100]}},
               "shapes": [{"ty": "gr", "it": [
                 {"ty": "rc", "p": {"a": 0, "k": [0, 0]}, "s": {"a": 0, "k": [20, 20]}},
                 {"ty": "fl", "c": {"a": 0, "k": [1, 0, 0, 1]}, "o": {"a": 0, "k": 100}}
               ]}]}
            ]}
          ],
          "layers": [
            {"ind": 1, "nm": "title", "ty": 5, "ip": 0, "op": 60,
             "ks": {"o": {"a": 1, "k": [
                       {"t": 0, "s": [0], "e": [100], "o": {"x": [0.42], "y": [0]}},
                       {"t": 30, "s": [100], "i": {"x": [0.58], "y": [1]}}]},
                    "r": {"a": 0, "k": 0},
                    "p": {"a": 1, "k": [
                       {"t": 0, "s": [0, 50, 0], "e": [100, 50, 0], "to": [30, -40, 0]},
                       {"t": 60, "s": [100, 50, 0], "ti": [-30, -40, 0]}]},
                    "a": {"a": 0, "k": [0, 0, 0]},
                    "s": {"a": 0, "k": [100, 100, 100]}},
             "t": {"d": {"k": [{"s": {"t": "Hola", "f": "Inter", "s": 40}}]}}},
            {"ind": 2, "nm": "bg", "ty": 1, "ip": 0, "op": 60, "sc": "#0a1128", "sw": 200, "sh": 100,
             "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0},
                    "p": {"a": 0, "k": [100, 50, 0]}, "a": {"a": 0, "k": [100, 50, 0]},
                    "s": {"a": 0, "k": [100, 100, 100]}}},
            {"ind": 3, "nm": "logo", "ty": 2, "refId": "img1", "ip": 10, "op": 50, "parent": 2,
             "ks": {"o": {"a": 0, "k": 80}, "r": {"a": 0, "k": 0},
                    "p": {"a": 0, "k": [20, 20, 0]}, "a": {"a": 0, "k": [0, 0, 0]},
                    "s": {"a": 0, "k": [50, 50, 100]}}},
            {"ind": 4, "nm": "nested", "ty": 0, "refId": "pre1", "ip": 0, "op": 60,
             "ks": {"o": {"a": 0, "k": 100}, "r": {"a": 0, "k": 0},
                    "p": {"a": 0, "k": [0, 0, 0]}, "a": {"a": 0, "k": [0, 0, 0]},
                    "s": {"a": 0, "k": [100, 100, 100]}}}
          ],
          "markers": [{"cm": "intro", "tm": 0, "dr": 30}, {"cm": "loop", "tm": 30, "dr": 30}]
        }
        """.trimIndent()

    private fun parseSample(): LottieComposition = (LottieParser.parse(sampleJson) as LibResult.Ok).value

    @Test
    fun `parse composition model`() {
        val comp = parseSample()
        assertEquals("sample", comp.name)
        assertEquals(30.0, comp.frameRate)
        assertEquals(2.0, comp.durationSeconds, 1e-9)
        assertEquals(4, comp.layers.size)
        assertEquals(2, comp.assets.size)
        assertEquals(2, comp.markers.size)
        assertEquals(LottieLayerType.TEXT, comp.layers[0].type)
        assertEquals("Hola", comp.layers[0].text)
        assertEquals(Rgba.fromHex("#0a1128"), comp.layers[1].solidColor)
        assertEquals(2, comp.layers[2].parentIndex)
        assertTrue(comp.assets[0].isExternalImage)
        assertTrue(comp.assets[1].isPrecomp)
    }

    @Test
    fun `parse rejects invalid compositions`() {
        assertTrue(LottieParser.parse("{}") is LibResult.Err)
        assertTrue(LottieParser.parse("""{"fr":0,"op":10,"w":10,"h":10}""") is LibResult.Err)
        assertTrue(LottieParser.parse("""{"fr":30,"ip":10,"op":5,"w":10,"h":10}""") is LibResult.Err)
        assertTrue(LottieParser.parse("not json") is LibResult.Err)
        assertTrue(LottieParser.parse("[1,2]") is LibResult.Err)
    }

    @Test
    fun `keyframe sampling with easing and hold`() {
        val comp = parseSample()
        val opacity = comp.layers[0].transform.opacityPercent
        assertEquals(0.0, opacity.sampleScalar(0.0), 1e-9)
        assertEquals(100.0, opacity.sampleScalar(30.0), 1e-9)
        assertEquals(100.0, opacity.sampleScalar(60.0), 1e-9)
        val mid = opacity.sampleScalar(15.0)
        assertTrue(mid in 40.0..60.0, "eased midpoint $mid")

        val hold =
            AnimatableProperty(
                null,
                listOf(
                    Keyframe(0.0, listOf(5.0), hold = true),
                    Keyframe(10.0, listOf(9.0)),
                ),
            )
        assertEquals(5.0, hold.sampleScalar(9.9), 1e-9)
        assertEquals(9.0, hold.sampleScalar(10.0), 1e-9)
    }

    @Test
    fun `spatial tangents bend the path`() {
        val comp = parseSample()
        val position = comp.layers[0].transform.position
        assertEquals(Vec2(0.0, 50.0), position.sampleVec2(0.0))
        assertEquals(Vec2(100.0, 50.0), position.sampleVec2(60.0))
        val mid = position.sampleVec2(30.0)
        assertTrue(mid.y < 50.0, "path should arc upward, got $mid")
        assertTrue(mid.x in 40.0..60.0)
    }

    @Test
    fun `cubic bezier easing properties`() {
        assertEquals(0.0, CubicBezierEasing.EASE.evaluate(0.0), 1e-9)
        assertEquals(1.0, CubicBezierEasing.EASE.evaluate(1.0), 1e-9)
        assertEquals(0.37, CubicBezierEasing.LINEAR.evaluate(0.37), 1e-9)
        var previous = -1.0
        for (i in 0..20) {
            val value = CubicBezierEasing.EASE_IN_OUT.evaluate(i / 20.0)
            assertTrue(value >= previous, "monotonic at $i")
            previous = value
        }
        assertEquals(0.5, CubicBezierEasing.EASE_IN_OUT.evaluate(0.5), 1e-6)
    }

    @Test
    fun `world matrix and opacity walk parents`() {
        val comp = parseSample()
        val logo = comp.layers[2]
        assertEquals(0.8, comp.worldOpacity(logo, 20.0), 1e-9)
        val matrix = comp.worldMatrix(logo, 20.0)
        val origin = matrix.apply(Vec2(0.0, 0.0))
        // bg at (100,50) anchor (100,50) => identity-ish; logo at (20,20) scale .5
        assertEquals(20.0, origin.x, 1e-6)
        assertEquals(20.0, origin.y, 1e-6)
        val scaled = matrix.apply(Vec2(10.0, 0.0))
        assertEquals(25.0, scaled.x, 1e-6)
    }

    @Test
    fun `affine inverse and composition`() {
        val m = Affine2D.translate(10.0, 20.0) * Affine2D.rotateDegrees(30.0) * Affine2D.scale(2.0, 3.0)
        val inverse = m.inverse()!!
        val point = Vec2(7.0, -3.0)
        val roundTrip = inverse.apply(m.apply(point))
        assertEquals(point.x, roundTrip.x, 1e-9)
        assertEquals(point.y, roundTrip.y, 1e-9)
        assertEquals(null, Affine2D.scale(0.0, 1.0).inverse())
    }

    @Test
    fun `fake renderer emits painter order commands`() {
        val comp = parseSample()
        val renderer = FakeLottieRenderer()
        val result =
            renderer.render(
                LottieRenderRequest(comp, frame = 20.0, viewportWidth = 400, viewportHeight = 200),
            ) as LibResult.Ok
        val commands = result.value.flattened()
        // Painter order: nested precomp (inner shape), logo, bg, title reversed listing.
        assertTrue(commands.any { it is DrawCommand.Solid && it.layerName == "bg" })
        assertTrue(commands.any { it is DrawCommand.TextRun && it.text == "Hola" })
        assertTrue(commands.any { it is DrawCommand.ImageRef && it.assetId == "img1" })
        assertTrue(commands.any { it is DrawCommand.ShapeGroup && it.layerName == "inner" })
        val bgIndex = commands.indexOfFirst { it.layerName == "bg" }
        val titleIndex = commands.indexOfFirst { it.layerName == "title" }
        assertTrue(bgIndex < titleIndex, "bg paints before title")
        assertEquals(20.0 / 60.0, result.value.progress, 1e-9)
    }

    @Test
    fun `fake renderer respects visibility window and dynamic properties`() {
        val comp = parseSample()
        val renderer = FakeLottieRenderer()
        val early = renderer.render(LottieRenderRequest(comp, 5.0, 200, 100)) as LibResult.Ok
        assertFalse(early.value.flattened().any { it.layerName == "logo" })

        val recolored =
            renderer.render(
                LottieRenderRequest(
                    comp,
                    20.0,
                    200,
                    100,
                    dynamicProperties =
                        listOf(
                            DynamicProperty.Recolor("bg", Rgba(1.0, 0.0, 0.0)),
                            DynamicProperty.SetText("title", "Chau"),
                            DynamicProperty.SetOpacity("logo", 0.25),
                        ),
                ),
            ) as LibResult.Ok
        val solid =
            recolored.value
                .flattened()
                .filterIsInstance<DrawCommand.Solid>()
                .first()
        assertEquals(Rgba(1.0, 0.0, 0.0), solid.color)
        val text =
            recolored.value
                .flattened()
                .filterIsInstance<DrawCommand.TextRun>()
                .first()
        assertEquals("Chau", text.text)
        val image =
            recolored.value
                .flattened()
                .filterIsInstance<DrawCommand.ImageRef>()
                .first()
        assertEquals(0.25, image.opacity, 1e-9)
    }

    @Test
    fun `audit detects features and recommends artifact`() {
        val comp = parseSample()
        val audit = LottieAuditor.audit(comp)
        assertTrue(LottieFeature.TEXT_LAYER in audit.features)
        assertTrue(LottieFeature.EXTERNAL_IMAGE in audit.features)
        assertTrue(LottieFeature.PRECOMP in audit.features)
        assertTrue(LottieFeature.MARKERS in audit.features)
        assertFalse(audit.requiresFullCompottie())
        assertEquals("compottie-lite", audit.recommendedArtifact())
        assertTrue(audit.warnings.any { it.contains("external image") })

        val withExpression =
            sampleJson.replace(
                "\"o\": {\"a\": 1, \"k\": [",
                "\"o\": {\"a\": 1, \"x\": \"time * 10\", \"k\": [",
            )
        val parsed = (LottieParser.parse(withExpression) as LibResult.Ok).value
        val exprAudit = LottieAuditor.audit(parsed)
        assertTrue(exprAudit.requiresFullCompottie())
        assertEquals("compottie", exprAudit.recommendedArtifact())
    }

    @Test
    fun `frame planning and markers`() {
        val comp = parseSample()
        assertEquals(30.0, comp.frameAt(0.5), 1e-9)
        assertEquals(0.5, comp.progressAt(30.0), 1e-9)
        assertEquals(45.0, comp.frameAtSeconds(1.5), 1e-9)
        assertEquals(15.0, comp.frameAtSeconds(2.5, loop = true), 1e-6)
        val plan = DotLottie.framePlan(comp, outputFps = 60.0, outputFrames = 121, loop = false)
        assertEquals(121, plan.size)
        assertEquals(0.0, plan.first(), 1e-9)
        assertEquals(60.0, plan.last(), 1e-9)
        val segment = DotLottie.markerSegment(comp, "intro")!!
        assertEquals(0.0, segment.start, 1e-9)
        assertEquals(0.5, segment.endInclusive, 1e-9)
    }

    @Test
    fun `dotlottie manifest parsing`() {
        val manifest =
            DotLottie.parseManifest(
                """{"version":"1.0","generator":"test","animations":[{"id":"main","speed":1.5,"loop":true}]}""",
            ) as LibResult.Ok
        assertEquals("main", manifest.value.animations[0].id)
        assertEquals(1.5, manifest.value.animations[0].speed, 1e-9)
        assertTrue(manifest.value.animations[0].loop)
        assertEquals("animations/main.json", DotLottie.animationPath("main"))
        assertTrue(DotLottie.parseManifest("""{"animations":[]}""") is LibResult.Err)
        assertTrue(DotLottie.isDotLottieFileName("anim.LOTTIE"))
    }

    @Test
    fun `helpers estimates and validation`() {
        val comp = parseSample()
        assertEquals(200L * 100 * 4 + 50L * 50 * 4, DotLottie.estimateDecodedBytes(comp))
        assertEquals(256 to 128, DotLottie.atlasSize(comp))
        assertTrue(DotLottie.validateFinite(comp).isEmpty())
        val curve = DotLottie.opacityCurve(comp, "title", 5)
        assertEquals(0.0, curve.first(), 1e-9)
        assertEquals(1.0, curve.last(), 1e-9)
        assertEquals(0.5, DotLottie.pingPongProgress(0.25), 1e-9)
        assertEquals(0.5, DotLottie.pingPongProgress(0.75), 1e-9)
        assertEquals(0.0, DotLottie.repeatProgress(0.5, 2.0), 1e-9)
        val hash1 = (DotLottie.contentHash(sampleJson) as LibResult.Ok).value
        val reordered = JsonValue.canonicalValue(JsonParser.parseOrThrow(sampleJson)).render()
        val hash2 = (DotLottie.contentHash(reordered) as LibResult.Ok).value
        assertEquals(hash1, hash2)
        assertTrue(abs(DotLottie.speedAdjustedDurationSeconds(comp, 2.0) - 1.0) < 1e-9)
    }

    @Test
    fun `rgba conversions`() {
        assertEquals("#FF8000", Rgba(1.0, 0.5, 0.0).toHex())
        assertEquals(Rgba(1.0, 0.0, 0.0), Rgba.fromHex("#ff0000"))
        assertEquals(0xFFFF0000.toInt(), Rgba(1.0, 0.0, 0.0).toArgbInt())
        assertEquals(Rgba(0.2, 0.4, 0.6), Rgba.fromLottie(listOf(0.2, 0.4, 0.6)))
        assertEquals(null, Rgba.fromLottie(listOf(0.2, 0.4)))
        assertEquals(null, Rgba.fromHex("not-a-color"))
    }
}
