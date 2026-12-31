package com.rotalex.videostudio.core.engine.script

import com.rotalex.videostudio.core.engine.mcp.Sha256
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Tree-walking evaluator for the script language.
 *
 * Semantics are JS-flavored but stricter where JS is dangerous for
 * determinism: undeclared variables are errors (no implicit globals),
 * `const` reassignment is an error, division by zero yields Infinity/NaN
 * like JS but draw commands reject non-finite coordinates, and equality is
 * strict (no `==` coercion surprises; `"1" == 1` is false). Every statement
 * and expression costs steps against [ScriptLimits.maxSteps].
 */

/** Built-in [ScriptEngine] implementation. Stateless; safe to share. */
public class ScriptInterpreter : ScriptEngine {
    override val engineId: String = "builtin"

    override fun compile(source: String): CompiledScript {
        val program = ScriptParser().parse(source)
        val problems = ScriptStaticCheck.check(program)
        if (problems.isNotEmpty()) {
            throw ScriptException("parse", null, problems.joinToString("; "))
        }
        return BuiltinCompiledScript(
            program = program,
            sourceHash = Sha256.hex(source),
            sourceChars = source.length,
            hasDrawFunction = program.hasDrawFunction(),
        )
    }

    override fun run(
        script: CompiledScript,
        context: ScriptFrameContext,
        limits: ScriptLimits,
    ): ScriptRunResult {
        val builtin =
            script as? BuiltinCompiledScript
                ?: throw ScriptException("runtime", null, "script was compiled by another engine")
        return Evaluator(builtin.program, context, limits).run()
    }

    /** Convenience: compile and run in one call. */
    public fun evaluate(
        source: String,
        context: ScriptFrameContext,
        limits: ScriptLimits = ScriptLimits(),
    ): ScriptRunResult = run(compile(source), context, limits)
}

internal class BuiltinCompiledScript(
    val program: ScriptProgram,
    override val sourceHash: String,
    override val sourceChars: Int,
    override val hasDrawFunction: Boolean,
) : CompiledScript

private class ReturnSignal(
    val value: ScriptValue,
) : RuntimeException()

private object BreakSignal : RuntimeException()

private object ContinueSignal : RuntimeException()

private class Environment(
    private val parent: Environment?,
) {
    private val values = HashMap<String, ScriptValue>()
    private val consts = HashSet<String>()

    fun define(
        name: String,
        value: ScriptValue,
        isConst: Boolean,
        pos: SourcePos,
    ) {
        if (name in values) {
            throw ScriptException("runtime", pos, "'$name' is already declared in this scope")
        }
        values[name] = value
        if (isConst) consts.add(name)
    }

    fun lookup(
        name: String,
        pos: SourcePos,
    ): ScriptValue {
        var env: Environment? = this
        while (env != null) {
            env.values[name]?.let { return it }
            env = env.parent
        }
        throw ScriptException("runtime", pos, "undefined variable '$name'")
    }

    fun assign(
        name: String,
        value: ScriptValue,
        pos: SourcePos,
    ) {
        var env: Environment? = this
        while (env != null) {
            if (name in env.values) {
                if (name in env.consts) {
                    throw ScriptException("runtime", pos, "cannot reassign const '$name'")
                }
                env.values[name] = value
                return
            }
            env = env.parent
        }
        throw ScriptException("runtime", pos, "assignment to undeclared variable '$name'")
    }

    fun child(): Environment = Environment(this)
}

private class UserFunction(
    override val displayName: String,
    val params: List<String>,
    val body: List<Stmt>,
    val closure: Environment,
) : ScriptValue.Callable {
    override val arity: IntRange get() = params.size..params.size
}

private class BuiltinFunction(
    override val displayName: String,
    override val arity: IntRange,
    val impl: (List<ScriptValue>, SourcePos) -> ScriptValue,
) : ScriptValue.Callable

private class Evaluator(
    private val program: ScriptProgram,
    private val context: ScriptFrameContext,
    private val limits: ScriptLimits,
) {
    private val commands = ArrayList<DrawCommand>()
    private val logs = ArrayList<String>()
    private val rng = SeededRng(SeededRng.frameSeed(context.seed, context.frameIndex))
    private var steps = 0L
    private var allocated = 0L
    private var callDepth = 0

    fun run(): ScriptRunResult {
        val globals = Environment(null)
        installGlobals(globals)
        var returnValue: ScriptValue = ScriptValue.Null
        try {
            execBlock(program.statements, globals, newScope = false)
            val draw =
                try {
                    globals.lookup("draw", SourcePos(1, 1))
                } catch (e: ScriptException) {
                    null
                }
            if (draw is ScriptValue.Callable) {
                returnValue = callValue(draw, emptyList(), SourcePos(1, 1))
            }
        } catch (signal: ReturnSignal) {
            returnValue = signal.value
        }
        return ScriptRunResult(commands.toList(), steps, allocated, returnValue, logs.toList())
    }

    private fun step(pos: SourcePos) {
        steps++
        if (steps > limits.maxSteps) {
            throw ScriptException("limit", pos, "step limit ${limits.maxSteps} exceeded")
        }
    }

    private fun alloc(
        pos: SourcePos,
        count: Long = 1,
    ) {
        allocated += count
        if (allocated > limits.maxAllocatedValues) {
            throw ScriptException(
                "limit",
                pos,
                "allocation limit ${limits.maxAllocatedValues} values exceeded",
            )
        }
    }

    private fun emit(
        command: DrawCommand,
        pos: SourcePos,
    ) {
        if (commands.size >= limits.maxDrawCommands) {
            throw ScriptException(
                "limit",
                pos,
                "draw command limit ${limits.maxDrawCommands} exceeded",
            )
        }
        commands.add(command)
    }

    // -- statements -------------------------------------------------------

    private fun execBlock(
        statements: List<Stmt>,
        env: Environment,
        newScope: Boolean,
    ) {
        val scope = if (newScope) env.child() else env
        // Hoist function declarations within the block.
        for (stmt in statements) {
            if (stmt is Stmt.FunctionDecl) {
                scope.define(
                    stmt.name,
                    UserFunction(stmt.name, stmt.params, stmt.body, scope),
                    isConst = false,
                    stmt.pos,
                )
            }
        }
        for (stmt in statements) {
            if (stmt is Stmt.FunctionDecl) continue
            exec(stmt, scope)
        }
    }

    private fun exec(
        stmt: Stmt,
        env: Environment,
    ) {
        step(stmt.pos)
        when (stmt) {
            is Stmt.Block -> execBlock(stmt.statements, env, newScope = true)
            is Stmt.Declare -> {
                val value = stmt.initializer?.let { eval(it, env) } ?: ScriptValue.Null
                env.define(stmt.name, value, stmt.isConst, stmt.pos)
            }
            is Stmt.ExprStmt -> eval(stmt.expr, env)
            is Stmt.If -> {
                if (eval(stmt.condition, env).truthy()) {
                    exec(stmt.thenBranch, env)
                } else {
                    stmt.elseBranch?.let { exec(it, env) }
                }
            }
            is Stmt.For -> execFor(stmt, env)
            is Stmt.While -> {
                while (eval(stmt.condition, env).truthy()) {
                    step(stmt.pos)
                    try {
                        exec(stmt.body, env)
                    } catch (signal: BreakSignal) {
                        break
                    } catch (signal: ContinueSignal) {
                        continue
                    }
                }
            }
            is Stmt.FunctionDecl -> Unit // hoisted by execBlock
            is Stmt.Return -> throw ReturnSignal(
                stmt.value?.let { eval(it, env) } ?: ScriptValue.Null,
            )
            is Stmt.Break -> throw BreakSignal
            is Stmt.Continue -> throw ContinueSignal
            is Stmt.Empty -> Unit
        }
    }

    private fun execFor(
        stmt: Stmt.For,
        env: Environment,
    ) {
        val scope = env.child()
        stmt.init?.let { exec(it, scope) }
        while (true) {
            step(stmt.pos)
            if (stmt.condition != null && !eval(stmt.condition, scope).truthy()) break
            try {
                exec(stmt.body, scope)
            } catch (signal: BreakSignal) {
                break
            } catch (signal: ContinueSignal) {
                // fall through to step expression
            }
            stmt.step?.let { eval(it, scope) }
        }
    }

    // -- expressions ------------------------------------------------------

    private fun eval(
        expr: Expr,
        env: Environment,
    ): ScriptValue {
        step(expr.pos)
        return when (expr) {
            is Expr.NumLit -> ScriptValue.Num(expr.value)
            is Expr.StrLit -> ScriptValue.Str(expr.value)
            is Expr.BoolLit -> ScriptValue.Bool(expr.value)
            is Expr.NullLit -> ScriptValue.Null
            is Expr.Ident -> env.lookup(expr.name, expr.pos)
            is Expr.ArrayLit -> {
                if (expr.items.size > limits.maxArraySize) {
                    throw ScriptException("limit", expr.pos, "array literal exceeds size limit")
                }
                alloc(expr.pos, expr.items.size.toLong() + 1)
                ScriptValue.Arr(expr.items.map { eval(it, env) }.toMutableList())
            }
            is Expr.ObjectLit -> {
                if (expr.entries.size > limits.maxObjectKeys) {
                    throw ScriptException("limit", expr.pos, "object literal exceeds key limit")
                }
                alloc(expr.pos, expr.entries.size.toLong() + 1)
                val fields = LinkedHashMap<String, ScriptValue>()
                for ((key, valueExpr) in expr.entries) fields[key] = eval(valueExpr, env)
                ScriptValue.Obj(fields)
            }
            is Expr.Binary -> evalBinary(expr, env)
            is Expr.Unary -> evalUnary(expr, env)
            is Expr.Conditional ->
                if (eval(expr.condition, env).truthy()) {
                    eval(expr.thenExpr, env)
                } else {
                    eval(expr.elseExpr, env)
                }
            is Expr.Assign -> {
                val value = eval(expr.value, env)
                assignTarget(expr.target, value, env)
                value
            }
            is Expr.CompoundAssign -> {
                val current = eval(expr.target, env)
                val operand = eval(expr.value, env)
                val op =
                    when (expr.op) {
                        CompoundOp.ADD -> BinaryOp.ADD
                        CompoundOp.SUB -> BinaryOp.SUB
                        CompoundOp.MUL -> BinaryOp.MUL
                        CompoundOp.DIV -> BinaryOp.DIV
                        CompoundOp.MOD -> BinaryOp.MOD
                    }
                val result = applyBinary(op, current, operand, expr.pos)
                assignTarget(expr.target, result, env)
                result
            }
            is Expr.IncDec -> {
                val current = requireNumber(eval(expr.target, env), expr.pos, "++/-- operand")
                val updated = ScriptValue.Num(current + expr.delta)
                assignTarget(expr.target, updated, env)
                if (expr.prefix) updated else ScriptValue.Num(current)
            }
            is Expr.Call -> {
                val callee = eval(expr.callee, env)
                val args = expr.args.map { eval(it, env) }
                callValue(callee, args, expr.pos)
            }
            is Expr.Member -> memberGet(eval(expr.target, env), expr.name, expr.pos)
            is Expr.Index -> indexGet(eval(expr.target, env), eval(expr.index, env), expr.pos)
            is Expr.FunctionExpr -> UserFunction("<anonymous>", expr.params, expr.body, env)
        }
    }

    private fun evalBinary(
        expr: Expr.Binary,
        env: Environment,
    ): ScriptValue {
        when (expr.op) {
            BinaryOp.AND -> {
                val left = eval(expr.left, env)
                return if (!left.truthy()) left else eval(expr.right, env)
            }
            BinaryOp.OR -> {
                val left = eval(expr.left, env)
                return if (left.truthy()) left else eval(expr.right, env)
            }
            else -> Unit
        }
        val left = eval(expr.left, env)
        val right = eval(expr.right, env)
        return applyBinary(expr.op, left, right, expr.pos)
    }

    private fun applyBinary(
        op: BinaryOp,
        left: ScriptValue,
        right: ScriptValue,
        pos: SourcePos,
    ): ScriptValue =
        when (op) {
            BinaryOp.ADD -> {
                if (left is ScriptValue.Str || right is ScriptValue.Str) {
                    val text = left.display() + right.display()
                    if (text.length > limits.maxStringChars) {
                        throw ScriptException("limit", pos, "string exceeds ${limits.maxStringChars} chars")
                    }
                    alloc(pos)
                    ScriptValue.Str(text)
                } else {
                    ScriptValue.Num(
                        requireNumber(left, pos, "left operand of +") +
                            requireNumber(right, pos, "right operand of +"),
                    )
                }
            }
            BinaryOp.SUB -> numeric(left, right, pos, "-") { a, b -> a - b }
            BinaryOp.MUL -> numeric(left, right, pos, "*") { a, b -> a * b }
            BinaryOp.DIV -> numeric(left, right, pos, "/") { a, b -> a / b }
            BinaryOp.MOD -> numeric(left, right, pos, "%") { a, b -> a % b }
            BinaryOp.EQ -> ScriptValue.Bool(strictEquals(left, right))
            BinaryOp.NEQ -> ScriptValue.Bool(!strictEquals(left, right))
            BinaryOp.LT -> ScriptValue.Bool(compare(left, right, pos) < 0)
            BinaryOp.LTE -> ScriptValue.Bool(compare(left, right, pos) <= 0)
            BinaryOp.GT -> ScriptValue.Bool(compare(left, right, pos) > 0)
            BinaryOp.GTE -> ScriptValue.Bool(compare(left, right, pos) >= 0)
            BinaryOp.AND, BinaryOp.OR ->
                throw ScriptException("runtime", pos, "internal: logical op reached applyBinary")
        }

    private inline fun numeric(
        left: ScriptValue,
        right: ScriptValue,
        pos: SourcePos,
        symbol: String,
        op: (Double, Double) -> Double,
    ): ScriptValue =
        ScriptValue.Num(
            op(
                requireNumber(left, pos, "left operand of $symbol"),
                requireNumber(right, pos, "right operand of $symbol"),
            ),
        )

    private fun strictEquals(
        left: ScriptValue,
        right: ScriptValue,
    ): Boolean =
        when {
            left is ScriptValue.Null && right is ScriptValue.Null -> true
            left is ScriptValue.Bool && right is ScriptValue.Bool -> left.value == right.value
            left is ScriptValue.Num && right is ScriptValue.Num -> left.value == right.value
            left is ScriptValue.Str && right is ScriptValue.Str -> left.value == right.value
            else -> left === right
        }

    private fun compare(
        left: ScriptValue,
        right: ScriptValue,
        pos: SourcePos,
    ): Int {
        if (left is ScriptValue.Str && right is ScriptValue.Str) {
            return left.value.compareTo(right.value)
        }
        val a = requireNumber(left, pos, "comparison operand")
        val b = requireNumber(right, pos, "comparison operand")
        return a.compareTo(b)
    }

    private fun evalUnary(
        expr: Expr.Unary,
        env: Environment,
    ): ScriptValue =
        when (expr.op) {
            UnaryOp.NEGATE -> ScriptValue.Num(-requireNumber(eval(expr.operand, env), expr.pos, "operand of -"))
            UnaryOp.PLUS -> ScriptValue.Num(requireNumber(eval(expr.operand, env), expr.pos, "operand of +"))
            UnaryOp.NOT -> ScriptValue.Bool(!eval(expr.operand, env).truthy())
        }

    private fun requireNumber(
        value: ScriptValue,
        pos: SourcePos,
        what: String,
    ): Double =
        value.asNumberOrNull()
            ?: throw ScriptException("runtime", pos, "$what must be a number, got ${value.typeName}")

    private fun assignTarget(
        target: Expr,
        value: ScriptValue,
        env: Environment,
    ) {
        when (target) {
            is Expr.Ident -> env.assign(target.name, value, target.pos)
            is Expr.Member -> {
                val obj = eval(target.target, env)
                memberSet(obj, target.name, value, target.pos)
            }
            is Expr.Index -> {
                val container = eval(target.target, env)
                val index = eval(target.index, env)
                indexSet(container, index, value, target.pos)
            }
            else -> throw ScriptException("runtime", target.pos, "invalid assignment target")
        }
    }

    private fun memberGet(
        target: ScriptValue,
        name: String,
        pos: SourcePos,
    ): ScriptValue =
        when (target) {
            is ScriptValue.Obj -> target.fields[name] ?: ScriptValue.Null
            is ScriptValue.Arr ->
                when (name) {
                    "length" -> ScriptValue.Num(target.items.size.toDouble())
                    else -> throw ScriptException("runtime", pos, "array has no member '$name'")
                }
            is ScriptValue.Str ->
                when (name) {
                    "length" -> ScriptValue.Num(target.value.length.toDouble())
                    else -> throw ScriptException("runtime", pos, "string has no member '$name'")
                }
            else -> throw ScriptException(
                "runtime",
                pos,
                "cannot read member '$name' of ${target.typeName}",
            )
        }

    private fun memberSet(
        target: ScriptValue,
        name: String,
        value: ScriptValue,
        pos: SourcePos,
    ) {
        when (target) {
            is ScriptValue.Obj -> {
                if (name !in target.fields && target.fields.size >= limits.maxObjectKeys) {
                    throw ScriptException("limit", pos, "object exceeds ${limits.maxObjectKeys} keys")
                }
                alloc(pos)
                target.fields[name] = value
            }
            else -> throw ScriptException(
                "runtime",
                pos,
                "cannot set member '$name' on ${target.typeName}",
            )
        }
    }

    private fun indexGet(
        target: ScriptValue,
        index: ScriptValue,
        pos: SourcePos,
    ): ScriptValue =
        when (target) {
            is ScriptValue.Arr -> {
                val i = requireIndex(index, pos)
                if (i < 0 || i >= target.items.size) {
                    throw ScriptException(
                        "runtime",
                        pos,
                        "array index $i out of bounds (length ${target.items.size})",
                    )
                }
                target.items[i]
            }
            is ScriptValue.Str -> {
                val i = requireIndex(index, pos)
                if (i < 0 || i >= target.value.length) {
                    throw ScriptException("runtime", pos, "string index $i out of bounds")
                }
                ScriptValue.Str(target.value[i].toString())
            }
            is ScriptValue.Obj -> {
                val key =
                    (index as? ScriptValue.Str)?.value
                        ?: throw ScriptException("runtime", pos, "object index must be a string")
                target.fields[key] ?: ScriptValue.Null
            }
            else -> throw ScriptException(
                "runtime",
                pos,
                "cannot index ${target.typeName}",
            )
        }

    private fun indexSet(
        target: ScriptValue,
        index: ScriptValue,
        value: ScriptValue,
        pos: SourcePos,
    ) {
        when (target) {
            is ScriptValue.Arr -> {
                val i = requireIndex(index, pos)
                when {
                    i < 0 -> throw ScriptException("runtime", pos, "negative array index $i")
                    i < target.items.size -> target.items[i] = value
                    i == target.items.size -> {
                        if (target.items.size >= limits.maxArraySize) {
                            throw ScriptException("limit", pos, "array exceeds ${limits.maxArraySize} items")
                        }
                        alloc(pos)
                        target.items.add(value)
                    }
                    else -> throw ScriptException(
                        "runtime",
                        pos,
                        "array index $i beyond append position ${target.items.size}",
                    )
                }
            }
            is ScriptValue.Obj -> {
                val key =
                    (index as? ScriptValue.Str)?.value
                        ?: throw ScriptException("runtime", pos, "object index must be a string")
                memberSet(target, key, value, pos)
            }
            else -> throw ScriptException("runtime", pos, "cannot index-assign ${target.typeName}")
        }
    }

    private fun requireIndex(
        index: ScriptValue,
        pos: SourcePos,
    ): Int {
        val number = requireNumber(index, pos, "index")
        if (number != floor(number) || abs(number) > Int.MAX_VALUE) {
            throw ScriptException("runtime", pos, "index must be an integer, got ${formatScriptNumber(number)}")
        }
        return number.toInt()
    }

    private fun callValue(
        callee: ScriptValue,
        args: List<ScriptValue>,
        pos: SourcePos,
    ): ScriptValue {
        val callable =
            callee as? ScriptValue.Callable
                ?: throw ScriptException("runtime", pos, "value of type ${callee.typeName} is not callable")
        if (args.size !in callable.arity) {
            throw ScriptException(
                "runtime",
                pos,
                "${callable.displayName} expects ${callable.arity} arguments, got ${args.size}",
            )
        }
        return when (callable) {
            is BuiltinFunction -> callable.impl(args, pos)
            is UserFunction -> {
                if (callDepth >= limits.maxCallDepth) {
                    throw ScriptException(
                        "limit",
                        pos,
                        "call depth limit ${limits.maxCallDepth} exceeded at ${callable.displayName}",
                    )
                }
                callDepth++
                try {
                    val scope = callable.closure.child()
                    callable.params.forEachIndexed { i, name ->
                        scope.define(name, args[i], isConst = false, pos)
                    }
                    try {
                        execBlock(callable.body, scope, newScope = false)
                        ScriptValue.Null
                    } catch (signal: ReturnSignal) {
                        signal.value
                    }
                } finally {
                    callDepth--
                }
            }
            else -> throw ScriptException("runtime", pos, "unknown callable kind")
        }
    }

    // -- host globals -----------------------------------------------------

    private fun numArg(
        args: List<ScriptValue>,
        index: Int,
        pos: SourcePos,
        fn: String,
    ): Double {
        val value = requireNumber(args[index], pos, "argument ${index + 1} of $fn")
        if (!value.isFinite()) {
            throw ScriptException("runtime", pos, "argument ${index + 1} of $fn must be finite")
        }
        return value
    }

    private fun colorArg(
        args: List<ScriptValue>,
        index: Int,
        pos: SourcePos,
        fn: String,
    ): Long {
        val value = args[index]
        return when (value) {
            is ScriptValue.Num -> value.value.toLong() and 0xFFFFFFFFL
            is ScriptValue.Str ->
                ScriptColor.parseHex(value.value)
                    ?: throw ScriptException("runtime", pos, "argument ${index + 1} of $fn is not a color: '${value.value}'")
            else -> throw ScriptException(
                "runtime",
                pos,
                "argument ${index + 1} of $fn must be a color, got ${value.typeName}",
            )
        }
    }

    private fun installGlobals(env: Environment) {
        val origin = SourcePos(1, 1)

        fun define(
            name: String,
            value: ScriptValue,
        ) = env.define(name, value, isConst = true, origin)

        fun builtin(
            name: String,
            arity: IntRange,
            impl: (List<ScriptValue>, SourcePos) -> ScriptValue,
        ) {
            define(name, BuiltinFunction(name, arity, impl))
        }

        fun draw(
            name: String,
            arity: IntRange,
            impl: (List<ScriptValue>, SourcePos) -> DrawCommand,
        ) {
            builtin(name, arity) { args, pos ->
                emit(impl(args, pos), pos)
                ScriptValue.Null
            }
        }

        define("width", ScriptValue.Num(context.width.toDouble()))
        define("height", ScriptValue.Num(context.height.toDouble()))
        define("time", ScriptValue.Num(context.timeSeconds))
        define("frame", ScriptValue.Num(context.frameIndex.toDouble()))
        define("fps", ScriptValue.Num(context.fps))
        define("duration", ScriptValue.Num(context.durationSeconds))
        define("progress", ScriptValue.Num(context.progress))
        val params = LinkedHashMap<String, ScriptValue>()
        params.putAll(context.params)
        define("params", ScriptValue.Obj(params))
        define("PI", ScriptValue.Num(Math.PI))
        define("TAU", ScriptValue.Num(Math.PI * 2))

        draw("clear", 1..1) { a, p -> DrawCommand.Clear(colorArg(a, 0, p, "clear")) }
        draw("rect", 5..6) { a, p ->
            DrawCommand.Rect(
                numArg(a, 0, p, "rect"),
                numArg(a, 1, p, "rect"),
                numArg(a, 2, p, "rect"),
                numArg(a, 3, p, "rect"),
                colorArg(a, 4, p, "rect"),
                if (a.size > 5) numArg(a, 5, p, "rect") else 0.0,
            )
        }
        draw("strokeRect", 6..7) { a, p ->
            DrawCommand.StrokeRect(
                numArg(a, 0, p, "strokeRect"),
                numArg(a, 1, p, "strokeRect"),
                numArg(a, 2, p, "strokeRect"),
                numArg(a, 3, p, "strokeRect"),
                colorArg(a, 4, p, "strokeRect"),
                numArg(a, 5, p, "strokeRect"),
                if (a.size > 6) numArg(a, 6, p, "strokeRect") else 0.0,
            )
        }
        draw("circle", 4..4) { a, p ->
            DrawCommand.Circle(
                numArg(a, 0, p, "circle"),
                numArg(a, 1, p, "circle"),
                numArg(a, 2, p, "circle"),
                colorArg(a, 3, p, "circle"),
            )
        }
        draw("strokeCircle", 5..5) { a, p ->
            DrawCommand.StrokeCircle(
                numArg(a, 0, p, "strokeCircle"),
                numArg(a, 1, p, "strokeCircle"),
                numArg(a, 2, p, "strokeCircle"),
                colorArg(a, 3, p, "strokeCircle"),
                numArg(a, 4, p, "strokeCircle"),
            )
        }
        draw("ellipse", 5..5) { a, p ->
            DrawCommand.Ellipse(
                numArg(a, 0, p, "ellipse"),
                numArg(a, 1, p, "ellipse"),
                numArg(a, 2, p, "ellipse"),
                numArg(a, 3, p, "ellipse"),
                colorArg(a, 4, p, "ellipse"),
            )
        }
        draw("line", 6..6) { a, p ->
            DrawCommand.Line(
                numArg(a, 0, p, "line"),
                numArg(a, 1, p, "line"),
                numArg(a, 2, p, "line"),
                numArg(a, 3, p, "line"),
                colorArg(a, 4, p, "line"),
                numArg(a, 5, p, "line"),
            )
        }
        draw("polygon", 2..2) { a, p ->
            DrawCommand.Polygon(pointList(a[0], p, "polygon"), colorArg(a, 1, p, "polygon"))
        }
        draw("polyline", 3..3) { a, p ->
            DrawCommand.Polyline(
                pointList(a[0], p, "polyline"),
                colorArg(a, 1, p, "polyline"),
                numArg(a, 2, p, "polyline"),
            )
        }
        draw("arc", 7..7) { a, p ->
            DrawCommand.Arc(
                numArg(a, 0, p, "arc"),
                numArg(a, 1, p, "arc"),
                numArg(a, 2, p, "arc"),
                numArg(a, 3, p, "arc"),
                numArg(a, 4, p, "arc"),
                colorArg(a, 5, p, "arc"),
                numArg(a, 6, p, "arc"),
            )
        }
        draw("text", 5..7) { a, p ->
            val text = (a[0] as? ScriptValue.Str)?.value ?: a[0].display()
            if (text.length > 1024) {
                throw ScriptException("limit", p, "text exceeds 1024 chars")
            }
            val align =
                if (a.size > 5) {
                    when ((a[5] as? ScriptValue.Str)?.value) {
                        "left" -> ScriptTextAlign.LEFT
                        "center" -> ScriptTextAlign.CENTER
                        "right" -> ScriptTextAlign.RIGHT
                        else -> throw ScriptException("runtime", p, "text align must be left/center/right")
                    }
                } else {
                    ScriptTextAlign.LEFT
                }
            DrawCommand.Text(
                text,
                numArg(a, 1, p, "text"),
                numArg(a, 2, p, "text"),
                numArg(a, 3, p, "text"),
                colorArg(a, 4, p, "text"),
                align,
                bold = a.size > 6 && a[6].truthy(),
            )
        }
        draw("save", 0..0) { _, _ -> DrawCommand.Save }
        draw("restore", 0..0) { _, _ -> DrawCommand.Restore }
        draw("translate", 2..2) { a, p ->
            DrawCommand.Translate(numArg(a, 0, p, "translate"), numArg(a, 1, p, "translate"))
        }
        draw("rotate", 1..1) { a, p -> DrawCommand.Rotate(numArg(a, 0, p, "rotate")) }
        draw("scale", 1..2) { a, p ->
            val sx = numArg(a, 0, p, "scale")
            DrawCommand.Scale(sx, if (a.size > 1) numArg(a, 1, p, "scale") else sx)
        }
        draw("setAlpha", 1..1) { a, p ->
            DrawCommand.SetAlpha(numArg(a, 0, p, "setAlpha").coerceIn(0.0, 1.0))
        }
        draw("clipRect", 4..4) { a, p ->
            DrawCommand.ClipRect(
                numArg(a, 0, p, "clipRect"),
                numArg(a, 1, p, "clipRect"),
                numArg(a, 2, p, "clipRect"),
                numArg(a, 3, p, "clipRect"),
            )
        }

        builtin("rgb", 3..3) { a, p ->
            ScriptValue.Num(
                ScriptColor
                    .rgb(
                        numArg(a, 0, p, "rgb").toInt(),
                        numArg(a, 1, p, "rgb").toInt(),
                        numArg(a, 2, p, "rgb").toInt(),
                    ).toDouble(),
            )
        }
        builtin("rgba", 4..4) { a, p ->
            ScriptValue.Num(
                ScriptColor
                    .argb(
                        (numArg(a, 3, p, "rgba").coerceIn(0.0, 1.0) * 255).toInt(),
                        numArg(a, 0, p, "rgba").toInt(),
                        numArg(a, 1, p, "rgba").toInt(),
                        numArg(a, 2, p, "rgba").toInt(),
                    ).toDouble(),
            )
        }
        builtin("hexColor", 1..1) { a, p ->
            ScriptValue.Num(colorArg(a, 0, p, "hexColor").toDouble())
        }
        builtin("lerpColor", 3..3) { a, p ->
            ScriptValue.Num(
                ScriptColor
                    .lerp(
                        colorArg(a, 0, p, "lerpColor"),
                        colorArg(a, 1, p, "lerpColor"),
                        numArg(a, 2, p, "lerpColor"),
                    ).toDouble(),
            )
        }

        fun math1(
            name: String,
            fn: (Double) -> Double,
        ) {
            builtin(name, 1..1) { a, p -> ScriptValue.Num(fn(numArg(a, 0, p, name))) }
        }
        math1("sin") { sin(it) }
        math1("cos") { cos(it) }
        math1("tan") { tan(it) }
        math1("asin") { asin(it.coerceIn(-1.0, 1.0)) }
        math1("acos") { acos(it.coerceIn(-1.0, 1.0)) }
        math1("sqrt") { sqrt(it) }
        math1("abs") { abs(it) }
        math1("floor") { floor(it) }
        math1("ceil") { ceil(it) }
        math1("round") { round(it) }
        math1("exp") { exp(it) }
        math1("ln") { ln(it) }
        math1("sign") { sign(it) }
        math1("fract") { it - floor(it) }
        builtin("atan2", 2..2) { a, p ->
            ScriptValue.Num(atan2(numArg(a, 0, p, "atan2"), numArg(a, 1, p, "atan2")))
        }
        builtin("pow", 2..2) { a, p ->
            ScriptValue.Num(numArg(a, 0, p, "pow").pow(numArg(a, 1, p, "pow")))
        }
        builtin("min", 1..16) { a, p ->
            ScriptValue.Num(a.indices.minOf { numArg(a, it, p, "min") })
        }
        builtin("max", 1..16) { a, p ->
            ScriptValue.Num(a.indices.maxOf { numArg(a, it, p, "max") })
        }
        builtin("clamp", 3..3) { a, p ->
            val v = numArg(a, 0, p, "clamp")
            val lo = numArg(a, 1, p, "clamp")
            val hi = numArg(a, 2, p, "clamp")
            if (lo > hi) throw ScriptException("runtime", p, "clamp min exceeds max")
            ScriptValue.Num(v.coerceIn(lo, hi))
        }
        builtin("lerp", 3..3) { a, p ->
            val from = numArg(a, 0, p, "lerp")
            val to = numArg(a, 1, p, "lerp")
            ScriptValue.Num(from + (to - from) * numArg(a, 2, p, "lerp"))
        }
        builtin("mapRange", 5..5) { a, p ->
            val v = numArg(a, 0, p, "mapRange")
            val inMin = numArg(a, 1, p, "mapRange")
            val inMax = numArg(a, 2, p, "mapRange")
            val outMin = numArg(a, 3, p, "mapRange")
            val outMax = numArg(a, 4, p, "mapRange")
            if (inMax == inMin) throw ScriptException("runtime", p, "mapRange input range is empty")
            ScriptValue.Num(outMin + (v - inMin) / (inMax - inMin) * (outMax - outMin))
        }
        builtin("smoothstep", 3..3) { a, p ->
            val edge0 = numArg(a, 0, p, "smoothstep")
            val edge1 = numArg(a, 1, p, "smoothstep")
            val x = numArg(a, 2, p, "smoothstep")
            if (edge0 == edge1) throw ScriptException("runtime", p, "smoothstep edges are equal")
            val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0.0, 1.0)
            ScriptValue.Num(t * t * (3.0 - 2.0 * t))
        }

        builtin("rand", 0..0) { _, _ -> ScriptValue.Num(rng.nextDouble()) }
        builtin("randRange", 2..2) { a, p ->
            val lo = numArg(a, 0, p, "randRange")
            val hi = numArg(a, 1, p, "randRange")
            if (hi <= lo) throw ScriptException("runtime", p, "randRange max must exceed min")
            ScriptValue.Num(rng.nextRange(lo, hi))
        }
        builtin("randInt", 2..2) { a, p ->
            val lo = numArg(a, 0, p, "randInt").toInt()
            val hi = numArg(a, 1, p, "randInt").toInt()
            if (hi < lo) throw ScriptException("runtime", p, "randInt max below min")
            ScriptValue.Num(rng.nextInt(lo, hi).toDouble())
        }
        builtin("noise1", 1..1) { a, p ->
            ScriptValue.Num(ScriptNoise.noise1(context.seed, numArg(a, 0, p, "noise1")))
        }
        builtin("noise2", 2..2) { a, p ->
            ScriptValue.Num(
                ScriptNoise.noise2(
                    context.seed,
                    numArg(a, 0, p, "noise2"),
                    numArg(a, 1, p, "noise2"),
                ),
            )
        }
        builtin("fbm2", 2..3) { a, p ->
            ScriptValue.Num(
                ScriptNoise.fbm2(
                    context.seed,
                    numArg(a, 0, p, "fbm2"),
                    numArg(a, 1, p, "fbm2"),
                    if (a.size > 2) numArg(a, 2, p, "fbm2").toInt() else 4,
                ),
            )
        }

        fun easing(
            name: String,
            fn: (Double) -> Double,
        ) {
            builtin(name, 1..1) { a, p ->
                ScriptValue.Num(fn(numArg(a, 0, p, name).coerceIn(0.0, 1.0)))
            }
        }
        easing("easeIn") { it * it * it }
        easing("easeOut") { 1.0 - (1.0 - it).pow(3) }
        easing("easeInOut") { if (it < 0.5) 4 * it * it * it else 1 - (-2 * it + 2).pow(3) / 2 }
        easing("easeOutBack") {
            val c1 = 1.70158
            val c3 = c1 + 1
            1 + c3 * (it - 1).pow(3) + c1 * (it - 1).pow(2)
        }
        easing("easeOutElastic") {
            when {
                it == 0.0 -> 0.0
                it == 1.0 -> 1.0
                else -> {
                    val c4 = (2 * Math.PI) / 3
                    2.0.pow(-10 * it) * sin((it * 10 - 0.75) * c4) + 1
                }
            }
        }

        builtin("len", 1..1) { a, p ->
            when (val v = a[0]) {
                is ScriptValue.Arr -> ScriptValue.Num(v.items.size.toDouble())
                is ScriptValue.Str -> ScriptValue.Num(v.value.length.toDouble())
                is ScriptValue.Obj -> ScriptValue.Num(v.fields.size.toDouble())
                else -> throw ScriptException("runtime", p, "len expects array/string/object, got ${v.typeName}")
            }
        }
        builtin("push", 2..2) { a, p ->
            val arr =
                a[0] as? ScriptValue.Arr
                    ?: throw ScriptException("runtime", p, "push expects an array, got ${a[0].typeName}")
            if (arr.items.size >= limits.maxArraySize) {
                throw ScriptException("limit", p, "array exceeds ${limits.maxArraySize} items")
            }
            alloc(p)
            arr.items.add(a[1])
            ScriptValue.Num(arr.items.size.toDouble())
        }
        builtin("keys", 1..1) { a, p ->
            val obj =
                a[0] as? ScriptValue.Obj
                    ?: throw ScriptException("runtime", p, "keys expects an object, got ${a[0].typeName}")
            alloc(p, obj.fields.size.toLong() + 1)
            ScriptValue.Arr(
                obj.fields.keys
                    .map { ScriptValue.Str(it) }
                    .toMutableList(),
            )
        }
        builtin("str", 1..1) { a, _ -> ScriptValue.Str(a[0].display()) }
        builtin("num", 1..1) { a, p ->
            ScriptValue.Num(requireNumber(a[0], p, "argument of num"))
        }
        builtin("typeOf", 1..1) { a, _ -> ScriptValue.Str(a[0].typeName) }
        builtin("log", 1..8) { a, p ->
            if (logs.size >= 256) {
                throw ScriptException("limit", p, "log limit 256 messages exceeded")
            }
            logs.add(a.joinToString(" ") { it.display() })
            ScriptValue.Null
        }
    }

    private fun pointList(
        value: ScriptValue,
        pos: SourcePos,
        fn: String,
    ): List<Double> {
        val arr =
            value as? ScriptValue.Arr
                ?: throw ScriptException("runtime", pos, "$fn expects an array of numbers")
        if (arr.items.size % 2 != 0) {
            throw ScriptException("runtime", pos, "$fn points must be flattened x,y pairs (even count)")
        }
        return arr.items.mapIndexed { i, item ->
            val number = requireNumber(item, pos, "$fn point ${i / 2}")
            if (!number.isFinite()) {
                throw ScriptException("runtime", pos, "$fn point coordinates must be finite")
            }
            number
        }
    }
}
