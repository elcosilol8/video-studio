package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PanelsExportTest {
    @Test
    fun `panels are built per shot with captions`() {
        val shots = Fixtures.sampleShots()
        val panels = StoryboardPanels.panelsFromShots(shots.shots)
        assertEquals(shots.shots.size, panels.size)
        assertEquals("p0001", panels.first().id)
        assertEquals(shots.shots.first().id, panels.first().shotId)
        assertTrue(panels.first().caption.contains(shots.shots.first().id))
        assertTrue(panels.all { it.drawing.isNotEmpty() })
    }

    @Test
    fun `drawing is deterministic and scale aware`() {
        val wide = Fixtures.shot(size = ShotSize.EXTREME_WIDE)
        val close = Fixtures.shot(size = ShotSize.CLOSE_UP)
        val a = StoryboardPanels.drawingFor(wide, AspectRatio.VERTICAL_9_16)
        val b = StoryboardPanels.drawingFor(wide, AspectRatio.VERTICAL_9_16)
        assertEquals(a, b)
        assertTrue(
            StoryboardPanels.figureHeightFor(ShotSize.CLOSE_UP) >
                StoryboardPanels.figureHeightFor(ShotSize.EXTREME_WIDE),
        )
        val closeDrawing =
            StoryboardPanels.drawingFor(
                close,
                AspectRatio.VERTICAL_9_16,
            )
        assertTrue(closeDrawing.any { it is DrawPrimitive.Circle })
    }

    @Test
    fun `movement and direction arrows appear`() {
        val shot =
            Fixtures.shot(
                movement = CameraMovement.PUSH_IN,
                direction = ScreenDirection.LEFT_TO_RIGHT,
            )
        val drawing =
            StoryboardPanels.drawingFor(
                shot,
                AspectRatio.VERTICAL_9_16,
            )
        val arrows = drawing.filterIsInstance<DrawPrimitive.Arrow>()
        assertEquals(2, arrows.size)
    }

    @Test
    fun `layout places panels without overlap`() {
        val shots = Fixtures.sampleShots()
        val panels = StoryboardPanels.panelsFromShots(shots.shots)
        val layout = StoryboardPanels.layout(panels)
        assertEquals(panels.size, layout.panelCount)
        assertTrue(layout.pageCount >= 1)
        val findings = StoryboardPanels.validateLayout(layout)
        assertTrue(
            findings.none { it.severity == Severity.ERROR },
            findings.toString(),
        )
        // Reading order preserved.
        assertEquals(
            panels.map { it.id },
            layout.allPlaced().map { it.panel.id },
        )
    }

    @Test
    fun `page break per scene starts new pages`() {
        val shots = Fixtures.sampleShots()
        val panels = StoryboardPanels.panelsFromShots(shots.shots)
        val layout =
            StoryboardPanels.layout(
                panels,
                pageBreakPerScene = true,
            )
        assertTrue(layout.pageCount >= 3)
        for (page in layout.pages) {
            val scenes = page.map { it.panel.sceneNumber }.distinct()
            assertEquals(1, scenes.size)
        }
    }

    @Test
    fun `page count and contact sheet columns`() {
        val spec = PageSpec(columns = 3)
        val perPage = spec.panelsPerPage(AspectRatio.VERTICAL_9_16)
        assertTrue(perPage >= 3)
        assertEquals(
            2,
            StoryboardPanels.pageCount(perPage + 1, spec, AspectRatio.VERTICAL_9_16),
        )
        assertEquals(0, StoryboardPanels.pageCount(0, spec, AspectRatio.SQUARE_1_1))
        val cols = StoryboardPanels.contactSheetColumns(12, AspectRatio.SQUARE_1_1)
        assertTrue(cols in 3..4)
    }

    @Test
    fun `panel svg is well formed and escaped`() {
        val panel =
            StoryboardPanels
                .panelsFromShots(
                    listOf(Fixtures.shot(subject = "ANA & LUIS")),
                ).first()
        val svg = StoryboardPanels.panelSvg(panel, 270)
        assertTrue(svg.startsWith("<svg"))
        assertTrue(svg.contains("width=\"270\""))
        assertTrue(svg.contains("height=\"480\""))
        assertTrue(svg.trimEnd().endsWith("</svg>"))
    }

    // ---- JSON ----

    @Test
    fun `json writer and reader round trip`() {
        val value =
            JsonValue.Obj(
                listOf(
                    "title" to JsonValue.Str("La \"cocina\" de Ana\nlínea 2"),
                    "count" to JsonValue.Num(3.0),
                    "ratio" to JsonValue.Num(0.125),
                    "tags" to
                        JsonValue.Arr(
                            listOf(JsonValue.Str("a"), JsonValue.Str("b")),
                        ),
                    "nested" to
                        JsonValue.Obj(
                            listOf("ok" to JsonValue.Bool(true)),
                        ),
                    "nothing" to JsonValue.Null,
                ),
            )
        val text = JsonWriter.write(value)
        val parsed = JsonReader.parse(text) as JsonValue.Obj
        assertEquals("La \"cocina\" de Ana\nlínea 2", parsed.string("title"))
        assertEquals(3.0, parsed.number("count")!!, 1e-9)
        assertEquals(2, parsed.array("tags").size)
    }

    @Test
    fun `json reader rejects malformed input`() {
        assertThrows(IllegalArgumentException::class.java) {
            JsonReader.parse("{not json}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            JsonReader.parse("[1, 2")
        }
        assertThrows(IllegalArgumentException::class.java) {
            JsonReader.parse("{\"a\":1} trailing")
        }
    }

    @Test
    fun `script json contains scenes and characters`() {
        val json = StoryboardExport.scriptJson(Fixtures.sampleScript())
        val root = JsonReader.parse(json) as JsonValue.Obj
        assertEquals("La cocina de Ana", root.string("title"))
        assertEquals(3.0, root.number("sceneCount")!!, 1e-9)
        assertEquals(3, root.array("scenes").size)
        assertEquals(3, root.array("characters").size)
    }

    @Test
    fun `shot list json round trips`() {
        val shots = Fixtures.sampleShots()
        val json = StoryboardExport.shotListJson(shots)
        val imported = StoryboardExport.importShotListJson(json)
        assertEquals(shots.shots.size, imported.shots.size)
        assertEquals(shots.totalSeconds, imported.totalSeconds, 0.01)
        assertEquals(shots.shots.first().id, imported.shots.first().id)
        assertEquals(shots.shots.first().size, imported.shots.first().size)
        assertEquals(
            shots.shots.map { it.dialogueText },
            imported.shots.map { it.dialogueText },
        )
    }

    @Test
    fun `breakdown and panels json parse back`() {
        val breakdownJson =
            StoryboardExport.breakdownJson(
                Fixtures.sampleBreakdown(),
            )
        val breakdown = JsonReader.parse(breakdownJson) as JsonValue.Obj
        assertTrue((breakdown.number("totalBeats") ?: 0.0) >= 5)

        val panels =
            StoryboardPanels.panelsFromShots(
                Fixtures.sampleShots().shots,
            )
        val layout = StoryboardPanels.layout(panels)
        val panelsJson = StoryboardExport.panelsJson(layout)
        val parsed = JsonReader.parse(panelsJson) as JsonValue.Obj
        assertEquals("9:16", parsed.string("aspect"))
        assertEquals(
            panels.size.toDouble(),
            parsed.number("panelCount")!!,
            1e-9,
        )
    }

    // ---- CSV / Markdown ----

    @Test
    fun `csv quoting round trips`() {
        val rows =
            listOf(
                listOf("a", "b,c", "d\"e"),
                listOf("multi\nline", "", "fin"),
            )
        val text = Csv.write(listOf("x", "y", "z"), rows)
        val parsed = Csv.parse(text)
        assertEquals(3, parsed.size)
        assertEquals(rows[0], parsed[1])
        assertEquals(rows[1], parsed[2])
    }

    @Test
    fun `shot list csv has header and one row per shot`() {
        val shots = Fixtures.sampleShots()
        val csv = StoryboardExport.shotListCsv(shots)
        val rows = Csv.parse(csv)
        assertEquals(shots.shots.size + 1, rows.size)
        assertEquals("shot", rows[0][0])
        assertEquals(shots.shots.first().id, rows[1][0])
    }

    @Test
    fun `breakdown and timing csv rows match scenes`() {
        val script = Fixtures.sampleScript()
        val breakdown = Fixtures.sampleBreakdown()
        val timing = NarrationTiming.timeScript(script)
        val breakdownRows =
            Csv.parse(
                StoryboardExport.breakdownCsv(script, breakdown, timing),
            )
        assertEquals(4, breakdownRows.size)
        val timingRows = Csv.parse(StoryboardExport.timingCsv(timing))
        assertEquals(4, timingRows.size)
        assertEquals("0:00.0", timingRows[1][1])
    }

    @Test
    fun `markdown storyboard contains scenes beats and shots`() {
        val script = Fixtures.sampleScript()
        val md =
            StoryboardExport.storyboardMarkdown(
                script,
                Fixtures.sampleBreakdown(),
                Fixtures.sampleShots(),
                NarrationTiming.timeScript(script),
            )
        assertTrue(md.contains("# Storyboard — La cocina de Ana"))
        assertTrue(md.contains("INT. COCINA - DAY"))
        assertTrue(md.contains("## Escena 1"))
        assertTrue(md.contains("sc001-s01"))
        assertTrue(md.contains("| Beat |"))
    }

    @Test
    fun `markdown table escapes pipes`() {
        val table =
            Markdown.table(
                listOf("A", "B"),
                listOf(listOf("x|y", "z")),
            )
        assertTrue(table.contains("x\\|y"))
    }

    @Test
    fun `report exports count severities`() {
        val report =
            CheckReport(
                listOf(
                    Finding("a", Severity.ERROR, "boom", 1),
                    Finding("b", Severity.WARNING, "cuidado", 2),
                    Finding("c", Severity.INFO, "nota", 0),
                ),
            )
        val json =
            JsonReader.parse(
                StoryboardExport.reportJson(report),
            ) as JsonValue.Obj
        assertEquals(1.0, json.number("errors")!!, 1e-9)
        val md = StoryboardExport.reportMarkdown("Informe", report)
        assertTrue(md.contains("Errores: 1"))
        assertTrue(md.contains("| ERROR | a | 1 | boom |"))
    }
}
