package com.rotalex.videostudio.core.engine.htmlbackend

import com.rotalex.videostudio.core.engine.script.DrawCommand
import com.rotalex.videostudio.core.engine.script.ScriptColor

/**
 * Declarative scene model for the optional HTML backend (idea 58).
 *
 * The HTML backend is a second renderer beside Compose/Skia, driven through
 * the Bloodmotion CLI. A scene is pure data: composition size, timing,
 * elements, and keyframe tracks. [HtmlGenerator] turns it into a single
 * self-contained HTML document whose `seek(t)` function is a pure function
 * of time — the determinism contract Bloodmotion (and any frame-accurate
 * renderer) requires. No wall clock, no randomness, no network fetches.
 */

/** Easing curves available to keyframe tracks; names are stable wire values. */
public enum class HtmlEasing(
    public val wireName: String,
) {
    LINEAR("linear"),
    EASE_IN("easeIn"),
    EASE_OUT("easeOut"),
    EASE_IN_OUT("easeInOut"),
    EASE_OUT_BACK("easeOutBack"),
    STEP("step"),
    ;

    /** Applies the curve to normalized progress [t] (clamped to 0..1). */
    public fun apply(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return when (this) {
            LINEAR -> x
            EASE_IN -> x * x * x
            EASE_OUT -> 1.0 - (1.0 - x) * (1.0 - x) * (1.0 - x)
            EASE_IN_OUT -> if (x < 0.5) 4 * x * x * x else 1 - Math.pow(-2 * x + 2, 3.0) / 2
            EASE_OUT_BACK -> {
                val c1 = 1.70158
                val c3 = c1 + 1
                1 + c3 * Math.pow(x - 1, 3.0) + c1 * Math.pow(x - 1, 2.0)
            }
            STEP -> if (x >= 1.0) 1.0 else 0.0
        }
    }

    public companion object {
        /** Parses a wire name; null when unknown. */
        public fun fromWire(name: String): HtmlEasing? = entries.firstOrNull { it.wireName == name }
    }
}

/** Animatable element properties. */
public enum class HtmlProperty(
    public val wireName: String,
) {
    X("x"),
    Y("y"),
    WIDTH("width"),
    HEIGHT("height"),
    OPACITY("opacity"),
    SCALE("scale"),
    ROTATION_DEG("rotationDeg"),
    ;

    public companion object {
        /** Parses a wire name; null when unknown. */
        public fun fromWire(name: String): HtmlProperty? = entries.firstOrNull { it.wireName == name }
    }
}

/** One keyframe: value of a property at [timeSeconds]. */
public data class HtmlKeyframe(
    public val timeSeconds: Double,
    public val value: Double,
    public val easingToNext: HtmlEasing = HtmlEasing.LINEAR,
) {
    init {
        require(timeSeconds >= 0.0 && timeSeconds.isFinite()) { "keyframe time must be finite and >= 0" }
        require(value.isFinite()) { "keyframe value must be finite" }
    }
}

/** Keyframe track for one property of one element; keyframes sorted by time. */
public data class HtmlTrack(
    public val property: HtmlProperty,
    public val keyframes: List<HtmlKeyframe>,
) {
    init {
        require(keyframes.isNotEmpty()) { "track needs at least one keyframe" }
        require(keyframes.zipWithNext().all { (a, b) -> b.timeSeconds > a.timeSeconds }) {
            "keyframes must be strictly increasing in time"
        }
    }

    /** Interpolated value at [timeSeconds]; holds the ends outside the range. */
    public fun valueAt(timeSeconds: Double): Double {
        if (timeSeconds <= keyframes.first().timeSeconds) return keyframes.first().value
        if (timeSeconds >= keyframes.last().timeSeconds) return keyframes.last().value
        val index = keyframes.indexOfLast { it.timeSeconds <= timeSeconds }
        val from = keyframes[index]
        val to = keyframes[index + 1]
        val span = to.timeSeconds - from.timeSeconds
        val progress = (timeSeconds - from.timeSeconds) / span
        val eased = from.easingToNext.apply(progress)
        return from.value + (to.value - from.value) * eased
    }
}

/** Base type of scene elements. Ids are unique within a scene and CSS-safe. */
public sealed interface HtmlElement {
    public val id: String
    public val tracks: List<HtmlTrack>

    /** Track for [property], or null. */
    public fun track(property: HtmlProperty): HtmlTrack? = tracks.firstOrNull { it.property == property }

    /** Validates element-specific invariants; returns problems (empty = valid). */
    public fun problems(): List<String>

    /** Filled/stroked rectangle. */
    public data class Rect(
        override val id: String,
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val fill: Long,
        public val cornerRadius: Double = 0.0,
        public val stroke: Long? = null,
        public val strokeWidth: Double = 0.0,
        override val tracks: List<HtmlTrack> = emptyList(),
    ) : HtmlElement {
        override fun problems(): List<String> =
            buildList {
                if (width < 0 || height < 0) add("$id: negative size ${width}x$height")
                if (cornerRadius < 0) add("$id: negative corner radius")
                if (strokeWidth < 0) add("$id: negative stroke width")
                if (!x.isFinite() || !y.isFinite()) add("$id: non-finite position")
            }
    }

    /** Ellipse inscribed in a box (circle when width == height). */
    public data class Ellipse(
        override val id: String,
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val fill: Long,
        override val tracks: List<HtmlTrack> = emptyList(),
    ) : HtmlElement {
        override fun problems(): List<String> =
            buildList {
                if (width < 0 || height < 0) add("$id: negative size ${width}x$height")
            }
    }

    /** Straight line segment. */
    public data class Line(
        override val id: String,
        public val x1: Double,
        public val y1: Double,
        public val x2: Double,
        public val y2: Double,
        public val stroke: Long,
        public val strokeWidth: Double,
        override val tracks: List<HtmlTrack> = emptyList(),
    ) : HtmlElement {
        override fun problems(): List<String> =
            buildList {
                if (strokeWidth <= 0) add("$id: stroke width must be positive")
                if (listOf(x1, y1, x2, y2).any { !it.isFinite() }) add("$id: non-finite endpoint")
            }
    }

    /** Single text block; wrapping is explicit via [maxWidthPx], never implicit. */
    public data class Text(
        override val id: String,
        public val text: String,
        public val x: Double,
        public val y: Double,
        public val sizePx: Double,
        public val fill: Long,
        public val fontFamily: String = "sans-serif",
        public val bold: Boolean = false,
        public val align: String = "left",
        public val maxWidthPx: Double? = null,
        public val lineHeight: Double = 1.2,
        override val tracks: List<HtmlTrack> = emptyList(),
    ) : HtmlElement {
        override fun problems(): List<String> =
            buildList {
                if (text.isEmpty()) add("$id: empty text")
                if (text.length > 4096) add("$id: text exceeds 4096 chars")
                if (sizePx <= 0 || sizePx > 1024) add("$id: font size out of range: $sizePx")
                if (align !in setOf("left", "center", "right")) add("$id: invalid align '$align'")
                if (fontFamily.isBlank() || fontFamily.any { it in ";{}<>" }) {
                    add("$id: unsafe font family '$fontFamily'")
                }
                if (maxWidthPx != null && maxWidthPx <= 0) add("$id: maxWidthPx must be positive")
                if (lineHeight <= 0 || lineHeight > 4) add("$id: lineHeight out of range")
            }
    }

    /**
     * Raster image. [src] must be a workspace-relative path or a data URI;
     * remote URLs are rejected by validation (determinism + offline renders).
     */
    public data class Image(
        override val id: String,
        public val src: String,
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val fit: String = "cover",
        override val tracks: List<HtmlTrack> = emptyList(),
    ) : HtmlElement {
        override fun problems(): List<String> =
            buildList {
                if (width <= 0 || height <= 0) add("$id: image size must be positive")
                if (fit !in setOf("cover", "contain", "fill")) add("$id: invalid fit '$fit'")
                if (src.startsWith("http://") || src.startsWith("https://") || src.startsWith("//")) {
                    add("$id: remote image sources are forbidden in deterministic scenes")
                }
                if (src.contains("..")) add("$id: image src must not contain '..'")
                if (src.isBlank()) add("$id: empty image src")
            }
    }

    /**
     * Script layer baked to draw commands by the host evaluator. The HTML
     * backend replays commands on a canvas; the script source itself never
     * runs in the browser, which keeps one semantics (the built-in
     * interpreter) across backends. [commandsByFrame] maps frame index to
     * that frame's commands; missing frames hold the previous frame.
     */
    public data class ScriptCanvas(
        override val id: String,
        public val x: Double,
        public val y: Double,
        public val width: Double,
        public val height: Double,
        public val scriptHash: String,
        public val commandsByFrame: Map<Long, List<DrawCommand>>,
        override val tracks: List<HtmlTrack> = emptyList(),
    ) : HtmlElement {
        override fun problems(): List<String> =
            buildList {
                if (width <= 0 || height <= 0) add("$id: canvas size must be positive")
                if (scriptHash.length != 64 || scriptHash.any { it !in '0'..'9' && it !in 'a'..'f' }) {
                    add("$id: scriptHash must be a SHA-256 hex digest")
                }
                if (commandsByFrame.keys.any { it < 0 }) add("$id: negative frame index")
                val total = commandsByFrame.values.sumOf { it.size }
                if (total > 500_000) add("$id: baked commands exceed 500000 ($total)")
            }
    }
}

/** A complete composition for the HTML backend. */
public data class HtmlScene(
    public val width: Int,
    public val height: Int,
    public val fps: Double,
    public val durationSeconds: Double,
    public val background: Long,
    public val elements: List<HtmlElement>,
    public val title: String = "composition",
) {
    init {
        require(width in 16..7680 && height in 16..7680) { "scene size out of range: ${width}x$height" }
        require(fps > 0.0 && fps <= 240.0) { "fps out of range: $fps" }
        require(durationSeconds > 0.0 && durationSeconds <= 3600.0) {
            "duration out of range: $durationSeconds"
        }
    }

    /** Total frames at [fps] (rounded), at least 1. */
    public val totalFrames: Long get() = maxOf(1L, Math.round(durationSeconds * fps))

    /** Frame time in seconds for [frameIndex]. */
    public fun frameTime(frameIndex: Long): Double = frameIndex / fps

    /** All validation problems; empty means the scene may be generated. */
    public fun problems(): List<String> =
        buildList {
            if (elements.size > 4096) add("scene has ${elements.size} elements (limit 4096)")
            val ids = HashSet<String>()
            for (element in elements) {
                if (!ID_PATTERN.matches(element.id)) {
                    add("element id '${element.id}' must match ${ID_PATTERN.pattern}")
                }
                if (!ids.add(element.id)) add("duplicate element id '${element.id}'")
                addAll(element.problems())
                val properties = HashSet<HtmlProperty>()
                for (track in element.tracks) {
                    if (!properties.add(track.property)) {
                        add("${element.id}: duplicate track for ${track.property.wireName}")
                    }
                    val last = track.keyframes.last().timeSeconds
                    if (last > durationSeconds) {
                        add("${element.id}: track ${track.property.wireName} ends at $last beyond duration")
                    }
                }
            }
            if (title.length > 256) add("title exceeds 256 chars")
        }

    /** Throws [IllegalArgumentException] listing every problem when invalid. */
    public fun requireValid() {
        val problems = problems()
        require(problems.isEmpty()) {
            "invalid HTML scene (${problems.size} problems): ${problems.joinToString("; ")}"
        }
    }

    /** Element lookup by id. */
    public fun element(id: String): HtmlElement? = elements.firstOrNull { it.id == id }

    public companion object {
        /** CSS-safe element ids. */
        public val ID_PATTERN: Regex = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,63}")

        /** Vertical 1080x1920 preset used by the Reel pipeline. */
        public fun verticalReel(
            durationSeconds: Double,
            background: Long,
            elements: List<HtmlElement>,
            fps: Double = 30.0,
        ): HtmlScene = HtmlScene(1080, 1920, fps, durationSeconds, background, elements)
    }
}

/** CSS color for an ARGB long (shared with the generator). */
public fun argbToCss(argb: Long): String = ScriptColor.toCssRgba(argb)
