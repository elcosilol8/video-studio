package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.BlendMode
import com.rotalex.videostudio.core.engine.raster.Transform

/**
 * Typed factories for every layer kind. They fill schema props correctly so
 * callers never hand-assemble prop maps; validation stays the safety net.
 * Positions are parent-space translations of the layer origin.
 */
object Layers {
    private fun at(
        x: Double,
        y: Double,
    ): Transform = Transform.translate(x, y)

    /** Group container. */
    fun group(
        id: String,
        name: String,
        children: List<Layer>,
        x: Double = 0.0,
        y: Double = 0.0,
    ): Layer = Layer(LayerId(id), LayerKind.Group, name, transform = at(x, y), children = children)

    /** Null object (transform parent). */
    fun nullObject(
        id: String,
        name: String,
        children: List<Layer> = emptyList(),
        x: Double = 0.0,
        y: Double = 0.0,
    ): Layer = Layer(LayerId(id), LayerKind.NullObject, name, transform = at(x, y), children = children)

    /** Card panel; children render inside, offset by padding at compose time. */
    fun card(
        id: String,
        name: String,
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        fill: ArgbColor = ArgbColor.rgb(24, 34, 64),
        cornerRadius: Double = 20.0,
        strokeWidth: Double = 0.0,
        strokeColor: ArgbColor = ArgbColor.WHITE,
        padding: Double = 24.0,
        children: List<Layer> = emptyList(),
        shadow: Boolean = true,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Card,
            name,
            transform = at(x, y),
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "cornerRadius" to LayerValue.Num(cornerRadius),
                    "fill" to LayerValue.Col(fill),
                    "strokeWidth" to LayerValue.Num(strokeWidth),
                    "strokeColor" to LayerValue.Col(strokeColor),
                    "padding" to LayerValue.Num(padding),
                ),
            children = children,
            effects = if (shadow) listOf(EffectInstance.dropShadow("$id-shadow")) else emptyList(),
        )

    /** Text block; origin is the first baseline start (align adjusts). */
    fun text(
        id: String,
        name: String,
        text: String,
        x: Double,
        y: Double,
        fontSize: Double = 40.0,
        color: ArgbColor = ArgbColor.WHITE,
        maxWidth: Double = 0.0,
        maxLines: Int = 0,
        align: String = "left",
        weight: String = "regular",
        fontFamily: String = "sans-serif",
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Text,
            name,
            transform = at(x, y),
            props =
                mapOf(
                    "text" to LayerValue.Str(text),
                    "fontSize" to LayerValue.Num(fontSize),
                    "color" to LayerValue.Col(color),
                    "maxWidth" to LayerValue.Num(maxWidth),
                    "maxLines" to LayerValue.Num(maxLines.toDouble()),
                    "align" to LayerValue.Str(align),
                    "weight" to LayerValue.Str(weight),
                    "fontFamily" to LayerValue.Str(fontFamily),
                ),
        )

    /** Caption band centered by caller positioning. */
    fun caption(
        id: String,
        text: String,
        x: Double,
        y: Double,
        width: Double,
        fontSize: Double = 38.0,
        color: ArgbColor = ArgbColor.WHITE,
        background: ArgbColor = ArgbColor.rgba(0, 0, 0, 170),
        padding: Double = 18.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Caption,
            "Caption $id",
            transform = at(x, y),
            props =
                mapOf(
                    "text" to LayerValue.Str(text),
                    "fontSize" to LayerValue.Num(fontSize),
                    "color" to LayerValue.Col(color),
                    "background" to LayerValue.Col(background),
                    "width" to LayerValue.Num(width),
                    "padding" to LayerValue.Num(padding),
                ),
        )

    /** Image layer referencing [sourceId] resolved at compose time. */
    fun image(
        id: String,
        name: String,
        sourceId: String,
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        fit: String = "cover",
        cornerRadius: Double = 0.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Image,
            name,
            transform = at(x, y),
            props =
                mapOf(
                    "sourceId" to LayerValue.Str(sourceId),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "fit" to LayerValue.Str(fit),
                    "cornerRadius" to LayerValue.Num(cornerRadius),
                ),
        )

    /** Video layer placeholder. */
    fun video(
        id: String,
        name: String,
        sourceId: String,
        width: Double,
        height: Double,
        fit: String = "cover",
        volume: Double = 1.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Video,
            name,
            props =
                mapOf(
                    "sourceId" to LayerValue.Str(sourceId),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "fit" to LayerValue.Str(fit),
                    "volume" to LayerValue.Num(volume),
                ),
        )

    /** Vector shape. */
    fun shape(
        id: String,
        name: String,
        shape: String,
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        fill: ArgbColor = ArgbColor.WHITE,
        strokeWidth: Double = 0.0,
        strokeColor: ArgbColor = ArgbColor.BLACK,
        cornerRadius: Double = 0.0,
        sides: Int = 5,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Shape,
            name,
            transform = at(x, y),
            props =
                mapOf(
                    "shape" to LayerValue.Str(shape),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "fill" to LayerValue.Col(fill),
                    "strokeWidth" to LayerValue.Num(strokeWidth),
                    "strokeColor" to LayerValue.Col(strokeColor),
                    "cornerRadius" to LayerValue.Num(cornerRadius),
                    "sides" to LayerValue.Num(sides.toDouble()),
                ),
        )

    /** Full-canvas solid background. */
    fun solid(
        id: String,
        name: String,
        width: Double,
        height: Double,
        color: ArgbColor,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Solid,
            name,
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "color" to LayerValue.Col(color),
                ),
        )

    /** Gradient background. */
    fun gradient(
        id: String,
        name: String,
        width: Double,
        height: Double,
        colors: List<ArgbColor>,
        gradientKind: String = "linear",
        angle: Double = 90.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Gradient,
            name,
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "gradientKind" to LayerValue.Str(gradientKind),
                    "colors" to LayerValue.ColList(colors),
                    "angle" to LayerValue.Num(angle),
                ),
        )

    /** Procedural pattern background. */
    fun pattern(
        id: String,
        name: String,
        width: Double,
        height: Double,
        pattern: String = "dots",
        cellSize: Double = 48.0,
        colorA: ArgbColor = ArgbColor.rgb(10, 17, 40),
        colorB: ArgbColor = ArgbColor.rgb(76, 201, 240),
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Pattern,
            name,
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "pattern" to LayerValue.Str(pattern),
                    "cellSize" to LayerValue.Num(cellSize),
                    "colorA" to LayerValue.Col(colorA),
                    "colorB" to LayerValue.Col(colorB),
                ),
        )

    /** Seeded particle field. */
    fun particles(
        id: String,
        name: String,
        width: Double,
        height: Double,
        count: Int = 60,
        seed: Long = 42L,
        size: Double = 6.0,
        color: ArgbColor = ArgbColor.WHITE,
        speed: Double = 1.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Particle,
            name,
            props =
                mapOf(
                    "count" to LayerValue.Num(count.toDouble()),
                    "seed" to LayerValue.Num(seed.toDouble()),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "size" to LayerValue.Num(size),
                    "color" to LayerValue.Col(color),
                    "speed" to LayerValue.Num(speed),
                ),
        )

    /** Adjustment layer carrying backdrop effects. */
    fun adjustment(
        id: String,
        name: String,
        effects: List<EffectInstance>,
    ): Layer = Layer(LayerId(id), LayerKind.Adjustment, name, effects = effects)

    /** Bar/line chart. */
    fun chart(
        id: String,
        name: String,
        values: List<Double>,
        x: Double,
        y: Double,
        width: Double = 800.0,
        height: Double = 480.0,
        chartKind: String = "bar",
        color: ArgbColor = ArgbColor.rgb(76, 201, 240),
        labels: List<String> = emptyList(),
        showValues: Boolean = true,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Chart,
            name,
            transform = at(x, y),
            props =
                mapOf(
                    "values" to LayerValue.NumList(values),
                    "labels" to LayerValue.StrList(labels),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "chartKind" to LayerValue.Str(chartKind),
                    "color" to LayerValue.Col(color),
                    "showValues" to LayerValue.Bool(showValues),
                ),
        )

    /** Named icon. */
    fun icon(
        id: String,
        icon: String,
        x: Double,
        y: Double,
        size: Double = 64.0,
        color: ArgbColor = ArgbColor.WHITE,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Icon,
            "Icon $icon",
            transform = at(x, y),
            props =
                mapOf(
                    "icon" to LayerValue.Str(icon),
                    "size" to LayerValue.Num(size),
                    "color" to LayerValue.Col(color),
                ),
        )

    /** Divider rule. */
    fun divider(
        id: String,
        x: Double,
        y: Double,
        length: Double,
        thickness: Double = 2.0,
        color: ArgbColor = ArgbColor.GRAY,
        vertical: Boolean = false,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Divider,
            "Divider $id",
            transform = at(x, y),
            props =
                mapOf(
                    "length" to LayerValue.Num(length),
                    "thickness" to LayerValue.Num(thickness),
                    "color" to LayerValue.Col(color),
                    "vertical" to LayerValue.Bool(vertical),
                ),
        )

    /** Progress bar. */
    fun progressBar(
        id: String,
        x: Double,
        y: Double,
        width: Double,
        fraction: Double,
        height: Double = 16.0,
        trackColor: ArgbColor = ArgbColor.rgb(51, 51, 51),
        fillColor: ArgbColor = ArgbColor.rgb(255, 195, 0),
        cornerRadius: Double = 8.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.ProgressBar,
            "Progress $id",
            transform = at(x, y),
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "fraction" to LayerValue.Num(fraction.coerceIn(0.0, 1.0)),
                    "trackColor" to LayerValue.Col(trackColor),
                    "fillColor" to LayerValue.Col(fillColor),
                    "cornerRadius" to LayerValue.Num(cornerRadius),
                ),
        )

    /** Lower-third band with children. */
    fun lowerThird(
        id: String,
        x: Double,
        y: Double,
        width: Double = 760.0,
        height: Double = 140.0,
        fill: ArgbColor = ArgbColor.rgba(10, 17, 40, 221),
        accent: ArgbColor = ArgbColor.rgb(255, 195, 0),
        children: List<Layer> = emptyList(),
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.LowerThird,
            "Lower third $id",
            transform = at(x, y),
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "fill" to LayerValue.Col(fill),
                    "accent" to LayerValue.Col(accent),
                    "cornerRadius" to LayerValue.Num(12.0),
                ),
            children = children,
        )

    /** Pill badge. */
    fun badge(
        id: String,
        text: String,
        x: Double,
        y: Double,
        fontSize: Double = 28.0,
        color: ArgbColor = ArgbColor.rgb(10, 17, 40),
        background: ArgbColor = ArgbColor.rgb(255, 195, 0),
        padding: Double = 18.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Badge,
            "Badge $text",
            transform = at(x, y),
            props =
                mapOf(
                    "text" to LayerValue.Str(text),
                    "fontSize" to LayerValue.Num(fontSize),
                    "color" to LayerValue.Col(color),
                    "background" to LayerValue.Col(background),
                    "padding" to LayerValue.Num(padding),
                ),
        )

    /** Precomp reference. */
    fun precomp(
        id: String,
        name: String,
        sceneId: String,
        children: List<Layer> = emptyList(),
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Precomp,
            name,
            props =
                mapOf(
                    "sceneId" to LayerValue.Str(sceneId),
                    "timeOffset" to LayerValue.Num(0.0),
                ),
            children = children,
        )

    /** Radial light overlay. */
    fun light(
        id: String,
        x: Double,
        y: Double,
        radius: Double,
        color: ArgbColor = ArgbColor.rgb(255, 233, 168),
        intensity: Double = 0.6,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Light,
            "Light $id",
            transform = at(x, y),
            blendMode = BlendMode.Screen,
            props =
                mapOf(
                    "radius" to LayerValue.Num(radius),
                    "color" to LayerValue.Col(color),
                    "intensity" to LayerValue.Num(intensity),
                ),
        )

    /** Mask source layer. */
    fun maskLayer(
        id: String,
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        cornerRadius: Double = 0.0,
        feather: Double = 0.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.MaskLayer,
            "Mask $id",
            transform = at(x, y),
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "cornerRadius" to LayerValue.Num(cornerRadius),
                    "feather" to LayerValue.Num(feather),
                ),
        )

    /** Camera (parallax parent data). */
    fun camera(
        id: String,
        zoom: Double = 1.0,
        focalLength: Double = 1000.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Camera,
            "Camera $id",
            props =
                mapOf(
                    "zoom" to LayerValue.Num(zoom),
                    "focalLength" to LayerValue.Num(focalLength),
                ),
        )

    /** Shader program layer. */
    fun shader(
        id: String,
        program: String,
        width: Double,
        height: Double,
        seed: Long = 0L,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Shader,
            "Shader $program",
            props =
                mapOf(
                    "program" to LayerValue.Str(program),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "seed" to LayerValue.Num(seed.toDouble()),
                ),
        )

    /** Audio visualizer. */
    fun audioVisualizer(
        id: String,
        sourceId: String,
        x: Double,
        y: Double,
        width: Double = 900.0,
        height: Double = 240.0,
        bars: Int = 32,
        color: ArgbColor = ArgbColor.rgb(76, 201, 240),
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.AudioVisualizer,
            "Visualizer $id",
            transform = at(x, y),
            props =
                mapOf(
                    "sourceId" to LayerValue.Str(sourceId),
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                    "bars" to LayerValue.Num(bars.toDouble()),
                    "color" to LayerValue.Col(color),
                ),
        )

    /** Guide (never exported). */
    fun guide(
        id: String,
        width: Double,
        height: Double,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Guide,
            "Guide $id",
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                ),
        )

    /** Layout spacer. */
    fun spacer(
        id: String,
        width: Double = 0.0,
        height: Double = 24.0,
    ): Layer =
        Layer(
            LayerId(id),
            LayerKind.Spacer,
            "Spacer $id",
            props =
                mapOf(
                    "width" to LayerValue.Num(width),
                    "height" to LayerValue.Num(height),
                ),
        )
}

/** Preset scenes demonstrating composition of the taxonomy. */
object ScenePresets {
    /** Title card Reel: gradient bg, particles, card with title/body, badge. */
    fun titleCard(
        title: String,
        body: String,
        badgeText: String,
    ): Scene {
        val navy = ArgbColor.rgb(10, 17, 40)
        val amber = ArgbColor.rgb(255, 195, 0)
        val cyan = ArgbColor.rgb(76, 201, 240)
        return Scene.reel("title-card", "Title card").copy(
            background = navy,
            layers =
                listOf(
                    Layers.gradient("bg", "Background", 1080.0, 1920.0, listOf(navy, ArgbColor.rgb(18, 32, 72))),
                    Layers.particles("stars", "Stars", 1080.0, 1920.0, count = 70, color = cyan),
                    Layers.card(
                        "card",
                        "Main card",
                        90.0,
                        560.0,
                        900.0,
                        720.0,
                        children =
                            listOf(
                                Layers.text(
                                    "title",
                                    "Title",
                                    title,
                                    0.0,
                                    90.0,
                                    fontSize = 72.0,
                                    weight = "black",
                                    maxWidth = 820.0,
                                    maxLines = 3,
                                ),
                                Layers.divider("rule", 0.0, 330.0, 180.0, 6.0, amber),
                                Layers.text(
                                    "body",
                                    "Body",
                                    body,
                                    0.0,
                                    420.0,
                                    fontSize = 40.0,
                                    maxWidth = 820.0,
                                    maxLines = 5,
                                ),
                            ),
                    ),
                    Layers.badge("badge", badgeText, 90.0, 420.0),
                    Layers.progressBar("progress", 90.0, 1780.0, 900.0, 0.35),
                ),
        )
    }

    /** Chart scene with caption and adjustment saturation boost. */
    fun chartScene(
        values: List<Double>,
        labels: List<String>,
        caption: String,
    ): Scene {
        val navy = ArgbColor.rgb(10, 17, 40)
        return Scene.reel("chart", "Chart").copy(
            background = navy,
            layers =
                listOf(
                    Layers.solid("bg", "Background", 1080.0, 1920.0, navy),
                    Layers.text(
                        "heading",
                        "Heading",
                        "RESULTADOS",
                        90.0,
                        260.0,
                        fontSize = 64.0,
                        weight = "bold",
                    ),
                    Layers.chart("chart", "Chart", values, 90.0, 420.0, labels = labels),
                    Layers.caption("caption", caption, 90.0, 1560.0, 900.0),
                    Layers.adjustment(
                        "grade",
                        "Grade",
                        listOf(EffectInstance.saturation("sat", 1.15)),
                    ),
                ),
        )
    }

    /** Lower-third over a pattern background. */
    fun lowerThirdScene(
        name: String,
        role: String,
    ): Scene =
        Scene.landscape("lower-third", "Lower third").copy(
            layers =
                listOf(
                    Layers.pattern("bg", "Pattern", 1920.0, 1080.0),
                    Layers.lowerThird(
                        "lt",
                        120.0,
                        820.0,
                        children =
                            listOf(
                                Layers.text("name", "Name", name, 36.0, 62.0, fontSize = 46.0, weight = "bold"),
                                Layers.text(
                                    "role",
                                    "Role",
                                    role,
                                    36.0,
                                    112.0,
                                    fontSize = 32.0,
                                    color = ArgbColor.rgb(76, 201, 240),
                                ),
                            ),
                    ),
                ),
        )
}
