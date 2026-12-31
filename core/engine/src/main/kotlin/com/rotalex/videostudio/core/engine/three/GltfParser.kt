package com.rotalex.videostudio.core.engine.three

import com.rotalex.videostudio.core.engine.lottie.JsonParser
import com.rotalex.videostudio.core.engine.lottie.JsonValue
import com.rotalex.videostudio.core.engine.lottie.LottieParseException
import com.rotalex.videostudio.core.engine.lottie.asObj
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** glTF parse failure with a JSON-path message. */
public class GltfParseException(
    message: String,
) : IllegalArgumentException(message)

/** Accessor component types (glTF 2.0). */
public enum class GltfComponentType(
    public val code: Int,
    public val byteSize: Int,
) {
    BYTE(5120, 1),
    UNSIGNED_BYTE(5121, 1),
    SHORT(5122, 2),
    UNSIGNED_SHORT(5123, 2),
    UNSIGNED_INT(5125, 4),
    FLOAT(5126, 4),
    ;

    public companion object {
        public fun fromCode(code: Int): GltfComponentType =
            entries.firstOrNull { it.code == code }
                ?: throw GltfParseException("unknown componentType $code")
    }
}

/** Accessor element shapes. */
public enum class GltfAccessorType(
    public val components: Int,
) {
    SCALAR(1),
    VEC2(2),
    VEC3(3),
    VEC4(4),
    MAT2(4),
    MAT3(9),
    MAT4(16),
    ;

    public companion object {
        public fun fromName(name: String): GltfAccessorType =
            entries.firstOrNull { it.name == name }
                ?: throw GltfParseException("unknown accessor type '$name'")
    }
}

/** Decoded accessor: flat double values plus shape metadata. */
public class GltfAccessorData(
    public val type: GltfAccessorType,
    public val componentType: GltfComponentType,
    public val count: Int,
    public val values: DoubleArray,
    public val normalized: Boolean,
) {
    public fun vec2(index: Int): Vec2 = Vec2(values[index * 2], values[index * 2 + 1])

    public fun vec3(index: Int): Vec3 = Vec3(values[index * 3], values[index * 3 + 1], values[index * 3 + 2])

    public fun vec4(index: Int): Vec4 =
        Vec4(
            values[index * 4],
            values[index * 4 + 1],
            values[index * 4 + 2],
            values[index * 4 + 3],
        )

    public fun scalar(index: Int): Double = values[index]

    public fun intValue(index: Int): Int = values[index].toInt()
}

/** One parsed glTF material mapped onto [Material3]. */
public data class GltfMaterial(
    public val name: String,
    public val material: Material3,
    public val baseColorTextureIndex: Int? = null,
    public val metallicRoughnessTextureIndex: Int? = null,
    public val normalTextureIndex: Int? = null,
    public val emissiveTextureIndex: Int? = null,
)

/** Animation channel target paths. */
public enum class GltfAnimationPath { TRANSLATION, ROTATION, SCALE, WEIGHTS }

/** One animation sampler: keyframe times and values with interpolation. */
public class GltfAnimationSampler(
    public val times: DoubleArray,
    public val values: List<DoubleArray>,
    public val interpolation: String,
) {
    init {
        require(times.size == values.size) { "sampler times/values mismatch" }
        require(times.isNotEmpty()) { "sampler needs keyframes" }
    }

    public val duration: Double get() = times.last() - times.first()

    /** Interpolated value at [timeSeconds] (clamped to the keyframe range). */
    public fun valueAt(timeSeconds: Double): DoubleArray {
        if (timeSeconds <= times.first()) return values.first().copyOf()
        if (timeSeconds >= times.last()) return values.last().copyOf()
        var index = 0
        while (index < times.size - 2 && times[index + 1] <= timeSeconds) index++
        val span = times[index + 1] - times[index]
        val t = if (span <= 0.0) 0.0 else (timeSeconds - times[index]) / span
        return when (interpolation) {
            "STEP" -> values[index].copyOf()
            "CUBICSPLINE" -> cubicSpline(index, t, span)
            else -> {
                val a = values[index]
                val b = values[index + 1]
                // Quaternion tracks (4 components) use slerp, not lerp.
                if (a.size == 4) {
                    val qa = Quaternion(a[0], a[1], a[2], a[3])
                    val qb = Quaternion(b[0], b[1], b[2], b[3])
                    val q = qa.slerp(qb, t)
                    doubleArrayOf(q.x, q.y, q.z, q.w)
                } else {
                    DoubleArray(a.size) { i -> a[i] + (b[i] - a[i]) * t }
                }
            }
        }
    }

    private fun cubicSpline(
        index: Int,
        t: Double,
        span: Double,
    ): DoubleArray {
        // CUBICSPLINE stores in-tangent, value, out-tangent per keyframe.
        val stride = values.first().size

        fun entry(
            keyframe: Int,
            slot: Int,
        ): DoubleArray = values.getOrElse(keyframe * 3 + slot) { DoubleArray(stride) }
        val p0 = entry(index, 1)
        val m0 = entry(index, 2)
        val p1 = entry(index + 1, 1)
        val m1 = entry(index + 1, 0)
        val t2 = t * t
        val t3 = t2 * t
        val h00 = 2 * t3 - 3 * t2 + 1
        val h10 = t3 - 2 * t2 + t
        val h01 = -2 * t3 + 3 * t2
        val h11 = t3 - t2
        return DoubleArray(stride) { i ->
            h00 * p0[i] + h10 * span * m0[i] + h01 * p1[i] + h11 * span * m1[i]
        }
    }
}

/** Animation channel binding a sampler to a node property. */
public data class GltfAnimationChannel(
    public val samplerIndex: Int,
    public val nodeIndex: Int,
    public val path: GltfAnimationPath,
)

/** One glTF animation clip. */
public data class GltfAnimation(
    public val name: String,
    public val samplers: List<GltfAnimationSampler>,
    public val channels: List<GltfAnimationChannel>,
) {
    public val duration: Double get() = samplers.maxOfOrNull { it.times.last() } ?: 0.0
}

/** Parsed glTF document ready to instantiate as a scene graph. */
public class GltfDocument(
    public val nodes: List<Node3D>,
    public val roots: List<Node3D>,
    public val materials: List<GltfMaterial>,
    public val animations: List<GltfAnimation>,
    public val warnings: List<String>,
) {
    /** Applies [animation] at [timeSeconds] onto the node transforms. */
    public fun applyAnimation(
        animation: GltfAnimation,
        timeSeconds: Double,
    ) {
        for (channel in animation.channels) {
            val node = nodes.getOrNull(channel.nodeIndex) ?: continue
            val sampler = animation.samplers.getOrNull(channel.samplerIndex) ?: continue
            val value = sampler.valueAt(timeSeconds)
            node.transform =
                when (channel.path) {
                    GltfAnimationPath.TRANSLATION ->
                        node.transform.copy(
                            translation = Vec3(value[0], value[1], value[2]),
                        )
                    GltfAnimationPath.ROTATION ->
                        node.transform.copy(
                            rotation = Quaternion(value[0], value[1], value[2], value[3]).normalized(),
                        )
                    GltfAnimationPath.SCALE ->
                        node.transform.copy(
                            scale = Vec3(value[0], value[1], value[2]),
                        )
                    GltfAnimationPath.WEIGHTS -> node.transform
                }
        }
    }
}

/**
 * glTF 2.0 subset parser: scenes/nodes (TRS or matrix), meshes with
 * POSITION/NORMAL/TEXCOORD_0/COLOR_0 and indices, PBR metallic-roughness
 * materials, embedded base64 buffers, and node animations. Skins, morph
 * targets, cameras and external buffers/images are reported as warnings
 * and skipped — a layered-video engine needs static/animated props, not a
 * full character pipeline (that lives in the rig lane).
 */
public class GltfParser(
    private val externalBufferResolver: ((String) -> ByteArray?)? = null,
) {
    private val warnings = ArrayList<String>()
    private var buffers: List<ByteArray> = emptyList()
    private var bufferViews: List<BufferView> = emptyList()
    private var accessors: List<AccessorDef> = emptyList()

    private data class BufferView(
        val bufferIndex: Int,
        val byteOffset: Int,
        val byteLength: Int,
        val byteStride: Int?,
    )

    private data class AccessorDef(
        val bufferViewIndex: Int?,
        val byteOffset: Int,
        val componentType: GltfComponentType,
        val type: GltfAccessorType,
        val count: Int,
        val normalized: Boolean,
    )

    /** Parses glTF JSON text into a [GltfDocument]. */
    public fun parse(json: String): GltfDocument {
        warnings.clear()
        val root =
            try {
                JsonParser.parse(json).asObj("$")
            } catch (e: LottieParseException) {
                throw GltfParseException(e.message ?: "invalid JSON")
            }
        val version = root.obj("asset")?.string("version")
        if (version == null || !version.startsWith("2")) {
            warnings.add("asset.version '$version' is not 2.x; parsing as 2.0 subset")
        }
        buffers = parseBuffers(root)
        bufferViews = parseBufferViews(root)
        accessors = parseAccessorDefs(root)
        val materials = parseMaterials(root)
        val meshes = parseMeshes(root, materials)
        val nodes = parseNodes(root, meshes)
        linkChildren(root, nodes)
        val roots = parseSceneRoots(root, nodes)
        val animations = parseAnimations(root)
        if (root.has("skins")) warnings.add("skins present: skinning not applied by this subset")
        if (root.has("cameras")) warnings.add("cameras present: ignored, scene camera is authoritative")
        return GltfDocument(nodes, roots, materials, animations, warnings.toList())
    }

    private fun parseBuffers(root: JsonValue.Obj): List<ByteArray> {
        val values = root.array("buffers") ?: return emptyList()
        return values.mapIndexed { i, value ->
            val obj = value.asObj("$.buffers[$i]")
            val uri = obj.string("uri")
            val declaredLength = obj.int("byteLength") ?: 0
            when {
                uri == null -> {
                    warnings.add("$.buffers[$i]: buffer without uri (GLB chunk) not supported")
                    ByteArray(0)
                }
                uri.startsWith("data:") -> decodeDataUri(uri, "$.buffers[$i].uri")
                else -> {
                    val resolved = externalBufferResolver?.invoke(uri)
                    if (resolved == null) {
                        warnings.add("$.buffers[$i]: external buffer '$uri' unresolved")
                        ByteArray(0)
                    } else {
                        resolved
                    }
                }
            }.also { bytes ->
                if (declaredLength > 0 && bytes.size < declaredLength) {
                    warnings.add(
                        "$.buffers[$i]: decoded ${bytes.size} bytes, declared $declaredLength",
                    )
                }
            }
        }
    }

    private fun decodeDataUri(
        uri: String,
        path: String,
    ): ByteArray {
        val comma = uri.indexOf(',')
        if (comma < 0) throw GltfParseException("$path: malformed data URI")
        val metadata = uri.substring(0, comma)
        val payload = uri.substring(comma + 1)
        return if (metadata.contains("base64")) {
            try {
                Base64.getDecoder().decode(payload)
            } catch (e: IllegalArgumentException) {
                throw GltfParseException("$path: invalid base64 payload")
            }
        } else {
            payload.toByteArray(Charsets.UTF_8)
        }
    }

    private fun parseBufferViews(root: JsonValue.Obj): List<BufferView> {
        val values = root.array("bufferViews") ?: return emptyList()
        return values.mapIndexed { i, value ->
            val obj = value.asObj("$.bufferViews[$i]")
            BufferView(
                bufferIndex =
                    obj.int("buffer")
                        ?: throw GltfParseException("$.bufferViews[$i].buffer missing"),
                byteOffset = obj.int("byteOffset") ?: 0,
                byteLength =
                    obj.int("byteLength")
                        ?: throw GltfParseException("$.bufferViews[$i].byteLength missing"),
                byteStride = obj.int("byteStride"),
            )
        }
    }

    private fun parseAccessorDefs(root: JsonValue.Obj): List<AccessorDef> {
        val values = root.array("accessors") ?: return emptyList()
        return values.mapIndexed { i, value ->
            val obj = value.asObj("$.accessors[$i]")
            AccessorDef(
                bufferViewIndex = obj.int("bufferView"),
                byteOffset = obj.int("byteOffset") ?: 0,
                componentType =
                    GltfComponentType.fromCode(
                        obj.int("componentType")
                            ?: throw GltfParseException("$.accessors[$i].componentType missing"),
                    ),
                type =
                    GltfAccessorType.fromName(
                        obj.string("type")
                            ?: throw GltfParseException("$.accessors[$i].type missing"),
                    ),
                count =
                    obj.int("count")
                        ?: throw GltfParseException("$.accessors[$i].count missing"),
                normalized = obj.bool("normalized") ?: false,
            )
        }
    }

    /** Decodes accessor [index] into flat doubles (normalisation applied). */
    public fun readAccessor(index: Int): GltfAccessorData {
        val def =
            accessors.getOrNull(index)
                ?: throw GltfParseException("accessor $index out of range")
        val components = def.type.components
        val values = DoubleArray(def.count * components)
        val viewIndex = def.bufferViewIndex
        if (viewIndex == null) {
            // Sparse/zero accessor: zeros are the spec default.
            return GltfAccessorData(def.type, def.componentType, def.count, values, def.normalized)
        }
        val view =
            bufferViews.getOrNull(viewIndex)
                ?: throw GltfParseException("bufferView $viewIndex out of range")
        val buffer =
            buffers.getOrNull(view.bufferIndex)
                ?: throw GltfParseException("buffer ${view.bufferIndex} out of range")
        val elementSize = def.componentType.byteSize * components
        val stride = view.byteStride ?: elementSize
        val byteBuffer = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
        for (element in 0 until def.count) {
            val base = view.byteOffset + def.byteOffset + element * stride
            for (component in 0 until components) {
                val offset = base + component * def.componentType.byteSize
                if (offset + def.componentType.byteSize > buffer.size) {
                    throw GltfParseException(
                        "accessor $index reads past buffer end at byte $offset",
                    )
                }
                values[element * components + component] =
                    readComponent(byteBuffer, offset, def)
            }
        }
        return GltfAccessorData(def.type, def.componentType, def.count, values, def.normalized)
    }

    private fun readComponent(
        buffer: ByteBuffer,
        offset: Int,
        def: AccessorDef,
    ): Double {
        val raw: Double =
            when (def.componentType) {
                GltfComponentType.BYTE -> buffer.get(offset).toDouble()
                GltfComponentType.UNSIGNED_BYTE -> (buffer.get(offset).toInt() and 0xFF).toDouble()
                GltfComponentType.SHORT -> buffer.getShort(offset).toDouble()
                GltfComponentType.UNSIGNED_SHORT ->
                    (buffer.getShort(offset).toInt() and 0xFFFF).toDouble()
                GltfComponentType.UNSIGNED_INT ->
                    (buffer.getInt(offset).toLong() and 0xFFFFFFFFL).toDouble()
                GltfComponentType.FLOAT -> buffer.getFloat(offset).toDouble()
            }
        if (!def.normalized) return raw
        return when (def.componentType) {
            GltfComponentType.BYTE -> maxOf(raw / 127.0, -1.0)
            GltfComponentType.UNSIGNED_BYTE -> raw / 255.0
            GltfComponentType.SHORT -> maxOf(raw / 32767.0, -1.0)
            GltfComponentType.UNSIGNED_SHORT -> raw / 65535.0
            else -> raw
        }
    }

    private fun parseMaterials(root: JsonValue.Obj): List<GltfMaterial> {
        val values = root.array("materials") ?: return emptyList()
        return values.mapIndexed { i, value ->
            val obj = value.asObj("$.materials[$i]")
            val pbr = obj.obj("pbrMetallicRoughness")
            val baseColor = pbr?.array("baseColorFactor")?.map { (it as JsonValue.Num).asDouble() }
            val emissive = obj.array("emissiveFactor")?.map { (it as JsonValue.Num).asDouble() }
            val alphaMode = obj.string("alphaMode") ?: "OPAQUE"
            val alphaCutoff = obj.double("alphaCutoff") ?: 0.5
            GltfMaterial(
                name = obj.string("name") ?: "material$i",
                material =
                    Material3(
                        albedo =
                            Color3(
                                baseColor?.getOrElse(0) { 1.0 } ?: 1.0,
                                baseColor?.getOrElse(1) { 1.0 } ?: 1.0,
                                baseColor?.getOrElse(2) { 1.0 } ?: 1.0,
                            ),
                        opacity = baseColor?.getOrElse(3) { 1.0 } ?: 1.0,
                        emissive =
                            Color3(
                                emissive?.getOrElse(0) { 0.0 } ?: 0.0,
                                emissive?.getOrElse(1) { 0.0 } ?: 0.0,
                                emissive?.getOrElse(2) { 0.0 } ?: 0.0,
                            ),
                        roughness = pbr?.double("roughnessFactor") ?: 1.0,
                        metalness = pbr?.double("metallicFactor") ?: 1.0,
                        doubleSided = obj.bool("doubleSided") ?: false,
                        alphaCutoff = if (alphaMode == "MASK") alphaCutoff else 0.0,
                    ),
                baseColorTextureIndex = pbr?.obj("baseColorTexture")?.int("index"),
                metallicRoughnessTextureIndex =
                    pbr?.obj("metallicRoughnessTexture")?.int("index"),
                normalTextureIndex = obj.obj("normalTexture")?.int("index"),
                emissiveTextureIndex = obj.obj("emissiveTexture")?.int("index"),
            )
        }
    }

    /** One primitive resolved to a mesh plus its material index. */
    private data class Primitive(
        val mesh: Mesh3,
        val materialIndex: Int?,
    )

    private fun parseMeshes(
        root: JsonValue.Obj,
        materials: List<GltfMaterial>,
    ): List<List<Primitive>> {
        val values = root.array("meshes") ?: return emptyList()
        return values.mapIndexed { meshIndex, value ->
            val obj = value.asObj("$.meshes[$meshIndex]")
            val primitives =
                obj.array("primitives")
                    ?: throw GltfParseException("$.meshes[$meshIndex].primitives missing")
            primitives.mapIndexed { primitiveIndex, primitiveValue ->
                val path = "$.meshes[$meshIndex].primitives[$primitiveIndex]"
                val primitive = primitiveValue.asObj(path)
                val mode = primitive.int("mode") ?: 4
                if (mode != 4) {
                    warnings.add("$path: primitive mode $mode not triangles; skipped")
                    return@mapIndexed Primitive(Mesh3(emptyList(), emptyList()), null)
                }
                val attributes =
                    primitive.obj("attributes")
                        ?: throw GltfParseException("$path.attributes missing")
                val positionIndex =
                    attributes.int("POSITION")
                        ?: throw GltfParseException("$path.attributes.POSITION missing")
                val positions = readAccessor(positionIndex)
                val normals = attributes.int("NORMAL")?.let { readAccessor(it) }
                val uvs = attributes.int("TEXCOORD_0")?.let { readAccessor(it) }
                val colors = attributes.int("COLOR_0")?.let { readAccessor(it) }
                val vertices =
                    (0 until positions.count).map { vertexIndex ->
                        Vertex3(
                            position = positions.vec3(vertexIndex),
                            normal = normals?.vec3(vertexIndex) ?: Vec3.UNIT_Y,
                            uv = uvs?.vec2(vertexIndex) ?: Vec2.ZERO,
                            color =
                                when {
                                    colors == null -> Vec4(1.0, 1.0, 1.0, 1.0)
                                    colors.type == GltfAccessorType.VEC4 -> colors.vec4(vertexIndex)
                                    else -> colors.vec3(vertexIndex).toVec4(1.0)
                                },
                        )
                    }
                val indices =
                    primitive.int("indices")?.let { indexAccessor ->
                        val data = readAccessor(indexAccessor)
                        (0 until data.count).map { data.intValue(it) }
                    } ?: (0 until positions.count).toList()
                var mesh = Mesh3(vertices, indices, obj.string("name") ?: "mesh$meshIndex")
                if (normals == null) mesh = mesh.withComputedNormals()
                Primitive(mesh, primitive.int("material"))
            }
        }
    }

    private fun parseNodes(
        root: JsonValue.Obj,
        meshes: List<List<Primitive>>,
    ): List<Node3D> {
        val values = root.array("nodes") ?: return emptyList()
        return values.mapIndexed { i, value ->
            val obj = value.asObj("$.nodes[$i]")
            val node = Node3D(name = obj.string("name") ?: "node$i")
            val matrixValues = obj.array("matrix")?.map { (it as JsonValue.Num).asDouble() }
            node.transform =
                if (matrixValues != null && matrixValues.size == 16) {
                    val matrix = Mat4.fromColumnMajor(matrixValues.toDoubleArray())
                    val decomposed = matrix.decompose()
                    Transform3D(decomposed.translation, decomposed.rotation, decomposed.scale)
                } else {
                    val translation =
                        obj
                            .array("translation")
                            ?.map { (it as JsonValue.Num).asDouble() }
                    val rotation =
                        obj
                            .array("rotation")
                            ?.map { (it as JsonValue.Num).asDouble() }
                    val scale =
                        obj
                            .array("scale")
                            ?.map { (it as JsonValue.Num).asDouble() }
                    Transform3D(
                        translation =
                            Vec3(
                                translation?.getOrElse(0) { 0.0 } ?: 0.0,
                                translation?.getOrElse(1) { 0.0 } ?: 0.0,
                                translation?.getOrElse(2) { 0.0 } ?: 0.0,
                            ),
                        rotation =
                            Quaternion(
                                rotation?.getOrElse(0) { 0.0 } ?: 0.0,
                                rotation?.getOrElse(1) { 0.0 } ?: 0.0,
                                rotation?.getOrElse(2) { 0.0 } ?: 0.0,
                                rotation?.getOrElse(3) { 1.0 } ?: 1.0,
                            ).normalized(),
                        scale =
                            Vec3(
                                scale?.getOrElse(0) { 1.0 } ?: 1.0,
                                scale?.getOrElse(1) { 1.0 } ?: 1.0,
                                scale?.getOrElse(2) { 1.0 } ?: 1.0,
                            ),
                    )
                }
            val meshIndex = obj.int("mesh")
            if (meshIndex != null) {
                val primitives = meshes.getOrNull(meshIndex)
                if (primitives == null) {
                    warnings.add("$.nodes[$i]: mesh $meshIndex out of range")
                } else if (primitives.size == 1) {
                    node.mesh = primitives[0].mesh
                } else {
                    // Multi-primitive mesh: one child node per primitive so
                    // each keeps its own material.
                    for (primitive in primitives) {
                        val child = Node3D(name = "${node.name}/primitive")
                        child.mesh = primitive.mesh
                        node.addChild(child)
                    }
                }
            }
            node
        }
    }

    private fun linkChildren(
        root: JsonValue.Obj,
        nodes: List<Node3D>,
    ) {
        val values = root.array("nodes") ?: return
        values.forEachIndexed { i, value ->
            val obj = value.asObj("$.nodes[$i]")
            val children = obj.array("children") ?: return@forEachIndexed
            for (childValue in children) {
                val childIndex = (childValue as? JsonValue.Num)?.asIntOrNull()
                val child = childIndex?.let { nodes.getOrNull(it) }
                if (child == null) {
                    warnings.add("$.nodes[$i]: child $childIndex out of range")
                } else if (child !== nodes[i]) {
                    nodes[i].addChild(child)
                }
            }
        }
    }

    private fun parseSceneRoots(
        root: JsonValue.Obj,
        nodes: List<Node3D>,
    ): List<Node3D> {
        val scenes = root.array("scenes")
        val sceneIndex = root.int("scene") ?: 0
        val scene = scenes?.getOrNull(sceneIndex)?.asObj("$.scenes[$sceneIndex]")
        val rootIndices =
            scene?.array("nodes")?.mapNotNull {
                (it as? JsonValue.Num)?.asIntOrNull()
            }
        if (rootIndices.isNullOrEmpty()) {
            return nodes.filter { it.parent == null }
        }
        return rootIndices.mapNotNull { nodes.getOrNull(it) }
    }

    private fun parseAnimations(root: JsonValue.Obj): List<GltfAnimation> {
        val values = root.array("animations") ?: return emptyList()
        return values.mapIndexed { i, value ->
            val obj = value.asObj("$.animations[$i]")
            val samplers =
                (obj.array("samplers") ?: emptyList()).mapIndexed { s, samplerValue ->
                    val samplerObj = samplerValue.asObj("$.animations[$i].samplers[$s]")
                    val input =
                        readAccessor(
                            samplerObj.int("input")
                                ?: throw GltfParseException("$.animations[$i].samplers[$s].input missing"),
                        )
                    val output =
                        readAccessor(
                            samplerObj.int("output")
                                ?: throw GltfParseException("$.animations[$i].samplers[$s].output missing"),
                        )
                    val components = output.type.components
                    val keyValues =
                        (0 until output.count).map { keyframe ->
                            DoubleArray(components) { c -> output.values[keyframe * components + c] }
                        }
                    GltfAnimationSampler(
                        times = DoubleArray(input.count) { input.scalar(it) },
                        values = keyValues,
                        interpolation = samplerObj.string("interpolation") ?: "LINEAR",
                    )
                }
            val channels =
                (obj.array("channels") ?: emptyList()).mapIndexed { c, channelValue ->
                    val channelObj = channelValue.asObj("$.animations[$i].channels[$c]")
                    val target = channelObj.obj("target")
                    val path =
                        when (target?.string("path")) {
                            "translation" -> GltfAnimationPath.TRANSLATION
                            "rotation" -> GltfAnimationPath.ROTATION
                            "scale" -> GltfAnimationPath.SCALE
                            else -> GltfAnimationPath.WEIGHTS
                        }
                    GltfAnimationChannel(
                        samplerIndex = channelObj.int("sampler") ?: 0,
                        nodeIndex = target?.int("node") ?: -1,
                        path = path,
                    )
                }
            GltfAnimation(obj.string("name") ?: "animation$i", samplers, channels)
        }
    }
}
