package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Kinetic typography engines, ideas 11-15. Pure seek(t): every function maps
 * an explicit time (seconds, cue-local) to glyph placements / draw commands.
 *
 * Text measurement is an injected interface: the repo backend supplies real
 * Skia/Compose metrics; [ApproxMetrics] is a deterministic stand-in so the
 * engines are testable standalone and never depend on a font rasterizer.
 */

interface TextMetrics {
    /** Advance width of [text] at [fontSize]. */
    fun measure(
        text: String,
        fontSize: Double,
        monospace: Boolean = false,
        bold: Boolean = false,
    ): Double

    fun charWidth(
        ch: Char,
        fontSize: Double,
        monospace: Boolean = false,
        bold: Boolean = false,
    ): Double = measure(ch.toString(), fontSize, monospace, bold)

    fun lineHeight(fontSize: Double): Double = fontSize * 1.22

    fun ascent(fontSize: Double): Double = fontSize * 0.8
}

/**
 * Deterministic approximate metrics from per-class advance ratios.
 * Ratios approximate a humanist sans; backends replace with real metrics.
 */
object ApproxMetrics : TextMetrics {
    override fun measure(
        text: String,
        fontSize: Double,
        monospace: Boolean,
        bold: Boolean,
    ): Double {
        if (monospace) return text.length * fontSize * 0.6
        var sum = 0.0
        for (ch in text) sum += ratio(ch)
        return sum * fontSize * if (bold) 1.04 else 1.0
    }

    private fun ratio(ch: Char): Double =
        when {
            ch == ' ' -> 0.28
            ch in "iljtf.,:;!|'`" -> 0.30
            ch in "mwMW" -> 0.88
            ch in "OQCG" -> 0.78
            ch.isUpperCase() -> 0.68
            ch.isDigit() -> 0.56
            ch in "-–—" -> 0.40
            ch in "()[]{}<>" -> 0.38
            ch in "áéíóúüñÁÉÍÓÚÜÑ" -> 0.54
            ch in "¿?¡!" -> 0.36
            else -> 0.54
        }
}

data class GlyphPlacement(
    val char: Char,
    val index: Int,
    val origin: Vec2,
    val fontSize: Double,
    val rotation: Double = 0.0,
    val scaleX: Double = 1.0,
    val scaleY: Double = 1.0,
    val alpha: Double = 1.0,
    val color: Rgba = Rgba.WHITE,
    val outlineOnly: Boolean = false,
)

data class WordPlacement(
    val word: String,
    val index: Int,
    val origin: Vec2,
    val width: Double,
    val fontSize: Double,
    val scale: Double = 1.0,
    val alpha: Double = 1.0,
    val rotation: Double = 0.0,
    val color: Rgba = Rgba.WHITE,
    val highlighted: Boolean = false,
)

/** Word with voice-anchored timing (idea 11 input; karaoke supplies these). */
data class TimedWord(
    val word: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val keyword: Boolean = false,
) {
    val duration: Double get() = max(0.0, endSeconds - startSeconds)

    fun progressAt(t: Double): Double =
        if (duration <= 0.0) {
            (if (t >= startSeconds) 1.0 else 0.0)
        } else {
            clamp01((t - startSeconds) / duration)
        }

    fun isActiveAt(t: Double): Boolean = t >= startSeconds && t < endSeconds

    fun hasStartedAt(t: Double): Boolean = t >= startSeconds
}

object TextLayout {
    /** Greedy word wrap to [maxWidth]; long words are hard-split. */
    fun wrap(
        text: String,
        maxWidth: Double,
        fontSize: Double,
        metrics: TextMetrics = ApproxMetrics,
        monospace: Boolean = false,
    ): List<String> {
        require(maxWidth > 0.0) { "maxWidth > 0" }
        val lines = ArrayList<String>()
        for (paragraph in text.split('\n')) {
            if (paragraph.isBlank()) {
                lines.add("")
                continue
            }
            var current = StringBuilder()

            fun flush() {
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    current = StringBuilder()
                }
            }
            for (word in paragraph.split(' ').filter { it.isNotEmpty() }) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (metrics.measure(candidate, fontSize, monospace) <= maxWidth) {
                    current = StringBuilder(candidate)
                    continue
                }
                flush()
                if (metrics.measure(word, fontSize, monospace) <= maxWidth) {
                    current = StringBuilder(word)
                } else {
                    // Hard-split an over-long word by characters.
                    var chunk = StringBuilder()
                    for (ch in word) {
                        if (metrics.measure(chunk.toString() + ch, fontSize, monospace) > maxWidth &&
                            chunk.isNotEmpty()
                        ) {
                            lines.add(chunk.toString())
                            chunk = StringBuilder()
                        }
                        chunk.append(ch)
                    }
                    current = chunk
                }
            }
            flush()
        }
        return lines.ifEmpty { listOf("") }
    }

    /** Largest font size (binary search) fitting [text] in [box] when wrapped. */
    fun fitFontSize(
        text: String,
        box: Rect2,
        minSize: Double = 8.0,
        maxSize: Double = 96.0,
        metrics: TextMetrics = ApproxMetrics,
        maxLines: Int = Int.MAX_VALUE,
    ): Double {
        fun fits(size: Double): Boolean {
            val lines = wrap(text, box.width, size, metrics)
            if (lines.size > maxLines) return false
            return lines.size * metrics.lineHeight(size) <= box.height
        }
        if (!fits(minSize)) return minSize
        var lo = minSize
        var hi = maxSize
        repeat(24) {
            val mid = (lo + hi) / 2.0
            if (fits(mid)) lo = mid else hi = mid
        }
        return lo
    }

    enum class Align { LEFT, CENTER, RIGHT }

    fun lineOriginX(
        box: Rect2,
        lineWidth: Double,
        align: Align,
    ): Double =
        when (align) {
            Align.LEFT -> box.left
            Align.CENTER -> box.left + (box.width - lineWidth) / 2.0
            Align.RIGHT -> box.right - lineWidth
        }

    /** Places wrapped lines; returns (line text, baseline origin, width). */
    fun layoutBlock(
        text: String,
        box: Rect2,
        fontSize: Double,
        align: Align = Align.CENTER,
        metrics: TextMetrics = ApproxMetrics,
        lineSpacing: Double = 1.22,
    ): List<Triple<String, Vec2, Double>> {
        val lines = wrap(text, box.width, fontSize, metrics)
        val lh = fontSize * lineSpacing
        val totalH = lines.size * lh
        val startY = box.top + max(0.0, (box.height - totalH) / 2.0) + metrics.ascent(fontSize)
        return lines.mapIndexed { i, line ->
            val w = metrics.measure(line, fontSize)
            Triple(line, Vec2(lineOriginX(box, w, align), startY + i * lh), w)
        }
    }

    /** Splits into words keeping offsets; punctuation stays attached. */
    fun words(text: String): List<String> = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** Evenly distributes word timings over [duration] weighted by length. */
    fun distributeTimings(
        text: String,
        duration: Double,
        keywords: Set<String> = emptySet(),
        startAt: Double = 0.0,
    ): List<TimedWord> {
        val ws = words(text)
        if (ws.isEmpty()) return emptyList()
        val weights = ws.map { max(2, it.length).toDouble() }
        val total = weights.sum()
        var cursor = startAt
        return ws.mapIndexed { i, w ->
            val d = duration * weights[i] / total
            val tw =
                TimedWord(
                    w,
                    cursor,
                    cursor + d,
                    keyword = keywords.any { it.equals(w.trim('.', ',', '!', '?'), true) },
                )
            cursor += d
            tw
        }
    }
}

/**
 * Idea 11: keyword anchored to voice. Context phrase stays dim; the keyword
 * springs in exactly at its spoken start, holds, then settles into the line.
 */
data class KeywordStyle(
    val contextColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.45),
    val keywordColor: Rgba = Rgba.fromHex("#FFC300"),
    val contextSize: Double = 20.0,
    val keywordSize: Double = 54.0,
    val spring: SpringSpec = SpringSpec.SNAPPY,
    val dimAfterSeconds: Double = 1.6,
)

class KeywordEngine(
    private val words: List<TimedWord>,
    private val box: Rect2,
    private val style: KeywordStyle = KeywordStyle(),
    private val metrics: TextMetrics = ApproxMetrics,
) {
    init {
        require(words.isNotEmpty()) { "words empty" }
    }

    fun activeKeywordAt(t: Double): TimedWord? = words.lastOrNull { it.keyword && it.hasStartedAt(t) }

    fun placementsAt(t: Double): List<WordPlacement> {
        val keyword = activeKeywordAt(t)
        val context = words.filter { !it.keyword }
        val out = ArrayList<WordPlacement>()
        // Context line(s) above center, revealed word by word with voice.
        val contextText = context.joinToString(" ") { it.word }
        val lines =
            if (contextText.isBlank()) {
                emptyList()
            } else {
                TextLayout.layoutBlock(
                    contextText,
                    Rect2(box.left, box.top, box.width, box.height * 0.42),
                    style.contextSize,
                    metrics = metrics,
                )
            }
        var wordCursor = 0
        for ((line, origin, _) in lines) {
            var x = origin.x
            for (w in TextLayout.words(line)) {
                val timed = context.getOrNull(wordCursor)
                val started = timed?.hasStartedAt(t) ?: true
                val enter =
                    if (timed == null) {
                        1.0
                    } else {
                        Easing.OUT_CUBIC.apply(windowProgress(t, timed.startSeconds, 0.22))
                    }
                val width = metrics.measure(w, style.contextSize)
                out.add(
                    WordPlacement(
                        word = w,
                        index = wordCursor,
                        origin = Vec2(x, origin.y + (1.0 - enter) * 8.0),
                        width = width,
                        fontSize = style.contextSize,
                        alpha = if (started) enter else 0.0,
                        color = style.contextColor,
                    ),
                )
                x += width + metrics.measure(" ", style.contextSize)
                wordCursor++
            }
        }
        if (keyword != null) {
            val local = t - keyword.startSeconds
            val scale = style.spring.valueAt(local, 0.3, 1.0)
            val alpha = clamp01(local / 0.08)
            val dim =
                if (local > style.dimAfterSeconds) {
                    clamp01(1.0 - (local - style.dimAfterSeconds) / 0.5) * 0.55 + 0.45
                } else {
                    1.0
                }
            val w = metrics.measure(keyword.word, style.keywordSize, bold = true)
            out.add(
                WordPlacement(
                    word = keyword.word,
                    index = words.indexOf(keyword),
                    origin = Vec2(box.center.x - w * scale / 2.0, box.top + box.height * 0.68),
                    width = w,
                    fontSize = style.keywordSize,
                    scale = scale,
                    alpha = alpha * dim,
                    color = style.keywordColor,
                    highlighted = true,
                ),
            )
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (p in placementsAt(t)) {
            if (p.alpha <= 0.01) continue
            b.text(
                p.word,
                p.origin,
                p.fontSize,
                Paint(p.color.scaleAlpha(p.alpha)),
                scaleX = p.scale,
                scaleY = p.scale,
                bold = p.highlighted,
            )
        }
        return b.build(t, "keyword")
    }
}

/**
 * Idea 12: masked line reveal (lines rise behind a clip) plus hollow word
 * that fills. [progress] 0..1 is the cue phase; lines stagger internally.
 */
class MaskRevealEngine(
    private val lines: List<String>,
    private val box: Rect2,
    private val fontSize: Double,
    private val color: Rgba = Rgba.WHITE,
    private val fillWordIndex: Int = -1,
    private val metrics: TextMetrics = ApproxMetrics,
    private val stagger: Double = 0.12,
) {
    data class LineState(
        val text: String,
        val origin: Vec2,
        val clip: Rect2,
        val progress: Double,
        val fillFraction: Double,
    )

    fun lineStatesAt(phase: Double): List<LineState> {
        val lh = metrics.lineHeight(fontSize)
        val totalH = lines.size * lh
        val startTop = box.top + max(0.0, (box.height - totalH) / 2.0)
        return lines.mapIndexed { i, line ->
            val local =
                windowProgress(
                    clamp01(phase),
                    i * stagger,
                    max(0.05, 1.0 - stagger * max(0, lines.size - 1)),
                )
            val eased = Easing.OUT_QUART.apply(local)
            val w = metrics.measure(line, fontSize, bold = true)
            val x = box.left + (box.width - w) / 2.0
            val baseline = startTop + i * lh + metrics.ascent(fontSize)
            val rise = (1.0 - eased) * lh * 0.95
            LineState(
                text = line,
                origin = Vec2(x, baseline + rise),
                clip = Rect2(box.left, startTop + i * lh, box.width, lh),
                progress = eased,
                fillFraction =
                    if (i == fillWordIndex) {
                        Easing.IN_OUT_CUBIC.apply(windowProgress(phase, 0.45, 0.5))
                    } else {
                        1.0
                    },
            )
        }
    }

    fun frameAt(
        t: Double,
        phase: Double,
    ): MotionFrame {
        val b = FrameBuilder()
        for (s in lineStatesAt(phase)) {
            if (s.progress <= 0.0) continue
            b.clip(s.clip.corners())
            if (s.fillFraction < 1.0) {
                // Hollow pass: stroke-only text, then filled pass clipped by fill.
                b.text(
                    s.text,
                    s.origin,
                    fontSize,
                    Paint(color, strokeWidth = 1.4, filled = false),
                    bold = true,
                )
                val w = metrics.measure(s.text, fontSize, bold = true)
                val fillClip = Rect2(s.origin.x, s.clip.top, w * s.fillFraction, s.clip.height)
                b.clip(fillClip.corners())
                b.text(s.text, s.origin, fontSize, Paint(color), bold = true)
                b.restore()
            } else {
                b.text(s.text, s.origin, fontSize, Paint(color), bold = true)
            }
            b.restore()
        }
        return b.build(t, "mask-reveal")
    }
}

/**
 * Idea 13: split-by-character entrance with stagger/spring and optional
 * scramble-decode (glyphs cycle through a charset before locking).
 */
class SplitTextEngine(
    private val text: String,
    private val origin: Vec2,
    private val fontSize: Double,
    private val color: Rgba = Rgba.WHITE,
    private val metrics: TextMetrics = ApproxMetrics,
    private val staggerSeconds: Double = 0.035,
    private val spring: SpringSpec = SpringSpec.BOUNCY,
    private val scramble: Boolean = false,
    private val seed: Long = 42L,
    private val order: StaggerOrder = StaggerOrder.FROM_START,
) {
    companion object {
        const val SCRAMBLE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789#%&@$*+=<>?"
    }

    private val delays = staggerDelays(text.length, staggerSeconds, order, seed)
    private val widths = text.map { metrics.charWidth(it, fontSize, bold = true) }
    val totalWidth: Double get() = widths.sum()

    fun glyphsAt(t: Double): List<GlyphPlacement> {
        var x = origin.x
        return text.mapIndexed { i, ch ->
            val local = t - delays[i]
            val w = widths[i]
            val placement =
                if (ch == ' ') {
                    GlyphPlacement(ch, i, Vec2(x, origin.y), fontSize, alpha = 0.0)
                } else if (local < 0.0) {
                    GlyphPlacement(ch, i, Vec2(x, origin.y), fontSize, alpha = 0.0)
                } else {
                    val scale = spring.valueAt(local, 0.0, 1.0)
                    val rise = (1.0 - Easing.OUT_CUBIC.apply(clamp01(local / 0.3))) * fontSize * 0.6
                    val shown =
                        if (scramble && local < 0.32) {
                            val step = (local / 0.04).toInt()
                            val idx =
                                (
                                    hash01(seed, i.toLong(), step.toLong()) *
                                        SCRAMBLE_CHARS.length
                                ).toInt() % SCRAMBLE_CHARS.length
                            SCRAMBLE_CHARS[idx]
                        } else {
                            ch
                        }
                    GlyphPlacement(
                        char = shown,
                        index = i,
                        origin = Vec2(x + w * (1.0 - scale) / 2.0, origin.y + rise),
                        fontSize = fontSize,
                        rotation =
                            (1.0 - clamp01(local / 0.4)) *
                                hashSigned(seed, i.toLong()) * 0.35,
                        scaleX = scale,
                        scaleY = scale,
                        alpha = clamp01(local / 0.06),
                        color = color,
                    )
                }
            x += w
            placement
        }
    }

    /** Exit: characters fall and fade in reverse stagger. */
    fun exitGlyphsAt(
        t: Double,
        exitStart: Double,
    ): List<GlyphPlacement> {
        val base = glyphsAt(10.0) // settled state
        return base.map { g ->
            val local = t - exitStart - (text.length - 1 - g.index) * staggerSeconds * 0.7
            if (local < 0.0) {
                g
            } else {
                val f = clamp01(local / 0.35)
                g.copy(
                    origin =
                        g.origin +
                            Vec2(
                                hashSigned(seed, g.index.toLong() + 99) * 14.0 * f,
                                f * f * fontSize * 1.4,
                            ),
                    rotation = hashSigned(seed, g.index.toLong() + 7) * f * 0.9,
                    alpha = 1.0 - f,
                )
            }
        }
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (g in glyphsAt(t)) {
            if (g.alpha <= 0.01 || g.char == ' ') continue
            b.text(
                g.char.toString(),
                g.origin,
                g.fontSize,
                Paint(g.color.scaleAlpha(g.alpha)),
                rotation = g.rotation,
                scaleX = g.scaleX,
                scaleY = g.scaleY,
                bold = true,
            )
        }
        return b.build(t, "split-text")
    }
}

/** Wave text: per-character sine offset traveling along the string. */
fun waveGlyphs(
    text: String,
    origin: Vec2,
    fontSize: Double,
    t: Double,
    amplitude: Double = 6.0,
    wavelengthChars: Double = 6.0,
    speed: Double = 2.4,
    color: Rgba = Rgba.WHITE,
    metrics: TextMetrics = ApproxMetrics,
): List<GlyphPlacement> {
    var x = origin.x
    return text.mapIndexed { i, ch ->
        val w = metrics.charWidth(ch, fontSize, bold = true)
        val phase = i / wavelengthChars * TAU - t * speed
        val g =
            GlyphPlacement(
                char = ch,
                index = i,
                origin = Vec2(x, origin.y + sin(phase) * amplitude),
                fontSize = fontSize,
                rotation = cos(phase) * amplitude * 0.012,
                color = color,
            )
        x += w
        g
    }
}

/** Rotating word slot: words cycle with vertical roll (slot-machine). */
class RotatingWordEngine(
    private val words: List<String>,
    private val center: Vec2,
    private val fontSize: Double,
    private val color: Rgba = Rgba.WHITE,
    private val holdSeconds: Double = 1.1,
    private val rollSeconds: Double = 0.38,
    private val metrics: TextMetrics = ApproxMetrics,
) {
    init {
        require(words.isNotEmpty()) { "words empty" }
    }

    val cycleSeconds: Double get() = holdSeconds + rollSeconds

    data class SlotState(
        val current: String,
        val next: String?,
        val roll: Double,
        val index: Int,
    )

    fun stateAt(t: Double): SlotState {
        val cycle = max(0.0, t) / cycleSeconds
        val index = cycle.toInt() % words.size
        val local = (cycle - cycle.toInt()) * cycleSeconds
        val roll =
            if (local < holdSeconds) {
                0.0
            } else {
                Easing.IN_OUT_CUBIC.apply((local - holdSeconds) / rollSeconds)
            }
        return SlotState(
            current = words[index],
            next = if (roll > 0.0) words[(index + 1) % words.size] else null,
            roll = roll,
            index = index,
        )
    }

    fun frameAt(t: Double): MotionFrame {
        val s = stateAt(t)
        val b = FrameBuilder()
        val lh = metrics.lineHeight(fontSize)
        val clip = Rect2(center.x - 400.0, center.y - lh * 0.62, 800.0, lh * 1.24)
        b.clip(clip.corners())

        fun drawWord(
            word: String,
            yOffset: Double,
            alpha: Double,
        ) {
            val w = metrics.measure(word, fontSize, bold = true)
            b.text(
                word,
                Vec2(center.x - w / 2.0, center.y + yOffset),
                fontSize,
                Paint(color.scaleAlpha(alpha)),
                bold = true,
            )
        }
        drawWord(s.current, -s.roll * lh, 1.0 - s.roll * 0.6)
        if (s.next != null) drawWord(s.next, (1.0 - s.roll) * lh, 0.4 + s.roll * 0.6)
        b.restore()
        return b.build(t, "rotating-word")
    }
}

/** Marquee ticker: text loops horizontally at constant speed, seamless. */
class MarqueeEngine(
    private val text: String,
    private val box: Rect2,
    private val fontSize: Double,
    private val color: Rgba = Rgba.WHITE,
    private val speedUnitsPerSecond: Double = 60.0,
    private val gap: Double = 48.0,
    private val metrics: TextMetrics = ApproxMetrics,
) {
    val unitWidth: Double get() = metrics.measure(text, fontSize, bold = true) + gap

    fun offsetsAt(t: Double): List<Double> {
        val unit = unitWidth
        if (unit <= 0.0) return emptyList()
        val shift = ((t * speedUnitsPerSecond) % unit + unit) % unit
        val out = ArrayList<Double>()
        var x = box.left - shift
        while (x < box.right) {
            out.add(x)
            x += unit
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        b.clip(box.corners())
        val baseline = box.center.y + metrics.ascent(fontSize) * 0.55
        for (x in offsetsAt(t)) {
            b.text(text, Vec2(x, baseline), fontSize, Paint(color), bold = true)
        }
        b.restore()
        return b.build(t, "marquee")
    }
}

/**
 * Idea 14: text on a path (circle or arbitrary polyline). Glyphs are placed
 * by arc length with tangent rotation; [reveal] draws on progressively and
 * [offset] scrolls the string along the path.
 */
class TextOnPathEngine(
    private val text: String,
    private val path: List<Vec2>,
    private val fontSize: Double,
    private val color: Rgba = Rgba.WHITE,
    private val metrics: TextMetrics = ApproxMetrics,
    private val closed: Boolean = false,
    private val letterSpacing: Double = 0.0,
) {
    init {
        require(path.size >= 2) { "path needs 2+ points" }
    }

    val pathLength: Double get() = PathMath.length(path, closed)
    private val widths = text.map { metrics.charWidth(it, fontSize, bold = true) + letterSpacing }
    val textLength: Double get() = widths.sum()

    fun glyphsAt(
        offset: Double = 0.0,
        reveal: Double = 1.0,
    ): List<GlyphPlacement> {
        val visible = textLength * clamp01(reveal)
        var cursor = offset
        val out = ArrayList<GlyphPlacement>()
        for (i in text.indices) {
            val w = widths[i]
            val centerDist = cursor + w / 2.0
            val localReveal = clamp01((visible - (cursor - offset)) / max(1.0, w))
            if (localReveal > 0.0 && text[i] != ' ') {
                val pos = PathMath.pointAt(path, centerDist, closed)
                val tangent = PathMath.tangentAt(path, centerDist, closed)
                out.add(
                    GlyphPlacement(
                        char = text[i],
                        index = i,
                        origin = pos - Vec2(w / 2.0, 0.0),
                        fontSize = fontSize,
                        rotation = kotlin.math.atan2(tangent.y, tangent.x),
                        scaleX = localReveal,
                        scaleY = localReveal,
                        alpha = localReveal,
                        color = color,
                    ),
                )
            }
            cursor += w
        }
        return out
    }

    fun frameAt(
        t: Double,
        offset: Double,
        reveal: Double = 1.0,
    ): MotionFrame {
        val b = FrameBuilder()
        for (g in glyphsAt(offset, reveal)) {
            b.text(
                g.char.toString(),
                g.origin,
                g.fontSize,
                Paint(g.color.scaleAlpha(g.alpha)),
                rotation = g.rotation,
                scaleX = g.scaleX,
                scaleY = g.scaleY,
                bold = true,
            )
        }
        return b.build(t, "text-on-path")
    }

    companion object {
        fun circle(
            text: String,
            center: Vec2,
            radius: Double,
            fontSize: Double,
            color: Rgba = Rgba.WHITE,
            metrics: TextMetrics = ApproxMetrics,
        ): TextOnPathEngine =
            TextOnPathEngine(
                text,
                PathMath.circlePoints(center, radius, 128, start = -Math.PI / 2.0),
                fontSize,
                color,
                metrics,
                closed = true,
            )

        fun bezier(
            text: String,
            curve: CubicBezier,
            fontSize: Double,
            color: Rgba = Rgba.WHITE,
            metrics: TextMetrics = ApproxMetrics,
        ): TextOnPathEngine =
            TextOnPathEngine(
                text,
                curve.sampleByArcLength(96),
                fontSize,
                color,
                metrics,
            )
    }
}

/** Circular badge text rotating as a rigid ring (logo stamp). */
fun rotatingBadgeFrame(
    text: String,
    center: Vec2,
    radius: Double,
    fontSize: Double,
    t: Double,
    revolutionsPerSecond: Double = 0.05,
    color: Rgba = Rgba.WHITE,
    metrics: TextMetrics = ApproxMetrics,
): MotionFrame {
    val engine = TextOnPathEngine.circle(text, center, radius, fontSize, color, metrics)
    val offset = wrap01(t * revolutionsPerSecond) * engine.pathLength
    return engine.frameAt(t, offset)
}

/**
 * Idea 15: terminal typewriter. Characters appear at a seeded human-ish
 * cadence (deterministic per index), cursor blinks, code braces pop.
 */
class TypewriterEngine(
    private val lines: List<String>,
    private val origin: Vec2,
    private val fontSize: Double = 15.0,
    private val color: Rgba = Rgba.fromHex("#E6EDF3"),
    private val promptColor: Rgba = Rgba.fromHex("#4CC9F0"),
    private val charsPerSecond: Double = 26.0,
    private val linePauseSeconds: Double = 0.35,
    private val seed: Long = 7L,
    private val metrics: TextMetrics = ApproxMetrics,
) {
    init {
        require(charsPerSecond > 0.0) { "cps > 0" }
    }

    /** Absolute time at which character [index] of line [line] appears. */
    fun charTime(
        line: Int,
        index: Int,
    ): Double {
        var t = 0.0
        for (l in 0 until line) {
            t += lineDuration(l) + linePauseSeconds
        }
        var local = 0.0
        for (i in 0 until index) {
            local += charDelay(line, i)
        }
        return t + local
    }

    fun charDelay(
        line: Int,
        index: Int,
    ): Double {
        val base = 1.0 / charsPerSecond
        val jitter = 0.55 + hash01(seed, line.toLong(), index.toLong()) * 0.9
        val ch = lines.getOrNull(line)?.getOrNull(index)
        val punctPause =
            when (ch) {
                '.', ',', ';', ':' -> 2.2
                ' ' -> 0.7
                else -> 1.0
            }
        return base * jitter * punctPause
    }

    fun lineDuration(line: Int): Double {
        val text = lines.getOrNull(line) ?: return 0.0
        return text.indices.sumOf { charDelay(line, it) }
    }

    val totalDuration: Double
        get() = lines.indices.sumOf { lineDuration(it) + linePauseSeconds }

    data class State(
        val visibleLines: List<String>,
        val cursorLine: Int,
        val cursorColumn: Int,
        val cursorVisible: Boolean,
        val done: Boolean,
    )

    fun stateAt(t: Double): State {
        val visible = ArrayList<String>()
        var cursorLine = lines.size - 1
        var cursorCol = lines.lastOrNull()?.length ?: 0
        var done = true
        for (l in lines.indices) {
            val text = lines[l]
            var count = 0
            for (i in text.indices) {
                if (t >= charTime(l, i)) count = i + 1 else break
            }
            visible.add(text.substring(0, count))
            if (count < text.length) {
                cursorLine = l
                cursorCol = count
                done = false
                // Remaining lines not started yet.
                for (r in l + 1 until lines.size) visible.add("")
                break
            }
        }
        val blink = (t * 1.8) % 1.0 < 0.62
        return State(visible, max(0, cursorLine), cursorCol, blink, done)
    }

    /** Simple deterministic syntax tinting for code lines. */
    fun tokenColor(token: String): Rgba =
        when {
            token in KEYWORDS -> Rgba.fromHex("#FF7B72")
            token.startsWith("\"") || token.startsWith("'") -> Rgba.fromHex("#A5D6FF")
            token.all { it.isDigit() || it == '.' } && token.isNotEmpty() -> Rgba.fromHex("#79C0FF")
            token.startsWith("//") -> Rgba.fromHex("#8B949E")
            token.firstOrNull()?.isUpperCase() == true -> Rgba.fromHex("#FFA657")
            else -> color
        }

    fun frameAt(t: Double): MotionFrame {
        val state = stateAt(t)
        val b = FrameBuilder()
        val lh = metrics.lineHeight(fontSize)
        state.visibleLines.forEachIndexed { l, line ->
            val y = origin.y + l * lh
            b.text("$ ", Vec2(origin.x, y), fontSize, Paint(promptColor), monospace = true)
            var x = origin.x + metrics.measure("$ ", fontSize, monospace = true)
            // Tokenize keeping spaces so x advances match monospace grid.
            val tokens = Regex("\\s+|\"[^\"]*\"|\\w+|[^\\w\\s]").findAll(line)
            for (m in tokens) {
                val tok = m.value
                if (tok.isNotBlank()) {
                    // Brace pop: scale briefly after the brace is typed.
                    var scale = 1.0
                    if (tok in BRACES) {
                        val typedAt = charTime(l, m.range.first)
                        val age = t - typedAt
                        if (age in 0.0..0.28) {
                            scale = 1.0 + 0.45 * sin(age / 0.28 * Math.PI)
                        }
                    }
                    b.text(
                        tok,
                        Vec2(x, y),
                        fontSize,
                        Paint(tokenColor(tok)),
                        scaleX = scale,
                        scaleY = scale,
                        monospace = true,
                    )
                }
                x += metrics.measure(tok, fontSize, monospace = true)
            }
        }
        if (state.cursorVisible && lines.isNotEmpty()) {
            val cw = metrics.measure("M", fontSize, monospace = true)
            val cx =
                origin.x + metrics.measure("$ ", fontSize, monospace = true) +
                    state.cursorColumn * cw
            val cy = origin.y + state.cursorLine * lh
            b.rect(
                Rect2(cx, cy - fontSize * 0.82, cw * 0.9, fontSize * 1.02),
                Paint(promptColor.scaleAlpha(0.85)),
            )
        }
        return b.build(t, "typewriter")
    }

    companion object {
        val KEYWORDS =
            setOf(
                "fun",
                "val",
                "var",
                "class",
                "object",
                "if",
                "else",
                "when",
                "for",
                "while",
                "return",
                "import",
                "package",
                "data",
                "sealed",
                "interface",
                "private",
                "public",
                "override",
                "suspend",
                "async",
                "await",
                "let",
                "const",
                "function",
                "def",
                "print",
                "println",
            )
        val BRACES = setOf("{", "}", "(", ")", "[", "]")
    }
}

/**
 * Karaoke line: words fill with a highlight sweep as they are sung/spoken,
 * with per-word pop on activation. Builds on [TimedWord] timings.
 */
class KaraokeEngine(
    private val words: List<TimedWord>,
    private val box: Rect2,
    private val fontSize: Double = 26.0,
    private val baseColor: Rgba = Rgba(1.0, 1.0, 1.0, 0.55),
    private val highlightColor: Rgba = Rgba.fromHex("#FFC300"),
    private val metrics: TextMetrics = ApproxMetrics,
) {
    data class WordState(
        val word: TimedWord,
        val origin: Vec2,
        val width: Double,
        val fill: Double,
        val scale: Double,
        val active: Boolean,
    )

    fun statesAt(t: Double): List<WordState> {
        // Wrap words into lines by width.
        val spaceW = metrics.measure(" ", fontSize, bold = true)
        val lines = ArrayList<List<TimedWord>>()
        var current = ArrayList<TimedWord>()
        var currentW = 0.0
        for (w in words) {
            val ww = metrics.measure(w.word, fontSize, bold = true)
            if (current.isNotEmpty() && currentW + spaceW + ww > box.width) {
                lines.add(current)
                current = ArrayList()
                currentW = 0.0
            }
            if (current.isNotEmpty()) currentW += spaceW
            current.add(w)
            currentW += ww
        }
        if (current.isNotEmpty()) lines.add(current)
        val lh = metrics.lineHeight(fontSize)
        val startY =
            box.top + max(0.0, (box.height - lines.size * lh) / 2.0) +
                metrics.ascent(fontSize)
        val out = ArrayList<WordState>()
        lines.forEachIndexed { li, line ->
            val lineW =
                line.sumOf { metrics.measure(it.word, fontSize, bold = true) } +
                    spaceW * max(0, line.size - 1)
            var x = box.left + (box.width - lineW) / 2.0
            for (w in line) {
                val ww = metrics.measure(w.word, fontSize, bold = true)
                val fill = w.progressAt(t)
                val pop =
                    if (w.isActiveAt(t)) {
                        1.0 + 0.14 * sin(fill * Math.PI)
                    } else {
                        1.0
                    }
                out.add(
                    WordState(
                        word = w,
                        origin = Vec2(x, startY + li * lh),
                        width = ww,
                        fill = fill,
                        scale = pop,
                        active = w.isActiveAt(t),
                    ),
                )
                x += ww + spaceW
            }
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (s in statesAt(t)) {
            b.text(
                s.word.word,
                s.origin,
                fontSize,
                Paint(baseColor),
                scaleX = s.scale,
                scaleY = s.scale,
                bold = true,
            )
            if (s.fill > 0.0) {
                val clip =
                    Rect2(
                        s.origin.x - 2.0,
                        s.origin.y - fontSize,
                        (s.width + 4.0) * s.fill,
                        fontSize * 1.5,
                    )
                b.clip(clip.corners())
                b.text(
                    s.word.word,
                    s.origin,
                    fontSize,
                    Paint(highlightColor),
                    scaleX = s.scale,
                    scaleY = s.scale,
                    bold = true,
                )
                b.restore()
            }
        }
        return b.build(t, "karaoke")
    }
}

/** Emphasis underline that draws on under a word, with optional marker swipe. */
fun emphasisUnderline(
    wordBox: Rect2,
    phase: Double,
    color: Rgba,
    style: UnderlineStyle = UnderlineStyle.SOLID,
    seed: Long = 3L,
): List<DrawCommand> {
    val p = Easing.OUT_CUBIC.apply(clamp01(phase))
    if (p <= 0.0) return emptyList()
    val y = wordBox.bottom + 4.0
    return when (style) {
        UnderlineStyle.SOLID ->
            listOf(
                DrawCommand.Line(
                    Vec2(wordBox.left, y),
                    Vec2(wordBox.left + wordBox.width * p, y),
                    Paint(color, strokeWidth = 3.0, filled = false),
                ),
            )
        UnderlineStyle.WAVY -> {
            val pts =
                (0..40).map { i ->
                    val f = i / 40.0 * p
                    Vec2(
                        wordBox.left + wordBox.width * f,
                        y + sin(f * wordBox.width / 7.0) * 2.2,
                    )
                }
            listOf(DrawCommand.Polyline(pts, false, Paint(color, 2.4, filled = false)))
        }
        UnderlineStyle.MARKER ->
            listOf(
                DrawCommand.RectCmd(
                    Rect2(
                        wordBox.left - 3.0,
                        wordBox.top + wordBox.height * 0.45,
                        (wordBox.width + 6.0) * p,
                        wordBox.height * 0.62,
                    ),
                    3.0,
                    Paint(color.scaleAlpha(0.38)),
                ),
            )
        UnderlineStyle.HAND -> {
            val noise = Noise2D(seed)
            val pts =
                (0..32).map { i ->
                    val f = i / 32.0 * p
                    Vec2(
                        wordBox.left + wordBox.width * f,
                        y + noise.value(f * 6.0, 0.0) * 1.6,
                    )
                }
            listOf(DrawCommand.Polyline(pts, false, Paint(color, 3.2, filled = false)))
        }
        UnderlineStyle.DOUBLE ->
            listOf(
                DrawCommand.Line(
                    Vec2(wordBox.left, y),
                    Vec2(wordBox.left + wordBox.width * p, y),
                    Paint(color, strokeWidth = 2.0, filled = false),
                ),
                DrawCommand.Line(
                    Vec2(wordBox.left, y + 5.0),
                    Vec2(wordBox.left + wordBox.width * p, y + 5.0),
                    Paint(color, strokeWidth = 2.0, filled = false),
                ),
            )
    }
}

enum class UnderlineStyle { SOLID, WAVY, MARKER, HAND, DOUBLE }

/** Big-number count-up with tabular formatting and spring settle (idea 16 kin). */
class CounterEngine(
    private val from: Double,
    private val to: Double,
    private val durationSeconds: Double = 1.4,
    private val decimals: Int = 0,
    private val prefix: String = "",
    private val suffix: String = "",
    private val easing: Easing = Easing.OUT_EXPO,
) {
    fun valueAt(t: Double): Double = lerp(from, to, easing.apply(windowProgress(t, 0.0, durationSeconds)))

    fun textAt(t: Double): String {
        val v = valueAt(t)
        val factor = Math.pow(10.0, decimals.toDouble())
        val rounded = kotlin.math.round(v * factor) / factor
        val body =
            if (decimals == 0) {
                groupThousands(rounded.toLong())
            } else {
                val intPart = rounded.toLong()
                val frac = abs(rounded - intPart)
                val fracText =
                    (kotlin.math.round(frac * factor).toLong())
                        .toString()
                        .padStart(decimals, '0')
                groupThousands(intPart) + "." + fracText
            }
        return prefix + body + suffix
    }

    companion object {
        fun groupThousands(v: Long): String {
            val sign = if (v < 0) "-" else ""
            val digits = abs(v).toString()
            val sb = StringBuilder()
            digits.forEachIndexed { i, ch ->
                if (i > 0 && (digits.length - i) % 3 == 0) sb.append(',')
                sb.append(ch)
            }
            return sign + sb.toString()
        }
    }
}

/** Headline assembly: words drop in with rotation settle, keyword colored. */
class HeadlineEngine(
    private val text: String,
    private val box: Rect2,
    private val fontSize: Double = 40.0,
    private val color: Rgba = Rgba.WHITE,
    private val accentColor: Rgba = Rgba.fromHex("#FFC300"),
    private val accentWords: Set<String> = emptySet(),
    private val metrics: TextMetrics = ApproxMetrics,
    private val seed: Long = 11L,
) {
    fun placementsAt(t: Double): List<WordPlacement> {
        val lines = TextLayout.wrap(text, box.width, fontSize, metrics)
        val lh = metrics.lineHeight(fontSize)
        val startY =
            box.top + max(0.0, (box.height - lines.size * lh) / 2.0) +
                metrics.ascent(fontSize)
        val out = ArrayList<WordPlacement>()
        var index = 0
        lines.forEachIndexed { li, line ->
            val ws = TextLayout.words(line)
            val spaceW = metrics.measure(" ", fontSize, bold = true)
            val lineW =
                ws.sumOf { metrics.measure(it, fontSize, bold = true) } +
                    spaceW * max(0, ws.size - 1)
            var x = box.left + (box.width - lineW) / 2.0
            for (w in ws) {
                val ww = metrics.measure(w, fontSize, bold = true)
                val delay = index * 0.09
                val local = t - delay
                val spring = SpringSpec(210.0, 0.62)
                val scale = if (local < 0.0) 0.0 else spring.valueAt(local, 0.4, 1.0)
                val drop =
                    if (local < 0.0) {
                        -fontSize * 0.9
                    } else {
                        (1.0 - Easing.OUT_BOUNCE.apply(clamp01(local / 0.55))) * -fontSize * 0.9
                    }
                val rot =
                    hashSigned(seed, index.toLong()) * 0.10 *
                        (1.0 - clamp01(local / 0.5))
                val isAccent =
                    accentWords.any {
                        it.equals(w.trim('.', ',', '!', '?', ':'), true)
                    }
                out.add(
                    WordPlacement(
                        word = w,
                        index = index,
                        origin = Vec2(x, startY + li * lh + drop),
                        width = ww,
                        fontSize = fontSize,
                        scale = scale,
                        alpha = clamp01(local / 0.08),
                        rotation = rot,
                        color = if (isAccent) accentColor else color,
                        highlighted = isAccent,
                    ),
                )
                x += ww + spaceW
                index++
            }
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame {
        val b = FrameBuilder()
        for (p in placementsAt(t)) {
            if (p.alpha <= 0.01) continue
            b.text(
                p.word,
                p.origin,
                p.fontSize,
                Paint(p.color.scaleAlpha(p.alpha)),
                rotation = p.rotation,
                scaleX = p.scale,
                scaleY = p.scale,
                bold = true,
            )
        }
        return b.build(t, "headline")
    }
}
