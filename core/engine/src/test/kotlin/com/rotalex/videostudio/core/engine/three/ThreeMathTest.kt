package com.rotalex.videostudio.core.engine.three

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

class VecTest {
    @Test fun vec3Algebra() {
        val a = Vec3(1.0, 2.0, 3.0)
        val b = Vec3(4.0, -1.0, 0.5)
        assertEquals(Vec3(5.0, 1.0, 3.5), a + b)
        assertEquals(1.0 * 4 + 2.0 * -1 + 3.0 * 0.5, a.dot(b), 1e-12)
        val cross = Vec3.UNIT_X.cross(Vec3.UNIT_Y)
        assertEquals(Vec3.UNIT_Z, cross)
    }

    @Test fun normalizationAndZeroFallback() {
        assertEquals(1.0, Vec3(3.0, 4.0, 0.0).normalized().length(), 1e-12)
        assertEquals(Vec3.ZERO, Vec3.ZERO.normalized())
        assertEquals(Vec3.UNIT_Y, Vec3.ZERO.normalizedOr(Vec3.UNIT_Y))
    }

    @Test fun reflectionAndRefraction() {
        val reflected = Vec3(1.0, -1.0, 0.0).normalized().reflected(Vec3.UNIT_Y)
        assertEquals(0.7071, reflected.x, 1e-3)
        assertEquals(0.7071, reflected.y, 1e-3)
        val refracted = Vec3(0.0, -1.0, 0.0).refracted(Vec3.UNIT_Y, 0.66)
        assertNotNull(refracted)
        assertEquals(-1.0, refracted!!.y, 1e-9)
    }

    @Test fun aabbOperations() {
        val box = Aabb3(Vec3(-1.0, -1.0, -1.0), Vec3(1.0, 2.0, 1.0))
        assertTrue(box.contains(Vec3.ZERO))
        assertFalse(box.contains(Vec3(5.0, 0.0, 0.0)))
        assertEquals(12.0, box.volume(), 1e-9)
        assertEquals(Vec3(1.0, 0.0, 0.0), box.closestPoint(Vec3(9.0, 0.0, 0.0)))
    }

    @Test fun boundingSphereContainsPoints() {
        val points =
            listOf(
                Vec3(0.0, 0.0, 0.0),
                Vec3(4.0, 0.0, 0.0),
                Vec3(2.0, 3.0, 0.0),
                Vec3(2.0, 1.0, 5.0),
            )
        val sphere = Sphere3.of(points)
        for (point in points) {
            assertTrue(
                sphere.contains(point) ||
                    sphere.center.distanceTo(point) <= sphere.radius + 1e-9,
            )
        }
    }

    @Test fun rayIntersections() {
        val ray = Ray3(Vec3(0.0, 0.0, 5.0), Vec3(0.0, 0.0, -1.0))
        assertEquals(4.0, ray.intersectSphere(Sphere3(Vec3.ZERO, 1.0))!!, 1e-9)
        assertNull(ray.intersectSphere(Sphere3(Vec3(5.0, 0.0, 0.0), 1.0)))
        val box = Aabb3(Vec3(-1.0, -1.0, -1.0), Vec3(1.0, 1.0, 1.0))
        assertEquals(4.0, ray.intersectAabb(box)!!, 1e-9)
        val hit =
            ray.intersectTriangle(
                Vec3(-1.0, -1.0, 0.0),
                Vec3(1.0, -1.0, 0.0),
                Vec3(0.0, 1.0, 0.0),
            )
        assertNotNull(hit)
        assertEquals(5.0, hit!!.first, 1e-9)
    }
}

class MatTest {
    @Test fun compositionOrderAppliesRightFirst() {
        val translate = Mat4.translation(Vec3(10.0, 0.0, 0.0))
        val scale = Mat4.scaling(Vec3(2.0, 2.0, 2.0))
        val combined = translate * scale
        assertEquals(Vec3(12.0, 2.0, 2.0), combined.transformPoint(Vec3(1.0, 1.0, 1.0)))
    }

    @Test fun inverseRoundTrips() {
        val matrix =
            Mat4.compose(
                Vec3(3.0, -2.0, 5.0),
                Quaternion.fromEulerXYZ(0.3, -0.5, 0.9),
                Vec3(2.0, 1.0, 0.5),
            )
        val inverse = matrix.inverse()!!
        assertTrue((matrix * inverse).approxEquals(Mat4.IDENTITY, 1e-9))
        val point = Vec3(1.0, 2.0, 3.0)
        val back = inverse.transformPoint(matrix.transformPoint(point))
        assertEquals(point.x, back.x, 1e-9)
        assertEquals(point.y, back.y, 1e-9)
        assertEquals(point.z, back.z, 1e-9)
    }

    @Test fun decomposeRecoversTrs() {
        val translation = Vec3(4.0, 5.0, 6.0)
        val rotation = Quaternion.fromAxisAngle(Vec3.UNIT_Y, 0.7)
        val scale = Vec3(2.0, 3.0, 1.5)
        val decomposed = Mat4.compose(translation, rotation, scale).decompose()
        assertEquals(translation, decomposed.translation)
        assertEquals(scale.x, decomposed.scale.x, 1e-9)
        assertEquals(scale.y, decomposed.scale.y, 1e-9)
        assertTrue(decomposed.rotation.angleTo(rotation) < 1e-9)
    }

    @Test fun perspectiveMapsNearFarToNdc() {
        val projection = Mat4.perspective(PI / 2, 1.0, 1.0, 101.0)
        val nearPoint = (projection * Vec4(0.0, 0.0, -1.0, 1.0)).perspectiveDivide()!!
        val farPoint = (projection * Vec4(0.0, 0.0, -101.0, 1.0)).perspectiveDivide()!!
        assertEquals(-1.0, nearPoint.z, 1e-9)
        assertEquals(1.0, farPoint.z, 1e-9)
    }

    @Test fun lookAtPlacesTargetOnAxis() {
        val view = Mat4.lookAt(Vec3(0.0, 0.0, 10.0), Vec3.ZERO, Vec3.UNIT_Y)
        val target = view.transformPoint(Vec3.ZERO)
        assertEquals(0.0, target.x, 1e-9)
        assertEquals(0.0, target.y, 1e-9)
        assertEquals(-10.0, target.z, 1e-9)
    }

    @Test fun normalMatrixHandlesNonUniformScale() {
        val matrix = Mat4.scaling(Vec3(2.0, 1.0, 1.0))
        val normal = matrix.transformNormal(Vec3(1.0, 1.0, 0.0).normalized())
        // Inverse-transpose tilts the normal toward Y.
        assertTrue(normal.y > normal.x)
        assertEquals(1.0, normal.length(), 1e-9)
    }

    @Test fun columnMajorRoundTrips() {
        val matrix =
            Mat4.compose(
                Vec3(1.0, 2.0, 3.0),
                Quaternion.fromAxisAngle(Vec3.UNIT_Z, 0.4),
                Vec3.ONE,
            )
        val restored = Mat4.fromColumnMajor(matrix.toColumnMajor())
        assertTrue(matrix.approxEquals(restored, 1e-12))
    }
}

class QuaternionTest {
    @Test fun axisAngleRotation() {
        val rotation = Quaternion.fromAxisAngle(Vec3.UNIT_Z, PI / 2)
        val rotated = rotation.rotate(Vec3.UNIT_X)
        assertEquals(0.0, rotated.x, 1e-9)
        assertEquals(1.0, rotated.y, 1e-9)
    }

    @Test fun compositionMatchesMatrix() {
        val a = Quaternion.fromEulerXYZ(0.2, 0.4, -0.3)
        val b = Quaternion.fromEulerXYZ(-0.5, 0.1, 0.8)
        val vector = Vec3(1.0, -2.0, 0.5)
        val viaQuaternion = (a * b).rotate(vector)
        val viaMatrix = (a.toMat4() * b.toMat4()).transformDirection(vector)
        assertEquals(viaMatrix.x, viaQuaternion.x, 1e-9)
        assertEquals(viaMatrix.y, viaQuaternion.y, 1e-9)
        assertEquals(viaMatrix.z, viaQuaternion.z, 1e-9)
    }

    @Test fun slerpHalfway() {
        val halfway =
            Quaternion.IDENTITY.slerp(
                Quaternion.fromAxisAngle(Vec3.UNIT_Y, PI),
                0.5,
            )
        val rotated = halfway.rotate(Vec3.UNIT_Z)
        assertEquals(1.0, abs(rotated.x), 1e-9)
        assertEquals(0.0, rotated.z, 1e-9)
    }

    @Test fun fromToRotationIncludingOpposite() {
        val rotation = Quaternion.fromToRotation(Vec3.UNIT_X, Vec3.UNIT_Y)
        val rotated = rotation.rotate(Vec3.UNIT_X)
        assertEquals(1.0, rotated.y, 1e-9)
        val opposite = Quaternion.fromToRotation(Vec3.UNIT_X, -Vec3.UNIT_X)
        assertEquals(-1.0, opposite.rotate(Vec3.UNIT_X).x, 1e-9)
    }

    @Test fun matrixExtractionRoundTrips() {
        val original = Quaternion.fromEulerXYZ(0.7, -0.2, 1.1)
        val extracted = Quaternion.fromMat4(original.toMat4())
        assertTrue(original.angleTo(extracted) < 1e-9)
    }

    @Test fun lookRotationAimsForward() {
        val rotation = Quaternion.lookRotation(Vec3(1.0, 0.0, 0.0))
        val forward = rotation.rotate(Vec3(0.0, 0.0, -1.0))
        assertEquals(1.0, forward.x, 1e-9)
    }
}

class CameraTest {
    @Test fun projectCenterAndCorners() {
        val camera = Camera3D(position = Vec3(0.0, 0.0, 10.0))
        val center = camera.projectToScreen(Vec3.ZERO, 800, 600)!!
        assertEquals(400.0, center.x, 1e-6)
        assertEquals(300.0, center.y, 1e-6)
        assertNull(camera.projectToScreen(Vec3(0.0, 0.0, 20.0), 800, 600))
    }

    @Test fun screenRayThroughCenterHitsTarget() {
        val camera = Camera3D(position = Vec3(0.0, 0.0, 10.0))
        val ray = camera.screenPointToRay(400.0, 300.0, 800, 600)
        assertEquals(0.0, ray.direction.x, 1e-9)
        assertEquals(-1.0, ray.direction.z, 1e-9)
        assertEquals(
            10.0,
            ray.intersectPlane(
                Plane3.fromPointAndNormal(Vec3.ZERO, Vec3.UNIT_Z),
            )!!,
            1e-9,
        )
    }

    @Test fun frustumCulling() {
        val camera = Camera3D(position = Vec3(0.0, 0.0, 10.0))
        assertTrue(camera.isVisible(Sphere3(Vec3.ZERO, 1.0), 4.0 / 3.0))
        assertFalse(camera.isVisible(Sphere3(Vec3(100.0, 0.0, 0.0), 1.0), 4.0 / 3.0))
        assertFalse(camera.isVisible(Sphere3(Vec3(0.0, 0.0, 50.0), 1.0), 4.0 / 3.0))
    }

    @Test fun parallaxAndDepthCompensation() {
        val shift = parallaxShift(10.0, Vec2(100.0, 0.0), 10.0)
        assertEquals(-50.0, shift.x, 1e-9)
        assertEquals(2.0, depthCompensationScale(10.0, 10.0), 1e-9)
        assertEquals(1.0, depthCompensationScale(0.0, 10.0), 1e-9)
    }

    @Test fun orbitRigLooksAtTarget() {
        val rig = OrbitRig(Vec3.ZERO, 10.0, 0.0, 0.0)
        val camera = rig.camera()
        assertEquals(10.0, camera.position.z, 1e-9)
        assertEquals(-1.0, camera.forward.z, 1e-9)
        val side = rig.rotatedBy(PI / 2, 0.0).camera()
        assertEquals(10.0, side.position.x, 1e-9)
    }

    @Test fun cameraMoveInterpolates() {
        val move =
            CameraMove(
                from = Camera3D(position = Vec3(0.0, 0.0, 10.0)),
                to = Camera3D(position = Vec3(10.0, 0.0, 10.0)),
                lookTargetFrom = Vec3.ZERO,
                lookTargetTo = Vec3.ZERO,
            )
        val middle = move.at(0.5)
        assertEquals(5.0, middle.position.x, 1e-9)
        val toTarget = (Vec3.ZERO - middle.position).normalized()
        assertEquals(1.0, middle.forward.dot(toTarget), 1e-9)
    }
}
