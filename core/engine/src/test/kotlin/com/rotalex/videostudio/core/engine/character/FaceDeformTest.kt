package com.rotalex.videostudio.core.engine.character

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

class FaceTest {
    @Test fun `visema dominante cierra labios en MBP entre vocales`() {
        val track =
            VisemeTrack(
                listOf(
                    VisemeEvent(0.0, Viseme.A),
                    VisemeEvent(0.18, Viseme.MBP),
                    VisemeEvent(0.36, Viseme.A),
                ),
            )
        val atM = track.mouthAt(0.18)
        assertTrue(atM.open < 0.25, "open=${atM.open} en la /m/ debe cerrar")
        val atA = track.mouthAt(0.0)
        assertTrue(atA.open > 0.7, "open=${atA.open} en la /a/")
    }

    @Test fun `coarticulacion anticipa y decae a REST`() {
        val track = VisemeTrack(listOf(VisemeEvent(1.0, Viseme.O)))
        val before = track.mouthAt(0.93) // anticipación: ya redondea
        assertTrue(before.round > 0.3, "round=${before.round}")
        val far = track.mouthAt(3.0)
        assertEquals(Viseme.REST.shape, far)
        assertEquals(Viseme.REST.shape, VisemeTrack(emptyList()).mouthAt(0.0))
    }

    @Test fun `fonemas espanoles mapean a visemas`() {
        assertEquals(Viseme.MBP, visemeForPhoneme("m"))
        assertEquals(Viseme.FV, visemeForPhoneme("f"))
        assertEquals(Viseme.CH_SH, visemeForPhoneme("ch"))
        assertEquals(Viseme.TDN, visemeForPhoneme("ñ"))
        assertEquals(Viseme.REST, visemeForPhoneme("silencio"))
        val track = VisemeTrack.fromPhonemes(listOf(0.0 to "m", 0.2 to "a"))
        assertTrue(track.mouthAt(0.2).open > 0.7)
    }

    @Test fun `expresiones mezclan y pista interpola`() {
        val half = blendExpressions(listOf(Expression.HAPPY to 1.0, Expression.NEUTRAL to 1.0))
        assertEquals(0.45, half.mouthSmile, 1e-12)
        assertEquals(Expression.NEUTRAL.params, blendExpressions(emptyList()))
        val track =
            ExpressionTrack(
                listOf(
                    ExpressionKey(0.0, Expression.NEUTRAL),
                    ExpressionKey(1.0, Expression.HAPPY),
                ),
            )
        assertEquals(0.0, track.at(-5.0).mouthSmile, 1e-12)
        assertTrue(track.at(0.5).mouthSmile in 0.3..0.6)
        assertEquals(0.9, track.at(99.0).mouthSmile, 1e-12)
    }

    @Test fun `parpadeo determinista cierra y abre`() {
        val cfg = BlinkConfig(seed = 123)
        // Muestrear 30 s a 120 fps: debe haber cierres completos y mesetas abiertas.
        var minOpen = 1.0
        var closedFrames = 0
        var openFrames = 0
        var t = 0.0
        while (t < 30.0) {
            val o = blinkOpenAt(t, cfg)
            assertTrue(o in 0.0..1.0)
            minOpen = minOf(minOpen, o)
            if (o < 0.1) closedFrames++
            if (o == 1.0) openFrames++
            t += 1.0 / 120
        }
        assertTrue(minOpen < 0.05, "minOpen=$minOpen")
        assertTrue(closedFrames > 0 && openFrames > closedFrames * 5)
        // Puro: mismo t, mismo valor, sin importar el orden de muestreo.
        assertEquals(blinkOpenAt(7.31, cfg), blinkOpenAt(7.31, cfg))
        assertEquals(1.0, blinkOpenAt(-1.0, cfg))
    }

    @Test fun `gaze sacada rapida limites y cabeza con retardo`() {
        val gaze =
            GazeTrack(
                listOf(
                    GazeTarget(0.0, -0.5, 0.0),
                    GazeTarget(1.0, 0.5, 0.2),
                ),
                jitter = 0.0,
            )
        assertEquals(-0.5, gaze.at(0.5).first, 1e-9)
        val mid = gaze.at(1.045).first // mitad de la sacada
        assertTrue(mid in -0.2..0.2, "mid=$mid")
        assertEquals(0.5, gaze.at(1.2).first, 1e-9)
        // La cabeza va detrás: justo tras la sacada aún mira al lado viejo.
        assertTrue(gaze.headAt(1.05).first < 0.0)
        assertTrue(gaze.headAt(2.0).first > 0.0)
        val clamped = GazeTrack(listOf(GazeTarget(0.0, 5.0, -5.0)), jitter = 0.0)
        assertEquals(0.65, clamped.at(0.0).first, 1e-9)
        assertEquals(-0.45, clamped.at(0.0).second, 1e-9)
    }

    @Test fun `respiracion asimetrica y periodica`() {
        val a = idleAt(0.0)
        val period = 60.0 / 13.0
        val b = idleAt(period)
        assertEquals(a.chestScale, b.chestScale, 1e-9)
        // Pico de inhalación al 40% del ciclo.
        val peak = idleAt(period * 0.4)
        val trough = idleAt(0.0)
        assertTrue(peak.chestScale > trough.chestScale)
        assertTrue(peak.shoulderLift > 0)
        var t = 0.0
        while (t < 20.0) {
            val m = idleAt(t)
            assertTrue(m.chestScale in 0.97..1.03)
            t += 0.05
        }
    }
}

class ConstraintsTest {
    @Test fun `aim apunta el hueso al target`() {
        val rig = Rig(listOf(Bone("arm", null, 2.0, 0.0)))
        val pose =
            rig.applyConstraints(
                Pose.REST,
                listOf(AimConstraint("arm", Vec2(0.0, 5.0))),
                clampToRigLimits = false,
            )
        assertEquals(PI / 2, pose.angles["arm"]!!, 1e-9)
        val half =
            rig.applyConstraints(
                Pose.REST,
                listOf(AimConstraint("arm", Vec2(0.0, 5.0), weight = 0.5)),
                clampToRigLimits = false,
            )
        assertEquals(PI / 4, half.angles["arm"]!!, 1e-9)
    }

    @Test fun `angle limit y copy rotation`() {
        val rig = Rig(listOf(Bone("a", null, 1.0), Bone("b", "a", 1.0)))
        val pose =
            rig.applyConstraints(
                Pose(mapOf("a" to 2.0, "b" to 0.0)),
                listOf(AngleLimit("a", -0.5, 0.5), CopyRotation("b", "a")),
                clampToRigLimits = false,
            )
        assertEquals(0.5, pose.angles["a"]!!, 1e-12)
        assertEquals(0.5, pose.angles["b"]!!, 1e-12)
    }

    @Test fun `look-at gira cabeza hacia el target y reparte con cuello`() {
        val rig = Rig.humanoid()
        val head = rig.fk(HumanoidPoses.idle).getValue("head")
        // Target a la izquierda-arriba de la cabeza (la cara mira +X tras FK? no:
        // el hueso cabeza apunta hacia arriba en reposo; target sobre ese eje
        // con desvío lateral debe producir giro acotado).
        val target = head.start + Vec2(-1.5, 1.5)
        val r = rig.lookAt(HumanoidPoses.idle, target)
        assertTrue(abs(r.headYaw) > 0.1, "headYaw=${r.headYaw}")
        assertTrue(abs(r.eyeYaw) <= 0.6)
        val neckDelta = (r.pose.angles["neck"] ?: 0.0) - (HumanoidPoses.idle.angles["neck"] ?: 0.0)
        assertTrue(abs(neckDelta) > 0.01, "el cuello debe acompañar")
        // Límites del rig respetados.
        val headAngle = r.pose.angles.getValue("head")
        assertTrue(headAngle in rig.bone("head").minAngle..rig.bone("head").maxAngle)
    }

    @Test fun `distancia de raiz planta el pie`() {
        val rig = Rig(listOf(Bone("leg", null, 2.0, -PI / 2)))
        val pose =
            rig.applyConstraints(
                Pose(root = Vec2(0.0, 3.0)),
                listOf(RootDistanceConstraint("leg", Vec2(0.0, 0.0), distance = 0.0)),
                clampToRigLimits = false,
            )
        val end = rig.fk(pose).getValue("leg").end
        assertTrue(end.dist(Vec2.ZERO) < 1e-9, "end=$end")
    }
}

class DeformTest {
    private fun armRig() =
        Rig(
            listOf(
                Bone("upper", null, 2.0, 0.0),
                Bone("fore", "upper", 2.0, 0.0),
            ),
        )

    @Test fun `skinning identidad en reposo y sigue al hueso`() {
        val rig = armRig()
        val mesh =
            Mesh(
                listOf(
                    Vertex(Vec2(1.0, 0.0), listOf(Influence("upper", 1.0))),
                    Vertex(Vec2(3.0, 0.0), listOf(Influence("fore", 1.0))),
                    Vertex(Vec2(2.0, 0.0), listOf(Influence("upper", 0.5), Influence("fore", 0.5))),
                ),
            )
        val rest = rig.skin(mesh, Pose.REST)
        assertEquals(Vec2(1.0, 0.0), rest[0])
        assertEquals(Vec2(3.0, 0.0), rest[1])
        val bent = rig.skin(mesh, Pose(mapOf("fore" to PI / 2)))
        // Vértice del antebrazo: gira alrededor del codo (2,0) -> (2,1).
        assertTrue(bent[1].dist(Vec2(2.0, 1.0)) < 1e-9, "bent=${bent[1]}")
        // Vértice compartido en el codo: mitad y mitad, queda en el codo.
        assertTrue(bent[2].dist(Vec2(2.0, 0.0)) < 1e-9)
        // El del brazo superior no se mueve.
        assertEquals(Vec2(1.0, 0.0), bent[0])
    }

    @Test fun `pesos se normalizan`() {
        val rig = armRig()
        val mesh = Mesh(listOf(Vertex(Vec2(3.0, 0.0), listOf(Influence("fore", 7.0)))))
        val out = rig.skin(mesh, Pose(mapOf("fore" to PI / 2)))
        assertTrue(out[0].dist(Vec2(2.0, 1.0)) < 1e-9)
        assertThrows(IllegalArgumentException::class.java) {
            rig.skin(Mesh(listOf(Vertex(Vec2.ZERO, listOf(Influence("nope", 1.0))))), Pose.REST)
        }
    }

    @Test fun `keyforms aplican deltas con peso y exageracion`() {
        val rest = listOf(Vec2(0.0, 0.0), Vec2(1.0, 0.0))
        val smile = Keyform("smile", listOf(Vec2(0.0, 0.1), Vec2(0.0, 0.2)))
        val out = applyKeyforms(rest, listOf(smile), mapOf("smile" to 1.0))
        assertEquals(Vec2(0.0, 0.1), out[0])
        val exaggerated = applyKeyforms(rest, listOf(smile), mapOf("smile" to 2.0))
        assertEquals(Vec2(1.0, 0.4), exaggerated[1])
        val none = applyKeyforms(rest, listOf(smile), emptyMap())
        assertEquals(rest, none)
        assertThrows(IllegalArgumentException::class.java) {
            applyKeyforms(rest, listOf(Keyform("bad", listOf(Vec2.ZERO))), mapOf("bad" to 1.0))
        }
    }

    @Test fun `deform combina keyform y skinning`() {
        val rig = armRig()
        val mesh = Mesh(listOf(Vertex(Vec2(3.0, 0.0), listOf(Influence("fore", 1.0)))))
        val grow = Keyform("grow", listOf(Vec2(1.0, 0.0)))
        val out =
            rig.deform(
                mesh,
                Pose(mapOf("fore" to PI / 2)),
                listOf(grow),
                mapOf("grow" to 1.0),
            )
        // Reposo (4,0) -> gira sobre el codo (2,0): (2,2).
        assertTrue(out[0].dist(Vec2(2.0, 2.0)) < 1e-9, "out=${out[0]}")
    }

    @Test fun `ffd interpola desplazamientos`() {
        val lattice =
            FfdLattice(
                origin = Vec2(0.0, 0.0),
                size = Vec2(2.0, 2.0),
                cols = 2,
                rows = 2,
                displacements = listOf(Vec2.ZERO, Vec2(0.0, 1.0), Vec2.ZERO, Vec2(0.0, 1.0)),
            )
        assertEquals(Vec2(0.0, 0.0), lattice.warp(Vec2(0.0, 0.0)))
        assertEquals(Vec2(2.0, 1.0), lattice.warp(Vec2(2.0, 0.0)))
        val mid = lattice.warp(Vec2(1.0, 1.0))
        assertTrue(abs(mid.y - 1.5) < 1e-9, "mid=$mid")
        // Fuera de la caja: clamp de uv, no explota.
        assertTrue(lattice.warp(Vec2(99.0, 0.0)).y <= 1.0 + 1e-9)
    }

    @Test fun `squash conserva area y parallax por z`() {
        val pts = listOf(Vec2(1.0, 1.0), Vec2(-1.0, 2.0))
        val out = squashStretch(pts, Vec2.ZERO, 2.0)
        assertEquals(Vec2(2.0, 0.5), out[0])
        assertEquals(Vec2(-2.0, 1.0), out[1])
        val near = parallax(Vec2.ZERO, z = 10.0, cameraDelta = Vec2(1.0, 0.0))
        val far = parallax(Vec2.ZERO, z = -5.0, cameraDelta = Vec2(1.0, 0.0))
        val focal = parallax(Vec2.ZERO, z = 0.0, cameraDelta = Vec2(1.0, 0.0))
        assertTrue(near.x < focal.x && focal.x < far.x)
        assertEquals(0.0, focal.x, 1e-12)
        assertEquals(
            listOf("lejos", "medio", "cerca"),
            drawOrder(listOf("cerca" to 1.0, "lejos" to -1.0, "medio" to 0.0)) { it.second }
                .map { it.first },
        )
    }
}

class CharacterEvaluatorTest {
    @Test fun `evaluador completo determinista`() {
        val rig = Rig.humanoid()
        val sm =
            AnimatorStateMachine(
                mapOf("idle" to HumanoidPoses.idleClip(), "wave" to HumanoidPoses.waveClip()),
                "idle",
            )
        val ev =
            CharacterEvaluator(
                rig = rig,
                poseConfig = CharacterPoseConfig(animator = sm),
                faceConfig =
                    CharacterFaceConfig(
                        visemes =
                            VisemeTrack.fromPhonemes(
                                listOf(0.0 to "m", 0.2 to "a", 0.4 to "o"),
                            ),
                        expressions =
                            ExpressionTrack(
                                listOf(
                                    ExpressionKey(0.0, Expression.NEUTRAL),
                                    ExpressionKey(1.0, Expression.HAPPY),
                                ),
                            ),
                        gaze = GazeTrack(listOf(GazeTarget(0.0, 0.3, 0.0))),
                    ),
            )
        val f1 = ev.evaluate(0.2)
        val f2 = ev.evaluate(0.2)
        assertEquals(f1.pose, f2.pose)
        assertEquals(f1.mouth, f2.mouth)
        assertTrue(f1.mouth.open > 0.7, "boca en /a/: ${f1.mouth}")
        assertTrue(f1.eyeOpen in 0.0..1.0)
        assertEquals(17, f1.joints.size)
        val later = ev.evaluate(1.0)
        assertTrue(later.expression.mouthSmile > 0.8)
    }

    @Test fun `evaluador con look-at y constraints respeta limites`() {
        val rig = Rig.humanoid()
        val ev =
            CharacterEvaluator(
                rig = rig,
                poseConfig =
                    CharacterPoseConfig(
                        basePose = HumanoidPoses.idle,
                        constraints = listOf(AngleLimit("head", -0.3, 0.3)),
                    ),
                faceConfig = CharacterFaceConfig(lookAtTarget = Vec2(-3.0, 3.0)),
            )
        val f = ev.evaluate(0.5)
        assertTrue(f.pose.angles.getValue("head") in -0.3..0.3)
    }

    @Test fun `respiracion mueve el pecho en el tiempo`() {
        val rig = Rig.humanoid()
        val ev =
            CharacterEvaluator(
                rig = rig,
                poseConfig = CharacterPoseConfig(basePose = HumanoidPoses.idle),
            )
        val chestAngles = (0..40).map { ev.evaluate(it * 0.25).pose.angles["chest"] ?: 0.0 }
        assertTrue(
            chestAngles.max() - chestAngles.min() > 0.001,
            "el pecho debe respirar: $chestAngles",
        )
    }
}
