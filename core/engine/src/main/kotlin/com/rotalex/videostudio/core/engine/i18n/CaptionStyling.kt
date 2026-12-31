package com.rotalex.videostudio.core.engine.i18n

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Caption styling model: colours with WCAG contrast math, a style record
 * that exports to WebVTT CSS and ASS, safe-area layout for vertical and
 * horizontal video, and karaoke word timing.
 *
 * Sizes are expressed relative to a 1080p reference height so the same
 * style scales to 720p previews and 4K masters deterministically.
 */

/** An sRGB colour with alpha. Channels 0..255. */
data class Rgba(
    val red: Int,
    val green: Int,
    val blue: Int,
    val alpha: Int = 255,
) {
    init {
        require(red in 0..255 && green in 0..255 && blue in 0..255) {
            "colour channels out of range: $red,$green,$blue"
        }
        require(alpha in 0..255) { "alpha out of range: $alpha" }
    }

    /** `#RRGGBB` (alpha dropped) or `#RRGGBBAA` when translucent. */
    fun toHex(): String =
        if (alpha == 255) {
            "#%02X%02X%02X".format(red, green, blue)
        } else {
            "#%02X%02X%02X%02X".format(red, green, blue, alpha)
        }

    /** CSS `rgba(r, g, b, a)` with alpha 0..1. */
    fun toCss(): String = "rgba($red, $green, $blue, ${"%.3f".format(alpha / 255.0)})"

    /** ASS colour `&HAABBGGRR` (alpha inverted: 00 = opaque). */
    fun toAss(): String = "&H%02X%02X%02X%02X".format(255 - alpha, blue, green, red)

    /** WCAG relative luminance, 0.0 (black) .. 1.0 (white). */
    val luminance: Double
        get() {
            fun channel(value: Int): Double {
                val s = value / 255.0
                return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(red) + 0.7152 * channel(green) + 0.0722 * channel(blue)
        }

    /** WCAG contrast ratio against [other], 1.0..21.0. */
    fun contrastAgainst(other: Rgba): Double {
        val lighter = max(luminance, other.luminance)
        val darker = min(luminance, other.luminance)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** This colour composited over [background] (alpha blending). */
    fun over(background: Rgba): Rgba {
        val a = alpha / 255.0

        fun blend(
            fg: Int,
            bg: Int,
        ): Int = (fg * a + bg * (1 - a)).roundToInt()
        return Rgba(
            blend(red, background.red),
            blend(green, background.green),
            blend(blue, background.blue),
            255,
        )
    }

    /** Lightened/darkened by [factor] (>1 lighter, <1 darker). */
    fun scaled(factor: Double): Rgba {
        fun scale(value: Int): Int = (value * factor).roundToInt().coerceIn(0, 255)
        return Rgba(scale(red), scale(green), scale(blue), alpha)
    }

    /** Linear interpolation toward [other]; [t] 0 = this, 1 = other. */
    fun mix(
        other: Rgba,
        t: Double,
    ): Rgba {
        require(t in 0.0..1.0) { "mix factor out of range: $t" }

        fun channel(
            a: Int,
            b: Int,
        ): Int = (a + (b - a) * t).roundToInt()
        return Rgba(
            channel(red, other.red),
            channel(green, other.green),
            channel(blue, other.blue),
            channel(alpha, other.alpha),
        )
    }

    /**
     * Adjusts this colour toward black or white until it reaches
     * [minRatio] contrast against [background]. Returns the closest
     * colour that passes; used to rescue brand colours on video.
     */
    fun ensureContrast(
        background: Rgba,
        minRatio: Double = 4.5,
    ): Rgba {
        if (contrastAgainst(background) >= minRatio) return this
        val towardBlack = background.luminance > 0.18
        val target = if (towardBlack) BLACK else WHITE
        var low = 0.0
        var high = 1.0
        repeat(24) {
            val mid = (low + high) / 2
            if (mix(target, mid).contrastAgainst(background) >= minRatio) {
                high = mid
            } else {
                low = mid
            }
        }
        return mix(target, high)
    }

    /** True when this colour passes WCAG AA for normal text on [bg]. */
    fun passesAa(bg: Rgba): Boolean = contrastAgainst(bg) >= 4.5

    /** True when this colour passes WCAG AAA for normal text on [bg]. */
    fun passesAaa(bg: Rgba): Boolean = contrastAgainst(bg) >= 7.0

    companion object {
        val BLACK = Rgba(0, 0, 0)
        val WHITE = Rgba(255, 255, 255)
        val TRANSPARENT = Rgba(0, 0, 0, 0)

        private val NAMED: Map<String, Rgba> =
            mapOf(
                "black" to BLACK,
                "white" to WHITE,
                "red" to Rgba(255, 0, 0),
                "green" to Rgba(0, 128, 0),
                "lime" to Rgba(0, 255, 0),
                "blue" to Rgba(0, 0, 255),
                "yellow" to Rgba(255, 255, 0),
                "cyan" to Rgba(0, 255, 255),
                "magenta" to Rgba(255, 0, 255),
                "gray" to Rgba(128, 128, 128),
                "grey" to Rgba(128, 128, 128),
                "orange" to Rgba(255, 165, 0),
                "purple" to Rgba(128, 0, 128),
                "pink" to Rgba(255, 192, 203),
                "brown" to Rgba(165, 42, 42),
                "gold" to Rgba(255, 215, 0),
                "silver" to Rgba(192, 192, 192),
                "navy" to Rgba(0, 0, 128),
                "teal" to Rgba(0, 128, 128),
                "maroon" to Rgba(128, 0, 0),
                "olive" to Rgba(128, 128, 0),
                "aqua" to Rgba(0, 255, 255),
                "fuchsia" to Rgba(255, 0, 255),
            )

        /**
         * Parses `#RGB`, `#RRGGBB`, `#RRGGBBAA`, `rgb()/rgba()` and the
         * basic CSS colour names. Null when unrecognised.
         */
        fun parse(raw: String): Rgba? {
            val text = raw.trim().lowercase()
            NAMED[text]?.let { return it }
            if (text.startsWith("#")) {
                val hex = text.drop(1)
                if (hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
                return when (hex.length) {
                    3 ->
                        Rgba(
                            hex[0].digitToInt(16) * 17,
                            hex[1].digitToInt(16) * 17,
                            hex[2].digitToInt(16) * 17,
                        )
                    6 ->
                        Rgba(
                            hex.substring(0, 2).toInt(16),
                            hex.substring(2, 4).toInt(16),
                            hex.substring(4, 6).toInt(16),
                        )
                    8 ->
                        Rgba(
                            hex.substring(0, 2).toInt(16),
                            hex.substring(2, 4).toInt(16),
                            hex.substring(4, 6).toInt(16),
                            hex.substring(6, 8).toInt(16),
                        )
                    else -> null
                }
            }
            val rgbMatch = Regex("""rgba?\(([^)]+)\)""").matchEntire(text) ?: return null
            val parts = rgbMatch.groupValues[1].split(',').map { it.trim() }
            if (parts.size !in 3..4) return null
            val channels = parts.take(3).map { it.toIntOrNull() ?: return null }
            val alpha =
                if (parts.size == 4) {
                    val a = parts[3].toDoubleOrNull() ?: return null
                    (a * 255).roundToInt()
                } else {
                    255
                }
            if (channels.any { it !in 0..255 } || alpha !in 0..255) return null
            return Rgba(channels[0], channels[1], channels[2], alpha)
        }

        /** Parses an ASS `&HAABBGGRR` colour. */
        fun parseAss(raw: String): Rgba? {
            val text = raw.trim().removePrefix("&H").removePrefix("&h")
            if (text.length != 8 || text.any { it.digitToIntOrNull(16) == null }) return null
            val alpha = 255 - text.substring(0, 2).toInt(16)
            val blue = text.substring(2, 4).toInt(16)
            val green = text.substring(4, 6).toInt(16)
            val red = text.substring(6, 8).toInt(16)
            return Rgba(red, green, blue, alpha)
        }
    }
}

/** Nine-point caption alignment (ASS numpad layout). */
enum class CaptionAlignment(
    val assCode: Int,
) {
    BOTTOM_LEFT(1),
    BOTTOM_CENTER(2),
    BOTTOM_RIGHT(3),
    MIDDLE_LEFT(4),
    MIDDLE_CENTER(5),
    MIDDLE_RIGHT(6),
    TOP_LEFT(7),
    TOP_CENTER(8),
    TOP_RIGHT(9),
    ;

    /** Horizontal component for CSS `text-align`. */
    val cssTextAlign: String
        get() =
            when (this) {
                BOTTOM_LEFT, MIDDLE_LEFT, TOP_LEFT -> "left"
                BOTTOM_RIGHT, MIDDLE_RIGHT, TOP_RIGHT -> "right"
                else -> "center"
            }

    /** Mirrored alignment for RTL layout (left/right swap). */
    fun mirrored(): CaptionAlignment =
        when (this) {
            BOTTOM_LEFT -> BOTTOM_RIGHT
            BOTTOM_RIGHT -> BOTTOM_LEFT
            MIDDLE_LEFT -> MIDDLE_RIGHT
            MIDDLE_RIGHT -> MIDDLE_LEFT
            TOP_LEFT -> TOP_RIGHT
            TOP_RIGHT -> TOP_LEFT
            else -> this
        }

    companion object {
        /** From ASS numpad code 1..9. */
        fun fromAssCode(code: Int): CaptionAlignment = entries.firstOrNull { it.assCode == code } ?: BOTTOM_CENTER
    }
}

/**
 * A caption style. [fontSizePx] is at 1080p reference height;
 * [scaleForHeight] adapts. Colours are sRGB.
 */
data class CaptionStyle(
    val name: String,
    val fontFamily: String = "sans-serif",
    val fontSizePx: Double = 48.0,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val textColor: Rgba = Rgba.WHITE,
    val backgroundColor: Rgba = Rgba(0, 0, 0, 160),
    val outlineColor: Rgba = Rgba.BLACK,
    val outlineWidthPx: Double = 2.0,
    val shadowColor: Rgba = Rgba(0, 0, 0, 180),
    val shadowOffsetPx: Double = 2.0,
    val alignment: CaptionAlignment = CaptionAlignment.BOTTOM_CENTER,
    val marginHorizontalPx: Double = 60.0,
    val marginVerticalPx: Double = 60.0,
    val lineHeight: Double = 1.25,
    val letterSpacingPx: Double = 0.0,
    /** Karaoke highlight colour, when word timing is rendered. */
    val highlightColor: Rgba? = null,
) {
    init {
        require(name.isNotBlank()) { "style name must not be blank" }
        require(fontSizePx > 0) { "fontSizePx must be positive" }
        require(lineHeight in 0.8..2.5) { "lineHeight out of range: $lineHeight" }
        require(outlineWidthPx >= 0) { "outlineWidthPx must be >= 0" }
    }

    /** Font size scaled to a render height (reference 1080). */
    fun fontSizeForHeight(heightPx: Int): Double = fontSizePx * heightPx / 1080.0

    /** Copy with sizes scaled to [heightPx]. */
    fun scaleForHeight(heightPx: Int): CaptionStyle {
        val factor = heightPx / 1080.0
        return copy(
            fontSizePx = fontSizePx * factor,
            outlineWidthPx = outlineWidthPx * factor,
            shadowOffsetPx = shadowOffsetPx * factor,
            marginHorizontalPx = marginHorizontalPx * factor,
            marginVerticalPx = marginVerticalPx * factor,
            letterSpacingPx = letterSpacingPx * factor,
        )
    }

    /** Effective background the text sits on (composited over video). */
    fun effectiveBackground(assumedVideo: Rgba = Rgba(128, 128, 128)): Rgba = backgroundColor.over(assumedVideo)

    /** Contrast of text against its effective background. */
    fun contrastRatio(assumedVideo: Rgba = Rgba(128, 128, 128)): Double = textColor.contrastAgainst(effectiveBackground(assumedVideo))

    /** Copy with text colour adjusted to pass AA on its background. */
    fun ensureReadable(assumedVideo: Rgba = Rgba(128, 128, 128)): CaptionStyle =
        copy(textColor = textColor.ensureContrast(effectiveBackground(assumedVideo)))

    /** Copy mirrored for RTL locales. */
    fun forDirection(direction: TextDirection): CaptionStyle =
        if (direction == TextDirection.RTL) {
            copy(alignment = alignment.mirrored())
        } else {
            this
        }

    /** WebVTT `::cue` CSS block for this style. */
    fun toVttCss(selector: String = "::cue"): String =
        buildString {
            append(selector).append(" {\n")
            append("  font-family: ").append(fontFamily).append(";\n")
            append("  font-size: ").append("%.1f".format(fontSizePx)).append("px;\n")
            if (bold) append("  font-weight: bold;\n")
            if (italic) append("  font-style: italic;\n")
            append("  color: ").append(textColor.toCss()).append(";\n")
            append("  background-color: ").append(backgroundColor.toCss()).append(";\n")
            append("  text-align: ").append(alignment.cssTextAlign).append(";\n")
            append("  line-height: ").append(lineHeight).append(";\n")
            if (letterSpacingPx != 0.0) {
                append("  letter-spacing: ")
                    .append("%.1f".format(letterSpacingPx))
                    .append("px;\n")
            }
            if (shadowOffsetPx > 0) {
                append("  text-shadow: ")
                    .append("%.1fpx %.1fpx ".format(shadowOffsetPx, shadowOffsetPx))
                    .append(shadowColor.toCss())
                    .append(";\n")
            }
            append("}")
        }

    /** ASS `[V4+ Styles]` line for this style at [playResY] height. */
    fun toAssStyleLine(playResY: Int = 1080): String {
        val scaled = scaleForHeight(playResY)
        return listOf(
            "Style: $name",
            fontFamily,
            "%.0f".format(scaled.fontSizePx),
            textColor.toAss(),
            (highlightColor ?: textColor).toAss(),
            outlineColor.toAss(),
            backgroundColor.toAss(),
            if (bold) "-1" else "0",
            if (italic) "-1" else "0",
            "0", // underline
            "0", // strikeout
            "100",
            "100", // scale x/y
            "%.1f".format(letterSpacingPx),
            "0", // angle
            "1", // border style: outline + shadow
            "%.1f".format(scaled.outlineWidthPx),
            "%.1f".format(scaled.shadowOffsetPx),
            alignment.assCode.toString(),
            "%.0f".format(scaled.marginHorizontalPx),
            "%.0f".format(scaled.marginHorizontalPx),
            "%.0f".format(scaled.marginVerticalPx),
            "1", // encoding
        ).joinToString(",")
    }

    companion object {
        /** Broadcast default: white on translucent black, bottom center. */
        val BROADCAST = CaptionStyle(name = "Broadcast")

        /** Streaming look: larger, bold, no box, strong outline. */
        val STREAMING =
            CaptionStyle(
                name = "Streaming",
                fontSizePx = 54.0,
                bold = true,
                backgroundColor = Rgba.TRANSPARENT,
                outlineWidthPx = 3.0,
            )

        /** High contrast accessibility style: yellow on solid black. */
        val HIGH_CONTRAST =
            CaptionStyle(
                name = "HighContrast",
                fontSizePx = 52.0,
                bold = true,
                textColor = Rgba(255, 255, 0),
                backgroundColor = Rgba.BLACK,
                outlineWidthPx = 0.0,
                shadowOffsetPx = 0.0,
            )

        /** Karaoke style with a highlight colour for sung words. */
        val KARAOKE =
            CaptionStyle(
                name = "Karaoke",
                fontSizePx = 56.0,
                bold = true,
                backgroundColor = Rgba.TRANSPARENT,
                outlineWidthPx = 3.0,
                highlightColor = Rgba(255, 195, 0),
            )

        /** Minimal lower-third style for forced narrative. */
        val FORCED =
            CaptionStyle(
                name = "Forced",
                fontSizePx = 42.0,
                italic = true,
                backgroundColor = Rgba(0, 0, 0, 120),
                alignment = CaptionAlignment.TOP_CENTER,
            )

        /** All built-in presets. */
        val presets: List<CaptionStyle> =
            listOf(BROADCAST, STREAMING, HIGH_CONTRAST, KARAOKE, FORCED)

        /** Preset by name, case-insensitive. */
        fun preset(name: String): CaptionStyle? = presets.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/** A rectangle in render pixels. */
data class PixelRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height

    fun contains(other: PixelRect): Boolean = other.x >= x && other.y >= y && other.right <= right && other.bottom <= bottom
}

/**
 * Caption safe areas. Vertical video (Reels/Shorts/TikTok) loses the
 * bottom strip to platform UI and the right strip to action buttons;
 * captions must live above that.
 */
object CaptionLayout {
    /**
     * Safe rectangle for captions on a [widthPx]x[heightPx] canvas.
     * [platformUiBottomFraction] reserves space for platform chrome.
     */
    fun safeArea(
        widthPx: Int,
        heightPx: Int,
        platformUiBottomFraction: Double = 0.18,
        sideMarginFraction: Double = 0.06,
    ): PixelRect {
        require(widthPx > 0 && heightPx > 0) { "canvas size must be positive" }
        val side = (widthPx * sideMarginFraction).roundToInt()
        val top = (heightPx * 0.05).roundToInt()
        val bottomReserve = (heightPx * platformUiBottomFraction).roundToInt()
        return PixelRect(
            x = side,
            y = top,
            width = widthPx - side * 2,
            height = heightPx - top - bottomReserve,
        )
    }

    /** Safe area for 1080x1920 vertical video. */
    fun verticalSafeArea(): PixelRect = safeArea(1080, 1920)

    /** Safe area for 1920x1080 horizontal video (less UI reserve). */
    fun horizontalSafeArea(): PixelRect = safeArea(1920, 1080, platformUiBottomFraction = 0.08)

    /**
     * Estimated pixel width of [text] in [style] at [heightPx], using a
     * 0.52em average glyph advance (0.58 bold), wide glyphs double.
     * Estimation only — final layout belongs to the renderer.
     */
    fun estimateTextWidthPx(
        text: String,
        style: CaptionStyle,
        heightPx: Int,
    ): Double {
        val fontSize = style.fontSizeForHeight(heightPx)
        val advance = if (style.bold) 0.58 else 0.52
        val units = TextMetrics.displayWidth(text)
        return units * fontSize * advance +
            TextMetrics.graphemeCount(text) * style.letterSpacingPx * heightPx / 1080.0
    }

    /** True when every line of [cue] fits [safeWidthPx] in [style]. */
    fun cueFitsWidth(
        cue: SubtitleCue,
        style: CaptionStyle,
        heightPx: Int,
        safeWidthPx: Int,
    ): Boolean =
        cue.lines.all {
            estimateTextWidthPx(SubtitleMarkup.strip(it), style, heightPx) <= safeWidthPx
        }

    /** Height a cue occupies: lines x font size x line height. */
    fun cueHeightPx(
        cue: SubtitleCue,
        style: CaptionStyle,
        heightPx: Int,
    ): Double = cue.lines.size * style.fontSizeForHeight(heightPx) * style.lineHeight
}

/** One karaoke word with its highlight window. */
data class KaraokeWord(
    val word: String,
    val startMs: Long,
    val endMs: Long,
    val lineIndex: Int,
)

/** Karaoke timing generation from cue text and duration. */
object Karaoke {
    /**
     * Distributes [cue]'s duration over its words proportionally to word
     * length (longer words take longer to sing/say), with a small floor
     * per word. Deterministic; real forced alignment can replace it.
     */
    fun wordTimings(cue: SubtitleCue): List<KaraokeWord> {
        val perLine = cue.lines.map { SubtitleMarkup.strip(it) }
        val wordsWithLine =
            perLine.flatMapIndexed { lineIndex, line ->
                line.split(' ').filter { it.isNotEmpty() }.map { it to lineIndex }
            }
        if (wordsWithLine.isEmpty()) return emptyList()
        val weights =
            wordsWithLine.map { (word, _) ->
                TextMetrics.graphemeCount(word).coerceAtLeast(2).toDouble()
            }
        val totalWeight = weights.sum()
        val result = mutableListOf<KaraokeWord>()
        var cursor = cue.startMs.toDouble()
        wordsWithLine.forEachIndexed { index, (word, lineIndex) ->
            val share = weights[index] / totalWeight * cue.durationMs
            val start = cursor
            cursor += share
            val end =
                if (index == wordsWithLine.lastIndex) {
                    cue.endMs
                } else {
                    cursor.roundToInt().toLong()
                }
            result += KaraokeWord(word, start.roundToInt().toLong(), end, lineIndex)
        }
        return result
    }

    /** ASS karaoke payload: `{\k<centiseconds>}word ...`. */
    fun assPayload(cue: SubtitleCue): String {
        val words = wordTimings(cue)
        val out = StringBuilder()
        var currentLine = 0
        for (word in words) {
            if (word.lineIndex != currentLine) {
                out.append("\\N")
                currentLine = word.lineIndex
            } else if (out.isNotEmpty()) {
                out.append(' ')
            }
            val centis = ((word.endMs - word.startMs) / 10).coerceAtLeast(1)
            out
                .append("{\\k")
                .append(centis)
                .append('}')
                .append(word.word)
        }
        return out.toString()
    }

    /** WebVTT karaoke payload with timestamp tags. */
    fun vttPayload(cue: SubtitleCue): String {
        val words = wordTimings(cue)
        if (words.isEmpty()) return cue.text
        return WebVttFormat.karaokePayload(cue, words.map { it.startMs })
    }

    /** Word being highlighted at [timeMs], or null between cues. */
    fun wordAt(
        cue: SubtitleCue,
        timeMs: Long,
    ): KaraokeWord? = wordTimings(cue).firstOrNull { timeMs in it.startMs until it.endMs }
}
