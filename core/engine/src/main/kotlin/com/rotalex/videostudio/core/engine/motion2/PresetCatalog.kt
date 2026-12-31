package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI

/**
 * Registry that exposes every motion2 engine (ideas 11-42, except 38 which
 * already shipped as the procedural audio engine) as a named, seekable
 * preset with demo content. The repo integration layer maps preset ids to
 * card specs; parameters stay typed in each engine's own constructor.
 */

enum class MotionCategory {
    TYPOGRAPHY,
    DATA,
    PARTICLES,
    TRANSITIONS,
    ICONS_STYLES,
    EFFECTS,
    SOFTWARE_3D,
    TEXT_CODEC,
    AUDIO_LAB,
    MATH_DRAWING,
    STICK_FIGURE,
}

data class MotionPreset(
    val id: String,
    val idea: Int,
    val title: String,
    val category: MotionCategory,
    val description: String,
    val defaultDurationSeconds: Double,
    val render: (t: Double, box: Rect2) -> MotionFrame,
) {
    fun frameAt(
        t: Double,
        box: Rect2 = Rect2(0.0, 0.0, 270.0, 480.0),
    ): MotionFrame = render(t, box)

    fun phaseAt(t: Double): Double = clamp01(t / defaultDurationSeconds)
}

object MotionPresetCatalog {
    private fun demoWords(): List<TimedWord> =
        TextLayout.distributeTimings(
            "la constancia vence al talento",
            2.4,
            keywords = setOf("constancia"),
        )

    private fun demoData(): List<Datum> =
        listOf(
            Datum("Ene", 42.0),
            Datum("Feb", 58.0),
            Datum("Mar", 51.0),
            Datum("Abr", 76.0),
            Datum("May", 94.0),
        )

    val ALL: List<MotionPreset> =
        listOf(
            // ---- Idea 11-15 typography ----
            MotionPreset(
                "keyword-voice",
                11,
                "Keyword anclada a la voz",
                MotionCategory.TYPOGRAPHY,
                "Contexto tenue + palabra clave con spring en su instante hablado",
                3.0,
            ) { t, box -> KeywordEngine(demoWords(), box.inset(18.0, 90.0)).frameAt(t) },
            MotionPreset(
                "mask-reveal",
                12,
                "Reveal con máscara",
                MotionCategory.TYPOGRAPHY,
                "Líneas que suben tras clip; palabra hueca que se rellena",
                2.2,
            ) { t, box ->
                MaskRevealEngine(
                    listOf("HACÉ", "LO QUE", "IMPORTA"),
                    box.inset(16.0, 130.0),
                    fontSize = 52.0,
                    fillWordIndex = 1,
                ).frameAt(t, clamp01(t / 2.2))
            },
            MotionPreset(
                "split-scramble",
                13,
                "Split por carácter + scramble",
                MotionCategory.TYPOGRAPHY,
                "Cada letra con spring y decode opcional",
                2.0,
            ) { t, box ->
                val engine =
                    SplitTextEngine(
                        "CONSTANCIA",
                        Vec2(box.left + 22.0, box.center.y),
                        34.0,
                        scramble = true,
                    )
                engine.frameAt(t)
            },
            MotionPreset(
                "text-on-circle",
                14,
                "Texto en círculo",
                MotionCategory.TYPOGRAPHY,
                "Texto sobre path circular rotando como sello",
                4.0,
            ) { t, box ->
                rotatingBadgeFrame(
                    "HAZLO AHORA • HAZLO AHORA • ",
                    box.center,
                    minOf(box.width, box.height) * 0.36,
                    25.0,
                    t,
                )
            },
            MotionPreset(
                "typewriter",
                15,
                "Typewriter terminal",
                MotionCategory.TYPOGRAPHY,
                "Tecleo con cadencia sembrada, cursor y tintado de sintaxis",
                4.5,
            ) { t, box ->
                TypewriterEngine(
                    listOf(
                        "fun main() {",
                        "  val hoy = empezar()",
                        "  println(hoy)",
                        "}",
                    ),
                    Vec2(box.left + 20.0, box.top + 150.0),
                ).frameAt(t)
            },
            MotionPreset(
                "karaoke-line",
                11,
                "Karaoke por palabra",
                MotionCategory.TYPOGRAPHY,
                "Relleno de highlight sincronizado por palabra",
                3.0,
            ) { t, box ->
                KaraokeEngine(
                    TextLayout.distributeTimings("un paso chico cada día", 2.6),
                    box.inset(20.0, 170.0),
                ).frameAt(t)
            },
            MotionPreset(
                "headline-drop",
                13,
                "Titular que cae por palabra",
                MotionCategory.TYPOGRAPHY,
                "Palabras con bounce y acento de color",
                2.4,
            ) { t, box ->
                HeadlineEngine(
                    "Menos excusas más acción",
                    box.inset(18.0, 140.0),
                    accentWords = setOf("acción"),
                ).frameAt(t)
            },
            MotionPreset(
                "rotating-word",
                13,
                "Palabra rotativa",
                MotionCategory.TYPOGRAPHY,
                "Slot vertical de palabras",
                4.0,
            ) { t, box ->
                RotatingWordEngine(
                    listOf("enfocá", "empezá", "seguí", "lográ"),
                    box.center,
                    44.0,
                ).frameAt(t)
            },
            MotionPreset(
                "marquee",
                14,
                "Marquee infinito",
                MotionCategory.TYPOGRAPHY,
                "Ticker horizontal sin costura",
                5.0,
            ) { t, box ->
                MarqueeEngine(
                    "HAZLO AHORA ✦ ",
                    Rect2(box.left, box.center.y - 30.0, box.width, 60.0),
                    36.0,
                ).frameAt(t)
            },
            // ---- Idea 16-19 data ----
            MotionPreset(
                "bar-chart",
                16,
                "Barras con stagger",
                MotionCategory.DATA,
                "Barras tipadas que crecen con valores",
                2.2,
            ) { t, box ->
                BarChartEngine(demoData(), box.inset(44.0, 130.0)).frameAt(t)
            },
            MotionPreset(
                "line-chart",
                16,
                "Línea monotone draw-on",
                MotionCategory.DATA,
                "Curva sin overshoot, área y punto final",
                2.4,
            ) { t, box ->
                LineChartEngine(
                    listOf(0.0 to 12.0, 1.0 to 30.0, 2.0 to 24.0, 3.0 to 52.0, 4.0 to 88.0),
                    box.inset(44.0, 140.0),
                ).frameAt(t)
            },
            MotionPreset(
                "donut",
                16,
                "Donut con contador",
                MotionCategory.DATA,
                "Porciones con sweep y total animado",
                2.4,
            ) { t, box ->
                DonutEngine(
                    listOf(Datum("Foco", 46.0), Datum("Descanso", 30.0), Datum("Ruido", 24.0)),
                    box.center,
                    minOf(box.width, box.height) * 0.34,
                ).frameAt(t)
            },
            MotionPreset(
                "radar",
                16,
                "Radar de habilidades",
                MotionCategory.DATA,
                "Polígono por eje con spring",
                2.4,
            ) { t, box ->
                RadarEngine(
                    listOf("Foco", "Energía", "Hábito", "Sueño", "Social"),
                    listOf("Hoy" to listOf(0.82, 0.64, 0.9, 0.55, 0.7)),
                    box.center,
                    minOf(box.width, box.height) * 0.34,
                ).frameAt(t)
            },
            MotionPreset(
                "gauge",
                17,
                "Gauge con aguja spring",
                MotionCategory.DATA,
                "Velocímetro con overshoot y zonas",
                2.6,
            ) { t, box ->
                GaugeEngine(
                    0.0,
                    100.0,
                    box.center,
                    minOf(box.width, box.height) * 0.38,
                    zones =
                        listOf(
                            45.0 to Rgba.fromHex("#F72585"),
                            75.0 to Rgba.fromHex("#FFC300"),
                            100.0 to Rgba.fromHex("#06D6A0"),
                        ),
                    unit = "%",
                ).frameAt(t, 82.0)
            },
            MotionPreset(
                "draw-on-check",
                18,
                "Trazo que se dibuja",
                MotionCategory.DATA,
                "Check/círculo/flecha por longitud de arco",
                1.8,
            ) { t, box ->
                val b = FrameBuilder()
                val phase = clamp01(t / 1.8)
                b.addAll(
                    DrawOn.circleAround(
                        Rect2(box.center.x - 80.0, box.center.y - 52.0, 160.0, 104.0),
                        windowProgress(phase, 0.0, 0.62),
                        Rgba.fromHex("#FFC300"),
                    ),
                )
                b.addAll(
                    DrawOn.check(
                        box.center,
                        92.0,
                        windowProgress(phase, 0.45, 0.55),
                        Rgba.fromHex("#06D6A0"),
                    ),
                )
                b.build(t, "draw-on")
            },
            MotionPreset(
                "bar-race",
                19,
                "Carrera de barras",
                MotionCategory.DATA,
                "Ranking que se reordena adelantándose",
                5.0,
            ) { t, box ->
                RaceEngine(
                    listOf(
                        mapOf("Ana" to 30.0, "Beto" to 55.0, "Caro" to 42.0, "Dani" to 20.0),
                        mapOf("Ana" to 72.0, "Beto" to 61.0, "Caro" to 88.0, "Dani" to 47.0),
                        mapOf("Ana" to 120.0, "Beto" to 95.0, "Caro" to 104.0, "Dani" to 81.0),
                    ),
                    Rect2(box.left + 62.0, box.top + 120.0, box.width - 118.0, 230.0),
                ).frameAt(t)
            },
            MotionPreset(
                "waterfall",
                16,
                "Waterfall",
                MotionCategory.DATA,
                "Pasos acumulativos con conectores",
                2.6,
            ) { t, box ->
                WaterfallEngine(
                    listOf(
                        Datum("Inicio", 100.0),
                        Datum("Ventas", 46.0),
                        Datum("Costos", -28.0),
                        Datum("Extra", 18.0),
                        Datum("Final", 0.0),
                    ),
                    box.inset(30.0, 140.0),
                ).frameAt(t)
            },
            MotionPreset(
                "heatmap",
                16,
                "Heatmap por oleada",
                MotionCategory.DATA,
                "Grilla que aparece en diagonal",
                2.2,
            ) { t, box ->
                val rng = Rng(4L)
                val values = List(7) { List(7) { rng.nextDouble() * 100.0 } }
                HeatmapEngine(values, box.inset(28.0, 130.0)).frameAt(t)
            },
            MotionPreset(
                "funnel",
                16,
                "Embudo de conversión",
                MotionCategory.DATA,
                "Etapas con % entre pasos",
                2.6,
            ) { t, box ->
                FunnelEngine(
                    listOf(
                        Datum("Vistas", 1000.0),
                        Datum("Clicks", 420.0),
                        Datum("Registros", 180.0),
                        Datum("Ventas", 64.0),
                    ),
                    box.inset(34.0, 120.0),
                ).frameAt(t)
            },
            // ---- Idea 20-24 particles ----
            MotionPreset(
                "confetti",
                20,
                "Confeti balístico cerrado",
                MotionCategory.PARTICLES,
                "Explosión analítica con flutter",
                2.8,
            ) { t, box ->
                ConfettiEngine(Vec2(box.center.x, box.bottom - 70.0), count = 150).frameAt(t)
            },
            MotionPreset(
                "bounce-pile",
                21,
                "Caída con squash y pila",
                MotionCategory.PARTICLES,
                "Rebotes analíticos que se apilan",
                3.4,
            ) { t, box ->
                BouncePileEngine(box.inset(16.0, 60.0), count = 24).frameAt(t)
            },
            MotionPreset(
                "lissajous",
                22,
                "Estela Lissajous",
                MotionCategory.PARTICLES,
                "Curva paramétrica con cabeza brillante",
                5.0,
            ) { t, box ->
                LissajousEngine(box.center, box.width * 0.38, box.height * 0.30).frameAt(t)
            },
            MotionPreset(
                "orbits",
                22,
                "Órbitas fake-3D",
                MotionCategory.PARTICLES,
                "Planetas con profundidad y anillo",
                6.0,
            ) { t, box ->
                OrbitEngine(
                    box.center,
                    listOf(
                        OrbitBody(58.0, 3.2, 9.0, Rgba.fromHex("#4CC9F0")),
                        OrbitBody(96.0, 5.4, 13.0, Rgba.fromHex("#F72585"), phase = 2.0),
                        OrbitBody(132.0, 8.6, 11.0, Rgba.fromHex("#B388FF"), phase = 4.0, ring = true),
                    ),
                ).frameAt(t)
            },
            MotionPreset(
                "particle-text",
                23,
                "Partículas que forman palabra",
                MotionCategory.PARTICLES,
                "Converge, sostiene y se dispersa",
                4.2,
            ) { t, box ->
                ParticleTextEngine("HAZLO", box.inset(18.0, 170.0)).frameAt(t)
            },
            MotionPreset(
                "boids",
                24,
                "Bandada boids",
                MotionCategory.PARTICLES,
                "Re-simulación determinista seek(t)",
                6.0,
            ) { t, box ->
                BoidsEngine(box.inset(10.0, 40.0), count = 64).frameAt(t)
            },
            MotionPreset(
                "spring-mesh",
                24,
                "Malla de resortes",
                MotionCategory.PARTICLES,
                "Pulso que viaja por la red",
                5.0,
            ) { t, box ->
                SpringMeshEngine(box.inset(18.0, 70.0)).frameAt(t)
            },
            MotionPreset(
                "fireworks",
                20,
                "Fuegos artificiales",
                MotionCategory.PARTICLES,
                "Cohetes y estallidos sembrados",
                6.0,
            ) { t, box -> FireworksEngine(box).frameAt(t) },
            MotionPreset(
                "precipitation",
                20,
                "Nieve/lluvia/pétalos",
                MotionCategory.PARTICLES,
                "Caída ambiente en forma cerrada",
                5.0,
            ) { t, box ->
                PrecipitationEngine(box, kind = PrecipitationEngine.Kind.PETALS).frameAt(t)
            },
            // ---- Idea 25-28 transitions/camera ----
            MotionPreset(
                "transition-iris",
                25,
                "Transición iris",
                MotionCategory.TRANSITIONS,
                "Clip circular con borde luminoso",
                1.6,
            ) { t, box ->
                val state =
                    TransitionEngine(box, TransitionKind.IRIS_CIRCLE)
                        .stateAt(clamp01(t / 1.6))
                val b = FrameBuilder()
                b.rect(box, Paint(Rgba.fromHex("#0A1128")))
                for (poly in state.clipPolygons) {
                    b.clip(poly)
                    b.rect(box, Paint(Rgba.fromHex("#FFC300")))
                    b.restore()
                }
                b.addAll(state.decoration)
                b.build(t, "transition")
            },
            MotionPreset(
                "card-flip",
                26,
                "Flip 2.5D con barrido de luz",
                MotionCategory.TRANSITIONS,
                "scaleX=cos, sombreado y sweep",
                2.2,
            ) { t, box ->
                CardFlipEngine(box.inset(46.0, 130.0)).frameAt(
                    t,
                    clamp01(t / 2.2),
                    Rgba.fromHex("#4361EE"),
                    Rgba.fromHex("#F72585"),
                    frontLabel = "ANTES",
                    backLabel = "DESPUÉS",
                )
            },
            MotionPreset(
                "ring-tunnel",
                27,
                "Túnel de anillos",
                MotionCategory.TRANSITIONS,
                "Anillos hacia cámara con perspectiva",
                4.0,
            ) { t, box ->
                RingTunnelEngine(box.center, minOf(box.width, box.height) * 0.62).frameAt(t)
            },
            MotionPreset(
                "starfield",
                27,
                "Starfield warp",
                MotionCategory.TRANSITIONS,
                "Estrellas radiales con estela",
                4.0,
            ) { t, box -> StarfieldEngine(box).frameAt(t) },
            MotionPreset(
                "theme-morph",
                28,
                "Cambio de tema pleno",
                MotionCategory.TRANSITIONS,
                "Forma que expande el nuevo tema",
                2.4,
            ) { t, box ->
                ThemeMorphEngine(
                    box,
                    Rgba.fromHex("#0A1128"),
                    Rgba.fromHex("#FFC300"),
                    Vec2(box.right - 44.0, box.top + 64.0),
                    shape = ThemeMorphEngine.Shape.BLOB,
                ).frameAt(t, clamp01(t / 2.4))
            },
            MotionPreset(
                "shape-morph",
                28,
                "Morph de siluetas",
                MotionCategory.TRANSITIONS,
                "Resampleo + alineación cíclica",
                2.6,
            ) { t, box ->
                val circle = PathMath.circlePoints(box.center, 84.0, 64)
                val star = PathMath.star(box.center, 96.0, 44.0, 5, -PI / 2.0)
                ShapeMorph.frameAt(
                    t,
                    circle,
                    star,
                    pingPong(t / 2.6),
                    Rgba.fromHex("#4CC9F0"),
                    Rgba.fromHex("#FFC300"),
                )
            },
            // ---- Idea 29-32 icons/styles ----
            MotionPreset(
                "icon-draw",
                29,
                "Ícono dibujado animado",
                MotionCategory.ICONS_STYLES,
                "Draw-on + pop, sin assets",
                2.0,
            ) { t, box ->
                AnimatedIcon(IconSet.ROCKET, box.center, size = 150.0).frameAt(t)
            },
            MotionPreset(
                "icon-grid",
                29,
                "Grilla de íconos",
                MotionCategory.ICONS_STYLES,
                "Entrada escalonada de features",
                2.6,
            ) { t, box ->
                iconGridFrame(
                    listOf(
                        IconSet.TARGET,
                        IconSet.ZAP,
                        IconSet.BOOK,
                        IconSet.CHART,
                        IconSet.HEART,
                        IconSet.BELL,
                        IconSet.CLOCK,
                        IconSet.STAR,
                        IconSet.FLAME,
                    ),
                    box.inset(24.0, 110.0),
                    columns = 3,
                    t = t,
                )
            },
            MotionPreset(
                "chalkboard",
                30,
                "Pizarrón chalk",
                MotionCategory.ICONS_STYLES,
                "Trazo de tiza con polvo y boil",
                2.6,
            ) { t, box -> chalkboardFrame(box.inset(14.0, 90.0), "Idea clave", t) },
            MotionPreset(
                "comic-panel",
                30,
                "Panel cómic",
                MotionCategory.ICONS_STYLES,
                "Speed lines + burst",
                2.4,
            ) { t, box -> comicPanelFrame(box.inset(18.0, 100.0), t, burstText = "¡BOOM!") },
            MotionPreset(
                "iso-bars",
                31,
                "Barras isométricas",
                MotionCategory.ICONS_STYLES,
                "Proyección iso + 3 tonos",
                2.6,
            ) { t, box ->
                IsoSceneEngine
                    .bars(
                        demoData(),
                        Vec2(box.left + 44.0, box.center.y + 70.0),
                    ).frameAt(t)
            },
            MotionPreset(
                "iso-city",
                31,
                "Ciudad isométrica",
                MotionCategory.ICONS_STYLES,
                "Edificios sembrados con ventanas",
                3.2,
            ) { t, box ->
                IsoSceneEngine.cityFrame(Vec2(box.center.x, box.top + 150.0), t)
            },
            MotionPreset(
                "presenter",
                32,
                "Presentador vectorial",
                MotionCategory.ICONS_STYLES,
                "Pivotes, gestos y expresiones",
                4.0,
            ) { t, box ->
                PresenterEngine(box.center, height = 300.0).frameAt(
                    t,
                    Gesture.WAVE,
                    Expression.HAPPY,
                    talkAmount = 0.5,
                )
            },
            // ---- Idea 33-36 effects ----
            MotionPreset(
                "glitch",
                33,
                "Glitch RGB",
                MotionCategory.EFFECTS,
                "Slices sembrados + scanlines",
                3.0,
            ) { t, box ->
                val scene =
                    HeadlineEngine(
                        "SIN MIEDO",
                        box.inset(20.0, 170.0),
                        fontSize = 46.0,
                    ).frameAt(10.0)
                GlitchEngine(box).frameAt(scene, t, intensity = 0.85)
            },
            MotionPreset(
                "spotlight",
                34,
                "Spotlight seguidor",
                MotionCategory.EFFECTS,
                "Foco suave entre objetivos",
                4.0,
            ) { t, box ->
                val scene =
                    iconGridFrame(
                        IconSet.ALL.take(9),
                        box.inset(24.0, 90.0),
                        3,
                        t = 10.0,
                    )
                val engine = SpotlightEngine(box, radius = 78.0)
                val center =
                    engine.centerAt(
                        listOf(
                            Vec2(box.left + 60.0, box.top + 150.0),
                            Vec2(box.center.x, box.center.y),
                            Vec2(box.right - 60.0, box.bottom - 150.0),
                        ),
                        t,
                    )
                MotionFrame(t, engine.apply(scene.commands, center, t), "spotlight")
            },
            MotionPreset(
                "magnifier",
                34,
                "Lupa",
                MotionCategory.EFFECTS,
                "Escena ampliada dentro del lente",
                5.0,
            ) { t, box ->
                val scene = BarChartEngine(demoData(), box.inset(44.0, 130.0)).frameAt(10.0)
                val engine = MagnifierEngine()
                MotionFrame(
                    t,
                    engine.apply(scene.commands, engine.scanCenter(box, t)),
                    "magnifier",
                )
            },
            MotionPreset(
                "skeleton",
                35,
                "Skeleton shimmer",
                MotionCategory.EFFECTS,
                "Placeholder con brillo viajero",
                3.0,
            ) { t, box -> SkeletonEngine(box.inset(22.0, 90.0)).frameAt(t) },
            MotionPreset(
                "split-flap",
                36,
                "Split-flap mecánico",
                MotionCategory.EFFECTS,
                "Dígitos que voltean como aeropuerto",
                2.6,
            ) { t, box ->
                SplitFlapEngine(box.center).counterFrame(128, 2048, t, duration = 2.2)
            },
            MotionPreset(
                "odometer",
                36,
                "Odómetro",
                MotionCategory.EFFECTS,
                "Ruedas de dígitos continuas",
                3.0,
            ) { t, box ->
                OdometerEngine(box.center).frameAt(
                    Easing.OUT_EXPO.apply(clamp01(t / 3.0)) * 98765.0,
                    digits = 5,
                    t = t,
                )
            },
            // ---- Idea 37 software 3D ----
            MotionPreset(
                "turntable-cube",
                37,
                "Cubo 3D software",
                MotionCategory.SOFTWARE_3D,
                "Painter + Lambert, sin GPU",
                5.0,
            ) { t, box ->
                turntableFrame(
                    MeshFactory.cube(1.7).withFaceColors(ChartStyle().palette),
                    box,
                    t,
                )
            },
            MotionPreset(
                "turntable-torus",
                37,
                "Toro 3D software",
                MotionCategory.SOFTWARE_3D,
                "Malla paramétrica sombreada",
                5.0,
            ) { t, box ->
                turntableFrame(MeshFactory.torus(1.05, 0.42), box, t, Rgba.fromHex("#F72585"))
            },
            MotionPreset(
                "terrain-3d",
                37,
                "Terreno low-poly",
                MotionCategory.SOFTWARE_3D,
                "Ruido sembrado coloreado por altura",
                6.0,
            ) { t, box -> terrainFrame(box, t) },
            MotionPreset(
                "extruded-word",
                37,
                "Palabra extruida 3D",
                MotionCategory.SOFTWARE_3D,
                "Voxels de fuente bitmap en 3D",
                5.0,
            ) { t, box ->
                turntableFrame(
                    MeshFactory.extrudedWord("HAZLO"),
                    box,
                    t,
                    Rgba.fromHex("#FFC300"),
                    spinSpeed = 0.55,
                )
            },
            // ---- Idea 39 text codec (visual preview) ----
            MotionPreset(
                "codec-waveform",
                39,
                "Códec de texto: waveform",
                MotionCategory.TEXT_CODEC,
                "Preview de audio codificado en texto",
                3.0,
            ) { t, box ->
                val tone =
                    DoubleArray(22050) { i ->
                        val time = i / 22050.0
                        kotlin.math.sin(TAU * 440.0 * time) * 0.6 *
                            envelope(time, 0.05, 0.2)
                    }
                val encoded = TextCodecEncoder().encode(tone)
                val decoded = TextCodecDecoder().decode(encoded)
                waveformFrame(decoded, box.inset(18.0, 170.0), t, playhead = clamp01(t / 3.0))
            },
            // ---- Idea 41 math drawing ----
            MotionPreset(
                "fourier-heart",
                41,
                "Epíciclos de Fourier",
                MotionCategory.MATH_DRAWING,
                "Contorno reconstruido por DFT",
                5.0,
            ) { t, box ->
                val outline = FourierDrawing.heartOutline(box.center, 96.0)
                val drawing = FourierDrawing.fromOutline(outline, box.center, maxTerms = 42)
                drawing.frameAt(t, wrap01(t / 5.0))
            },
            MotionPreset(
                "sdf-blobs",
                41,
                "SDF smooth-min",
                MotionCategory.MATH_DRAWING,
                "Gotas que se fusionan (marching squares)",
                5.0,
            ) { t, box ->
                val engine = SdfSceneEngine(box.inset(10.0, 40.0), 60, 80)
                engine.frameAt(t, engine.blobsAt(t))
            },
            MotionPreset(
                "voronoi",
                41,
                "Voronoi animado",
                MotionCategory.MATH_DRAWING,
                "Celdas exactas por clipping",
                5.0,
            ) { t, box ->
                Voronoi.frameAt(
                    Voronoi.animatedSites(box.inset(12.0, 50.0), 16, t),
                    box.inset(12.0, 50.0),
                    t,
                )
            },
            MotionPreset(
                "l-system-plant",
                41,
                "L-system planta",
                MotionCategory.MATH_DRAWING,
                "Reescritura + tortuga",
                4.0,
            ) { t, box ->
                LSystem.PLANT.frameAt(
                    box.inset(24.0, 60.0),
                    iterations = 5,
                    phase = clamp01(t / 3.4),
                    t = t,
                )
            },
            MotionPreset(
                "superformula",
                41,
                "Superfórmula",
                MotionCategory.MATH_DRAWING,
                "Parámetros que mutan en el tiempo",
                6.0,
            ) { t, box -> superformulaMorphFrame(box.center, 88.0, t) },
            MotionPreset(
                "stipple",
                41,
                "Punteado desde imagen",
                MotionCategory.MATH_DRAWING,
                "Stippling ponderado + Lloyd",
                4.0,
            ) { t, box ->
                Stippling.frameAt(
                    GrayscaleGrid.demoPortrait(),
                    box.inset(30.0, 80.0),
                    t,
                    phase = clamp01(t / 3.2),
                    count = 650,
                )
            },
            // ---- Idea 42 stick figure ----
            MotionPreset(
                "stick-walk",
                42,
                "Stick figure caminando",
                MotionCategory.STICK_FIGURE,
                "Locomoción IK + boil de lápiz",
                5.0,
            ) { t, box ->
                val groundY = box.bottom - 90.0
                val b = FrameBuilder()
                b.addAll(StickEnvironment.groundLine(box, groundY, t))
                val figure = StickFigureEngine(StickParams(height = 190.0))
                b.addAll(
                    figure
                        .frameAt(
                            t,
                            box.center.x,
                            groundY,
                            Locomotion.WALK,
                            expression = Expression.HAPPY,
                        ).commands,
                )
                b.build(t, "stick-walk")
            },
            MotionPreset(
                "stick-scene",
                42,
                "Escena stick completa",
                MotionCategory.STICK_FIGURE,
                "Casa, árbol, sol y caminata",
                9.0,
            ) { t, box -> StickEnvironment.sceneFrame(box, t) },
            MotionPreset(
                "stick-ragdoll",
                42,
                "Ragdoll verlet",
                MotionCategory.STICK_FIGURE,
                "Caída con constraints determinista",
                3.0,
            ) { t, box ->
                val groundY = box.bottom - 80.0
                val b = FrameBuilder()
                b.addAll(StickEnvironment.groundLine(box, groundY, t))
                b.addAll(
                    RagdollEngine(groundY, height = 170.0)
                        .frameAt(t, box.center.x, box.top + 170.0)
                        .commands,
                )
                b.build(t, "stick-ragdoll")
            },
        )

    fun byId(id: String): MotionPreset? = ALL.firstOrNull { it.id == id }

    fun byIdea(idea: Int): List<MotionPreset> = ALL.filter { it.idea == idea }

    fun byCategory(category: MotionCategory): List<MotionPreset> = ALL.filter { it.category == category }

    /** Ideas covered by at least one preset (38 shipped earlier, excluded). */
    fun coveredIdeas(): Set<Int> = ALL.map { it.idea }.toSet()

    fun validate(): List<String> {
        val problems = ArrayList<String>()
        val ids = ALL.map { it.id }
        if (ids.size != ids.distinct().size) problems.add("duplicate preset ids")
        for (preset in ALL) {
            if (preset.defaultDurationSeconds <= 0.0) {
                problems.add("${preset.id}: non-positive duration")
            }
            if (preset.title.isBlank() || preset.description.isBlank()) {
                problems.add("${preset.id}: blank title/description")
            }
        }
        return problems
    }
}

/** Audio-lab presets (idea 40): short deterministic renders by id. */
data class AudioPreset(
    val id: String,
    val title: String,
    val description: String,
    val render: () -> DoubleArray,
)

object AudioPresetCatalog {
    val ALL: List<AudioPreset> =
        listOf(
            AudioPreset("formant-voice", "Voz formante", "TTS robótico por formantes") {
                FormantVoice(VoiceParams.NARRATOR).synthesize("hacé lo que importa hoy")
            },
            AudioPreset("whisper", "Susurro", "Ruido por formantes") {
                FormantVoice(VoiceParams.WHISPER).synthesize("un secreto chico")
            },
            AudioPreset("choir", "Coro de formantes", "Voces detunadas en acorde") {
                FormantVoice().choir('a', listOf(57, 60, 64, 69), 2.6)
            },
            AudioPreset("karplus", "Cuerda Karplus-Strong", "Pluck físico") {
                Instruments.karplusStrong(220.0, 1.6)
            },
            AudioPreset("bell", "Campana aditiva", "Parciales inarmónicos") {
                Instruments.bell(523.25, 2.4)
            },
            AudioPreset("drum-loop", "Loop de batería", "Kit sintetizado con swing") {
                renderDrumPattern(DrumPattern.BOOM_BAP, bars = 2)
            },
            AudioPreset("generative", "Música generativa", "Progresión sembrada completa") {
                renderGenerativeMusic(GenerativeConfig(bars = 2))
            },
            AudioPreset("rain", "Lluvia procedural", "Foley de lluvia") {
                Foley.rain(3.0)
            },
            AudioPreset("thunder", "Trueno procedural", "Foley de trueno") {
                Foley.thunder()
            },
            AudioPreset("sonify", "Sonificación de datos", "Valores a contorno de pitch") {
                sonify(listOf(12.0, 30.0, 24.0, 52.0, 88.0, 64.0), 2.6)
            },
            AudioPreset("morse", "Morse", "Código morse audible") {
                morseAudio("HAZLO")
            },
            AudioPreset("dtmf", "DTMF", "Tonos de teclado") {
                dtmfSequence("12345")
            },
        )

    fun byId(id: String): AudioPreset? = ALL.firstOrNull { it.id == id }
}
