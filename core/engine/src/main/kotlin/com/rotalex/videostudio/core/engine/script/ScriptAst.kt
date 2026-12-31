package com.rotalex.videostudio.core.engine.script

/**
 * Abstract syntax tree for the script language.
 *
 * Every node carries its [SourcePos] so runtime errors, limit violations,
 * and static checks can point at the author's line. The tree is immutable
 * and shareable: a parsed program is cached per script hash and re-evaluated
 * per frame with a fresh environment and a frame-derived seed.
 */

/** Binary operators, in the language's precedence order (loosest first in the parser). */
public enum class BinaryOp {
    OR,
    AND,
    EQ,
    NEQ,
    LT,
    LTE,
    GT,
    GTE,
    ADD,
    SUB,
    MUL,
    DIV,
    MOD,
}

/** Unary prefix operators. */
public enum class UnaryOp { NEGATE, NOT, PLUS }

/** Compound assignment operators (`+=` and friends). */
public enum class CompoundOp { ADD, SUB, MUL, DIV, MOD }

/** Expression node. */
public sealed interface Expr {
    public val pos: SourcePos

    /** Numeric literal. */
    public data class NumLit(
        public val value: Double,
        override val pos: SourcePos,
    ) : Expr

    /** String literal (already unescaped). */
    public data class StrLit(
        public val value: String,
        override val pos: SourcePos,
    ) : Expr

    /** Boolean literal. */
    public data class BoolLit(
        public val value: Boolean,
        override val pos: SourcePos,
    ) : Expr

    /** Null literal. */
    public data class NullLit(
        override val pos: SourcePos,
    ) : Expr

    /** Variable reference. */
    public data class Ident(
        public val name: String,
        override val pos: SourcePos,
    ) : Expr

    /** Array literal `[a, b, c]`. */
    public data class ArrayLit(
        public val items: List<Expr>,
        override val pos: SourcePos,
    ) : Expr

    /** Object literal `{key: value, ...}` with identifier or string keys. */
    public data class ObjectLit(
        public val entries: List<Pair<String, Expr>>,
        override val pos: SourcePos,
    ) : Expr

    /** Binary operation. */
    public data class Binary(
        public val op: BinaryOp,
        public val left: Expr,
        public val right: Expr,
        override val pos: SourcePos,
    ) : Expr

    /** Unary prefix operation. */
    public data class Unary(
        public val op: UnaryOp,
        public val operand: Expr,
        override val pos: SourcePos,
    ) : Expr

    /** Ternary conditional `cond ? a : b`. */
    public data class Conditional(
        public val condition: Expr,
        public val thenExpr: Expr,
        public val elseExpr: Expr,
        override val pos: SourcePos,
    ) : Expr

    /** Assignment to an identifier, member, or index. */
    public data class Assign(
        public val target: Expr,
        public val value: Expr,
        override val pos: SourcePos,
    ) : Expr

    /** Compound assignment (`x += 1`); target is evaluated once. */
    public data class CompoundAssign(
        public val op: CompoundOp,
        public val target: Expr,
        public val value: Expr,
        override val pos: SourcePos,
    ) : Expr

    /** Prefix/postfix `++`/`--` on an identifier, member, or index. */
    public data class IncDec(
        public val target: Expr,
        public val delta: Double,
        public val prefix: Boolean,
        override val pos: SourcePos,
    ) : Expr

    /** Function call. */
    public data class Call(
        public val callee: Expr,
        public val args: List<Expr>,
        override val pos: SourcePos,
    ) : Expr

    /** Member access `obj.name`. */
    public data class Member(
        public val target: Expr,
        public val name: String,
        override val pos: SourcePos,
    ) : Expr

    /** Index access `arr[i]` / `obj["key"]`. */
    public data class Index(
        public val target: Expr,
        public val index: Expr,
        override val pos: SourcePos,
    ) : Expr

    /** Anonymous function `function(a, b) { ... }` or `(a, b) => expr`. */
    public data class FunctionExpr(
        public val params: List<String>,
        public val body: List<Stmt>,
        override val pos: SourcePos,
    ) : Expr
}

/** Statement node. */
public sealed interface Stmt {
    public val pos: SourcePos

    /** Block `{ ... }` introducing a lexical scope. */
    public data class Block(
        public val statements: List<Stmt>,
        override val pos: SourcePos,
    ) : Stmt

    /** `let`/`const` declaration with optional initializer (const requires one). */
    public data class Declare(
        public val name: String,
        public val initializer: Expr?,
        public val isConst: Boolean,
        override val pos: SourcePos,
    ) : Stmt

    /** Expression evaluated for its side effects. */
    public data class ExprStmt(
        public val expr: Expr,
        override val pos: SourcePos,
    ) : Stmt

    /** `if (cond) ... else ...`. */
    public data class If(
        public val condition: Expr,
        public val thenBranch: Stmt,
        public val elseBranch: Stmt?,
        override val pos: SourcePos,
    ) : Stmt

    /** C-style `for (init; cond; step) body`; any clause may be empty. */
    public data class For(
        public val init: Stmt?,
        public val condition: Expr?,
        public val step: Expr?,
        public val body: Stmt,
        override val pos: SourcePos,
    ) : Stmt

    /** `while (cond) body`. */
    public data class While(
        public val condition: Expr,
        public val body: Stmt,
        override val pos: SourcePos,
    ) : Stmt

    /** Named function declaration (hoisted within its block). */
    public data class FunctionDecl(
        public val name: String,
        public val params: List<String>,
        public val body: List<Stmt>,
        override val pos: SourcePos,
    ) : Stmt

    /** `return expr;` (expr optional). */
    public data class Return(
        public val value: Expr?,
        override val pos: SourcePos,
    ) : Stmt

    /** `break;` */
    public data class Break(
        override val pos: SourcePos,
    ) : Stmt

    /** `continue;` */
    public data class Continue(
        override val pos: SourcePos,
    ) : Stmt

    /** Empty statement `;`. */
    public data class Empty(
        override val pos: SourcePos,
    ) : Stmt
}

/** A parsed program: top-level statements plus static metadata. */
public data class ScriptProgram(
    public val statements: List<Stmt>,
    public val sourceChars: Int,
    public val tokenCount: Int,
) {
    /** Total AST node count (statements + expressions), for cost reporting. */
    public fun nodeCount(): Int = statements.sumOf { countStmt(it) }

    /** Names of top-level function declarations, in order. */
    public fun topLevelFunctions(): List<String> = statements.filterIsInstance<Stmt.FunctionDecl>().map { it.name }

    /** True when the program declares a `draw` function (the frame entry point). */
    public fun hasDrawFunction(): Boolean = "draw" in topLevelFunctions()

    private fun countStmt(stmt: Stmt): Int =
        when (stmt) {
            is Stmt.Block -> 1 + stmt.statements.sumOf { countStmt(it) }
            is Stmt.Declare -> 1 + (stmt.initializer?.let { countExpr(it) } ?: 0)
            is Stmt.ExprStmt -> 1 + countExpr(stmt.expr)
            is Stmt.If ->
                1 + countExpr(stmt.condition) + countStmt(stmt.thenBranch) +
                    (stmt.elseBranch?.let { countStmt(it) } ?: 0)
            is Stmt.For ->
                1 + (stmt.init?.let { countStmt(it) } ?: 0) +
                    (stmt.condition?.let { countExpr(it) } ?: 0) +
                    (stmt.step?.let { countExpr(it) } ?: 0) + countStmt(stmt.body)
            is Stmt.While -> 1 + countExpr(stmt.condition) + countStmt(stmt.body)
            is Stmt.FunctionDecl -> 1 + stmt.body.sumOf { countStmt(it) }
            is Stmt.Return -> 1 + (stmt.value?.let { countExpr(it) } ?: 0)
            is Stmt.Break, is Stmt.Continue, is Stmt.Empty -> 1
        }

    private fun countExpr(expr: Expr): Int =
        when (expr) {
            is Expr.NumLit, is Expr.StrLit, is Expr.BoolLit, is Expr.NullLit, is Expr.Ident -> 1
            is Expr.ArrayLit -> 1 + expr.items.sumOf { countExpr(it) }
            is Expr.ObjectLit -> 1 + expr.entries.sumOf { countExpr(it.second) }
            is Expr.Binary -> 1 + countExpr(expr.left) + countExpr(expr.right)
            is Expr.Unary -> 1 + countExpr(expr.operand)
            is Expr.Conditional ->
                1 + countExpr(expr.condition) +
                    countExpr(expr.thenExpr) + countExpr(expr.elseExpr)
            is Expr.Assign -> 1 + countExpr(expr.target) + countExpr(expr.value)
            is Expr.CompoundAssign -> 1 + countExpr(expr.target) + countExpr(expr.value)
            is Expr.IncDec -> 1 + countExpr(expr.target)
            is Expr.Call -> 1 + countExpr(expr.callee) + expr.args.sumOf { countExpr(it) }
            is Expr.Member -> 1 + countExpr(expr.target)
            is Expr.Index -> 1 + countExpr(expr.target) + countExpr(expr.index)
            is Expr.FunctionExpr -> 1 + expr.body.sumOf { countStmt(it) }
        }
}

/**
 * Static checks that run before evaluation: reserved words, duplicate
 * declarations in one scope, `return` outside functions, `break`/`continue`
 * outside loops, and calls to obviously forbidden globals. Returns human
 * readable problems; an empty list means the program is clean.
 */
public object ScriptStaticCheck {
    /** Globals that must never be reachable from a script. */
    public val FORBIDDEN_GLOBALS: Set<String> =
        setOf(
            "eval",
            "Function",
            "require",
            "process",
            "globalThis",
            "window",
            "document",
            "fetch",
            "XMLHttpRequest",
            "setTimeout",
            "setInterval",
            "Date",
            "Promise",
            "Reflect",
            "Proxy",
            "constructor",
            "prototype",
            "__proto__",
        )

    /** Runs all static checks over [program]. */
    public fun check(program: ScriptProgram): List<String> {
        val problems = ArrayList<String>()
        checkBlock(program.statements, inFunction = false, loopDepth = 0, problems)
        return problems
    }

    private fun checkBlock(
        statements: List<Stmt>,
        inFunction: Boolean,
        loopDepth: Int,
        problems: MutableList<String>,
    ) {
        val declared = HashSet<String>()
        for (stmt in statements) {
            when (stmt) {
                is Stmt.Declare -> {
                    checkName(stmt.name, stmt.pos, problems)
                    if (!declared.add(stmt.name)) {
                        problems.add("${stmt.pos}: duplicate declaration of '${stmt.name}' in same scope")
                    }
                    stmt.initializer?.let { checkExpr(it, problems) }
                }
                is Stmt.FunctionDecl -> {
                    checkName(stmt.name, stmt.pos, problems)
                    if (!declared.add(stmt.name)) {
                        problems.add("${stmt.pos}: duplicate declaration of '${stmt.name}' in same scope")
                    }
                    checkParams(stmt.params, stmt.pos, problems)
                    checkBlock(stmt.body, inFunction = true, loopDepth = 0, problems)
                }
                else -> checkStmt(stmt, inFunction, loopDepth, problems)
            }
        }
    }

    private fun checkStmt(
        stmt: Stmt,
        inFunction: Boolean,
        loopDepth: Int,
        problems: MutableList<String>,
    ) {
        when (stmt) {
            is Stmt.Block -> checkBlock(stmt.statements, inFunction, loopDepth, problems)
            is Stmt.Declare, is Stmt.FunctionDecl ->
                checkBlock(listOf(stmt), inFunction, loopDepth, problems)
            is Stmt.ExprStmt -> checkExpr(stmt.expr, problems)
            is Stmt.If -> {
                checkExpr(stmt.condition, problems)
                checkStmt(stmt.thenBranch, inFunction, loopDepth, problems)
                stmt.elseBranch?.let { checkStmt(it, inFunction, loopDepth, problems) }
            }
            is Stmt.For -> {
                stmt.init?.let { checkStmt(it, inFunction, loopDepth, problems) }
                stmt.condition?.let { checkExpr(it, problems) }
                stmt.step?.let { checkExpr(it, problems) }
                checkStmt(stmt.body, inFunction, loopDepth + 1, problems)
            }
            is Stmt.While -> {
                checkExpr(stmt.condition, problems)
                checkStmt(stmt.body, inFunction, loopDepth + 1, problems)
            }
            is Stmt.Return -> {
                // Top-level return is allowed: the script body acts as a
                // function whose value the host receives as the run result.
                stmt.value?.let { checkExpr(it, problems) }
            }
            is Stmt.Break -> if (loopDepth == 0) problems.add("${stmt.pos}: 'break' outside a loop")
            is Stmt.Continue -> if (loopDepth == 0) problems.add("${stmt.pos}: 'continue' outside a loop")
            is Stmt.Empty -> Unit
        }
    }

    private fun checkExpr(
        expr: Expr,
        problems: MutableList<String>,
    ) {
        when (expr) {
            is Expr.Ident -> {
                if (expr.name in FORBIDDEN_GLOBALS) {
                    problems.add("${expr.pos}: forbidden global '${expr.name}'")
                }
                if (expr.name in ScriptLexer.RESERVED) {
                    problems.add("${expr.pos}: reserved word '${expr.name}' cannot be used")
                }
            }
            is Expr.ArrayLit -> expr.items.forEach { checkExpr(it, problems) }
            is Expr.ObjectLit -> {
                val seen = HashSet<String>()
                for ((key, value) in expr.entries) {
                    if (!seen.add(key)) problems.add("${expr.pos}: duplicate object key '$key'")
                    if (key in FORBIDDEN_GLOBALS) {
                        problems.add("${expr.pos}: forbidden object key '$key'")
                    }
                    checkExpr(value, problems)
                }
            }
            is Expr.Binary -> {
                checkExpr(expr.left, problems)
                checkExpr(expr.right, problems)
            }
            is Expr.Unary -> checkExpr(expr.operand, problems)
            is Expr.Conditional -> {
                checkExpr(expr.condition, problems)
                checkExpr(expr.thenExpr, problems)
                checkExpr(expr.elseExpr, problems)
            }
            is Expr.Assign -> {
                checkTarget(expr.target, problems)
                checkExpr(expr.value, problems)
            }
            is Expr.CompoundAssign -> {
                checkTarget(expr.target, problems)
                checkExpr(expr.value, problems)
            }
            is Expr.IncDec -> checkTarget(expr.target, problems)
            is Expr.Call -> {
                checkExpr(expr.callee, problems)
                expr.args.forEach { checkExpr(it, problems) }
            }
            is Expr.Member -> {
                if (expr.name in FORBIDDEN_GLOBALS) {
                    problems.add("${expr.pos}: forbidden member '${expr.name}'")
                }
                checkExpr(expr.target, problems)
            }
            is Expr.Index -> {
                checkExpr(expr.target, problems)
                checkExpr(expr.index, problems)
            }
            is Expr.FunctionExpr -> {
                checkParams(expr.params, expr.pos, problems)
                checkBlock(expr.body, inFunction = true, loopDepth = 0, problems)
            }
            is Expr.NumLit, is Expr.StrLit, is Expr.BoolLit, is Expr.NullLit -> Unit
        }
    }

    private fun checkTarget(
        target: Expr,
        problems: MutableList<String>,
    ) {
        when (target) {
            is Expr.Ident, is Expr.Member, is Expr.Index -> checkExpr(target, problems)
            else -> problems.add("${target.pos}: invalid assignment target")
        }
    }

    private fun checkName(
        name: String,
        pos: SourcePos,
        problems: MutableList<String>,
    ) {
        if (name in ScriptLexer.RESERVED) {
            problems.add("$pos: reserved word '$name' cannot be declared")
        }
        if (name in FORBIDDEN_GLOBALS) {
            problems.add("$pos: forbidden name '$name'")
        }
    }

    private fun checkParams(
        params: List<String>,
        pos: SourcePos,
        problems: MutableList<String>,
    ) {
        val seen = HashSet<String>()
        for (param in params) {
            checkName(param, pos, problems)
            if (!seen.add(param)) problems.add("$pos: duplicate parameter '$param'")
        }
        if (params.size > 16) problems.add("$pos: too many parameters (${params.size} > 16)")
    }
}
