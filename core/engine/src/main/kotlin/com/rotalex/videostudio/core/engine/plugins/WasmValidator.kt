package com.rotalex.videostudio.core.engine.plugins

/** One validation problem; [functionIndex] is -1 for module-level issues. */
public data class WasmValidationError(
    val functionIndex: Int,
    val instructionIndex: Int,
    val message: String,
)

/**
 * Type validator for the Wasm subset. Implements the standard operand-stack
 * algorithm with control frames and unreachable-code polymorphism, plus
 * module-level checks (exports unique, indices in range, memory/global
 * rules, start signature, data segment offsets). Collects errors instead
 * of failing fast where recovery is unambiguous.
 */
public class WasmValidator {
    /** Validates [module]; empty result means valid. */
    public fun validate(module: WasmModule): List<WasmValidationError> {
        val errors = ArrayList<WasmValidationError>()

        fun moduleError(message: String) {
            errors.add(WasmValidationError(-1, -1, message))
        }

        for ((i, typeIndex) in module.functionTypeIndices.withIndex()) {
            if (typeIndex !in module.types.indices) {
                moduleError("function $i has unknown type index $typeIndex")
            }
        }
        for (imp in module.imports) {
            val kind = imp.kind
            if (kind is WasmImportKind.Function && kind.typeIndex !in module.types.indices) {
                moduleError("import ${imp.qualifiedName} has unknown type index ${kind.typeIndex}")
            }
            if (kind is WasmImportKind.Memory && module.memory != null) {
                moduleError("module both imports and defines memory")
            }
        }
        if (module.code.size != module.functionTypeIndices.size) {
            moduleError(
                "code count ${module.code.size} != function count ${module.functionTypeIndices.size}",
            )
        }
        val exportNames = HashSet<String>()
        for (export in module.exports) {
            if (!exportNames.add(export.name)) {
                moduleError("duplicate export ${export.name}")
            }
            val inRange =
                when (export.kind) {
                    WasmExportKind.FUNCTION -> export.index in 0 until module.functionCount
                    WasmExportKind.MEMORY -> export.index == 0 && module.hasMemory
                    WasmExportKind.GLOBAL -> export.index in 0 until globalCount(module)
                }
            if (!inRange) moduleError("export ${export.name} index out of range")
        }
        module.startFunction?.let { start ->
            val type = module.functionType(start)
            if (type == null) {
                moduleError("start function $start out of range")
            } else if (type.params.isNotEmpty() || type.results.isNotEmpty()) {
                moduleError("start function must be () -> ()")
            }
        }
        module.memoryLimits?.let { limits ->
            if (limits.max != null && limits.min > limits.max) {
                moduleError("memory min ${limits.min} > max ${limits.max}")
            }
            if (limits.min > 65_536L) moduleError("memory min exceeds 65536 pages")
        }
        for ((i, global) in module.globals.withIndex()) {
            validateConstExpr(module, global.init, global.type)?.let {
                moduleError("global $i init: $it")
            }
        }
        for ((i, segment) in module.data.withIndex()) {
            if (!module.hasMemory) moduleError("data segment $i without memory")
            validateConstExpr(module, segment.offset, WasmValueType.I32)?.let {
                moduleError("data segment $i offset: $it")
            }
        }

        val imported = module.importedFunctions.size
        for ((i, body) in module.code.withIndex()) {
            val type = module.functionType(imported + i) ?: continue
            validateFunction(module, imported + i, type, body, errors)
        }
        return errors
    }

    /** True when [module] validates cleanly. */
    public fun isValid(module: WasmModule): Boolean = validate(module).isEmpty()

    private fun globalCount(module: WasmModule): Int = module.imports.count { it.kind is WasmImportKind.Global } + module.globals.size

    private fun globalType(
        module: WasmModule,
        index: Int,
    ): Pair<WasmValueType, Boolean>? {
        val imported = module.imports.filter { it.kind is WasmImportKind.Global }
        if (index < imported.size) {
            val kind = imported[index].kind as WasmImportKind.Global
            return kind.type to kind.mutable
        }
        val global = module.globals.getOrNull(index - imported.size) ?: return null
        return global.type to global.mutable
    }

    private fun validateConstExpr(
        module: WasmModule,
        expr: List<WasmInstr>,
        expected: WasmValueType,
    ): String? {
        if (expr.size != 1) return "constant expression must have exactly one instruction"
        val instr = expr[0]
        val produced =
            when (instr.op) {
                WasmOp.I32_CONST -> WasmValueType.I32
                WasmOp.I64_CONST -> WasmValueType.I64
                WasmOp.F32_CONST -> WasmValueType.F32
                WasmOp.F64_CONST -> WasmValueType.F64
                WasmOp.GLOBAL_GET -> {
                    val (type, mutable) =
                        globalType(module, instr.a.toInt())
                            ?: return "global.get index out of range"
                    if (mutable) return "global.get of mutable global in constant expression"
                    type
                }
                else -> return "not a constant instruction: ${instr.op}"
            }
        return if (produced == expected) null else "produces $produced, expected $expected"
    }

    /** Control frame for the operand-stack algorithm. */
    private class CtrlFrame(
        val opcode: WasmOp,
        val startTypes: List<WasmValueType>,
        val endTypes: List<WasmValueType>,
        val height: Int,
        var unreachable: Boolean = false,
        var elseSeen: Boolean = false,
    ) {
        /** Types a branch to this frame must carry. */
        val labelTypes: List<WasmValueType>
            get() = if (opcode == WasmOp.LOOP) startTypes else endTypes
    }

    private fun validateFunction(
        module: WasmModule,
        functionIndex: Int,
        type: WasmFuncType,
        body: WasmFunctionBody,
        errors: MutableList<WasmValidationError>,
    ) {
        val locals = type.params + body.locals
        val stack = ArrayList<WasmValueType?>()
        val frames = ArrayList<CtrlFrame>()
        frames.add(CtrlFrame(WasmOp.BLOCK, emptyList(), type.results, 0))

        fun error(
            instrIndex: Int,
            message: String,
        ) {
            errors.add(WasmValidationError(functionIndex, instrIndex, message))
        }

        fun push(value: WasmValueType?) {
            stack.add(value)
        }

        fun pop(instrIndex: Int): WasmValueType? {
            val frame = frames.last()
            if (stack.size == frame.height) {
                if (frame.unreachable) return null
                error(instrIndex, "operand stack underflow")
                return null
            }
            return stack.removeAt(stack.size - 1)
        }

        fun popExpect(
            instrIndex: Int,
            expected: WasmValueType,
        ) {
            val actual = pop(instrIndex)
            if (actual != null && actual != expected) {
                error(instrIndex, "type mismatch: expected $expected, got $actual")
            }
        }

        fun pushAll(types: List<WasmValueType>) {
            for (t in types) push(t)
        }

        fun popAll(
            instrIndex: Int,
            types: List<WasmValueType>,
        ) {
            for (t in types.asReversed()) popExpect(instrIndex, t)
        }

        fun setUnreachable() {
            val frame = frames.last()
            while (stack.size > frame.height) stack.removeAt(stack.size - 1)
            frame.unreachable = true
        }

        fun labelFrame(
            instrIndex: Int,
            depth: Long,
        ): CtrlFrame? {
            if (depth < 0 || depth >= frames.size) {
                error(instrIndex, "branch depth $depth out of range")
                return null
            }
            return frames[frames.size - 1 - depth.toInt()]
        }

        fun blockSignature(
            instrIndex: Int,
            blockType: Long,
        ): Pair<List<WasmValueType>, List<WasmValueType>> =
            when {
                blockType == -64L -> emptyList<WasmValueType>() to emptyList<WasmValueType>()
                blockType < 0 -> {
                    val valueType = WasmValueType.fromByte((blockType and 0x7F).toInt())
                    if (valueType == null) {
                        error(instrIndex, "bad block type $blockType")
                        emptyList<WasmValueType>() to emptyList<WasmValueType>()
                    } else {
                        emptyList<WasmValueType>() to listOf(valueType)
                    }
                }
                else -> {
                    val funcType = module.types.getOrNull(blockType.toInt())
                    if (funcType == null) {
                        error(instrIndex, "block type index $blockType out of range")
                        emptyList<WasmValueType>() to emptyList<WasmValueType>()
                    } else {
                        funcType.params to funcType.results
                    }
                }
            }

        for ((index, instr) in body.instructions.withIndex()) {
            when (instr.op) {
                WasmOp.UNREACHABLE -> setUnreachable()
                WasmOp.NOP -> Unit
                WasmOp.BLOCK, WasmOp.LOOP -> {
                    val (params, results) = blockSignature(index, instr.blockType)
                    popAll(index, params)
                    frames.add(CtrlFrame(instr.op, params, results, stack.size))
                    pushAll(params)
                }
                WasmOp.IF -> {
                    popExpect(index, WasmValueType.I32)
                    val (params, results) = blockSignature(index, instr.blockType)
                    popAll(index, params)
                    frames.add(CtrlFrame(instr.op, params, results, stack.size))
                    pushAll(params)
                }
                WasmOp.ELSE -> {
                    val frame = frames.last()
                    if (frame.opcode != WasmOp.IF) {
                        error(index, "else without if")
                    } else {
                        popAll(index, frame.endTypes)
                        if (stack.size != frame.height && !frame.unreachable) {
                            error(index, "else branch leaves extra values")
                        }
                        while (stack.size > frame.height) stack.removeAt(stack.size - 1)
                        frame.unreachable = false
                        frame.elseSeen = true
                        pushAll(frame.startTypes)
                    }
                }
                WasmOp.END -> {
                    if (frames.size == 1) {
                        error(index, "end without block")
                    } else {
                        val frame = frames.removeAt(frames.size - 1)
                        if (frame.opcode == WasmOp.IF && !frame.elseSeen && frame.startTypes != frame.endTypes) {
                            error(index, "if without else must not change stack type")
                        }
                        popAll(index, frame.endTypes)
                        if (stack.size != frame.height && !frame.unreachable) {
                            error(index, "block leaves extra values")
                        }
                        while (stack.size > frame.height) stack.removeAt(stack.size - 1)
                        pushAll(frame.endTypes)
                    }
                }
                WasmOp.BR -> {
                    val frame = labelFrame(index, instr.a)
                    if (frame != null) popAll(index, frame.labelTypes)
                    setUnreachable()
                }
                WasmOp.BR_IF -> {
                    popExpect(index, WasmValueType.I32)
                    val frame = labelFrame(index, instr.a)
                    if (frame != null) {
                        popAll(index, frame.labelTypes)
                        pushAll(frame.labelTypes)
                    }
                }
                WasmOp.BR_TABLE -> {
                    popExpect(index, WasmValueType.I32)
                    val default = labelFrame(index, instr.a)
                    if (default != null) {
                        for (target in instr.targets) {
                            val frame = labelFrame(index, target.toLong())
                            if (frame != null && frame.labelTypes != default.labelTypes) {
                                error(index, "br_table target arity mismatch")
                            }
                        }
                        popAll(index, default.labelTypes)
                    }
                    setUnreachable()
                }
                WasmOp.RETURN -> {
                    popAll(index, type.results)
                    setUnreachable()
                }
                WasmOp.CALL -> {
                    val callee = module.functionType(instr.a.toInt())
                    if (callee == null) {
                        error(index, "call index ${instr.a} out of range")
                    } else {
                        popAll(index, callee.params)
                        pushAll(callee.results)
                    }
                }
                WasmOp.CALL_INDIRECT -> {
                    val callee = module.types.getOrNull(instr.a.toInt())
                    if (callee == null) {
                        error(index, "call_indirect type index out of range")
                    } else {
                        popExpect(index, WasmValueType.I32)
                        popAll(index, callee.params)
                        pushAll(callee.results)
                    }
                }
                WasmOp.DROP -> pop(index)
                WasmOp.SELECT -> {
                    popExpect(index, WasmValueType.I32)
                    val t1 = pop(index)
                    val t2 = pop(index)
                    if (t1 != null && t2 != null && t1 != t2) {
                        error(index, "select operand types differ: $t1 vs $t2")
                    }
                    if (t1 == null && t2 == null && !frames.last().unreachable) {
                        error(index, "select needs a typed operand (use select with type)")
                    }
                    push(t1 ?: t2)
                }
                WasmOp.SELECT_TYPED -> {
                    val valueType = WasmValueType.entries.getOrNull(instr.a.toInt())
                    if (valueType == null) {
                        error(index, "bad select type")
                    } else {
                        popExpect(index, WasmValueType.I32)
                        popExpect(index, valueType)
                        popExpect(index, valueType)
                        push(valueType)
                    }
                }
                WasmOp.LOCAL_GET -> {
                    val local = locals.getOrNull(instr.a.toInt())
                    if (local == null) {
                        error(index, "local.get ${instr.a} out of range")
                    } else {
                        push(local)
                    }
                }
                WasmOp.LOCAL_SET -> {
                    val local = locals.getOrNull(instr.a.toInt())
                    if (local == null) {
                        error(index, "local.set ${instr.a} out of range")
                    } else {
                        popExpect(index, local)
                    }
                }
                WasmOp.LOCAL_TEE -> {
                    val local = locals.getOrNull(instr.a.toInt())
                    if (local == null) {
                        error(index, "local.tee ${instr.a} out of range")
                    } else {
                        popExpect(index, local)
                        push(local)
                    }
                }
                WasmOp.GLOBAL_GET -> {
                    val global = globalType(module, instr.a.toInt())
                    if (global == null) {
                        error(index, "global.get ${instr.a} out of range")
                    } else {
                        push(global.first)
                    }
                }
                WasmOp.GLOBAL_SET -> {
                    val global = globalType(module, instr.a.toInt())
                    if (global == null) {
                        error(index, "global.set ${instr.a} out of range")
                    } else {
                        if (!global.second) error(index, "global.set of immutable global")
                        popExpect(index, global.first)
                    }
                }
                WasmOp.MEMORY_SIZE -> {
                    if (!module.hasMemory) error(index, "memory.size without memory")
                    push(WasmValueType.I32)
                }
                WasmOp.MEMORY_GROW -> {
                    if (!module.hasMemory) error(index, "memory.grow without memory")
                    popExpect(index, WasmValueType.I32)
                    push(WasmValueType.I32)
                }
                else -> {
                    val signature = numericSignature(instr.op)
                    if (signature == null) {
                        error(index, "unhandled opcode ${instr.op}")
                    } else {
                        if (isMemoryOp(instr.op) && !module.hasMemory) {
                            error(index, "memory access without memory")
                        }
                        popAll(index, signature.first)
                        pushAll(signature.second)
                    }
                }
            }
        }

        val frame = frames.last()
        if (frames.size != 1) {
            error(body.instructions.size, "unclosed blocks: ${frames.size - 1}")
        }
        popAll(body.instructions.size, type.results)
        if (stack.size != frame.height && !frame.unreachable) {
            error(body.instructions.size, "function leaves extra values on stack")
        }
    }

    private fun isMemoryOp(op: WasmOp): Boolean = op.name.contains("_LOAD") || op.name.contains("_STORE")

    /** Operand signature of numeric/memory/const instructions, grouped. */
    private fun numericSignature(op: WasmOp): Pair<List<WasmValueType>, List<WasmValueType>>? =
        when (op) {
            WasmOp.I32_LOAD, WasmOp.I32_LOAD8_S, WasmOp.I32_LOAD8_U, WasmOp.I32_LOAD16_S,
            WasmOp.I32_LOAD16_U, WasmOp.I32_EQZ, WasmOp.I32_CLZ, WasmOp.I32_CTZ,
            WasmOp.I32_POPCNT, WasmOp.I32_EXTEND8_S, WasmOp.I32_EXTEND16_S,
            -> listOf(WasmValueType.I32) to listOf(WasmValueType.I32)
            WasmOp.I64_LOAD, WasmOp.I64_LOAD8_S, WasmOp.I64_LOAD8_U, WasmOp.I64_LOAD16_S,
            WasmOp.I64_LOAD16_U, WasmOp.I64_LOAD32_S, WasmOp.I64_LOAD32_U, WasmOp.I64_EXTEND_I32_S,
            WasmOp.I64_EXTEND_I32_U,
            -> listOf(WasmValueType.I32) to listOf(WasmValueType.I64)
            WasmOp.F32_LOAD, WasmOp.F32_CONVERT_I32_S, WasmOp.F32_CONVERT_I32_U, WasmOp.F32_REINTERPRET_I32 ->
                listOf(WasmValueType.I32) to
                    listOf(WasmValueType.F32)
            WasmOp.F64_LOAD, WasmOp.F64_CONVERT_I32_S, WasmOp.F64_CONVERT_I32_U -> listOf(WasmValueType.I32) to listOf(WasmValueType.F64)
            WasmOp.I32_STORE, WasmOp.I32_STORE8, WasmOp.I32_STORE16 ->
                listOf(WasmValueType.I32, WasmValueType.I32) to
                    emptyList<WasmValueType>()
            WasmOp.I64_STORE, WasmOp.I64_STORE8, WasmOp.I64_STORE16, WasmOp.I64_STORE32 ->
                listOf(WasmValueType.I32, WasmValueType.I64) to
                    emptyList<WasmValueType>()
            WasmOp.F32_STORE -> listOf(WasmValueType.I32, WasmValueType.F32) to emptyList<WasmValueType>()
            WasmOp.F64_STORE -> listOf(WasmValueType.I32, WasmValueType.F64) to emptyList<WasmValueType>()
            WasmOp.I32_CONST -> emptyList<WasmValueType>() to listOf(WasmValueType.I32)
            WasmOp.I64_CONST -> emptyList<WasmValueType>() to listOf(WasmValueType.I64)
            WasmOp.F32_CONST -> emptyList<WasmValueType>() to listOf(WasmValueType.F32)
            WasmOp.F64_CONST -> emptyList<WasmValueType>() to listOf(WasmValueType.F64)
            WasmOp.I32_EQ, WasmOp.I32_NE, WasmOp.I32_LT_S, WasmOp.I32_LT_U,
            WasmOp.I32_GT_S, WasmOp.I32_GT_U, WasmOp.I32_LE_S, WasmOp.I32_LE_U,
            WasmOp.I32_GE_S, WasmOp.I32_GE_U, WasmOp.I32_ADD, WasmOp.I32_SUB,
            WasmOp.I32_MUL, WasmOp.I32_DIV_S, WasmOp.I32_DIV_U, WasmOp.I32_REM_S,
            WasmOp.I32_REM_U, WasmOp.I32_AND, WasmOp.I32_OR, WasmOp.I32_XOR,
            WasmOp.I32_SHL, WasmOp.I32_SHR_S, WasmOp.I32_SHR_U, WasmOp.I32_ROTL,
            WasmOp.I32_ROTR,
            -> listOf(WasmValueType.I32, WasmValueType.I32) to listOf(WasmValueType.I32)
            WasmOp.I64_EQZ, WasmOp.I32_WRAP_I64 -> listOf(WasmValueType.I64) to listOf(WasmValueType.I32)
            WasmOp.I64_EQ, WasmOp.I64_NE, WasmOp.I64_LT_S, WasmOp.I64_LT_U,
            WasmOp.I64_GT_S, WasmOp.I64_GT_U, WasmOp.I64_LE_S, WasmOp.I64_LE_U,
            WasmOp.I64_GE_S, WasmOp.I64_GE_U,
            -> listOf(WasmValueType.I64, WasmValueType.I64) to listOf(WasmValueType.I32)
            WasmOp.F32_EQ, WasmOp.F32_NE, WasmOp.F32_LT, WasmOp.F32_GT,
            WasmOp.F32_LE, WasmOp.F32_GE,
            -> listOf(WasmValueType.F32, WasmValueType.F32) to listOf(WasmValueType.I32)
            WasmOp.F64_EQ, WasmOp.F64_NE, WasmOp.F64_LT, WasmOp.F64_GT,
            WasmOp.F64_LE, WasmOp.F64_GE,
            -> listOf(WasmValueType.F64, WasmValueType.F64) to listOf(WasmValueType.I32)
            WasmOp.I64_CLZ, WasmOp.I64_CTZ, WasmOp.I64_POPCNT, WasmOp.I64_EXTEND8_S,
            WasmOp.I64_EXTEND16_S, WasmOp.I64_EXTEND32_S,
            -> listOf(WasmValueType.I64) to listOf(WasmValueType.I64)
            WasmOp.I64_ADD, WasmOp.I64_SUB, WasmOp.I64_MUL, WasmOp.I64_DIV_S,
            WasmOp.I64_DIV_U, WasmOp.I64_REM_S, WasmOp.I64_REM_U, WasmOp.I64_AND,
            WasmOp.I64_OR, WasmOp.I64_XOR, WasmOp.I64_SHL, WasmOp.I64_SHR_S,
            WasmOp.I64_SHR_U, WasmOp.I64_ROTL, WasmOp.I64_ROTR,
            -> listOf(WasmValueType.I64, WasmValueType.I64) to listOf(WasmValueType.I64)
            WasmOp.F32_ABS, WasmOp.F32_NEG, WasmOp.F32_CEIL, WasmOp.F32_FLOOR,
            WasmOp.F32_TRUNC, WasmOp.F32_NEAREST, WasmOp.F32_SQRT,
            -> listOf(WasmValueType.F32) to listOf(WasmValueType.F32)
            WasmOp.F32_ADD, WasmOp.F32_SUB, WasmOp.F32_MUL, WasmOp.F32_DIV,
            WasmOp.F32_MIN, WasmOp.F32_MAX, WasmOp.F32_COPYSIGN,
            -> listOf(WasmValueType.F32, WasmValueType.F32) to listOf(WasmValueType.F32)
            WasmOp.F64_ABS, WasmOp.F64_NEG, WasmOp.F64_CEIL, WasmOp.F64_FLOOR,
            WasmOp.F64_TRUNC, WasmOp.F64_NEAREST, WasmOp.F64_SQRT,
            -> listOf(WasmValueType.F64) to listOf(WasmValueType.F64)
            WasmOp.F64_ADD, WasmOp.F64_SUB, WasmOp.F64_MUL, WasmOp.F64_DIV,
            WasmOp.F64_MIN, WasmOp.F64_MAX, WasmOp.F64_COPYSIGN,
            -> listOf(WasmValueType.F64, WasmValueType.F64) to listOf(WasmValueType.F64)
            WasmOp.I32_TRUNC_F32_S, WasmOp.I32_TRUNC_F32_U, WasmOp.I32_REINTERPRET_F32 ->
                listOf(WasmValueType.F32) to
                    listOf(WasmValueType.I32)
            WasmOp.I32_TRUNC_F64_S, WasmOp.I32_TRUNC_F64_U -> listOf(WasmValueType.F64) to listOf(WasmValueType.I32)
            WasmOp.I64_TRUNC_F32_S, WasmOp.I64_TRUNC_F32_U -> listOf(WasmValueType.F32) to listOf(WasmValueType.I64)
            WasmOp.I64_TRUNC_F64_S, WasmOp.I64_TRUNC_F64_U, WasmOp.I64_REINTERPRET_F64 ->
                listOf(WasmValueType.F64) to
                    listOf(WasmValueType.I64)
            WasmOp.F32_CONVERT_I64_S, WasmOp.F32_CONVERT_I64_U -> listOf(WasmValueType.I64) to listOf(WasmValueType.F32)
            WasmOp.F32_DEMOTE_F64 -> listOf(WasmValueType.F64) to listOf(WasmValueType.F32)
            WasmOp.F64_CONVERT_I64_S, WasmOp.F64_CONVERT_I64_U, WasmOp.F64_REINTERPRET_I64 ->
                listOf(WasmValueType.I64) to
                    listOf(WasmValueType.F64)
            WasmOp.F64_PROMOTE_F32 -> listOf(WasmValueType.F32) to listOf(WasmValueType.F64)
            else -> null
        }
}
