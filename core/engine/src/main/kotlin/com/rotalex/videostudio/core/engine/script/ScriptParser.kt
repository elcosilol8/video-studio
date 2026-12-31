package com.rotalex.videostudio.core.engine.script

/**
 * Recursive-descent parser for the script language.
 *
 * Precedence (loosest to tightest): assignment, ternary, `||`, `&&`,
 * equality, comparison, additive, multiplicative, unary, postfix
 * (call/member/index/`++`/`--`), primary. Semicolons are required except
 * after blocks and function declarations; there is no automatic semicolon
 * insertion, which keeps author intent unambiguous. Nesting depth is capped
 * so pathological input cannot overflow the JVM stack.
 */
public class ScriptParser(
    private val maxNesting: Int = 256,
) {
    init {
        require(maxNesting in 16..4096) { "maxNesting out of range: $maxNesting" }
    }

    /** Lexes and parses [source] into a [ScriptProgram]. */
    public fun parse(source: String): ScriptProgram {
        val tokens = ScriptLexer().tokenize(source)
        return parseTokens(tokens, source.length)
    }

    /** Parses pre-lexed [tokens] (must end with EOF). */
    public fun parseTokens(
        tokens: List<Token>,
        sourceChars: Int,
    ): ScriptProgram {
        val cursor = Cursor(tokens)
        val statements = ArrayList<Stmt>()
        while (!cursor.check(TokenKind.EOF)) {
            statements.add(cursor.parseStatement(0))
        }
        cursor.expect(TokenKind.EOF, "end of input")
        return ScriptProgram(statements, sourceChars, tokens.size)
    }

    private inner class Cursor(
        private val tokens: List<Token>,
    ) {
        private var index = 0

        private fun peek(): Token = tokens[minOf(index, tokens.size - 1)]

        private fun peekAt(offset: Int): Token = tokens[minOf(index + offset, tokens.size - 1)]

        private fun advance(): Token = tokens[minOf(index++, tokens.size - 1)]

        fun check(kind: TokenKind): Boolean = peek().kind == kind

        private fun match(kind: TokenKind): Token? = if (check(kind)) advance() else null

        fun expect(
            kind: TokenKind,
            what: String,
        ): Token {
            if (!check(kind)) fail("expected $what but found '${peek().text}' (${peek().kind})")
            return advance()
        }

        private fun fail(
            message: String,
            at: Token = peek(),
        ): Nothing = throw ScriptException("parse", at.pos, message)

        private fun enter(
            depth: Int,
            at: Token,
        ) {
            if (depth > maxNesting) {
                throw ScriptException("limit", at.pos, "nesting exceeds $maxNesting levels")
            }
        }

        fun parseStatement(depth: Int): Stmt {
            enter(depth, peek())
            val token = peek()
            return when (token.kind) {
                TokenKind.LBRACE -> parseBlock(depth)
                TokenKind.LET, TokenKind.CONST -> parseDeclare(depth, inForInit = false)
                TokenKind.IF -> parseIf(depth)
                TokenKind.FOR -> parseFor(depth)
                TokenKind.WHILE -> parseWhile(depth)
                TokenKind.FUNCTION -> parseFunctionDecl(depth)
                TokenKind.RETURN -> {
                    advance()
                    val value =
                        if (check(TokenKind.SEMICOLON) || check(TokenKind.RBRACE)) {
                            null
                        } else {
                            parseExpression(depth + 1)
                        }
                    expectSemicolon("after return")
                    Stmt.Return(value, token.pos)
                }
                TokenKind.BREAK -> {
                    advance()
                    expectSemicolon("after break")
                    Stmt.Break(token.pos)
                }
                TokenKind.CONTINUE -> {
                    advance()
                    expectSemicolon("after continue")
                    Stmt.Continue(token.pos)
                }
                TokenKind.SEMICOLON -> {
                    advance()
                    Stmt.Empty(token.pos)
                }
                else -> {
                    val expr = parseExpression(depth + 1)
                    expectSemicolon("after expression")
                    Stmt.ExprStmt(expr, expr.pos)
                }
            }
        }

        private fun expectSemicolon(where: String) {
            if (match(TokenKind.SEMICOLON) == null &&
                !check(TokenKind.RBRACE) &&
                !check(TokenKind.EOF)
            ) {
                fail("expected ';' $where but found '${peek().text}'")
            }
        }

        private fun parseBlock(depth: Int): Stmt.Block {
            val open = expect(TokenKind.LBRACE, "'{'")
            val statements = ArrayList<Stmt>()
            while (!check(TokenKind.RBRACE) && !check(TokenKind.EOF)) {
                statements.add(parseStatement(depth + 1))
            }
            expect(TokenKind.RBRACE, "'}' to close block")
            return Stmt.Block(statements, open.pos)
        }

        private fun parseDeclare(
            depth: Int,
            inForInit: Boolean,
        ): Stmt.Declare {
            val keyword = advance()
            val isConst = keyword.kind == TokenKind.CONST
            val name = expectIdentifier("variable name after '${keyword.text}'")
            val initializer =
                if (match(TokenKind.ASSIGN) != null) {
                    parseExpression(depth + 1)
                } else {
                    if (isConst) fail("const '$name' requires an initializer", keyword)
                    null
                }
            if (!inForInit) expectSemicolon("after declaration")
            return Stmt.Declare(name, initializer, isConst, keyword.pos)
        }

        private fun parseIf(depth: Int): Stmt.If {
            val keyword = expect(TokenKind.IF, "'if'")
            expect(TokenKind.LPAREN, "'(' after if")
            val condition = parseExpression(depth + 1)
            expect(TokenKind.RPAREN, "')' after if condition")
            val thenBranch = parseStatement(depth + 1)
            val elseBranch = if (match(TokenKind.ELSE) != null) parseStatement(depth + 1) else null
            return Stmt.If(condition, thenBranch, elseBranch, keyword.pos)
        }

        private fun parseFor(depth: Int): Stmt.For {
            val keyword = expect(TokenKind.FOR, "'for'")
            expect(TokenKind.LPAREN, "'(' after for")
            val init: Stmt? =
                when {
                    check(TokenKind.SEMICOLON) -> null
                    check(TokenKind.LET) || check(TokenKind.CONST) -> parseDeclare(depth + 1, inForInit = true)
                    else -> {
                        val expr = parseExpression(depth + 1)
                        Stmt.ExprStmt(expr, expr.pos)
                    }
                }
            expect(TokenKind.SEMICOLON, "';' after for initializer")
            val condition = if (check(TokenKind.SEMICOLON)) null else parseExpression(depth + 1)
            expect(TokenKind.SEMICOLON, "';' after for condition")
            val step = if (check(TokenKind.RPAREN)) null else parseExpression(depth + 1)
            expect(TokenKind.RPAREN, "')' after for clauses")
            val body = parseStatement(depth + 1)
            return Stmt.For(init, condition, step, body, keyword.pos)
        }

        private fun parseWhile(depth: Int): Stmt.While {
            val keyword = expect(TokenKind.WHILE, "'while'")
            expect(TokenKind.LPAREN, "'(' after while")
            val condition = parseExpression(depth + 1)
            expect(TokenKind.RPAREN, "')' after while condition")
            val body = parseStatement(depth + 1)
            return Stmt.While(condition, body, keyword.pos)
        }

        private fun parseFunctionDecl(depth: Int): Stmt.FunctionDecl {
            val keyword = expect(TokenKind.FUNCTION, "'function'")
            val name = expectIdentifier("function name")
            val params = parseParams()
            val body = parseFunctionBody(depth)
            return Stmt.FunctionDecl(name, params, body, keyword.pos)
        }

        private fun parseParams(): List<String> {
            expect(TokenKind.LPAREN, "'(' before parameter list")
            val params = ArrayList<String>()
            if (!check(TokenKind.RPAREN)) {
                while (true) {
                    params.add(expectIdentifier("parameter name"))
                    if (match(TokenKind.COMMA) == null) break
                }
            }
            expect(TokenKind.RPAREN, "')' after parameter list")
            return params
        }

        private fun parseFunctionBody(depth: Int): List<Stmt> {
            expect(TokenKind.LBRACE, "'{' before function body")
            val statements = ArrayList<Stmt>()
            while (!check(TokenKind.RBRACE) && !check(TokenKind.EOF)) {
                statements.add(parseStatement(depth + 1))
            }
            expect(TokenKind.RBRACE, "'}' to close function body")
            return statements
        }

        private fun expectIdentifier(what: String): String {
            val token = peek()
            if (token.kind != TokenKind.IDENT) {
                fail("expected $what but found '${token.text}' (${token.kind})")
            }
            advance()
            return token.text
        }

        fun parseExpression(depth: Int): Expr {
            enter(depth, peek())
            return parseAssignment(depth)
        }

        private fun parseAssignment(depth: Int): Expr {
            val left = parseConditional(depth + 1)
            val token = peek()
            return when (token.kind) {
                TokenKind.ASSIGN -> {
                    advance()
                    requireAssignable(left, token)
                    val value = parseAssignment(depth + 1)
                    Expr.Assign(left, value, token.pos)
                }
                TokenKind.PLUS_ASSIGN, TokenKind.MINUS_ASSIGN, TokenKind.STAR_ASSIGN,
                TokenKind.SLASH_ASSIGN, TokenKind.PERCENT_ASSIGN,
                -> {
                    advance()
                    requireAssignable(left, token)
                    val op =
                        when (token.kind) {
                            TokenKind.PLUS_ASSIGN -> CompoundOp.ADD
                            TokenKind.MINUS_ASSIGN -> CompoundOp.SUB
                            TokenKind.STAR_ASSIGN -> CompoundOp.MUL
                            TokenKind.SLASH_ASSIGN -> CompoundOp.DIV
                            else -> CompoundOp.MOD
                        }
                    val value = parseAssignment(depth + 1)
                    Expr.CompoundAssign(op, left, value, token.pos)
                }
                else -> left
            }
        }

        private fun requireAssignable(
            target: Expr,
            at: Token,
        ) {
            if (target !is Expr.Ident && target !is Expr.Member && target !is Expr.Index) {
                fail("invalid assignment target", at)
            }
        }

        private fun parseConditional(depth: Int): Expr {
            val condition = parseOr(depth + 1)
            if (match(TokenKind.QUESTION) == null) return condition
            val thenExpr = parseAssignment(depth + 1)
            expect(TokenKind.COLON, "':' in ternary expression")
            val elseExpr = parseAssignment(depth + 1)
            return Expr.Conditional(condition, thenExpr, elseExpr, condition.pos)
        }

        private fun parseOr(depth: Int): Expr {
            var left = parseAnd(depth + 1)
            while (check(TokenKind.OR)) {
                val op = advance()
                val right = parseAnd(depth + 1)
                left = Expr.Binary(BinaryOp.OR, left, right, op.pos)
            }
            return left
        }

        private fun parseAnd(depth: Int): Expr {
            var left = parseEquality(depth + 1)
            while (check(TokenKind.AND)) {
                val op = advance()
                val right = parseEquality(depth + 1)
                left = Expr.Binary(BinaryOp.AND, left, right, op.pos)
            }
            return left
        }

        private fun parseEquality(depth: Int): Expr {
            var left = parseComparison(depth + 1)
            while (check(TokenKind.EQ) || check(TokenKind.NEQ)) {
                val op = advance()
                val right = parseComparison(depth + 1)
                left =
                    Expr.Binary(
                        if (op.kind == TokenKind.EQ) BinaryOp.EQ else BinaryOp.NEQ,
                        left,
                        right,
                        op.pos,
                    )
            }
            return left
        }

        private fun parseComparison(depth: Int): Expr {
            var left = parseAdditive(depth + 1)
            while (true) {
                val opKind =
                    when (peek().kind) {
                        TokenKind.LT -> BinaryOp.LT
                        TokenKind.LTE -> BinaryOp.LTE
                        TokenKind.GT -> BinaryOp.GT
                        TokenKind.GTE -> BinaryOp.GTE
                        else -> return left
                    }
                val op = advance()
                val right = parseAdditive(depth + 1)
                left = Expr.Binary(opKind, left, right, op.pos)
            }
        }

        private fun parseAdditive(depth: Int): Expr {
            var left = parseMultiplicative(depth + 1)
            while (check(TokenKind.PLUS) || check(TokenKind.MINUS)) {
                val op = advance()
                val right = parseMultiplicative(depth + 1)
                left =
                    Expr.Binary(
                        if (op.kind == TokenKind.PLUS) BinaryOp.ADD else BinaryOp.SUB,
                        left,
                        right,
                        op.pos,
                    )
            }
            return left
        }

        private fun parseMultiplicative(depth: Int): Expr {
            var left = parseUnary(depth + 1)
            while (true) {
                val opKind =
                    when (peek().kind) {
                        TokenKind.STAR -> BinaryOp.MUL
                        TokenKind.SLASH -> BinaryOp.DIV
                        TokenKind.PERCENT -> BinaryOp.MOD
                        else -> return left
                    }
                val op = advance()
                val right = parseUnary(depth + 1)
                left = Expr.Binary(opKind, left, right, op.pos)
            }
        }

        private fun parseUnary(depth: Int): Expr {
            val token = peek()
            return when (token.kind) {
                TokenKind.MINUS -> {
                    advance()
                    Expr.Unary(UnaryOp.NEGATE, parseUnary(depth + 1), token.pos)
                }
                TokenKind.PLUS -> {
                    advance()
                    Expr.Unary(UnaryOp.PLUS, parseUnary(depth + 1), token.pos)
                }
                TokenKind.NOT -> {
                    advance()
                    Expr.Unary(UnaryOp.NOT, parseUnary(depth + 1), token.pos)
                }
                TokenKind.INC, TokenKind.DEC -> {
                    advance()
                    val target = parseUnary(depth + 1)
                    requireAssignable(target, token)
                    Expr.IncDec(
                        target,
                        if (token.kind == TokenKind.INC) 1.0 else -1.0,
                        prefix = true,
                        token.pos,
                    )
                }
                else -> parsePostfix(depth + 1)
            }
        }

        private fun parsePostfix(depth: Int): Expr {
            var expr = parsePrimary(depth + 1)
            while (true) {
                val token = peek()
                expr =
                    when (token.kind) {
                        TokenKind.LPAREN -> {
                            advance()
                            val args = ArrayList<Expr>()
                            if (!check(TokenKind.RPAREN)) {
                                while (true) {
                                    args.add(parseAssignment(depth + 1))
                                    if (match(TokenKind.COMMA) == null) break
                                }
                            }
                            expect(TokenKind.RPAREN, "')' after arguments")
                            Expr.Call(expr, args, token.pos)
                        }
                        TokenKind.DOT -> {
                            advance()
                            val name = expectIdentifier("member name after '.'")
                            Expr.Member(expr, name, token.pos)
                        }
                        TokenKind.LBRACKET -> {
                            advance()
                            val index = parseExpression(depth + 1)
                            expect(TokenKind.RBRACKET, "']' after index")
                            Expr.Index(expr, index, token.pos)
                        }
                        TokenKind.INC, TokenKind.DEC -> {
                            advance()
                            requireAssignable(expr, token)
                            Expr.IncDec(
                                expr,
                                if (token.kind == TokenKind.INC) 1.0 else -1.0,
                                prefix = false,
                                token.pos,
                            )
                        }
                        else -> return expr
                    }
            }
        }

        private fun parsePrimary(depth: Int): Expr {
            val token = advance()
            return when (token.kind) {
                TokenKind.NUMBER -> Expr.NumLit(token.number ?: 0.0, token.pos)
                TokenKind.STRING -> Expr.StrLit(token.string ?: token.text, token.pos)
                TokenKind.TRUE -> Expr.BoolLit(true, token.pos)
                TokenKind.FALSE -> Expr.BoolLit(false, token.pos)
                TokenKind.NULL -> Expr.NullLit(token.pos)
                TokenKind.IDENT -> {
                    if (check(TokenKind.ARROW)) {
                        // Single-parameter arrow: x => expr
                        advance()
                        parseArrowBody(listOf(token.text), token, depth)
                    } else {
                        Expr.Ident(token.text, token.pos)
                    }
                }
                TokenKind.FUNCTION -> {
                    val params = parseParams()
                    val body = parseFunctionBody(depth)
                    Expr.FunctionExpr(params, body, token.pos)
                }
                TokenKind.LPAREN -> parseParenthesizedOrArrow(token, depth)
                TokenKind.LBRACKET -> {
                    val items = ArrayList<Expr>()
                    if (!check(TokenKind.RBRACKET)) {
                        while (true) {
                            items.add(parseAssignment(depth + 1))
                            if (match(TokenKind.COMMA) == null) break
                            if (check(TokenKind.RBRACKET)) break // trailing comma
                        }
                    }
                    expect(TokenKind.RBRACKET, "']' after array literal")
                    Expr.ArrayLit(items, token.pos)
                }
                TokenKind.LBRACE -> {
                    val entries = ArrayList<Pair<String, Expr>>()
                    if (!check(TokenKind.RBRACE)) {
                        while (true) {
                            val keyToken = peek()
                            val key =
                                when (keyToken.kind) {
                                    TokenKind.IDENT -> {
                                        advance()
                                        keyToken.text
                                    }
                                    TokenKind.STRING -> {
                                        advance()
                                        keyToken.string ?: keyToken.text
                                    }
                                    else -> fail("expected object key but found '${keyToken.text}'")
                                }
                            expect(TokenKind.COLON, "':' after object key")
                            val value = parseAssignment(depth + 1)
                            entries.add(key to value)
                            if (match(TokenKind.COMMA) == null) break
                            if (check(TokenKind.RBRACE)) break // trailing comma
                        }
                    }
                    expect(TokenKind.RBRACE, "'}' after object literal")
                    Expr.ObjectLit(entries, token.pos)
                }
                else -> fail("unexpected token '${token.text}' (${token.kind})", token)
            }
        }

        private fun parseParenthesizedOrArrow(
            open: Token,
            depth: Int,
        ): Expr {
            // Look ahead for "(a, b) =>" without committing.
            val saved = index
            val params = ArrayList<String>()
            var isArrow = true
            if (check(TokenKind.RPAREN)) {
                advance()
            } else {
                while (true) {
                    if (!check(TokenKind.IDENT)) {
                        isArrow = false
                        break
                    }
                    params.add(advance().text)
                    if (match(TokenKind.COMMA) == null) break
                }
                if (isArrow) {
                    if (check(TokenKind.RPAREN)) advance() else isArrow = false
                }
            }
            if (isArrow && check(TokenKind.ARROW)) {
                advance()
                return parseArrowBody(params, open, depth)
            }
            index = saved
            val expr = parseExpression(depth + 1)
            expect(TokenKind.RPAREN, "')' after expression")
            return expr
        }

        private fun parseArrowBody(
            params: List<String>,
            at: Token,
            depth: Int,
        ): Expr =
            if (check(TokenKind.LBRACE)) {
                val body = parseFunctionBody(depth)
                Expr.FunctionExpr(params, body, at.pos)
            } else {
                val expr = parseAssignment(depth + 1)
                Expr.FunctionExpr(
                    params,
                    listOf(Stmt.Return(expr, expr.pos)),
                    at.pos,
                )
            }
    }
}
