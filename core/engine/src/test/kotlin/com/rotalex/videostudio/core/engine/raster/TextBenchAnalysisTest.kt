package com.rotalex.videostudio.core.engine.raster
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TextBenchAnalysisTest {
    private val style = TextStyle(fontSize = 28.0)

    @Test fun fontMetrics() {
        assertTrue(BitmapFont.measureLine("HELLO", style) > BitmapFont.measureLine("HI", style))
        assertEquals(0.0, BitmapFont.measureLine("", style), 1e-9)
        assertTrue(BitmapFont.hasGlyph('A'))
        assertTrue(BitmapFont.hasGlyph('á'))
        assertEquals(BitmapFont.Accent.Acute, BitmapFont.accentOf('á'))
        assertTrue(BitmapFont.glyphRects("A", Vec2(0.0, 28.0), style).isNotEmpty())
        assertTrue(BitmapFont.supportedChars().size > 50)
        val bold = BitmapFont.glyphRects("I", Vec2(0.0, 28.0), style.copy(weight = FontWeight.Black))
        val regular = BitmapFont.glyphRects("I", Vec2(0.0, 28.0), style)
        assertTrue(bold.maxOf { it.width } >= regular.maxOf { it.width })
    }

    @Test fun wrapping() {
        val layout = TextLayout.layout("one two three four five six", style, maxWidth = 120.0)
        assertTrue(layout.lines.size > 1)
        assertTrue(layout.lines.all { it.width <= 120.0 + 1.0 })
        val truncated = TextLayout.layout("one two three four five six", style, 120.0, maxLines = 1)
        assertEquals(1, truncated.lines.size)
        assertTrue(truncated.truncated)
        assertTrue(truncated.lines[0].text.endsWith("…"))
        val longWord = TextLayout.wrapLine("supercalifragilistic", style, 60.0)
        assertTrue(longWord.size > 1)
        assertTrue(TextLayout.fitsOneLine("HI", style, 500.0))
        assertFalse(TextLayout.fitsOneLine("HELLO WORLD", style, 50.0))
        val fitted = TextLayout.fitFontSize("HELLO WORLD", style, 120.0)
        assertTrue(fitted < 28.0)
        assertTrue(TextLayout.fitsOneLine("HELLO WORLD", style.copy(fontSize = fitted), 120.0))
    }

    @Test fun alignment() {
        assertEquals(0.0, TextLayout.alignOffset(TextAlign.Left, 50.0, 100.0), 1e-9)
        assertEquals(25.0, TextLayout.alignOffset(TextAlign.Center, 50.0, 100.0), 1e-9)
        assertEquals(50.0, TextLayout.alignOffset(TextAlign.Right, 50.0, 100.0), 1e-9)
        assertEquals(2, TextLayout.lineCount("a\nb", style))
    }

    @Test fun benchStats() {
        val values = listOf(1.0, 2.0, 3.0, 4.0, 100.0)
        assertEquals(3.0, BenchStats.median(values), 1e-9)
        assertEquals(22.0, BenchStats.mean(values), 1e-9)
        assertEquals(100.0, BenchStats.percentile(values, 95.0), 1e-9)
        assertTrue(BenchStats.stdDev(values) > 30.0)
        assertEquals(0.0, BenchStats.stdDev(listOf(5.0)), 1e-9)
    }

    @Test fun benchRunAndGate() {
        val rasterizer = SoftwareRasterizer(1)
        val scenes = RasterBench.standardScenes(54, 96)
        assertEquals(5, scenes.size)
        var tick = 0L
        val results =
            RasterBench.run(
                rasterizer,
                scenes.take(2),
                warmup = 1,
                iterations = 3,
                clock = {
                    tick += 1_000_000L
                    tick
                },
            )
        assertEquals(2, results.size)
        assertEquals(1.0, results[0].medianMs, 1e-9)
        val verdict =
            RasterBench.evaluateGate(
                rasterizer,
                results,
                GateThresholds(maxMedianMsPerScene = 10.0, minPixelsPerSecond = 1000.0),
            )
        assertTrue(verdict.passed, verdict.summary())
        val strict =
            RasterBench.evaluateGate(
                rasterizer,
                results,
                GateThresholds(maxMedianMsPerScene = 0.001, minPixelsPerSecond = 1e12),
            )
        assertFalse(strict.passed)
        assertTrue(strict.reasons.isNotEmpty())
        assertTrue(RasterBench.reportMarkdown(results, verdict).contains("cards"))
        assertTrue(RasterBench.reportJson(results, verdict).contains("\"passed\":true"))
        val comparisons = RasterBench.compare(results, results)
        assertTrue(comparisons.all { it.checksumMatch })
        assertEquals(1.0, comparisons[0].speedup, 1e-9)
    }

    @Test fun costEstimate() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                fillRect(Rect(0.0, 0.0, 100.0, 100.0), ArgbColor.RED)
            }
        val cost = DisplayListCost.estimate(list, 100, 100)
        assertTrue(cost.totalUnits >= 20000.0)
        assertEquals("fill", cost.dominant())
        assertTrue(DisplayListCost.overdraw(list, 100, 100) >= 2.0)
        val backdrop =
            DisplayList(
                listOf(
                    DrawOp.ApplyBackdropEffect(BackdropEffectKind.Blur, 8.0, Rect(0.0, 0.0, 50.0, 50.0)),
                ),
            )
        assertTrue(DisplayListCost.estimate(backdrop, 100, 100).backdropUnits > 0.0)
    }

    @Test fun tiling() {
        val tiles = Tiling.tiles(100, 100, 30)
        assertEquals(16, tiles.size)
        val list =
            DisplayList.build {
                fillRect(Rect(0.0, 0.0, 10.0, 10.0), ArgbColor.RED)
                fillRect(Rect(90.0, 90.0, 100.0, 100.0), ArgbColor.BLUE)
            }
        val partitioned = Tiling.partition(list, 100, 100, 50)
        assertEquals(4, partitioned.size)
        val counts = partitioned.values.map { it.size }.sorted()
        assertEquals(listOf(0, 0, 1, 1), counts)
        assertEquals(1, Tiling.tilesForRects(listOf(Rect(0.0, 0.0, 10.0, 10.0)), 100, 100, 50).size)
    }

    @Test fun dirtyRegions() {
        val a = DisplayList.build { fillRect(Rect(0.0, 0.0, 10.0, 10.0), ArgbColor.RED) }
        val b = DisplayList.build { fillRect(Rect(20.0, 0.0, 30.0, 10.0), ArgbColor.RED) }
        val dirty = DirtyRegions.diff(a, b)!!
        assertTrue(dirty.isNotEmpty())
        assertTrue(DirtyRegions.dirtyFraction(dirty, 100, 100) < 0.1)
        assertTrue(DirtyRegions.partialRedrawWorthwhile(dirty, 100, 100))
        assertTrue(DirtyRegions.diff(a, a)!!.isEmpty())
        val backdrop =
            DisplayList(
                listOf(
                    DrawOp.ApplyBackdropEffect(BackdropEffectKind.Blur, 4.0),
                ),
            )
        assertNull(DirtyRegions.diff(a, backdrop))
        val merged =
            DirtyRegions.mergeRects(
                listOf(
                    Rect(0.0, 0.0, 10.0, 10.0),
                    Rect(5.0, 5.0, 15.0, 15.0),
                    Rect(50.0, 50.0, 60.0, 60.0),
                ),
            )
        assertEquals(2, merged.size)
        val snapped = DirtyRegions.snapToGrid(listOf(Rect(3.0, 3.0, 17.0, 17.0)), 16)
        assertEquals(Rect(0.0, 0.0, 32.0, 32.0), snapped[0])
    }
}
