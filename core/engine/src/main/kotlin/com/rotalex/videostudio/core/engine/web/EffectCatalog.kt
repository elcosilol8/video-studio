package com.rotalex.videostudio.core.engine.web

/** Effect/transition catalog for the web editor (#91): ids, families, parameter
 *  schemas with ranges/defaults. The engine implements rendering; the UI builds
 *  controls and validates values from this catalog alone. */
data class EffectParam(
    val name: String,
    val min: Double,
    val max: Double,
    val defaultValue: Double,
    val animatable: Boolean = true,
) {
    fun clamp(value: Double): Double = value.coerceIn(min, max)

    fun isValid(value: Double): Boolean = value.isFinite() && value in min..max
}

data class EffectDef(
    val id: String,
    val family: String,
    val labelEs: String,
    val labelEn: String,
    val params: List<EffectParam>,
) {
    fun label(locale: String) = if (locale.startsWith("es")) labelEs else labelEn

    fun defaults(): Map<String, Double> = params.associate { it.name to it.defaultValue }

    /** Validates + clamps a value map; unknown params are reported, not dropped. */
    fun validate(values: Map<String, Double>): Pair<Map<String, Double>, List<String>> {
        val issues = mutableListOf<String>()
        val out = mutableMapOf<String, Double>()
        for ((name, value) in values) {
            val param = params.firstOrNull { it.name == name }
            if (param == null) {
                issues += "unknown param $name for $id"
            } else if (!value.isFinite()) {
                issues += "param $name is not finite"
            } else {
                out[name] = param.clamp(value)
            }
        }
        for (param in params) if (param.name !in out) out[param.name] = param.defaultValue
        return out to issues
    }

    fun toJson() =
        jsonObj {
            "id" to id
            "family" to family
            "labelEs" to labelEs
            "labelEn" to labelEn
            "params" to
                jsonArr(
                    params.map { p ->
                        jsonObj {
                            "name" to p.name
                            "min" to p.min
                            "max" to p.max
                            "default" to p.defaultValue
                            "animatable" to p.animatable
                        }
                    },
                )
        }
}

data class AppliedEffect(
    val effectId: String,
    val values: Map<String, Double>,
    val enabled: Boolean = true,
    val mix: Double = 1.0,
) {
    fun toJson() =
        jsonObj {
            "effectId" to effectId
            "enabled" to enabled
            "mix" to mix
            "values" to jsonObj { values.entries.sortedBy { it.key }.forEach { (k, v) -> k to v } }
        }
}

object EffectCatalog {
    val ALL: List<EffectDef> =
        listOf(
            EffectDef("brightness", "color", "Brillo", "Brightness", listOf(EffectParam("amount", -100.0, 100.0, 0.0))),
            EffectDef("contrast", "color", "Contraste", "Contrast", listOf(EffectParam("amount", -100.0, 100.0, 0.0))),
            EffectDef("saturation", "color", "Saturación", "Saturation", listOf(EffectParam("amount", -100.0, 200.0, 0.0))),
            EffectDef("hue-rotate", "color", "Rotación de tono", "Hue rotate", listOf(EffectParam("degrees", -180.0, 180.0, 0.0))),
            EffectDef("temperature", "color", "Temperatura", "Temperature", listOf(EffectParam("amount", -100.0, 100.0, 0.0))),
            EffectDef("tint", "color", "Matiz", "Tint", listOf(EffectParam("amount", -100.0, 100.0, 0.0))),
            EffectDef("vibrance", "color", "Vibración", "Vibrance", listOf(EffectParam("amount", -100.0, 100.0, 0.0))),
            EffectDef("sepia", "color", "Sepia", "Sepia", listOf(EffectParam("amount", 0.0, 100.0, 50.0))),
            EffectDef("grayscale", "color", "Escala de grises", "Grayscale", listOf(EffectParam("amount", 0.0, 100.0, 100.0))),
            EffectDef("invert", "color", "Invertir", "Invert", listOf(EffectParam("amount", 0.0, 100.0, 100.0))),
            EffectDef("posterize", "color", "Posterizar", "Posterize", listOf(EffectParam("levels", 2.0, 32.0, 6.0))),
            EffectDef("threshold", "color", "Umbral", "Threshold", listOf(EffectParam("level", 0.0, 100.0, 50.0))),
            EffectDef("duotone", "color", "Duotono", "Duotone", listOf(EffectParam("mix", 0.0, 100.0, 80.0))),
            EffectDef(
                "channel-mixer",
                "color",
                "Mezclador de canales",
                "Channel mixer",
                listOf(
                    EffectParam("red", 0.0, 200.0, 100.0),
                    EffectParam("green", 0.0, 200.0, 100.0),
                    EffectParam("blue", 0.0, 200.0, 100.0),
                ),
            ),
            EffectDef("lut", "color", "LUT", "LUT", listOf(EffectParam("intensity", 0.0, 100.0, 100.0))),
            EffectDef("gaussian-blur", "blur", "Desenfoque gaussiano", "Gaussian blur", listOf(EffectParam("radius", 0.0, 200.0, 20.0))),
            EffectDef(
                "motion-blur",
                "blur",
                "Desenfoque de movimiento",
                "Motion blur",
                listOf(EffectParam("angle", 0.0, 360.0, 0.0), EffectParam("distance", 0.0, 200.0, 40.0)),
            ),
            EffectDef("radial-blur", "blur", "Desenfoque radial", "Radial blur", listOf(EffectParam("amount", 0.0, 100.0, 30.0))),
            EffectDef(
                "tilt-shift",
                "blur",
                "Tilt-shift",
                "Tilt shift",
                listOf(EffectParam("focus", 0.0, 100.0, 50.0), EffectParam("blur", 0.0, 100.0, 40.0)),
            ),
            EffectDef("sharpen", "blur", "Enfocar", "Sharpen", listOf(EffectParam("amount", 0.0, 100.0, 40.0))),
            EffectDef("denoise", "blur", "Reducir ruido", "Denoise", listOf(EffectParam("amount", 0.0, 100.0, 30.0))),
            EffectDef("pixelate", "blur", "Pixelar", "Pixelate", listOf(EffectParam("size", 2.0, 128.0, 16.0))),
            EffectDef("mosaic", "blur", "Mosaico", "Mosaic", listOf(EffectParam("tiles", 2.0, 64.0, 12.0))),
            EffectDef(
                "wave",
                "distort",
                "Onda",
                "Wave",
                listOf(EffectParam("amplitude", 0.0, 100.0, 20.0), EffectParam("frequency", 1.0, 50.0, 8.0)),
            ),
            EffectDef(
                "ripple",
                "distort",
                "Ondulación",
                "Ripple",
                listOf(EffectParam("amplitude", 0.0, 100.0, 20.0), EffectParam("speed", 0.0, 100.0, 50.0)),
            ),
            EffectDef(
                "twirl",
                "distort",
                "Remolino",
                "Twirl",
                listOf(EffectParam("angle", -360.0, 360.0, 90.0), EffectParam("radius", 0.0, 100.0, 60.0)),
            ),
            EffectDef("fisheye", "distort", "Ojo de pez", "Fisheye", listOf(EffectParam("amount", -100.0, 100.0, 40.0))),
            EffectDef(
                "lens-distortion",
                "distort",
                "Distorsión de lente",
                "Lens distortion",
                listOf(EffectParam("amount", -100.0, 100.0, 20.0)),
            ),
            EffectDef("kaleidoscope", "distort", "Caleidoscopio", "Kaleidoscope", listOf(EffectParam("segments", 2.0, 24.0, 8.0))),
            EffectDef("mirror", "distort", "Espejo", "Mirror", listOf(EffectParam("angle", 0.0, 360.0, 0.0))),
            EffectDef(
                "bulge",
                "distort",
                "Abultamiento",
                "Bulge",
                listOf(EffectParam("amount", -100.0, 100.0, 40.0), EffectParam("radius", 0.0, 100.0, 50.0)),
            ),
            EffectDef("displacement", "distort", "Desplazamiento", "Displacement", listOf(EffectParam("amount", 0.0, 100.0, 30.0))),
            EffectDef(
                "glitch-rgb",
                "distort",
                "Glitch RGB",
                "RGB glitch",
                listOf(EffectParam("offset", 0.0, 64.0, 8.0), EffectParam("slices", 1.0, 64.0, 12.0)),
            ),
            EffectDef(
                "vignette",
                "stylize",
                "Viñeta",
                "Vignette",
                listOf(EffectParam("amount", 0.0, 100.0, 40.0), EffectParam("feather", 0.0, 100.0, 60.0)),
            ),
            EffectDef(
                "grain",
                "stylize",
                "Grano de película",
                "Film grain",
                listOf(EffectParam("amount", 0.0, 100.0, 25.0), EffectParam("size", 1.0, 8.0, 2.0)),
            ),
            EffectDef(
                "scanlines",
                "stylize",
                "Líneas de escaneo",
                "Scanlines",
                listOf(EffectParam("spacing", 2.0, 32.0, 6.0), EffectParam("opacity", 0.0, 100.0, 40.0)),
            ),
            EffectDef(
                "halftone",
                "stylize",
                "Semitono",
                "Halftone",
                listOf(EffectParam("dotSize", 2.0, 64.0, 12.0), EffectParam("angle", 0.0, 90.0, 45.0)),
            ),
            EffectDef("edge-detect", "stylize", "Detectar bordes", "Edge detect", listOf(EffectParam("strength", 0.0, 100.0, 60.0))),
            EffectDef("emboss", "stylize", "Relieve", "Emboss", listOf(EffectParam("strength", 0.0, 100.0, 50.0))),
            EffectDef(
                "glow",
                "stylize",
                "Resplandor",
                "Glow",
                listOf(EffectParam("radius", 0.0, 200.0, 40.0), EffectParam("intensity", 0.0, 100.0, 60.0)),
            ),
            EffectDef(
                "drop-shadow",
                "stylize",
                "Sombra",
                "Drop shadow",
                listOf(
                    EffectParam("offsetX", -200.0, 200.0, 8.0),
                    EffectParam("offsetY", -200.0, 200.0, 8.0),
                    EffectParam("blur", 0.0, 200.0, 24.0),
                ),
            ),
            EffectDef(
                "chromatic-aberration",
                "stylize",
                "Aberración cromática",
                "Chromatic aberration",
                listOf(EffectParam("offset", 0.0, 64.0, 6.0)),
            ),
            EffectDef("solarize", "stylize", "Solarizar", "Solarize", listOf(EffectParam("threshold", 0.0, 100.0, 50.0))),
            EffectDef("gain", "audio", "Ganancia", "Gain", listOf(EffectParam("db", -60.0, 24.0, 0.0))),
            EffectDef("normalize", "audio", "Normalizar", "Normalize", listOf(EffectParam("targetDb", -24.0, 0.0, -14.0))),
            EffectDef(
                "compressor",
                "audio",
                "Compresor",
                "Compressor",
                listOf(EffectParam("thresholdDb", -60.0, 0.0, -18.0), EffectParam("ratio", 1.0, 20.0, 4.0)),
            ),
            EffectDef("limiter", "audio", "Limitador", "Limiter", listOf(EffectParam("ceilingDb", -12.0, 0.0, -1.0))),
            EffectDef("eq-low", "audio", "EQ graves", "EQ low", listOf(EffectParam("db", -24.0, 24.0, 0.0))),
            EffectDef("eq-mid", "audio", "EQ medios", "EQ mid", listOf(EffectParam("db", -24.0, 24.0, 0.0))),
            EffectDef("eq-high", "audio", "EQ agudos", "EQ high", listOf(EffectParam("db", -24.0, 24.0, 0.0))),
            EffectDef(
                "reverb",
                "audio",
                "Reverberación",
                "Reverb",
                listOf(EffectParam("mix", 0.0, 100.0, 25.0), EffectParam("decayMs", 100.0, 8000.0, 1800.0)),
            ),
            EffectDef(
                "delay",
                "audio",
                "Eco",
                "Delay",
                listOf(EffectParam("timeMs", 10.0, 2000.0, 320.0), EffectParam("feedback", 0.0, 90.0, 35.0)),
            ),
            EffectDef("pitch", "audio", "Tono", "Pitch shift", listOf(EffectParam("semitones", -12.0, 12.0, 0.0))),
            EffectDef("denoise-audio", "audio", "Reducir ruido", "Audio denoise", listOf(EffectParam("amount", 0.0, 100.0, 40.0))),
            EffectDef(
                "ducking",
                "audio",
                "Ducking",
                "Ducking",
                listOf(EffectParam("amountDb", -24.0, 0.0, -9.0), EffectParam("attackMs", 1.0, 500.0, 40.0)),
            ),
            EffectDef("fade", "transition", "Fundido", "Fade", listOf(EffectParam("durationMs", 0.0, 3000.0, 500.0))),
            EffectDef(
                "cross-dissolve",
                "transition",
                "Disolución cruzada",
                "Cross dissolve",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 500.0)),
            ),
            EffectDef(
                "slide-left",
                "transition",
                "Deslizar izquierda",
                "Slide left",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 500.0)),
            ),
            EffectDef("slide-up", "transition", "Deslizar arriba", "Slide up", listOf(EffectParam("durationMs", 0.0, 3000.0, 500.0))),
            EffectDef(
                "zoom-in",
                "transition",
                "Zoom entrada",
                "Zoom in",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 600.0), EffectParam("scale", 100.0, 300.0, 160.0)),
            ),
            EffectDef(
                "zoom-out",
                "transition",
                "Zoom salida",
                "Zoom out",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 600.0), EffectParam("scale", 100.0, 300.0, 160.0)),
            ),
            EffectDef(
                "wipe",
                "transition",
                "Barrido",
                "Wipe",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 500.0), EffectParam("angle", 0.0, 360.0, 0.0)),
            ),
            EffectDef("iris", "transition", "Iris", "Iris", listOf(EffectParam("durationMs", 0.0, 3000.0, 600.0))),
            EffectDef(
                "spin",
                "transition",
                "Giro",
                "Spin",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 600.0), EffectParam("turns", 1.0, 4.0, 1.0)),
            ),
            EffectDef("flip", "transition", "Volteo", "Flip", listOf(EffectParam("durationMs", 0.0, 3000.0, 600.0))),
            EffectDef(
                "glitch-cut",
                "transition",
                "Corte glitch",
                "Glitch cut",
                listOf(EffectParam("durationMs", 0.0, 1000.0, 240.0), EffectParam("intensity", 0.0, 100.0, 60.0)),
            ),
            EffectDef(
                "whip-pan",
                "transition",
                "Whip pan",
                "Whip pan",
                listOf(EffectParam("durationMs", 0.0, 1500.0, 360.0), EffectParam("blur", 0.0, 100.0, 70.0)),
            ),
            EffectDef("morph", "transition", "Morph", "Morph", listOf(EffectParam("durationMs", 0.0, 3000.0, 800.0))),
            EffectDef(
                "dip-to-black",
                "transition",
                "Fundido a negro",
                "Dip to black",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 700.0)),
            ),
            EffectDef(
                "dip-to-color",
                "transition",
                "Fundido a color",
                "Dip to color",
                listOf(EffectParam("durationMs", 0.0, 3000.0, 700.0)),
            ),
            EffectDef("typewriter", "text", "Máquina de escribir", "Typewriter", listOf(EffectParam("charsPerSecond", 1.0, 60.0, 18.0))),
            EffectDef("karaoke", "text", "Karaoke", "Karaoke", listOf(EffectParam("highlightScale", 100.0, 160.0, 115.0))),
            EffectDef("word-pop", "text", "Palabra pop", "Word pop", listOf(EffectParam("scale", 100.0, 250.0, 140.0))),
            EffectDef("fade-words", "text", "Palabras con fundido", "Fade words", listOf(EffectParam("staggerMs", 0.0, 500.0, 90.0))),
            EffectDef("slide-lines", "text", "Líneas deslizantes", "Slide lines", listOf(EffectParam("distancePx", 0.0, 400.0, 80.0))),
            EffectDef("bounce-in", "text", "Rebote", "Bounce in", listOf(EffectParam("heightPx", 0.0, 400.0, 120.0))),
            EffectDef("glitch-text", "text", "Texto glitch", "Glitch text", listOf(EffectParam("intensity", 0.0, 100.0, 50.0))),
            EffectDef("neon-text", "text", "Texto neón", "Neon text", listOf(EffectParam("glow", 0.0, 100.0, 70.0))),
            EffectDef("outline-text", "text", "Texto con contorno", "Outline text", listOf(EffectParam("widthPx", 0.0, 24.0, 4.0))),
            EffectDef(
                "shadow-text",
                "text",
                "Texto con sombra",
                "Shadow text",
                listOf(EffectParam("offsetPx", 0.0, 64.0, 6.0), EffectParam("blurPx", 0.0, 64.0, 12.0)),
            ),
            EffectDef("count-up", "text", "Contador", "Count up", listOf(EffectParam("durationMs", 100.0, 10000.0, 1600.0))),
            EffectDef("scramble", "text", "Texto scramble", "Scramble text", listOf(EffectParam("durationMs", 100.0, 5000.0, 900.0))),
            EffectDef("gradient", "generate", "Degradado", "Gradient", listOf(EffectParam("angle", 0.0, 360.0, 45.0))),
            EffectDef(
                "noise",
                "generate",
                "Ruido",
                "Noise",
                listOf(EffectParam("scale", 1.0, 100.0, 24.0), EffectParam("octaves", 1.0, 8.0, 4.0)),
            ),
            EffectDef("checkerboard", "generate", "Tablero", "Checkerboard", listOf(EffectParam("sizePx", 4.0, 512.0, 64.0))),
            EffectDef(
                "grid",
                "generate",
                "Grilla",
                "Grid",
                listOf(EffectParam("spacingPx", 8.0, 512.0, 64.0), EffectParam("linePx", 1.0, 16.0, 2.0)),
            ),
            EffectDef(
                "particles",
                "generate",
                "Partículas",
                "Particles",
                listOf(EffectParam("count", 1.0, 5000.0, 300.0), EffectParam("speed", 0.0, 100.0, 40.0)),
            ),
            EffectDef(
                "stars",
                "generate",
                "Estrellas",
                "Starfield",
                listOf(EffectParam("count", 1.0, 5000.0, 500.0), EffectParam("speed", 0.0, 100.0, 30.0)),
            ),
            EffectDef(
                "waves-bg",
                "generate",
                "Ondas de fondo",
                "Wave background",
                listOf(EffectParam("amplitude", 0.0, 200.0, 60.0), EffectParam("frequency", 1.0, 50.0, 6.0)),
            ),
            EffectDef("solid", "generate", "Color sólido", "Solid color", listOf(EffectParam("opacity", 0.0, 100.0, 100.0))),
        )

    fun byId(id: String): EffectDef? = ALL.firstOrNull { it.id == id }

    fun families(): List<String> = ALL.map { it.family }.distinct()

    fun byFamily(family: String): List<EffectDef> = ALL.filter { it.family == family }

    fun search(
        query: String,
        locale: String = "es",
    ): List<EffectDef> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return ALL
        return ALL.filter {
            it.id.contains(q) ||
                it.label(locale).lowercase().contains(q) ||
                it.family.contains(q)
        }
    }

    fun appliedDefaults(effectId: String): AppliedEffect? = byId(effectId)?.let { AppliedEffect(it.id, it.defaults()) }
}
