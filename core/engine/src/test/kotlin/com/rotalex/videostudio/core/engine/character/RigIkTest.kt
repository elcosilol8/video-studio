package com.rotalex.videostudio.core.engine.character

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

class RigTest {
    private fun approx(
        a: Double,
        b: Double,
        eps: Double = 1e-9,
    ) = abs(a - b) < eps

    @Test fun `fk recto y en angulo`() {
        val rig =
            Rig(
                listOf(
                    Bone("a", null, 10.0, 0.0),
                    Bone("b", "a", 8.0, 0.0),
                ),
            )
        val pos = rig.fk()
        assertTrue(approx(pos.getValue("b").end.x, 18.0))
        assertTrue(approx(pos.getValue("b").end.y, 0.0))
        val bent = rig.fk(Pose(mapOf("a" to PI / 2)))
        assertTrue(approx(bent.getValue("a").end.y, 10.0))
        assertTrue(approx(bent.getValue("b").end.y, 18.0))
    }

    @Test fun `fk respeta raiz y rotacion global`() {
        val rig = Rig(listOf(Bone("a", null, 10.0, 0.0)))
        val j = rig.fk(Pose(root = Vec2(5.0, 5.0), rootAngle = PI)).getValue("a")
        assertTrue(approx(j.start.x, 5.0) && approx(j.end.x, -5.0))
    }

    @Test fun `orden de entrada no importa y ciclo se detecta`() {
        val rig = Rig(listOf(Bone("b", "a", 1.0), Bone("a", null, 1.0)))
        assertEquals(listOf("a", "b"), rig.bones.map { it.name })
        assertThrows(IllegalArgumentException::class.java) {
            Rig(listOf(Bone("a", "b", 1.0), Bone("b", "a", 1.0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Rig(listOf(Bone("a", "fantasma", 1.0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Rig(listOf(Bone("a", null, 1.0), Bone("a", null, 2.0)))
        }
    }

    @Test fun `limites de hueso recortan pose`() {
        val rig = Rig(listOf(Bone("a", null, 1.0, 0.0, minAngle = -0.5, maxAngle = 0.5)))
        assertEquals(0.5, rig.clampPose(Pose(mapOf("a" to 3.0))).angles["a"])
        val j = rig.fk(Pose(mapOf("a" to 3.0)), applyLimits = true).getValue("a")
        assertTrue(approx(j.worldAngle, 0.5))
    }

    @Test fun `chain y subtree`() {
        val rig = Rig.humanoid()
        assertEquals(listOf("hips", "spine", "chest", "neck", "head"), rig.chain("head"))
        assertEquals(setOf("upperArmL", "foreArmL", "handL"), rig.subtree("upperArmL"))
        assertTrue("head" in rig.subtree("chest"))
        assertFalse("thighL" in rig.subtree("chest"))
    }

    @Test fun `humanoide fk sano - cabeza arriba, pies abajo`() {
        val rig = Rig.humanoid()
        val j = rig.fk(HumanoidPoses.idle)
        assertTrue(j.getValue("head").end.y > j.getValue("hips").start.y)
        assertTrue(j.getValue("footL").end.y < j.getValue("hips").start.y)
        assertEquals(17, j.size)
    }
}

class IkTest {
    private fun approx(
        a: Double,
        b: Double,
        eps: Double = 1e-6,
    ) = abs(a - b) < eps

    @Test fun `ik2 llega al target en ambos bends`() {
        val rig = Rig(listOf(Bone("sh", null, 10.0), Bone("el", "sh", 8.0)))
        for (bend in listOf(1.0, -1.0)) {
            val r = ik2(10.0, 8.0, Vec2(12.0, 6.0), bend)
            assertTrue(r.reached)
            val end = rig.fk(Pose(mapOf("sh" to r.shoulder, "el" to r.elbow))).getValue("el").end
            assertTrue(end.dist(Vec2(12.0, 6.0)) < 1e-6, "bend=$bend end=$end")
            assertEquals(bend, kotlin.math.sign(r.elbow))
        }
    }

    @Test fun `ik2 fuera de alcance estira sin NaN`() {
        val r = ik2(10.0, 8.0, Vec2(100.0, 0.0))
        assertFalse(r.reached)
        assertTrue(approx(r.clampedTarget.len, 18.0, 1e-6))
        assertTrue(r.shoulder.isFinite() && r.elbow.isFinite())
        val zero = ik2(10.0, 8.0, Vec2.ZERO)
        assertTrue(zero.shoulder.isFinite() && zero.elbow.isFinite())
        val tooClose = ik2(10.0, 8.0, Vec2(0.5, 0.0))
        assertFalse(tooClose.reached)
        assertTrue(approx(tooClose.clampedTarget.len, 2.0, 1e-6))
    }

    @Test fun `ik2 con polo elige lado`() {
        val up = ik2WithPole(10.0, 8.0, Vec2(12.0, 0.0), Vec2(6.0, 10.0))
        val down = ik2WithPole(10.0, 8.0, Vec2(12.0, 0.0), Vec2(6.0, -10.0))
        assertTrue(up.elbow > 0)
        assertTrue(down.elbow < 0)
    }

    @Test fun `ik2Pose sobre humanoide alcanza mano`() {
        val rig = Rig.humanoid()
        val pose =
            rig.ik2Pose(
                HumanoidPoses.idle,
                "upperArmL",
                "foreArmL",
                Vec2(0.7, 1.6),
                bend = -1.0,
            )
        val end = rig.fk(pose).getValue("foreArmL").end
        assertTrue(end.dist(Vec2(0.7, 1.6)) < 0.05, "end=$end")
    }

    @Test fun `fabrik llega y conserva longitudes y raiz`() {
        val pts = listOf(Vec2(0.0, 0.0), Vec2(5.0, 0.0), Vec2(10.0, 0.0), Vec2(15.0, 0.0))
        val lens = listOf(5.0, 5.0, 5.0)
        val r = fabrik(pts, lens, Vec2(6.0, 8.0))
        assertTrue(r.reached, "error=${r.error}")
        assertEquals(Vec2.ZERO, r.points.first())
        for (i in lens.indices) {
            assertTrue(approx(r.points[i].dist(r.points[i + 1]), lens[i], 1e-9))
        }
    }

    @Test fun `fabrik inalcanzable estira en linea`() {
        val r = fabrik(listOf(Vec2(0.0, 0.0), Vec2(5.0, 0.0)), listOf(5.0), Vec2(50.0, 0.0))
        assertFalse(r.reached)
        assertTrue(approx(r.points.last().x, 5.0))
        assertEquals(0, r.iterationsUsed)
    }

    @Test fun `fabrik con limite de flexion no rompe longitudes`() {
        val pts = (0..4).map { Vec2(it * 3.0, 0.0) }
        val lens = List(4) { 3.0 }
        val r = fabrik(pts, lens, Vec2(2.0, 2.0), maxBend = 0.35)
        for (i in lens.indices) {
            assertTrue(approx(r.points[i].dist(r.points[i + 1]), lens[i], 1e-9))
            if (i > 0) {
                val a1 = (r.points[i] - r.points[i - 1]).angle()
                val a2 = (r.points[i + 1] - r.points[i]).angle()
                assertTrue(
                    abs(wrapPi(a2 - a1)) <= 0.35 + 1e-9,
                    "flexión ${wrapPi(a2 - a1)} en $i",
                )
            }
        }
    }

    @Test fun `fabrikPose mueve cadena del rig`() {
        val rig = Rig.humanoid()
        val target = Vec2(0.5, 1.35)
        val pose =
            rig.fabrikPose(
                HumanoidPoses.idle,
                listOf("spine", "chest", "neck", "head"),
                target,
            )
        val end = rig.fk(pose).getValue("head").end
        assertTrue(end.dist(target) < 0.1, "end=$end target=$target")
    }

    @Test fun `ccd llega al target`() {
        val pts = listOf(Vec2(0.0, 0.0), Vec2(4.0, 0.0), Vec2(8.0, 0.0))
        val r = ccd(pts, listOf(4.0, 4.0), Vec2(4.0, 4.0))
        assertTrue(r.reached, "error=${r.error}")
        assertEquals(Vec2.ZERO, r.points.first())
    }
}

class BlendTest {
    @Test fun `blend con mascara solo mueve huesos enmascarados`() {
        val a = Pose(mapOf("arm" to 0.0, "leg" to 0.0))
        val b = Pose(mapOf("arm" to 1.0, "leg" to 1.0))
        val out = blendPose(a, b, 1.0, mask = mapOf("arm" to 1.0, "leg" to 0.0))
        assertEquals(1.0, out.angles["arm"])
        assertEquals(0.0, out.angles["leg"])
        val half = blendPose(a, b, 0.5)
        assertEquals(0.5, half.angles["arm"])
    }

    @Test fun `blend de angulos por arco corto`() {
        val a = Pose(mapOf("h" to Math.toRadians(350.0)))
        val b = Pose(mapOf("h" to Math.toRadians(10.0)))
        val mid = blendPose(a, b, 0.5).angles.getValue("h")
        assertTrue(abs(wrapPi(mid)) < 1e-9, "mid=$mid (debe pasar por 0)")
    }

    @Test fun `aditivo suma delta con peso y mascara`() {
        val base = Pose(mapOf("chest" to 0.1, "arm" to 0.2))
        val delta = Pose(mapOf("chest" to 0.05, "arm" to 1.0))
        val out = additivePose(base, delta, 1.0, mask = mapOf("arm" to 0.0))
        assertEquals(0.15, out.angles["chest"]!!, 1e-12)
        assertEquals(0.2, out.angles["arm"]!!, 1e-12)
    }

    @Test fun `capas override y aditivas en orden`() {
        val base = Pose(mapOf("a" to 0.0))
        val out =
            applyLayers(
                base,
                listOf(
                    PoseLayer(Pose(mapOf("a" to 1.0)), weight = 0.5),
                    PoseLayer(Pose(mapOf("a" to 0.2)), mode = LayerMode.ADDITIVE),
                ),
            )
        assertEquals(0.7, out.angles["a"]!!, 1e-12)
    }

    @Test fun `mascaras subtree y falloff`() {
        val rig = Rig.humanoid()
        val mask = rig.subtreeMask("upperArmL")
        assertEquals(1.0, mask["handL"])
        assertEquals(0.0, mask["head"])
        val fall = rig.falloffMask("chest", 0.25)
        assertEquals(1.0, fall["chest"])
        assertEquals(0.75, fall["neck"])
        assertEquals(0.75, fall["spine"]) // ancestro acompaña
        assertTrue((fall["head"] ?: 0.0) < 0.75)
    }

    @Test fun `clip loop pingpong once`() {
        val clip =
            PoseClip(
                "c",
                listOf(
                    PoseKey(0.0, Pose(mapOf("a" to 0.0)), Easing.LINEAR),
                    PoseKey(1.0, Pose(mapOf("a" to 1.0)), Easing.LINEAR),
                ),
                LoopMode.LOOP,
            )
        assertEquals(0.5, clip.sample(0.5).angles["a"]!!, 1e-12)
        assertEquals(0.5, clip.sample(2.5).angles["a"]!!, 1e-12)
        assertEquals(0.5, clip.sample(-0.5).angles["a"]!!, 1e-12)

        val pp = PoseClip("pp", clip.keys, LoopMode.PING_PONG)
        assertEquals(0.5, pp.sample(1.5).angles["a"]!!, 1e-12)
        assertEquals(0.0, pp.sample(2.0).angles["a"]!!, 1e-12)

        val once = PoseClip("o", clip.keys, LoopMode.ONCE)
        assertEquals(1.0, once.sample(99.0).angles["a"]!!, 1e-12)
        assertTrue(once.isFinished(1.0))
        assertFalse(once.isFinished(0.5))
    }

    @Test fun `maquina de estados crossfade`() {
        val idle = PoseClip("idle", listOf(PoseKey(0.0, Pose(mapOf("a" to 0.0)))))
        val wave =
            PoseClip(
                "wave",
                listOf(
                    PoseKey(0.0, Pose(mapOf("a" to 1.0)), Easing.LINEAR),
                    PoseKey(1.0, Pose(mapOf("a" to 1.0)), Easing.LINEAR),
                ),
                LoopMode.ONCE,
            )
        val sm = AnimatorStateMachine(mapOf("idle" to idle, "wave" to wave), "idle")
        assertEquals(0.0, sm.sample(0.0).angles["a"]!!, 1e-12)
        sm.goTo("wave", at = 1.0, fade = 0.4)
        assertTrue(sm.isTransitioning(1.2))
        val mid = sm.sample(1.2).angles["a"]!!
        assertTrue(mid in 0.3..0.7, "mid=$mid")
        assertEquals(1.0, sm.sample(2.0).angles["a"]!!, 1e-12)
        assertEquals("wave", sm.current)
        assertThrows(IllegalArgumentException::class.java) { sm.goTo("nope", 3.0) }
    }
}
