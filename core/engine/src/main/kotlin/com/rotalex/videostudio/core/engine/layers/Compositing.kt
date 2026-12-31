package com.rotalex.videostudio.core.engine.layers

import com.rotalex.videostudio.core.engine.raster.AlphaMask
import com.rotalex.videostudio.core.engine.raster.ArgbColor
import com.rotalex.videostudio.core.engine.raster.BlendMath
import com.rotalex.videostudio.core.engine.raster.BlendMode
import com.rotalex.videostudio.core.engine.raster.BufferEffects
import com.rotalex.videostudio.core.engine.raster.ColorMatrix
import com.rotalex.videostudio.core.engine.raster.DisplayList
import com.rotalex.videostudio.core.engine.raster.DrawOp
import com.rotalex.videostudio.core.engine.raster.Paint
import com.rotalex.videostudio.core.engine.raster.Path
import com.rotalex.videostudio.core.engine.raster.PixelBuffer
import com.rotalex.videostudio.core.engine.raster.Rasterizer
import com.rotalex.videostudio.core.engine.raster.Shadow
import com.rotalex.videostudio.core.engine.raster.SoftwareRasterizer
import com.rotalex.videostudio.core.engine.raster.Vec2
import kotlin.math.roundToInt

/**
 * Full compositing path: renders a scene layer by layer so effects, masks,
 * track mattes, isolation (opacity/blend groups) and adjustment layers get
 * exact semantics. Plain scenes could go through one display list; this is
 * the reference path the display-list path must match.
 */
object LayerCompositor {
    /**
     * Renders [scene] at [frame] to a canvas-sized buffer.
     * Matte source layers are consumed as mattes and not drawn themselves
     * when they sit directly above their consumer (AE convention).
     */
    fun renderScene(
        scene: Scene,
        frame: Int,
        rasterizer: Rasterizer = SoftwareRasterizer(2),
        resolver: ImageResolver = ImageResolver { null },
        options: ComposeOptions = ComposeOptions(),
    ): PixelBuffer {
        val canvas = PixelBuffer.filled(scene.width, scene.height, scene.background)
        val matteSources =
            SceneGraph
                .flatten(scene)
                .mapNotNull { it.layer.matte?.sourceLayerId }
                .toSet()
        for (layer in scene.layers) {
            if (!layer.isRenderableAt(frame)) continue
            if (layer.id in matteSources && isMatteSourcePosition(scene, layer.id)) continue
            renderLayerInto(canvas, scene, layer, frame, rasterizer, resolver, options)
        }
        return canvas
    }

    private fun isMatteSourcePosition(
        scene: Scene,
        id: LayerId,
    ): Boolean {
        val index = scene.layers.indexOfFirst { it.id == id }
        if (index <= 0) return false
        return scene.layers[index - 1].matte?.sourceLayerId == id
    }

    private fun renderLayerInto(
        canvas: PixelBuffer,
        scene: Scene,
        layer: Layer,
        frame: Int,
        rasterizer: Rasterizer,
        resolver: ImageResolver,
        options: ComposeOptions,
    ) {
        if (layer.kind == LayerKind.Adjustment) {
            applyAdjustment(canvas, layer)
            return
        }
        val needsOffscreen =
            layer.activeEffects().any { it.kind != EffectKind.DropShadow } ||
                layer.matte != null ||
                layer.masks.isNotEmpty()
        if (!needsOffscreen) {
            // Fast path: compose subtree (opacity/blend handled by alpha layer).
            val list = SceneComposer.composeSubtree(layer, frame, resolver, options)
            val rendered = rasterizer.rasterize(list, scene.width, scene.height)
            compositeOver(canvas, rendered, BlendMode.Normal, 1.0)
            return
        }
        // Offscreen path: render without opacity/blend (applied at composite),
        // then masks -> matte -> effects -> composite, canonical order.
        val stripped =
            layer.copy(
                opacity = 1.0,
                blendMode = BlendMode.Normal,
                masks = emptyList(),
                matte = null,
                effects = layer.effects.filter { it.kind == EffectKind.DropShadow },
            )
        var buffer =
            rasterizer.rasterize(
                SceneComposer.composeSubtree(stripped, frame, resolver, options),
                scene.width,
                scene.height,
            )
        for (mask in layer.masks) {
            buffer = applyMask(buffer, mask, layer, scene, rasterizer)
        }
        val matte = layer.matte
        if (matte != null) {
            val source = SceneGraph.find(scene, matte.sourceLayerId)
            if (source != null) {
                val matteBuffer =
                    rasterizer.rasterize(
                        SceneComposer.composeSubtree(
                            source.copy(opacity = 1.0, blendMode = BlendMode.Normal),
                            frame,
                            resolver,
                            options,
                        ),
                        scene.width,
                        scene.height,
                    )
                buffer = applyTrackMatte(buffer, matteBuffer, matte.type)
            }
        }
        for (effect in layer.activeEffects()) {
            if (effect.kind == EffectKind.DropShadow) continue
            buffer = applyEffect(buffer, effect)
        }
        compositeOver(canvas, buffer, layer.blendMode, layer.opacity)
    }

    /** Composites [layer] over [backdrop] in place with blend + opacity. */
    fun compositeOver(
        backdrop: PixelBuffer,
        layer: PixelBuffer,
        blendMode: BlendMode,
        opacity: Double,
        offsetX: Int = 0,
        offsetY: Int = 0,
    ) {
        for (y in 0 until layer.height) {
            val ty = y + offsetY
            if (ty !in 0 until backdrop.height) continue
            for (x in 0 until layer.width) {
                val tx = x + offsetX
                if (tx !in 0 until backdrop.width) continue
                val src = ArgbColor(layer.pixels[y * layer.width + x])
                if (src.isTransparent() && blendMode == BlendMode.Normal) continue
                val index = ty * backdrop.width + tx
                backdrop.pixels[index] =
                    BlendMath.compositePacked(
                        blendMode,
                        src,
                        backdrop.pixels[index],
                        opacity,
                    )
            }
        }
    }

    /** Applies one layer effect to a buffer, returning the result. */
    fun applyEffect(
        buffer: PixelBuffer,
        effect: EffectInstance,
    ): PixelBuffer =
        when (effect.kind) {
            EffectKind.Blur ->
                BufferEffects.gaussianBlur(
                    buffer,
                    effect.param("radius", 8.0) / 2.0,
                )
            EffectKind.Sharpen -> BufferEffects.sharpen(buffer, effect.param("amount", 1.0))
            EffectKind.Glow ->
                BufferEffects.glow(
                    buffer,
                    effect.param("radius", 16.0),
                    effect.param("strength", 0.6),
                )
            EffectKind.Outline ->
                BufferEffects.outline(
                    buffer,
                    effect.param("radius", 3.0).roundToInt().coerceAtLeast(1),
                    ArgbColor.BLACK,
                )
            EffectKind.Saturation ->
                BufferEffects.saturation(
                    buffer,
                    effect.param("amount", 1.0),
                )
            EffectKind.BrightnessContrast ->
                BufferEffects.brightnessContrast(
                    buffer,
                    effect.param("brightness", 0.0),
                    effect.param("contrast", 1.0),
                )
            EffectKind.ColorAdjust ->
                BufferEffects.colorMatrix(
                    buffer,
                    ColorMatrix.saturation(effect.param("saturation", 1.0)) *
                        ColorMatrix.brightnessContrast(
                            effect.param("brightness", 0.0),
                            effect.param("contrast", 1.0),
                        ),
                )
            EffectKind.HueRotate ->
                BufferEffects.colorMatrix(
                    buffer,
                    ColorMatrix.hueRotate(effect.param("degrees", 0.0)),
                )
            EffectKind.Vignette ->
                BufferEffects.vignette(
                    buffer,
                    effect.param("strength", 0.5),
                )
            EffectKind.Posterize ->
                BufferEffects.posterize(
                    buffer,
                    effect.param("levels", 6.0).roundToInt().coerceAtLeast(2),
                )
            EffectKind.Pixelate ->
                BufferEffects.pixelate(
                    buffer,
                    effect.param("blockSize", 8.0).roundToInt().coerceAtLeast(1),
                )
            EffectKind.Noise ->
                BufferEffects.noise(
                    buffer,
                    effect.param("amount", 0.15),
                    effect.param("seed", 42.0).toLong(),
                )
            EffectKind.DropShadow -> {
                val shadow =
                    BufferEffects.dropShadow(
                        buffer,
                        Shadow(
                            Vec2(effect.param("offsetX", 0.0), effect.param("offsetY", 6.0)),
                            effect.param("blur", 12.0),
                            ArgbColor.BLACK.withAlphaFactor(effect.param("alpha", 0.35)),
                        ),
                    )
                val spread = (shadow.width - buffer.width) / 2
                val out = PixelBuffer(buffer.width, buffer.height)
                compositeOver(out, shadow, BlendMode.Normal, 1.0, -spread, -spread)
                compositeOver(out, buffer, BlendMode.Normal, 1.0)
                out
            }
        }

    /** Applies adjustment-layer effects to the backdrop in place. */
    fun applyAdjustment(
        canvas: PixelBuffer,
        layer: Layer,
    ) {
        var current = canvas
        for (effect in layer.activeEffects()) {
            current = applyEffect(current, effect)
        }
        if (current !== canvas) {
            System.arraycopy(current.pixels, 0, canvas.pixels, 0, canvas.pixels.size)
        }
    }

    /**
     * Applies a mask to [buffer]. The mask path is in layer-local space;
     * [layer]'s world transform in [scene] maps it to canvas space.
     */
    fun applyMask(
        buffer: PixelBuffer,
        mask: MaskSpec,
        layer: Layer,
        scene: Scene,
        rasterizer: Rasterizer = SoftwareRasterizer(2),
    ): PixelBuffer {
        val world = SceneComposer.worldTransform(scene, layer.id) ?: layer.transform
        val maskList =
            DisplayList(
                listOf(
                    DrawOp.SetTransform(world),
                    DrawOp.FillPath(mask.path, Paint.fill(ArgbColor.WHITE)),
                ),
            )
        val maskBuffer = rasterizer.rasterize(maskList, buffer.width, buffer.height)
        var alphaMask = AlphaMask.fromBuffer(maskBuffer)
        if (mask.feather > 0.0) {
            val blurred = BufferEffects.gaussianBlur(maskBuffer, mask.feather / 2.0)
            alphaMask = AlphaMask.fromBuffer(blurred)
        }
        val invert =
            mask.inverted ||
                mask.mode == MaskMode.Subtract ||
                mask.mode == MaskMode.Difference
        val masked = BufferEffects.applyMask(buffer, alphaMask, invert)
        return if (mask.opacity < 1.0) {
            BufferEffects.blendBuffers(buffer, masked, mask.opacity)
        } else {
            masked
        }
    }

    /** Track matte: [layer] alpha modulated by [matte] alpha/luma. */
    fun applyTrackMatte(
        layer: PixelBuffer,
        matte: PixelBuffer,
        type: MatteType,
    ): PixelBuffer {
        require(layer.width == matte.width && layer.height == matte.height) {
            "matte size mismatch"
        }
        val mask =
            when (type) {
                MatteType.Alpha, MatteType.AlphaInverted -> AlphaMask.fromBuffer(matte)
                MatteType.Luma, MatteType.LumaInverted -> AlphaMask.fromLuminance(matte)
            }
        val invert = type == MatteType.AlphaInverted || type == MatteType.LumaInverted
        return BufferEffects.applyMask(layer, mask, invert)
    }

    /**
     * Isolation group: renders [layers] into transparency, then composites
     * as one unit with [opacity]/[blendMode] (group semantics).
     */
    fun renderIsolationGroup(
        scene: Scene,
        layers: List<Layer>,
        frame: Int,
        opacity: Double,
        blendMode: BlendMode,
        rasterizer: Rasterizer = SoftwareRasterizer(2),
        resolver: ImageResolver = ImageResolver { null },
    ): PixelBuffer {
        val groupScene = scene.copy(background = ArgbColor.TRANSPARENT, layers = layers)
        val isolated = renderScene(groupScene, frame, rasterizer, resolver)
        return isolated.withAlphaFactor(opacity).also {
            // Blend is applied by the caller against its backdrop; the alpha
            // pre-scale here is the isolation contract.
            require(blendMode != BlendMode.Clear) { "clear blend on isolation group" }
        }
    }

    /** Mask from a shape path rendered at canvas size (helper for tests/UI). */
    fun rasterizeMaskPath(
        path: Path,
        width: Int,
        height: Int,
        rasterizer: Rasterizer = SoftwareRasterizer(2),
    ): AlphaMask {
        val list = DisplayList(listOf(DrawOp.FillPath(path, Paint.fill(ArgbColor.WHITE))))
        return AlphaMask.fromBuffer(rasterizer.rasterize(list, width, height))
    }
}
