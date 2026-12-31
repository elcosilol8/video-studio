package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.sin

/**
 * Presets for the deepening engines (treemap/sankey/scatter/candles,
 * mosaic/page-curl/neon, smoke/sparks/ribbon, Delaunay/truchet/maze/
 * cellular/Julia, lathe/globe, stick actions, countdown/quote) plus a
 * timeline demo chaining catalog presets. Same MotionPreset contract as
 * [MotionPresetCatalog]; ids are prefixed `deep-` to stay unique.
 */
object DeepeningPresets {
    val ALL: List<MotionPreset> =
        listOf(
            MotionPreset(
                "deep-treemap",
                16,
                "Treemap squarified",
                MotionCategory.DATA,
                "Áreas proporcionales con reveal escalonado",
                2.4,
            ) { t, box ->
                Treemap.frameAt(
                    listOf(
                        Datum("Video", 42.0),
                        Datum("Audio", 26.0),
                        Datum("Texto", 18.0),
                        Datum("Datos", 9.0),
                        Datum("Otro", 5.0),
                    ),
                    box.inset(16.0, 70.0),
                    t,
                )
            },
            MotionPreset(
                "deep-sankey",
                16,
                "Sankey de flujos",
                MotionCategory.DATA,
                "Cintas Bézier con puntos de flujo viajando",
                3.2,
            ) { t, box ->
                SankeyEngine(
                    listOf(
                        SankeyFlow("Ads", "Ventas", 30.0),
                        SankeyFlow("Ads", "Leads", 18.0),
                        SankeyFlow("Orgánico", "Ventas", 22.0),
                        SankeyFlow("Orgánico", "Leads", 26.0),
                    ),
                    box.inset(8.0, 80.0),
                ).frameAt(t)
            },
            MotionPreset(
                "deep-scatter",
                16,
                "Scatter con tendencia",
                MotionCategory.DATA,
                "Burbujas con pop, recta de regresión y correlación",
                2.8,
            ) { t, box ->
                val points =
                    (0 until 24).map { i ->
                        ScatterPoint(
                            i.toDouble(),
                            i * 1.7 + sin(i * 1.3) * 4.0,
                            (i % 4) / 3.0,
                        )
                    }
                ScatterEngine(points, box.inset(46.0, 80.0)).frameAt(t)
            },
            MotionPreset(
                "deep-candles",
                16,
                "Velas + media móvil",
                MotionCategory.DATA,
                "Candlestick animado con overlay de tendencia",
                2.8,
            ) { t, box ->
                val candles =
                    (0 until 14).map { i ->
                        val base = 100.0 + i * 2.4 + sin(i.toDouble()) * 5.0
                        Candle(
                            base,
                            base + 7.0,
                            base - 6.0,
                            base + if (i % 3 == 0) -3.5 else 4.2,
                        )
                    }
                CandlestickEngine(candles, box.inset(46.0, 80.0)).frameAt(t)
            },
            MotionPreset(
                "deep-boxplot",
                16,
                "Box plot",
                MotionCategory.DATA,
                "Cuartiles, bigotes y outliers desde muestras crudas",
                2.4,
            ) { t, box ->
                BoxPlot.frameAt(
                    listOf(
                        "A" to listOf(2.0, 4.0, 5.0, 6.0, 7.0, 9.0),
                        "B" to listOf(3.0, 6.0, 8.0, 9.0, 12.0, 14.0),
                        "C" to listOf(1.0, 3.0, 4.0, 5.0, 6.0, 18.0),
                    ),
                    box.inset(54.0, 150.0),
                    t,
                )
            },
            MotionPreset(
                "deep-mosaic-flip",
                25,
                "Flip mosaico",
                MotionCategory.TRANSITIONS,
                "Tiles que giran en orden sembrado revelando la escena B",
                2.2,
            ) { t, box ->
                val a = listOf(DrawCommand.RectCmd(box, 0.0, Paint(Rgba.fromHex("#F72585"))))
                val b = listOf(DrawCommand.RectCmd(box, 0.0, Paint(Rgba.fromHex("#4CC9F0"))))
                MosaicFlipEngine(box).frameAt(a, b, clamp01(t / 2.2), t)
            },
            MotionPreset(
                "deep-page-curl",
                25,
                "Page curl",
                MotionCategory.TRANSITIONS,
                "Esquina de página que se dobla con sombra",
                2.4,
            ) { t, box -> pageCurlFrame(box, clamp01(t / 2.4), t) },
            MotionPreset(
                "deep-neon-sign",
                33,
                "Cartel de neón",
                MotionCategory.EFFECTS,
                "Tubo con glow, arranque titilante y flicker sembrado",
                3.6,
            ) { t, box -> NeonSignEngine("HAZLO", box.center, 58.0).frameAt(t) },
            MotionPreset(
                "deep-smoke",
                23,
                "Humo ascendente",
                MotionCategory.PARTICLES,
                "Puffs cerrados que suben, derivan y se expanden",
                4.0,
            ) { t, box -> SmokeEngine(Vec2(box.center.x, box.bottom - 60.0)).frameAt(t) },
            MotionPreset(
                "deep-sparks",
                23,
                "Chispas",
                MotionCategory.PARTICLES,
                "Ráfaga de streaks con gravedad y twinkle",
                1.6,
            ) { t, box -> SparkBurstEngine(box.center).frameAt(t) },
            MotionPreset(
                "deep-ribbon",
                24,
                "Cinta trail",
                MotionCategory.PARTICLES,
                "Estela de varita que sigue un punto en movimiento",
                3.6,
            ) { t, box ->
                RibbonTrailEngine().frameAt(t) { time ->
                    Vec2(
                        box.center.x + sin(time * 2.6) * 90.0,
                        box.center.y + sin(time * 3.7) * 90.0,
                    )
                }
            },
            MotionPreset(
                "deep-countdown",
                13,
                "Cuenta regresiva",
                MotionCategory.TYPOGRAPHY,
                "Número gigante con anillo de progreso y pulso",
                5.6,
            ) { t, box -> CountdownEngine(box.center, fromSeconds = 5).frameAt(t) },
            MotionPreset(
                "deep-quote-card",
                11,
                "Tarjeta de cita",
                MotionCategory.TYPOGRAPHY,
                "Comilla gigante, cita con reveal por línea y atribución",
                3.4,
            ) { t, box ->
                QuoteCardEngine(
                    "La disciplina es elegir entre lo que querés ahora " +
                        "y lo que querés más.",
                    "Abraham Lincoln",
                    box.inset(16.0, 60.0),
                ).frameAt(t)
            },
            MotionPreset(
                "deep-delaunay",
                41,
                "Delaunay",
                MotionCategory.MATH_DRAWING,
                "Triangulación Bowyer-Watson animada por triángulo",
                2.6,
            ) { t, box ->
                val rng = Rng(7L)
                val points =
                    List(26) {
                        Vec2(
                            box.left + 20.0 + rng.nextDouble() * (box.width - 40.0),
                            box.top + 40.0 + rng.nextDouble() * (box.height - 80.0),
                        )
                    }
                Delaunay.frameAt(points, t)
            },
            MotionPreset(
                "deep-truchet",
                41,
                "Truchet",
                MotionCategory.MATH_DRAWING,
                "Laberinto de arcos sembrado que se dibuja en diagonal",
                2.8,
            ) { t, box -> Truchet.frameAt(box.inset(10.0, 50.0), 8, 13, t) },
            MotionPreset(
                "deep-maze",
                41,
                "Laberinto con solución",
                MotionCategory.MATH_DRAWING,
                "Maze perfecto que se construye y luego se resuelve",
                3.4,
            ) { t, box -> Maze(11, 15).frameAt(box.inset(16.0, 60.0), t) },
            MotionPreset(
                "deep-cellular",
                41,
                "Autómata celular",
                MotionCategory.MATH_DRAWING,
                "Regla elemental creciendo fila a fila",
                3.2,
            ) { t, box -> CellularAutomaton.frameAt(box.inset(10.0, 50.0), t, rule = 90) },
            MotionPreset(
                "deep-julia",
                41,
                "Julia animado",
                MotionCategory.MATH_DRAWING,
                "Fractal de escape con constante orbitando",
                4.0,
            ) { t, box -> JuliaField.frameAt(box.inset(10.0, 50.0), t) },
            MotionPreset(
                "deep-lathe-vase",
                37,
                "Jarrón lathe 3D",
                MotionCategory.SOFTWARE_3D,
                "Superficie de revolución renderizada por software",
                4.0,
            ) { t, box ->
                val renderer = SoftwareRenderer(box.inset(10.0, 70.0))
                renderer.renderAt(
                    t,
                    listOf(
                        SceneObject(
                            latheMesh(LatheProfiles.VASE, segments = 26),
                            rotation = Vec3(0.0, t * 0.7, 0.0),
                            scale = 1.12,
                            color = Rgba.fromHex("#7209B7"),
                        ),
                    ),
                    Camera3D.orbit(0.35),
                )
            },
            MotionPreset(
                "deep-globe",
                37,
                "Globo wireframe",
                MotionCategory.SOFTWARE_3D,
                "Latitudes/longitudes rotando con ciudades pulsantes",
                4.0,
            ) { t, box -> wireframeGlobeFrame(box.center, 104.0, t) },
            MotionPreset(
                "deep-stick-dance",
                42,
                "Stick bailando",
                MotionCategory.STICK_FIGURE,
                "Loop de baile a 112 bpm con notas musicales",
                3.6,
            ) { t, box ->
                StickActions.danceFrame(
                    StickFigureEngine(StickParams(height = 180.0)),
                    t,
                    box.center.x,
                    box.bottom - 60.0,
                )
            },
            MotionPreset(
                "deep-stick-throw",
                42,
                "Stick lanzando",
                MotionCategory.STICK_FIGURE,
                "Wind-up, release y pelota con física de proyectil",
                2.6,
            ) { t, box ->
                StickActions.throwFrame(
                    StickFigureEngine(StickParams(height = 180.0)),
                    t,
                    box.left + 95.0,
                    box.bottom - 60.0,
                )
            },
            MotionPreset(
                "deep-timeline-demo",
                25,
                "Timeline encadenada",
                MotionCategory.TRANSITIONS,
                "Tres presets encadenados con wipe e iris",
                5.1,
            ) { t, box ->
                val keyword = MotionPresetCatalog.byId("keyword-voice")
                val bars = MotionPresetCatalog.byId("bar-chart")
                val confetti = MotionPresetCatalog.byId("confetti")
                val clips =
                    listOfNotNull(keyword, bars, confetti).map { preset ->
                        SceneClip(preset.id, 2.0) { local -> preset.frameAt(local, box) }
                    }
                if (clips.size < 2) {
                    MotionFrame(t, emptyList(), "timeline-demo")
                } else {
                    MotionTimeline(
                        clips = clips,
                        transitions =
                            List(clips.size - 1) { i ->
                                ClipTransition(
                                    if (i == 0) {
                                        TransitionKind.WIPE_RIGHT
                                    } else {
                                        TransitionKind.IRIS_CIRCLE
                                    },
                                    0.45,
                                )
                            },
                        box = box,
                        background = Rgba.fromHex("#0A1128"),
                    ).frameAt(t)
                }
            },
        )

    fun byId(id: String): MotionPreset? = ALL.firstOrNull { it.id == id }

    /** Ids must not collide with the main catalog. */
    fun validate(): List<String> {
        val issues = ArrayList<String>()
        val mainIds = MotionPresetCatalog.ALL.map { it.id }.toSet()
        for (preset in ALL) {
            if (preset.id in mainIds) issues.add("id collision: ${preset.id}")
            if (preset.defaultDurationSeconds <= 0.0) {
                issues.add("bad duration: ${preset.id}")
            }
        }
        val duplicates = ALL.groupBy { it.id }.filterValues { it.size > 1 }.keys
        for (id in duplicates) issues.add("duplicate id: $id")
        return issues
    }
}
