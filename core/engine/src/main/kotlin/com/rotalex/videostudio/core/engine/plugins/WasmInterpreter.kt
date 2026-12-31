package com.rotalex.videostudio.core.engine.plugins

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.math.truncate

/** Runtime value of the Wasm subset. */
public sealed interface WasmValue {
    /** Type tag. */
    public val type: WasmValueType

    /** i32 value. */
    public data class I32(
        val value: Int,
    ) : WasmValue {
        override val type: WasmValueType get() = WasmValueType.I32
    }

    /** i64 value. */
    public data class I64(
        val value: Long,
    ) : WasmValue {
        override val type: WasmValueType get() = WasmValueType.I64
    }

    /** f32 value. */
    public data class F32(
        val value: Float,
    ) : WasmValue {
        override val type: WasmValueType get() = WasmValueType.F32
    }

    /** f64 value. */
    public data class F64(
        val value: Double,
    ) : WasmValue {
        override val type: WasmValueType get() = WasmValueType.F64
    }

    public companion object {
        /** Zero value of [type]. */
        public fun zero(type: WasmValueType): WasmValue =
            when (type) {
                WasmValueType.I32 -> I32(0)
                WasmValueType.I64 -> I64(0L)
                WasmValueType.F32 -> F32(0f)
                WasmValueType.F64 -> F64(0.0)
            }
    }
}

/** Trap kinds; a trap aborts the invocation, never the host. */
public enum class WasmTrapKind {
    UNREACHABLE,
    DIVIDE_BY_ZERO,
    INTEGER_OVERFLOW,
    INVALID_CONVERSION,
    OUT_OF_BOUNDS_MEMORY,
    UNDEFINED_ELEMENT,
    INDIRECT_CALL_TYPE_MISMATCH,
    FUEL_EXHAUSTED,
    CALL_DEPTH_EXCEEDED,
    MISSING_IMPORT,
    TYPE_MISMATCH,
}

/** A Wasm trap. */
public class WasmTrapException(
    public val kind: WasmTrapKind,
    message: String,
) : RuntimeException("wasm trap $kind: $message")

/** Host function bound to an import; may require a capability. */
public class WasmHostFunction(
    public val type: WasmFuncType,
    public val capability: Capability? = null,
    public val implementation: (List<WasmValue>) -> List<WasmValue>,
)

/**
 * Interpreter for the validated Wasm subset. Every instruction burns one
 * unit of fuel from the sandbox (or [fuelLimit] when no sandbox is given),
 * memory growth is capped by plugin limits, and call depth is bounded, so
 * an untrusted L1/L2 module cannot loop or allocate without bound.
 */
public class WasmInterpreter(
    private val sandbox: CapabilitySandbox? = null,
    private val fuelLimit: Long = 1_000_000L,
    private val maxCallDepth: Int = 256,
) {
    private var fuelUsed: Long = 0L

    /** Fuel consumed by the last invocation. */
    public val lastFuelUsed: Long get() = fuelUsed

    /** Instantiates [module], binding [hostFunctions] by qualified name. */
    public fun instantiate(
        module: WasmModule,
        hostFunctions: Map<String, WasmHostFunction> = emptyMap(),
        importedGlobals: Map<String, WasmValue> = emptyMap(),
    ): WasmInstance {
        val validation = WasmValidator().validate(module)
        require(validation.isEmpty()) {
            "invalid module: " + validation.joinToString("; ") { it.message }
        }
        return WasmInstance(module, hostFunctions, importedGlobals, this)
    }

    internal fun burnFuel() {
        fuelUsed++
        if (sandbox != null) {
            try {
                sandbox.burnFuel(1L)
            } catch (e: FuelExhaustedException) {
                throw WasmTrapException(WasmTrapKind.FUEL_EXHAUSTED, e.message ?: "fuel")
            }
        } else if (fuelUsed > fuelLimit) {
            throw WasmTrapException(WasmTrapKind.FUEL_EXHAUSTED, "limit $fuelLimit")
        }
    }

    internal fun resetFuel() {
        fuelUsed = 0L
    }

    internal fun requireCapability(
        capability: Capability?,
        detail: String,
    ) {
        if (capability != null && sandbox != null) {
            sandbox.require(capability, detail)
        }
    }

    internal val callDepthLimit: Int get() = maxCallDepth

    internal val memoryPageCap: Int
        get() = sandbox?.limits?.maxMemoryPages ?: 256
}

/** A live module instance: memory, globals and callable exports. */
public class WasmInstance internal constructor(
    public val module: WasmModule,
    private val hostFunctions: Map<String, WasmHostFunction>,
    importedGlobals: Map<String, WasmValue>,
    private val interpreter: WasmInterpreter,
) {
    private var memory: ByteArray
    private val globals: MutableList<WasmValue> = ArrayList()
    private val jumpTargets: List<Map<Int, Int>>

    /** Current memory size in pages. */
    public val memoryPages: Int get() = memory.size / PAGE_BYTES

    /** Snapshot copy of linear memory. */
    public fun memorySnapshot(): ByteArray = memory.copyOf()

    /** Global values in index order. */
    public fun globalValues(): List<WasmValue> = globals.toList()

    init {
        val limits = module.memoryLimits
        val initialPages = limits?.min?.toInt() ?: 0
        if (initialPages > interpreter.memoryPageCap) {
            throw WasmTrapException(
                WasmTrapKind.OUT_OF_BOUNDS_MEMORY,
                "initial memory $initialPages pages exceeds cap ${interpreter.memoryPageCap}",
            )
        }
        memory = ByteArray(initialPages * PAGE_BYTES)

        for (imp in module.imports) {
            when (val kind = imp.kind) {
                is WasmImportKind.Function -> {
                    val host =
                        hostFunctions[imp.qualifiedName]
                            ?: throw WasmTrapException(
                                WasmTrapKind.MISSING_IMPORT,
                                "no host function for ${imp.qualifiedName}",
                            )
                    val declared = module.types[kind.typeIndex]
                    if (host.type != declared) {
                        throw WasmTrapException(
                            WasmTrapKind.TYPE_MISMATCH,
                            "import ${imp.qualifiedName} type ${host.type.describe()} != ${declared.describe()}",
                        )
                    }
                }
                is WasmImportKind.Memory -> Unit
                is WasmImportKind.Global -> {
                    val value = importedGlobals[imp.qualifiedName] ?: WasmValue.zero(kind.type)
                    if (value.type != kind.type) {
                        throw WasmTrapException(
                            WasmTrapKind.TYPE_MISMATCH,
                            "imported global ${imp.qualifiedName} type mismatch",
                        )
                    }
                    globals.add(value)
                }
            }
        }
        for (global in module.globals) {
            globals.add(evalConst(global.init))
        }
        for (segment in module.data) {
            val offset = (evalConst(segment.offset) as WasmValue.I32).value
            if (offset < 0 || offset.toLong() + segment.bytes.size > memory.size) {
                throw WasmTrapException(
                    WasmTrapKind.OUT_OF_BOUNDS_MEMORY,
                    "data segment at $offset size ${segment.bytes.size} exceeds memory ${memory.size}",
                )
            }
            segment.bytes.copyInto(memory, offset)
        }
        jumpTargets = module.code.map { computeJumpTargets(it.instructions) }
        module.startFunction?.let { callFunction(it, emptyList(), depth = 0) }
    }

    private fun evalConst(expr: List<WasmInstr>): WasmValue {
        val instr = expr.single()
        return when (instr.op) {
            WasmOp.I32_CONST -> WasmValue.I32(instr.a.toInt())
            WasmOp.I64_CONST -> WasmValue.I64(instr.a)
            WasmOp.F32_CONST -> WasmValue.F32(instr.f.toFloat())
            WasmOp.F64_CONST -> WasmValue.F64(instr.f)
            WasmOp.GLOBAL_GET -> globals[instr.a.toInt()]
            else -> throw WasmTrapException(WasmTrapKind.TYPE_MISMATCH, "bad const expr ${instr.op}")
        }
    }

    /** Calls an exported function by name. */
    public fun call(
        exportName: String,
        args: List<WasmValue>,
    ): List<WasmValue> {
        val index =
            module.exportedFunction(exportName)
                ?: throw WasmTrapException(WasmTrapKind.MISSING_IMPORT, "no exported function $exportName")
        interpreter.resetFuel()
        return callFunction(index, args, depth = 0)
    }

    /** Calls a function by index (imports dispatch to host functions). */
    public fun callByIndex(
        index: Int,
        args: List<WasmValue>,
    ): List<WasmValue> {
        interpreter.resetFuel()
        return callFunction(index, args, depth = 0)
    }

    private fun callFunction(
        index: Int,
        args: List<WasmValue>,
        depth: Int,
    ): List<WasmValue> {
        if (depth > interpreter.callDepthLimit) {
            throw WasmTrapException(WasmTrapKind.CALL_DEPTH_EXCEEDED, "depth $depth")
        }
        val type =
            module.functionType(index)
                ?: throw WasmTrapException(WasmTrapKind.TYPE_MISMATCH, "function $index out of range")
        if (args.size != type.params.size || args.zip(type.params).any { (v, t) -> v.type != t }) {
            throw WasmTrapException(
                WasmTrapKind.TYPE_MISMATCH,
                "arguments $args do not match ${type.describe()}",
            )
        }
        val imported = module.importedFunctions
        if (index < imported.size) {
            val imp = imported[index]
            val host = hostFunctions.getValue(imp.qualifiedName)
            interpreter.requireCapability(host.capability, imp.qualifiedName)
            val results = host.implementation(args)
            if (results.size != type.results.size ||
                results.zip(type.results).any { (v, t) -> v.type != t }
            ) {
                throw WasmTrapException(
                    WasmTrapKind.TYPE_MISMATCH,
                    "host function ${imp.qualifiedName} returned wrong types",
                )
            }
            return results
        }
        val bodyIndex = index - imported.size
        val body = module.code[bodyIndex]
        return execute(body, type, args, jumpTargets[bodyIndex], depth)
    }

    private class Label(
        val arity: Int,
        val height: Int,
        val targetPc: Int,
        val isLoop: Boolean,
        val endPc: Int,
    )

    private fun computeJumpTargets(instructions: List<WasmInstr>): Map<Int, Int> {
        val targets = HashMap<Int, Int>()
        val open = ArrayList<Int>()
        for ((index, instr) in instructions.withIndex()) {
            when (instr.op) {
                WasmOp.BLOCK, WasmOp.LOOP, WasmOp.IF -> open.add(index)
                WasmOp.ELSE -> {
                    val start = open.last()
                    targets[start] = index // if -> else
                    targets[index] = -1 // filled at end
                }
                WasmOp.END -> {
                    val start = open.removeAt(open.size - 1)
                    targets[start] = targets[start] ?: index
                    // else (if any) jumps past this end
                    for ((key, value) in targets.entries.toList()) {
                        if (value == -1 && key > start && key < index) {
                            targets[key] = index
                        }
                    }
                    targets[index] = start
                }
                else -> Unit
            }
        }
        return targets
    }

    private fun blockSignature(blockType: Long): Pair<List<WasmValueType>, List<WasmValueType>> =
        when {
            blockType == -64L -> emptyList<WasmValueType>() to emptyList()
            blockType < 0 -> {
                val type = WasmValueType.fromByte((blockType and 0x7F).toInt())
                emptyList<WasmValueType>() to listOfNotNull(type)
            }
            else -> {
                val funcType = module.types[blockType.toInt()]
                funcType.params to funcType.results
            }
        }

    private fun execute(
        body: WasmFunctionBody,
        type: WasmFuncType,
        args: List<WasmValue>,
        jumps: Map<Int, Int>,
        depth: Int,
    ): List<WasmValue> {
        val locals = ArrayList<WasmValue>(args.size + body.locals.size)
        locals.addAll(args)
        for (localType in body.locals) locals.add(WasmValue.zero(localType))
        val stack = ArrayList<WasmValue>()
        val labels = ArrayList<Label>()
        labels.add(Label(type.results.size, 0, body.instructions.size, false, body.instructions.size))
        var pc = 0

        fun pop(): WasmValue = stack.removeAt(stack.size - 1)

        fun popI32(): Int = (pop() as WasmValue.I32).value

        fun popI64(): Long = (pop() as WasmValue.I64).value

        fun popF32(): Float = (pop() as WasmValue.F32).value

        fun popF64(): Double = (pop() as WasmValue.F64).value

        fun push(value: WasmValue) {
            stack.add(value)
        }

        fun branch(depthToLabel: Int): Int {
            val labelIndex = labels.size - 1 - depthToLabel
            val label = labels[labelIndex]
            val carried = stack.subList(stack.size - label.arity, stack.size).toList()
            while (stack.size > label.height) stack.removeAt(stack.size - 1)
            stack.addAll(carried)
            return if (label.isLoop) {
                while (labels.size > labelIndex + 1) labels.removeAt(labels.size - 1)
                label.targetPc
            } else {
                while (labels.size > labelIndex) labels.removeAt(labels.size - 1)
                label.endPc + 1
            }
        }

        while (pc < body.instructions.size) {
            val instr = body.instructions[pc]
            interpreter.burnFuel()
            pc++
            when (instr.op) {
                WasmOp.UNREACHABLE ->
                    throw WasmTrapException(WasmTrapKind.UNREACHABLE, "unreachable executed")
                WasmOp.NOP -> Unit
                WasmOp.BLOCK, WasmOp.LOOP -> {
                    val (params, results) = blockSignature(instr.blockType)
                    val endPc = jumps.getValue(pc - 1)
                    val height = stack.size - params.size
                    val arity = if (instr.op == WasmOp.LOOP) params.size else results.size
                    labels.add(Label(arity, height, pc, instr.op == WasmOp.LOOP, endPc))
                }
                WasmOp.IF -> {
                    val condition = popI32()
                    val (params, results) = blockSignature(instr.blockType)
                    val jump = jumps.getValue(pc - 1)
                    val hasElse = body.instructions.getOrNull(jump)?.op == WasmOp.ELSE
                    val endPc = if (hasElse) jumps.getValue(jump) else jump
                    val height = stack.size - params.size
                    val savedParams = stack.subList(height, stack.size).toList()
                    labels.add(Label(results.size, height, pc, false, endPc))
                    if (condition == 0) {
                        while (stack.size > height) stack.removeAt(stack.size - 1)
                        if (hasElse) {
                            stack.addAll(savedParams)
                            pc = jump + 1
                        } else {
                            labels.removeAt(labels.size - 1)
                            stack.addAll(savedParams)
                            pc = endPc + 1
                        }
                    }
                }
                WasmOp.ELSE -> {
                    // Then-branch finished: jump past matching END.
                    val label = labels.last()
                    val carried = stack.subList(stack.size - label.arity, stack.size).toList()
                    while (stack.size > label.height) stack.removeAt(stack.size - 1)
                    stack.addAll(carried)
                    labels.removeAt(labels.size - 1)
                    pc = jumps.getValue(pc - 1) + 1
                }
                WasmOp.END -> {
                    if (labels.size > 1) labels.removeAt(labels.size - 1)
                }
                WasmOp.BR -> pc = branch(instr.a.toInt())
                WasmOp.BR_IF -> if (popI32() != 0) pc = branch(instr.a.toInt())
                WasmOp.BR_TABLE -> {
                    val selector = popI32()
                    val target =
                        if (selector >= 0 && selector < instr.targets.size) {
                            instr.targets[selector]
                        } else {
                            instr.a.toInt()
                        }
                    pc = branch(target)
                }
                WasmOp.RETURN -> {
                    val carried = stack.subList(stack.size - type.results.size, stack.size).toList()
                    return carried
                }
                WasmOp.CALL -> {
                    val calleeType = module.functionType(instr.a.toInt())!!
                    val callArgs = ArrayList<WasmValue>(calleeType.params.size)
                    repeat(calleeType.params.size) { callArgs.add(0, pop()) }
                    val results = callFunction(instr.a.toInt(), callArgs, depth + 1)
                    stack.addAll(results)
                }
                WasmOp.CALL_INDIRECT ->
                    throw WasmTrapException(
                        WasmTrapKind.UNDEFINED_ELEMENT,
                        "call_indirect has no table in this subset",
                    )
                WasmOp.DROP -> pop()
                WasmOp.SELECT, WasmOp.SELECT_TYPED -> {
                    val condition = popI32()
                    val second = pop()
                    val first = pop()
                    push(if (condition != 0) first else second)
                }
                WasmOp.LOCAL_GET -> push(locals[instr.a.toInt()])
                WasmOp.LOCAL_SET -> locals[instr.a.toInt()] = pop()
                WasmOp.LOCAL_TEE -> locals[instr.a.toInt()] = stack.last()
                WasmOp.GLOBAL_GET -> push(globals[instr.a.toInt()])
                WasmOp.GLOBAL_SET -> globals[instr.a.toInt()] = pop()
                WasmOp.MEMORY_SIZE -> push(WasmValue.I32(memoryPages))
                WasmOp.MEMORY_GROW -> {
                    val delta = popI32()
                    push(WasmValue.I32(growMemory(delta)))
                }
                WasmOp.I32_CONST -> push(WasmValue.I32(instr.a.toInt()))
                WasmOp.I64_CONST -> push(WasmValue.I64(instr.a))
                WasmOp.F32_CONST -> push(WasmValue.F32(instr.f.toFloat()))
                WasmOp.F64_CONST -> push(WasmValue.F64(instr.f))
                else -> executeNumeric(instr, stack)
            }
        }
        val carried = stack.subList(stack.size - type.results.size, stack.size).toList()
        return carried
    }

    private fun growMemory(deltaPages: Int): Int {
        if (deltaPages < 0) return -1
        val oldPages = memoryPages
        val newPages = oldPages.toLong() + deltaPages.toLong()
        val maxPages =
            minOf(
                module.memoryLimits?.max ?: Long.MAX_VALUE,
                interpreter.memoryPageCap.toLong(),
            )
        if (newPages > maxPages || newPages > 65_536L) return -1
        val grown = ByteArray(newPages.toInt() * PAGE_BYTES)
        memory.copyInto(grown)
        memory = grown
        return oldPages
    }

    private fun checkMemory(
        address: Int,
        offset: Long,
        width: Int,
    ): Int {
        val effective = address.toLong() and 0xFFFFFFFFL
        val total = effective + offset
        if (total + width > memory.size) {
            throw WasmTrapException(
                WasmTrapKind.OUT_OF_BOUNDS_MEMORY,
                "access at $total width $width exceeds memory ${memory.size}",
            )
        }
        return total.toInt()
    }

    private fun loadBytes(
        address: Int,
        offset: Long,
        width: Int,
    ): Long {
        val start = checkMemory(address, offset, width)
        var value = 0L
        for (i in width - 1 downTo 0) {
            value = (value shl 8) or (memory[start + i].toLong() and 0xFFL)
        }
        return value
    }

    private fun storeBytes(
        address: Int,
        offset: Long,
        width: Int,
        value: Long,
    ) {
        val start = checkMemory(address, offset, width)
        var remaining = value
        for (i in 0 until width) {
            memory[start + i] = (remaining and 0xFFL).toByte()
            remaining = remaining ushr 8
        }
    }

    private fun executeNumeric(
        instr: WasmInstr,
        stack: ArrayList<WasmValue>,
    ) {
        fun pop(): WasmValue = stack.removeAt(stack.size - 1)
        when (instr.op) {
            WasmOp.I32_LOAD -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32(loadBytes(addr, instr.b, 4).toInt()))
            }
            WasmOp.I64_LOAD -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(loadBytes(addr, instr.b, 8)))
            }
            WasmOp.F32_LOAD -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F32(Float.fromBits(loadBytes(addr, instr.b, 4).toInt())))
            }
            WasmOp.F64_LOAD -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F64(Double.fromBits(loadBytes(addr, instr.b, 8))))
            }
            WasmOp.I32_LOAD8_S -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32(signExtend(loadBytes(addr, instr.b, 1), 8).toInt()))
            }
            WasmOp.I32_LOAD8_U -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32(loadBytes(addr, instr.b, 1).toInt()))
            }
            WasmOp.I32_LOAD16_S -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32(signExtend(loadBytes(addr, instr.b, 2), 16).toInt()))
            }
            WasmOp.I32_LOAD16_U -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32(loadBytes(addr, instr.b, 2).toInt()))
            }
            WasmOp.I64_LOAD8_S -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(signExtend(loadBytes(addr, instr.b, 1), 8)))
            }
            WasmOp.I64_LOAD8_U -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(loadBytes(addr, instr.b, 1)))
            }
            WasmOp.I64_LOAD16_S -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(signExtend(loadBytes(addr, instr.b, 2), 16)))
            }
            WasmOp.I64_LOAD16_U -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(loadBytes(addr, instr.b, 2)))
            }
            WasmOp.I64_LOAD32_S -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(signExtend(loadBytes(addr, instr.b, 4), 32)))
            }
            WasmOp.I64_LOAD32_U -> {
                val addr = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(loadBytes(addr, instr.b, 4)))
            }
            WasmOp.I32_STORE -> {
                val v = (pop() as WasmValue.I32).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 4, v.toLong())
            }
            WasmOp.I64_STORE -> {
                val v = (pop() as WasmValue.I64).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 8, v.toLong())
            }
            WasmOp.F32_STORE -> {
                val v = (pop() as WasmValue.F32).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 4, v.toRawBits().toLong())
            }
            WasmOp.F64_STORE -> {
                val v = (pop() as WasmValue.F64).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 8, v.toRawBits())
            }
            WasmOp.I32_STORE8 -> {
                val v = (pop() as WasmValue.I32).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 1, v.toLong())
            }
            WasmOp.I32_STORE16 -> {
                val v = (pop() as WasmValue.I32).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 2, v.toLong())
            }
            WasmOp.I64_STORE8 -> {
                val v = (pop() as WasmValue.I64).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 1, v.toLong())
            }
            WasmOp.I64_STORE16 -> {
                val v = (pop() as WasmValue.I64).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 2, v.toLong())
            }
            WasmOp.I64_STORE32 -> {
                val v = (pop() as WasmValue.I64).value
                val addr = (pop() as WasmValue.I32).value
                storeBytes(addr, instr.b, 4, v.toLong())
            }
            WasmOp.I32_EQZ -> stack.add(WasmValue.I32(if ((pop() as WasmValue.I32).value == 0) 1 else 0))
            WasmOp.I32_EQ -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a ==
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_NE -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a !=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_LT_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a <
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_LT_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a.toUInt() <
                            b.toUInt()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_GT_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a >
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_GT_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a.toUInt() >
                            b.toUInt()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_LE_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a <=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_LE_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a.toUInt() <=
                            b.toUInt()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_GE_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a >=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_GE_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        if (a.toUInt() >=
                            b.toUInt()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_EQZ -> stack.add(WasmValue.I32(if ((pop() as WasmValue.I64).value == 0L) 1 else 0))
            WasmOp.I64_EQ -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a ==
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_NE -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a !=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_LT_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a <
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_LT_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a.toULong() <
                            b.toULong()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_GT_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a >
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_GT_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a.toULong() >
                            b.toULong()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_LE_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a <=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_LE_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a.toULong() <=
                            b.toULong()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_GE_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a >=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I64_GE_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I32(
                        if (a.toULong() >=
                            b.toULong()
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F32_EQ -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.I32(
                        if (a ==
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F32_NE -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.I32(
                        if (a !=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F32_LT -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.I32(
                        if (a <
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F32_GT -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.I32(
                        if (a >
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F32_LE -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.I32(
                        if (a <=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F32_GE -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.I32(
                        if (a >=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F64_EQ -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.I32(
                        if (a ==
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F64_NE -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.I32(
                        if (a !=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F64_LT -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.I32(
                        if (a <
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F64_GT -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.I32(
                        if (a >
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F64_LE -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.I32(
                        if (a <=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.F64_GE -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.I32(
                        if (a >=
                            b
                        ) {
                            1
                        } else {
                            0
                        },
                    ),
                )
            }
            WasmOp.I32_CLZ -> stack.add(WasmValue.I32((pop() as WasmValue.I32).value.countLeadingZeroBits()))
            WasmOp.I32_CTZ -> stack.add(WasmValue.I32((pop() as WasmValue.I32).value.countTrailingZeroBits()))
            WasmOp.I32_POPCNT -> stack.add(WasmValue.I32((pop() as WasmValue.I32).value.countOneBits()))
            WasmOp.I32_ADD -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a + b,
                    ),
                )
            }
            WasmOp.I32_SUB -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a - b,
                    ),
                )
            }
            WasmOp.I32_MUL -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a * b,
                    ),
                )
            }
            WasmOp.I32_DIV_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                if (b ==
                    0
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I32_DIV_S")
                }
                if (a == Int.MIN_VALUE &&
                    b == -1
                ) {
                    throw WasmTrapException(WasmTrapKind.INTEGER_OVERFLOW, "I32_DIV_S")
                }
                stack.add(
                    WasmValue.I32(
                        if (a ==
                            Int.MIN_VALUE &&
                            b == -1
                        ) {
                            0
                        } else {
                            a / b
                        },
                    ),
                )
            }
            WasmOp.I32_DIV_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                if (b ==
                    0
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I32_DIV_U")
                }
                stack.add(WasmValue.I32((a.toUInt() / b.toUInt()).toInt()))
            }
            WasmOp.I32_REM_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                if (b ==
                    0
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I32_REM_S")
                }
                if (false) throw WasmTrapException(WasmTrapKind.INTEGER_OVERFLOW, "I32_REM_S")
                stack.add(
                    WasmValue.I32(
                        if (a ==
                            Int.MIN_VALUE &&
                            b == -1
                        ) {
                            0
                        } else {
                            a % b
                        },
                    ),
                )
            }
            WasmOp.I32_REM_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                if (b ==
                    0
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I32_REM_U")
                }
                stack.add(WasmValue.I32((a.toUInt() % b.toUInt()).toInt()))
            }
            WasmOp.I32_AND -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a and b,
                    ),
                )
            }
            WasmOp.I32_OR -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a or b,
                    ),
                )
            }
            WasmOp.I32_XOR -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a xor b,
                    ),
                )
            }
            WasmOp.I32_SHL -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a shl (b and 31),
                    ),
                )
            }
            WasmOp.I32_SHR_S -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a shr (b and 31),
                    ),
                )
            }
            WasmOp.I32_SHR_U -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a ushr (b and 31),
                    ),
                )
            }
            WasmOp.I32_ROTL -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a.rotateLeft(
                            b and 31,
                        ),
                    ),
                )
            }
            WasmOp.I32_ROTR -> {
                val b = (pop() as WasmValue.I32).value
                val a = (pop() as WasmValue.I32).value
                stack.add(
                    WasmValue.I32(
                        a.rotateRight(
                            b and 31,
                        ),
                    ),
                )
            }
            WasmOp.I64_CLZ -> stack.add(WasmValue.I64((pop() as WasmValue.I64).value.countLeadingZeroBits().toLong()))
            WasmOp.I64_CTZ -> stack.add(WasmValue.I64((pop() as WasmValue.I64).value.countTrailingZeroBits().toLong()))
            WasmOp.I64_POPCNT -> stack.add(WasmValue.I64((pop() as WasmValue.I64).value.countOneBits().toLong()))
            WasmOp.I64_ADD -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a + b,
                    ),
                )
            }
            WasmOp.I64_SUB -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a - b,
                    ),
                )
            }
            WasmOp.I64_MUL -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a * b,
                    ),
                )
            }
            WasmOp.I64_DIV_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                if (b ==
                    0L
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I64_DIV_S")
                }
                if (a == Long.MIN_VALUE &&
                    b == -1L
                ) {
                    throw WasmTrapException(WasmTrapKind.INTEGER_OVERFLOW, "I64_DIV_S")
                }
                stack.add(
                    WasmValue.I64(
                        if (a ==
                            Long.MIN_VALUE &&
                            b == -1L
                        ) {
                            0L
                        } else {
                            a / b
                        },
                    ),
                )
            }
            WasmOp.I64_DIV_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                if (b ==
                    0L
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I64_DIV_U")
                }
                stack.add(WasmValue.I64((a.toULong() / b.toULong()).toLong()))
            }
            WasmOp.I64_REM_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                if (b ==
                    0L
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I64_REM_S")
                }
                if (false) throw WasmTrapException(WasmTrapKind.INTEGER_OVERFLOW, "I64_REM_S")
                stack.add(
                    WasmValue.I64(
                        if (a ==
                            Long.MIN_VALUE &&
                            b == -1L
                        ) {
                            0L
                        } else {
                            a % b
                        },
                    ),
                )
            }
            WasmOp.I64_REM_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                if (b ==
                    0L
                ) {
                    throw WasmTrapException(WasmTrapKind.DIVIDE_BY_ZERO, "I64_REM_U")
                }
                stack.add(WasmValue.I64((a.toULong() % b.toULong()).toLong()))
            }
            WasmOp.I64_AND -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a and b,
                    ),
                )
            }
            WasmOp.I64_OR -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a or b,
                    ),
                )
            }
            WasmOp.I64_XOR -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a xor b,
                    ),
                )
            }
            WasmOp.I64_SHL -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a shl (b and 63).toInt(),
                    ),
                )
            }
            WasmOp.I64_SHR_S -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a shr (b and 63).toInt(),
                    ),
                )
            }
            WasmOp.I64_SHR_U -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a ushr (b and 63).toInt(),
                    ),
                )
            }
            WasmOp.I64_ROTL -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a.rotateLeft(
                            (
                                b and
                                    63
                            ).toInt(),
                        ),
                    ),
                )
            }
            WasmOp.I64_ROTR -> {
                val b = (pop() as WasmValue.I64).value
                val a = (pop() as WasmValue.I64).value
                stack.add(
                    WasmValue.I64(
                        a.rotateRight(
                            (
                                b and
                                    63
                            ).toInt(),
                        ),
                    ),
                )
            }
            WasmOp.F32_ABS -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(abs(a)))
            }
            WasmOp.F32_NEG -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(-a))
            }
            WasmOp.F32_CEIL -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(ceil(a)))
            }
            WasmOp.F32_FLOOR -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(floor(a)))
            }
            WasmOp.F32_TRUNC -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(truncate(a)))
            }
            WasmOp.F32_NEAREST -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(round(a)))
            }
            WasmOp.F32_SQRT -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(sqrt(a)))
            }
            WasmOp.F32_ADD -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.F32(
                        a + b,
                    ),
                )
            }
            WasmOp.F32_SUB -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.F32(
                        a - b,
                    ),
                )
            }
            WasmOp.F32_MUL -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.F32(
                        a * b,
                    ),
                )
            }
            WasmOp.F32_DIV -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(
                    WasmValue.F32(
                        a / b,
                    ),
                )
            }
            WasmOp.F32_MIN -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(wasmMin(a, b)))
            }
            WasmOp.F32_MAX -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(wasmMax(a, b)))
            }
            WasmOp.F32_COPYSIGN -> {
                val b = (pop() as WasmValue.F32).value
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F32(copySign(a, b)))
            }
            WasmOp.F64_ABS -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(abs(a)))
            }
            WasmOp.F64_NEG -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(-a))
            }
            WasmOp.F64_CEIL -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(ceil(a)))
            }
            WasmOp.F64_FLOOR -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(floor(a)))
            }
            WasmOp.F64_TRUNC -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(truncate(a)))
            }
            WasmOp.F64_NEAREST -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(round(a)))
            }
            WasmOp.F64_SQRT -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(sqrt(a)))
            }
            WasmOp.F64_ADD -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.F64(
                        a + b,
                    ),
                )
            }
            WasmOp.F64_SUB -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.F64(
                        a - b,
                    ),
                )
            }
            WasmOp.F64_MUL -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.F64(
                        a * b,
                    ),
                )
            }
            WasmOp.F64_DIV -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(
                    WasmValue.F64(
                        a / b,
                    ),
                )
            }
            WasmOp.F64_MIN -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(wasmMin(a, b)))
            }
            WasmOp.F64_MAX -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(wasmMax(a, b)))
            }
            WasmOp.F64_COPYSIGN -> {
                val b = (pop() as WasmValue.F64).value
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F64(copySign(a, b)))
            }
            WasmOp.I32_WRAP_I64 -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.I32(a.toInt()))
            }
            WasmOp.I32_TRUNC_F32_S -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.I32(truncToI32(true, a.toDouble())))
            }
            WasmOp.I32_TRUNC_F32_U -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.I32(truncToI32(false, a.toDouble())))
            }
            WasmOp.I32_TRUNC_F64_S -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.I32(truncToI32(true, a.toDouble())))
            }
            WasmOp.I32_TRUNC_F64_U -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.I32(truncToI32(false, a.toDouble())))
            }
            WasmOp.I64_EXTEND_I32_S -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(a.toLong()))
            }
            WasmOp.I64_EXTEND_I32_U -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I64(a.toLong() and 0xFFFFFFFFL))
            }
            WasmOp.I64_TRUNC_F32_S -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.I64(truncToI64(true, a.toDouble())))
            }
            WasmOp.I64_TRUNC_F32_U -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.I64(truncToI64(false, a.toDouble())))
            }
            WasmOp.I64_TRUNC_F64_S -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.I64(truncToI64(true, a.toDouble())))
            }
            WasmOp.I64_TRUNC_F64_U -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.I64(truncToI64(false, a.toDouble())))
            }
            WasmOp.F32_CONVERT_I32_S -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F32(a.toFloat()))
            }
            WasmOp.F32_CONVERT_I32_U -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F32(a.toUInt().toFloat()))
            }
            WasmOp.F32_CONVERT_I64_S -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.F32(a.toFloat()))
            }
            WasmOp.F32_CONVERT_I64_U -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.F32(a.toULong().toFloat()))
            }
            WasmOp.F32_DEMOTE_F64 -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.F32(a.toFloat()))
            }
            WasmOp.F64_CONVERT_I32_S -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F64(a.toDouble()))
            }
            WasmOp.F64_CONVERT_I32_U -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F64(a.toUInt().toDouble()))
            }
            WasmOp.F64_CONVERT_I64_S -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.F64(a.toDouble()))
            }
            WasmOp.F64_CONVERT_I64_U -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.F64(a.toULong().toDouble()))
            }
            WasmOp.F64_PROMOTE_F32 -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.F64(a.toDouble()))
            }
            WasmOp.I32_REINTERPRET_F32 -> {
                val a = (pop() as WasmValue.F32).value
                stack.add(WasmValue.I32(a.toRawBits()))
            }
            WasmOp.I64_REINTERPRET_F64 -> {
                val a = (pop() as WasmValue.F64).value
                stack.add(WasmValue.I64(a.toRawBits()))
            }
            WasmOp.F32_REINTERPRET_I32 -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.F32(Float.fromBits(a)))
            }
            WasmOp.F64_REINTERPRET_I64 -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.F64(Double.fromBits(a)))
            }
            WasmOp.I32_EXTEND8_S -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32((a shl 24) shr 24))
            }
            WasmOp.I32_EXTEND16_S -> {
                val a = (pop() as WasmValue.I32).value
                stack.add(WasmValue.I32((a shl 16) shr 16))
            }
            WasmOp.I64_EXTEND8_S -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.I64((a shl 56) shr 56))
            }
            WasmOp.I64_EXTEND16_S -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.I64((a shl 48) shr 48))
            }
            WasmOp.I64_EXTEND32_S -> {
                val a = (pop() as WasmValue.I64).value
                stack.add(WasmValue.I64((a shl 32) shr 32))
            }
            else -> throw WasmTrapException(WasmTrapKind.TYPE_MISMATCH, "unhandled ${instr.op}")
        }
    }

    private fun signExtend(
        value: Long,
        bits: Int,
    ): Long {
        val shift = 64 - bits
        return (value shl shift) shr shift
    }

    private fun wasmMin(
        a: Float,
        b: Float,
    ): Float =
        when {
            a.isNaN() || b.isNaN() -> Float.NaN
            a == b -> if (a.toRawBits() < 0 || b.toRawBits() < 0) -0f else 0f
            else -> minOf(a, b)
        }

    private fun wasmMax(
        a: Float,
        b: Float,
    ): Float =
        when {
            a.isNaN() || b.isNaN() -> Float.NaN
            a == b -> if (a.toRawBits() < 0 && b.toRawBits() < 0) -0f else 0f
            else -> maxOf(a, b)
        }

    private fun wasmMin(
        a: Double,
        b: Double,
    ): Double =
        when {
            a.isNaN() || b.isNaN() -> Double.NaN
            a == b -> if (a.toRawBits() < 0 || b.toRawBits() < 0) -0.0 else 0.0
            else -> minOf(a, b)
        }

    private fun wasmMax(
        a: Double,
        b: Double,
    ): Double =
        when {
            a.isNaN() || b.isNaN() -> Double.NaN
            a == b -> if (a.toRawBits() < 0 && b.toRawBits() < 0) -0.0 else 0.0
            else -> maxOf(a, b)
        }

    private fun copySign(
        a: Float,
        b: Float,
    ): Float = Float.fromBits((a.toRawBits() and Int.MAX_VALUE) or (b.toRawBits() and Int.MIN_VALUE))

    private fun copySign(
        a: Double,
        b: Double,
    ): Double = Double.fromBits((a.toRawBits() and Long.MAX_VALUE) or (b.toRawBits() and Long.MIN_VALUE))

    private fun truncToI32(
        signed: Boolean,
        value: Double,
    ): Int {
        if (value.isNaN()) {
            throw WasmTrapException(WasmTrapKind.INVALID_CONVERSION, "NaN to i32")
        }
        val truncated = truncate(value)
        return if (signed) {
            if (truncated < -2147483648.0 || truncated >= 2147483648.0) {
                throw WasmTrapException(WasmTrapKind.INVALID_CONVERSION, "$value to i32")
            }
            truncated.toInt()
        } else {
            if (truncated <= -1.0 || truncated >= 4294967296.0) {
                throw WasmTrapException(WasmTrapKind.INVALID_CONVERSION, "$value to u32")
            }
            truncated.toLong().toInt()
        }
    }

    private fun truncToI64(
        signed: Boolean,
        value: Double,
    ): Long {
        if (value.isNaN()) {
            throw WasmTrapException(WasmTrapKind.INVALID_CONVERSION, "NaN to i64")
        }
        val truncated = truncate(value)
        return if (signed) {
            if (truncated < -9223372036854775808.0 || truncated >= 9223372036854775808.0) {
                throw WasmTrapException(WasmTrapKind.INVALID_CONVERSION, "$value to i64")
            }
            truncated.toLong()
        } else {
            if (truncated <= -1.0 || truncated >= 18446744073709551616.0) {
                throw WasmTrapException(WasmTrapKind.INVALID_CONVERSION, "$value to u64")
            }
            if (truncated < 9223372036854775808.0) {
                truncated.toLong()
            } else {
                (truncated - 9223372036854775808.0).toLong() or Long.MIN_VALUE
            }
        }
    }

    public companion object {
        /** Wasm page size. */
        public const val PAGE_BYTES: Int = 65_536
    }
}
