package com.rotalex.videostudio.core.engine.scene.ir

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Expresiones escalares del IR: AST tipado, parser propio, evaluación pura.
 *
 * Gramática (precedencia de menor a mayor):
 *   expr    := cond
 *   cond    := or ('?' expr ':' expr)?
 *   or      := and ('||' and)*
 *   and     := cmp ('&&' cmp)*
 *   cmp     := add (('<'|'<='|'>'|'>='|'=='|'!=') add)?
 *   add     := mul (('+'|'-') mul)*
 *   mul     := pow (('*'|'/'|'%') pow)*
 *   pow     := unary ('^' pow)?            // asociativo a derecha
 *   unary   := ('-'|'+'|'!') unary | primary
 *   primary := número | ident | ident '(' args ')' | '(' expr ')'
 *
 * Todo es Double; booleanos son 0.0/1.0 (comparaciones y lógicos devuelven
 * 1.0/0.0, el condicional trata != 0 como verdadero). Variables: `frame`,
 * `time` (segundos), `fps`, `duration`, más las que inyecte el contexto.
 * Funciones: sin cos tan asin acos atan atan2 sqrt abs floor ceil round
 * fract sign exp log pow min max clamp lerp smoothstep step mod noise1 hash1.
 *
 * Determinismo: noise1/hash1 son funciones hash enteras, sin RNG global.
 */

class ExprException(
    message: String,
    val position: Int = -1,
) : IllegalArgumentException(if (position >= 0) "$message (en $position)" else message)

/** Entorno de evaluación: variables por nombre + contexto de frame. */
data class ExprEnv(
    val vars: Map<String, Double> = emptyMap(),
    val frame: Frame = Frame.ZERO,
    val fps: Fps = Fps.FPS_30,
    val durationFrames: Int = 0,
) {
    fun withFrame(f: Frame): ExprEnv = copy(frame = f)

    fun withVar(
        name: String,
        value: Double,
    ): ExprEnv = copy(vars = vars + (name to value))

    fun lookup(name: String): Double? =
        when (name) {
            "frame" -> frame.index.toDouble()
            "time" -> fps.frameToSeconds(frame)
            "fps" -> fps.asDouble
            "duration" -> durationFrames.toDouble()
            "pi" -> Math.PI
            "tau" -> 2.0 * Math.PI
            "e" -> Math.E
            else -> vars[name]
        }

    companion object {
        val EMPTY = ExprEnv()

        /** Variables siempre disponibles sin declararlas. */
        val BUILTIN_VARS = setOf("frame", "time", "fps", "duration", "pi", "tau", "e")
    }
}

sealed interface Expr {
    fun eval(env: ExprEnv): Double

    fun canonical(): String

    /** Variables libres (sin contar constantes pi/tau/e). */
    fun freeVars(): Set<String>

    val dependsOnFrameOrTime: Boolean
        get() = freeVars().any { it == "frame" || it == "time" }

    /** Pliega subexpresiones constantes; devuelve AST equivalente más chico. */
    fun folded(): Expr

    data class Const(
        val value: Double,
    ) : Expr {
        override fun eval(env: ExprEnv): Double = value

        override fun canonical(): String = Value.fmt(value)

        override fun freeVars(): Set<String> = emptySet()

        override fun folded(): Expr = this
    }

    data class Var(
        val name: String,
    ) : Expr {
        override fun eval(env: ExprEnv): Double = env.lookup(name) ?: throw ExprException("variable desconocida: '$name'")

        override fun canonical(): String = name

        override fun freeVars(): Set<String> = if (name in setOf("pi", "tau", "e")) emptySet() else setOf(name)

        override fun folded(): Expr =
            when (name) {
                "pi" -> Const(Math.PI)
                "tau" -> Const(2.0 * Math.PI)
                "e" -> Const(Math.E)
                else -> this
            }
    }

    enum class UnOp(
        val symbol: String,
    ) {
        NEG("-"),
        NOT("!"),
    }

    data class Unary(
        val op: UnOp,
        val arg: Expr,
    ) : Expr {
        override fun eval(env: ExprEnv): Double {
            val a = arg.eval(env)
            return when (op) {
                UnOp.NEG -> -a
                UnOp.NOT -> if (a == 0.0) 1.0 else 0.0
            }
        }

        override fun canonical(): String = "(${op.symbol}${arg.canonical()})"

        override fun freeVars(): Set<String> = arg.freeVars()

        override fun folded(): Expr {
            val a = arg.folded()
            val u = Unary(op, a)
            return if (a is Const) Const(u.eval(ExprEnv.EMPTY)) else u
        }
    }

    enum class BinOp(
        val symbol: String,
        val precedence: Int,
    ) {
        OR("||", 1),
        AND("&&", 2),
        LT("<", 3),
        LE("<=", 3),
        GT(">", 3),
        GE(">=", 3),
        EQ("==", 3),
        NE("!=", 3),
        ADD("+", 4),
        SUB("-", 4),
        MUL("*", 5),
        DIV("/", 5),
        MOD("%", 5),
        POW("^", 6),
    }

    data class Binary(
        val op: BinOp,
        val left: Expr,
        val right: Expr,
    ) : Expr {
        override fun eval(env: ExprEnv): Double {
            // Cortocircuito en lógicos: evita errores en la rama no tomada.
            when (op) {
                BinOp.AND -> return if (left.eval(env) == 0.0) {
                    0.0
                } else if (right.eval(env) != 0.0) {
                    1.0
                } else {
                    0.0
                }
                BinOp.OR -> return if (left.eval(env) != 0.0) {
                    1.0
                } else if (right.eval(env) != 0.0) {
                    1.0
                } else {
                    0.0
                }
                else -> Unit
            }
            val a = left.eval(env)
            val b = right.eval(env)
            return when (op) {
                BinOp.ADD -> a + b
                BinOp.SUB -> a - b
                BinOp.MUL -> a * b
                BinOp.DIV -> a / b
                BinOp.MOD -> if (b == 0.0) Double.NaN else a - floor(a / b) * b
                BinOp.POW -> a.pow(b)
                BinOp.LT -> if (a < b) 1.0 else 0.0
                BinOp.LE -> if (a <= b) 1.0 else 0.0
                BinOp.GT -> if (a > b) 1.0 else 0.0
                BinOp.GE -> if (a >= b) 1.0 else 0.0
                BinOp.EQ -> if (a == b) 1.0 else 0.0
                BinOp.NE -> if (a != b) 1.0 else 0.0
                BinOp.AND, BinOp.OR -> error("inalcanzable")
            }
        }

        override fun canonical(): String = "(${left.canonical()}${op.symbol}${right.canonical()})"

        override fun freeVars(): Set<String> = left.freeVars() + right.freeVars()

        override fun folded(): Expr {
            val l = left.folded()
            val r = right.folded()
            // Identidades seguras (sin cambiar semántica con NaN/Inf salvo nota).
            when {
                op == BinOp.ADD && r is Const && r.value == 0.0 -> return l
                op == BinOp.ADD && l is Const && l.value == 0.0 -> return r
                op == BinOp.SUB && r is Const && r.value == 0.0 -> return l
                op == BinOp.MUL && r is Const && r.value == 1.0 -> return l
                op == BinOp.MUL && l is Const && l.value == 1.0 -> return r
                op == BinOp.DIV && r is Const && r.value == 1.0 -> return l
                op == BinOp.POW && r is Const && r.value == 1.0 -> return l
                op == BinOp.POW && r is Const && r.value == 0.0 -> return Const(1.0)
            }
            val b = Binary(op, l, r)
            return if (l is Const && r is Const) {
                val v = b.eval(ExprEnv.EMPTY)
                if (v.isFinite()) Const(v) else b
            } else {
                b
            }
        }
    }

    data class Cond(
        val cond: Expr,
        val then: Expr,
        val otherwise: Expr,
    ) : Expr {
        override fun eval(env: ExprEnv): Double = if (cond.eval(env) != 0.0) then.eval(env) else otherwise.eval(env)

        override fun canonical(): String = "(${cond.canonical()}?${then.canonical()}:${otherwise.canonical()})"

        override fun freeVars(): Set<String> = cond.freeVars() + then.freeVars() + otherwise.freeVars()

        override fun folded(): Expr {
            val c = cond.folded()
            val t = then.folded()
            val o = otherwise.folded()
            return if (c is Const) (if (c.value != 0.0) t else o) else Cond(c, t, o)
        }
    }

    data class Call(
        val fn: String,
        val args: List<Expr>,
    ) : Expr {
        override fun eval(env: ExprEnv): Double {
            val a = args.map { it.eval(env) }
            return BuiltinFunctions.call(fn, a)
        }

        override fun canonical(): String = "$fn(${args.joinToString(",") { it.canonical() }})"

        override fun freeVars(): Set<String> = args.fold(emptySet()) { acc, e -> acc + e.freeVars() }

        override fun folded(): Expr {
            val foldedArgs = args.map { it.folded() }
            val c = Call(fn, foldedArgs)
            return if (foldedArgs.all { it is Const }) {
                val v = c.eval(ExprEnv.EMPTY)
                if (v.isFinite()) Const(v) else c
            } else {
                c
            }
        }
    }
}

/** Funciones builtin con aridad declarada (validación en parseo). */
object BuiltinFunctions {
    /** nombre -> rango de aridad aceptado. */
    val ARITY: Map<String, IntRange> =
        mapOf(
            "sin" to 1..1,
            "cos" to 1..1,
            "tan" to 1..1,
            "asin" to 1..1,
            "acos" to 1..1,
            "atan" to 1..1,
            "atan2" to 2..2,
            "sqrt" to 1..1,
            "abs" to 1..1,
            "floor" to 1..1,
            "ceil" to 1..1,
            "round" to 1..1,
            "fract" to 1..1,
            "sign" to 1..1,
            "exp" to 1..1,
            "log" to 1..1,
            "pow" to 2..2,
            "min" to 2..8,
            "max" to 2..8,
            "clamp" to 3..3,
            "lerp" to 3..3,
            "smoothstep" to 3..3,
            "step" to 2..2,
            "mod" to 2..2,
            "noise1" to 1..1,
            "hash1" to 1..1,
            "deg2rad" to 1..1,
            "rad2deg" to 1..1,
        )

    fun isKnown(fn: String): Boolean = fn in ARITY

    fun call(
        fn: String,
        a: List<Double>,
    ): Double {
        val arity = ARITY[fn] ?: throw ExprException("función desconocida: '$fn'")
        require(a.size in arity) { "función '$fn': aridad ${a.size} fuera de $arity" }
        return when (fn) {
            "sin" -> sin(a[0])
            "cos" -> cos(a[0])
            "tan" -> tan(a[0])
            "asin" -> kotlin.math.asin(a[0])
            "acos" -> kotlin.math.acos(a[0])
            "atan" -> kotlin.math.atan(a[0])
            "atan2" -> kotlin.math.atan2(a[0], a[1])
            "sqrt" -> sqrt(a[0])
            "abs" -> abs(a[0])
            "floor" -> floor(a[0])
            "ceil" -> ceil(a[0])
            "round" -> floor(a[0] + 0.5)
            "fract" -> a[0] - floor(a[0])
            "sign" -> sign(a[0])
            "exp" -> exp(a[0])
            "log" -> ln(a[0])
            "pow" -> a[0].pow(a[1])
            "min" -> a.min()
            "max" -> a.max()
            "clamp" -> a[0].coerceIn(min(a[1], a[2]), max(a[1], a[2]))
            "lerp" -> a[0] + (a[1] - a[0]) * a[2]
            "smoothstep" -> {
                val t = ((a[2] - a[0]) / (a[1] - a[0])).coerceIn(0.0, 1.0)
                t * t * (3.0 - 2.0 * t)
            }
            "step" -> if (a[1] < a[0]) 0.0 else 1.0
            "mod" -> if (a[1] == 0.0) Double.NaN else a[0] - floor(a[0] / a[1]) * a[1]
            "hash1" -> hash1(a[0])
            "noise1" -> noise1(a[0])
            "deg2rad" -> a[0] * Math.PI / 180.0
            "rad2deg" -> a[0] * 180.0 / Math.PI
            else -> throw ExprException("función desconocida: '$fn'")
        }
    }

    /** Hash entero determinista de un Double -> [0,1). SplitMix64 sobre bits. */
    fun hash1(x: Double): Double {
        var z = x.toRawBits() + 0x9E3779B97F4A7C15uL.toLong()
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
        z = z xor (z ushr 31)
        return (z ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    /** Ruido de valor 1D suave: interpola hash1 en enteros con smoothstep. */
    fun noise1(x: Double): Double {
        val i = floor(x)
        val f = x - i
        val u = f * f * (3.0 - 2.0 * f)
        val a = hash1(i)
        val b = hash1(i + 1.0)
        return a + (b - a) * u
    }
}

/** Parser recursivo descendente con errores posicionados. */
object ExprParser {
    private enum class TokKind { NUM, IDENT, OP, LPAREN, RPAREN, COMMA, QUESTION, COLON, END }

    private data class Tok(
        val kind: TokKind,
        val text: String,
        val pos: Int,
    )

    fun parse(source: String): Expr {
        val toks = lex(source)
        val parser = Parser(toks, source)
        val expr = parser.parseExpr()
        parser.expectEnd()
        return expr
    }

    /** Parsea y valida variables contra un conjunto permitido. */
    fun parseChecked(
        source: String,
        allowedVars: Set<String>,
    ): Expr {
        val expr = parse(source)
        val unknown = expr.freeVars() - allowedVars - ExprEnv.BUILTIN_VARS
        if (unknown.isNotEmpty()) {
            throw ExprException("variables no declaradas: ${unknown.sorted().joinToString(", ")}")
        }
        return expr
    }

    private fun lex(src: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || (c == '.' && i + 1 < src.length && src[i + 1].isDigit()) -> {
                    val start = i
                    var seenDot = false
                    var seenExp = false
                    while (i < src.length) {
                        val ch = src[i]
                        when {
                            ch.isDigit() -> i++
                            ch == '.' && !seenDot && !seenExp -> {
                                seenDot = true
                                i++
                            }
                            (ch == 'e' || ch == 'E') && !seenExp -> {
                                seenExp = true
                                i++
                                if (i < src.length && (src[i] == '+' || src[i] == '-')) i++
                            }
                            else -> break
                        }
                    }
                    out += Tok(TokKind.NUM, src.substring(start, i), start)
                }
                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    out += Tok(TokKind.IDENT, src.substring(start, i), start)
                }
                c == '(' -> {
                    out += Tok(TokKind.LPAREN, "(", i)
                    i++
                }
                c == ')' -> {
                    out += Tok(TokKind.RPAREN, ")", i)
                    i++
                }
                c == ',' -> {
                    out += Tok(TokKind.COMMA, ",", i)
                    i++
                }
                c == '?' -> {
                    out += Tok(TokKind.QUESTION, "?", i)
                    i++
                }
                c == ':' -> {
                    out += Tok(TokKind.COLON, ":", i)
                    i++
                }
                else -> {
                    val two = if (i + 1 < src.length) src.substring(i, i + 2) else ""
                    if (two in setOf("<=", ">=", "==", "!=", "&&", "||")) {
                        out += Tok(TokKind.OP, two, i)
                        i += 2
                    } else if (c in "+-*/%^<>!") {
                        out += Tok(TokKind.OP, c.toString(), i)
                        i++
                    } else {
                        throw ExprException("carácter inesperado: '$c'", i)
                    }
                }
            }
        }
        out += Tok(TokKind.END, "", src.length)
        return out
    }

    private class Parser(
        private val toks: List<Tok>,
        private val src: String,
    ) {
        private var pos = 0
        private val peek: Tok get() = toks[pos]

        private fun next(): Tok = toks[pos++]

        fun expectEnd() {
            if (peek.kind != TokKind.END) {
                throw ExprException("token inesperado: '${peek.text}'", peek.pos)
            }
        }

        fun parseExpr(): Expr = parseCond()

        private fun parseCond(): Expr {
            val cond = parseOr()
            if (peek.kind == TokKind.QUESTION) {
                next()
                val then = parseExpr()
                if (peek.kind != TokKind.COLON) {
                    throw ExprException("se esperaba ':' en condicional", peek.pos)
                }
                next()
                val otherwise = parseExpr()
                return Expr.Cond(cond, then, otherwise)
            }
            return cond
        }

        private fun parseOr(): Expr {
            var left = parseAnd()
            while (peek.kind == TokKind.OP && peek.text == "||") {
                next()
                left = Expr.Binary(Expr.BinOp.OR, left, parseAnd())
            }
            return left
        }

        private fun parseAnd(): Expr {
            var left = parseCmp()
            while (peek.kind == TokKind.OP && peek.text == "&&") {
                next()
                left = Expr.Binary(Expr.BinOp.AND, left, parseCmp())
            }
            return left
        }

        private fun parseCmp(): Expr {
            val left = parseAdd()
            if (peek.kind == TokKind.OP) {
                val op =
                    when (peek.text) {
                        "<" -> Expr.BinOp.LT
                        "<=" -> Expr.BinOp.LE
                        ">" -> Expr.BinOp.GT
                        ">=" -> Expr.BinOp.GE
                        "==" -> Expr.BinOp.EQ
                        "!=" -> Expr.BinOp.NE
                        else -> null
                    }
                if (op != null) {
                    next()
                    return Expr.Binary(op, left, parseAdd())
                }
            }
            return left
        }

        private fun parseAdd(): Expr {
            var left = parseMul()
            while (peek.kind == TokKind.OP && (peek.text == "+" || peek.text == "-")) {
                val op = if (next().text == "+") Expr.BinOp.ADD else Expr.BinOp.SUB
                left = Expr.Binary(op, left, parseMul())
            }
            return left
        }

        private fun parseMul(): Expr {
            var left = parsePow()
            while (peek.kind == TokKind.OP && peek.text in setOf("*", "/", "%")) {
                val op =
                    when (next().text) {
                        "*" -> Expr.BinOp.MUL
                        "/" -> Expr.BinOp.DIV
                        else -> Expr.BinOp.MOD
                    }
                left = Expr.Binary(op, left, parsePow())
            }
            return left
        }

        private fun parsePow(): Expr {
            val base = parseUnary()
            if (peek.kind == TokKind.OP && peek.text == "^") {
                next()
                return Expr.Binary(Expr.BinOp.POW, base, parsePow())
            }
            return base
        }

        private fun parseUnary(): Expr {
            if (peek.kind == TokKind.OP && peek.text == "-") {
                next()
                return Expr.Unary(Expr.UnOp.NEG, parseUnary())
            }
            if (peek.kind == TokKind.OP && peek.text == "+") {
                next()
                return parseUnary()
            }
            if (peek.kind == TokKind.OP && peek.text == "!") {
                next()
                return Expr.Unary(Expr.UnOp.NOT, parseUnary())
            }
            return parsePrimary()
        }

        private fun parsePrimary(): Expr {
            val tok = next()
            return when (tok.kind) {
                TokKind.NUM ->
                    Expr.Const(
                        tok.text.toDoubleOrNull()
                            ?: throw ExprException("número inválido: '${tok.text}'", tok.pos),
                    )
                TokKind.LPAREN -> {
                    val e = parseExpr()
                    if (peek.kind != TokKind.RPAREN) {
                        throw ExprException("se esperaba ')'", peek.pos)
                    }
                    next()
                    e
                }
                TokKind.IDENT -> {
                    if (peek.kind == TokKind.LPAREN) {
                        next()
                        val args = mutableListOf<Expr>()
                        if (peek.kind != TokKind.RPAREN) {
                            args += parseExpr()
                            while (peek.kind == TokKind.COMMA) {
                                next()
                                args += parseExpr()
                            }
                        }
                        if (peek.kind != TokKind.RPAREN) {
                            throw ExprException("se esperaba ')' tras argumentos de '${tok.text}'", peek.pos)
                        }
                        next()
                        val arity =
                            BuiltinFunctions.ARITY[tok.text]
                                ?: throw ExprException("función desconocida: '${tok.text}'", tok.pos)
                        if (args.size !in arity) {
                            throw ExprException(
                                "función '${tok.text}': ${args.size} argumentos, espera $arity",
                                tok.pos,
                            )
                        }
                        Expr.Call(tok.text, args)
                    } else {
                        Expr.Var(tok.text)
                    }
                }
                else -> throw ExprException(
                    "se esperaba un valor, llegó '${tok.text.ifEmpty { "<fin>" }}'",
                    tok.pos,
                )
            }
        }

        @Suppress("unused")
        private val sourceLength: Int get() = src.length
    }
}
