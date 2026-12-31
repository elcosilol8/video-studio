package com.rotalex.videostudio.core.engine.character

import com.rotalex.videostudio.core.engine.scene.pull.ImageBuffer
import com.rotalex.videostudio.core.engine.scene.pull.NodeFn
import com.rotalex.videostudio.core.engine.scene.pull.Roi
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Puente personaje -> pull: rasteriza el esqueleto evaluado a píxeles ARGB
 * (líneas por hueso con grosor según z, cabeza como disco, boca según
 * visema). Determinista: sirve como NodeFn de un nodo "character" en el
 * grafo pull y su salida entra al CAS como cualquier otra.
 *
 * Coordenadas: mundo Y-arriba -> imagen Y-abajo, [scale] px por unidad,
 * [origin] = píxel donde cae el (0,0) del mundo dentro de la ROI.
 */
class CharacterRenderer(
    private val scale: Double = 90.0,
    private val origin: Vec2 = Vec2(128.0, 220.0),
    private val background: Int = 0xFF0A1128.toInt(),
    private val boneColor: Int = 0xFFFFC300.toInt(),
    private val farColor: Int = 0xFF4CC9F0.toInt(),
) {
    fun render(
        frame: CharacterFrame,
        roi: Roi,
    ): ImageBuffer {
        val px = IntArray(roi.w * roi.h) { background }

        fun toPx(p: Vec2): Pair<Int, Int> =
            (origin.x + p.x * scale - roi.x).roundToInt() to
                (origin.y - p.y * scale - roi.y).roundToInt()

        fun plot(
            x: Int,
            y: Int,
            color: Int,
            thickness: Int,
        ) {
            for (dy in -thickness..thickness) {
                for (dx in -thickness..thickness) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx in 0 until roi.w && yy in 0 until roi.h) px[yy * roi.w + xx] = color
                }
            }
        }

        fun line(
            a: Vec2,
            b: Vec2,
            color: Int,
            thickness: Int,
        ) {
            val (x0, y0) = toPx(a)
            val (x1, y1) = toPx(b)
            val steps = maxOf(abs(x1 - x0), abs(y1 - y0), 1)
            for (i in 0..steps) {
                val f = i.toDouble() / steps
                plot(
                    (x0 + (x1 - x0) * f).roundToInt(),
                    (y0 + (y1 - y0) * f).roundToInt(),
                    color,
                    thickness,
                )
            }
        }

        // Lejos primero (z ascendente): el lado cercano tapa al lejano.
        for (j in frame.joints.values.sortedBy { it.z }) {
            val color = if (j.z < 0) farColor else boneColor
            val thickness = if (j.z < 0) 1 else 2
            line(j.start, j.end, color, thickness)
        }

        // Cabeza: disco en el extremo del hueso head + boca según visema.
        frame.joints["head"]?.let { head ->
            val (cx, cy) = toPx(head.end)
            val r = (0.21 * scale).roundToInt().coerceAtLeast(3)
            for (dy in -r..r) {
                for (dx in -r..r) {
                    if (dx * dx + dy * dy <= r * r) plot(cx + dx, cy + dy, boneColor, 0)
                }
            }
            val mouthW = (frame.mouth.wide * r * 0.9).roundToInt().coerceAtLeast(1)
            val mouthH = (frame.mouth.open * r * 0.55).roundToInt()
            for (dy in -mouthH..mouthH) {
                for (dx in -mouthW..mouthW) {
                    plot(cx + dx, cy + r / 3 + dy, background, 0)
                }
            }
            // Ojo: se apaga con el parpadeo.
            if (frame.eyeOpen > 0.35) plot(cx + r / 3, cy - r / 4, background, 1)
        }
        return ImageBuffer(roi.w, roi.h, px)
    }
}

/**
 * NodeFn "character": frame -> t = frame/fps (+ param timeOffset), evalúa el
 * personaje y rasteriza en la ROI pedida. Params del nodo que afectan la
 * imagen deben ir en NodeDef.params para que la clave CAS los capture.
 */
fun characterNodeFn(
    evaluator: CharacterEvaluator,
    fps: Double = 30.0,
    renderer: CharacterRenderer = CharacterRenderer(),
): NodeFn {
    require(fps > 0) { "fps debe ser positivo" }
    return { node, _, frame, roi, _ ->
        val offset = node.params["timeOffset"]?.toDoubleOrNull() ?: 0.0
        renderer.render(evaluator.evaluate(frame / fps + offset), roi)
    }
}

/** Pesos de keyforms faciales derivados de boca + expresión (para Mesh.deform). */
fun faceKeyformWeights(
    mouth: MouthShape,
    expr: ExpressionParams,
): Map<String, Double> =
    mapOf(
        "mouthOpen" to mouth.open,
        "mouthWide" to mouth.wide,
        "mouthRound" to mouth.round,
        "jawOpen" to mouth.jaw,
        "smile" to expr.mouthSmile.coerceAtLeast(0.0),
        "frown" to (-expr.mouthSmile).coerceAtLeast(0.0),
        "browRaise" to expr.browRaise,
        "browFurrow" to expr.browFurrow,
        "cheekRaise" to expr.cheekRaise,
    )
