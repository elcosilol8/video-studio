package com.rotalex.videostudio.core.engine.layers

/** Diagnostic severity. */
enum class Severity { Error, Warning, Info }

/** One validation diagnostic with a stable code and a fix hint. */
data class Diagnostic(
    val code: String,
    val severity: Severity,
    val layerId: LayerId?,
    val message: String,
    val fix: String = "",
)

/** Full scene validation: structure, schema, timing, order, budget. */
object SceneValidator {
    /** Validates [scene]; empty result means clean. */
    fun validate(
        scene: Scene,
        budget: ComplexityBudget? = ComplexityBudget.reel(),
    ): List<Diagnostic> {
        val diagnostics = mutableListOf<Diagnostic>()

        fun error(
            code: String,
            layerId: LayerId?,
            message: String,
            fix: String = "",
        ) {
            diagnostics.add(Diagnostic(code, Severity.Error, layerId, message, fix))
        }

        fun warn(
            code: String,
            layerId: LayerId?,
            message: String,
            fix: String = "",
        ) {
            diagnostics.add(Diagnostic(code, Severity.Warning, layerId, message, fix))
        }

        fun info(
            code: String,
            layerId: LayerId?,
            message: String,
        ) {
            diagnostics.add(Diagnostic(code, Severity.Info, layerId, message))
        }

        if (scene.layers.isEmpty()) {
            warn("scene-empty", null, "scene has no layers", "add at least a background")
        }
        if (scene.width % 2 != 0 || scene.height % 2 != 0) {
            warn(
                "canvas-odd-size",
                null,
                "canvas ${scene.width}x${scene.height} has odd dimensions; encoders prefer even",
                "round canvas size to even numbers",
            )
        }

        val nodes = SceneGraph.flatten(scene)
        val ids = nodes.map { it.layer.id }
        val duplicateIds = ids.groupBy { it }.filter { it.value.size > 1 }.keys
        for (id in duplicateIds) {
            error("duplicate-layer-id", id, "layer id '$id' used more than once", "rename duplicates")
        }
        val idSet = ids.toSet()

        for (node in nodes) {
            val layer = node.layer
            for (problem in LayerTaxonomy.validateProps(layer)) {
                error("prop-schema", layer.id, problem, "fix props to match the ${layer.kind} schema")
            }
            if (layer.timing.startFrame < 0) {
                error("timing-negative-start", layer.id, "'${layer.name}' starts before frame 0")
            }
            if (layer.timing.startFrame >= scene.durationFrames) {
                warn(
                    "timing-never-visible",
                    layer.id,
                    "'${layer.name}' starts at ${layer.timing.startFrame}, scene ends at ${scene.durationFrames}",
                    "move the layer earlier or extend the scene",
                )
            }
            if (layer.timing.endFrame != Int.MAX_VALUE &&
                layer.timing.endFrame > scene.durationFrames
            ) {
                info(
                    "timing-past-end",
                    layer.id,
                    "'${layer.name}' ends past the scene duration (clamped at render)",
                )
            }
            if (!layer.visible) {
                info("layer-hidden", layer.id, "'${layer.name}' is hidden")
            }
            if (layer.opacity == 0.0 && layer.visible) {
                warn("layer-invisible-opacity", layer.id, "'${layer.name}' has opacity 0", "hide it or raise opacity")
            }
            when (layer.kind) {
                LayerKind.Text, LayerKind.Caption, LayerKind.Badge -> {
                    if (layer.propStr("text").isBlank()) {
                        warn("text-empty", layer.id, "'${layer.name}' has empty text")
                    }
                    if (layer.propNum("fontSize", 32.0) < 12.0) {
                        warn(
                            "text-tiny",
                            layer.id,
                            "'${layer.name}' fontSize ${layer.propNum("fontSize", 32.0)} may be unreadable on a phone",
                        )
                    }
                }
                LayerKind.Image, LayerKind.Video, LayerKind.AudioVisualizer -> {
                    if (layer.propStr("sourceId").isBlank()) {
                        error("source-missing", layer.id, "'${layer.name}' has no sourceId")
                    }
                }
                LayerKind.Group, LayerKind.Precomp, LayerKind.NullObject -> {
                    if (layer.children.isEmpty()) {
                        warn("container-empty", layer.id, "'${layer.name}' (${layer.kind}) has no children")
                    }
                }
                LayerKind.Adjustment -> {
                    if (layer.activeEffects().isEmpty()) {
                        warn("adjustment-no-effects", layer.id, "adjustment '${layer.name}' has no enabled effects")
                    }
                }
                LayerKind.Chart -> {
                    if (layer.propNumList("values").isEmpty()) {
                        error("chart-no-data", layer.id, "chart '${layer.name}' has no values")
                    }
                    val labels = layer.propStrList("labels")
                    if (labels.isNotEmpty() && labels.size != layer.propNumList("values").size) {
                        warn("chart-label-mismatch", layer.id, "chart '${layer.name}' labels != values count")
                    }
                }
                LayerKind.Gradient -> {
                    if (layer.propColorList("colors").size < 2) {
                        warn("gradient-single-color", layer.id, "gradient '${layer.name}' needs 2+ colors")
                    }
                }
                LayerKind.Particle -> {
                    if (layer.propNum("count", 0.0) > 600) {
                        warn("particles-many", layer.id, "'${layer.name}' has many particles")
                    }
                }
                else -> Unit
            }
            val matte = layer.matte
            if (matte != null && matte.sourceLayerId !in idSet) {
                error(
                    "matte-source-missing",
                    layer.id,
                    "'${layer.name}' matte source '${matte.sourceLayerId}' does not exist",
                )
            }
            if (matte != null && matte.sourceLayerId == layer.id) {
                error("matte-self", layer.id, "'${layer.name}' is its own matte source")
            }
            for (mask in layer.masks) {
                if (mask.path.isEmpty()) {
                    error("mask-empty-path", layer.id, "'${layer.name}' has an empty mask path")
                }
                if (mask.feather > 100.0) {
                    warn("mask-huge-feather", layer.id, "'${layer.name}' mask feather ${mask.feather} is very large")
                }
            }
            for (effect in layer.effects) {
                validateEffect(effect, layer)?.let { diagnostics.add(it) }
            }
            val bounds = SceneComposer.localBounds(layer)
            if (layer.kind.rendersPixels &&
                bounds.isEmpty() &&
                layer.kind != LayerKind.Adjustment
            ) {
                warn("layer-empty-bounds", layer.id, "'${layer.name}' (${layer.kind}) has empty bounds")
            }
        }

        for (violation in CanonicalOrder.validateSceneOrder(scene)) {
            warn("order-${violation.ruleId}", violation.layerId, violation.message)
        }

        if (budget != null) {
            val report = ComplexityAnalyzer.analyze(scene, budget)
            for (violation in report.violations) {
                error("complexity-budget", null, violation, report.suggestions.firstOrNull() ?: "")
            }
            for (warning in report.warnings) {
                warn("complexity-warning", null, warning)
            }
        }
        return diagnostics
    }

    private fun validateEffect(
        effect: EffectInstance,
        layer: Layer,
    ): Diagnostic? {
        val ranges: Map<String, Pair<Double, Double>> =
            when (effect.kind) {
                EffectKind.Blur, EffectKind.Glow -> mapOf("radius" to (0.0 to 200.0))
                EffectKind.Saturation -> mapOf("amount" to (0.0 to 4.0))
                EffectKind.DropShadow ->
                    mapOf(
                        "blur" to (0.0 to 200.0),
                        "alpha" to (0.0 to 1.0),
                    )
                EffectKind.Posterize -> mapOf("levels" to (2.0 to 64.0))
                EffectKind.Noise -> mapOf("amount" to (0.0 to 1.0))
                EffectKind.Vignette -> mapOf("strength" to (0.0 to 1.0))
                else -> emptyMap()
            }
        for ((param, range) in ranges) {
            val value = effect.params[param] ?: continue
            if (value !in range.first..range.second) {
                return Diagnostic(
                    "effect-param-range",
                    Severity.Warning,
                    layer.id,
                    "effect ${effect.kind} on '${layer.name}': $param=$value outside ${range.first}..${range.second}",
                )
            }
        }
        return null
    }

    /** True when validation has no errors. */
    fun isValid(
        scene: Scene,
        budget: ComplexityBudget? = ComplexityBudget.reel(),
    ): Boolean = validate(scene, budget).none { it.severity == Severity.Error }

    /** Counts by severity. */
    fun summarize(diagnostics: List<Diagnostic>): Map<Severity, Int> = diagnostics.groupingBy { it.severity }.eachCount()

    /** Diagnostics for one layer. */
    fun forLayer(
        diagnostics: List<Diagnostic>,
        id: LayerId,
    ): List<Diagnostic> = diagnostics.filter { it.layerId == id }
}
