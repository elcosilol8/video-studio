package com.rotalex.videostudio.core.engine.layers
import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.Vec2
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AnimatedConstraintsTest {
    @Test fun easings() {
        for (easing in Easing.entries) {
            assertEquals(0.0, easing.apply(0.0), 0.05, easing.name)
            assertEquals(1.0, easing.apply(1.0), 0.05, easing.name)
        }
        assertEquals(0.5, Easing.Linear.apply(0.5), 1e-9)
        assertTrue(Easing.EaseInQuad.apply(0.5) < 0.5)
        assertTrue(Easing.EaseOutQuad.apply(0.5) > 0.5)
        assertTrue(Easing.EaseOutBack.overshoots())
        assertFalse(Easing.Linear.overshoots())
        assertEquals(0.0, Easing.Step.apply(0.9), 1e-9)
        assertEquals(1.0, Easing.Step.apply(1.0), 1e-9)
    }

    @Test fun animatedFloat() {
        val ramp = AnimatedFloat.ramp(0, 0.0, 30, 100.0, Easing.Linear)
        assertEquals(0.0, ramp.evaluate(0.0), 1e-9)
        assertEquals(50.0, ramp.evaluate(15.0), 1e-9)
        assertEquals(100.0, ramp.evaluate(90.0), 1e-9) // clamp
        assertEquals(31, ramp.bake(0, 30).size)
        assertTrue(ramp.derivative(15.0) > 3.0)
        val loop =
            AnimatedFloat(
                listOf(Keyframe(0, 0.0, Easing.Linear), Keyframe(10, 10.0)),
                extrapolation = Extrapolation.Loop,
            )
        assertEquals(5.0, loop.evaluate(25.0), 1e-9)
        val pingPong =
            AnimatedFloat(
                listOf(Keyframe(0, 0.0, Easing.Linear), Keyframe(10, 10.0)),
                extrapolation = Extrapolation.PingPong,
            )
        assertEquals(5.0, pingPong.evaluate(15.0), 1e-9)
        val extended =
            AnimatedFloat(
                listOf(Keyframe(0, 0.0, Easing.Linear), Keyframe(10, 10.0)),
                extrapolation = Extrapolation.Extend,
            )
        assertEquals(20.0, extended.evaluate(20.0), 1e-9)
        val fade = AnimatedFloat.fadeInOut(0, 10, 100, 10)
        assertEquals(0.0, fade.evaluate(0.0), 1e-9)
        assertEquals(1.0, fade.evaluate(50.0), 1e-9)
        assertEquals(0.0, fade.evaluate(100.0), 1e-9)
    }

    @Test fun keyframeEdits() {
        var prop = AnimatedFloat.ramp(0, 0.0, 30, 1.0)
        prop = prop.withKeyframe(Keyframe(15, 0.5))
        assertEquals(3, prop.keyframes.size)
        prop = prop.withoutKeyframe(15)
        assertEquals(2, prop.keyframes.size)
        assertEquals(
            10,
            prop
                .shifted(10)
                .keyframes
                .first()
                .frame,
        )
        assertEquals(100.0, prop.mapped(100.0).evaluate(30.0), 1e-9)
        val baked =
            AnimatedFloat(
                (0..30 step 5).map {
                    Keyframe(it, it / 30.0, Easing.Linear)
                },
            )
        assertTrue(baked.simplified(0.01).keyframes.size < baked.keyframes.size)
        val (lo, hi) = prop.valueRange()
        assertEquals(0.0, lo, 0.01)
        assertEquals(1.0, hi, 0.01)
        assertTrue(AnimatedFloat.constant(3.0).isConstant())
    }

    @Test fun animatedVecColorTransform() {
        val move = AnimatedVec2.move(0, Vec2(0.0, 0.0), 30, Vec2(100.0, 50.0), Easing.Linear)
        assertEquals(Vec2(50.0, 25.0), move.evaluate(15.0))
        val color = AnimatedColor(listOf(0 to ArgbColor.BLACK, 30 to ArgbColor.WHITE), Easing.Linear)
        assertTrue(color.evaluate(15.0).red in 126..129)
        val slide = AnimatedTransform.slideIn(0, 20, Vec2(100.0, 100.0), Vec2(0.0, 80.0))
        assertEquals(180.0, slide.evaluate(0.0).map(Vec2.ZERO).y, 1e-9)
        assertEquals(100.0, slide.evaluate(20.0).map(Vec2.ZERO).y, 1e-9)
        val pop = AnimatedTransform.popIn(0, 15, Vec2(50.0, 50.0))
        assertTrue(pop.evaluate(15.0).scaleX() > 0.99)
        val ken = AnimatedTransform.kenBurns(0, 90, Vec2(0.0, 0.0), 1.0, 1.2)
        assertEquals(1.1, ken.evaluate(45.0).scaleX(), 0.01)
        val rotation =
            evaluateRotation(
                listOf(Keyframe(0, 3.0, Easing.Linear), Keyframe(10, -3.0)),
                5.0,
            )
        assertTrue(kotlin.math.abs(rotation) > 3.0) // shortest arc through PI
    }

    @Test fun complexityBudget() {
        val scene = ScenePresets.titleCard("T", "B", "N")
        val report = ComplexityAnalyzer.analyze(scene)
        assertTrue(report.withinBudget(), report.summary() + report.violations)
        assertTrue(report.score > 0.0)
        assertTrue(report.grade in listOf("A", "B", "C", "D"))
        val bloated =
            Scene.reel("b", "B").copy(
                layers =
                    (1..80).map {
                        Layers.particles("p$it", "P$it", 1080.0, 1920.0, count = 500)
                    },
            )
        val bloatedReport = ComplexityAnalyzer.analyze(bloated)
        assertFalse(bloatedReport.withinBudget())
        assertEquals("F", bloatedReport.grade)
        assertTrue(bloatedReport.suggestions.isNotEmpty())
        assertTrue(ComplexityAnalyzer.estimateFrameCost(scene, 0) > 0.0)
        assertTrue(ComplexityAnalyzer.heaviestLayers(scene).isNotEmpty())
        assertTrue(
            ComplexityAnalyzer.kindWeight(LayerKind.Video) >
                ComplexityAnalyzer.kindWeight(LayerKind.Solid),
        )
        assertTrue(
            ComplexityBudget.thumbnail().maxLayers <
                ComplexityBudget.hero().maxLayers,
        )
    }

    @Test fun deepNestingViolation() {
        var layer: Layer = Layers.text("leaf", "Leaf", "x", 0.0, 0.0)
        repeat(8) { i -> layer = Layers.group("g$i", "G$i", listOf(layer)) }
        val scene = Scene.reel("s", "S").copy(layers = listOf(layer))
        val report = ComplexityAnalyzer.analyze(scene)
        assertTrue(report.violations.any { it.contains("depth") }, report.violations.toString())
    }
}
