package com.rotalex.videostudio.core.engine.web

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Inspector property system (#91): typed schemas per clip kind, value editing
 *  (scrub, step, parse with units), mixed values for multi-selection, reset,
 *  keyframe affordances, color handling. The UI renders controls from schema;
 *  all validation/conversion lives here and is tested. */

enum class PropertyType {
    NUMBER,
    PERCENT,
    DEGREES,
    PIXELS,
    DB,
    SECONDS,
    COLOR,
    BOOLEAN,
    ENUM,
    TEXT,
    FONT,
    EASING,
    POINT,
}

data class PropertySchema(
    val id: String,
    val labelEs: String,
    val labelEn: String,
    val type: PropertyType,
    val min: Double = Double.NEGATIVE_INFINITY,
    val max: Double = Double.POSITIVE_INFINITY,
    val step: Double = 1.0,
    val defaultValue: Double = 0.0,
    val animatable: Boolean = false,
    val options: List<String> = emptyList(),
    val group: String = "general",
    val decimals: Int = 0,
) {
    fun label(locale: String) = if (locale.startsWith("es")) labelEs else labelEn

    fun clamp(value: Double): Double = value.coerceIn(min, max)

    fun snapToStep(value: Double): Double {
        if (step <= 0) return clamp(value)
        val snapped = (value / step).roundToLong() * step
        return clamp(snapped)
    }

    fun format(
        value: Double,
        locale: String = "es",
    ): String {
        val num =
            "%.${decimals}f"
                .format(java.util.Locale.US, value)
                .let { if (locale.startsWith("es")) it.replace('.', ',') else it }
        return when (type) {
            PropertyType.PERCENT -> "$num%"
            PropertyType.DEGREES -> "$num°"
            PropertyType.PIXELS -> "${num}px"
            PropertyType.DB -> "$num dB"
            PropertyType.SECONDS -> "${num}s"
            else -> num
        }
    }

    /** Parses user text: units optional, comma or dot decimals, % means percent points. */
    fun parse(text: String): Double? {
        var t =
            text
                .trim()
                .lowercase()
                .removeSuffix("px")
                .removeSuffix("db")
                .removeSuffix("°")
                .removeSuffix("%")
                .removeSuffix("s")
                .trim()
                .replace(',', '.')
                .replace(" ", "")
        if (t.isEmpty()) return null
        val multiplier =
            when {
                t.endsWith("k") -> {
                    t = t.dropLast(1)
                    1000.0
                }
                else -> 1.0
            }
        val v = t.toDoubleOrNull() ?: return null
        return clamp(v * multiplier)
    }
}

object PropertyCatalog {
    val ALL: List<PropertySchema> =
        listOf(
            PropertySchema("opacity", "Opacidad", "Opacity", PropertyType.PERCENT, 0.0, 100.0, 1.0, 100.0, true, group = "transform"),
            PropertySchema(
                "positionX",
                "Posición X",
                "Position X",
                PropertyType.PIXELS,
                -4000.0,
                4000.0,
                1.0,
                0.0,
                true,
                group = "transform",
            ),
            PropertySchema(
                "positionY",
                "Posición Y",
                "Position Y",
                PropertyType.PIXELS,
                -4000.0,
                4000.0,
                1.0,
                0.0,
                true,
                group = "transform",
            ),
            PropertySchema("scale", "Escala", "Scale", PropertyType.PERCENT, 1.0, 1000.0, 1.0, 100.0, true, group = "transform"),
            PropertySchema("scaleX", "Escala X", "Scale X", PropertyType.PERCENT, 1.0, 1000.0, 1.0, 100.0, true, group = "transform"),
            PropertySchema("scaleY", "Escala Y", "Scale Y", PropertyType.PERCENT, 1.0, 1000.0, 1.0, 100.0, true, group = "transform"),
            PropertySchema(
                "rotation",
                "Rotación",
                "Rotation",
                PropertyType.DEGREES,
                -360.0,
                360.0,
                0.5,
                0.0,
                true,
                group = "transform",
                decimals = 1,
            ),
            PropertySchema("anchorX", "Ancla X", "Anchor X", PropertyType.PERCENT, 0.0, 100.0, 1.0, 50.0, true, group = "transform"),
            PropertySchema("anchorY", "Ancla Y", "Anchor Y", PropertyType.PERCENT, 0.0, 100.0, 1.0, 50.0, true, group = "transform"),
            PropertySchema("speed", "Velocidad", "Speed", PropertyType.NUMBER, 0.1, 16.0, 0.05, 1.0, false, group = "timing", decimals = 2),
            PropertySchema("volumeDb", "Volumen", "Volume", PropertyType.DB, -60.0, 12.0, 0.5, 0.0, true, group = "audio", decimals = 1),
            PropertySchema("pan", "Paneo", "Pan", PropertyType.PERCENT, -100.0, 100.0, 1.0, 0.0, true, group = "audio"),
            PropertySchema(
                "fadeIn",
                "Fundido entrada",
                "Fade in",
                PropertyType.SECONDS,
                0.0,
                10.0,
                0.1,
                0.0,
                false,
                group = "timing",
                decimals = 1,
            ),
            PropertySchema(
                "fadeOut",
                "Fundido salida",
                "Fade out",
                PropertyType.SECONDS,
                0.0,
                10.0,
                0.1,
                0.0,
                false,
                group = "timing",
                decimals = 1,
            ),
            PropertySchema("blur", "Desenfoque", "Blur", PropertyType.PIXELS, 0.0, 200.0, 1.0, 0.0, true, group = "effects"),
            PropertySchema("brightness", "Brillo", "Brightness", PropertyType.PERCENT, -100.0, 100.0, 1.0, 0.0, true, group = "color"),
            PropertySchema("contrast", "Contraste", "Contrast", PropertyType.PERCENT, -100.0, 100.0, 1.0, 0.0, true, group = "color"),
            PropertySchema("saturation", "Saturación", "Saturation", PropertyType.PERCENT, -100.0, 200.0, 1.0, 0.0, true, group = "color"),
            PropertySchema("hue", "Tono", "Hue", PropertyType.DEGREES, -180.0, 180.0, 1.0, 0.0, true, group = "color"),
            PropertySchema(
                "temperature",
                "Temperatura",
                "Temperature",
                PropertyType.NUMBER,
                -100.0,
                100.0,
                1.0,
                0.0,
                true,
                group = "color",
            ),
            PropertySchema("vignette", "Viñeta", "Vignette", PropertyType.PERCENT, 0.0, 100.0, 1.0, 0.0, true, group = "effects"),
            PropertySchema("grain", "Grano", "Grain", PropertyType.PERCENT, 0.0, 100.0, 1.0, 0.0, true, group = "effects"),
            PropertySchema(
                "cornerRadius",
                "Radio de esquina",
                "Corner radius",
                PropertyType.PIXELS,
                0.0,
                500.0,
                1.0,
                0.0,
                true,
                group = "transform",
            ),
            PropertySchema(
                "borderWidth",
                "Ancho de borde",
                "Border width",
                PropertyType.PIXELS,
                0.0,
                100.0,
                0.5,
                0.0,
                true,
                group = "style",
                decimals = 1,
            ),
            PropertySchema(
                "shadowBlur",
                "Sombra desenfoque",
                "Shadow blur",
                PropertyType.PIXELS,
                0.0,
                200.0,
                1.0,
                0.0,
                true,
                group = "style",
            ),
            PropertySchema("shadowOffsetX", "Sombra X", "Shadow X", PropertyType.PIXELS, -200.0, 200.0, 1.0, 0.0, true, group = "style"),
            PropertySchema("shadowOffsetY", "Sombra Y", "Shadow Y", PropertyType.PIXELS, -200.0, 200.0, 1.0, 0.0, true, group = "style"),
            PropertySchema("fontSize", "Tamaño de fuente", "Font size", PropertyType.PIXELS, 8.0, 400.0, 1.0, 64.0, true, group = "text"),
            PropertySchema(
                "lineHeight",
                "Interlineado",
                "Line height",
                PropertyType.NUMBER,
                0.8,
                3.0,
                0.05,
                1.2,
                false,
                group = "text",
                decimals = 2,
            ),
            PropertySchema(
                "letterSpacing",
                "Espaciado",
                "Letter spacing",
                PropertyType.PIXELS,
                -10.0,
                100.0,
                0.5,
                0.0,
                true,
                group = "text",
                decimals = 1,
            ),
            PropertySchema("fontWeight", "Peso", "Weight", PropertyType.NUMBER, 100.0, 900.0, 100.0, 400.0, false, group = "text"),
            PropertySchema(
                "strokeWidth",
                "Trazo",
                "Stroke width",
                PropertyType.PIXELS,
                0.0,
                50.0,
                0.5,
                0.0,
                true,
                group = "text",
                decimals = 1,
            ),
            PropertySchema(
                "cropLeft",
                "Recorte izquierda",
                "Crop left",
                PropertyType.PERCENT,
                0.0,
                90.0,
                0.5,
                0.0,
                true,
                group = "crop",
                decimals = 1,
            ),
            PropertySchema(
                "cropRight",
                "Recorte derecha",
                "Crop right",
                PropertyType.PERCENT,
                0.0,
                90.0,
                0.5,
                0.0,
                true,
                group = "crop",
                decimals = 1,
            ),
            PropertySchema(
                "cropTop",
                "Recorte arriba",
                "Crop top",
                PropertyType.PERCENT,
                0.0,
                90.0,
                0.5,
                0.0,
                true,
                group = "crop",
                decimals = 1,
            ),
            PropertySchema(
                "cropBottom",
                "Recorte abajo",
                "Crop bottom",
                PropertyType.PERCENT,
                0.0,
                90.0,
                0.5,
                0.0,
                true,
                group = "crop",
                decimals = 1,
            ),
            PropertySchema(
                "blend",
                "Modo de fusión",
                "Blend mode",
                PropertyType.ENUM,
                options =
                    BlendMode.entries.map {
                        it.name.lowercase()
                    },
                group = "transform",
            ),
            PropertySchema("fillColor", "Color de relleno", "Fill color", PropertyType.COLOR, group = "style"),
            PropertySchema("strokeColor", "Color de trazo", "Stroke color", PropertyType.COLOR, group = "style"),
            PropertySchema("backgroundColor", "Fondo", "Background", PropertyType.COLOR, group = "style"),
            PropertySchema("fontFamily", "Fuente", "Font family", PropertyType.FONT, group = "text"),
            PropertySchema(
                "textAlign",
                "Alineación",
                "Alignment",
                PropertyType.ENUM,
                options = listOf("left", "center", "right", "justify"),
                group = "text",
            ),
        )

    fun byId(id: String) = ALL.firstOrNull { it.id == id }

    fun forTrackKind(kind: TrackKind): List<PropertySchema> =
        when (kind) {
            TrackKind.VIDEO -> ALL.filter { it.group in setOf("transform", "timing", "color", "effects", "crop", "style") }
            TrackKind.AUDIO -> ALL.filter { it.group in setOf("audio", "timing") }
            TrackKind.TEXT, TrackKind.CAPTION -> ALL.filter { it.group in setOf("transform", "text", "style", "timing") }
            TrackKind.EFFECT -> ALL.filter { it.group in setOf("effects", "color", "transform") }
        }

    fun groups(kind: TrackKind): Map<String, List<PropertySchema>> = forTrackKind(kind).groupBy { it.group }
}

sealed interface PropertyValue {
    data class Single(
        val value: Double,
    ) : PropertyValue

    data object Mixed : PropertyValue

    data object Unset : PropertyValue
}

object InspectorModel {
    /** Value shown for a (possibly multi) selection at the playhead. */
    fun valueFor(
        clips: List<Clip>,
        schema: PropertySchema,
        playheadFrame: Long,
    ): PropertyValue {
        if (clips.isEmpty()) return PropertyValue.Unset
        val values =
            clips.map { clip ->
                val local = (playheadFrame - clip.startFrame).coerceIn(0, clip.durationFrames)
                when (schema.id) {
                    "opacity" -> (clip.property("opacity")?.valueAt(local) ?: clip.opacity) * 100
                    "speed" -> clip.speed
                    "volumeDb" -> clip.volumeDb
                    "fadeIn" -> clip.fadeInFrames.toDouble() // frames; UI converts with fps
                    "fadeOut" -> clip.fadeOutFrames.toDouble()
                    else -> clip.property(schema.id)?.valueAt(local) ?: schema.defaultValue
                }
            }
        val first = values.first()
        return if (values.all { abs(it - first) < 1e-9 }) {
            PropertyValue.Single(first)
        } else {
            PropertyValue.Mixed
        }
    }

    /** Applies a numeric edit to every selected clip; returns updated clips.
     *  With keyframe mode on and an animatable property, writes a keyframe at
     *  the playhead instead of the static value. */
    fun applyValue(
        clips: List<Clip>,
        schema: PropertySchema,
        rawValue: Double,
        playheadFrame: Long,
        keyframeMode: Boolean,
    ): List<Clip> {
        val value = schema.snapToStep(rawValue)
        return clips.map { clip ->
            if (clip.locked) {
                clip
            } else {
                when {
                    keyframeMode && schema.animatable -> {
                        val local = (playheadFrame - clip.startFrame).coerceIn(0, clip.durationFrames)
                        val stored = if (schema.id == "opacity") value / 100 else value
                        val existing =
                            clip.property(schema.id)
                                ?: AnimatedProperty(schema.id, staticValue = stored)
                        val updated = existing.withKeyframe(Keyframe(local, stored))
                        clip.copy(properties = clip.properties.filter { it.name != schema.id } + updated)
                    }
                    schema.id == "opacity" -> clip.copy(opacity = value / 100)
                    schema.id == "speed" -> clip.copy(speed = value)
                    schema.id == "volumeDb" -> clip.copy(volumeDb = value)
                    else -> {
                        val existing = clip.property(schema.id)
                        val updated =
                            (existing ?: AnimatedProperty(schema.id))
                                .copy(staticValue = value, keyframes = existing?.keyframes ?: emptyList())
                        clip.copy(properties = clip.properties.filter { it.name != schema.id } + updated)
                    }
                }
            }
        }
    }

    fun resetProperty(
        clips: List<Clip>,
        schema: PropertySchema,
    ): List<Clip> =
        applyValue(clips, schema, schema.defaultValue, 0, keyframeMode = false)
            .map { clip -> clip.copy(properties = clip.properties.filter { it.name != schema.id }) }

    fun isModified(
        clip: Clip,
        schema: PropertySchema,
    ): Boolean {
        val prop = clip.property(schema.id)
        return when (schema.id) {
            "opacity" -> abs(clip.opacity * 100 - schema.defaultValue) > 1e-9 || prop != null
            "speed" -> clip.speed != schema.defaultValue
            "volumeDb" -> clip.volumeDb != schema.defaultValue
            else ->
                prop != null &&
                    (
                        prop.keyframes.isNotEmpty() ||
                            abs(prop.staticValue - schema.defaultValue) > 1e-9
                    )
        }
    }

    /** Drag-scrub: pixels to value delta, with fine (shift) and coarse (alt) modifiers. */
    fun scrubDelta(
        schema: PropertySchema,
        deltaPx: Double,
        fine: Boolean,
        coarse: Boolean,
    ): Double {
        val range =
            if (schema.max.isFinite() && schema.min.isFinite()) {
                schema.max - schema.min
            } else {
                200.0
            }
        val perPx = range / 400.0
        val factor =
            when {
                fine -> 0.1
                coarse -> 5.0
                else -> 1.0
            }
        return deltaPx * perPx * factor
    }

    fun stepValue(
        schema: PropertySchema,
        current: Double,
        steps: Int,
        big: Boolean,
    ): Double = schema.snapToStep(current + steps * schema.step * if (big) 10 else 1)
}

/** sRGB color with HSL/HSV views, WCAG contrast, palette extraction helpers. */
data class Rgba(
    val r: Int,
    val g: Int,
    val b: Int,
    val a: Double = 1.0,
) {
    init {
        require(r in 0..255 && g in 0..255 && b in 0..255 && a in 0.0..1.0)
    }

    fun toHex(includeAlpha: Boolean = false): String =
        if (includeAlpha) {
            "#%02X%02X%02X%02X".format(r, g, b, (a * 255).toInt())
        } else {
            "#%02X%02X%02X".format(r, g, b)
        }

    fun toHsl(): Triple<Double, Double, Double> {
        val rf = r / 255.0
        val gf = g / 255.0
        val bf = b / 255.0
        val maxc = max(rf, max(gf, bf))
        val minc = min(rf, min(gf, bf))
        val l = (maxc + minc) / 2
        if (maxc == minc) return Triple(0.0, 0.0, l)
        val d = maxc - minc
        val s = if (l > 0.5) d / (2 - maxc - minc) else d / (maxc + minc)
        val h =
            when (maxc) {
                rf -> ((gf - bf) / d + if (gf < bf) 6 else 0) * 60
                gf -> ((bf - rf) / d + 2) * 60
                else -> ((rf - gf) / d + 4) * 60
            }
        return Triple(h, s, l)
    }

    fun relativeLuminance(): Double {
        fun channel(c: Int): Double {
            val v = c / 255.0
            return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    fun contrastRatio(other: Rgba): Double {
        val l1 = relativeLuminance()
        val l2 = other.relativeLuminance()
        val (hi, lo) = if (l1 >= l2) l1 to l2 else l2 to l1
        return (hi + 0.05) / (lo + 0.05)
    }

    fun meetsWcag(
        other: Rgba,
        largeText: Boolean = false,
        aaa: Boolean = false,
    ): Boolean {
        val required =
            when {
                aaa && largeText -> 4.5
                aaa -> 7.0
                largeText -> 3.0
                else -> 4.5
            }
        return contrastRatio(other) >= required
    }

    fun mix(
        other: Rgba,
        t: Double,
    ): Rgba {
        val k = t.coerceIn(0.0, 1.0)

        fun m(
            a: Int,
            b: Int,
        ) = (a + (b - a) * k).roundToLong().toInt()
        return Rgba(m(r, other.r), m(g, other.g), m(b, other.b), a + (other.a - a) * k)
    }

    fun withAlpha(alpha: Double) = copy(a = alpha.coerceIn(0.0, 1.0))

    companion object {
        fun parse(text: String): Rgba? {
            val t = text.trim().lowercase()
            NAMED[t]?.let { return it }
            if (t.startsWith("#")) {
                val hex = t.drop(1)
                return when (hex.length) {
                    3 ->
                        hex
                            .map { it.toString().repeat(2).toIntOrNull(16) }
                            .let {
                                if (it.any { v -> v == null }) {
                                    null
                                } else {
                                    Rgba(it[0]!!, it[1]!!, it[2]!!)
                                }
                            }
                    6 ->
                        hex
                            .chunked(2)
                            .map { it.toIntOrNull(16) }
                            .let {
                                if (it.any { v -> v == null }) {
                                    null
                                } else {
                                    Rgba(it[0]!!, it[1]!!, it[2]!!)
                                }
                            }
                    8 ->
                        hex
                            .chunked(2)
                            .map { it.toIntOrNull(16) }
                            .let {
                                if (it.any { v -> v == null }) {
                                    null
                                } else {
                                    Rgba(it[0]!!, it[1]!!, it[2]!!, it[3]!! / 255.0)
                                }
                            }
                    else -> null
                }
            }
            val rgb =
                Regex("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*(?:,\\s*([0-9.]+)\\s*)?\\)")
                    .matchEntire(t)
            if (rgb != null) {
                val (r, g, b, a) = rgb.destructured
                return try {
                    Rgba(
                        r.toInt(),
                        g.toInt(),
                        b.toInt(),
                        a.toDoubleOrNull() ?: 1.0,
                    )
                } catch (e: IllegalArgumentException) {
                    null
                }
            }
            return null
        }

        fun fromHsl(
            h: Double,
            s: Double,
            l: Double,
            a: Double = 1.0,
        ): Rgba {
            val hue = ((h % 360) + 360) % 360 / 360.0
            val sat = s.coerceIn(0.0, 1.0)
            val light = l.coerceIn(0.0, 1.0)
            if (sat == 0.0) {
                val v = (light * 255).roundToLong().toInt()
                return Rgba(v, v, v, a)
            }
            val q = if (light < 0.5) light * (1 + sat) else light + sat - light * sat
            val p = 2 * light - q

            fun channel(t0: Double): Int {
                var t = t0
                if (t < 0) t += 1
                if (t > 1) t -= 1
                val v =
                    when {
                        t < 1.0 / 6 -> p + (q - p) * 6 * t
                        t < 1.0 / 2 -> q
                        t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                        else -> p
                    }
                return (v * 255).roundToLong().toInt().coerceIn(0, 255)
            }
            return Rgba(channel(hue + 1.0 / 3), channel(hue), channel(hue - 1.0 / 3), a)
        }

        val NAMED =
            mapOf(
                "black" to Rgba(0, 0, 0),
                "white" to Rgba(255, 255, 255),
                "red" to Rgba(255, 0, 0),
                "green" to Rgba(0, 128, 0),
                "blue" to Rgba(0, 0, 255),
                "yellow" to Rgba(255, 255, 0),
                "transparent" to Rgba(0, 0, 0, 0.0),
            )

        /** Brand palette of the factory's own accounts (Hazlo Ahora). */
        val BRAND =
            listOf("#0A1128", "#FFC300", "#4CC9F0", "#FFFFFF", "#1282A2")
                .mapNotNull { parse(it) }
    }
}

/** Cubic-bezier easing editor model (CSS-style control points). */
data class CubicBezier(
    val x1: Double,
    val y1: Double,
    val x2: Double,
    val y2: Double,
) {
    init {
        require(x1 in 0.0..1.0 && x2 in 0.0..1.0) { "x control points must be in 0..1" }
    }

    fun solve(x: Double): Double {
        if (x <= 0) return 0.0
        if (x >= 1) return 1.0
        var lo = 0.0
        var hi = 1.0
        var t = x
        repeat(40) {
            val cx = cubic(t, x1, x2)
            if (abs(cx - x) < 1e-6) return cubic(t, y1, y2)
            if (cx < x) lo = t else hi = t
            t = (lo + hi) / 2
        }
        return cubic(t, y1, y2)
    }

    private fun cubic(
        t: Double,
        a: Double,
        b: Double,
    ): Double {
        val u = 1 - t
        return 3 * u * u * t * a + 3 * u * t * t * b + t * t * t
    }

    fun toCss() = "cubic-bezier($x1, $y1, $x2, $y2)"

    companion object {
        val LINEAR = CubicBezier(0.0, 0.0, 1.0, 1.0)
        val EASE = CubicBezier(0.25, 0.1, 0.25, 1.0)
        val EASE_IN = CubicBezier(0.42, 0.0, 1.0, 1.0)
        val EASE_OUT = CubicBezier(0.0, 0.0, 0.58, 1.0)
        val EASE_IN_OUT = CubicBezier(0.42, 0.0, 0.58, 1.0)

        fun parse(css: String): CubicBezier? {
            val m =
                Regex("cubic-bezier\\(\\s*([0-9.-]+)\\s*,\\s*([0-9.-]+)\\s*,\\s*([0-9.-]+)\\s*,\\s*([0-9.-]+)\\s*\\)")
                    .matchEntire(css.trim()) ?: return null
            val values = m.groupValues.drop(1).map { it.toDoubleOrNull() ?: return null }
            return try {
                CubicBezier(values[0], values[1], values[2], values[3])
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}
