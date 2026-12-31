package com.rotalex.videostudio.core.engine.script

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ScriptLexerParserTest {
    @Test
    fun `lexes numbers strings identifiers and operators`() {
        val tokens = ScriptLexer().tokenize("let x = 1.5e2 + 0xFF; // comment\nx += 'a\\n';")
        val kinds = tokens.map { it.kind }
        assertEquals(TokenKind.LET, kinds[0])
        assertEquals(TokenKind.IDENT, kinds[1])
        assertEquals(150.0, tokens[3].number)
        assertEquals(255.0, tokens[5].number)
        assertTrue(TokenKind.PLUS_ASSIGN in kinds)
        assertEquals("a\n", tokens.first { it.kind == TokenKind.STRING }.string)
        assertEquals(TokenKind.EOF, kinds.last())
        assertEquals(2, tokens.first { it.kind == TokenKind.PLUS_ASSIGN }.pos.line)
    }

    @Test
    fun `block comments and whitespace are skipped`() {
        val tokens = ScriptLexer().tokenize("/* multi\nline */ let /*x*/ y = 1;")
        assertEquals(TokenKind.LET, tokens[0].kind)
        assertEquals(2, tokens[0].pos.line)
        assertThrows(ScriptException::class.java) {
            ScriptLexer().tokenize("/* never closed")
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "let x = 'unterminated;",
            "let x = 1 @ 2;",
            "let x = 0x;",
            "let s = 'bad\\q';",
            "let n = 1e;",
        ],
    )
    fun `lexer rejects malformed input with position`(source: String) {
        val error =
            assertThrows(ScriptException::class.java) {
                ScriptLexer().tokenize(source)
            }
        assertEquals("lex", error.phase)
        assertTrue(error.message!!.contains("at 1:"), error.message)
    }

    @Test
    fun `lexer limits fail as limit phase`() {
        val error =
            assertThrows(ScriptException::class.java) {
                ScriptLexer(maxSourceChars = 4).tokenize("let longer = 1;")
            }
        assertEquals("limit", error.phase)
        assertThrows(ScriptException::class.java) {
            ScriptLexer(maxTokens = 3).tokenize("let a = 1; let b = 2;")
        }
    }

    @Test
    fun `parses declarations control flow and functions`() {
        val program =
            ScriptParser().parse(
                """
                const limit = 10;
                function sum(n) {
                  let total = 0;
                  for (let i = 0; i < n; i++) {
                    if (i % 2 == 0) { continue; }
                    total += i;
                  }
                  while (total > limit) { total -= 1; }
                  return total;
                }
                let result = sum(5);
                """.trimIndent(),
            )
        assertEquals(listOf("sum"), program.topLevelFunctions())
        assertFalse(program.hasDrawFunction())
        assertTrue(program.nodeCount() > 20)
        assertTrue(ScriptStaticCheck.check(program).isEmpty())
    }

    @Test
    fun `operator precedence shapes the tree`() {
        val program = ScriptParser().parse("let x = 1 + 2 * 3 == 7 && !false;")
        val declare = program.statements.single() as Stmt.Declare
        val and = declare.initializer as Expr.Binary
        assertEquals(BinaryOp.AND, and.op)
        val eq = and.left as Expr.Binary
        assertEquals(BinaryOp.EQ, eq.op)
        val add = eq.left as Expr.Binary
        assertEquals(BinaryOp.ADD, add.op)
        assertEquals(BinaryOp.MUL, (add.right as Expr.Binary).op)
    }

    @Test
    fun `arrow functions and literals parse`() {
        val program =
            ScriptParser().parse(
                """
                let double = x => x * 2;
                let add = (a, b) => { return a + b; };
                let values = [1, 2, 3,];
                let config = {width: 1080, "height": 1920};
                let picked = values[1] > 1 ? config.width : 0;
                """.trimIndent(),
            )
        assertTrue(ScriptStaticCheck.check(program).isEmpty())
        assertEquals(5, program.statements.size)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "let = 1;",
            "let x = ;",
            "if true) { }",
            "for (let i = 0 i < 3; i++) {}",
            "function () {}",
            "let x = [1, 2;",
            "let x = {a: 1;",
            "const x;",
            "x + ;",
            "let x = 1 let y = 2;",
        ],
    )
    fun `parser rejects malformed programs`(source: String) {
        val error =
            assertThrows(ScriptException::class.java) {
                ScriptParser().parse(source)
            }
        assertEquals("parse", error.phase, source)
    }

    @Test
    fun `static check flags structural problems`() {
        val cases =
            mapOf(
                "break;" to "outside a loop",
                "continue;" to "outside a loop",
                "let a = 1; let a = 2;" to "duplicate declaration",
                "let eval = 1;" to "forbidden",
                "let x = fetch;" to "forbidden global",
                "let o = {__proto__: 1};" to "forbidden object key",
                "function f(a, a) { return a; }" to "duplicate parameter",
                "let o = {a: 1, a: 2};" to "duplicate object key",
            )
        for ((source, fragment) in cases) {
            val problems = ScriptStaticCheck.check(ScriptParser().parse(source))
            assertTrue(
                problems.any { it.contains(fragment) },
                "$source -> $problems (wanted '$fragment')",
            )
        }
    }

    @Test
    fun `nested scopes may shadow without duplicate errors`() {
        val program =
            ScriptParser().parse(
                "let x = 1; { let x = 2; } function f(x) { let y = x; return y; }",
            )
        assertTrue(ScriptStaticCheck.check(program).isEmpty())
    }

    @Test
    fun `draw function detection`() {
        assertTrue(ScriptParser().parse("function draw() {}").hasDrawFunction())
        assertFalse(ScriptParser().parse("function render() {}").hasDrawFunction())
    }
}
