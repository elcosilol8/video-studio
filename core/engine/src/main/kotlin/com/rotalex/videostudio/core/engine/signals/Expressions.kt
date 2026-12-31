package com.rotalex.videostudio.core.engine.signals

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Typed expression AST for rig/expression authoring. */
sealed interface Expr {
    /** Inferred unit, given variable units. Throws on mismatch. */
    fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit

    /** Evaluates with variable values. */
    fun evaluate(variables: Map<String, Quantity>): Quantity

    /** Variable names referenced. */
    fun variables(): Set<String>

    /** Canonical infix rendering. */
    fun render(): String
}

/** Numeric literal, optionally unit-bearing. */
data class Literal(
    val value: Double,
    val unit: SignalUnit = SignalUnit.UNITLESS,
) : Expr {
    override fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit = unit

    override fun evaluate(variables: Map<String, Quantity>): Quantity = Quantity(value, unit)

    override fun variables(): Set<String> = emptySet()

    override fun render(): String = if (unit.symbol.isEmpty()) formatNumber(value) else "${formatNumber(value)}${unit.symbol}"
}

/** Reference to a named signal/variable. */
data class Variable(
    val name: String,
) : Expr {
    override fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit =
        variables[name] ?: throw IllegalArgumentException("unknown variable: $name")

    override fun evaluate(variables: Map<String, Quantity>): Quantity =
        variables[name] ?: throw IllegalArgumentException("unknown variable: $name")

    override fun variables(): Set<String> = setOf(name)

    override fun render(): String = name
}

/** Binary operators. */
enum class BinaryOp(
    val symbol: String,
) {
    ADD("+"),
    SUBTRACT("-"),
    MULTIPLY("*"),
    DIVIDE("/"),
    POWER("^"),
    MIN("min"),
    MAX("max"),
}

/** Binary expression. */
data class Binary(
    val op: BinaryOp,
    val left: Expr,
    val right: Expr,
) : Expr {
    override fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit {
        val leftUnit = left.inferUnit(variables)
        val rightUnit = right.inferUnit(variables)
        return when (op) {
            BinaryOp.ADD, BinaryOp.SUBTRACT, BinaryOp.MIN, BinaryOp.MAX ->
                when {
                    leftUnit == rightUnit -> leftUnit
                    leftUnit == SignalUnit.UNITLESS -> rightUnit
                    rightUnit == SignalUnit.UNITLESS -> leftUnit
                    else -> throw IllegalArgumentException(
                        "unit mismatch in ${op.symbol}: $leftUnit vs $rightUnit",
                    )
                }
            BinaryOp.MULTIPLY ->
                when {
                    leftUnit == SignalUnit.UNITLESS -> rightUnit
                    rightUnit == SignalUnit.UNITLESS -> leftUnit
                    else -> throw IllegalArgumentException(
                        "cannot multiply $leftUnit by $rightUnit",
                    )
                }
            BinaryOp.DIVIDE ->
                when {
                    rightUnit == SignalUnit.UNITLESS -> leftUnit
                    leftUnit == rightUnit -> SignalUnit.UNITLESS
                    else -> throw IllegalArgumentException(
                        "cannot divide $leftUnit by $rightUnit",
                    )
                }
            BinaryOp.POWER -> {
                require(rightUnit == SignalUnit.UNITLESS) { "exponent must be unitless" }
                leftUnit
            }
        }
    }

    override fun evaluate(variables: Map<String, Quantity>): Quantity {
        val a = left.evaluate(variables)
        val b = right.evaluate(variables)
        val unit = inferUnit(variables.mapValues { it.value.unit })
        val value =
            when (op) {
                BinaryOp.ADD -> a.value + b.value
                BinaryOp.SUBTRACT -> a.value - b.value
                BinaryOp.MULTIPLY -> a.value * b.value
                BinaryOp.DIVIDE -> a.value / b.value
                BinaryOp.POWER -> a.value.pow(b.value)
                BinaryOp.MIN -> min(a.value, b.value)
                BinaryOp.MAX -> max(a.value, b.value)
            }
        return Quantity(value, unit)
    }

    override fun variables(): Set<String> = left.variables() + right.variables()

    override fun render(): String =
        when (op) {
            BinaryOp.MIN, BinaryOp.MAX -> "${op.symbol}(${left.render()}, ${right.render()})"
            else -> "(${left.render()} ${op.symbol} ${right.render()})"
        }
}

/** Unary functions. */
enum class UnaryFn(
    val symbol: String,
) {
    NEGATE("-"),
    ABS("abs"),
    SIN("sin"),
    COS("cos"),
    SQRT("sqrt"),
    FLOOR("floor"),
    CEIL("ceil"),
    ROUND("round"),
    SIGN("sign"),
}

/** Unary expression. Trig functions take degrees. */
data class Unary(
    val fn: UnaryFn,
    val argument: Expr,
) : Expr {
    override fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit {
        val argUnit = argument.inferUnit(variables)
        return when (fn) {
            UnaryFn.SIN, UnaryFn.COS, UnaryFn.SIGN -> SignalUnit.UNITLESS
            UnaryFn.SQRT -> {
                require(argUnit == SignalUnit.UNITLESS) { "sqrt needs unitless input" }
                SignalUnit.UNITLESS
            }
            else -> argUnit
        }
    }

    override fun evaluate(variables: Map<String, Quantity>): Quantity {
        val arg = argument.evaluate(variables)
        val value =
            when (fn) {
                UnaryFn.NEGATE -> -arg.value
                UnaryFn.ABS -> abs(arg.value)
                UnaryFn.SIN -> sin(Math.toRadians(arg.value))
                UnaryFn.COS -> cos(Math.toRadians(arg.value))
                UnaryFn.SQRT -> sqrt(arg.value)
                UnaryFn.FLOOR -> kotlin.math.floor(arg.value)
                UnaryFn.CEIL -> kotlin.math.ceil(arg.value)
                UnaryFn.ROUND -> kotlin.math.round(arg.value)
                UnaryFn.SIGN ->
                    when {
                        arg.value > 0 -> 1.0
                        arg.value < 0 -> -1.0
                        else -> 0.0
                    }
            }
        return Quantity(value, inferUnit(variables.mapValues { it.value.unit }))
    }

    override fun variables(): Set<String> = argument.variables()

    override fun render(): String = if (fn == UnaryFn.NEGATE) "-${argument.render()}" else "${fn.symbol}(${argument.render()})"
}

/** Conditional expression: condition != 0 selects [thenBranch]. */
data class Conditional(
    val condition: Expr,
    val thenBranch: Expr,
    val elseBranch: Expr,
) : Expr {
    override fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit {
        condition.inferUnit(variables)
        val thenUnit = thenBranch.inferUnit(variables)
        val elseUnit = elseBranch.inferUnit(variables)
        return when {
            thenUnit == elseUnit -> thenUnit
            thenUnit == SignalUnit.UNITLESS -> elseUnit
            elseUnit == SignalUnit.UNITLESS -> thenUnit
            else -> throw IllegalArgumentException("branch unit mismatch: $thenUnit vs $elseUnit")
        }
    }

    override fun evaluate(variables: Map<String, Quantity>): Quantity =
        if (condition.evaluate(variables).value != 0.0) {
            thenBranch.evaluate(variables)
        } else {
            elseBranch.evaluate(variables)
        }

    override fun variables(): Set<String> = condition.variables() + thenBranch.variables() + elseBranch.variables()

    override fun render(): String = "(${condition.render()} ? ${thenBranch.render()} : ${elseBranch.render()})"
}

/** Clamp expression: clamp(value, low, high). */
data class ClampExpr(
    val value: Expr,
    val low: Expr,
    val high: Expr,
) : Expr {
    override fun inferUnit(variables: Map<String, SignalUnit>): SignalUnit {
        val unit = value.inferUnit(variables)
        low.inferUnit(variables)
        high.inferUnit(variables)
        return unit
    }

    override fun evaluate(variables: Map<String, Quantity>): Quantity {
        val v = value.evaluate(variables)
        val lo = low.evaluate(variables).value
        val hi = high.evaluate(variables).value
        return Quantity(v.value.coerceIn(min(lo, hi), max(lo, hi)), v.unit)
    }

    override fun variables(): Set<String> = value.variables() + low.variables() + high.variables()

    override fun render(): String = "clamp(${value.render()}, ${low.render()}, ${high.render()})"
}

internal fun formatNumber(value: Double): String =
    if (value == value.toLong().toDouble() && abs(value) < 1e15) {
        value.toLong().toString()
    } else {
        value.toString()
    }

/**
 * Expression utilities: constant folding, symbolic derivative with respect
 * to a variable, and conversion to a graph node / signal.
 */
object Expressions {
    /** Folds constant subexpressions. Semantics-preserving. */
    fun simplify(expr: Expr): Expr =
        when (expr) {
            is Literal, is Variable -> expr
            is Unary -> {
                val arg = simplify(expr.argument)
                if (arg is Literal) {
                    val result = Unary(expr.fn, arg).evaluate(emptyMap())
                    Literal(result.value, result.unit)
                } else if (expr.fn == UnaryFn.NEGATE && arg is Unary && arg.fn == UnaryFn.NEGATE) {
                    arg.argument
                } else {
                    Unary(expr.fn, arg)
                }
            }
            is Binary -> {
                val left = simplify(expr.left)
                val right = simplify(expr.right)
                when {
                    left is Literal && right is Literal -> {
                        val result = Binary(expr.op, left, right).evaluate(emptyMap())
                        Literal(result.value, result.unit)
                    }
                    expr.op == BinaryOp.ADD && right is Literal && right.value == 0.0 -> left
                    expr.op == BinaryOp.ADD && left is Literal && left.value == 0.0 -> right
                    expr.op == BinaryOp.SUBTRACT && right is Literal && right.value == 0.0 -> left
                    expr.op == BinaryOp.MULTIPLY && right is Literal && right.value == 1.0 -> left
                    expr.op == BinaryOp.MULTIPLY && left is Literal && left.value == 1.0 -> right
                    expr.op == BinaryOp.MULTIPLY &&
                        ((right is Literal && right.value == 0.0) || (left is Literal && left.value == 0.0)) ->
                        Literal(0.0)
                    expr.op == BinaryOp.DIVIDE && right is Literal && right.value == 1.0 -> left
                    expr.op == BinaryOp.POWER && right is Literal && right.value == 1.0 -> left
                    expr.op == BinaryOp.POWER && right is Literal && right.value == 0.0 -> Literal(1.0)
                    else -> Binary(expr.op, left, right)
                }
            }
            is Conditional -> {
                val condition = simplify(expr.condition)
                if (condition is Literal) {
                    if (condition.value != 0.0) simplify(expr.thenBranch) else simplify(expr.elseBranch)
                } else {
                    Conditional(condition, simplify(expr.thenBranch), simplify(expr.elseBranch))
                }
            }
            is ClampExpr -> ClampExpr(simplify(expr.value), simplify(expr.low), simplify(expr.high))
        }

    /**
     * Symbolic derivative d(expr)/d(variable). Supports arithmetic, power
     * with constant exponent, sin/cos (degrees), sqrt, abs (via sign).
     * min/max/conditional/clamp differentiate branch-wise (subgradient).
     */
    fun derivative(
        expr: Expr,
        variable: String,
    ): Expr {
        val zero = Literal(0.0)
        val one = Literal(1.0)

        fun add(
            a: Expr,
            b: Expr,
        ): Expr = simplify(Binary(BinaryOp.ADD, a, b))

        fun mul(
            a: Expr,
            b: Expr,
        ): Expr = simplify(Binary(BinaryOp.MULTIPLY, a, b))

        fun sub(
            a: Expr,
            b: Expr,
        ): Expr = simplify(Binary(BinaryOp.SUBTRACT, a, b))

        fun div(
            a: Expr,
            b: Expr,
        ): Expr = simplify(Binary(BinaryOp.DIVIDE, a, b))
        val degToRad = Literal(Math.PI / 180.0)
        return when (expr) {
            is Literal -> zero
            is Variable -> if (expr.name == variable) one else zero
            is Unary -> {
                val inner = derivative(expr.argument, variable)
                when (expr.fn) {
                    UnaryFn.NEGATE -> simplify(Unary(UnaryFn.NEGATE, inner))
                    UnaryFn.ABS -> mul(Unary(UnaryFn.SIGN, expr.argument), inner)
                    UnaryFn.SIN -> mul(mul(Unary(UnaryFn.COS, expr.argument), degToRad), inner)
                    UnaryFn.COS ->
                        mul(
                            mul(Unary(UnaryFn.NEGATE, Unary(UnaryFn.SIN, expr.argument)), degToRad),
                            inner,
                        )
                    UnaryFn.SQRT -> div(inner, mul(Literal(2.0), Unary(UnaryFn.SQRT, expr.argument)))
                    UnaryFn.FLOOR, UnaryFn.CEIL, UnaryFn.ROUND, UnaryFn.SIGN -> zero
                }
            }
            is Binary -> {
                val dl = derivative(expr.left, variable)
                val dr = derivative(expr.right, variable)
                when (expr.op) {
                    BinaryOp.ADD -> add(dl, dr)
                    BinaryOp.SUBTRACT -> sub(dl, dr)
                    BinaryOp.MULTIPLY -> add(mul(dl, expr.right), mul(expr.left, dr))
                    BinaryOp.DIVIDE ->
                        div(
                            sub(mul(dl, expr.right), mul(expr.left, dr)),
                            Binary(BinaryOp.POWER, expr.right, Literal(2.0)),
                        )
                    BinaryOp.POWER -> {
                        val exponent = simplify(expr.right)
                        if (exponent is Literal) {
                            mul(
                                mul(
                                    Literal(exponent.value),
                                    Binary(BinaryOp.POWER, expr.left, Literal(exponent.value - 1.0)),
                                ),
                                dl,
                            )
                        } else {
                            // General case needs ln; represent numerically via
                            // derivative of exp form is out of scope: signal it.
                            throw IllegalArgumentException("derivative of variable exponent unsupported")
                        }
                    }
                    BinaryOp.MIN ->
                        Conditional(
                            Binary(BinaryOp.SUBTRACT, expr.right, expr.left),
                            dl,
                            dr,
                        ).let { simplify(it) }
                    BinaryOp.MAX ->
                        Conditional(
                            Binary(BinaryOp.SUBTRACT, expr.left, expr.right),
                            dl,
                            dr,
                        ).let { simplify(it) }
                }
            }
            is Conditional ->
                Conditional(
                    expr.condition,
                    derivative(expr.thenBranch, variable),
                    derivative(expr.elseBranch, variable),
                )
            is ClampExpr ->
                Conditional(
                    Binary(BinaryOp.SUBTRACT, expr.value, expr.low),
                    Conditional(
                        Binary(BinaryOp.SUBTRACT, expr.high, expr.value),
                        derivative(expr.value, variable),
                        derivative(expr.high, variable),
                    ),
                    derivative(expr.low, variable),
                )
        }
    }

    /** Turns an expression into a derived graph node reading its variables. */
    fun toNode(
        id: String,
        expr: Expr,
        variableUnits: Map<String, SignalUnit>,
    ): DerivedNode {
        val unit = expr.inferUnit(variableUnits)
        val inputs = expr.variables().sorted()
        return DerivedNode(id, unit, inputs) { _, values -> expr.evaluate(values) }
    }

    /** Evaluates an expression as a signal of time, given input signals. */
    fun toSignal(
        expr: Expr,
        inputs: Map<String, Signal>,
    ): Signal =
        Signal { t ->
            val values = inputs.mapValues { (_, signal) -> signal.sample(t) }
            expr.evaluate(values)
        }

    /** Depth of the expression tree. */
    fun depth(expr: Expr): Int =
        when (expr) {
            is Literal, is Variable -> 0
            is Unary -> 1 + depth(expr.argument)
            is Binary -> 1 + max(depth(expr.left), depth(expr.right))
            is Conditional -> 1 + maxOf(depth(expr.condition), depth(expr.thenBranch), depth(expr.elseBranch))
            is ClampExpr -> 1 + maxOf(depth(expr.value), depth(expr.low), depth(expr.high))
        }

    /** Node count of the expression tree. */
    fun size(expr: Expr): Int =
        when (expr) {
            is Literal, is Variable -> 1
            is Unary -> 1 + size(expr.argument)
            is Binary -> 1 + size(expr.left) + size(expr.right)
            is Conditional -> 1 + size(expr.condition) + size(expr.thenBranch) + size(expr.elseBranch)
            is ClampExpr -> 1 + size(expr.value) + size(expr.low) + size(expr.high)
        }
}
