package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class IconsEffectsTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    @Test
    fun everyIconFlattensToDrawablePaths() {
        assertTrue(IconSet.ALL.size >= 30)
        assertEquals(
            IconSet.ALL.size,
            IconSet.ALL
                .map { it.name }
                .distinct()
                .size,
        )
        for (icon in IconSet.ALL) {
            val subpaths = flattenPath(icon.segments)
            assertTrue(subpaths.isNotEmpty(), icon.name)
            val totalLength = subpaths.sumOf { PathMath.length(it) }
            assertTrue(totalLength > 8.0, "${icon.name} length $totalLength")
            // Icon geometry stays inside (or near) the 24x24 grid.
            for (sub in subpaths) {
                for (p in sub) {
                    assertTrue(p.x in -2.0..26.0 && p.y in -2.0..26.0, "${icon.name} $p")
                }
            }
        }
        assertEquals(IconSet.ROCKET, IconSet.byName("rocket"))
        assertEquals(null, IconSet.byName("no-existe"))
    }

    @Test
    fun animatedIconRevealsProgressively() {
        val icon = AnimatedIcon(IconSet.HEART, box.center, size = 140.0)
        assertTrue(icon.commandsAt(-0.1).isEmpty())
        val partial = icon.commandsAt(0.25)
        val full = icon.commandsAt(2.0)
        assertTrue(partial.isNotEmpty())

        fun totalLength(commands: List<DrawCommand>): Double =
            commands
                .filterIsInstance<DrawCommand.Polyline>()
                .sumOf { PathMath.length(it.points) }
        assertTrue(totalLength(full) > totalLength(partial))
        val grid = iconGridFrame(IconSet.ALL.take(9), box.inset(20.0, 90.0), 3, t = 3.0)
        assertTrue(grid.commands.size > 9)
    }

    @Test
    fun pathBuilderAndFlatten() {
        val segs =
            PathBuilder()
                .move(0.0, 0.0)
                .line(10.0, 0.0)
                .quad(15.0, 5.0, 10.0, 10.0)
                .close()
                .move(20.0, 20.0)
                .circle(24.0, 24.0, 4.0)
                .build()
        val subpaths = flattenPath(segs)
        assertEquals(2, subpaths.size)
        assertTrue(subpaths[0].size > 4)
    }

    @Test
    fun strokeStylesProduceLayeredCommands() {
        val line = listOf(Vec2(10.0, 100.0), Vec2(130.0, 80.0), Vec2(250.0, 110.0))
        for (style in StrokeStyle.entries) {
            val commands = styledStroke(line, Rgba.WHITE, style, seed = 3L)
            assertTrue(commands.isNotEmpty(), style.name)
        }
        // Neon has glow passes; line-art is a single clean pass.
        assertEquals(3, styledStroke(line, Rgba.WHITE, StrokeStyle.NEON).size)
        assertEquals(1, styledStroke(line, Rgba.WHITE, StrokeStyle.LINE_ART).size)
        // Boil: different frames jitter differently, same frame is stable.
        val a = styledStroke(line, Rgba.WHITE, StrokeStyle.PENCIL, boilFrame = 1)
        val b = styledStroke(line, Rgba.WHITE, StrokeStyle.PENCIL, boilFrame = 1)
        val c = styledStroke(line, Rgba.WHITE, StrokeStyle.PENCIL, boilFrame = 2)
        assertEquals(a, b)
        assertTrue(a != c)
    }

    @Test
    fun halftoneAndHatchStayInsidePolygon() {
        val square = Rect2(60.0, 160.0, 150.0, 150.0).corners()
        val dots = halftoneFill(square, Rgba.WHITE, spacing = 14.0)
        assertTrue(dots.isNotEmpty())
        for (dot in dots.filterIsInstance<DrawCommand.Circle>()) {
            assertTrue(PathMath.pointInPolygon(dot.center, square))
        }
        val hatch = hatchFill(square, Rgba.WHITE, spacing = 16.0, cross = true)
        assertTrue(hatch.size > 8)
    }

    @Test
    fun comicAndChalkboardFrames() {
        assertTrue(comicPanelFrame(box.inset(18.0, 90.0), 1.0, "¡BOOM!").commands.size > 20)
        assertTrue(chalkboardFrame(box.inset(14.0, 80.0), "Idea", 1.5).commands.isNotEmpty())
    }

    @Test
    fun isometricProjectionAndScene() {
        val projector = IsoProjector(Vec2(135.0, 200.0))
        val origin = projector.project(IsoPoint(0.0, 0.0, 0.0))
        val xAxis = projector.project(IsoPoint(1.0, 0.0, 0.0))
        val yAxis = projector.project(IsoPoint(0.0, 1.0, 0.0))
        val zAxis = projector.project(IsoPoint(0.0, 0.0, 1.0))
        assertTrue(xAxis.x > origin.x && xAxis.y > origin.y)
        assertTrue(yAxis.x < origin.x && yAxis.y > origin.y)
        assertTrue(zAxis.y < origin.y)
        val faces = projector.cubeFaces(IsoPoint(0.0, 0.0, 0.0), 1.0, 2.0)
        assertEquals(3, faces.size)
        assertTrue(faces[0].second > faces[1].second) // top brightest
        val bars =
            IsoSceneEngine.bars(
                listOf(Datum("A", 30.0), Datum("B", 80.0), Datum("C", 55.0)),
                Vec2(50.0, 300.0),
            )
        assertTrue(bars.frameAt(3.0).commands.isNotEmpty())
        assertTrue(bars.frameAt(0.0).commands.size < bars.frameAt(3.0).commands.size)
        assertTrue(
            IsoSceneEngine
                .cityFrame(Vec2(135.0, 150.0), 4.0, gridSize = 4)
                .commands
                .isNotEmpty(),
        )
    }

    @Test
    fun presenterPosesAndGestures() {
        val presenter = PresenterEngine(box.center, height = 280.0)
        val idle = presenter.poseAt(0.4, Gesture.IDLE)
        val wave = presenter.poseAt(0.4, Gesture.WAVE)
        assertTrue(wave.handR.y < idle.handR.y, "wave hand raised")
        val point = presenter.poseAt(0.4, Gesture.POINT_UP)
        assertTrue(point.handR.y < point.shoulderR.y)
        // Limb lengths preserved by IK.
        val upperArm = idle.shoulderR.distanceTo(idle.elbowR)
        assertEquals(280.0 * 0.17, upperArm, 1.5)
        for (gesture in Gesture.entries) {
            assertTrue(
                presenter.frameAt(0.7, gesture, Expression.HAPPY).commands.isNotEmpty(),
                gesture.name,
            )
        }
        for (expression in Expression.entries) {
            assertTrue(
                presenter.frameAt(0.7, Gesture.IDLE, expression).commands.isNotEmpty(),
                expression.name,
            )
        }
        val sleepy = presenter.poseAt(0.4, expression = Expression.SLEEPY)
        assertTrue(sleepy.blink > 0.7)
    }

    @Test
    fun glitchBurstsAndApplication() {
        val engine = GlitchEngine(box, seed = 12L)
        // Intensity is deterministic and sometimes zero, sometimes high.
        val intensities = (0..90).map { engine.intensityAt(it * 0.05) }
        assertTrue(intensities.any { it == 0.0 })
        assertTrue(intensities.any { it > 0.3 })
        assertEquals(intensities, (0..90).map { engine.intensityAt(it * 0.05) })
        val scene =
            listOf(
                DrawCommand.Circle(box.center, 40.0, Paint(Rgba.WHITE)),
            )
        assertEquals(scene, engine.apply(scene, 0.0, intensity = 0.0))
        val glitched = engine.apply(scene, 0.7, intensity = 0.9)
        assertTrue(glitched.size > scene.size * 4)
        val slices = engine.slicesAt(0.7, 0.9)
        assertEquals(18, slices.size)
    }

    @Test
    fun scanlinesVignetteGrain() {
        val lines = scanlines(box, 1.0, spacing = 6.0)
        assertTrue(lines.size >= 80)
        assertTrue(vignette(box, 0.4).isNotEmpty())
        val grainA = filmGrain(box, 1.0, density = 100)
        val grainB = filmGrain(box, 1.0, density = 100)
        assertEquals(grainA, grainB)
        assertTrue(filmGrain(box, 1.2, density = 100) != grainA)
    }

    @Test
    fun spotlightMagnifierReflection() {
        val scene =
            BarChartEngine(
                listOf(Datum("A", 40.0), Datum("B", 90.0)),
                box.inset(44.0, 130.0),
            ).frameAt(5.0).commands
        val spotlight = SpotlightEngine(box, radius = 80.0)
        val center =
            spotlight.centerAt(
                listOf(Vec2(60.0, 150.0), Vec2(210.0, 330.0)),
                t = 0.0,
            )
        assertEquals(Vec2(60.0, 150.0).x, center.x, 0.01)
        assertTrue(spotlight.apply(scene, box.center, 0.0).size > scene.size)
        val magnifier = MagnifierEngine()
        val magnified = magnifier.apply(scene, box.center)
        assertTrue(magnified.size > scene.size)
        val scan = magnifier.scanCenter(box, 1.0)
        assertTrue(box.contains(scan))
        val reflection = reflectionCommands(scene, baselineY = 400.0, t = 0.5)
        assertTrue(reflection.isNotEmpty())
        // Reflected geometry sits below the baseline (except clip rects).
        val circles = reflection.filterIsInstance<DrawCommand.Circle>()
        assertTrue(circles.all { it.center.y >= 380.0 })
    }

    @Test
    fun shimmerAndSkeleton() {
        val stops = shimmerStops(0.5, Rgba.BLACK, Rgba.WHITE)
        assertEquals(3, stops.positions.size)
        assertTrue(stops.positions.zipWithNext().all { (a, b) -> b >= a })
        val skeleton = SkeletonEngine(box.inset(20.0, 80.0))
        assertEquals(7, skeleton.cardBlocks().size)
        assertTrue(skeleton.frameAt(0.7).commands.isNotEmpty())
        assertTrue(skeleton.frameAt(0.7, revealContent = 1.0).commands.isEmpty())
        val progress = shimmerProgressFrame(box.inset(24.0, 200.0), 0.64, 1.0)
        assertTrue(progress.commands.isNotEmpty())
    }

    @Test
    fun splitFlapCountsAndWords() {
        val engine = SplitFlapEngine(box.center)
        val start = engine.statesAt(128, 2048, t = 0.0, duration = 2.0)
        assertEquals("0128", start.map { it.char }.joinToString(""))
        val end = engine.statesAt(128, 2048, t = 5.0, duration = 2.0)
        assertEquals("2048", end.map { it.char }.joinToString(""))
        assertTrue(end.all { it.nextChar == null })
        val mid = engine.statesAt(128, 2048, t = 0.9, duration = 2.0)
        assertTrue(mid.any { it.nextChar != null })
        val wordEnd = engine.wordStatesAt("HOLA", "CHAU", t = 5.0)
        assertEquals("CHAU", wordEnd.map { it.char }.joinToString(""))
        assertTrue(engine.counterFrame(0, 999, 1.0).commands.isNotEmpty())
        assertTrue(engine.wordFrame("HOLA", "CHAU", 1.0).commands.isNotEmpty())
    }

    @Test
    fun odometerRolls() {
        val engine = OdometerEngine(box.center)
        val a = engine.frameAt(1234.0, digits = 5, t = 0.0)
        val b = engine.frameAt(1234.0, digits = 5, t = 0.0)
        assertEquals(a.contentHash(), b.contentHash())
        assertTrue(engine.frameAt(98.6, digits = 3, decimals = 1).commands.isNotEmpty())
        assertTrue(abs(1.0 - 1.0) < 1e-9)
    }
}
