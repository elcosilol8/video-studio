package com.rotalex.videostudio.core.engine.three

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One mesh vertex: position, normal, uv and optional vertex colour. */
public data class Vertex3(
    public val position: Vec3,
    public val normal: Vec3 = Vec3.UNIT_Y,
    public val uv: Vec2 = Vec2.ZERO,
    public val color: Vec4 = Vec4(1.0, 1.0, 1.0, 1.0),
) {
    public fun transformed(
        matrix: Mat4,
        normalMatrix: Mat3,
    ): Vertex3 =
        Vertex3(
            position = matrix.transformPoint(position),
            normal = (normalMatrix * normal).normalized(),
            uv = uv,
            color = color,
        )

    public fun lerp(
        other: Vertex3,
        t: Double,
    ): Vertex3 =
        Vertex3(
            position = position.lerp(other.position, t),
            normal = normal.lerp(other.normal, t).normalized(),
            uv = uv.lerp(other.uv, t),
            color = color + (other.color - color) * t,
        )
}

/**
 * Indexed triangle mesh. Indices are triples; winding is counter-clockwise
 * when viewed from the front face (right-handed, Y up).
 */
public class Mesh3(
    public val vertices: List<Vertex3>,
    public val indices: List<Int>,
    public val name: String = "",
) {
    init {
        require(indices.size % 3 == 0) { "index count must be a multiple of 3" }
        require(indices.all { it in vertices.indices }) { "index out of vertex range" }
    }

    public val triangleCount: Int get() = indices.size / 3
    public val isEmpty: Boolean get() = indices.isEmpty()

    public fun triangle(index: Int): Triple<Vertex3, Vertex3, Vertex3> {
        val base = index * 3
        return Triple(
            vertices[indices[base]],
            vertices[indices[base + 1]],
            vertices[indices[base + 2]],
        )
    }

    public fun bounds(): Aabb3 = Aabb3.of(vertices.map { it.position })

    public fun boundingSphere(): Sphere3 = Sphere3.of(vertices.map { it.position })

    /** Applies [matrix] to positions and the normal matrix to normals. */
    public fun transformed(matrix: Mat4): Mesh3 {
        val normalMatrix = matrix.normalMatrix()
        return Mesh3(vertices.map { it.transformed(matrix, normalMatrix) }, indices, name)
    }

    /** Recomputes smooth vertex normals from face normals (area weighted). */
    public fun withComputedNormals(): Mesh3 {
        val accumulated = Array(vertices.size) { Vec3.ZERO }
        for (t in 0 until triangleCount) {
            val i0 = indices[t * 3]
            val i1 = indices[t * 3 + 1]
            val i2 = indices[t * 3 + 2]
            val p0 = vertices[i0].position
            val p1 = vertices[i1].position
            val p2 = vertices[i2].position
            val faceNormal = (p1 - p0).cross(p2 - p0)
            accumulated[i0] += faceNormal
            accumulated[i1] += faceNormal
            accumulated[i2] += faceNormal
        }
        return Mesh3(
            vertices.mapIndexed { i, vertex ->
                vertex.copy(normal = accumulated[i].normalizedOr(Vec3.UNIT_Y))
            },
            indices,
            name,
        )
    }

    /** Flat shading variant: vertices duplicated per face with face normals. */
    public fun toFlatShaded(): Mesh3 {
        val flatVertices = ArrayList<Vertex3>(indices.size)
        val flatIndices = ArrayList<Int>(indices.size)
        for (t in 0 until triangleCount) {
            val (a, b, c) = triangle(t)
            val normal =
                (b.position - a.position)
                    .cross(c.position - a.position)
                    .normalizedOr(Vec3.UNIT_Y)
            for (vertex in listOf(a, b, c)) {
                flatIndices.add(flatVertices.size)
                flatVertices.add(vertex.copy(normal = normal))
            }
        }
        return Mesh3(flatVertices, flatIndices, name)
    }

    /** Reverses winding (inside-out), flipping normals too. */
    public fun flipped(): Mesh3 {
        val flippedIndices = ArrayList<Int>(indices.size)
        for (t in 0 until triangleCount) {
            flippedIndices.add(indices[t * 3])
            flippedIndices.add(indices[t * 3 + 2])
            flippedIndices.add(indices[t * 3 + 1])
        }
        return Mesh3(vertices.map { it.copy(normal = -it.normal) }, flippedIndices, name)
    }

    /** Merges meshes, offsetting indices; materials are the caller's concern. */
    public fun merged(other: Mesh3): Mesh3 =
        Mesh3(
            vertices + other.vertices,
            indices + other.indices.map { it + vertices.size },
            name,
        )

    /** Total surface area. */
    public fun surfaceArea(): Double {
        var area = 0.0
        for (t in 0 until triangleCount) {
            val (a, b, c) = triangle(t)
            area += (b.position - a.position).cross(c.position - a.position).length() / 2.0
        }
        return area
    }

    /** Signed volume (positive for outward winding on a closed mesh). */
    public fun signedVolume(): Double {
        var volume = 0.0
        for (t in 0 until triangleCount) {
            val (a, b, c) = triangle(t)
            volume += a.position.dot(b.position.cross(c.position)) / 6.0
        }
        return volume
    }

    /** Centroid of vertices (not area weighted). */
    public fun centroid(): Vec3 {
        if (vertices.isEmpty()) return Vec3.ZERO
        var sum = Vec3.ZERO
        for (vertex in vertices) sum += vertex.position
        return sum / vertices.size.toDouble()
    }

    /** Moves the mesh so its bounds centre sits at the origin. */
    public fun centered(): Mesh3 {
        val center = bounds().center
        return Mesh3(
            vertices.map { it.copy(position = it.position - center) },
            indices,
            name,
        )
    }

    /** Scales so the largest bounds dimension equals [targetSize]. */
    public fun normalizedToSize(targetSize: Double): Mesh3 {
        val size = bounds().size
        val largest = maxOf(size.x, size.y, size.z)
        if (largest < 1e-12) return this
        val factor = targetSize / largest
        return transformed(Mat4.scaling(Vec3(factor, factor, factor)))
    }
}

/** Procedural primitive meshes with correct normals and UVs. */
public object MeshPrimitives {
    /** Axis-aligned box centred at origin. 24 vertices (per-face normals). */
    public fun box(
        width: Double,
        height: Double,
        depth: Double,
    ): Mesh3 {
        val hx = width / 2
        val hy = height / 2
        val hz = depth / 2
        val faces =
            listOf(
                // normal, four corners counter-clockwise from outside
                Vec3.UNIT_X to
                    listOf(
                        Vec3(hx, -hy, hz),
                        Vec3(hx, -hy, -hz),
                        Vec3(hx, hy, -hz),
                        Vec3(hx, hy, hz),
                    ),
                -Vec3.UNIT_X to
                    listOf(
                        Vec3(-hx, -hy, -hz),
                        Vec3(-hx, -hy, hz),
                        Vec3(-hx, hy, hz),
                        Vec3(-hx, hy, -hz),
                    ),
                Vec3.UNIT_Y to
                    listOf(
                        Vec3(-hx, hy, hz),
                        Vec3(hx, hy, hz),
                        Vec3(hx, hy, -hz),
                        Vec3(-hx, hy, -hz),
                    ),
                -Vec3.UNIT_Y to
                    listOf(
                        Vec3(-hx, -hy, -hz),
                        Vec3(hx, -hy, -hz),
                        Vec3(hx, -hy, hz),
                        Vec3(-hx, -hy, hz),
                    ),
                Vec3.UNIT_Z to
                    listOf(
                        Vec3(-hx, -hy, hz),
                        Vec3(hx, -hy, hz),
                        Vec3(hx, hy, hz),
                        Vec3(-hx, hy, hz),
                    ),
                -Vec3.UNIT_Z to
                    listOf(
                        Vec3(hx, -hy, -hz),
                        Vec3(-hx, -hy, -hz),
                        Vec3(-hx, hy, -hz),
                        Vec3(hx, hy, -hz),
                    ),
            )
        val vertices = ArrayList<Vertex3>()
        val indices = ArrayList<Int>()
        val uvs = listOf(Vec2(0.0, 0.0), Vec2(1.0, 0.0), Vec2(1.0, 1.0), Vec2(0.0, 1.0))
        for ((normal, corners) in faces) {
            val base = vertices.size
            corners.forEachIndexed { i, corner ->
                vertices.add(Vertex3(corner, normal, uvs[i]))
            }
            indices.addAll(listOf(base, base + 1, base + 2, base, base + 2, base + 3))
        }
        return Mesh3(vertices, indices, "box")
    }

    public fun cube(size: Double): Mesh3 = box(size, size, size)

    /** UV sphere; poles are duplicated per segment for clean UVs. */
    public fun sphere(
        radius: Double,
        widthSegments: Int = 24,
        heightSegments: Int = 16,
    ): Mesh3 {
        require(radius > 0 && widthSegments >= 3 && heightSegments >= 2) { "bad sphere params" }
        val vertices = ArrayList<Vertex3>()
        val indices = ArrayList<Int>()
        for (y in 0..heightSegments) {
            val v = y.toDouble() / heightSegments
            val phi = v * PI
            for (x in 0..widthSegments) {
                val u = x.toDouble() / widthSegments
                val theta = u * 2.0 * PI
                val normal =
                    Vec3(
                        -cos(theta) * sin(phi),
                        cos(phi),
                        sin(theta) * sin(phi),
                    )
                vertices.add(Vertex3(normal * radius, normal, Vec2(u, 1.0 - v)))
            }
        }
        val row = widthSegments + 1
        for (y in 0 until heightSegments) {
            for (x in 0 until widthSegments) {
                val a = y * row + x
                val b = a + row
                indices.addAll(listOf(a, b, a + 1, b, b + 1, a + 1))
            }
        }
        return Mesh3(vertices, indices, "sphere")
    }

    /** Icosphere by subdividing an icosahedron [subdivisions] times. */
    public fun icosphere(
        radius: Double,
        subdivisions: Int = 2,
    ): Mesh3 {
        require(radius > 0 && subdivisions in 0..5) { "bad icosphere params" }
        val t = (1.0 + sqrt(5.0)) / 2.0
        var positions =
            listOf(
                Vec3(-1.0, t, 0.0),
                Vec3(1.0, t, 0.0),
                Vec3(-1.0, -t, 0.0),
                Vec3(1.0, -t, 0.0),
                Vec3(0.0, -1.0, t),
                Vec3(0.0, 1.0, t),
                Vec3(0.0, -1.0, -t),
                Vec3(0.0, 1.0, -t),
                Vec3(t, 0.0, -1.0),
                Vec3(t, 0.0, 1.0),
                Vec3(-t, 0.0, -1.0),
                Vec3(-t, 0.0, 1.0),
            ).map { it.normalized() * radius }
        var faces =
            listOf(
                intArrayOf(0, 11, 5),
                intArrayOf(0, 5, 1),
                intArrayOf(0, 1, 7),
                intArrayOf(0, 7, 10),
                intArrayOf(0, 10, 11),
                intArrayOf(1, 5, 9),
                intArrayOf(5, 11, 4),
                intArrayOf(11, 10, 2),
                intArrayOf(10, 7, 6),
                intArrayOf(7, 1, 8),
                intArrayOf(3, 9, 4),
                intArrayOf(3, 4, 2),
                intArrayOf(3, 2, 6),
                intArrayOf(3, 6, 8),
                intArrayOf(3, 8, 9),
                intArrayOf(4, 9, 5),
                intArrayOf(2, 4, 11),
                intArrayOf(6, 2, 10),
                intArrayOf(8, 6, 7),
                intArrayOf(9, 8, 1),
            )
        repeat(subdivisions) {
            val midpointCache = HashMap<Long, Int>()
            val mutablePositions = positions.toMutableList()

            fun midpoint(
                a: Int,
                b: Int,
            ): Int {
                val key = minOf(a, b).toLong() shl 32 or maxOf(a, b).toLong()
                return midpointCache.getOrPut(key) {
                    val mid = (mutablePositions[a] + mutablePositions[b]) * 0.5
                    mutablePositions.add(mid.normalized() * radius)
                    mutablePositions.size - 1
                }
            }
            val nextFaces = ArrayList<IntArray>(faces.size * 4)
            for (face in faces) {
                val ab = midpoint(face[0], face[1])
                val bc = midpoint(face[1], face[2])
                val ca = midpoint(face[2], face[0])
                nextFaces.add(intArrayOf(face[0], ab, ca))
                nextFaces.add(intArrayOf(face[1], bc, ab))
                nextFaces.add(intArrayOf(face[2], ca, bc))
                nextFaces.add(intArrayOf(ab, bc, ca))
            }
            positions = mutablePositions
            faces = nextFaces
        }
        val vertices =
            positions.map { position ->
                Vertex3(position, position.normalized(), Vec2.ZERO)
            }
        val indices = faces.flatMap { it.toList() }
        return Mesh3(vertices, indices, "icosphere")
    }

    /** Open or capped cylinder along Y, centred at origin. */
    public fun cylinder(
        radiusTop: Double,
        radiusBottom: Double,
        height: Double,
        radialSegments: Int = 24,
        capped: Boolean = true,
    ): Mesh3 {
        require(radialSegments >= 3 && height > 0) { "bad cylinder params" }
        val vertices = ArrayList<Vertex3>()
        val indices = ArrayList<Int>()
        val slope = (radiusBottom - radiusTop) / height
        for (ring in 0..1) {
            val y = if (ring == 0) -height / 2 else height / 2
            val radius = if (ring == 0) radiusBottom else radiusTop
            for (i in 0..radialSegments) {
                val theta = i.toDouble() / radialSegments * 2.0 * PI
                val sinT = sin(theta)
                val cosT = cos(theta)
                val normal = Vec3(sinT, slope, cosT).normalized()
                vertices.add(
                    Vertex3(
                        Vec3(radius * sinT, y, radius * cosT),
                        normal,
                        Vec2(i.toDouble() / radialSegments, ring.toDouble()),
                    ),
                )
            }
        }
        val row = radialSegments + 1
        for (i in 0 until radialSegments) {
            val a = i
            val b = i + row
            indices.addAll(listOf(a, a + 1, b, a + 1, b + 1, b))
        }
        if (capped) {
            addCap(vertices, indices, radiusBottom, -height / 2, -Vec3.UNIT_Y, radialSegments, flip = true)
            addCap(vertices, indices, radiusTop, height / 2, Vec3.UNIT_Y, radialSegments, flip = false)
        }
        return Mesh3(vertices, indices, "cylinder")
    }

    public fun cone(
        radius: Double,
        height: Double,
        radialSegments: Int = 24,
    ): Mesh3 =
        cylinder(0.0, radius, height, radialSegments, capped = true).let {
            Mesh3(it.vertices, it.indices, "cone")
        }

    private fun addCap(
        vertices: MutableList<Vertex3>,
        indices: MutableList<Int>,
        radius: Double,
        y: Double,
        normal: Vec3,
        segments: Int,
        flip: Boolean,
    ) {
        if (radius <= 0.0) return
        val centerIndex = vertices.size
        vertices.add(Vertex3(Vec3(0.0, y, 0.0), normal, Vec2(0.5, 0.5)))
        val ringStart = vertices.size
        for (i in 0..segments) {
            val theta = i.toDouble() / segments * 2.0 * PI
            vertices.add(
                Vertex3(
                    Vec3(radius * sin(theta), y, radius * cos(theta)),
                    normal,
                    Vec2(0.5 + 0.5 * sin(theta), 0.5 + 0.5 * cos(theta)),
                ),
            )
        }
        for (i in 0 until segments) {
            if (flip) {
                indices.addAll(listOf(centerIndex, ringStart + i + 1, ringStart + i))
            } else {
                indices.addAll(listOf(centerIndex, ringStart + i, ringStart + i + 1))
            }
        }
    }

    /** Flat plane in XZ facing +Y, subdivided for displacement. */
    public fun plane(
        width: Double,
        depth: Double,
        widthSegments: Int = 1,
        depthSegments: Int = 1,
    ): Mesh3 {
        require(widthSegments >= 1 && depthSegments >= 1) { "bad plane params" }
        val vertices = ArrayList<Vertex3>()
        val indices = ArrayList<Int>()
        for (z in 0..depthSegments) {
            for (x in 0..widthSegments) {
                val u = x.toDouble() / widthSegments
                val v = z.toDouble() / depthSegments
                vertices.add(
                    Vertex3(
                        Vec3((u - 0.5) * width, 0.0, (v - 0.5) * depth),
                        Vec3.UNIT_Y,
                        Vec2(u, v),
                    ),
                )
            }
        }
        val row = widthSegments + 1
        for (z in 0 until depthSegments) {
            for (x in 0 until widthSegments) {
                val a = z * row + x
                val b = a + row
                indices.addAll(listOf(a, b, a + 1, a + 1, b, b + 1))
            }
        }
        return Mesh3(vertices, indices, "plane")
    }

    /** Vertical quad in XY facing +Z — the 2.5D layer card. */
    public fun quad(
        width: Double,
        height: Double,
    ): Mesh3 {
        val hx = width / 2
        val hy = height / 2
        val vertices =
            listOf(
                Vertex3(Vec3(-hx, -hy, 0.0), Vec3.UNIT_Z, Vec2(0.0, 0.0)),
                Vertex3(Vec3(hx, -hy, 0.0), Vec3.UNIT_Z, Vec2(1.0, 0.0)),
                Vertex3(Vec3(hx, hy, 0.0), Vec3.UNIT_Z, Vec2(1.0, 1.0)),
                Vertex3(Vec3(-hx, hy, 0.0), Vec3.UNIT_Z, Vec2(0.0, 1.0)),
            )
        return Mesh3(vertices, listOf(0, 1, 2, 0, 2, 3), "quad")
    }

    /** Torus in XZ plane (hole along Y). */
    public fun torus(
        majorRadius: Double,
        minorRadius: Double,
        majorSegments: Int = 32,
        minorSegments: Int = 16,
    ): Mesh3 {
        require(majorRadius > 0 && minorRadius > 0) { "bad torus params" }
        val vertices = ArrayList<Vertex3>()
        val indices = ArrayList<Int>()
        for (i in 0..majorSegments) {
            val u = i.toDouble() / majorSegments
            val theta = u * 2.0 * PI
            val center = Vec3(majorRadius * cos(theta), 0.0, majorRadius * sin(theta))
            for (j in 0..minorSegments) {
                val v = j.toDouble() / minorSegments
                val phi = v * 2.0 * PI
                val normal =
                    Vec3(
                        cos(theta) * cos(phi),
                        sin(phi),
                        sin(theta) * cos(phi),
                    )
                vertices.add(Vertex3(center + normal * minorRadius, normal, Vec2(u, v)))
            }
        }
        val row = minorSegments + 1
        for (i in 0 until majorSegments) {
            for (j in 0 until minorSegments) {
                val a = i * row + j
                val b = a + row
                indices.addAll(listOf(a, b, a + 1, b, b + 1, a + 1))
            }
        }
        return Mesh3(vertices, indices, "torus")
    }

    /** Disc in XZ facing +Y (fan). */
    public fun disc(
        radius: Double,
        segments: Int = 32,
    ): Mesh3 {
        require(radius > 0 && segments >= 3) { "bad disc params" }
        val vertices = ArrayList<Vertex3>()
        val indices = ArrayList<Int>()
        vertices.add(Vertex3(Vec3.ZERO, Vec3.UNIT_Y, Vec2(0.5, 0.5)))
        for (i in 0..segments) {
            val theta = i.toDouble() / segments * 2.0 * PI
            vertices.add(
                Vertex3(
                    Vec3(radius * cos(theta), 0.0, radius * sin(theta)),
                    Vec3.UNIT_Y,
                    Vec2(0.5 + 0.5 * cos(theta), 0.5 + 0.5 * sin(theta)),
                ),
            )
        }
        for (i in 0 until segments) {
            indices.addAll(listOf(0, i + 2, i + 1))
        }
        return Mesh3(vertices, indices, "disc")
    }
}
