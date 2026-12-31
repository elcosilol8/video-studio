package com.rotalex.videostudio.core.engine.layers

/**
 * Canonical operation order (number 82). Every layer renders through the
 * same pipeline stages in the same order; scenes stack bottom-to-top.
 * This file is the executable form of that contract: stage table, rule
 * table, validation and canonicalization of operation lists.
 */

/** Pipeline stages in canonical execution order (rank ascending). */
enum class PipelineStage(
    val rank: Int,
    val description: String,
) {
    Timing(0, "trim/stretch decides if the layer exists this frame"),
    Source(1, "resolve source pixels/text/data"),
    Transform(2, "local-to-parent transform"),
    Mask(3, "mask paths clip the layer"),
    Matte(4, "track matte modulates alpha"),
    Effects(5, "layer effects in list order"),
    Opacity(6, "layer opacity"),
    Blend(7, "blend mode against backdrop"),
    Composite(8, "composite into the parent/backdrop"),
    AdjustmentBackdrop(9, "adjustment effects read the composited backdrop"),
    Output(10, "final canvas output"),
}

/** One operation in a layer's render pipeline. */
data class LayerOperation(
    val stage: PipelineStage,
    val layerId: LayerId,
    val description: String,
    val readsBackdrop: Boolean = false,
    val writesAlpha: Boolean = false,
)

/** An ordering rule: [before] must execute before [after]. */
data class OrderRule(
    val id: String,
    val before: PipelineStage,
    val after: PipelineStage,
    val reason: String,
)

/** A violation of the canonical order. */
data class OrderViolation(
    val ruleId: String,
    val message: String,
    val layerId: LayerId? = null,
)

/** Canonical order rules, validation and explanation. */
object CanonicalOrder {
    /** The rule table; every rule is checked by [validateOperations]. */
    val rules: List<OrderRule> =
        listOf(
            OrderRule(
                "timing-before-source",
                PipelineStage.Timing,
                PipelineStage.Source,
                "inactive layers must not resolve sources",
            ),
            OrderRule(
                "source-before-transform",
                PipelineStage.Source,
                PipelineStage.Transform,
                "content exists in local space before placement",
            ),
            OrderRule(
                "transform-before-mask",
                PipelineStage.Transform,
                PipelineStage.Mask,
                "masks are authored in layer space and move with the layer",
            ),
            OrderRule(
                "mask-before-matte",
                PipelineStage.Mask,
                PipelineStage.Matte,
                "own masks clip first, then the track matte modulates",
            ),
            OrderRule(
                "matte-before-effects",
                PipelineStage.Matte,
                PipelineStage.Effects,
                "effects (glow/shadow) follow the matted silhouette",
            ),
            OrderRule(
                "effects-before-opacity",
                PipelineStage.Effects,
                PipelineStage.Opacity,
                "opacity fades the effected result, not the input",
            ),
            OrderRule(
                "opacity-before-blend",
                PipelineStage.Opacity,
                PipelineStage.Blend,
                "blend math uses the faded source alpha",
            ),
            OrderRule(
                "blend-before-composite",
                PipelineStage.Blend,
                PipelineStage.Composite,
                "blending is part of compositing into the backdrop",
            ),
            OrderRule(
                "composite-before-adjustment",
                PipelineStage.Composite,
                PipelineStage.AdjustmentBackdrop,
                "adjustment layers read everything composited below them",
            ),
            OrderRule(
                "adjustment-before-output",
                PipelineStage.AdjustmentBackdrop,
                PipelineStage.Output,
                "output is the final stage",
            ),
            OrderRule(
                "timing-before-composite",
                PipelineStage.Timing,
                PipelineStage.Composite,
                "a layer outside its timing never composites",
            ),
            OrderRule(
                "mask-before-composite",
                PipelineStage.Mask,
                PipelineStage.Composite,
                "clipped-away pixels never reach the backdrop",
            ),
        )

    /** Canonical operations for one layer, in execution order. */
    fun operationsFor(layer: Layer): List<LayerOperation> {
        val ops = mutableListOf<LayerOperation>()
        ops.add(LayerOperation(PipelineStage.Timing, layer.id, "timing ${layer.timing.startFrame}..${layer.timing.endFrame}"))
        ops.add(LayerOperation(PipelineStage.Source, layer.id, "source ${layer.kind}", writesAlpha = layer.kind.rendersPixels))
        ops.add(LayerOperation(PipelineStage.Transform, layer.id, "transform"))
        if (layer.masks.isNotEmpty()) {
            ops.add(LayerOperation(PipelineStage.Mask, layer.id, "${layer.masks.size} mask(s)", writesAlpha = true))
        }
        if (layer.matte != null) {
            ops.add(LayerOperation(PipelineStage.Matte, layer.id, "matte from ${layer.matte.sourceLayerId}", writesAlpha = true))
        }
        for (effect in layer.activeEffects()) {
            if (layer.kind == LayerKind.Adjustment) {
                ops.add(LayerOperation(PipelineStage.AdjustmentBackdrop, layer.id, "adjustment ${effect.kind}", readsBackdrop = true))
            } else {
                ops.add(LayerOperation(PipelineStage.Effects, layer.id, "effect ${effect.kind}"))
            }
        }
        if (layer.opacity < 1.0) {
            ops.add(LayerOperation(PipelineStage.Opacity, layer.id, "opacity ${layer.opacity}", writesAlpha = true))
        }
        if (layer.blendMode != com.rotalex.videostudio.core.engine.raster.BlendMode.Normal) {
            ops.add(LayerOperation(PipelineStage.Blend, layer.id, "blend ${layer.blendMode}", readsBackdrop = true))
        }
        if (layer.kind != LayerKind.Adjustment) {
            ops.add(LayerOperation(PipelineStage.Composite, layer.id, "composite"))
        }
        return ops
    }

    /** Operations for a whole scene: layers bottom-to-top, each canonical. */
    fun operationsForScene(
        scene: Scene,
        frame: Int,
    ): List<LayerOperation> {
        val ops = mutableListOf<LayerOperation>()

        fun walk(layers: List<Layer>) {
            for (layer in layers) {
                if (!layer.isRenderableAt(frame)) continue
                // Children composite inside their parent: parent source first,
                // then children, then parent composite. Approximation: emit
                // parent ops without composite, children, then composite.
                val own = operationsFor(layer)
                if (layer.children.isEmpty()) {
                    ops.addAll(own)
                } else {
                    ops.addAll(own.filter { it.stage != PipelineStage.Composite })
                    walk(layer.children)
                    own.firstOrNull { it.stage == PipelineStage.Composite }?.let { ops.add(it) }
                }
            }
        }
        walk(scene.layers)
        ops.add(LayerOperation(PipelineStage.Output, LayerId(scene.id), "output ${scene.width}x${scene.height}"))
        return ops
    }

    /**
     * Validates an operation list for ONE layer: stages must be
     * non-decreasing in rank, backdrop reads only at Blend/Adjustment, and
     * every [rules] pair present must be in order.
     */
    fun validateOperations(ops: List<LayerOperation>): List<OrderViolation> {
        val violations = mutableListOf<OrderViolation>()
        for (i in 1 until ops.size) {
            if (ops[i].stage.rank < ops[i - 1].stage.rank) {
                violations.add(
                    OrderViolation(
                        "stage-order",
                        "${ops[i].stage} after ${ops[i - 1].stage} violates canonical order",
                        ops[i].layerId,
                    ),
                )
            }
        }
        for (op in ops) {
            if (op.readsBackdrop &&
                op.stage != PipelineStage.Blend &&
                op.stage != PipelineStage.AdjustmentBackdrop
            ) {
                violations.add(
                    OrderViolation(
                        "backdrop-read-stage",
                        "backdrop read at ${op.stage}; only Blend/AdjustmentBackdrop may read it",
                        op.layerId,
                    ),
                )
            }
        }
        for (rule in rules) {
            val beforeIndex = ops.indexOfFirst { it.stage == rule.before }
            val afterIndex = ops.indexOfFirst { it.stage == rule.after }
            if (beforeIndex >= 0 && afterIndex >= 0 && beforeIndex > afterIndex) {
                violations.add(
                    OrderViolation(rule.id, "${rule.before} must precede ${rule.after}: ${rule.reason}"),
                )
            }
        }
        return violations
    }

    /** Stable-sorts operations into canonical stage order. */
    fun canonicalize(ops: List<LayerOperation>): List<LayerOperation> = ops.sortedBy { it.stage.rank }

    /**
     * Scene-level order validation: backgrounds below content, adjustment
     * layers not at the very bottom (nothing to adjust), matte sources
     * directly above their consumer, guides anywhere (never render).
     */
    fun validateSceneOrder(scene: Scene): List<OrderViolation> {
        val violations = mutableListOf<OrderViolation>()
        val top = scene.layers
        top.forEachIndexed { index, layer ->
            if (layer.kind == LayerKind.Adjustment && index == 0) {
                violations.add(
                    OrderViolation(
                        "adjustment-at-bottom",
                        "adjustment layer '${layer.name}' is at the bottom; it adjusts nothing",
                        layer.id,
                    ),
                )
            }
            if (layer.kind.category == LayerCategory.Background &&
                index > 0 &&
                top.take(index).any { it.kind.category == LayerCategory.Content }
            ) {
                violations.add(
                    OrderViolation(
                        "background-above-content",
                        "background '${layer.name}' sits above content layers",
                        layer.id,
                    ),
                )
            }
            val matte = layer.matte
            if (matte != null) {
                val sourceIndex = top.indexOfFirst { it.id == matte.sourceLayerId }
                if (sourceIndex >= 0 && sourceIndex != index + 1) {
                    violations.add(
                        OrderViolation(
                            "matte-source-not-adjacent",
                            "matte source for '${layer.name}' should sit directly above it",
                            layer.id,
                        ),
                    )
                }
            }
        }
        return violations
    }

    /** Human-readable explanation of the canonical order. */
    fun explain(): List<String> {
        val lines = mutableListOf<String>()
        lines.add("Canonical layer pipeline (per layer, bottom-to-top stack):")
        for (stage in PipelineStage.entries) {
            lines.add("${stage.rank}. ${stage.name}: ${stage.description}")
        }
        lines.add("Rules:")
        for (rule in rules) {
            lines.add("- ${rule.id}: ${rule.before} before ${rule.after} (${rule.reason})")
        }
        return lines
    }

    /** True when [ops] is already canonical. */
    fun isCanonical(ops: List<LayerOperation>): Boolean = validateOperations(ops).isEmpty()
}
