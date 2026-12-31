package com.rotalex.videostudio.core.engine.three

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.math.abs

class MeshTest {
    @Test fun boxGeometry() {
        val box = MeshPrimitives.box(2.0, 4.0, 6.0)
        assertEquals(12, box.triangleCount)
        assertEquals(24, box.vertices.size)
        val bounds = box.bounds()
        assertEquals(Vec3(-1.0, -2.0, -3.0), bounds.min)
        assertEquals(Vec3(1.0, 2.0, 3.0), bounds.max)
        assertEquals(48.0, box.signedVolume(), 1e-9)
    }

    @Test fun sphereVerticesOnRadius() {
        val sphere = MeshPrimitives.sphere(3.0, 16, 12)
        for (vertex in sphere.vertices) {
            assertEquals(3.0, vertex.position.length(), 1e-9)
            assertEquals(1.0, vertex.normal.length(), 1e-9)
        }
        assertTrue(sphere.surfaceArea() > 100.0)
    }

    @Test fun icosphereSubdivisionCounts() {
        val base = MeshPrimitives.icosphere(1.0, 0)
        assertEquals(20, base.triangleCount)
        val subdivided = MeshPrimitives.icosphere(1.0, 2)
        assertEquals(320, subdivided.triangleCount)
        for (vertex in subdivided.vertices) {
            assertEquals(1.0, vertex.position.length(), 1e-9)
        }
    }

    @Test fun cylinderAndCone() {
        val cylinder = MeshPrimitives.cylinder(1.0, 1.0, 2.0, 12)
        assertTrue(cylinder.triangleCount > 24)
        val cone = MeshPrimitives.cone(1.0, 2.0, 12)
        assertEquals(1.0, cone.bounds().max.y, 1e-9)
    }

    @Test fun computedNormalsPointOutward() {
        val box = MeshPrimitives.cube(2.0).withComputedNormals()
        for (vertex in box.vertices) {
            assertTrue(vertex.normal.dot(vertex.position) > 0.0)
        }
    }

    @Test fun mergeAndTransform() {
        val merged =
            MeshPrimitives
                .cube(1.0)
                .merged(
                    MeshPrimitives.cube(1.0).transformed(
                        Mat4.translation(Vec3(5.0, 0.0, 0.0)),
                    ),
                )
        assertEquals(24, merged.triangleCount)
        assertEquals(5.5, merged.bounds().max.x, 1e-9)
    }

    @Test fun flatShadingDuplicatesVertices() {
        val flat = MeshPrimitives.sphere(1.0, 8, 6).toFlatShaded()
        assertEquals(flat.indices.size, flat.vertices.size)
    }
}

class LightingTest {
    @Test fun diffuseRespondsToAngle() {
        val material = Material3(albedo = Color3.WHITE)
        val lights =
            listOf(
                Light3.Directional(Vec3.UNIT_Y, Color3.WHITE, 1.0),
            )
        val facing =
            shadeFragment(
                material,
                Vec3.ZERO,
                Vec3.UNIT_Y,
                Vec3.UNIT_Z,
                lights,
            )
        val edge =
            shadeFragment(
                material,
                Vec3.ZERO,
                Vec3.UNIT_X,
                Vec3.UNIT_Z,
                lights,
            )
        assertTrue(facing.r > 0.9)
        assertEquals(0.0, edge.r, 1e-9)
    }

    @Test fun pointLightFallsOff() {
        val material = Material3(albedo = Color3.WHITE)

        fun shadeAt(distance: Double): Double =
            shadeFragment(
                material,
                Vec3.ZERO,
                Vec3.UNIT_Y,
                Vec3.UNIT_Z,
                listOf(Light3.Point(Vec3(0.0, distance, 0.0), Color3.WHITE, 10.0)),
            ).r
        assertTrue(shadeAt(1.0) > shadeAt(2.0))
        assertTrue(shadeAt(2.0) > shadeAt(4.0))
    }

    @Test fun spotConeLimitsLight() {
        val material = Material3(albedo = Color3.WHITE)
        val spot =
            Light3.Spot(
                position = Vec3(0.0, 5.0, 0.0),
                direction = Vec3(0.0, -1.0, 0.0),
                innerAngleRadians = 0.2,
                outerAngleRadians = 0.4,
                intensity = 50.0,
            )
        val inside =
            shadeFragment(
                material,
                Vec3.ZERO,
                Vec3.UNIT_Y,
                Vec3.UNIT_Z,
                listOf(spot),
            )
        val outside =
            shadeFragment(
                material,
                Vec3(10.0, 0.0, 0.0),
                Vec3.UNIT_Y,
                Vec3.UNIT_Z,
                listOf(spot),
            )
        assertTrue(inside.r > 0.0)
        assertEquals(0.0, outside.r, 1e-9)
    }

    @Test fun srgbRoundTrip() {
        val color = Color3(0.2, 0.5, 0.9)
        val restored = color.toLinear().toSrgb()
        assertEquals(color.r, restored.r, 1e-9)
        assertEquals(color.g, restored.g, 1e-9)
        assertEquals(color.b, restored.b, 1e-9)
    }

    @Test fun fogAndToneMapping() {
        assertEquals(0.0, fogFactor(0.0, 0.1), 1e-9)
        assertTrue(fogFactor(100.0, 0.1) > 0.99)
        val mapped = toneMapAces(Color3(4.0, 2.0, 1.0))
        assertTrue(mapped.r in 0.0..1.0 && mapped.r > mapped.g)
    }
}

class RasterizerTest {
    @Test fun sourceOverBlending() {
        val halfRed = (128 shl 24) or (255 shl 16)
        val overBlue = sourceOver(0xFF0000FF.toInt(), halfRed)
        val (color, alpha) = unpackArgb(overBlue)
        assertEquals(1.0, alpha, 0.01)
        assertTrue(color.r > 0.4 && color.b > 0.4)
        assertEquals(0xFF0000FF.toInt(), sourceOver(0xFF0000FF.toInt(), 0))
    }

    @Test fun textureSamplingWraps() {
        val texture = Texture2D.checkerboard(16, 2)
        val a = texture.sample(Vec2(0.1, 0.9))
        val b = texture.sample(Vec2(1.1, 0.9))
        assertEquals(a.first.r, b.first.r, 1e-9)
        assertTrue(texture.mips().size > 2)
    }

    @Test fun rendersCubeWithDepth() {
        val root = Node3D("root")
        val cube = Node3D("cube")
        cube.mesh = MeshPrimitives.cube(2.0)
        cube.material = Material3(albedo = Color3(0.9, 0.3, 0.2))
        cube.transform =
            Transform3D(
                rotation = Quaternion.fromEulerXYZ(0.4, 0.6, 0.0),
            )
        root.addChild(cube)
        val buffer = FrameBuffer(160, 120)
        val stats =
            SceneRenderer().render(
                root,
                Camera3D(position = Vec3(0.0, 0.0, 6.0)),
                buffer,
                extraLights =
                    listOf(
                        Light3.Ambient(intensity = 0.35),
                        Light3.Directional(Vec3(0.5, 1.0, 0.8).normalized(), intensity = 1.2),
                    ),
            )
        assertEquals(1, stats.meshesDrawn)
        assertTrue(stats.trianglesSubmitted > 0)
        assertTrue(buffer.coveredPixelCount() > 500)
        val center = buffer.pixelAt(80, 60)
        assertTrue((center ushr 24) == 255)
        // Deterministic: rendering again gives identical pixels.
        val second = FrameBuffer(160, 120)
        SceneRenderer().render(
            root,
            Camera3D(position = Vec3(0.0, 0.0, 6.0)),
            second,
            extraLights =
                listOf(
                    Light3.Ambient(intensity = 0.35),
                    Light3.Directional(Vec3(0.5, 1.0, 0.8).normalized(), intensity = 1.2),
                ),
        )
        assertTrue(buffer.pixels.contentEquals(second.pixels))
    }

    @Test fun nearerObjectWinsDepth() {
        val root = Node3D("root")
        val far = Node3D("far")
        far.mesh = MeshPrimitives.quad(4.0, 4.0)
        far.material = Material3.unlit(Color3(0.0, 0.0, 1.0))
        far.transform = Transform3D.at(Vec3(0.0, 0.0, -2.0))
        val near = Node3D("near")
        near.mesh = MeshPrimitives.quad(2.0, 2.0)
        near.material = Material3.unlit(Color3(1.0, 0.0, 0.0))
        near.transform = Transform3D.at(Vec3(0.0, 0.0, 0.0))
        root.addChild(far)
        root.addChild(near)
        val buffer = FrameBuffer(100, 100)
        SceneRenderer().render(
            root,
            Camera3D(position = Vec3(0.0, 0.0, 6.0)),
            buffer,
        )
        val (centerColor, _) = unpackArgb(buffer.pixelAt(50, 50))
        assertTrue(centerColor.r > centerColor.b, "near red quad should win")
    }

    @Test fun nearPlaneClippingKeepsPartialTriangle() {
        val polygon =
            listOf(
                Vertex3(Vec3(-1.0, -1.0, -0.05)),
                Vertex3(Vec3(1.0, -1.0, -2.0)),
                Vertex3(Vec3(0.0, 1.0, -2.0)),
            )
        val clipped = clipPolygonNearPlane(polygon, 0.1)
        assertTrue(clipped.size >= 3)
        assertTrue(clipped.all { it.position.z <= -0.1 + 1e-9 })
    }

    @Test fun layerBandsCompositeInOrder() {
        val red = IntArray(100 * 100) { 0xFFFF0000.toInt() }
        val bands =
            listOf(
                LayerBand.Image(0, 1.0, 100, 100, red),
                LayerBand.Image(
                    1,
                    0.5,
                    50,
                    50,
                    IntArray(50 * 50) { 0xFF0000FF.toInt() },
                    25,
                    25,
                ),
            )
        val target = FrameBuffer(100, 100)
        compositeBands(bands, target)
        val (corner, _) = unpackArgb(target.pixelAt(2, 2))
        assertTrue(corner.r > 0.9)
        val (center, _) = unpackArgb(target.pixelAt(50, 50))
        assertTrue(center.r > 0.3 && center.b > 0.3)
    }
}

class GltfParserTest {
    private fun sampleGltf(): String {
        // One triangle: positions + indices in a base64 buffer.
        val positions =
            floatArrayOf(
                0f,
                1f,
                0f,
                -1f,
                -1f,
                0f,
                1f,
                -1f,
                0f,
            )
        val indices = shortArrayOf(0, 1, 2)
        val buffer =
            java.nio.ByteBuffer
                .allocate(36 + 6)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        positions.forEach { buffer.putFloat(it) }
        indices.forEach { buffer.putShort(it) }
        val encoded = Base64.getEncoder().encodeToString(buffer.array())
        return """
            {
              "asset": {"version": "2.0"},
              "scene": 0,
              "scenes": [{"nodes": [0]}],
              "nodes": [{"name": "tri", "mesh": 0, "translation": [0, 0, -5]}],
              "meshes": [{"name": "triangle", "primitives": [
                {"attributes": {"POSITION": 0}, "indices": 1, "material": 0}
              ]}],
              "materials": [{
                "name": "red",
                "pbrMetallicRoughness": {
                  "baseColorFactor": [1, 0, 0, 1],
                  "metallicFactor": 0.0, "roughnessFactor": 0.9
                }
              }],
              "buffers": [{
                "uri": "data:application/octet-stream;base64,$encoded",
                "byteLength": 42
              }],
              "bufferViews": [
                {"buffer": 0, "byteOffset": 0, "byteLength": 36},
                {"buffer": 0, "byteOffset": 36, "byteLength": 6}
              ],
              "accessors": [
                {"bufferView": 0, "componentType": 5126, "count": 3, "type": "VEC3"},
                {"bufferView": 1, "componentType": 5123, "count": 3, "type": "SCALAR"}
              ]
            }
            """.trimIndent()
    }

    @Test fun parsesEmbeddedTriangle() {
        val document = GltfParser().parse(sampleGltf())
        assertEquals(1, document.roots.size)
        val node = document.roots[0]
        assertEquals("tri", node.name)
        assertEquals(-5.0, node.transform.translation.z, 1e-9)
        assertEquals(1, node.mesh!!.triangleCount)
        assertEquals(
            1.0,
            document.materials[0]
                .material.albedo.r,
            1e-9,
        )
        // Normals were computed (not authored).
        val normal = node.mesh!!.vertices[0].normal
        assertTrue(abs(normal.z) > 0.9)
    }

    @Test fun rejectsUnknownComponentType() {
        val broken = sampleGltf().replace("5126", "9999")
        org.junit.jupiter.api.Assertions.assertThrows(
            GltfParseException::class.java,
        ) { GltfParser().parse(broken) }
    }

    @Test fun animationSamplerInterpolates() {
        val sampler =
            GltfAnimationSampler(
                times = doubleArrayOf(0.0, 1.0),
                values =
                    listOf(
                        doubleArrayOf(0.0, 0.0, 0.0),
                        doubleArrayOf(2.0, 4.0, 6.0),
                    ),
                interpolation = "LINEAR",
            )
        val middle = sampler.valueAt(0.5)
        assertEquals(1.0, middle[0], 1e-9)
        assertEquals(2.0, middle[1], 1e-9)
        assertEquals(3.0, middle[2], 1e-9)
        val step =
            GltfAnimationSampler(
                doubleArrayOf(0.0, 1.0),
                listOf(doubleArrayOf(0.0), doubleArrayOf(9.0)),
                "STEP",
            )
        assertEquals(0.0, step.valueAt(0.99)[0], 1e-9)
    }

    @Test fun quaternionSamplerUsesSlerp() {
        val sampler =
            GltfAnimationSampler(
                times = doubleArrayOf(0.0, 1.0),
                values =
                    listOf(
                        doubleArrayOf(0.0, 0.0, 0.0, 1.0),
                        doubleArrayOf(0.0, 1.0, 0.0, 0.0),
                    ),
                interpolation = "LINEAR",
            )
        val middle = sampler.valueAt(0.5)
        val length = kotlin.math.sqrt(middle.sumOf { it * it })
        assertEquals(1.0, length, 1e-9)
        assertFalse(middle[1] == 0.5)
    }
}
