package com.rotalex.videostudio.core.engine.three

/** Transform of a scene node: translation, rotation, scale (TRS order). */
public data class Transform3D(
    public val translation: Vec3 = Vec3.ZERO,
    public val rotation: Quaternion = Quaternion.IDENTITY,
    public val scale: Vec3 = Vec3.ONE,
) {
    public fun toMatrix(): Mat4 = Mat4.compose(translation, rotation, scale)

    public fun lerp(
        other: Transform3D,
        t: Double,
    ): Transform3D =
        Transform3D(
            translation = translation.lerp(other.translation, t),
            rotation = rotation.slerp(other.rotation, t),
            scale = scale.lerp(other.scale, t),
        )

    public companion object {
        public val IDENTITY: Transform3D = Transform3D()

        public fun at(position: Vec3): Transform3D = Transform3D(translation = position)
    }
}

/**
 * Scene-graph node. A node may carry a mesh+material, a light, or nothing
 * (group/pivot). Children inherit the world matrix. [layer] orders
 * compositing against 2D layers: nodes render into the framebuffer of
 * their layer band, so 2D and 3D content interleave deterministically.
 */
public class Node3D(
    public val name: String = "",
    public var transform: Transform3D = Transform3D.IDENTITY,
    public var mesh: Mesh3? = null,
    public var material: Material3 = Material3.MATTE_WHITE,
    public var texture: Texture2D? = null,
    public var light: Light3? = null,
    public var visible: Boolean = true,
    public var layer: Int = 0,
    public var castShadow: Boolean = false,
    public var receiveShadow: Boolean = true,
) {
    public val children: MutableList<Node3D> = ArrayList()
    public var parent: Node3D? = null
        private set

    public fun addChild(child: Node3D): Node3D {
        child.parent?.children?.remove(child)
        child.parent = this
        children.add(child)
        return child
    }

    public fun removeChild(child: Node3D): Boolean {
        val removed = children.remove(child)
        if (removed) child.parent = null
        return removed
    }

    /** Local-to-world matrix by walking up the parent chain. */
    public fun worldMatrix(): Mat4 {
        val local = transform.toMatrix()
        val parentNode = parent ?: return local
        return parentNode.worldMatrix() * local
    }

    public fun worldPosition(): Vec3 = worldMatrix().translationPart()

    /** Depth-first traversal including this node; invisible subtrees skipped. */
    public fun traverse(visitor: (Node3D, Mat4) -> Unit) {
        traverseInternal(Mat4.IDENTITY, visitor)
    }

    private fun traverseInternal(
        parentMatrix: Mat4,
        visitor: (Node3D, Mat4) -> Unit,
    ) {
        if (!visible) return
        val world = parentMatrix * transform.toMatrix()
        visitor(this, world)
        for (child in children) child.traverseInternal(world, visitor)
    }

    public fun findByName(name: String): Node3D? {
        if (this.name == name) return this
        for (child in children) child.findByName(name)?.let { return it }
        return null
    }

    public fun countNodes(): Int {
        var count = 0
        traverse { _, _ -> count++ }
        return count
    }

    /** World-space bounds of all meshes below this node, or null if none. */
    public fun worldBounds(): Aabb3? {
        var result: Aabb3? = null
        traverse { node, world ->
            val nodeMesh = node.mesh ?: return@traverse
            val bounds = nodeMesh.bounds()
            for (corner in bounds.corners()) {
                val worldCorner = world.transformPoint(corner)
                result = result?.including(worldCorner) ?: Aabb3(worldCorner, worldCorner)
            }
        }
        return result
    }
}

/** Fog settings for a scene render. */
public data class FogSettings(
    public val color: Color3,
    public val density: Double = 0.0,
    public val linearNear: Double = 0.0,
    public val linearFar: Double = 0.0,
) {
    public val enabled: Boolean get() = density > 0.0 || linearFar > linearNear

    public fun factor(distance: Double): Double =
        when {
            density > 0.0 -> fogFactor(distance, density)
            linearFar > linearNear -> linearFogFactor(distance, linearNear, linearFar)
            else -> 0.0
        }
}

/** Render statistics for one frame (diagnostics and regression tests). */
public data class RenderStats(
    public val nodesVisited: Int,
    public val meshesDrawn: Int,
    public val trianglesSubmitted: Int,
    public val trianglesCulled: Int,
    public val lightsUsed: Int,
)

/**
 * Layered 3D scene renderer: walks the graph, collects lights, sorts
 * opaque front-to-back (depth prepass benefit) and transparent
 * back-to-front, then rasterises into a [FrameBuffer] with the software
 * pipeline (clip near plane, project, shade per fragment).
 */
public class SceneRenderer(
    private val rasterOptions: RasterOptions = RasterOptions(),
) {
    private data class DrawItem(
        val node: Node3D,
        val worldMatrix: Mat4,
        val viewDepth: Double,
        val transparent: Boolean,
    )

    /** Renders [root] from [camera] into [target] (cleared first if asked). */
    public fun render(
        root: Node3D,
        camera: Camera3D,
        target: FrameBuffer,
        clearColor: Int = 0,
        clear: Boolean = true,
        fog: FogSettings? = null,
        extraLights: List<Light3> = emptyList(),
    ): RenderStats {
        if (clear) target.clear(clearColor)
        val lights = ArrayList<Light3>(extraLights)
        val items = ArrayList<DrawItem>()
        var nodesVisited = 0
        root.traverse { node, world ->
            nodesVisited++
            node.light?.let { light ->
                lights.add(transformLight(light, world))
            }
            val mesh = node.mesh ?: return@traverse
            if (mesh.isEmpty) return@traverse
            val worldCenter = world.transformPoint(mesh.bounds().center)
            items.add(
                DrawItem(
                    node = node,
                    worldMatrix = world,
                    viewDepth = camera.viewDepth(worldCenter),
                    transparent = node.material.isTransparent,
                ),
            )
        }
        val opaque = items.filter { !it.transparent }.sortedBy { it.viewDepth }
        val transparent = items.filter { it.transparent }.sortedByDescending { it.viewDepth }
        var trianglesSubmitted = 0
        var trianglesCulled = 0
        var meshesDrawn = 0
        for (item in opaque + transparent) {
            val (submitted, culled) = drawMesh(item, camera, target, lights, fog)
            trianglesSubmitted += submitted
            trianglesCulled += culled
            meshesDrawn++
        }
        return RenderStats(
            nodesVisited = nodesVisited,
            meshesDrawn = meshesDrawn,
            trianglesSubmitted = trianglesSubmitted,
            trianglesCulled = trianglesCulled,
            lightsUsed = lights.size,
        )
    }

    private fun transformLight(
        light: Light3,
        world: Mat4,
    ): Light3 =
        when (light) {
            is Light3.Point -> light.copy(position = world.transformPoint(light.position))
            is Light3.Spot ->
                light.copy(
                    position = world.transformPoint(light.position),
                    direction = world.transformDirection(light.direction).normalized(),
                )
            is Light3.Directional ->
                light.copy(
                    direction = world.transformDirection(light.direction).normalized(),
                )
            else -> light
        }

    private fun drawMesh(
        item: DrawItem,
        camera: Camera3D,
        target: FrameBuffer,
        lights: List<Light3>,
        fog: FogSettings?,
    ): Pair<Int, Int> {
        val node = item.node
        val mesh = node.mesh ?: return 0 to 0
        val aspect = target.width.toDouble() / target.height.toDouble()
        val viewMatrix = camera.viewMatrix()
        val projectionMatrix = camera.projectionMatrix(aspect)
        val modelView = viewMatrix * item.worldMatrix
        val normalMatrix = item.worldMatrix.normalMatrix()
        val rasterizer =
            Rasterizer(
                rasterOptions.copy(
                    cullBackFaces = rasterOptions.cullBackFaces && !node.material.doubleSided,
                ),
            )
        var submitted = 0
        var culled = 0
        for (triangleIndex in 0 until mesh.triangleCount) {
            val (va, vb, vc) = mesh.triangle(triangleIndex)
            // To view space for near-plane clipping.
            val viewVertices =
                listOf(va, vb, vc).map { vertex ->
                    Vertex3(
                        position = modelView.transformPoint(vertex.position),
                        normal = (normalMatrix * vertex.normal).normalized(),
                        uv = vertex.uv,
                        color = vertex.color,
                    )
                }
            val clipped = clipPolygonNearPlane(viewVertices, camera.near)
            if (clipped.size < 3) {
                culled++
                continue
            }
            for ((ta, tb, tc) in fanTriangulate(clipped)) {
                val screenA = projectVertex(ta, item.worldMatrix, camera, projectionMatrix, target)
                val screenB = projectVertex(tb, item.worldMatrix, camera, projectionMatrix, target)
                val screenC = projectVertex(tc, item.worldMatrix, camera, projectionMatrix, target)
                if (screenA == null || screenB == null || screenC == null) {
                    culled++
                    continue
                }
                submitted++
                rasterizer.drawTriangle(target, screenA, screenB, screenC) { worldPos, normal, uv, vertexColor ->
                    shadePixel(node, worldPos, normal, uv, vertexColor, camera, lights, fog)
                }
            }
        }
        return submitted to culled
    }

    private fun projectVertex(
        viewVertex: Vertex3,
        worldMatrix: Mat4,
        camera: Camera3D,
        projectionMatrix: Mat4,
        target: FrameBuffer,
    ): ScreenVertex? {
        val clip = projectionMatrix * viewVertex.position.toVec4(1.0)
        if (clip.w <= 1e-12) return null
        val ndc = clip.perspectiveDivide() ?: return null
        if (ndc.z < -1.0 || ndc.z > 1.0) return null
        // World position recovered from view position for lighting.
        val viewInverse = camera.viewMatrix().inverse() ?: Mat4.IDENTITY
        val worldPosition = viewInverse.transformPoint(viewVertex.position)
        return ScreenVertex(
            screenX = (ndc.x * 0.5 + 0.5) * target.width,
            screenY = (0.5 - ndc.y * 0.5) * target.height,
            ndcZ = ndc.z,
            invW = 1.0 / clip.w,
            worldPosition = worldPosition,
            normal = viewVertex.normal,
            uv = viewVertex.uv,
            color = viewVertex.color,
        )
    }

    private fun shadePixel(
        node: Node3D,
        worldPosition: Vec3,
        normal: Vec3,
        uv: Vec2,
        vertexColor: Vec4,
        camera: Camera3D,
        lights: List<Light3>,
        fog: FogSettings?,
    ): Int {
        val material = node.material
        var albedo = material.albedo
        var alpha = material.opacity
        node.texture?.let { texture ->
            val (texelColor, texelAlpha) = texture.sample(uv)
            albedo *= texelColor
            alpha *= texelAlpha
        }
        albedo *= Color3(vertexColor.x, vertexColor.y, vertexColor.z)
        alpha *= vertexColor.w
        if (material.alphaCutoff > 0.0 && alpha < material.alphaCutoff) return 0
        val viewDirection = (camera.position - worldPosition).normalized()
        var shaded =
            shadeFragment(
                material,
                worldPosition,
                normal,
                viewDirection,
                lights,
                albedo,
            )
        if (fog != null && fog.enabled) {
            val distance = camera.position.distanceTo(worldPosition)
            shaded = applyFog(shaded, fog.color, fog.factor(distance))
        }
        return packArgb(shaded.toSrgb(), alpha)
    }
}

/**
 * 2.5D layer stack: ordered bands, each either a pre-rendered 2D image
 * (packed ARGB) or a 3D scene rendered on demand. Compositing is
 * source-over in band order — the bridge between the 2D timeline and the
 * 3D layer type.
 */
public sealed interface LayerBand {
    public val order: Int
    public val opacity: Double

    /** Flat image band. */
    public data class Image(
        override val order: Int,
        override val opacity: Double,
        public val width: Int,
        public val height: Int,
        public val pixels: IntArray,
        public val offsetX: Int = 0,
        public val offsetY: Int = 0,
    ) : LayerBand {
        init {
            require(pixels.size == width * height) { "image pixel count mismatch" }
        }

        override fun equals(other: Any?): Boolean =
            other is Image &&
                order == other.order &&
                width == other.width &&
                height == other.height &&
                pixels.contentEquals(other.pixels)

        override fun hashCode(): Int = 31 * order + pixels.contentHashCode()
    }

    /** 3D scene band rendered with its own camera. */
    public data class Scene(
        override val order: Int,
        override val opacity: Double,
        public val root: Node3D,
        public val camera: Camera3D,
        public val fog: FogSettings? = null,
        public val lights: List<Light3> = emptyList(),
    ) : LayerBand
}

/** Composites [bands] into [target] in ascending order. */
public fun compositeBands(
    bands: List<LayerBand>,
    target: FrameBuffer,
    renderer: SceneRenderer = SceneRenderer(),
) {
    target.clear(0)
    for (band in bands.sortedBy { it.order }) {
        when (band) {
            is LayerBand.Image -> {
                for (y in 0 until band.height) {
                    for (x in 0 until band.width) {
                        val pixel = band.pixels[y * band.width + x]
                        val alpha = ((pixel ushr 24) and 0xFF) / 255.0 * band.opacity
                        if (alpha <= 0.0) continue
                        val (color, _) = unpackArgb(pixel)
                        target.blendPixel(
                            x + band.offsetX,
                            y + band.offsetY,
                            packArgb(color, alpha),
                        )
                    }
                }
            }
            is LayerBand.Scene -> {
                val layerBuffer = FrameBuffer(target.width, target.height)
                renderer.render(
                    band.root,
                    band.camera,
                    layerBuffer,
                    fog = band.fog,
                    extraLights = band.lights,
                )
                for (i in target.pixels.indices) {
                    val pixel = layerBuffer.pixels[i]
                    val alpha = ((pixel ushr 24) and 0xFF) / 255.0 * band.opacity
                    if (alpha <= 0.0) continue
                    val (color, _) = unpackArgb(pixel)
                    target.pixels[i] = sourceOver(target.pixels[i], packArgb(color, alpha))
                }
            }
        }
    }
}
