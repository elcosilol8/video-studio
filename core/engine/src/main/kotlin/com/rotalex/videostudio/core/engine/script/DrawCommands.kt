package com.rotalex.videostudio.core.engine.script

/**
 * Typed draw commands emitted by a script layer for one frame.
 *
 * A script never touches a canvas directly: it appends immutable commands to
 * a list that the renderer (Compose/Skia today, HTML backend optionally)
 * replays. That keeps scripts deterministic, testable without a GPU, and
 * portable across backends. Coordinates are in composition pixels; colors are
 * packed ARGB longs so no platform color type leaks into the contract.
 */

/** Packed ARGB color helpers. */
public object ScriptColor {
    /** Packs 8-bit channels into an ARGB long. Channels are clamped to 0..255. */
    public fun argb(
        alpha: Int,
        red: Int,
        green: Int,
        blue: Int,
    ): Long {
        fun clamp(v: Int): Long = v.coerceIn(0, 255).toLong()
        return (clamp(alpha) shl 24) or (clamp(red) shl 16) or (clamp(green) shl 8) or clamp(blue)
    }

    /** Packs opaque RGB. */
    public fun rgb(
        red: Int,
        green: Int,
        blue: Int,
    ): Long = argb(255, red, green, blue)

    /** Parses `#RGB`, `#RRGGBB`, or `#AARRGGBB`; returns null when malformed. */
    public fun parseHex(text: String): Long? {
        if (!text.startsWith("#")) return null
        val hex = text.substring(1)
        if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return when (hex.length) {
            3 -> {
                val r = hex[0].digitToInt(16) * 17
                val g = hex[1].digitToInt(16) * 17
                val b = hex[2].digitToInt(16) * 17
                rgb(r, g, b)
            }
            6 ->
                argb(
                    255,
                    hex.substring(0, 2).toInt(16),
                    hex.substring(2, 4).toInt(16),
                    hex.substring(4, 6).toInt(16),
                )
            8 ->
                argb(
                    hex.substring(0, 2).toInt(16),
                    hex.substring(2, 4).toInt(16),
                    hex.substring(4, 6).toInt(16),
                    hex.substring(6, 8).toInt(16),
                )
            else -> null
        }
    }

    /** Formats as `#AARRGGBB` (uppercase). */
    public fun toHex(argb: Long): String {
        val v = argb and 0xFFFFFFFFL
        return "#" + v.toString(16).uppercase().padStart(8, '0')
    }

    /** Formats as CSS `rgba(r,g,b,a)` with alpha in 0..1 (3 decimals, trimmed). */
    public fun toCssRgba(argb: Long): String {
        val a = ((argb shr 24) and 0xFF).toInt()
        val r = ((argb shr 16) and 0xFF).toInt()
        val g = ((argb shr 8) and 0xFF).toInt()
        val b = (argb and 0xFF).toInt()
        val alpha = (a / 255.0)
        val alphaText = if (alpha == 1.0) "1" else trimNumber(alpha)
        return "rgba($r,$g,$b,$alphaText)"
    }

    /** Alpha channel 0..255. */
    public fun alphaOf(argb: Long): Int = ((argb shr 24) and 0xFF).toInt()

    /** Returns the color with its alpha replaced (0..255, clamped). */
    public fun withAlpha(
        argb: Long,
        alpha: Int,
    ): Long = (argb and 0x00FFFFFFL) or (alpha.coerceIn(0, 255).toLong() shl 24)

    /** Linear interpolation between two colors in sRGB space; [t] is clamped to 0..1. */
    public fun lerp(
        from: Long,
        to: Long,
        t: Double,
    ): Long {
        val k = t.coerceIn(0.0, 1.0)

        fun channel(shift: Int): Int {
            val a = ((from shr shift) and 0xFF).toInt()
            val b = ((to shr shift) and 0xFF).toInt()
            return Math.round(a + (b - a) * k).toInt().coerceIn(0, 255)
        }
        return argb(channel(24), channel(16), channel(8), channel(0))
    }

    private fun trimNumber(value: Double): String {
        val scaled = Math.round(value * 1000.0) / 1000.0
        var text = scaled.toString()
        if (text.contains('.')) text = text.trimEnd('0').trimEnd('.')
        return text
    }
}

/** Horizontal text alignment for [DrawCommand.Text]. */
public enum class ScriptTextAlign { LEFT, CENTER, RIGHT }

/** One immutable drawing operation. Replay order is list order. */
public sealed interface DrawCommand {
    /** Clears the frame to [color] (usually the first command). */
    public data class Clear(
        public val color: Long,
    ) : DrawCommand

    /** Filled rectangle; [cornerRadius] 0 means sharp corners. */
    public data class Rect(
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val fill: Long,
        public val cornerRadius: Double = 0.0,
    ) : DrawCommand

    /** Stroked rectangle outline. */
    public data class StrokeRect(
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val stroke: Long,
        public val strokeWidth: Double,
        public val cornerRadius: Double = 0.0,
    ) : DrawCommand

    /** Filled circle. */
    public data class Circle(
        public val cx: Double,
        public val cy: Double,
        public val radius: Double,
        public val fill: Long,
    ) : DrawCommand

    /** Stroked circle outline. */
    public data class StrokeCircle(
        public val cx: Double,
        public val cy: Double,
        public val radius: Double,
        public val stroke: Long,
        public val strokeWidth: Double,
    ) : DrawCommand

    /** Ellipse inscribed in the given box. */
    public data class Ellipse(
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val fill: Long,
    ) : DrawCommand

    /** Straight line segment with round caps in every backend. */
    public data class Line(
        public val x1: Double,
        public val y1: Double,
        public val x2: Double,
        public val y2: Double,
        public val stroke: Long,
        public val strokeWidth: Double,
    ) : DrawCommand

    /** Closed polygon through [points] (x,y pairs flattened). */
    public data class Polygon(
        public val points: List<Double>,
        public val fill: Long,
    ) : DrawCommand {
        init {
            require(points.size >= 6 && points.size % 2 == 0) {
                "polygon needs at least 3 points as flattened x,y pairs"
            }
        }
    }

    /** Open polyline through [points] (x,y pairs flattened). */
    public data class Polyline(
        public val points: List<Double>,
        public val stroke: Long,
        public val strokeWidth: Double,
    ) : DrawCommand {
        init {
            require(points.size >= 4 && points.size % 2 == 0) {
                "polyline needs at least 2 points as flattened x,y pairs"
            }
        }
    }

    /** Arc stroke; angles in radians, 0 = positive x axis, positive = clockwise (y down). */
    public data class Arc(
        public val cx: Double,
        public val cy: Double,
        public val radius: Double,
        public val startAngle: Double,
        public val sweepAngle: Double,
        public val stroke: Long,
        public val strokeWidth: Double,
    ) : DrawCommand

    /** Single-line text; backends must not wrap or ellipsize. */
    public data class Text(
        public val text: String,
        public val x: Double,
        public val y: Double,
        public val sizePx: Double,
        public val fill: Long,
        public val align: ScriptTextAlign = ScriptTextAlign.LEFT,
        public val bold: Boolean = false,
        public val fontFamily: String = "sans-serif",
    ) : DrawCommand

    /** Pushes the current transform/alpha state. */
    public data object Save : DrawCommand

    /** Pops the last saved state; a no-op in backends when the stack is empty. */
    public data object Restore : DrawCommand

    /** Translates subsequent drawing by (dx, dy). */
    public data class Translate(
        public val dx: Double,
        public val dy: Double,
    ) : DrawCommand

    /** Rotates subsequent drawing around the origin by [radians]. */
    public data class Rotate(
        public val radians: Double,
    ) : DrawCommand

    /** Scales subsequent drawing; negative factors mirror. */
    public data class Scale(
        public val sx: Double,
        public val sy: Double,
    ) : DrawCommand

    /** Multiplies alpha of subsequent drawing by [alpha] (0..1). */
    public data class SetAlpha(
        public val alpha: Double,
    ) : DrawCommand

    /** Restricts subsequent drawing to a rectangle until the next [Restore]. */
    public data class ClipRect(
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
    ) : DrawCommand
}

/** Axis-aligned bounds of a command list, ignoring transforms (conservative). */
public data class DrawBounds(
    public val minX: Double,
    public val minY: Double,
    public val maxX: Double,
    public val maxY: Double,
) {
    public val width: Double get() = maxX - minX
    public val height: Double get() = maxY - minY

    /** True when the bounds intersect the given frame rectangle. */
    public fun intersectsFrame(
        frameWidth: Double,
        frameHeight: Double,
    ): Boolean = maxX >= 0 && maxY >= 0 && minX <= frameWidth && minY <= frameHeight
}

/** Static analysis helpers over command lists (used by QA and cache keys). */
public object DrawCommandAnalysis {
    /** Counts commands by simple type name, in first-seen order. */
    public fun countByType(commands: List<DrawCommand>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (command in commands) {
            val name = command::class.simpleName ?: "Unknown"
            counts[name] = (counts[name] ?: 0) + 1
        }
        return counts
    }

    /** True when Save/Restore are balanced and never pop below zero. */
    public fun isBalanced(commands: List<DrawCommand>): Boolean {
        var depth = 0
        for (command in commands) {
            when (command) {
                DrawCommand.Save -> depth++
                DrawCommand.Restore -> {
                    depth--
                    if (depth < 0) return false
                }
                else -> Unit
            }
        }
        return depth == 0
    }

    /** Maximum Save nesting depth. */
    public fun maxSaveDepth(commands: List<DrawCommand>): Int {
        var depth = 0
        var max = 0
        for (command in commands) {
            when (command) {
                DrawCommand.Save -> {
                    depth++
                    if (depth > max) max = depth
                }
                DrawCommand.Restore -> if (depth > 0) depth--
                else -> Unit
            }
        }
        return max
    }

    /** Conservative bounds; null when nothing drawable is present. */
    public fun bounds(commands: List<DrawCommand>): DrawBounds? {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var found = false

        fun include(
            x: Double,
            y: Double,
        ) {
            found = true
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        for (command in commands) {
            when (command) {
                is DrawCommand.Rect -> {
                    include(command.x, command.y)
                    include(command.x + command.width, command.y + command.height)
                }
                is DrawCommand.StrokeRect -> {
                    include(command.x, command.y)
                    include(command.x + command.width, command.y + command.height)
                }
                is DrawCommand.Circle -> {
                    include(command.cx - command.radius, command.cy - command.radius)
                    include(command.cx + command.radius, command.cy + command.radius)
                }
                is DrawCommand.StrokeCircle -> {
                    include(command.cx - command.radius, command.cy - command.radius)
                    include(command.cx + command.radius, command.cy + command.radius)
                }
                is DrawCommand.Ellipse -> {
                    include(command.x, command.y)
                    include(command.x + command.width, command.y + command.height)
                }
                is DrawCommand.Line -> {
                    include(command.x1, command.y1)
                    include(command.x2, command.y2)
                }
                is DrawCommand.Polygon -> {
                    var i = 0
                    while (i < command.points.size) {
                        include(command.points[i], command.points[i + 1])
                        i += 2
                    }
                }
                is DrawCommand.Polyline -> {
                    var i = 0
                    while (i < command.points.size) {
                        include(command.points[i], command.points[i + 1])
                        i += 2
                    }
                }
                is DrawCommand.Arc -> {
                    include(command.cx - command.radius, command.cy - command.radius)
                    include(command.cx + command.radius, command.cy + command.radius)
                }
                is DrawCommand.Text -> include(command.x, command.y)
                else -> Unit
            }
        }
        return if (found) DrawBounds(minX, minY, maxX, maxY) else null
    }

    /**
     * Stable textual fingerprint of a command list (not cryptographic; the
     * caller hashes it when a cache key is needed). Numbers are rounded to
     * 4 decimals so insignificant float noise does not bust caches.
     */
    public fun fingerprint(commands: List<DrawCommand>): String {
        val sb = StringBuilder()
        for (command in commands) {
            sb.append(command::class.simpleName).append('(')
            sb.append(describe(command))
            sb.append(");")
        }
        return sb.toString()
    }

    private fun num(value: Double): String {
        val rounded = Math.round(value * 10_000.0) / 10_000.0
        return if (rounded == Math.floor(rounded) && Math.abs(rounded) < 1e15) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }

    private fun describe(command: DrawCommand): String =
        when (command) {
            is DrawCommand.Clear -> ScriptColor.toHex(command.color)
            is DrawCommand.Rect ->
                "${num(command.x)},${num(command.y)},${num(command.width)},${num(command.height)}," +
                    "${ScriptColor.toHex(command.fill)},${num(command.cornerRadius)}"
            is DrawCommand.StrokeRect ->
                "${num(command.x)},${num(command.y)},${num(command.width)},${num(command.height)}," +
                    "${ScriptColor.toHex(command.stroke)},${num(command.strokeWidth)},${num(command.cornerRadius)}"
            is DrawCommand.Circle ->
                "${num(command.cx)},${num(command.cy)},${num(command.radius)},${ScriptColor.toHex(command.fill)}"
            is DrawCommand.StrokeCircle ->
                "${num(command.cx)},${num(command.cy)},${num(command.radius)}," +
                    "${ScriptColor.toHex(command.stroke)},${num(command.strokeWidth)}"
            is DrawCommand.Ellipse ->
                "${num(command.x)},${num(command.y)},${num(command.width)},${num(command.height)}," +
                    ScriptColor.toHex(command.fill)
            is DrawCommand.Line ->
                "${num(command.x1)},${num(command.y1)},${num(command.x2)},${num(command.y2)}," +
                    "${ScriptColor.toHex(command.stroke)},${num(command.strokeWidth)}"
            is DrawCommand.Polygon ->
                command.points.joinToString(",") { num(it) } + "," + ScriptColor.toHex(command.fill)
            is DrawCommand.Polyline ->
                command.points.joinToString(",") { num(it) } + "," +
                    ScriptColor.toHex(command.stroke) + "," + num(command.strokeWidth)
            is DrawCommand.Arc ->
                "${num(command.cx)},${num(command.cy)},${num(command.radius)}," +
                    "${num(command.startAngle)},${num(command.sweepAngle)}," +
                    "${ScriptColor.toHex(command.stroke)},${num(command.strokeWidth)}"
            is DrawCommand.Text ->
                "\"${command.text}\",${num(command.x)},${num(command.y)},${num(command.sizePx)}," +
                    "${ScriptColor.toHex(command.fill)},${command.align},${command.bold},${command.fontFamily}"
            DrawCommand.Save -> ""
            DrawCommand.Restore -> ""
            is DrawCommand.Translate -> "${num(command.dx)},${num(command.dy)}"
            is DrawCommand.Rotate -> num(command.radians)
            is DrawCommand.Scale -> "${num(command.sx)},${num(command.sy)}"
            is DrawCommand.SetAlpha -> num(command.alpha)
            is DrawCommand.ClipRect ->
                "${num(command.x)},${num(command.y)},${num(command.width)},${num(command.height)}"
        }
}
