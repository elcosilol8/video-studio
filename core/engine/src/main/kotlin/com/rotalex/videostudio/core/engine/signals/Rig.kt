package com.rotalex.videostudio.core.engine.signals

/** One element of a rig: base transform plus optional parent. */
data class RigElement(
    val id: String,
    val base: Transform2D = Transform2D.IDENTITY,
    val parentId: String? = null,
)

/** A named control parameter driving rig expressions, with range. */
data class RigControl(
    val name: String,
    val unit: SignalUnit,
    val defaultValue: Double,
    val minValue: Double,
    val maxValue: Double,
) {
    init {
        require(name.isNotBlank()) { "control name must not be blank" }
        require(maxValue >= minValue) { "control range inverted" }
        require(defaultValue in minValue..maxValue) { "default outside control range" }
    }

    /** Clamps a raw value into the control range. */
    fun clamp(value: Double): Double = value.coerceIn(minValue, maxValue)

    /** Normalised 0..1 position of [value] in the range. */
    fun normalized(value: Double): Double = if (maxValue == minValue) 0.0 else (clamp(value) - minValue) / (maxValue - minValue)
}

/**
 * A character/scene rig: elements in a parent hierarchy, controls,
 * expressions binding element properties to controls/signals, and
 * constraints. Evaluation is a pure function of (time, control values):
 * base transforms -> expressions -> constraints -> world transforms.
 */
class Rig(
    val elements: List<RigElement>,
    val controls: List<RigControl> = emptyList(),
    val expressions: Map<String, Map<String, Expr>> = emptyMap(),
    val constraints: List<RigConstraint> = emptyList(),
) {
    private val elementsById: Map<String, RigElement>
    private val controlsByName: Map<String, RigControl>

    init {
        elementsById = elements.associateBy { it.id }
        require(elementsById.size == elements.size) { "duplicate element ids" }
        controlsByName = controls.associateBy { it.name }
        require(controlsByName.size == controls.size) { "duplicate control names" }
        for (element in elements) {
            if (element.parentId != null) {
                require(element.parentId in elementsById) { "unknown parent: ${element.parentId}" }
                require(element.parentId != element.id) { "element cannot parent itself" }
            }
        }
        detectParentCycles()
        for ((elementId, properties) in expressions) {
            require(elementId in elementsById) { "expressions for unknown element: $elementId" }
            for (property in properties.keys) {
                require(property in PROPERTIES) { "unknown rig property: $property" }
            }
        }
    }

    private fun detectParentCycles() {
        for (element in elements) {
            val seen = mutableSetOf<String>()
            var current: RigElement? = element
            while (current?.parentId != null) {
                val parentId = current.parentId
                require(seen.add(parentId)) { "parent cycle at $parentId" }
                current = elementsById[parentId]
            }
        }
    }

    /** Children of [elementId], in declaration order. */
    fun childrenOf(elementId: String): List<RigElement> = elements.filter { it.parentId == elementId }

    /** Ancestor ids of [elementId], nearest first. */
    fun ancestorsOf(elementId: String): List<String> {
        val result = mutableListOf<String>()
        var current = elementsById[elementId]
        while (current?.parentId != null) {
            result += current.parentId
            current = elementsById[current.parentId]
        }
        return result
    }

    /** Elements in parent-before-child order. */
    fun hierarchyOrder(): List<RigElement> {
        val result = mutableListOf<RigElement>()
        val visited = mutableSetOf<String>()

        fun visit(element: RigElement) {
            if (!visited.add(element.id)) return
            element.parentId?.let { visit(elementsById.getValue(it)) }
            result += element
        }
        for (element in elements) visit(element)
        return result
    }

    /**
     * Evaluates world transforms at [timeSec]. [controlValues] override
     * defaults (clamped to range); [signals] provide extra variables to
     * expressions (e.g. audio level, time). Expression variables resolve
     * controls first, then signals, then element properties as
     * "elementId.property" of already-evaluated local transforms.
     */
    fun evaluate(
        timeSec: Double,
        controlValues: Map<String, Double> = emptyMap(),
        signals: Map<String, Signal> = emptyMap(),
    ): RigSolution {
        val variables = mutableMapOf<String, Quantity>()
        for (control in controls) {
            val raw = controlValues[control.name] ?: control.defaultValue
            variables[control.name] = Quantity(control.clamp(raw), control.unit)
        }
        for ((name, signal) in signals) {
            variables.putIfAbsent(name, signal.sample(timeSec))
        }
        variables.putIfAbsent("time", Quantity(timeSec, SignalUnit.SECONDS))

        val local = mutableMapOf<String, Transform2D>()
        for (element in hierarchyOrder()) {
            var transform = element.base
            val propertyExprs = expressions[element.id].orEmpty()
            // Expose current locals so expressions can reference siblings
            // evaluated earlier in hierarchy order.
            for ((otherId, otherTransform) in local) {
                variables["$otherId.x"] = Quantity(otherTransform.x, SignalUnit.PIXELS)
                variables["$otherId.y"] = Quantity(otherTransform.y, SignalUnit.PIXELS)
                variables["$otherId.rotation"] = Quantity(otherTransform.rotationDeg, SignalUnit.DEGREES)
                variables["$otherId.scaleX"] = Quantity(otherTransform.scaleX)
                variables["$otherId.scaleY"] = Quantity(otherTransform.scaleY)
                variables["$otherId.opacity"] = Quantity(otherTransform.opacity, SignalUnit.RATIO)
            }
            for ((property, expr) in propertyExprs) {
                val value = expr.evaluate(variables).value
                transform =
                    when (property) {
                        "x" -> transform.copy(x = value)
                        "y" -> transform.copy(y = value)
                        "rotation" -> transform.copy(rotationDeg = value)
                        "scaleX" -> transform.copy(scaleX = value)
                        "scaleY" -> transform.copy(scaleY = value)
                        "opacity" -> transform.copy(opacity = value.coerceIn(0.0, 1.0))
                        else -> transform
                    }
            }
            local[element.id] = transform
        }

        val solved =
            if (constraints.isEmpty()) {
                RigSolution(local.toMap(), iterations = 0, converged = true, maxResidualPx = 0.0, conflicts = emptyList())
            } else {
                ConstraintSolver.solve(local, constraints)
            }

        // Compose world transforms down the hierarchy.
        val world = mutableMapOf<String, Transform2D>()
        for (element in hierarchyOrder()) {
            val localTransform = solved.transforms.getValue(element.id)
            world[element.id] =
                if (element.parentId == null) {
                    localTransform
                } else {
                    localTransform.after(world.getValue(element.parentId))
                }
        }
        return solved.copy(transforms = world)
    }

    /**
     * Validates expression units against control/signal declarations.
     * [signalUnits] declares units of external signals expressions may use.
     */
    fun validateExpressions(signalUnits: Map<String, SignalUnit> = emptyMap()): List<String> {
        val problems = mutableListOf<String>()
        val variableUnits = mutableMapOf<String, SignalUnit>()
        for (control in controls) variableUnits[control.name] = control.unit
        variableUnits.putAll(signalUnits)
        variableUnits.putIfAbsent("time", SignalUnit.SECONDS)
        for (element in elements) {
            variableUnits["${element.id}.x"] = SignalUnit.PIXELS
            variableUnits["${element.id}.y"] = SignalUnit.PIXELS
            variableUnits["${element.id}.rotation"] = SignalUnit.DEGREES
            variableUnits["${element.id}.scaleX"] = SignalUnit.UNITLESS
            variableUnits["${element.id}.scaleY"] = SignalUnit.UNITLESS
            variableUnits["${element.id}.opacity"] = SignalUnit.RATIO
        }
        val expectedUnits =
            mapOf(
                "x" to SignalUnit.PIXELS,
                "y" to SignalUnit.PIXELS,
                "rotation" to SignalUnit.DEGREES,
            )
        for ((elementId, properties) in expressions) {
            for ((property, expr) in properties) {
                val inferred =
                    runCatching { expr.inferUnit(variableUnits) }.getOrElse { error ->
                        problems += "$elementId.$property: ${error.message}"
                        null
                    }
                val expected = expectedUnits[property]
                if (inferred != null && expected != null && inferred != expected && inferred != SignalUnit.UNITLESS) {
                    problems += "$elementId.$property: expected $expected, expression yields $inferred"
                }
            }
        }
        return problems
    }

    companion object {
        /** Properties expressions may drive. */
        val PROPERTIES: Set<String> = setOf("x", "y", "rotation", "scaleX", "scaleY", "opacity")
    }
}
