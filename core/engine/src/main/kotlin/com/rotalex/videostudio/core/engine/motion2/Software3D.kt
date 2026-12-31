package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Idea 37: minimal software 3D engine, pure Kotlin, seek(t). Own vec/mat
 * math, triangle meshes as data, perspective projection, near-plane
 * clipping, painter's algorithm, flat Lambert + specular shading.
 * Output is draw commands (one polygon per face), so the triangle budget
 * is declared and enforced: hundreds to a few thousand faces per frame.
 */

data class Vec3(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    operator fun plus(o: Vec3): Vec3 = Vec3(x + o.x, y + o.y, z + o.z)

    operator fun minus(o: Vec3): Vec3 = Vec3(x - o.x, y - o.y, z - o.z)

    operator fun times(s: Double): Vec3 = Vec3(x * s, y * s, z * s)

    operator fun div(s: Double): Vec3 = Vec3(x / s, y / s, z / s)

    operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec3): Vec3 =
        Vec3(
            y * o.z - z * o.y,
            z * o.x - x * o.z,
            x * o.y - y * o.x,
        )

    fun length(): Double = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-12) ZERO else this / l
    }

    fun distanceTo(o: Vec3): Double = (this - o).length()

    fun lerpTo(
        o: Vec3,
        t: Double,
    ): Vec3 = Vec3(lerp(x, o.x, t), lerp(y, o.y, t), lerp(z, o.z, t))

    fun reflect(normal: Vec3): Vec3 = this - normal * (2.0 * dot(normal))

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val UP = Vec3(0.0, 1.0, 0.0)
        val FORWARD = Vec3(0.0, 0.0, -1.0)
    }
}

/** Row-major 4x4 matrix; transforms column vectors: v' = M * v. */
class Mat4(
    private val m: DoubleArray,
) {
    init {
        require(m.size == 16) { "Mat4 needs 16 elements" }
    }

    operator fun get(
        row: Int,
        col: Int,
    ): Double = m[row * 4 + col]

    operator fun times(o: Mat4): Mat4 {
        val out = DoubleArray(16)
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                var sum = 0.0
                for (k in 0 until 4) sum += this[r, k] * o[k, c]
                out[r * 4 + c] = sum
            }
        }
        return Mat4(out)
    }

    fun transformPoint(p: Vec3): Vec3 {
        val x = m[0] * p.x + m[1] * p.y + m[2] * p.z + m[3]
        val y = m[4] * p.x + m[5] * p.y + m[6] * p.z + m[7]
        val z = m[8] * p.x + m[9] * p.y + m[10] * p.z + m[11]
        val w = m[12] * p.x + m[13] * p.y + m[14] * p.z + m[15]
        return if (abs(w) < 1e-12 || w == 1.0) Vec3(x, y, z) else Vec3(x / w, y / w, z / w)
    }

    fun transformDirection(d: Vec3): Vec3 =
        Vec3(
            m[0] * d.x + m[1] * d.y + m[2] * d.z,
            m[4] * d.x + m[5] * d.y + m[6] * d.z,
            m[8] * d.x + m[9] * d.y + m[10] * d.z,
        )

    fun transpose(): Mat4 {
        val out = DoubleArray(16)
        for (r in 0 until 4) for (c in 0 until 4) out[c * 4 + r] = this[r, c]
        return Mat4(out)
    }

    companion object {
        fun identity(): Mat4 =
            Mat4(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        fun translation(t: Vec3): Mat4 =
            Mat4(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    t.x,
                    0.0,
                    1.0,
                    0.0,
                    t.y,
                    0.0,
                    0.0,
                    1.0,
                    t.z,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        fun scaling(s: Vec3): Mat4 =
            Mat4(
                doubleArrayOf(
                    s.x,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    s.y,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    s.z,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )

        fun rotationX(a: Double): Mat4 {
            val c = cos(a)
            val s = sin(a)
            return Mat4(
                doubleArrayOf(
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    c,
                    -s,
                    0.0,
                    0.0,
                    s,
                    c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        fun rotationY(a: Double): Mat4 {
            val c = cos(a)
            val s = sin(a)
            return Mat4(
                doubleArrayOf(
                    c,
                    0.0,
                    s,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    -s,
                    0.0,
                    c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        fun rotationZ(a: Double): Mat4 {
            val c = cos(a)
            val s = sin(a)
            return Mat4(
                doubleArrayOf(
                    c,
                    -s,
                    0.0,
                    0.0,
                    s,
                    c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        fun rotationAxis(
            axis: Vec3,
            a: Double,
        ): Mat4 {
            val n = axis.normalized()
            val c = cos(a)
            val s = sin(a)
            val t = 1.0 - c
            return Mat4(
                doubleArrayOf(
                    t * n.x * n.x + c,
                    t * n.x * n.y - s * n.z,
                    t * n.x * n.z + s * n.y,
                    0.0,
                    t * n.x * n.y + s * n.z,
                    t * n.y * n.y + c,
                    t * n.y * n.z - s * n.x,
                    0.0,
                    t * n.x * n.z - s * n.y,
                    t * n.y * n.z + s * n.x,
                    t * n.z * n.z + c,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        /** Euler XYZ intrinsic composition (applied Z then Y then X to vectors). */
        fun euler(
            x: Double,
            y: Double,
            z: Double,
        ): Mat4 = rotationX(x) * rotationY(y) * rotationZ(z)

        /** Right-handed lookAt view matrix (camera looks down -Z). */
        fun lookAt(
            eye: Vec3,
            target: Vec3,
            up: Vec3 = Vec3.UP,
        ): Mat4 {
            val f = (target - eye).normalized()
            val r = f.cross(up).normalized()
            val u = r.cross(f)
            return Mat4(
                doubleArrayOf(
                    r.x,
                    r.y,
                    r.z,
                    -r.dot(eye),
                    u.x,
                    u.y,
                    u.z,
                    -u.dot(eye),
                    -f.x,
                    -f.y,
                    -f.z,
                    f.dot(eye),
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
        }

        fun perspective(
            fovY: Double,
            aspect: Double,
            near: Double,
            far: Double,
        ): Mat4 {
            val f = 1.0 / tan(fovY / 2.0)
            val nf = 1.0 / (near - far)
            return Mat4(
                doubleArrayOf(
                    f / aspect,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    f,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    (far + near) * nf,
                    2.0 * far * near * nf,
                    0.0,
                    0.0,
                    -1.0,
                    0.0,
                ),
            )
        }

        fun orthographic(
            left: Double,
            right: Double,
            bottom: Double,
            top: Double,
            near: Double,
            far: Double,
        ): Mat4 =
            Mat4(
                doubleArrayOf(
                    2.0 / (right - left),
                    0.0,
                    0.0,
                    -(right + left) / (right - left),
                    0.0,
                    2.0 / (top - bottom),
                    0.0,
                    -(top + bottom) / (top - bottom),
                    0.0,
                    0.0,
                    -2.0 / (far - near),
                    -(far + near) / (far - near),
                    0.0,
                    0.0,
                    0.0,
                    1.0,
                ),
            )
    }
}

data class Triangle(
    val a: Int,
    val b: Int,
    val c: Int,
    val color: Rgba? = null,
)

data class Mesh(
    val vertices: List<Vec3>,
    val triangles: List<Triangle>,
    val name: String = "",
) {
    fun bounds(): Pair<Vec3, Vec3> {
        if (vertices.isEmpty()) return Vec3.ZERO to Vec3.ZERO
        var lo = vertices[0]
        var hi = vertices[0]
        for (v in vertices) {
            lo = Vec3(min(lo.x, v.x), min(lo.y, v.y), min(lo.z, v.z))
            hi = Vec3(max(hi.x, v.x), max(hi.y, v.y), max(hi.z, v.z))
        }
        return lo to hi
    }

    fun center(): Vec3 {
        val (lo, hi) = bounds()
        return (lo + hi) / 2.0
    }

    fun transformed(matrix: Mat4): Mesh = copy(vertices = vertices.map { matrix.transformPoint(it) })

    fun translated(offset: Vec3): Mesh = transformed(Mat4.translation(offset))

    fun scaled(factor: Double): Mesh = transformed(Mat4.scaling(Vec3(factor, factor, factor)))

    fun merged(other: Mesh): Mesh {
        val offset = vertices.size
        return Mesh(
            vertices + other.vertices,
            triangles +
                other.triangles.map {
                    Triangle(it.a + offset, it.b + offset, it.c + offset, it.color)
                },
            name,
        )
    }

    /** Recolors every triangle (per-face palette assignment). */
    fun withFaceColors(colors: List<Rgba>): Mesh =
        copy(
            triangles =
                triangles.mapIndexed { i, tri ->
                    tri.copy(color = colors[i % colors.size])
                },
        )
}

object MeshFactory {
    fun cube(size: Double = 1.0): Mesh {
        val s = size / 2.0
        val v =
            listOf(
                Vec3(-s, -s, -s),
                Vec3(s, -s, -s),
                Vec3(s, s, -s),
                Vec3(-s, s, -s),
                Vec3(-s, -s, s),
                Vec3(s, -s, s),
                Vec3(s, s, s),
                Vec3(-s, s, s),
            )
        // Outward-facing CCW triangles per face.
        val faces =
            listOf(
                intArrayOf(4, 5, 6, 7), // front +z
                intArrayOf(1, 0, 3, 2), // back -z
                intArrayOf(5, 1, 2, 6), // right +x
                intArrayOf(0, 4, 7, 3), // left -x
                intArrayOf(7, 6, 2, 3), // top +y
                intArrayOf(0, 1, 5, 4), // bottom -y
            )
        val tris =
            faces.flatMap { f ->
                listOf(Triangle(f[0], f[1], f[2]), Triangle(f[0], f[2], f[3]))
            }
        return Mesh(v, tris, "cube")
    }

    fun box(
        width: Double,
        height: Double,
        depth: Double,
    ): Mesh = cube(1.0).transformed(Mat4.scaling(Vec3(width, height, depth))).copy(name = "box")

    fun sphere(
        radius: Double = 1.0,
        widthSegments: Int = 24,
        heightSegments: Int = 16,
    ): Mesh {
        require(widthSegments >= 3 && heightSegments >= 2) { "sphere segments" }
        val vertices = ArrayList<Vec3>()
        for (iy in 0..heightSegments) {
            val phi = iy.toDouble() / heightSegments * PI
            for (ix in 0..widthSegments) {
                val theta = ix.toDouble() / widthSegments * TAU
                vertices.add(
                    Vec3(
                        -radius * cos(theta) * sin(phi),
                        radius * cos(phi),
                        radius * sin(theta) * sin(phi),
                    ),
                )
            }
        }
        val tris = ArrayList<Triangle>()
        val row = widthSegments + 1
        for (iy in 0 until heightSegments) {
            for (ix in 0 until widthSegments) {
                val a = iy * row + ix
                val b = a + row
                tris.add(Triangle(a, b, a + 1))
                tris.add(Triangle(b, b + 1, a + 1))
            }
        }
        return Mesh(vertices, tris, "sphere")
    }

    fun cylinder(
        radiusTop: Double = 0.8,
        radiusBottom: Double = 1.0,
        height: Double = 2.0,
        segments: Int = 24,
        capped: Boolean = true,
    ): Mesh {
        require(segments >= 3) { "segments >= 3" }
        val vertices = ArrayList<Vec3>()
        val half = height / 2.0
        for (i in 0..segments) {
            val a = i.toDouble() / segments * TAU
            vertices.add(Vec3(cos(a) * radiusBottom, -half, sin(a) * radiusBottom))
        }
        for (i in 0..segments) {
            val a = i.toDouble() / segments * TAU
            vertices.add(Vec3(cos(a) * radiusTop, half, sin(a) * radiusTop))
        }
        val tris = ArrayList<Triangle>()
        val row = segments + 1
        for (i in 0 until segments) {
            tris.add(Triangle(i, i + 1, i + row))
            tris.add(Triangle(i + 1, i + row + 1, i + row))
        }
        if (capped) {
            val bottomCenter = vertices.size
            vertices.add(Vec3(0.0, -half, 0.0))
            val topCenter = vertices.size
            vertices.add(Vec3(0.0, half, 0.0))
            for (i in 0 until segments) {
                tris.add(Triangle(bottomCenter, i + 1, i))
                tris.add(Triangle(topCenter, row + i, row + i + 1))
            }
        }
        return Mesh(vertices, tris, "cylinder")
    }

    fun cone(
        radius: Double = 1.0,
        height: Double = 2.0,
        segments: Int = 24,
    ): Mesh = cylinder(0.0, radius, height, segments).copy(name = "cone")

    fun torus(
        radius: Double = 1.0,
        tube: Double = 0.36,
        radialSegments: Int = 28,
        tubularSegments: Int = 16,
    ): Mesh {
        val vertices = ArrayList<Vec3>()
        for (j in 0..tubularSegments) {
            val v = j.toDouble() / tubularSegments * TAU
            for (i in 0..radialSegments) {
                val u = i.toDouble() / radialSegments * TAU
                val cx = (radius + tube * cos(v)) * cos(u)
                val cy = (radius + tube * cos(v)) * sin(u)
                val cz = tube * sin(v)
                vertices.add(Vec3(cx, cz, cy))
            }
        }
        val tris = ArrayList<Triangle>()
        val row = radialSegments + 1
        for (j in 0 until tubularSegments) {
            for (i in 0 until radialSegments) {
                val a = j * row + i
                val b = a + row
                tris.add(Triangle(a, b, a + 1))
                tris.add(Triangle(b, b + 1, a + 1))
            }
        }
        return Mesh(vertices, tris, "torus")
    }

    fun plane(
        width: Double = 2.0,
        depth: Double = 2.0,
        segments: Int = 1,
    ): Mesh {
        val vertices = ArrayList<Vec3>()
        for (iz in 0..segments) {
            for (ix in 0..segments) {
                vertices.add(
                    Vec3(
                        -width / 2.0 + width * ix / segments,
                        0.0,
                        -depth / 2.0 + depth * iz / segments,
                    ),
                )
            }
        }
        val tris = ArrayList<Triangle>()
        val row = segments + 1
        for (iz in 0 until segments) {
            for (ix in 0 until segments) {
                val a = iz * row + ix
                tris.add(Triangle(a, a + row, a + 1))
                tris.add(Triangle(a + 1, a + row, a + row + 1))
            }
        }
        return Mesh(vertices, tris, "plane")
    }

    fun pyramid(
        base: Double = 1.6,
        height: Double = 1.8,
    ): Mesh {
        val s = base / 2.0
        val v =
            listOf(
                Vec3(-s, 0.0, -s),
                Vec3(s, 0.0, -s),
                Vec3(s, 0.0, s),
                Vec3(-s, 0.0, s),
                Vec3(0.0, height, 0.0),
            )
        val tris =
            listOf(
                Triangle(3, 2, 4),
                Triangle(2, 1, 4),
                Triangle(1, 0, 4),
                Triangle(0, 3, 4),
                Triangle(0, 1, 2),
                Triangle(0, 2, 3),
            )
        return Mesh(v, tris, "pyramid")
    }

    fun octahedron(radius: Double = 1.0): Mesh {
        val v =
            listOf(
                Vec3(radius, 0.0, 0.0),
                Vec3(-radius, 0.0, 0.0),
                Vec3(0.0, radius, 0.0),
                Vec3(0.0, -radius, 0.0),
                Vec3(0.0, 0.0, radius),
                Vec3(0.0, 0.0, -radius),
            )
        val tris =
            listOf(
                Triangle(2, 4, 0),
                Triangle(2, 1, 4),
                Triangle(2, 5, 1),
                Triangle(2, 0, 5),
                Triangle(3, 0, 4),
                Triangle(3, 4, 1),
                Triangle(3, 1, 5),
                Triangle(3, 5, 0),
            )
        return Mesh(v, tris, "octahedron")
    }

    fun icosahedron(radius: Double = 1.0): Mesh {
        val t = (1.0 + sqrt(5.0)) / 2.0
        val raw =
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
            )
        val v = raw.map { it.normalized() * radius }
        val faces =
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
        return Mesh(v, faces.map { Triangle(it[0], it[1], it[2]) }, "icosahedron")
    }

    /** Extrudes a 2D polygon along Z (text/logo slabs). */
    fun extrude(
        polygon: List<Vec2>,
        depth: Double,
    ): Mesh {
        require(polygon.size >= 3) { "polygon 3+" }
        val half = depth / 2.0
        val front = polygon.map { Vec3(it.x, -it.y, half) }
        val back = polygon.map { Vec3(it.x, -it.y, -half) }
        val vertices = front + back
        val n = polygon.size
        val tris = ArrayList<Triangle>()
        // Front/back fans (polygon assumed star-convex enough for a fan).
        for (i in 1 until n - 1) {
            tris.add(Triangle(0, i, i + 1))
            tris.add(Triangle(n, n + i + 1, n + i))
        }
        for (i in 0 until n) {
            val j = (i + 1) % n
            tris.add(Triangle(i, n + i, n + j))
            tris.add(Triangle(i, n + j, j))
        }
        return Mesh(vertices, tris, "extrude")
    }

    /** Extruded bitmap-font word as a 3D slab (idea 37 text). */
    fun extrudedWord(
        word: String,
        depth: Double = 0.32,
        cell: Double = 0.16,
    ): Mesh {
        val points =
            BitmapFont5x7.samplePoints(
                word,
                Rect2(0.0, 0.0, word.length * 6.0 * cell, 7.0 * cell),
            )
        var mesh = Mesh(emptyList(), emptyList(), "word")
        for (p in points) {
            val voxel =
                cube(cell * 0.92).translated(
                    Vec3(p.x - word.length * 3.0 * cell, -(p.y - 3.5 * cell), 0.0),
                )
            mesh = mesh.merged(voxel)
        }
        val zScale = Mat4.scaling(Vec3(1.0, 1.0, depth / max(1e-9, cell)))
        return mesh.transformed(zScale).copy(name = "extruded-word")
    }

    /** Voxel world from a height map: one box column per cell (idea 37 min). */
    fun voxelColumns(
        heights: List<List<Int>>,
        cellSize: Double = 1.0,
        palette: List<Rgba> = ChartStyle().palette,
    ): Mesh {
        var mesh = Mesh(emptyList(), emptyList(), "voxels")
        heights.forEachIndexed { gz, row ->
            row.forEachIndexed { gx, h ->
                for (level in 0 until h) {
                    val cubeMesh =
                        cube(cellSize * 0.96)
                            .translated(Vec3(gx * cellSize, level * cellSize, gz * cellSize))
                            .withFaceColors(listOf(palette[(level + gx + gz) % palette.size]))
                    mesh = mesh.merged(cubeMesh)
                }
            }
        }
        return mesh
    }

    /** Minimal Wavefront OBJ parser: v / f (triangulated fans), ignores rest. */
    fun parseObj(text: String): Mesh {
        val vertices = ArrayList<Vec3>()
        val tris = ArrayList<Triangle>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("v ") -> {
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size >= 4) {
                        vertices.add(
                            Vec3(
                                parts[1].toDoubleOrNull() ?: 0.0,
                                parts[2].toDoubleOrNull() ?: 0.0,
                                parts[3].toDoubleOrNull() ?: 0.0,
                            ),
                        )
                    }
                }
                line.startsWith("f ") -> {
                    val parts = line.split(Regex("\\s+")).drop(1)
                    val indices =
                        parts
                            .mapNotNull { token ->
                                val idx = token.split('/')[0].toIntOrNull() ?: return@mapNotNull null
                                if (idx < 0) vertices.size + idx else idx - 1
                            }.filter { it in vertices.indices }
                    for (i in 1 until indices.size - 1) {
                        tris.add(Triangle(indices[0], indices[i], indices[i + 1]))
                    }
                }
            }
        }
        return Mesh(vertices, tris, "obj")
    }

    fun toObj(mesh: Mesh): String {
        val sb = StringBuilder()
        sb.append("# motion2 software3d export\n")
        for (v in mesh.vertices) {
            sb.append("v ${v.x} ${v.y} ${v.z}\n")
        }
        for (t in mesh.triangles) {
            sb.append("f ${t.a + 1} ${t.b + 1} ${t.c + 1}\n")
        }
        return sb.toString()
    }
}

data class Camera3D(
    val eye: Vec3 = Vec3(0.0, 0.6, 5.2),
    val target: Vec3 = Vec3.ZERO,
    val up: Vec3 = Vec3.UP,
    val fovY: Double = 0.92,
    val near: Double = 0.1,
    val far: Double = 60.0,
) {
    fun viewMatrix(): Mat4 = Mat4.lookAt(eye, target, up)

    fun projectionMatrix(aspect: Double): Mat4 = Mat4.perspective(fovY, aspect, near, far)

    companion object {
        /** Orbit camera: yaw/pitch/distance as pure functions of t. */
        fun orbit(
            t: Double,
            radius: Double = 5.2,
            yawSpeed: Double = 0.55,
            pitchBase: Double = 0.32,
            pitchAmp: Double = 0.16,
            target: Vec3 = Vec3.ZERO,
            fovY: Double = 0.92,
        ): Camera3D {
            val yaw = t * yawSpeed
            val pitch = pitchBase + sin(t * 0.43) * pitchAmp
            val eye =
                target +
                    Vec3(
                        sin(yaw) * cos(pitch) * radius,
                        sin(pitch) * radius,
                        cos(yaw) * cos(pitch) * radius,
                    )
            return Camera3D(eye = eye, target = target, fovY = fovY)
        }

        /** Dolly: radius breathes between near/far framings. */
        fun dolly(
            t: Double,
            nearR: Double = 3.4,
            farR: Double = 7.0,
            period: Double = 6.0,
        ): Camera3D {
            val f = 0.5 - 0.5 * cos(t / period * TAU)
            val radius = lerp(farR, nearR, Easing.IN_OUT_CUBIC.apply(f))
            val fov = lerp(0.72, 1.12, f) // counter-zoom: vertigo feel
            return orbit(t, radius = radius, fovY = fov)
        }
    }
}

data class Light3D(
    val direction: Vec3 = Vec3(-0.45, -0.8, -0.4).normalized(),
    val color: Rgba = Rgba.WHITE,
    val ambient: Double = 0.34,
    val specularStrength: Double = 0.35,
    val shininess: Double = 28.0,
)

data class SceneObject(
    val mesh: Mesh,
    val position: Vec3 = Vec3.ZERO,
    val rotation: Vec3 = Vec3.ZERO, // euler radians
    val scale: Double = 1.0,
    val color: Rgba = Rgba.fromHex("#4CC9F0"),
    val wireframe: Boolean = false,
    val flatShading: Boolean = true,
) {
    fun modelMatrix(): Mat4 =
        Mat4.translation(position) *
            Mat4.euler(rotation.x, rotation.y, rotation.z) *
            Mat4.scaling(Vec3(scale, scale, scale))
}

data class ProjectedFace(
    val points: List<Vec2>,
    val depth: Double,
    val color: Rgba,
    val wireframe: Boolean,
)

/**
 * Painter's-algorithm renderer. Faces are transformed to view space,
 * clipped against the near plane, projected, back-face culled (optional),
 * shaded flat, sorted far-to-near and emitted as polygons.
 */
class SoftwareRenderer(
    private val viewport: Rect2,
    private val maxFaces: Int = 6000,
) {
    init {
        require(maxFaces > 0) { "maxFaces > 0" }
    }

    fun render(
        objects: List<SceneObject>,
        camera: Camera3D,
        light: Light3D = Light3D(),
        cullBackFaces: Boolean = true,
    ): MotionFrame = renderAt(0.0, objects, camera, light, cullBackFaces)

    fun renderAt(
        t: Double,
        objects: List<SceneObject>,
        camera: Camera3D,
        light: Light3D = Light3D(),
        cullBackFaces: Boolean = true,
    ): MotionFrame {
        val faces = projectFaces(objects, camera, light, cullBackFaces)
        val b = FrameBuilder()
        for (face in faces) {
            if (face.wireframe) {
                b.polyline(face.points, Paint(face.color, 1.4, false), closed = true)
            } else {
                b.polygon(face.points, Paint(face.color))
                // Hairline edge hides painter seams between coplanar faces.
                b.polyline(
                    face.points,
                    Paint(face.color.darken(0.16).scaleAlpha(0.55), 0.8, false),
                    closed = true,
                )
            }
        }
        return b.build(t, "software-3d")
    }

    fun projectFaces(
        objects: List<SceneObject>,
        camera: Camera3D,
        light: Light3D = Light3D(),
        cullBackFaces: Boolean = true,
    ): List<ProjectedFace> {
        val view = camera.viewMatrix()
        val aspect = viewport.width / max(1.0, viewport.height)
        val focal = (viewport.height / 2.0) / tan(camera.fovY / 2.0)
        val out = ArrayList<ProjectedFace>()
        val lightDirView = view.transformDirection(-light.direction).normalized()
        for (obj in objects) {
            val model = obj.modelMatrix()
            val modelView = view * model
            val viewVerts = obj.mesh.vertices.map { modelView.transformPoint(it) }
            val worldVerts = obj.mesh.vertices.map { model.transformPoint(it) }
            for (tri in obj.mesh.triangles) {
                if (out.size >= maxFaces) break
                val va = viewVerts[tri.a]
                val vb = viewVerts[tri.b]
                val vc = viewVerts[tri.c]
                // Back-face culling in view space (camera at origin, -Z fwd).
                val normalView = (vb - va).cross(vc - va)
                if (cullBackFaces && !obj.wireframe) {
                    val centroid = (va + vb + vc) / 3.0
                    if (normalView.dot(centroid) >= 0.0) continue
                }
                val clipped = clipNearPlane(listOf(va, vb, vc), camera.near)
                if (clipped.size < 3) continue
                // Flat shading from world normal.
                val wa = worldVerts[tri.a]
                val wb = worldVerts[tri.b]
                val wc = worldVerts[tri.c]
                val normalWorld = (wb - wa).cross(wc - wa).normalized()
                val baseColor = tri.color ?: obj.color
                val shaded = shade(baseColor, normalWorld, light, camera.eye, (wa + wb + wc) / 3.0)
                val projected =
                    clipped.map { v ->
                        val invZ = 1.0 / max(1e-9, -v.z)
                        Vec2(
                            viewport.center.x + v.x * focal * invZ / aspect * aspect,
                            viewport.center.y - v.y * focal * invZ,
                        )
                    }
                val depth = clipped.sumOf { -it.z } / clipped.size
                out.add(ProjectedFace(projected, depth, shaded, obj.wireframe))
            }
        }
        // Painter: far first.
        return out.sortedByDescending { it.depth }
    }

    fun shade(
        base: Rgba,
        normal: Vec3,
        light: Light3D,
        eye: Vec3,
        point: Vec3,
    ): Rgba {
        val toLight = (-light.direction).normalized()
        val diffuse = max(0.0, normal.dot(toLight))
        val viewDir = (eye - point).normalized()
        val half = (toLight + viewDir).normalized()
        val specular =
            Math.pow(max(0.0, normal.dot(half)), light.shininess) *
                light.specularStrength
        val intensity = light.ambient + (1.0 - light.ambient) * diffuse
        return Rgba(
            clamp01(base.r * intensity * light.color.r + specular),
            clamp01(base.g * intensity * light.color.g + specular),
            clamp01(base.b * intensity * light.color.b + specular),
            base.a,
        )
    }

    /** Sutherland-Hodgman against z <= -near in view space. */
    fun clipNearPlane(
        polygon: List<Vec3>,
        near: Double,
    ): List<Vec3> {
        if (polygon.isEmpty()) return polygon
        val out = ArrayList<Vec3>()
        var prev = polygon.last()
        var prevIn = prev.z <= -near
        for (cur in polygon) {
            val curIn = cur.z <= -near
            if (curIn != prevIn) {
                val f = (-near - prev.z) / (cur.z - prev.z)
                out.add(prev.lerpTo(cur, f))
            }
            if (curIn) out.add(cur)
            prev = cur
            prevIn = curIn
        }
        return out
    }

    /** Ground grid + soft blob shadows under objects (cheap grounding). */
    fun groundCommands(
        objects: List<SceneObject>,
        camera: Camera3D,
        groundY: Double = -1.25,
        extent: Double = 4.0,
        divisions: Int = 8,
    ): List<DrawCommand> {
        val view = camera.viewMatrix()
        val focal = (viewport.height / 2.0) / tan(camera.fovY / 2.0)

        fun project(p: Vec3): Vec2? {
            val v = view.transformPoint(p)
            if (v.z >= -camera.near) return null
            val invZ = 1.0 / -v.z
            return Vec2(
                viewport.center.x + v.x * focal * invZ,
                viewport.center.y - v.y * focal * invZ,
            )
        }
        val out = ArrayList<DrawCommand>()
        val step = extent * 2.0 / divisions
        for (i in 0..divisions) {
            val c = -extent + i * step
            val a1 = project(Vec3(c, groundY, -extent))
            val b1 = project(Vec3(c, groundY, extent))
            if (a1 != null && b1 != null) {
                out.add(
                    DrawCommand.Line(
                        a1,
                        b1,
                        Paint(Rgba(1.0, 1.0, 1.0, 0.13), 1.0, false),
                    ),
                )
            }
            val a2 = project(Vec3(-extent, groundY, c))
            val b2 = project(Vec3(extent, groundY, c))
            if (a2 != null && b2 != null) {
                out.add(
                    DrawCommand.Line(
                        a2,
                        b2,
                        Paint(Rgba(1.0, 1.0, 1.0, 0.13), 1.0, false),
                    ),
                )
            }
        }
        for (obj in objects) {
            val shadowCenter =
                project(Vec3(obj.position.x, groundY + 0.01, obj.position.z))
                    ?: continue
            val heightAbove = max(0.0, obj.position.y - groundY)
            val radius =
                obj.scale * 0.85 * focal /
                    max(1.0, camera.eye.distanceTo(obj.position)) *
                    (1.0 + heightAbove * 0.12)
            val alpha = clamp01(0.34 - heightAbove * 0.05)
            out.add(
                DrawCommand.Ellipse(
                    shadowCenter,
                    radius,
                    radius * 0.30,
                    0.0,
                    Paint(Rgba.BLACK.scaleAlpha(alpha)),
                ),
            )
        }
        return out
    }
}

/** Turntable scene preset: object spins, camera orbits slowly, ground grid. */
fun turntableFrame(
    mesh: Mesh,
    viewport: Rect2,
    t: Double,
    color: Rgba = Rgba.fromHex("#4CC9F0"),
    spinSpeed: Double = 0.9,
    wireframe: Boolean = false,
): MotionFrame {
    val renderer = SoftwareRenderer(viewport)
    val camera = Camera3D.orbit(t, radius = 5.4, yawSpeed = 0.16)
    val obj =
        SceneObject(
            mesh = mesh,
            position = Vec3(0.0, sin(t * 1.4) * 0.08, 0.0),
            rotation = Vec3(0.12 * sin(t * 0.7), t * spinSpeed, 0.0),
            scale = 1.15,
            color = color,
            wireframe = wireframe,
        )
    val b = FrameBuilder()
    b.addAll(renderer.groundCommands(listOf(obj), camera))
    b.addAll(renderer.renderAt(t, listOf(obj), camera).commands)
    return b.build(t, "turntable")
}

/** Exploded view: mesh parts separate along their centroid directions. */
fun explodedFrame(
    parts: List<Pair<Mesh, Rgba>>,
    viewport: Rect2,
    t: Double,
    explodePhase: Double,
): MotionFrame {
    val renderer = SoftwareRenderer(viewport)
    val camera = Camera3D.orbit(t, radius = 6.2, yawSpeed = 0.30)
    val amount = Easing.IN_OUT_CUBIC.apply(clamp01(explodePhase)) * 1.15
    val objects =
        parts.map { (mesh, color) ->
            val dir = mesh.center().normalized()
            SceneObject(
                mesh = mesh,
                position = dir * amount,
                rotation = Vec3(0.0, t * 0.35, 0.0),
                color = color,
            )
        }
    val b = FrameBuilder()
    b.addAll(renderer.groundCommands(objects, camera, groundY = -1.7))
    b.addAll(renderer.renderAt(t, objects, camera).commands)
    return b.build(t, "exploded")
}

/** Low-poly terrain from seeded value noise, colored by height. */
fun terrainMesh(
    size: Double = 7.0,
    segments: Int = 26,
    seed: Long = 61L,
    heightScale: Double = 1.15,
): Mesh {
    val noise = Noise2D(seed)
    val vertices = ArrayList<Vec3>()
    for (iz in 0..segments) {
        for (ix in 0..segments) {
            val x = -size / 2.0 + size * ix / segments
            val z = -size / 2.0 + size * iz / segments
            val falloff =
                1.0 -
                    clamp01(
                        (x * x + z * z) / (size * size * 0.30),
                    )
            val h =
                (noise.fbm(x * 0.55 + 9.0, z * 0.55 + 3.0, 4) * 0.5 + 0.5) *
                    heightScale * falloff
            vertices.add(Vec3(x, h - 0.55, z))
        }
    }
    val ramp =
        ColorRamp(
            listOf(
                0.0 to Rgba.fromHex("#1D3557"),
                0.38 to Rgba.fromHex("#2A9D8F"),
                0.66 to Rgba.fromHex("#E9C46A"),
                0.86 to Rgba.fromHex("#F4A261"),
                1.0 to Rgba.fromHex("#FFFFFF"),
            ),
        )
    val tris = ArrayList<Triangle>()
    val row = segments + 1
    for (iz in 0 until segments) {
        for (ix in 0 until segments) {
            val a = iz * row + ix
            val avgH =
                listOf(a, a + 1, a + row, a + row + 1)
                    .map { vertices[it].y }
                    .average()
            val color = ramp.colorAt(clamp01((avgH + 0.55) / (heightScale + 0.2)))
            tris.add(Triangle(a, a + row, a + 1, color))
            tris.add(Triangle(a + 1, a + row, a + row + 1, color))
        }
    }
    return Mesh(vertices, tris, "terrain")
}

fun terrainFrame(
    viewport: Rect2,
    t: Double,
    seed: Long = 61L,
): MotionFrame {
    val renderer = SoftwareRenderer(viewport)
    val camera =
        Camera3D.orbit(
            t,
            radius = 7.6,
            yawSpeed = 0.20,
            pitchBase = 0.52,
            pitchAmp = 0.10,
        )
    val terrain = SceneObject(mesh = terrainMesh(seed = seed), color = Rgba.WHITE)
    // Sun sphere + orbiting moon for scale.
    val sun =
        SceneObject(
            mesh = MeshFactory.sphere(0.34, 18, 12),
            position = Vec3(-2.7, 1.9, -2.2),
            color = Rgba.fromHex("#FFC300"),
        )
    val moonAngle = t * 0.5
    val moon =
        SceneObject(
            mesh = MeshFactory.sphere(0.20, 16, 10),
            position = Vec3(cos(moonAngle) * 2.9, 1.5 + sin(t * 0.8) * 0.3, sin(moonAngle) * 2.9),
            color = Rgba.fromHex("#E6EDF3"),
        )
    return renderer.renderAt(t, listOf(terrain, sun, moon), camera)
}

/** Morph between two meshes with equal vertex counts (vertex lerp). */
fun morphMeshes(
    a: Mesh,
    b: Mesh,
    progress: Double,
): Mesh {
    require(a.vertices.size == b.vertices.size) { "morph needs equal vertex counts" }
    val eased = Easing.IN_OUT_CUBIC.apply(clamp01(progress))
    return a.copy(
        vertices =
            a.vertices.indices.map { i ->
                a.vertices[i].lerpTo(b.vertices[i], eased)
            },
    )
}

/** Vertex displacement by noise (organic wobble), pure in t. */
fun displacedMesh(
    mesh: Mesh,
    t: Double,
    amplitude: Double = 0.10,
    seed: Long = 71L,
): Mesh {
    val noise = Noise2D(seed)
    return mesh.copy(
        vertices =
            mesh.vertices.map { v ->
                val n = noise.fbm(v.x * 1.6 + t * 0.7, v.y * 1.6 + v.z, 3)
                val dir = if (v.length() < 1e-9) Vec3.UP else v.normalized()
                v + dir * (n * amplitude)
            },
    )
}
