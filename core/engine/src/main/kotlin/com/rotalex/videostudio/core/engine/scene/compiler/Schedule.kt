package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*

/**
 * Planificación temporal de una escena compilada: qué layers están activos
 * en cada frame, qué cues caen dónde y en qué segmentos el conjunto activo
 * es constante (base para partir el render en chunks cacheables).
 */
class Schedule(
    val doc: SceneDoc,
    /** Layers habilitados en orden z. */
    val layers: List<LayerDoc>,
    /** Cues ordenados por (frame, id). */
    val cues: List<CueDoc>,
) {
    /** Layers activos en [frame], en orden z (fondo primero). */
    fun activeLayers(frame: Frame): List<LayerDoc> = layers.filter { frame in it.range }

    fun activeLayerIds(frame: Frame): List<LayerId> = activeLayers(frame).map { it.id }

    fun isActive(
        layer: LayerId,
        frame: Frame,
    ): Boolean = layers.any { it.id == layer && frame in it.range }

    fun cuesAt(frame: Frame): List<CueDoc> = cues.filter { it.frame == frame }

    /** Cues en [from, toExclusive), ordenados. */
    fun cuesBetween(
        from: Frame,
        toExclusive: Frame,
    ): List<CueDoc> = cues.filter { it.frame >= from && it.frame < toExclusive }

    fun nextCueAfter(frame: Frame): CueDoc? = cues.firstOrNull { it.frame > frame }

    fun previousCueAtOrBefore(frame: Frame): CueDoc? = cues.lastOrNull { it.frame <= frame }

    /**
     * Segmentos maximales donde el conjunto de layers activos no cambia,
     * recortados a la duración. Barrido de eventos (inicios/fines de rango):
     * O(L log L), sin iterar frame a frame.
     */
    fun segments(): List<Segment> {
        val duration = doc.durationRange
        if (duration.isEmpty) return emptyList()
        val boundaries = sortedSetOf(duration.start, duration.endExclusive)
        for (layer in layers) {
            val clipped = layer.range.intersect(duration) ?: continue
            boundaries += clipped.start
            boundaries += clipped.endExclusive
        }
        val points = boundaries.toList()
        val out = mutableListOf<Segment>()
        for (i in 0 until points.size - 1) {
            val range = FrameRange(points[i], points[i + 1])
            if (range.isEmpty) continue
            val active = activeLayerIds(range.start)
            val last = out.lastOrNull()
            if (last != null &&
                last.activeLayers == active &&
                last.range.endExclusive == range.start
            ) {
                out[out.size - 1] =
                    Segment(
                        FrameRange(last.range.start, range.endExclusive),
                        active,
                    )
            } else {
                out += Segment(range, active)
            }
        }
        return out
    }

    data class Segment(
        val range: FrameRange,
        val activeLayers: List<LayerId>,
    ) {
        val length: Int get() = range.length
    }

    /** Frames donde cambia el conjunto activo (cortes naturales de chunk). */
    fun cutPoints(): List<Frame> = segments().map { it.range.start }

    /**
     * Parte la duración en chunks de a lo sumo [maxChunkFrames] sin cruzar
     * cortes de segmento cuando es posible: cada chunk queda dentro de un
     * segmento (conjunto activo constante -> clave CAS de segmento estable).
     */
    fun chunks(maxChunkFrames: Int): List<FrameRange> {
        require(maxChunkFrames >= 1) { "chunk inválido: $maxChunkFrames" }
        val out = mutableListOf<FrameRange>()
        for (segment in segments()) {
            var start = segment.range.start
            while (start < segment.range.endExclusive) {
                val end = minOf(start + maxChunkFrames, segment.range.endExclusive)
                out += FrameRange(start, end)
                start = end
            }
        }
        return out
    }

    /** Cobertura: frames con al menos un layer visual activo / duración. */
    fun coverage(activeKinds: Set<LayerId>): Double {
        if (doc.durationFrames <= 0) return 0.0
        var covered = 0
        for (segment in segments()) {
            if (segment.activeLayers.any { it in activeKinds }) covered += segment.length
        }
        return covered.toDouble() / doc.durationFrames.toDouble()
    }
}

/** Índice de cues por frame para consulta O(1) en el render loop. */
class CueIndex(
    cues: List<CueDoc>,
) {
    private val byFrame: Map<Frame, List<CueDoc>> =
        cues.groupBy { it.frame }.mapValues { (_, v) -> v.sortedBy { it.id.value } }
    private val sortedFrames: List<Frame> = byFrame.keys.sorted()

    fun at(frame: Frame): List<CueDoc> = byFrame[frame] ?: emptyList()

    fun frames(): List<Frame> = sortedFrames

    fun between(
        from: Frame,
        toExclusive: Frame,
    ): List<CueDoc> =
        sortedFrames
            .filter { it >= from && it < toExclusive }
            .flatMap { byFrame.getValue(it) }

    val size: Int get() = byFrame.values.sumOf { it.size }
}
