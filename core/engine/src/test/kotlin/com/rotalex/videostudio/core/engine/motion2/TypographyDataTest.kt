package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TypographyDataTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    @Test
    fun wrapRespectsWidthAndSplitsLongWords() {
        val lines =
            TextLayout.wrap(
                "la constancia vence al talento cuando el talento no se esfuerza",
                maxWidth = 150.0,
                fontSize = 20.0,
            )
        assertTrue(lines.size >= 3)
        for (line in lines) {
            assertTrue(ApproxMetrics.measure(line, 20.0) <= 150.0 + 0.01, line)
        }
        val split = TextLayout.wrap("supercalifragilistico", 60.0, 20.0)
        assertTrue(split.size >= 2)
        assertEquals("supercalifragilistico", split.joinToString(""))
    }

    @Test
    fun fitFontSizeFitsBox() {
        val size =
            TextLayout.fitFontSize(
                "Hacé lo que importa",
                Rect2(0.0, 0.0, 220.0, 120.0),
                minSize = 10.0,
                maxSize = 80.0,
            )
        val lines = TextLayout.wrap("Hacé lo que importa", 220.0, size)
        assertTrue(lines.size * ApproxMetrics.lineHeight(size) <= 120.0 + 0.5)
        assertTrue(size > 18.0)
    }

    @Test
    fun distributeTimingsCoversDurationAndMarksKeywords() {
        val words =
            TextLayout.distributeTimings(
                "la constancia vence",
                3.0,
                keywords = setOf("constancia"),
            )
        assertEquals(3, words.size)
        assertEquals(0.0, words.first().startSeconds, 1e-9)
        assertEquals(3.0, words.last().endSeconds, 1e-9)
        assertTrue(words[1].keyword)
        assertFalse(words[0].keyword)
        assertTrue(words.zipWithNext().all { (a, b) -> b.startSeconds >= a.endSeconds - 1e-9 })
    }

    @Test
    fun keywordEngineSpringsInAtSpokenTime() {
        val words =
            TextLayout.distributeTimings(
                "la constancia vence",
                2.4,
                keywords = setOf("constancia"),
            )
        val engine = KeywordEngine(words, box.inset(16.0, 90.0))
        val keyword = words[1]
        assertEquals(null, engine.activeKeywordAt(keyword.startSeconds - 0.05))
        val during = engine.placementsAt(keyword.startSeconds + 0.45)
        val highlighted = during.first { it.highlighted }
        assertTrue(highlighted.alpha > 0.8)
        assertTrue(highlighted.scale > 0.9, "spring settled ${highlighted.scale}")
        assertTrue(engine.frameAt(keyword.startSeconds + 0.45).commands.isNotEmpty())
    }

    @Test
    fun maskRevealProgressesPerLine() {
        val engine =
            MaskRevealEngine(
                listOf("HACÉ", "LO QUE", "IMPORTA"),
                box.inset(16.0, 130.0),
                fontSize = 50.0,
                fillWordIndex = 1,
            )
        val start = engine.lineStatesAt(0.0)
        assertTrue(start.all { it.progress == 0.0 })
        val end = engine.lineStatesAt(1.0)
        assertTrue(end.all { it.progress == 1.0 })
        assertEquals(1.0, end[1].fillFraction, 1e-9)
        val mid = engine.lineStatesAt(0.35)
        assertTrue(mid[0].progress >= mid[2].progress)
        assertTrue(engine.frameAt(0.5, 0.6).commands.isNotEmpty())
    }

    @Test
    fun splitScrambleLocksToFinalText() {
        val engine =
            SplitTextEngine(
                "HAZLO",
                Vec2(20.0, 240.0),
                40.0,
                scramble = true,
                seed = 4L,
            )
        val settled = engine.glyphsAt(3.0)
        assertEquals("HAZLO", settled.map { it.char }.joinToString(""))
        assertTrue(settled.all { it.alpha == 1.0 })
        val early = engine.glyphsAt(0.02)
        assertTrue(early.any { it.alpha < 1.0 })
        val exit = engine.exitGlyphsAt(10.0, exitStart = 5.0)
        assertTrue(exit.all { it.alpha == 0.0 })
        assertEquals(engine.frameAt(1.0).contentHash(), engine.frameAt(1.0).contentHash())
    }

    @Test
    fun textOnPathPlacesGlyphsAlongCircle() {
        val engine =
            TextOnPathEngine.circle(
                "HAZLO AHORA",
                box.center,
                90.0,
                24.0,
            )
        val glyphs = engine.glyphsAt(offset = 0.0, reveal = 1.0)
        assertEquals(10, glyphs.size) // space skipped
        for (glyph in glyphs) {
            val dist = glyph.origin.distanceTo(box.center)
            assertTrue(dist in 55.0..125.0, "glyph radius $dist")
        }
        val partial = engine.glyphsAt(reveal = 0.3)
        assertTrue(partial.size < glyphs.size)
        assertTrue(engine.pathLength > 500.0)
    }

    @Test
    fun typewriterTypesAndFinishes() {
        val engine =
            TypewriterEngine(
                listOf("fun main() {", "  println(1)", "}"),
                Vec2(16.0, 120.0),
            )
        val start = engine.stateAt(0.0)
        assertFalse(start.done)
        val end = engine.stateAt(engine.totalDuration + 1.0)
        assertTrue(end.done)
        assertEquals("fun main() {", end.visibleLines[0])
        assertTrue(engine.charTime(0, 5) > engine.charTime(0, 1))
        assertTrue(engine.frameAt(0.4).commands.isNotEmpty())
        assertEquals(Rgba.fromHex("#FF7B72"), engine.tokenColor("fun"))
    }

    @Test
    fun karaokeFillFollowsTimings() {
        val words = TextLayout.distributeTimings("un paso cada día", 2.0)
        val engine = KaraokeEngine(words, box.inset(18.0, 160.0))
        val before = engine.statesAt(-0.1)
        assertTrue(before.all { it.fill == 0.0 })
        val after = engine.statesAt(3.0)
        assertTrue(after.all { it.fill == 1.0 })
        val midWord = words[1]
        val mid = engine.statesAt((midWord.startSeconds + midWord.endSeconds) / 2.0)
        assertTrue(mid[1].fill in 0.3..0.7)
        assertTrue(mid[1].active)
    }

    @Test
    fun counterFormatting() {
        assertEquals("1,234", CounterEngine.groupThousands(1234))
        assertEquals("-12,345,678", CounterEngine.groupThousands(-12345678))
        val counter = CounterEngine(0.0, 100.0, durationSeconds = 1.0, suffix = "%")
        assertEquals("0%", counter.textAt(0.0))
        assertEquals("100%", counter.textAt(2.0))
        val decimal = CounterEngine(0.0, 2.5, 1.0, decimals = 1)
        assertEquals("2.5", decimal.textAt(2.0))
    }

    @Test
    fun headlineAccentsAndSettles() {
        val engine =
            HeadlineEngine(
                "Menos excusas más acción",
                box.inset(16.0, 130.0),
                accentWords = setOf("acción"),
            )
        val settled = engine.placementsAt(4.0)
        assertEquals(4, settled.size)
        assertTrue(settled.all { it.alpha == 1.0 })
        assertTrue(settled.last().highlighted)
        assertTrue(engine.placementsAt(0.0).first().alpha < 1.0)
    }

    @Test
    fun rotatingWordAndMarquee() {
        val rotating = RotatingWordEngine(listOf("uno", "dos", "tres"), box.center, 40.0)
        assertEquals("uno", rotating.stateAt(0.2).current)
        assertEquals("dos", rotating.stateAt(rotating.cycleSeconds + 0.2).current)
        assertTrue(rotating.frameAt(rotating.cycleSeconds - 0.1).commands.isNotEmpty())
        val marquee = MarqueeEngine("HAZLO ", Rect2(0.0, 200.0, 270.0, 60.0), 34.0)
        val offsets = marquee.offsetsAt(1.3)
        assertTrue(offsets.size >= 2)
        assertTrue(offsets.zipWithNext().all { (a, b) -> abs((b - a) - marquee.unitWidth) < 0.01 })
        // Seamless: shifting by one unit period returns same offsets.
        val period = marquee.unitWidth / 60.0
        val shifted = marquee.offsetsAt(1.3 + period)
        assertEquals(offsets.size, shifted.size)
        offsets.forEachIndexed { i, v -> assertEquals(v, shifted[i], 1e-9) }
    }

    @Test
    fun scalesInvert() {
        val linear = LinearScale(0.0, 100.0, 0.0, 270.0)
        assertEquals(135.0, linear.map(50.0), 1e-9)
        assertEquals(50.0, linear.invert(135.0), 1e-9)
        val log = LogScale(1.0, 1000.0, 0.0, 300.0)
        assertEquals(100.0, log.map(10.0), 0.01)
        assertEquals(10.0, log.invert(100.0), 0.01)
        assertEquals(listOf(1.0, 10.0, 100.0, 1000.0), log.decadeTicks())
        val band = BandScale(listOf("a", "b", "c"), 0.0, 300.0)
        assertTrue(band.bandwidth > 0.0)
        assertTrue(band.center(0) < band.center(1))
        assertTrue(band.start(2) + band.bandwidth <= 300.0)
    }

    @Test
    fun monotoneCubicDoesNotOvershoot() {
        val curve =
            MonotoneCubic(
                listOf(0.0, 1.0, 2.0, 3.0, 4.0),
                listOf(0.0, 10.0, 10.0, 10.0, 40.0),
            )
        for (i in 0..200) {
            val v = curve.valueAt(i / 50.0)
            assertTrue(v in -0.01..40.01, "overshoot $v")
        }
        assertEquals(10.0, curve.valueAt(2.0), 1e-9)
        val samples = curve.sample(41)
        assertTrue(samples.zipWithNext().all { (a, b) -> b.second >= a.second - 1e-9 })
    }

    @Test
    fun barChartGrowsProportionally() {
        val data = listOf(Datum("A", 50.0), Datum("B", 100.0))
        val engine = BarChartEngine(data, Rect2(40.0, 100.0, 190.0, 240.0))
        val start = engine.barsAt(0.0)
        assertTrue(start.all { it.rect.height < 1.0 })
        val end = engine.barsAt(5.0)
        assertEquals(2.0, end[1].rect.height / end[0].rect.height, 0.02)
        assertEquals(100.0, end[1].displayedValue, 0.01)
        assertTrue(engine.frameAt(5.0).commands.isNotEmpty())
    }

    @Test
    fun donutFractionsAndSlices() {
        val engine =
            DonutEngine(
                listOf(Datum("A", 50.0), Datum("B", 30.0), Datum("C", 20.0)),
                box.center,
                90.0,
            )
        val slices = engine.slicesAt(5.0)
        assertEquals(1.0, slices.sumOf { it.fraction }, 1e-9)
        assertTrue(slices.all { it.sweepAngle > 0.0 })
        assertTrue(engine.slicePolygon(slices[0]).size > 10)
        assertTrue(engine.slicesAt(0.0).all { it.sweepAngle == 0.0 })
    }

    @Test
    fun radarAndGauge() {
        val radar =
            RadarEngine(
                listOf("A", "B", "C", "D"),
                listOf("Hoy" to listOf(1.0, 0.5, 0.8, 0.3)),
                box.center,
                100.0,
            )
        val polygon = radar.seriesPolygon(0, 5.0)
        assertEquals(4, polygon.size)
        assertEquals(100.0, polygon[0].distanceTo(box.center), 1.0)
        val gauge = GaugeEngine(0.0, 100.0, box.center, 100.0)
        assertTrue(gauge.angleFor(100.0) > gauge.angleFor(0.0))
        // Spring needle overshoots target before settling.
        val values = (0..80).map { gauge.needleValueAt(it * 0.03, 80.0) }
        assertTrue(values.max() > 80.0, "needle overshoot ${values.max()}")
        assertEquals(80.0, gauge.needleValueAt(5.0, 80.0), 0.5)
    }

    @Test
    fun drawOnPresets() {
        val check = DrawOn.check(box.center, 90.0, 1.0, Rgba.WHITE)
        assertTrue(check.isNotEmpty())
        assertTrue(DrawOn.check(box.center, 90.0, 0.0, Rgba.WHITE).isEmpty())
        val route =
            DrawOn.route(
                listOf(Vec2(30.0, 400.0), Vec2(120.0, 300.0), Vec2(220.0, 180.0)),
                phase = 0.7,
                color = Rgba.fromHex("#FFC300"),
            )
        assertTrue(route.size > 3)
        val arrow = DrawOn.arrow(Vec2(30.0, 400.0), Vec2(220.0, 160.0), 1.0, Rgba.WHITE, curve = 40.0)
        assertTrue(arrow.size >= 3)
    }

    @Test
    fun raceInterpolatesAndReorders() {
        val engine =
            RaceEngine(
                listOf(
                    mapOf("Ana" to 10.0, "Beto" to 90.0),
                    mapOf("Ana" to 110.0, "Beto" to 95.0),
                ),
                Rect2(70.0, 120.0, 160.0, 160.0),
                secondsPerSnapshot = 2.0,
            )
        assertEquals(10.0, engine.valuesAt(0.0).getValue("Ana"), 1e-9)
        assertEquals(110.0, engine.valuesAt(2.0).getValue("Ana"), 1e-9)
        val mid = engine.valuesAt(1.0).getValue("Ana")
        assertTrue(mid in 40.0..80.0)
        val endRows = engine.rowsAt(2.0)
        assertEquals("Ana", endRows.first().name)
        assertTrue(engine.frameAt(1.0).commands.isNotEmpty())
    }

    @Test
    fun waterfallHeatmapFunnelSlope() {
        val waterfall =
            WaterfallEngine(
                listOf(Datum("Inicio", 100.0), Datum("Ventas", 40.0), Datum("Costos", -25.0)),
                box.inset(30.0, 140.0),
            )
        val bars = waterfall.barsAt(5.0)
        assertEquals(115.0, bars.last().cumulative, 1e-9)
        assertFalse(bars[2].positive)
        val heatmap =
            HeatmapEngine(
                List(4) { r -> List(4) { c -> (r * 4 + c).toDouble() } },
                box.inset(30.0, 140.0),
            )
        assertTrue(heatmap.frameAt(5.0).commands.size >= 16)
        assertTrue(heatmap.frameAt(0.0).commands.isEmpty())
        val funnel =
            FunnelEngine(
                listOf(Datum("Vistas", 1000.0), Datum("Ventas", 100.0)),
                box.inset(30.0, 140.0),
            )
        assertTrue(funnel.frameAt(5.0).commands.isNotEmpty())
        val slope =
            SlopeEngine(
                listOf(Triple("Foco", 40.0, 82.0), Triple("Ruido", 70.0, 25.0)),
                box.inset(60.0, 140.0),
            )
        assertTrue(slope.frameAt(5.0).commands.isNotEmpty())
    }

    @Test
    fun lineChartDrawsOn() {
        val engine =
            LineChartEngine(
                listOf(0.0 to 10.0, 1.0 to 40.0, 2.0 to 30.0, 3.0 to 90.0),
                box.inset(44.0, 140.0),
            )
        assertTrue(engine.visiblePointsAt(0.0).size <= 2)
        val full = engine.visiblePointsAt(5.0)
        assertTrue(full.size > 40)
        assertTrue(engine.headAt(5.0) != null)
        // Screen mapping: larger value is higher (smaller y).
        assertTrue(engine.toScreen(3.0, 90.0).y < engine.toScreen(0.0, 10.0).y)
    }
}
