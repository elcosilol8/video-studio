package com.rotalex.videostudio.core.engine.plugins

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Minimal Wasm binary builder for tests. */
private class WasmBuilder {
    private val sections = ArrayList<ByteArray>()

    fun section(
        id: Int,
        payload: ByteArray,
    ): WasmBuilder {
        sections.add(byteArrayOf(id.toByte()) + lebU(payload.size.toLong()) + payload)
        return this
    }

    fun build(): ByteArray {
        var out = byteArrayOf(0, 0x61, 0x73, 0x6D, 1, 0, 0, 0)
        for (section in sections) out += section
        return out
    }

    companion object {
        fun lebU(value: Long): ByteArray {
            val out = ArrayList<Byte>()
            var v = value
            do {
                var byte = (v and 0x7F).toInt()
                v = v ushr 7
                if (v != 0L) byte = byte or 0x80
                out.add(byte.toByte())
            } while (v != 0L)
            return out.toByteArray()
        }

        fun lebS(value: Long): ByteArray {
            val out = ArrayList<Byte>()
            var v = value
            var more = true
            while (more) {
                var byte = (v and 0x7F).toInt()
                v = v shr 7
                val signBit = byte and 0x40 != 0
                if ((v == 0L && !signBit) || (v == -1L && signBit)) {
                    more = false
                } else {
                    byte = byte or 0x80
                }
                out.add(byte.toByte())
            }
            return out.toByteArray()
        }

        fun vec(items: List<ByteArray>): ByteArray {
            var out = lebU(items.size.toLong())
            for (item in items) out += item
            return out
        }

        fun name(text: String): ByteArray {
            val bytes = text.encodeToByteArray()
            return lebU(bytes.size.toLong()) + bytes
        }

        fun funcType(
            params: List<Int>,
            results: List<Int>,
        ): ByteArray =
            byteArrayOf(0x60) + lebU(params.size.toLong()) +
                params.map { it.toByte() }.toByteArray() +
                lebU(results.size.toLong()) +
                results.map { it.toByte() }.toByteArray()

        fun body(
            locals: List<Int>,
            code: ByteArray,
        ): ByteArray {
            val localDecls =
                if (locals.isEmpty()) {
                    lebU(0)
                } else {
                    // One group per local for simplicity.
                    var out = lebU(locals.size.toLong())
                    for (type in locals) out += lebU(1) + byteArrayOf(type.toByte())
                    out
                }
            val content = localDecls + code + byteArrayOf(0x0B)
            return lebU(content.size.toLong()) + content
        }

        fun export(
            name: String,
            kind: Int,
            index: Int,
        ): ByteArray = name(name) + byteArrayOf(kind.toByte()) + lebU(index.toLong())

        const val I32: Int = 0x7F
        const val I64: Int = 0x7E
        const val F32: Int = 0x7D
        const val F64: Int = 0x7C
    }
}

private fun List<Byte>.toByteArray(): ByteArray {
    val out = ByteArray(size)
    for (i in indices) out[i] = this[i]
    return out
}

/** Builds a one-function module exporting `run`. */
private fun singleFunctionModule(
    params: List<Int>,
    results: List<Int>,
    locals: List<Int>,
    code: ByteArray,
    extra: WasmBuilder.() -> Unit = {},
): ByteArray {
    val builder = WasmBuilder()
    builder.section(1, WasmBuilder.vec(listOf(WasmBuilder.funcType(params, results))))
    builder.extra()
    builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
    builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 0))))
    builder.section(10, WasmBuilder.vec(listOf(WasmBuilder.body(locals, code))))
    return builder.build()
}

private fun runI32(
    module: ByteArray,
    args: List<WasmValue>,
    fuel: Long = 1_000_000L,
    host: Map<String, WasmHostFunction> = emptyMap(),
): List<WasmValue> {
    val parsed = WasmParser().parse(module)
    val errors = WasmValidator().validate(parsed)
    assertTrue(errors.isEmpty(), errors.toString())
    return WasmInterpreter(fuelLimit = fuel).instantiate(parsed, host).call("run", args)
}

class WasmParserTest {
    @Test
    fun `parses add module structure`() {
        val module =
            singleFunctionModule(
                listOf(WasmBuilder.I32, WasmBuilder.I32),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x20, 0x00, 0x20, 0x01, 0x6A),
            )
        val parsed = WasmParser().parse(module)
        assertEquals(1, parsed.types.size)
        assertEquals(1, parsed.functionCount)
        assertEquals(0, parsed.exportedFunction("run"))
        assertEquals(3, parsed.code[0].instructions.size)
        assertEquals(WasmOp.I32_ADD, parsed.code[0].instructions[2].op)
    }

    @Test
    fun `rejects bad magic and version`() {
        assertThrows(WasmParseException::class.java) {
            WasmParser().parse(byteArrayOf(1, 2, 3, 4, 1, 0, 0, 0))
        }
        assertThrows(WasmParseException::class.java) {
            WasmParser().parse(byteArrayOf(0, 0x61, 0x73, 0x6D, 2, 0, 0, 0))
        }
    }

    @Test
    fun `rejects out of order and table sections`() {
        val builder = WasmBuilder()
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(1, WasmBuilder.vec(emptyList()))
        assertThrows(WasmParseException::class.java) { WasmParser().parse(builder.build()) }

        val tables = WasmBuilder()
        tables.section(4, WasmBuilder.vec(listOf(byteArrayOf(0x70, 0x00, 0x01))))
        assertThrows(WasmParseException::class.java) { WasmParser().parse(tables.build()) }
    }

    @Test
    fun `rejects truncated module and unknown opcode`() {
        val module =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x41, 0x2A),
            )
        assertThrows(WasmParseException::class.java) {
            WasmParser().parse(module.copyOf(module.size - 2))
        }
        val badOpcode =
            singleFunctionModule(
                emptyList(),
                emptyList(),
                emptyList(),
                byteArrayOf(0x06), // not in subset
            )
        assertThrows(WasmParseException::class.java) { WasmParser().parse(badOpcode) }
    }

    @Test
    fun `custom sections are recorded and skipped`() {
        val builder = WasmBuilder()
        builder.section(0, WasmBuilder.name("producers") + byteArrayOf(1, 2, 3))
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), listOf(WasmBuilder.I32))),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 0))))
        builder.section(
            10,
            WasmBuilder.vec(
                listOf(WasmBuilder.body(emptyList(), byteArrayOf(0x41, 0x07))),
            ),
        )
        val parsed = WasmParser().parse(builder.build())
        assertEquals(listOf("producers"), parsed.customSections)
        assertEquals(
            listOf(WasmValue.I32(7)),
            WasmInterpreter().instantiate(parsed).call("run", emptyList()),
        )
    }

    @Test
    fun `leb constants decode signed values`() {
        val code =
            byteArrayOf(0x41) + WasmBuilder.lebS(-123456L) +
                byteArrayOf(0x41) + WasmBuilder.lebS(123456L) + byteArrayOf(0x6A)
        val module =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                code,
            )
        assertEquals(listOf(WasmValue.I32(0)), runI32(module, emptyList()))
    }
}

class WasmInterpreterTest {
    @Test
    fun `add and multiply`() {
        val add =
            singleFunctionModule(
                listOf(WasmBuilder.I32, WasmBuilder.I32),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x20, 0x00, 0x20, 0x01, 0x6A),
            )
        assertEquals(
            listOf(WasmValue.I32(42)),
            runI32(add, listOf(WasmValue.I32(19), WasmValue.I32(23))),
        )
    }

    @Test
    fun `fibonacci recursion with if else`() {
        // run(n): if n < 2 then n else run(n-1) + run(n-2)
        val code =
            byteArrayOf(
                0x20,
                0x00,
                0x41,
                0x02,
                0x48, // local.get 0; i32.const 2; i32.lt_s
                0x04,
                0x7F, // if (result i32)
                0x20,
                0x00,
                0x05, // else
                0x20,
                0x00,
                0x41,
                0x01,
                0x6B,
                0x10,
                0x00, // run(n-1)
                0x20,
                0x00,
                0x41,
                0x02,
                0x6B,
                0x10,
                0x00, // run(n-2)
                0x6A,
                0x0B, // end if
            )
        val module =
            singleFunctionModule(
                listOf(WasmBuilder.I32),
                listOf(WasmBuilder.I32),
                emptyList(),
                code,
            )
        assertEquals(listOf(WasmValue.I32(55)), runI32(module, listOf(WasmValue.I32(10))))
        assertEquals(listOf(WasmValue.I32(0)), runI32(module, listOf(WasmValue.I32(0))))
        assertEquals(listOf(WasmValue.I32(1)), runI32(module, listOf(WasmValue.I32(1))))
    }

    @Test
    fun `loop sums with br_if`() {
        // locals: acc(1), i(2); while i < n: i += 1; acc += i
        val code =
            byteArrayOf(
                0x03,
                0x40, // loop
                0x20,
                0x02,
                0x20,
                0x00,
                0x4A, // i > n? use gt_s... careful below
                0x0D,
                0x01, // br_if 1 would need enclosing block; replaced in module below
                0x0B,
                0x20,
                0x01,
            )
        // Build properly: block { loop { br_if 1 (i >= n); i+=1; acc+=i; br 0 } } acc
        val proper =
            byteArrayOf(
                0x02,
                0x40, // block
                0x03,
                0x40, // loop
                0x20,
                0x02,
                0x20,
                0x00,
                0x4E, // i >= n (ge_s)
                0x0D,
                0x01, // br_if 1 (exit block)
                0x20,
                0x02,
                0x41,
                0x01,
                0x6A,
                0x21,
                0x02, // i += 1
                0x20,
                0x01,
                0x20,
                0x02,
                0x6A,
                0x21,
                0x01, // acc += i
                0x0C,
                0x00, // br 0 (loop)
                0x0B, // end loop
                0x0B, // end block
                0x20,
                0x01, // acc
            )
        assertTrue(code.isNotEmpty())
        val module =
            singleFunctionModule(
                listOf(WasmBuilder.I32),
                listOf(WasmBuilder.I32),
                listOf(WasmBuilder.I32, WasmBuilder.I32),
                proper,
            )
        assertEquals(listOf(WasmValue.I32(5050)), runI32(module, listOf(WasmValue.I32(100))))
        assertEquals(listOf(WasmValue.I32(0)), runI32(module, listOf(WasmValue.I32(0))))
    }

    @Test
    fun `memory store load and data segment`() {
        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), listOf(WasmBuilder.I32))),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(5, WasmBuilder.vec(listOf(byteArrayOf(0x00, 0x01)))) // memory min 1
        builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 0))))
        // i32.const 16; i32.const 0x12345678-ish (42); i32.store; load data at 0; add
        val code =
            byteArrayOf(
                0x41,
                0x10,
                0x41,
                0x2A,
                0x36,
                0x02,
                0x00, // store 42 at 16
                0x41,
                0x10,
                0x28,
                0x02,
                0x00, // load from 16
                0x41,
                0x00,
                0x2C,
                0x00,
                0x00, // load8_u from 0 (data segment byte)
                0x6A,
            )
        builder.section(10, WasmBuilder.vec(listOf(WasmBuilder.body(emptyList(), code))))
        builder.section(
            11,
            WasmBuilder.vec(
                listOf(
                    byteArrayOf(0x00, 0x41, 0x00, 0x0B) + // active, offset i32.const 0
                        WasmBuilder.lebU(1) + byteArrayOf(8),
                ),
            ),
        )
        assertEquals(listOf(WasmValue.I32(50)), runI32(builder.build(), emptyList()))
    }

    @Test
    fun `memory grow and size`() {
        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), listOf(WasmBuilder.I32))),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(5, WasmBuilder.vec(listOf(byteArrayOf(0x01, 0x01, 0x04))))
        builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 0))))
        val code =
            byteArrayOf(
                0x41,
                0x02,
                0x40,
                0x00, // grow by 2 -> old pages (1)
                0x1A, // drop
                0x3F,
                0x00, // memory.size -> 3
            )
        builder.section(10, WasmBuilder.vec(listOf(WasmBuilder.body(emptyList(), code))))
        assertEquals(listOf(WasmValue.I32(3)), runI32(builder.build(), emptyList()))
    }

    @Test
    fun `global counter`() {
        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), listOf(WasmBuilder.I32))),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(
            6,
            WasmBuilder.vec(
                listOf(
                    byteArrayOf(WasmBuilder.I32.toByte(), 0x01, 0x41, 0xE4.toByte(), 0x00, 0x0B),
                ),
            ),
        )
        builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 0))))
        val code =
            byteArrayOf(
                0x23,
                0x00,
                0x41,
                0x01,
                0x6A,
                0x24,
                0x00, // global += 1
                0x23,
                0x00,
            )
        builder.section(10, WasmBuilder.vec(listOf(WasmBuilder.body(emptyList(), code))))
        val parsed = WasmParser().parse(builder.build())
        val instance = WasmInterpreter().instantiate(parsed)
        assertEquals(listOf(WasmValue.I32(101)), instance.call("run", emptyList()))
        assertEquals(listOf(WasmValue.I32(102)), instance.call("run", emptyList()))
    }

    @Test
    fun `host import dispatch`() {
        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(
                    WasmBuilder.funcType(
                        listOf(WasmBuilder.I32),
                        listOf(WasmBuilder.I32),
                    ),
                ),
            ),
        )
        builder.section(
            2,
            WasmBuilder.vec(
                listOf(
                    WasmBuilder.name("env") + WasmBuilder.name("inc") +
                        byteArrayOf(0x00, 0x00),
                ),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 1))))
        val code = byteArrayOf(0x20, 0x00, 0x10, 0x00, 0x10, 0x00) // inc(inc(n))
        builder.section(10, WasmBuilder.vec(listOf(WasmBuilder.body(emptyList(), code))))
        val host =
            mapOf(
                "env.inc" to
                    WasmHostFunction(
                        WasmFuncType(listOf(WasmValueType.I32), listOf(WasmValueType.I32)),
                        Capability.DETERMINISTIC_MATH,
                    ) { args ->
                        listOf(WasmValue.I32((args[0] as WasmValue.I32).value + 1))
                    },
            )
        assertEquals(
            listOf(WasmValue.I32(42)),
            runI32(builder.build(), listOf(WasmValue.I32(40)), host = host),
        )
    }

    @Test
    fun `missing import traps at instantiation`() {
        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), emptyList())),
            ),
        )
        builder.section(
            2,
            WasmBuilder.vec(
                listOf(
                    WasmBuilder.name("env") + WasmBuilder.name("nope") +
                        byteArrayOf(0x00, 0x00),
                ),
            ),
        )
        val parsed = WasmParser().parse(builder.build())
        val error =
            assertThrows(WasmTrapException::class.java) {
                WasmInterpreter().instantiate(parsed)
            }
        assertEquals(WasmTrapKind.MISSING_IMPORT, error.kind)
    }

    @Test
    fun `traps divide by zero unreachable and oob`() {
        val divZero =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x41, 0x01, 0x41, 0x00, 0x6D),
            )
        var error =
            assertThrows(WasmTrapException::class.java) {
                runI32(divZero, emptyList())
            }
        assertEquals(WasmTrapKind.DIVIDE_BY_ZERO, error.kind)

        val unreachable =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x00),
            )
        error =
            assertThrows(WasmTrapException::class.java) {
                runI32(unreachable, emptyList())
            }
        assertEquals(WasmTrapKind.UNREACHABLE, error.kind)

        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), listOf(WasmBuilder.I32))),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(5, WasmBuilder.vec(listOf(byteArrayOf(0x00, 0x01))))
        builder.section(7, WasmBuilder.vec(listOf(WasmBuilder.export("run", 0, 0))))
        val oob =
            byteArrayOf(0x41) + WasmBuilder.lebS(70000L) +
                byteArrayOf(0x28, 0x02, 0x00)
        builder.section(10, WasmBuilder.vec(listOf(WasmBuilder.body(emptyList(), oob))))
        error =
            assertThrows(WasmTrapException::class.java) {
                runI32(builder.build(), emptyList())
            }
        assertEquals(WasmTrapKind.OUT_OF_BOUNDS_MEMORY, error.kind)
    }

    @Test
    fun `fuel limits infinite loop`() {
        val loop =
            singleFunctionModule(
                emptyList(),
                emptyList(),
                emptyList(),
                byteArrayOf(0x03, 0x40, 0x0C, 0x00, 0x0B), // loop { br 0 }
            )
        val error =
            assertThrows(WasmTrapException::class.java) {
                runI32(loop, emptyList(), fuel = 1_000L)
            }
        assertEquals(WasmTrapKind.FUEL_EXHAUSTED, error.kind)
    }

    @Test
    fun `float arithmetic and conversions`() {
        // f64: (1.5 + 2.25) * 2 -> trunc to i32 = 7
        val code =
            byteArrayOf(0x44) + doubleBytes(1.5) +
                byteArrayOf(0x44) + doubleBytes(2.25) +
                byteArrayOf(0xA0.toByte(), 0x44) + doubleBytes(2.0) +
                byteArrayOf(0xA2.toByte(), 0xAA.toByte()) // f64.mul; i32.trunc_f64_s
        val module =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                code,
            )
        assertEquals(listOf(WasmValue.I32(7)), runI32(module, emptyList()))

        val nanTrunc =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x44) + doubleBytes(Double.NaN) + byteArrayOf(0xAA.toByte()),
            )
        val error =
            assertThrows(WasmTrapException::class.java) {
                runI32(nanTrunc, emptyList())
            }
        assertEquals(WasmTrapKind.INVALID_CONVERSION, error.kind)
    }

    @Test
    fun `i64 arithmetic and select and br_table`() {
        val i64 =
            singleFunctionModule(
                listOf(WasmBuilder.I64),
                listOf(WasmBuilder.I64),
                emptyList(),
                byteArrayOf(0x20, 0x00, 0x42, 0x02, 0x7E), // n * 2 (i64.mul)
            )
        assertEquals(
            listOf(WasmValue.I64(84L)),
            runI32(i64, listOf(WasmValue.I64(42L))),
        )

        // br_table: switch(n) {0: 10, 1: 20, default: 30}
        val switch =
            byteArrayOf(
                0x02,
                0x7F, // block (result i32) outer
                0x02,
                0x40, // block b2
                0x02,
                0x40, // block b1
                0x02,
                0x40, // block b0
                0x20,
                0x00,
                0x0E,
                0x02,
                0x00,
                0x01,
                0x02, // br_table 0 1 default 2
                0x0B, // end b0
                0x41,
                0x0A,
                0x0C,
                0x02, // 10; br outer
                0x0B, // end b1
                0x41,
                0x14,
                0x0C,
                0x01, // 20; br outer
                0x0B, // end b2
                0x41,
                0x1E, // 30
                0x0B, // end outer
            )
        val module =
            singleFunctionModule(
                listOf(WasmBuilder.I32),
                listOf(WasmBuilder.I32),
                emptyList(),
                switch,
            )
        assertEquals(listOf(WasmValue.I32(10)), runI32(module, listOf(WasmValue.I32(0))))
        assertEquals(listOf(WasmValue.I32(20)), runI32(module, listOf(WasmValue.I32(1))))
        assertEquals(listOf(WasmValue.I32(30)), runI32(module, listOf(WasmValue.I32(9))))
    }

    private fun doubleBytes(value: Double): ByteArray {
        val bits = value.toRawBits()
        return ByteArray(8) { i -> (bits ushr (8 * i)).toByte() }
    }
}

class WasmValidatorTest {
    @Test
    fun `rejects type mismatch`() {
        // i64.add on i32 operands
        val module =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I64),
                emptyList(),
                byteArrayOf(0x41, 0x01, 0x41, 0x02, 0x7C),
            )
        val errors = WasmValidator().validate(WasmParser().parse(module))
        assertTrue(errors.isNotEmpty())
    }

    @Test
    fun `rejects stack underflow and bad local and bad branch`() {
        val underflow =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x6A), // i32.add with empty stack
            )
        assertTrue(
            WasmValidator().validate(WasmParser().parse(underflow)).isNotEmpty(),
        )
        val badLocal =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x20, 0x05),
            )
        assertTrue(WasmValidator().validate(WasmParser().parse(badLocal)).isNotEmpty())
        val badBranch =
            singleFunctionModule(
                emptyList(),
                emptyList(),
                emptyList(),
                byteArrayOf(0x0C, 0x05),
            )
        assertTrue(
            WasmValidator().validate(WasmParser().parse(badBranch)).isNotEmpty(),
        )
    }

    @Test
    fun `rejects duplicate exports and count mismatch`() {
        val builder = WasmBuilder()
        builder.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), emptyList())),
            ),
        )
        builder.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        builder.section(
            7,
            WasmBuilder.vec(
                listOf(
                    WasmBuilder.export("run", 0, 0),
                    WasmBuilder.export("run", 0, 0),
                ),
            ),
        )
        builder.section(
            10,
            WasmBuilder.vec(listOf(WasmBuilder.body(emptyList(), byteArrayOf()))),
        )
        val errors = WasmValidator().validate(WasmParser().parse(builder.build()))
        assertTrue(errors.any { it.message.contains("duplicate") })

        val noCode = WasmBuilder()
        noCode.section(
            1,
            WasmBuilder.vec(
                listOf(WasmBuilder.funcType(emptyList(), emptyList())),
            ),
        )
        noCode.section(3, WasmBuilder.vec(listOf(WasmBuilder.lebU(0))))
        val mismatch = WasmValidator().validate(WasmParser().parse(noCode.build()))
        assertTrue(mismatch.any { it.message.contains("code count") })
    }

    @Test
    fun `unreachable code is polymorphic`() {
        // unreachable; i32.add  -- valid because stack is polymorphic
        val module =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x00, 0x6A),
            )
        assertTrue(WasmValidator().validate(WasmParser().parse(module)).isEmpty())
    }

    @Test
    fun `memory op without memory rejected`() {
        val module =
            singleFunctionModule(
                emptyList(),
                listOf(WasmBuilder.I32),
                emptyList(),
                byteArrayOf(0x41, 0x00, 0x28, 0x02, 0x00),
            )
        val errors = WasmValidator().validate(WasmParser().parse(module))
        assertTrue(errors.any { it.message.contains("without memory") })
        assertFalse(errors.isEmpty())
    }
}
