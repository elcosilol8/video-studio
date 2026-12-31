package com.rotalex.videostudio.core.engine.layers

/**
 * Complexity cap (number 56, "anti-After-Effects"): scenes stay preset-sized
 * and renderable by enforcing budgets on layers, depth, effects, particles
 * and backdrop reads, with a weighted score and concrete suggestions.
 */

/** Hard/soft limits for a scene. */
data class ComplexityBudget(
    val maxLayers: Int = 64,
    val maxDepth: Int = 4,
    val maxChildrenPerGroup: Int = 24,
    val maxEffectsPerLayer: Int = 4,
    val maxTotalEffects: Int = 48,
    val maxMasksPerLayer: Int = 2,
    val maxParticlesTotal: Int = 600,
    val maxAdjustmentLayers: Int = 3,
    val maxBlendLayers: Int = 16,
    val maxPrecompDepth: Int = 2,
    val maxTextLayers: Int = 24,
    val scoreLimit: Double = 1000.0,
) {
    companion object {
        /** Default Reel budget (1080x1920 preset scenes). */
        fun reel(): ComplexityBudget = ComplexityBudget()

        /** Tight budget for thumbnails/previews. */
        fun thumbnail(): ComplexityBudget =
            ComplexityBudget(
                maxLayers = 24,
                maxDepth = 3,
                maxTotalEffects = 16,
                maxParticlesTotal = 150,
                scoreLimit = 400.0,
            )

        /** Generous budget for hero/landscape scenes. */
        fun hero(): ComplexityBudget =
            ComplexityBudget(
                maxLayers = 128,
                maxDepth = 6,
                maxTotalEffects = 96,
                maxParticlesTotal = 1500,
                scoreLimit = 2200.0,
            )
    }
}

/** Measured complexity of a scene against a budget. */
data class ComplexityReport(
    val score: Double,
    val grade: String,
    val layerCount: Int,
    val maxDepth: Int,
    val totalEffects: Int,
    val totalParticles: Int,
    val adjustmentLayers: Int,
    val blendLayers: Int,
    val violations: List<String>,
    val warnings: List<String>,
    val suggestions: List<String>,
) {
    /** True when no hard violation exists. */
    fun withinBudget(): Boolean = violations.isEmpty()

    /** One-line summary. */
    fun summary(): String =
        "score=${kotlin.math.round(score)} grade=$grade layers=$layerCount " +
            "effects=$totalEffects particles=$totalParticles " +
            if (withinBudget()) "within budget" else "VIOLATIONS: ${violations.size}"
}

/** Complexity measurement and render-cost estimation. */
object ComplexityAnalyzer {
    /** Per-kind base cost weight. */
    fun kindWeight(kind: LayerKind): Double =
        when (kind) {
            LayerKind.Group, LayerKind.NullObject, LayerKind.Spacer,
            LayerKind.Camera, LayerKind.Guide,
            -> 1.0
            LayerKind.Solid, LayerKind.Divider, LayerKind.ProgressBar, LayerKind.Badge -> 4.0
            LayerKind.Text, LayerKind.Caption, LayerKind.Icon, LayerKind.Shape -> 8.0
            LayerKind.Card, LayerKind.LowerThird, LayerKind.Gradient,
            LayerKind.Pattern, LayerKind.Light,
            -> 14.0
            LayerKind.Image, LayerKind.Chart, LayerKind.AudioVisualizer -> 20.0
            LayerKind.Video, LayerKind.Shader -> 40.0
            LayerKind.Particle -> 24.0
            LayerKind.Precomp -> 30.0
            LayerKind.Adjustment -> 36.0
            LayerKind.MaskLayer -> 10.0
        }

    /** Per-effect cost weight. */
    fun effectWeight(kind: EffectKind): Double =
        when (kind) {
            EffectKind.DropShadow -> 18.0
            EffectKind.Blur, EffectKind.Glow -> 30.0
            EffectKind.Sharpen, EffectKind.Outline, EffectKind.Pixelate -> 16.0
            EffectKind.Noise, EffectKind.Posterize -> 12.0
            EffectKind.Saturation, EffectKind.BrightnessContrast,
            EffectKind.ColorAdjust, EffectKind.HueRotate, EffectKind.Vignette,
            -> 10.0
        }

    /** Analyzes [scene] against [budget]. */
    fun analyze(
        scene: Scene,
        budget: ComplexityBudget = ComplexityBudget.reel(),
    ): ComplexityReport {
        val nodes = SceneGraph.flatten(scene)
        val layers = nodes.map { it.layer }
        val violations = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val suggestions = mutableListOf<String>()

        val layerCount = layers.size
        val depth = SceneGraph.maxDepth(scene)
        val totalEffects = layers.sumOf { it.activeEffects().size }
        val totalParticles =
            layers
                .filter { it.kind == LayerKind.Particle }
                .sumOf { it.propNum("count", 0.0).toInt() }
        val adjustments = layers.count { it.kind == LayerKind.Adjustment }
        val blends =
            layers.count {
                it.blendMode != com.rotalex.videostudio.core.engine.raster.BlendMode.Normal
            }
        val textLayers =
            layers.count {
                it.kind == LayerKind.Text || it.kind == LayerKind.Caption
            }

        var score = 0.0
        for (layer in layers) {
            score += kindWeight(layer.kind)
            score += layer.activeEffects().sumOf { effectWeight(it.kind) }
            score += layer.masks.size * 12.0
            if (layer.matte != null) score += 20.0
            if (layer.kind == LayerKind.Particle) {
                score += layer.propNum("count", 0.0) * 0.05
            }
        }
        score += depth.coerceAtLeast(0) * 6.0

        fun check(
            value: Int,
            limit: Int,
            label: String,
            suggestion: String,
        ) {
            if (value > limit) {
                violations.add("$label: $value exceeds budget $limit")
                suggestions.add(suggestion)
            } else if (value > limit * 0.8) {
                warnings.add("$label: $value is above 80% of budget $limit")
            }
        }
        check(layerCount, budget.maxLayers, "layers", "merge static layers into a precomp or card")
        check(depth + 1, budget.maxDepth + 1, "nesting depth", "flatten groups; depth hides structure")
        check(totalEffects, budget.maxTotalEffects, "total effects", "bake static effects into assets")
        check(totalParticles, budget.maxParticlesTotal, "particles", "reduce particle count or size")
        check(adjustments, budget.maxAdjustmentLayers, "adjustment layers", "combine grades into one adjustment")
        check(blends, budget.maxBlendLayers, "blend layers", "prefer normal blending with alpha")
        check(textLayers, budget.maxTextLayers, "text layers", "combine text into fewer blocks")

        for (layer in layers) {
            if (layer.children.size > budget.maxChildrenPerGroup) {
                violations.add(
                    "group '${layer.name}' has ${layer.children.size} children " +
                        "(budget ${budget.maxChildrenPerGroup})",
                )
                suggestions.add("split '${layer.name}' into sub-groups by role")
            }
            if (layer.activeEffects().size > budget.maxEffectsPerLayer) {
                violations.add(
                    "layer '${layer.name}' has ${layer.activeEffects().size} effects " +
                        "(budget ${budget.maxEffectsPerLayer})",
                )
            }
            if (layer.masks.size > budget.maxMasksPerLayer) {
                violations.add(
                    "layer '${layer.name}' has ${layer.masks.size} masks " +
                        "(budget ${budget.maxMasksPerLayer})",
                )
            }
        }
        val precompDepth = precompDepth(scene.layers, 0)
        if (precompDepth > budget.maxPrecompDepth) {
            violations.add("precomp nesting $precompDepth exceeds budget ${budget.maxPrecompDepth}")
            suggestions.add("flatten nested precomps")
        }
        if (score > budget.scoreLimit) {
            violations.add(
                "complexity score ${kotlin.math.round(score)} exceeds limit ${budget.scoreLimit}",
            )
            suggestions.add("cut the heaviest kinds first (video/shader/adjustment/particles)")
        } else if (score > budget.scoreLimit * 0.8) {
            warnings.add("complexity score ${kotlin.math.round(score)} above 80% of limit")
        }

        val grade =
            when {
                score < budget.scoreLimit * 0.35 -> "A"
                score < budget.scoreLimit * 0.6 -> "B"
                score < budget.scoreLimit * 0.85 -> "C"
                score <= budget.scoreLimit -> "D"
                else -> "F"
            }
        return ComplexityReport(
            score = score,
            grade = grade,
            layerCount = layerCount,
            maxDepth = depth,
            totalEffects = totalEffects,
            totalParticles = totalParticles,
            adjustmentLayers = adjustments,
            blendLayers = blends,
            violations = violations,
            warnings = warnings,
            suggestions = suggestions.distinct(),
        )
    }

    private fun precompDepth(
        layers: List<Layer>,
        current: Int,
    ): Int {
        var best = current
        for (layer in layers) {
            val next = if (layer.kind == LayerKind.Precomp) current + 1 else current
            best = maxOf(best, precompDepth(layer.children, next))
        }
        return best
    }

    /**
     * Relative render cost of one frame (same units as the score, scaled by
     * canvas megapixels). Inactive layers cost nothing.
     */
    fun estimateFrameCost(
        scene: Scene,
        frame: Int,
    ): Double {
        val megapixels = scene.width.toDouble() * scene.height / 1_000_000.0
        var cost = 0.0
        for (node in SceneGraph.flatten(scene)) {
            val layer = node.layer
            if (!layer.isRenderableAt(frame)) continue
            cost += kindWeight(layer.kind)
            cost += layer.activeEffects().sumOf { effectWeight(it.kind) }
        }
        return cost * megapixels
    }

    /** Heaviest layers first, for targeted simplification. */
    fun heaviestLayers(
        scene: Scene,
        limit: Int = 5,
    ): List<Pair<Layer, Double>> =
        SceneGraph
            .flatten(scene)
            .map { node ->
                val layer = node.layer
                layer to kindWeight(layer.kind) +
                    layer.activeEffects().sumOf { effectWeight(it.kind) }
            }.sortedByDescending { it.second }
            .take(limit)
}
