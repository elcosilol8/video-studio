package com.rotalex.videostudio.core.engine.web

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** Web editor timeline model (#91): pure, testable state the browser UI renders.
 *  All times are integer frames at the document fps; seconds/ms are views.
 *  Editing operations return new documents (immutable) so undo is snapshot-based
 *  at the command layer and every op can be property-tested. */

data class Timecode(
    val hours: Int,
    val minutes: Int,
    val seconds: Int,
    val frames: Int,
    val fps: Int,
    val dropFrame: Boolean = false,
) {
    override fun toString(): String {
        val sep = if (dropFrame) ";" else ":"
        return "%02d:%02d:%02d%s%02d".format(hours, minutes, seconds, sep, frames)
    }

    companion object {
        fun fromFrames(
            totalFrames: Long,
            fps: Int,
        ): Timecode {
            require(fps > 0)
            val f = totalFrames.coerceAtLeast(0)
            val frames = (f % fps).toInt()
            val totalSeconds = f / fps
            return Timecode(
                (totalSeconds / 3600).toInt(),
                ((totalSeconds / 60) % 60).toInt(),
                (totalSeconds % 60).toInt(),
                frames,
                fps,
            )
        }

        fun parse(
            text: String,
            fps: Int,
        ): Long? {
            val parts = text.trim().replace(';', ':').split(':')
            if (parts.size !in 2..4) return null
            val nums = parts.map { it.toLongOrNull() ?: return null }
            val (h, m, s, f) =
                when (nums.size) {
                    2 -> listOf(0L, 0L, nums[0], nums[1])
                    3 -> listOf(0L, nums[0], nums[1], nums[2])
                    else -> nums
                }
            if (m !in 0..59 || s !in 0..59 || f !in 0 until fps || h < 0) return null
            return ((h * 3600 + m * 60 + s) * fps) + f
        }

        fun formatMs(ms: Long): String {
            val totalSeconds = ms / 1000
            val m = totalSeconds / 60
            val s = totalSeconds % 60
            val millis = (ms % 1000) / 10
            return if (m >= 60) {
                "%d:%02d:%02d.%02d".format(m / 60, m % 60, s, millis)
            } else {
                "%d:%02d.%02d".format(m, s, millis)
            }
        }
    }
}

object FrameMath {
    fun msToFrames(
        ms: Long,
        fps: Int,
    ): Long = (ms * fps + 500) / 1000

    fun framesToMs(
        frames: Long,
        fps: Int,
    ): Long = (frames * 1000 + fps / 2) / fps

    fun secondsToFrames(
        seconds: Double,
        fps: Int,
    ): Long = (seconds * fps).roundToLong()

    fun framesToSeconds(
        frames: Long,
        fps: Int,
    ): Double = frames.toDouble() / fps

    /** Ruler tick step (frames) for a zoom level: smallest nice step >= minPx apart. */
    fun rulerStepFrames(
        pxPerFrame: Double,
        fps: Int,
        minPx: Double = 80.0,
    ): Long {
        val stepsSeconds = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800, 3600)
        val frameSteps = listOf(1L, 2, 5, 10, 15) + stepsSeconds.map { it.toLong() * fps }
        return frameSteps.firstOrNull { it * pxPerFrame >= minPx } ?: frameSteps.last()
    }

    fun snap(
        frame: Long,
        candidates: Collection<Long>,
        thresholdFrames: Long,
    ): Long {
        if (thresholdFrames <= 0) return frame
        val best = candidates.minByOrNull { abs(it - frame) } ?: return frame
        return if (abs(best - frame) <= thresholdFrames) best else frame
    }
}

enum class TrackKind { VIDEO, AUDIO, TEXT, EFFECT, CAPTION }

enum class BlendMode { NORMAL, MULTIPLY, SCREEN, OVERLAY, ADD, DIFFERENCE }

data class Keyframe(
    val frame: Long,
    val value: Double,
    val easing: Easing = Easing.LINEAR,
) {
    fun toJson() =
        jsonObj {
            "frame" to frame
            "value" to value
            "easing" to easing.name.lowercase()
        }
}

enum class Easing {
    LINEAR,
    HOLD,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    EASE_IN_CUBIC,
    EASE_OUT_CUBIC,
    EASE_IN_OUT_CUBIC,
    EASE_OUT_BACK,
    EASE_OUT_BOUNCE,
    EASE_OUT_ELASTIC,
    ;

    fun apply(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return when (this) {
            LINEAR -> x
            HOLD -> if (x < 1.0) 0.0 else 1.0
            EASE_IN -> x * x
            EASE_OUT -> 1 - (1 - x) * (1 - x)
            EASE_IN_OUT -> if (x < 0.5) 2 * x * x else 1 - (-2 * x + 2).let { it * it } / 2
            EASE_IN_CUBIC -> x * x * x
            EASE_OUT_CUBIC -> 1 - (1 - x).let { it * it * it }
            EASE_IN_OUT_CUBIC ->
                if (x < 0.5) {
                    4 * x * x * x
                } else {
                    1 - (-2 * x + 2).let { it * it * it } / 2
                }
            EASE_OUT_BACK -> {
                val c = 1.70158
                1 + (c + 1) * (x - 1).let { it * it * it } +
                    c * (x - 1) * (x - 1)
            }
            EASE_OUT_BOUNCE -> bounce(x)
            EASE_OUT_ELASTIC ->
                if (x == 0.0 || x == 1.0) {
                    x
                } else {
                    Math.pow(2.0, -10 * x) * kotlin.math.sin((x * 10 - 0.75) * (2 * Math.PI / 3)) + 1
                }
        }
    }

    private fun bounce(x: Double): Double {
        val n = 7.5625
        val d = 2.75
        return when {
            x < 1 / d -> n * x * x
            x < 2 / d -> n * (x - 1.5 / d).let { it * it } + 0.75
            x < 2.5 / d -> n * (x - 2.25 / d).let { it * it } + 0.9375
            else -> n * (x - 2.625 / d).let { it * it } + 0.984375
        }
    }

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.name.equals(s, true) }
    }
}

data class AnimatedProperty(
    val name: String,
    val keyframes: List<Keyframe> = emptyList(),
    val staticValue: Double = 0.0,
) {
    fun valueAt(frame: Long): Double {
        if (keyframes.isEmpty()) return staticValue
        val sorted = keyframes.sortedBy { it.frame }
        if (frame <= sorted.first().frame) return sorted.first().value
        if (frame >= sorted.last().frame) return sorted.last().value
        val idx = sorted.indexOfLast { it.frame <= frame }
        val a = sorted[idx]
        val b = sorted[idx + 1]
        if (b.frame == a.frame) return b.value
        val t = (frame - a.frame).toDouble() / (b.frame - a.frame)
        return a.value + (b.value - a.value) * a.easing.apply(t)
    }

    fun withKeyframe(kf: Keyframe): AnimatedProperty {
        val rest = keyframes.filter { it.frame != kf.frame }
        return copy(keyframes = (rest + kf).sortedBy { it.frame })
    }

    fun withoutKeyframe(frame: Long) = copy(keyframes = keyframes.filter { it.frame != frame })

    fun moveKeyframe(
        from: Long,
        to: Long,
    ): AnimatedProperty {
        val kf = keyframes.firstOrNull { it.frame == from } ?: return this
        return withoutKeyframe(from).withKeyframe(kf.copy(frame = to))
    }

    fun shifted(delta: Long) = copy(keyframes = keyframes.map { it.copy(frame = it.frame + delta) })

    fun toJson() =
        jsonObj {
            "name" to name
            "staticValue" to staticValue
            "keyframes" to jsonArr(keyframes.sortedBy { it.frame }.map { it.toJson() })
        }
}

data class Clip(
    val id: String,
    val trackId: String,
    val name: String,
    val startFrame: Long,
    val durationFrames: Long,
    val sourceInFrame: Long = 0,
    val sourceDurationFrames: Long = durationFrames,
    val assetId: String? = null,
    val presetId: String? = null,
    val speed: Double = 1.0,
    val opacity: Double = 1.0,
    val volumeDb: Double = 0.0,
    val blend: BlendMode = BlendMode.NORMAL,
    val locked: Boolean = false,
    val muted: Boolean = false,
    val hidden: Boolean = false,
    val groupId: String? = null,
    val colorLabel: String? = null,
    val properties: List<AnimatedProperty> = emptyList(),
    val text: String? = null,
    val fadeInFrames: Long = 0,
    val fadeOutFrames: Long = 0,
) {
    val endFrame: Long get() = startFrame + durationFrames
    val sourceOutFrame: Long get() = sourceInFrame + (durationFrames * speed).roundToLong()

    fun contains(frame: Long) = frame in startFrame until endFrame

    fun overlaps(other: Clip) = startFrame < other.endFrame && other.startFrame < endFrame

    fun property(name: String): AnimatedProperty? = properties.firstOrNull { it.name == name }

    fun opacityAt(frame: Long): Double {
        var o = property("opacity")?.valueAt(frame - startFrame) ?: opacity
        if (fadeInFrames > 0 && frame - startFrame < fadeInFrames) {
            o *= (frame - startFrame).toDouble() / fadeInFrames
        }
        if (fadeOutFrames > 0 && endFrame - frame <= fadeOutFrames) {
            o *= (endFrame - frame).toDouble() / fadeOutFrames
        }
        return o.coerceIn(0.0, 1.0)
    }

    fun toJson() =
        jsonObj {
            "id" to id
            "trackId" to trackId
            "name" to name
            "startFrame" to startFrame
            "durationFrames" to durationFrames
            "sourceInFrame" to sourceInFrame
            "sourceDurationFrames" to sourceDurationFrames
            putIf("assetId", assetId?.let { JsonString(it) })
            putIf("presetId", presetId?.let { JsonString(it) })
            "speed" to speed
            "opacity" to opacity
            "volumeDb" to volumeDb
            "blend" to blend.name.lowercase()
            "locked" to locked
            "muted" to muted
            "hidden" to hidden
            putIf("groupId", groupId?.let { JsonString(it) })
            putIf("colorLabel", colorLabel?.let { JsonString(it) })
            "properties" to jsonArr(properties.map { it.toJson() })
            putIf("text", text?.let { JsonString(it) })
            "fadeInFrames" to fadeInFrames
            "fadeOutFrames" to fadeOutFrames
        }

    companion object {
        fun fromJson(o: JsonObject): Clip? {
            val id = o.string("id") ?: return null
            val trackId = o.string("trackId") ?: return null
            return Clip(
                id,
                trackId,
                o.string("name") ?: "",
                o.long("startFrame") ?: 0,
                o.long("durationFrames") ?: 0,
                o.long("sourceInFrame") ?: 0,
                o.long("sourceDurationFrames") ?: (o.long("durationFrames") ?: 0),
                o.string("assetId"),
                o.string("presetId"),
                o.double("speed") ?: 1.0,
                o.double("opacity") ?: 1.0,
                o.double("volumeDb") ?: 0.0,
                BlendMode.entries.firstOrNull { it.name.equals(o.string("blend"), true) }
                    ?: BlendMode.NORMAL,
                o.bool("locked") ?: false,
                o.bool("muted") ?: false,
                o.bool("hidden") ?: false,
                o.string("groupId"),
                o.string("colorLabel"),
                (o.arr("properties")?.items ?: emptyList()).mapNotNull { p ->
                    val po = p.asObject() ?: return@mapNotNull null
                    AnimatedProperty(
                        po.string("name") ?: return@mapNotNull null,
                        (po.arr("keyframes")?.items ?: emptyList()).mapNotNull { k ->
                            val ko = k.asObject() ?: return@mapNotNull null
                            Keyframe(
                                ko.long("frame") ?: 0,
                                ko.double("value") ?: 0.0,
                                Easing.parse(ko.string("easing")) ?: Easing.LINEAR,
                            )
                        },
                        po.double("staticValue") ?: 0.0,
                    )
                },
                o.string("text"),
                o.long("fadeInFrames") ?: 0,
                o.long("fadeOutFrames") ?: 0,
            )
        }
    }
}

data class Track(
    val id: String,
    val kind: TrackKind,
    val name: String,
    val locked: Boolean = false,
    val muted: Boolean = false,
    val hidden: Boolean = false,
    val solo: Boolean = false,
    val heightPx: Int = 56,
    val color: String? = null,
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "kind" to kind.name.lowercase()
            "name" to name
            "locked" to locked
            "muted" to muted
            "hidden" to hidden
            "solo" to solo
            "heightPx" to heightPx
            putIf("color", color?.let { JsonString(it) })
        }
}

data class Marker(
    val id: String,
    val frame: Long,
    val label: String,
    val color: String = "#FFC300",
    val durationFrames: Long = 0,
) {
    fun toJson() =
        jsonObj {
            "id" to id
            "frame" to frame
            "label" to label
            "color" to color
            "durationFrames" to durationFrames
        }
}

data class TimelineDocument(
    val fps: Int = 30,
    val width: Int = 1080,
    val height: Int = 1920,
    val tracks: List<Track> = emptyList(),
    val clips: List<Clip> = emptyList(),
    val markers: List<Marker> = emptyList(),
    val inFrame: Long? = null,
    val outFrame: Long? = null,
    val background: String = "#0A1128",
) {
    val durationFrames: Long get() = clips.maxOfOrNull { it.endFrame } ?: 0
    val durationMs: Long get() = FrameMath.framesToMs(durationFrames, fps)

    fun track(id: String) = tracks.firstOrNull { it.id == id }

    fun clip(id: String) = clips.firstOrNull { it.id == id }

    fun clipsOn(trackId: String) =
        clips
            .filter { it.trackId == trackId }
            .sortedBy { it.startFrame }

    fun clipsAt(frame: Long) = clips.filter { it.contains(frame) && !it.hidden }

    fun audibleClipsAt(frame: Long): List<Clip> {
        val soloTracks = tracks.filter { it.solo }.map { it.id }.toSet()
        return clips.filter { clip ->
            clip.contains(frame) &&
                !clip.muted &&
                track(clip.trackId)?.let { t ->
                    !t.muted &&
                        (soloTracks.isEmpty() || t.id in soloTracks)
                } == true
        }
    }

    fun snapCandidates(
        excludeClipIds: Set<String> = emptySet(),
        includePlayhead: Long? = null,
    ): List<Long> {
        val out = mutableListOf<Long>(0, durationFrames)
        clips.filter { it.id !in excludeClipIds }.forEach {
            out += it.startFrame
            out += it.endFrame
        }
        markers.forEach { out += it.frame }
        inFrame?.let { out += it }
        outFrame?.let { out += it }
        includePlayhead?.let { out += it }
        return out.distinct().sorted()
    }

    fun gapsOn(trackId: String): List<Pair<Long, Long>> {
        val sorted = clipsOn(trackId)
        val gaps = mutableListOf<Pair<Long, Long>>()
        var cursor = 0L
        for (clip in sorted) {
            if (clip.startFrame > cursor) gaps += cursor to clip.startFrame
            cursor = max(cursor, clip.endFrame)
        }
        return gaps
    }

    fun overlaps(): List<Pair<Clip, Clip>> {
        val out = mutableListOf<Pair<Clip, Clip>>()
        for (track in tracks) {
            val sorted = clipsOn(track.id)
            for (i in sorted.indices) {
                for (j in i + 1 until sorted.size) {
                    if (sorted[i].overlaps(sorted[j])) out += sorted[i] to sorted[j]
                }
            }
        }
        return out
    }

    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (fps !in setOf(12, 15, 24, 25, 30, 48, 50, 60)) issues += "unsupported fps $fps"
        if (width !in 16..7680 || height !in 16..7680) issues += "canvas size out of range"
        val trackIds = tracks.map { it.id }.toSet()
        if (trackIds.size != tracks.size) issues += "duplicate track id"
        if (clips.map { it.id }.toSet().size != clips.size) issues += "duplicate clip id"
        for (clip in clips) {
            if (clip.trackId !in trackIds) issues += "clip ${clip.id} on unknown track"
            if (clip.startFrame < 0) issues += "clip ${clip.id} starts before 0"
            if (clip.durationFrames <= 0) issues += "clip ${clip.id} has no duration"
            if (clip.speed <= 0 || clip.speed > 16) issues += "clip ${clip.id} speed out of range"
            if (clip.opacity !in 0.0..1.0) issues += "clip ${clip.id} opacity out of range"
            if (clip.sourceInFrame < 0) issues += "clip ${clip.id} source in before 0"
            if (clip.sourceOutFrame > clip.sourceDurationFrames && clip.sourceDurationFrames > 0) {
                issues += "clip ${clip.id} exceeds source media"
            }
            if (clip.fadeInFrames + clip.fadeOutFrames > clip.durationFrames) {
                issues += "clip ${clip.id} fades exceed duration"
            }
        }
        overlaps().forEach { issues += "clips ${it.first.id} and ${it.second.id} overlap" }
        if (inFrame != null && outFrame != null && inFrame >= outFrame) {
            issues += "in point must be before out point"
        }
        return issues
    }

    fun toJson() =
        jsonObj {
            "fps" to fps
            "width" to width
            "height" to height
            "durationMs" to durationMs
            "background" to background
            "tracks" to jsonArr(tracks.map { it.toJson() })
            "clips" to jsonArr(clips.map { it.toJson() })
            "markers" to jsonArr(markers.map { it.toJson() })
            putIf("inFrame", inFrame?.let { JsonNumber.of(it) })
            putIf("outFrame", outFrame?.let { JsonNumber.of(it) })
        }

    companion object {
        fun fromJson(o: JsonObject): TimelineDocument =
            TimelineDocument(
                o.int("fps") ?: 30,
                o.int("width") ?: 1080,
                o.int("height") ?: 1920,
                (o.arr("tracks")?.items ?: emptyList()).mapNotNull { t ->
                    val to = t.asObject() ?: return@mapNotNull null
                    Track(
                        to.string("id") ?: return@mapNotNull null,
                        TrackKind.entries.firstOrNull { it.name.equals(to.string("kind"), true) }
                            ?: TrackKind.VIDEO,
                        to.string("name") ?: "",
                        to.bool("locked") ?: false,
                        to.bool("muted") ?: false,
                        to.bool("hidden") ?: false,
                        to.bool("solo") ?: false,
                        to.int("heightPx") ?: 56,
                        to.string("color"),
                    )
                },
                (o.arr("clips")?.items ?: emptyList()).mapNotNull {
                    it.asObject()?.let { c -> Clip.fromJson(c) }
                },
                (o.arr("markers")?.items ?: emptyList()).mapNotNull { m ->
                    val mo = m.asObject() ?: return@mapNotNull null
                    Marker(
                        mo.string("id") ?: return@mapNotNull null,
                        mo.long("frame") ?: 0,
                        mo.string("label") ?: "",
                        mo.string("color") ?: "#FFC300",
                        mo.long("durationFrames") ?: 0,
                    )
                },
                o.long("inFrame"),
                o.long("outFrame"),
                o.string("background") ?: "#0A1128",
            )

        fun empty(
            fps: Int = 30,
            width: Int = 1080,
            height: Int = 1920,
        ) = TimelineDocument(
            fps,
            width,
            height,
            tracks =
                listOf(
                    Track("trk_text", TrackKind.TEXT, "Text"),
                    Track("trk_video", TrackKind.VIDEO, "Video"),
                    Track("trk_audio", TrackKind.AUDIO, "Audio"),
                ),
        )
    }
}
