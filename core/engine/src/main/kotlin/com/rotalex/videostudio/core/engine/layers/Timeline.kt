package com.rotalex.videostudio.core.engine.layers

import kotlin.math.abs

/** Timeline operations: timing edits, markers, timecode, snapping, overlaps. */
object Timeline {
    /** Layers active at [frame] (visible + timing), bottom-to-top. */
    fun activeLayers(
        scene: Scene,
        frame: Int,
    ): List<Layer> = SceneGraph.flatten(scene).map { it.layer }.filter { it.isRenderableAt(frame) }

    /** Trims a layer's start/end (clamped, start < end enforced). */
    fun trim(
        scene: Scene,
        id: LayerId,
        startFrame: Int,
        endFrame: Int,
    ): Scene {
        require(endFrame > startFrame) { "trim end must be after start" }
        return SceneGraph.updateLayer(scene, id) {
            it.copy(timing = it.timing.copy(startFrame = startFrame, endFrame = endFrame))
        }
    }

    /** Shifts a layer in time by [frames] (may go negative; validation flags it). */
    fun slip(
        scene: Scene,
        id: LayerId,
        frames: Int,
    ): Scene = SceneGraph.updateLayer(scene, id) { it.copy(timing = it.timing.shifted(frames)) }

    /** Sets time stretch (2.0 = half speed, duration doubles conceptually). */
    fun stretch(
        scene: Scene,
        id: LayerId,
        factor: Double,
    ): Scene {
        require(factor > 0.0) { "stretch must be positive" }
        return SceneGraph.updateLayer(scene, id) {
            it.copy(timing = it.timing.copy(stretch = factor))
        }
    }

    /** Sets the source in-point. */
    fun setInPoint(
        scene: Scene,
        id: LayerId,
        inPoint: Int,
    ): Scene = SceneGraph.updateLayer(scene, id) { it.copy(timing = it.timing.copy(inPoint = inPoint)) }

    /**
     * Splits a layer at [frame] into two adjacent layers; the second gets
     * id suffix "-b" and an adjusted in-point. No-op outside the layer span.
     */
    fun splitLayerAt(
        scene: Scene,
        id: LayerId,
        frame: Int,
    ): Scene {
        val layer = SceneGraph.find(scene, id) ?: return scene
        val end = minOf(layer.timing.endFrame, scene.durationFrames)
        if (frame <= layer.timing.startFrame || frame >= end) return scene
        val first = layer.copy(timing = layer.timing.copy(endFrame = frame))
        val localOffset = ((frame - layer.timing.startFrame) / layer.timing.stretch).toInt()
        val second =
            layer.copy(
                id = LayerId(layer.id.value + "-b"),
                name = layer.name + " (2)",
                timing =
                    layer.timing.copy(
                        startFrame = frame,
                        inPoint = layer.timing.inPoint + localOffset,
                    ),
            )
        val parentId = SceneGraph.parentOf(scene, id)
        val node = SceneGraph.flatten(scene).first { it.layer.id == id }
        var result = SceneGraph.updateLayer(scene, id) { first }
        result = SceneGraph.addLayer(result, parentId, second, node.indexInParent + 1)
        return result
    }

    /** Adds a marker, keeping markers sorted by frame. */
    fun addMarker(
        scene: Scene,
        marker: SceneMarker,
    ): Scene = scene.copy(markers = (scene.markers + marker).sortedBy { it.frame })

    /** Removes markers at [frame]. */
    fun removeMarkersAt(
        scene: Scene,
        frame: Int,
    ): Scene = scene.copy(markers = scene.markers.filter { it.frame != frame })

    /** Markers in [fromFrame, toFrame]. */
    fun markersInRange(
        scene: Scene,
        fromFrame: Int,
        toFrame: Int,
    ): List<SceneMarker> = scene.markers.filter { it.frame in fromFrame..toFrame }

    /** Nearest marker to [frame], or null. */
    fun nearestMarker(
        scene: Scene,
        frame: Int,
    ): SceneMarker? = scene.markers.minByOrNull { abs(it.frame - frame) }

    /** Frame to HH:MM:SS:FF timecode at [fps]. */
    fun frameToTimecode(
        frame: Int,
        fps: Int,
    ): String {
        require(fps > 0) { "fps must be positive" }
        val totalSeconds = frame / fps
        val frames = frame % fps
        val seconds = totalSeconds % 60
        val minutes = (totalSeconds / 60) % 60
        val hours = totalSeconds / 3600

        fun pad(value: Int): String = value.toString().padStart(2, '0')
        return "${pad(hours)}:${pad(minutes)}:${pad(seconds)}:${pad(frames)}"
    }

    /** Parses HH:MM:SS:FF (or MM:SS:FF) timecode to a frame. */
    fun timecodeToFrame(
        timecode: String,
        fps: Int,
    ): Int {
        val parts =
            timecode.trim().split(":").map {
                it.toIntOrNull() ?: throw IllegalArgumentException("bad timecode: $timecode")
            }
        require(parts.size in 3..4) { "bad timecode: $timecode" }
        val (hours, minutes, seconds, frames) =
            if (parts.size == 4) {
                listOf(parts[0], parts[1], parts[2], parts[3])
            } else {
                listOf(0, parts[0], parts[1], parts[2])
            }
        require(frames in 0 until fps) { "frame component out of range for fps $fps" }
        return ((hours * 60 + minutes) * 60 + seconds) * fps + frames
    }

    /**
     * Snaps [frame] to the nearest marker or layer edge within [threshold]
     * frames; returns the input when nothing is close.
     */
    fun snapFrame(
        scene: Scene,
        frame: Int,
        threshold: Int = 5,
    ): Int {
        val candidates = mutableListOf<Int>()
        candidates.addAll(scene.markers.map { it.frame })
        for (node in SceneGraph.flatten(scene)) {
            candidates.add(node.layer.timing.startFrame)
            if (node.layer.timing.endFrame != Int.MAX_VALUE) {
                candidates.add(node.layer.timing.endFrame)
            }
        }
        candidates.add(0)
        candidates.add(scene.durationFrames)
        val nearest = candidates.minByOrNull { abs(it - frame) } ?: return frame
        return if (abs(nearest - frame) <= threshold) nearest else frame
    }

    /** Pairs of top-level layers whose timing overlaps. */
    fun overlappingPairs(scene: Scene): List<Pair<LayerId, LayerId>> {
        val result = mutableListOf<Pair<LayerId, LayerId>>()
        val layers = scene.layers
        for (i in layers.indices) {
            for (j in i + 1 until layers.size) {
                val a = layers[i].timing
                val b = layers[j].timing
                val aEnd = minOf(a.endFrame, scene.durationFrames)
                val bEnd = minOf(b.endFrame, scene.durationFrames)
                if (a.startFrame < bEnd && b.startFrame < aEnd) {
                    result.add(layers[i].id to layers[j].id)
                }
            }
        }
        return result
    }

    /** Frame ranges with no active top-level layer (gaps). */
    fun gaps(scene: Scene): List<IntRange> {
        val covered = BooleanArray(scene.durationFrames)
        for (layer in scene.layers) {
            val start = maxOf(0, layer.timing.startFrame)
            val end = minOf(scene.durationFrames, layer.timing.endFrame)
            for (frame in start until end) covered[frame] = true
        }
        val result = mutableListOf<IntRange>()
        var gapStart: Int? = null
        for (frame in covered.indices) {
            if (!covered[frame] && gapStart == null) gapStart = frame
            if (covered[frame] && gapStart != null) {
                result.add(gapStart until frame)
                gapStart = null
            }
        }
        if (gapStart != null) result.add(gapStart until scene.durationFrames)
        return result
    }

    /** Retime: scales scene duration and every layer timing by [factor]. */
    fun retime(
        scene: Scene,
        factor: Double,
    ): Scene {
        require(factor > 0.0) { "factor must be positive" }

        fun scaleFrame(frame: Int): Int = if (frame == Int.MAX_VALUE) frame else (frame * factor).toInt()
        val retimed =
            SceneGraph.mapLayers(scene) { layer ->
                layer.copy(
                    timing =
                        layer.timing.copy(
                            startFrame = scaleFrame(layer.timing.startFrame),
                            endFrame = scaleFrame(layer.timing.endFrame),
                        ),
                )
            }
        return retimed.copy(
            durationFrames = maxOf(1, (scene.durationFrames * factor).toInt()),
            markers = scene.markers.map { it.copy(frame = (it.frame * factor).toInt()) },
        )
    }
}
