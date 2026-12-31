package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WasmAdapterTest {
    @Test
    fun `leb128 round trips`() {
        for (value in listOf(0L, 1L, 63L, 64L, 127L, 128L, 300L, 16384L, 1_000_000L, Long.MAX_VALUE)) {
            val encoded = Leb128.encodeUnsigned(value)
            assertEquals(value, Leb128.decodeUnsigned(ByteReader(encoded)))
        }
        for (value in listOf(0L, -1L, 63L, -64L, -65L, 123456L, -123456L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            val encoded = Leb128.encodeSigned(value)
            assertEquals(value, Leb128.decodeSigned(ByteReader(encoded)), "value $value")
        }
        // Known encodings from the spec examples.
        assertTrue(Leb128.encodeUnsigned(624485).contentEquals(byteArrayOf(0xE5.toByte(), 0x8E.toByte(), 0x26)))
        assertTrue(Leb128.encodeSigned(-123456).contentEquals(byteArrayOf(0xC0.toByte(), 0xBB.toByte(), 0x78)))
    }

    private fun addModule(): ByteArray {
        val builder = WasmModuleBuilder()
        val type = builder.type(listOf(WasmValueType.I32, WasmValueType.I32), listOf(WasmValueType.I32))
        val add =
            builder.function(
                type,
                emptyList(),
                WasmAsm.concat(WasmAsm.localGet(0), WasmAsm.localGet(1), WasmAsm.I32_ADD, WasmAsm.END),
            )
        builder.exportFunction("add", add)
        return builder.build()
    }

    @Test
    fun `parse and execute add module`() {
        val bytes = addModule()
        assertTrue(WasmParser.isWasm(bytes))
        val module = (WasmParser.parse(bytes) as LibResult.Ok).value
        assertEquals(1, module.types.size)
        assertEquals(1, module.code.size)
        assertEquals("(i32 i32) -> (i32)", module.exportedFunctionType("add")?.signature())

        val runtime = FakeWasmRuntime()
        val compiled = (runtime.compile(bytes) as LibResult.Ok).value
        val instance = (runtime.instantiate(compiled, WasmHostRegistry()) as LibResult.Ok).value
        val result = instance.call("add", listOf(WasmValue.I32(19), WasmValue.I32(23))) as LibResult.Ok
        assertEquals(listOf(WasmValue.I32(42)), result.value)
        assertTrue(instance.call("missing", emptyList()) is LibResult.Err)
        assertTrue(instance.call("add", listOf(WasmValue.I32(1))) is LibResult.Err)
    }

    @Test
    fun `fibonacci with structured control flow`() {
        // fib(n): iterative with locals a,b,i,tmp
        val builder = WasmModuleBuilder()
        val type = builder.type(listOf(WasmValueType.I32), listOf(WasmValueType.I32))
        // locals: 1=a 2=b 3=i 4=tmp ; a=0 b=1 i=0
        // block { loop { br_if block (i>=n) tmp=a+b; a=b; b=tmp; i++; br loop } } return a
        val code =
            WasmAsm.concat(
                WasmAsm.i32Const(0),
                WasmAsm.localSet(1),
                WasmAsm.i32Const(1),
                WasmAsm.localSet(2),
                WasmAsm.i32Const(0),
                WasmAsm.localSet(3),
                WasmAsm.block(),
                WasmAsm.loop(),
                WasmAsm.localGet(3),
                WasmAsm.localGet(0),
                WasmAsm.I32_GE_S,
                WasmAsm.brIf(1),
                WasmAsm.localGet(1),
                WasmAsm.localGet(2),
                WasmAsm.I32_ADD,
                WasmAsm.localSet(4),
                WasmAsm.localGet(2),
                WasmAsm.localSet(1),
                WasmAsm.localGet(4),
                WasmAsm.localSet(2),
                WasmAsm.localGet(3),
                WasmAsm.i32Const(1),
                WasmAsm.I32_ADD,
                WasmAsm.localSet(3),
                WasmAsm.br(0),
                WasmAsm.END, // loop
                WasmAsm.END, // block
                WasmAsm.localGet(1),
                WasmAsm.END,
            )
        val fib = builder.function(type, List(4) { WasmValueType.I32 }, code)
        builder.exportFunction("fib", fib)
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(builder.build()) as LibResult.Ok).value
        val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value

        fun fibOf(n: Int): Int = ((instance.call("fib", listOf(WasmValue.I32(n))) as LibResult.Ok).value[0] as WasmValue.I32).value
        assertEquals(0, fibOf(0))
        assertEquals(1, fibOf(1))
        assertEquals(55, fibOf(10))
        assertEquals(6765, fibOf(20))
    }

    @Test
    fun `if else and recursion`() {
        val builder = WasmModuleBuilder()
        val type = builder.type(listOf(WasmValueType.I32), listOf(WasmValueType.I32))
        // fact(n) = if n==0 then 1 else n * fact(n-1); function index 0
        val code =
            WasmAsm.concat(
                WasmAsm.localGet(0),
                WasmAsm.I32_EQZ,
                WasmAsm.ifBlock(0x7F), // result i32
                WasmAsm.i32Const(1),
                WasmAsm.ELSE,
                WasmAsm.localGet(0),
                WasmAsm.localGet(0),
                WasmAsm.i32Const(1),
                WasmAsm.I32_SUB,
                WasmAsm.call(0),
                WasmAsm.I32_MUL,
                WasmAsm.END,
                WasmAsm.END,
            )
        val fact = builder.function(type, emptyList(), code)
        builder.exportFunction("fact", fact)
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(builder.build()) as LibResult.Ok).value
        val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value
        val result = instance.call("fact", listOf(WasmValue.I32(6))) as LibResult.Ok
        assertEquals(720, (result.value[0] as WasmValue.I32).value)
    }

    @Test
    fun `host imports and missing import detection`() {
        val builder = WasmModuleBuilder()
        val hostType = builder.type(listOf(WasmValueType.I32), listOf(WasmValueType.I32))
        val imported = builder.importFunction("host", "double_it", hostType)
        val mainType = builder.type(listOf(WasmValueType.I32), listOf(WasmValueType.I32))
        val main =
            builder.function(
                mainType,
                emptyList(),
                WasmAsm.concat(
                    WasmAsm.localGet(0),
                    WasmAsm.call(imported),
                    WasmAsm.i32Const(1),
                    WasmAsm.I32_ADD,
                    WasmAsm.END,
                ),
            )
        builder.exportFunction("main", main)
        val bytes = builder.build()
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(bytes) as LibResult.Ok).value

        assertTrue(runtime.instantiate(module, WasmHostRegistry()) is LibResult.Err)

        val host =
            WasmHostRegistry().register(
                "host",
                "double_it",
                listOf(WasmValueType.I32),
                listOf(WasmValueType.I32),
            ) { args -> listOf(WasmValue.I32((args[0] as WasmValue.I32).value * 2)) }
        val instance = (runtime.instantiate(module, host) as LibResult.Ok).value
        val result = instance.call("main", listOf(WasmValue.I32(20))) as LibResult.Ok
        assertEquals(41, (result.value[0] as WasmValue.I32).value)

        val wrongSignature =
            WasmHostRegistry().register(
                "host",
                "double_it",
                listOf(WasmValueType.I64),
                listOf(WasmValueType.I64),
            ) { args -> args }
        assertTrue(runtime.instantiate(module, wrongSignature) is LibResult.Err)
    }

    @Test
    fun `linear memory load store and bounds`() {
        val builder = WasmModuleBuilder()
        builder.memory(1, 2)
        val storeType = builder.type(listOf(WasmValueType.I32, WasmValueType.I32), emptyList())
        // store(addr, value): i32.store offset=0 align=2
        val store =
            builder.function(
                storeType,
                emptyList(),
                WasmAsm.concat(
                    WasmAsm.localGet(0),
                    WasmAsm.localGet(1),
                    byteArrayOf(0x36, 0x02, 0x00),
                    WasmAsm.END,
                ),
            )
        val loadType = builder.type(listOf(WasmValueType.I32), listOf(WasmValueType.I32))
        val load =
            builder.function(
                loadType,
                emptyList(),
                WasmAsm.concat(WasmAsm.localGet(0), byteArrayOf(0x28, 0x02, 0x00), WasmAsm.END),
            )
        builder.exportFunction("store", store)
        builder.exportFunction("load", load)
        builder.exportMemory()
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(builder.build()) as LibResult.Ok).value
        val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value
        assertEquals(1L, instance.memorySizePages())
        assertTrue(instance.call("store", listOf(WasmValue.I32(16), WasmValue.I32(0x12345678))) is LibResult.Ok)
        val loaded = instance.call("load", listOf(WasmValue.I32(16))) as LibResult.Ok
        assertEquals(0x12345678, (loaded.value[0] as WasmValue.I32).value)
        // Out of bounds traps instead of corrupting.
        assertTrue(instance.call("load", listOf(WasmValue.I32(1_000_000))) is LibResult.Err)
        assertTrue(instance.readMemory(16, 4) is LibResult.Ok)
        assertTrue(instance.readMemory(65_536, 4) is LibResult.Err)
    }

    @Test
    fun `traps for div zero unreachable and fuel`() {
        val builder = WasmModuleBuilder()
        val type = builder.type(listOf(WasmValueType.I32, WasmValueType.I32), listOf(WasmValueType.I32))
        val div =
            builder.function(
                type,
                emptyList(),
                WasmAsm.concat(WasmAsm.localGet(0), WasmAsm.localGet(1), byteArrayOf(0x6D), WasmAsm.END),
            )
        builder.exportFunction("div", div)
        val loopType = builder.type(emptyList(), emptyList())
        val spin =
            builder.function(
                loopType,
                emptyList(),
                WasmAsm.concat(WasmAsm.loop(), WasmAsm.br(0), WasmAsm.END, WasmAsm.END),
            )
        builder.exportFunction("spin", spin)
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(builder.build()) as LibResult.Ok).value
        val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value
        val divZero = instance.call("div", listOf(WasmValue.I32(1), WasmValue.I32(0)))
        assertTrue(divZero is LibResult.Err)
        assertEquals("div-zero", (divZero.errorOrNull() as LibError.Trap).kind)
        val overflow = instance.call("div", listOf(WasmValue.I32(Int.MIN_VALUE), WasmValue.I32(-1)))
        assertTrue(overflow is LibResult.Err)
        val fuel = instance.call("spin", emptyList(), WasmBudget(fuel = 1000))
        assertTrue(fuel.errorOrNull() is LibError.Timeout)
    }

    @Test
    fun `float arithmetic and conversions`() {
        val builder = WasmModuleBuilder()
        val type = builder.type(listOf(WasmValueType.F64, WasmValueType.F64), listOf(WasmValueType.F64))
        val add =
            builder.function(
                type,
                emptyList(),
                WasmAsm.concat(WasmAsm.localGet(0), WasmAsm.localGet(1), byteArrayOf(0xA0.toByte()), WasmAsm.END),
            )
        builder.exportFunction("fadd", add)
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(builder.build()) as LibResult.Ok).value
        val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value
        val result = instance.call("fadd", listOf(WasmValue.F64(1.5), WasmValue.F64(2.25))) as LibResult.Ok
        assertEquals(3.75, (result.value[0] as WasmValue.F64).value, 1e-12)
    }

    @Test
    fun `parser rejects malformed modules`() {
        assertTrue(WasmParser.parse(ByteArray(0)) is LibResult.Err)
        assertTrue(WasmParser.parse("not wasm at all".encodeToByteArray()) is LibResult.Err)
        val truncated = addModule().copyOf(10)
        assertTrue(WasmParser.parse(truncated) is LibResult.Err)
        val badVersion = addModule()
        badVersion[4] = 2
        assertTrue(WasmParser.parse(badVersion) is LibResult.Err)
    }

    @Test
    fun `policy validation catches wasi simd and memory`() {
        val builder = WasmModuleBuilder()
        builder.memory(9999)
        val type = builder.type(emptyList(), emptyList())
        val wasiType = builder.type(emptyList(), emptyList())
        builder.importFunction("wasi_snapshot_preview1", "proc_exit", wasiType)
        val main = builder.function(type, emptyList(), WasmAsm.END)
        builder.exportFunction("main", main)
        val module = (WasmParser.parse(builder.build()) as LibResult.Ok).value
        val validation = WasmValidator.validate(module, WasmPolicy.PLUGIN)
        assertFalse(validation.ok)
        assertTrue(validation.problems.any { it.contains("WASI") })
        assertTrue(validation.problems.any { it.contains("memory") })

        val runtime = FakeWasmRuntime()
        assertTrue(runtime.compile(builder.build(), WasmPolicy.PLUGIN) is LibResult.Err)
        assertTrue(
            runtime.compile(
                builder.build(),
                WasmPolicy.WASI_TOOL.copy(maxMemoryPages = 100_000),
            ) is LibResult.Ok,
        )
    }

    @Test
    fun `standard host is deterministic`() {
        val a = WasmStandardHost.registry(seed = 9, timeSeconds = 2.0)
        val b = WasmStandardHost.registry(seed = 9, timeSeconds = 2.0)
        val randomA = a.get("host", "random_f64")!!.function.call(emptyList())
        val randomB = b.get("host", "random_f64")!!.function.call(emptyList())
        assertEquals(randomA, randomB)
        val time = a.get("host", "time_seconds")!!.function.call(emptyList())
        assertEquals(listOf(WasmValue.F64(2.0)), time)
    }
}
