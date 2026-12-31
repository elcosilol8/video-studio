package com.rotalex.videostudio.core.engine.lottie

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class JsonParserTest {
    @Test fun parsesNestedStructures() {
        val value = JsonParser.parse("""{"a":[1,2.5,"x",true,null],"b":{"c":-3e2}}""")
        val obj = value.asObj("$")
        assertEquals(5, obj.array("a")!!.size)
        assertEquals(-300.0, obj.obj("b")!!.double("c")!!, 1e-9)
    }

    @Test fun parsesStringEscapesAndSurrogates() {
        val value = JsonParser.parse("\"a\\n\\u00e9\\ud83d\\ude00\"") as JsonValue.Str
        assertEquals("a\né😀", value.value)
    }

    @Test fun rejectsTrailingContent() {
        assertThrows(LottieParseException::class.java) { JsonParser.parse("{} {}") }
    }

    @Test fun rejectsUnterminatedString() {
        assertThrows(LottieParseException::class.java) { JsonParser.parse("\"abc") }
    }

    @Test fun rejectsInvalidNumber() {
        assertThrows(LottieParseException::class.java) { JsonParser.parse("[01]") }
        assertThrows(LottieParseException::class.java) { JsonParser.parse("[1.]") }
    }

    @Test fun errorCarriesLineAndColumn() {
        val error =
            assertThrows(LottieParseException::class.java) {
                JsonParser.parse("{\n  \"a\": }")
            }
        assertTrue(error.message!!.contains("line 2"))
    }

    @Test fun roundTripsThroughSerializer() {
        val source = """{"x":[1,"two",false],"y":{"z":null}}"""
        assertEquals(source, JsonParser.parse(source).toJsonString())
    }

    @Test fun duplicateKeysKeepLast() {
        val obj = JsonParser.parse("""{"a":1,"a":2}""").asObj("$")
        assertEquals(2, obj.int("a"))
    }

    @Test fun depthCapRejectsHostileInput() {
        val deep = "[".repeat(300) + "]".repeat(300)
        assertThrows(LottieParseException::class.java) { JsonParser.parse(deep) }
    }
}

class AnimatedPropertyTest {
    @Test fun linearEasingIsIdentity() {
        assertEquals(0.37, CubicBezierEasing.LINEAR.evaluate(0.37), 1e-9)
    }

    @Test fun easeInOutIsSymmetric() {
        val easing = CubicBezierEasing.EASE_IN_OUT
        assertEquals(0.5, easing.evaluate(0.5), 1e-6)
        assertEquals(1.0, easing.evaluate(0.2) + easing.evaluate(0.8), 1e-6)
    }

    @Test fun easingEndpointsClamp() {
        assertEquals(0.0, CubicBezierEasing.EASE.evaluate(-1.0), 0.0)
        assertEquals(1.0, CubicBezierEasing.EASE.evaluate(2.0), 0.0)
    }

    @Test fun keyframedInterpolation() {
        val property =
            AnimatedProperty.Keyframed(
                listOf(
                    Keyframe(0.0, listOf(0.0, 100.0)),
                    Keyframe(10.0, listOf(50.0, 0.0)),
                ),
            )
        assertEquals(listOf(25.0, 50.0), property.valueAt(5.0))
        assertEquals(listOf(0.0, 100.0), property.valueAt(-5.0))
        assertEquals(listOf(50.0, 0.0), property.valueAt(99.0))
    }

    @Test fun holdKeyframeFreezes() {
        val property =
            AnimatedProperty.Keyframed(
                listOf(
                    Keyframe(0.0, listOf(10.0), hold = true),
                    Keyframe(10.0, listOf(20.0)),
                ),
            )
        assertEquals(10.0, property.scalarAt(9.9), 1e-9)
        assertEquals(20.0, property.scalarAt(10.0), 1e-9)
    }

    @Test fun spatialTangentsCurveThePath() {
        val property =
            AnimatedProperty.Keyframed(
                listOf(
                    Keyframe(
                        0.0,
                        listOf(0.0, 0.0),
                        spatialOut = listOf(0.0, 100.0),
                    ),
                    Keyframe(
                        10.0,
                        listOf(100.0, 0.0),
                        spatialIn = listOf(0.0, 100.0),
                    ),
                ),
            )
        val midpoint = property.valueAt(5.0)
        assertEquals(50.0, midpoint[0], 1e-6)
        assertTrue(midpoint[1] > 60.0, "curve should bow upward, got ${midpoint[1]}")
    }

    @Test fun colorConversionRoundTrips() {
        val color = LottieColor(1.0, 0.5, 0.0, 0.5)
        val restored = LottieColor.fromArgb(color.toArgb())
        assertEquals(1.0, restored.r, 0.01)
        assertEquals(0.5, restored.g, 0.01)
        assertEquals(0.5, restored.a, 0.01)
    }
}

class LottieParserTest {
    private val sample =
        """
        {
          "v": "5.7.0", "fr": 30, "ip": 0, "op": 60, "w": 400, "h": 400,
          "nm": "sample",
          "assets": [],
          "layers": [
            {
              "ddd": 0, "ind": 1, "ty": 4, "nm": "box", "sr": 1,
              "ks": {
                "o": {"a": 0, "k": 100},
                "r": {"a": 1, "k": [
                  {"t": 0, "s": [0], "o": {"x": [0.42], "y": [0]}},
                  {"t": 60, "s": [360], "i": {"x": [0.58], "y": [1]}}
                ]},
                "p": {"a": 0, "k": [200, 200, 0]},
                "a": {"a": 0, "k": [0, 0, 0]},
                "s": {"a": 0, "k": [100, 100, 100]}
              },
              "ao": 0,
              "shapes": [
                {"ty": "gr", "nm": "group", "it": [
                  {"ty": "rc", "s": {"a": 0, "k": [100, 80]},
                   "p": {"a": 0, "k": [0, 0]}, "r": {"a": 0, "k": 8}},
                  {"ty": "fl", "c": {"a": 0, "k": [1, 0.25, 0, 1]},
                   "o": {"a": 0, "k": 100}},
                  {"ty": "tr", "p": {"a": 0, "k": [0, 0]},
                   "a": {"a": 0, "k": [0, 0]}, "s": {"a": 0, "k": [100, 100]},
                   "r": {"a": 0, "k": 0}, "o": {"a": 0, "k": 100}}
                ]}
              ],
              "ip": 0, "op": 60, "st": 0, "bm": 0
            }
          ],
          "markers": [{"cm": "intro", "tm": 0, "dr": 30}]
        }
        """.trimIndent()

    @Test fun parsesComposition() {
        val composition = LottieParser().parse(sample)
        assertEquals("sample", composition.name)
        assertEquals(30.0, composition.frameRate, 1e-9)
        assertEquals(2.0, composition.durationSeconds, 1e-9)
        assertEquals(1, composition.layers.size)
        assertEquals(LottieLayerType.SHAPE, composition.layers[0].type)
        assertNotNull(composition.marker("intro"))
        assertTrue(composition.marker("intro")!!.contains(15.0))
    }

    @Test fun rejectsMissingFrameRate() {
        val broken = sample.replace("\"fr\": 30,", "")
        assertThrows(LottieParseException::class.java) { LottieParser().parse(broken) }
    }

    @Test fun rejectsExpressionsByDefault() {
        val withExpression =
            sample.replace(
                "\"o\": {\"a\": 0, \"k\": 100}",
                "\"o\": {\"a\": 0, \"k\": 100, \"x\": \"Math.random()*100\"}",
            )
        val error =
            assertThrows(LottieParseException::class.java) {
                LottieParser().parse(withExpression)
            }
        assertTrue(error.message!!.contains("expressions are not supported"))
    }

    @Test fun tolerantModeDropsExpressionsWithReport() {
        val withExpression =
            sample.replaceFirst(
                "\"o\": {\"a\": 0, \"k\": 100}",
                "\"o\": {\"a\": 0, \"k\": 100, \"x\": \"wiggle(2,10)\"}",
            )
        val result =
            LottieParser(LottieParseOptions(rejectExpressions = false))
                .parseWithReport(withExpression)
        assertEquals(1, result.droppedExpressions.size)
        assertEquals(1, result.composition.layers.size)
    }

    @Test fun findExpressionsPreflight() {
        val withExpression =
            sample.replaceFirst(
                "\"o\": {\"a\": 0, \"k\": 100}",
                "\"o\": {\"a\": 0, \"k\": 100, \"x\": \"time*10\"}",
            )
        assertEquals(1, findLottieExpressions(withExpression).size)
        assertEquals(0, findLottieExpressions(sample).size)
    }

    @Test fun splitPositionParses() {
        val split =
            sample.replace(
                "\"p\": {\"a\": 0, \"k\": [200, 200, 0]}",
                "\"p\": {\"s\": true, \"x\": {\"a\": 0, \"k\": 200}, \"y\": {\"a\": 0, \"k\": 150}}",
            )
        val layer = LottieParser().parse(split).layers[0]
        assertTrue(layer.transform.hasSplitPosition)
        assertEquals(200.0 to 150.0, layer.transform.evaluate(0.0).position)
    }
}

class LottieEvaluatorTest {
    private fun composition(): LottieComposition =
        LottieParser().parse(
            """
            {"v":"5.7","fr":30,"ip":0,"op":60,"w":400,"h":400,"nm":"t",
             "assets":[],"layers":[
               {"ind":2,"ty":4,"nm":"child","parent":1,"ip":0,"op":60,"st":0,
                "ks":{"o":{"a":0,"k":50},"r":{"a":0,"k":0},
                      "p":{"a":0,"k":[10,0]},"a":{"a":0,"k":[0,0]},
                      "s":{"a":0,"k":[100,100]}},
                "shapes":[{"ty":"gr","it":[
                  {"ty":"el","s":{"a":0,"k":[40,40]},"p":{"a":0,"k":[0,0]}},
                  {"ty":"fl","c":{"a":0,"k":[0,0,1,1]},"o":{"a":0,"k":100}},
                  {"ty":"tr","p":{"a":0,"k":[0,0]},"a":{"a":0,"k":[0,0]},
                   "s":{"a":0,"k":[100,100]},"r":{"a":0,"k":0},"o":{"a":0,"k":100}}
                ]}]},
               {"ind":1,"ty":3,"nm":"parent","ip":0,"op":60,"st":0,
                "ks":{"o":{"a":0,"k":100},"r":{"a":0,"k":90},
                      "p":{"a":0,"k":[200,200]},"a":{"a":0,"k":[0,0]},
                      "s":{"a":0,"k":[200,200]}},
                "shapes":[]}
             ]}
            """.trimIndent(),
        )

    @Test fun parentTransformComposes() {
        val frame = LottieEvaluator(composition()).evaluate(0.0)
        val child = frame.layers.first { it.layer.name == "child" }
        // Parent at (200,200), scale 2, rotate 90deg: child offset (10,0)
        // becomes (0, 20) in composition space.
        val origin = child.worldMatrix.transformPoint(0.0, 0.0)
        assertEquals(200.0, origin.first, 1e-6)
        assertEquals(220.0, origin.second, 1e-6)
        assertEquals(0.5, child.worldOpacity, 1e-9)
        assertEquals(1, child.drawCommands.size)
    }

    @Test fun evaluationIsDeterministicAndSeekable() {
        val evaluator = LottieEvaluator(composition())
        val first = evaluator.evaluate(30.0)
        evaluator.evaluate(0.0)
        evaluator.evaluate(59.0)
        val second = evaluator.evaluate(30.0)
        assertEquals(first.drawCommandCount, second.drawCommandCount)
        assertEquals(
            first.layers[0].worldMatrix,
            second.layers[0].worldMatrix,
        )
    }

    @Test fun invisibleLayersAreSkipped() {
        val frame = LottieEvaluator(composition()).evaluate(60.0)
        assertEquals(0, frame.layers.size)
    }

    @Test fun affineInverseRoundTrips() {
        val matrix =
            Affine2D.translation(10.0, 20.0) *
                Affine2D.rotationDegrees(33.0) * Affine2D.scaling(2.0, 0.5)
        val inverse = matrix.inverse()!!
        val point = matrix.transformPoint(7.0, -3.0)
        val back = inverse.transformPoint(point.first, point.second)
        assertEquals(7.0, back.first, 1e-9)
        assertEquals(-3.0, back.second, 1e-9)
        assertTrue((matrix * inverse).isIdentity(1e-9))
    }
}

class LottieGeometryTest {
    @Test fun ellipseFlatteningIsClosedAndSized() {
        val ellipse = BezierPath.ellipse(0.0, 0.0, 100.0, 60.0)
        val flat = flattenPath(ellipse, 0.1)
        assertTrue(flat.size > 20)
        val bounds = pathFlatBounds(ellipse)
        assertEquals(-50.0, bounds[0], 1.0)
        assertEquals(50.0, bounds[2], 1.0)
        assertEquals(-30.0, bounds[1], 1.0)
        assertEquals(30.0, bounds[3], 1.0)
    }

    @Test fun trimKeepsHalfTheLength() {
        val line =
            BezierPath(
                listOf(0.0 to 0.0, 100.0 to 0.0),
                listOf(0.0 to 0.0, 0.0 to 0.0),
                listOf(0.0 to 0.0, 0.0 to 0.0),
                closed = false,
            )
        val trimmed = trimPath(line, 0.25, 0.75)
        assertEquals(50.0, pathLength(trimmed), 1.0)
        val start = trimmed.vertices.first()
        assertEquals(25.0, start.first, 1.0)
    }

    @Test fun pointInPath() {
        val rect = BezierPath.rectangle(50.0, 50.0, 100.0, 100.0)
        assertTrue(pathContainsPoint(rect, 50.0, 50.0))
        assertFalse(pathContainsPoint(rect, 150.0, 50.0))
    }

    @Test fun roundedCornersAddVertices() {
        val rect = BezierPath.rectangle(0.0, 0.0, 100.0, 100.0)
        val rounded = roundCorners(rect, 10.0)
        assertEquals(8, rounded.vertices.size)
        assertTrue(abs(pathSignedArea(rounded)) < abs(pathSignedArea(rect)))
    }

    @Test fun dashSegmentsSplitLine() {
        val line =
            BezierPath(
                listOf(0.0 to 0.0, 100.0 to 0.0),
                listOf(0.0 to 0.0, 0.0 to 0.0),
                listOf(0.0 to 0.0, 0.0 to 0.0),
                closed = false,
            )
        val segments = dashSegments(line, listOf(10.0, 10.0))
        assertEquals(5, segments.size)
    }

    @Test fun gradientInterpolatesStops() {
        val gradient =
            LottieGradient(
                type = 1,
                stops =
                    listOf(
                        GradientStop(0.0, LottieColor(1.0, 0.0, 0.0)),
                        GradientStop(1.0, LottieColor(0.0, 0.0, 1.0)),
                    ),
                startPoint = AnimatedProperty.static(0.0, 0.0),
                endPoint = AnimatedProperty.static(100.0, 0.0),
            )
        val middle = gradient.colorAt(0.5)
        assertEquals(0.5, middle.r, 1e-9)
        assertEquals(0.5, middle.b, 1e-9)
    }
}
