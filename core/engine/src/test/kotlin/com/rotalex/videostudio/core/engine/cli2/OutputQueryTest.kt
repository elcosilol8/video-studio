package com.rotalex.videostudio.core.engine.cli2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutputQueryTest {
    private fun rows(): List<JsonValue.Obj> =
        listOf(
            jsonObj {
                "slug" to "dia-1"
                "status" to "ready"
                "views" to 120
                "preset" to "story-arc"
            },
            jsonObj {
                "slug" to "dia-2"
                "status" to "draft"
                "views" to 0
                "preset" to "neon-night"
            },
            jsonObj {
                "slug" to "dia-3"
                "status" to "ready"
                "views" to 340
                "preset" to "story-arc"
            },
            jsonObj {
                "slug" to "dia-4"
                "status" to "failed"
                "views" to 12
                "preset" to "data-bars"
            },
        )

    @Test fun filterExpressions() {
        fun matching(filter: String): List<String> {
            val expr = FilterParser.parse(filter)
            return rows()
                .filter { FilterEvaluator.matches(expr, it) }
                .map { it.str("slug")!! }
        }
        assertEquals(listOf("dia-1", "dia-3"), matching("status=ready"))
        assertEquals(listOf("dia-3"), matching("status=ready and views>200"))
        assertEquals(
            listOf("dia-2", "dia-4"),
            matching("status=draft or status=failed"),
        )
        assertEquals(listOf("dia-2", "dia-4"), matching("not status=ready"))
        assertEquals(
            listOf("dia-1", "dia-3"),
            matching("(status=ready) and (views>=120)"),
        )
        assertEquals(
            listOf("dia-1", "dia-3"),
            matching("preset in (story-arc, kinetic-type)"),
        )
        assertEquals(
            listOf("dia-1", "dia-2", "dia-3", "dia-4"),
            matching("exists slug"),
        )
        assertEquals(emptyList<String>(), matching("exists missing"))
        assertEquals(
            listOf("dia-1", "dia-2", "dia-3", "dia-4"),
            matching("slug^=dia-"),
        )
        assertEquals(listOf("dia-1", "dia-3"), matching("preset*=story"))
        assertEquals(listOf("dia-3", "dia-4"), matching("slug~dia-[3-9]"))
        assertEquals(listOf("dia-2"), matching("views=0"))
    }

    @Test fun filterParseErrors() {
        for (bad in listOf(
            "",
            "status",
            "status ~~ ready",
            "(status=ready",
            "status=ready and",
        )) {
            var threw = false
            try {
                FilterParser.parse(bad)
            } catch (e: FilterParseException) {
                threw = true
            }
            assertTrue(threw, "expected parse error for '$bad'")
        }
    }

    @Test fun sortingMultiKey() {
        val sorted =
            rows().sortedWith(
                Sorting.comparator(Sorting.parse("status,-views")),
            )
        assertEquals(
            listOf("dia-2", "dia-4", "dia-3", "dia-1"),
            sorted.map { it.str("slug") },
        )
        val desc = Sorting.parse("views:desc")
        assertTrue(desc[0].descending)
    }

    @Test fun paginationCursorRoundTrip() {
        val all = (1..25).toList()
        val first = Pagination.page(all, PageRequest(limit = 10), "slug")
        assertEquals((1..10).toList(), first.items)
        assertEquals(25, first.total)
        val second =
            Pagination.page(
                all,
                PageRequest(limit = 10, cursor = first.nextCursor),
                "slug",
            )
        assertEquals((11..20).toList(), second.items)
        val third =
            Pagination.page(
                all,
                PageRequest(limit = 10, cursor = second.nextCursor),
                "slug",
            )
        assertEquals((21..25).toList(), third.items)
        assertEquals(null, third.nextCursor)
        // Cursor from another sort order is rejected by decode.
        assertEquals(null, Pagination.decodeCursor(first.nextCursor!!, "-views"))
    }

    @Test fun listQueryPipeline() {
        val outcome =
            ListQuery.run(
                rows(),
                ListQuery.Spec(
                    filter = "status=ready",
                    sort = "-views",
                    fields = listOf("slug", "views"),
                    page = PageRequest(limit = 1),
                ),
                knownFields = setOf("slug", "status", "views", "preset"),
            )
        assertTrue(outcome is ListQuery.Outcome.Ok)
        val page = (outcome as ListQuery.Outcome.Ok).page
        assertEquals(2, page.total)
        assertEquals("dia-3", page.items[0].str("slug"))
        assertEquals(setOf("slug", "views"), page.items[0].fields.keys)
        assertTrue(page.nextCursor != null)
    }

    @Test fun listQueryRejectsUnknownFields() {
        val outcome =
            ListQuery.run(
                rows(),
                ListQuery.Spec(filter = "stats=ready"),
                knownFields = setOf("slug", "status"),
            )
        assertTrue(outcome is ListQuery.Outcome.Err)
        val error = (outcome as ListQuery.Outcome.Err).error
        assertEquals("unknown-field", error.code)
        assertTrue(error.hint!!.contains("status"))
    }

    @Test fun aggregation() {
        val groups =
            Aggregation.aggregate(
                rows(),
                "preset",
                AggregateOp.SUM,
                "views",
            )
        val byKey = groups.associateBy { it.key }
        assertEquals(460.0, byKey["story-arc"]!!.value)
        assertEquals(2, byKey["story-arc"]!!.count)
        val counts = Aggregation.aggregate(rows(), "status", AggregateOp.COUNT)
        assertEquals(2.0, counts.first { it.key == "ready" }.value)
        val avg = Aggregation.aggregate(rows(), "status", AggregateOp.AVG, "views")
        assertEquals(230.0, avg.first { it.key == "ready" }.value)
    }

    @Test fun projectionNested() {
        val record =
            Json.parse(
                """{"slug":"a","meta":{"views":10,"likes":2},"status":"ready"}""",
            )
                as JsonValue.Obj
        val projected = Projection.project(record, listOf("slug", "meta.views"))
        assertEquals("a", projected.str("slug"))
        assertEquals(10L, projected.obj("meta")!!.long("views"))
        assertEquals(null, projected.fields["status"])
    }

    @Test fun tableRenderingStyles() {
        val table =
            Table(
                listOf(TableColumn("slug"), TableColumn("views", Align.RIGHT)),
                listOf(listOf("dia-1", "120"), listOf("dia-22", "7")),
            )
        val unicode = table.render(TableStyle.UNICODE)
        assertTrue(unicode.contains("┌"))
        assertTrue(unicode.contains("dia-1"))
        val lines = unicode.lines()
        assertTrue(
            lines.all {
                TextUtil.displayWidth(it) ==
                    TextUtil.displayWidth(lines[0])
            },
            unicode,
        )
        val markdown = table.render(TableStyle.MARKDOWN)
        assertTrue(markdown.contains("| slug | views |"))
        assertTrue(markdown.contains("---:"))
        val plain = table.render(TableStyle.PLAIN)
        assertTrue(plain.startsWith("SLUG"))
        val ascii = table.render(TableStyle.ASCII)
        assertTrue(ascii.contains("+"))
        assertFalse(ascii.contains("┌"))
    }

    @Test fun tableFromJsonAndTruncation() {
        val table = Table.fromJson(rows())
        assertEquals(4, table.rows.size)
        val rendered = table.render(TableStyle.UNICODE, maxTotalWidth = 40)
        assertTrue(
            rendered.lines().all {
                TextUtil.displayWidth(it) <= 42
            },
            rendered,
        )
    }

    @Test fun envelopeFormats() {
        val envelope =
            Envelope.success(
                "video list",
                jsonObj {
                    "items" to JsonValue.Arr(rows())
                    "total" to 4
                },
            )
        val json =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.JSON),
            )
        val parsed = Json.parse(json) as JsonValue.Obj
        assertEquals(true, parsed.bool("ok"))
        assertEquals("video list", parsed.str("command"))
        val ndjson =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.NDJSON),
            )
        assertEquals(4, ndjson.lines().size)
        assertTrue(ndjson.lines().all { Json.parseOrNull(it) != null })
        val csv =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.CSV),
            )
        assertTrue(csv.startsWith("slug,status,views,preset"))
        assertEquals(5, csv.lines().size)
        val yaml =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.YAML),
            )
        assertTrue(yaml.contains("ok: true"))
        assertTrue(yaml.contains("- slug: dia-1"))
        val human =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.HUMAN, width = 80),
            )
        assertTrue(human.contains("dia-1"))
        assertTrue(human.contains("4 of 4"))
    }

    @Test fun csvEscaping() {
        val envelope =
            Envelope.success(
                "x",
                jsonObj {
                    "items" to
                        JsonValue.Arr(
                            listOf(
                                jsonObj {
                                    "title" to "hola, \"mundo\""
                                    "note" to "line1\nline2"
                                },
                            ),
                        )
                },
            )
        val csv =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.CSV),
            )
        assertTrue(csv.contains("\"hola, \"\"mundo\"\"\""), csv)
    }

    @Test fun errorEnvelopeRendering() {
        val envelope =
            Envelope.failure(
                "project list",
                CliError(
                    "not-found",
                    "project 'x' not found",
                    "did you mean: reels?",
                    ExitCode.NOT_FOUND,
                ),
            )
        val human =
            OutputRenderer.render(
                envelope,
                OutputRenderer.Options(OutputFormat.HUMAN),
            )
        assertTrue(human.contains("error[not-found]"))
        assertTrue(human.contains("hint: did you mean"))
        val json =
            Json.parse(
                OutputRenderer.render(
                    envelope,
                    OutputRenderer.Options(OutputFormat.JSON),
                ),
            ) as JsonValue.Obj
        assertEquals(false, json.bool("ok"))
        assertEquals("not-found", json.obj("error")!!.str("code"))
    }

    @Test fun progressPrimitives() {
        assertTrue(Progress.bar(0.5, 10).contains("50%"))
        assertTrue(Progress.bar(0.0, 10).contains("0%"))
        assertTrue(Progress.bar(1.0, 10).contains("100%"))
        assertEquals(Progress.spinnerFrame(0), Progress.spinnerFrame(10))
        assertEquals("eta 0s", Progress.etaLabel(100, 100, 5000))
        assertTrue(Progress.rateLabel(300, 1000).contains("300"))
        val spark = Progress.sparkline(listOf(1.0, 5.0, 3.0, 9.0))
        assertEquals(4, spark.length)
        val chart = Progress.barChart(listOf("a" to 10.0, "b" to 5.0), 10)
        assertEquals(2, chart.size)
        assertTrue(chart[0].contains("█".repeat(10)))
        val hist = Progress.histogram(listOf(1.0, 3.0, 2.0), height = 3)
        assertEquals(3, hist.size)
    }

    @Test fun treeAndPager() {
        val tree =
            renderTree(
                TreeNode(
                    "reels",
                    "project",
                    listOf(
                        TreeNode("dia-1", "ready"),
                        TreeNode("dia-2", "draft"),
                    ),
                ),
            )
        assertTrue(tree.contains("├─ dia-1"))
        assertTrue(tree.contains("└─ dia-2"))
        val pages = Pager.pages((1..25).joinToString("\n") { "line $it" }, 10)
        assertEquals(3, pages.size)
        assertTrue(pages[0].contains("page 1/3"))
        assertEquals(1, Pager.pages("short", 10).size)
    }

    @Test fun yamlQuotingRules() {
        val yaml =
            OutputRenderer.yaml(
                jsonObj {
                    "plain" to "hello"
                    "boolish" to "true"
                    "numeric" to "42"
                    "colon" to "a: b"
                    "empty" to ""
                    "num" to 7
                    "flag" to false
                    "nothing" to null
                },
            )
        assertTrue(yaml.contains("plain: hello"))
        assertTrue(yaml.contains("boolish: \"true\""))
        assertTrue(yaml.contains("numeric: \"42\""))
        assertTrue(yaml.contains("num: 7"))
        assertTrue(yaml.contains("nothing: null"))
    }

    @Test fun keyValuesNested() {
        val text =
            OutputRenderer.keyValues(
                jsonObj {
                    "slug" to "dia-1"
                    "status" to "ready"
                    "meta" to jsonObj { "views" to 10 }
                    "tags" to jsonArr(listOf("a", "b"))
                },
            )
        assertTrue(text.contains("slug"))
        assertTrue(text.contains("views"))
        assertTrue(text.contains("a, b"))
    }

    @Test fun logLineFormats() {
        val human =
            formatLogLine(
                Severity.WARN,
                "queue slow",
                1000,
                mapOf("queued" to "12"),
            )
        assertTrue(human.contains("[warn] queue slow queued=12"))
        val json =
            formatLogLine(
                Severity.INFO,
                "done",
                1000,
                format = OutputFormat.JSON,
            )
        assertEquals("done", (Json.parse(json) as JsonValue.Obj).str("msg"))
    }
}
