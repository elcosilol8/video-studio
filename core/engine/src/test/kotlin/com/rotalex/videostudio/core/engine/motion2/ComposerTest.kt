package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComposerTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    private fun solidClip(
        id: String,
        color: Rgba,
        duration: Double,
    ): SceneClip =
        SceneClip(id, duration) { t ->
            val b = FrameBuilder()
            b.rect(box, Paint(color))
            b.circle(Vec2(135.0, 240.0), 30.0 + t * 10.0, Paint(Rgba.WHITE))
            b.build(t, id)
        }

    @Test
    fun timelineChainsWithOverlap() {
        val timeline =
            MotionTimeline(
                clips =
                    listOf(
                        solidClip("a", Rgba.fromHex("#F72585"), 2.0),
                        solidClip("b", Rgba.fromHex("#4CC9F0"), 2.0),
                        solidClip("c", Rgba.fromHex("#FFC300"), 1.5),
                    ),
                transitions =
                    listOf(
                        ClipTransition(TransitionKind.WIPE_RIGHT, 0.5),
                        ClipTransition(TransitionKind.IRIS_CIRCLE, 0.4),
                    ),
                box = box,
            )
        assertEquals(2.0 + 2.0 + 1.5 - 0.9, timeline.totalDuration, 1e-9)
        assertEquals(listOf(0.0, 1.5, 3.1), timeline.clipStarts)
        assertEquals(0, timeline.clipIndexAt(0.4))
        assertEquals(1, timeline.clipIndexAt(1.7))
        assertEquals(2, timeline.clipIndexAt(4.0))
        // Mid-transition frame contains both scenes + clip.
        val mid = timeline.frameAt(1.75)
        assertTrue(mid.commands.any { it is DrawCommand.Clip })
        assertTrue(mid.commands.size > 4)
        assertTrue(timeline.frameAt(0.2).commands.isNotEmpty())
        assertTrue(timeline.frameAt(4.5).commands.isNotEmpty())
        // Deterministic seek, any order.
        val hashes = timeline.sampleHashes(10.0)
        assertEquals(hashes, timeline.sampleHashes(10.0))
        assertTrue(hashes.distinct().size > hashes.size / 2)
    }

    @Test
    fun layersAndContactSheet() {
        val composed =
            composeLayers(
                listOf(
                    FrameLayer({ t -> solidClip("bg", Rgba.fromHex("#0A1128"), 3.0).frameAt(t) }),
                    FrameLayer(
                        { t -> solidClip("fg", Rgba.fromHex("#F72585"), 3.0).frameAt(t) },
                        alpha = 0.5,
                        offset = Vec2(10.0, -6.0),
                        scale = 0.8,
                    ),
                ),
                t = 1.0,
            )
        assertTrue(composed.commands.size >= 4)
        val sheet =
            contactSheet(
                frameAt = { t -> solidClip("x", Rgba.fromHex("#7209B7"), 3.0).frameAt(t) },
                durationSeconds = 3.0,
                box = Rect2(0.0, 0.0, 540.0, 480.0),
                cols = 4,
                rows = 3,
            )
        assertTrue(sheet.commands.size > 24)
        val faded = fadeCommands(composed.commands, 0.5)
        assertTrue(
            faded
                .filterIsInstance<DrawCommand.RectCmd>()
                .all { it.paint.color.a <= 0.51 },
        )
    }

    @Test
    fun svgExportCoversCommands() {
        val b = FrameBuilder()
        b.rect(box.inset(10.0, 10.0), Paint(Rgba.fromHex("#F72585")), cornerRadius = 8.0)
        b.circle(box.center, 44.0, Paint(Rgba.fromHex("#4CC9F0")))
        b.line(Vec2(20.0, 20.0), Vec2(250.0, 460.0), Paint(Rgba.WHITE, 3.0, false))
        b.text("Hola <mundo> & más", Vec2(40.0, 120.0), 28.0, Paint(Rgba.WHITE), bold = true)
        b.clip(box.inset(30.0, 90.0).corners())
        b.polygon(box.inset(40.0, 120.0).corners(), Paint(Rgba.fromHex("#FFC300")))
        b.restore()
        val svg = SvgExporter.export(b.build(1.0, "demo"), box)
        assertTrue(svg.startsWith("<svg"))
        assertTrue(svg.contains("<circle"))
        assertTrue(svg.contains("<clipPath"))
        assertTrue(svg.contains("&lt;mundo&gt;"))
        assertTrue(svg.contains("&amp;"))
        assertTrue(svg.trimEnd().endsWith("</svg>"))
    }

    @Test
    fun qaChecks() {
        val good: (Double) -> MotionFrame = { t ->
            solidClip("ok", Rgba.fromHex("#0A1128"), 3.0).frameAt(t)
        }
        assertTrue(MotionQa.boundsIssues(good(1.0), box).isEmpty())
        val escaping =
            MotionFrame(
                0.0,
                listOf(
                    DrawCommand.Circle(Vec2(-200.0, 240.0), 60.0, Paint(Rgba.WHITE)),
                ),
            )
        assertTrue(MotionQa.boundsIssues(escaping, box).isNotEmpty())
        assertTrue(MotionQa.meanLuminance(good(1.0)) < 0.2)
        val strobe: (Double) -> MotionFrame = { t ->
            val color = if ((t * 10.0).toInt() % 2 == 0) Rgba.WHITE else Rgba.BLACK
            MotionFrame(t, listOf(DrawCommand.RectCmd(box, 0.0, Paint(color))))
        }
        assertTrue(MotionQa.flashIssues(strobe, 2.0).isNotEmpty())
        assertTrue(MotionQa.flashIssues(good, 2.0).isEmpty())
        val frozen: (Double) -> MotionFrame = { t ->
            MotionFrame(t, listOf(DrawCommand.RectCmd(box, 0.0, Paint(Rgba.BLACK))))
        }
        assertTrue(MotionQa.frozenIssues(frozen, 3.0).isNotEmpty())
        assertTrue(MotionQa.frozenIssues(good, 3.0).isEmpty())
        val lowContrast =
            MotionFrame(
                0.0,
                listOf(
                    DrawCommand.Text(
                        "texto",
                        Vec2(20.0, 40.0),
                        20.0,
                        0.0,
                        1.0,
                        1.0,
                        monospace = false,
                        bold = false,
                        paint = Paint(Rgba.fromHex("#1B2748")),
                    ),
                ),
            )
        assertTrue(
            MotionQa.contrastIssues(lowContrast, Rgba.fromHex("#0A1128")).isNotEmpty(),
        )
        assertTrue(MotionQa.audit(good, 2.0, box).isEmpty())
    }
}

class DeepeningPresetsTest {
    @Test
    fun deepeningPresetsValidateAndRender() {
        assertTrue(DeepeningPresets.validate().isEmpty())
        assertTrue(DeepeningPresets.ALL.size >= 20)
        for (preset in DeepeningPresets.ALL) {
            val frame = preset.frameAt(preset.defaultDurationSeconds * 0.55)
            assertTrue(frame.commands.isNotEmpty(), preset.id)
            assertEquals(
                frame.contentHash(),
                preset.frameAt(preset.defaultDurationSeconds * 0.55).contentHash(),
                preset.id,
            )
        }
    }
}
