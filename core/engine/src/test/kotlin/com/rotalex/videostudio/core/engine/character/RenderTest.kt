package com.rotalex.videostudio.core.engine.character

import com.rotalex.videostudio.core.engine.scene.pull.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RenderTest {
    private val roi = Roi(0, 0, 256, 256)

    private fun evaluator(visemes: VisemeTrack? = null) =
        CharacterEvaluator(
            rig = Rig.humanoid(),
            poseConfig = CharacterPoseConfig(basePose = HumanoidPoses.idle),
            faceConfig = CharacterFaceConfig(visemes = visemes),
        )

    @Test fun `render dibuja personaje sobre fondo y es determinista`() {
        val renderer = CharacterRenderer()
        val frame = evaluator().evaluate(0.0)
        val a = renderer.render(frame, roi)
        val b = renderer.render(frame, roi)
        assertEquals(a, b)
        val nonBg = a.argb.count { it != 0xFF0A1128.toInt() }
        assertTrue(nonBg > 500, "píxeles de personaje: $nonBg")
    }

    @Test fun `boca abierta cambia pixeles`() {
        val renderer = CharacterRenderer()
        val closed =
            renderer.render(
                evaluator(VisemeTrack(listOf(VisemeEvent(0.0, Viseme.MBP)))).evaluate(0.0),
                roi,
            )
        val open =
            renderer.render(
                evaluator(VisemeTrack(listOf(VisemeEvent(0.0, Viseme.A)))).evaluate(0.0),
                roi,
            )
        assertNotEquals(closed, open)
    }

    @Test fun `nodo character en grafo pull entra al CAS`() {
        val graph =
            Graph(
                listOf(
                    NodeDef(NodeId("personaje"), "character", params = mapOf("timeOffset" to "0.0")),
                    NodeDef(NodeId("salida"), "composite", mapOf("fg" to NodeId("personaje"))),
                ),
            )
        val charFn = characterNodeFn(evaluator())
        val ev =
            PullEvaluator(graph, MemoryImageCache(imageCas(64_000_000)), roi) { node, inputs, frame, r, ctx ->
                if (node.kind == "character") {
                    charFn(node, inputs, frame, r, ctx)
                } else {
                    inputs.getValue("fg")
                }
            }
        val ctx = EvalContext("cuenta-1")
        val a = ev.pull(NodeId("salida"), 30, roi, ctx)
        val computed = ev.stats.computed
        val b = ev.pull(NodeId("salida"), 30, roi, ctx)
        assertEquals(a, b)
        assertEquals(computed, ev.stats.computed, "segundo pull: hit de CAS")
        assertTrue(a.argb.any { it != 0xFF0A1128.toInt() })
    }

    @Test fun `pesos de keyforms faciales`() {
        val w = faceKeyformWeights(Viseme.A.shape, Expression.HAPPY.params)
        assertEquals(0.9, w["mouthOpen"]!!, 1e-12)
        assertEquals(0.9, w["smile"]!!, 1e-12)
        assertEquals(0.0, w["frown"]!!, 1e-12)
        val sad = faceKeyformWeights(Viseme.REST.shape, Expression.SAD.params)
        assertTrue(sad["frown"]!! > 0.5)
    }
}
