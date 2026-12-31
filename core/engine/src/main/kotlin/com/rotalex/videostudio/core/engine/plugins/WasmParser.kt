package com.rotalex.videostudio.core.engine.plugins

/** Value types of the supported Wasm subset. */
public enum class WasmValueType {
    I32,
    I64,
    F32,
    F64,
    ;

    /** Byte width in linear memory. */
    public val byteWidth: Int
        get() =
            when (this) {
                I32, F32 -> 4
                I64, F64 -> 8
            }

    public companion object {
        /** Decodes a binary valtype byte, or null when unsupported. */
        public fun fromByte(byte: Int): WasmValueType? =
            when (byte) {
                0x7F -> I32
                0x7E -> I64
                0x7D -> F32
                0x7C -> F64
                else -> null
            }
    }
}

/** Function signature. */
public data class WasmFuncType(
    val params: List<WasmValueType>,
    val results: List<WasmValueType>,
) {
    /** `(i32, f64) -> i32` style rendering for diagnostics. */
    public fun describe(): String =
        params.joinToString(", ", "(", ")") { it.name.lowercase() } +
            " -> " +
            results
                .joinToString(", ") { it.name.lowercase() }
                .ifEmpty { "()" }
}

/** Limits of a memory or table. */
public data class WasmLimits(
    val min: Long,
    val max: Long?,
) {
    /** True when [value] is within limits. */
    public fun contains(value: Long): Boolean = value >= min && (max == null || value <= max)
}

/** Import kinds understood by the subset. */
public sealed interface WasmImportKind {
    /** Imported function of type [typeIndex]. */
    public data class Function(
        val typeIndex: Int,
    ) : WasmImportKind

    /** Imported memory with [limits] (pages). */
    public data class Memory(
        val limits: WasmLimits,
    ) : WasmImportKind

    /** Imported global. */
    public data class Global(
        val type: WasmValueType,
        val mutable: Boolean,
    ) : WasmImportKind
}

/** One import entry. */
public data class WasmImport(
    val module: String,
    val name: String,
    val kind: WasmImportKind,
) {
    /** `module.name` key used to bind host functions. */
    public val qualifiedName: String get() = "$module.$name"
}

/** Export kinds. */
public enum class WasmExportKind { FUNCTION, MEMORY, GLOBAL }

/** One export entry. */
public data class WasmExport(
    val name: String,
    val kind: WasmExportKind,
    val index: Int,
)

/** A defined global with its constant initializer expression. */
public data class WasmGlobal(
    val type: WasmValueType,
    val mutable: Boolean,
    val init: List<WasmInstr>,
)

/** An active data segment for linear memory. */
public data class WasmDataSegment(
    val offset: List<WasmInstr>,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is WasmDataSegment && offset == other.offset && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * offset.hashCode() + bytes.contentHashCode()
}

/** Instruction opcodes of the supported subset. */
public enum class WasmOp {
    UNREACHABLE,
    NOP,
    BLOCK,
    LOOP,
    IF,
    ELSE,
    END,
    BR,
    BR_IF,
    BR_TABLE,
    RETURN,
    CALL,
    CALL_INDIRECT,
    DROP,
    SELECT,
    SELECT_TYPED,
    LOCAL_GET,
    LOCAL_SET,
    LOCAL_TEE,
    GLOBAL_GET,
    GLOBAL_SET,
    I32_LOAD,
    I64_LOAD,
    F32_LOAD,
    F64_LOAD,
    I32_LOAD8_S,
    I32_LOAD8_U,
    I32_LOAD16_S,
    I32_LOAD16_U,
    I64_LOAD8_S,
    I64_LOAD8_U,
    I64_LOAD16_S,
    I64_LOAD16_U,
    I64_LOAD32_S,
    I64_LOAD32_U,
    I32_STORE,
    I64_STORE,
    F32_STORE,
    F64_STORE,
    I32_STORE8,
    I32_STORE16,
    I64_STORE8,
    I64_STORE16,
    I64_STORE32,
    MEMORY_SIZE,
    MEMORY_GROW,
    I32_CONST,
    I64_CONST,
    F32_CONST,
    F64_CONST,
    I32_EQZ,
    I32_EQ,
    I32_NE,
    I32_LT_S,
    I32_LT_U,
    I32_GT_S,
    I32_GT_U,
    I32_LE_S,
    I32_LE_U,
    I32_GE_S,
    I32_GE_U,
    I64_EQZ,
    I64_EQ,
    I64_NE,
    I64_LT_S,
    I64_LT_U,
    I64_GT_S,
    I64_GT_U,
    I64_LE_S,
    I64_LE_U,
    I64_GE_S,
    I64_GE_U,
    F32_EQ,
    F32_NE,
    F32_LT,
    F32_GT,
    F32_LE,
    F32_GE,
    F64_EQ,
    F64_NE,
    F64_LT,
    F64_GT,
    F64_LE,
    F64_GE,
    I32_CLZ,
    I32_CTZ,
    I32_POPCNT,
    I32_ADD,
    I32_SUB,
    I32_MUL,
    I32_DIV_S,
    I32_DIV_U,
    I32_REM_S,
    I32_REM_U,
    I32_AND,
    I32_OR,
    I32_XOR,
    I32_SHL,
    I32_SHR_S,
    I32_SHR_U,
    I32_ROTL,
    I32_ROTR,
    I64_CLZ,
    I64_CTZ,
    I64_POPCNT,
    I64_ADD,
    I64_SUB,
    I64_MUL,
    I64_DIV_S,
    I64_DIV_U,
    I64_REM_S,
    I64_REM_U,
    I64_AND,
    I64_OR,
    I64_XOR,
    I64_SHL,
    I64_SHR_S,
    I64_SHR_U,
    I64_ROTL,
    I64_ROTR,
    F32_ABS,
    F32_NEG,
    F32_CEIL,
    F32_FLOOR,
    F32_TRUNC,
    F32_NEAREST,
    F32_SQRT,
    F32_ADD,
    F32_SUB,
    F32_MUL,
    F32_DIV,
    F32_MIN,
    F32_MAX,
    F32_COPYSIGN,
    F64_ABS,
    F64_NEG,
    F64_CEIL,
    F64_FLOOR,
    F64_TRUNC,
    F64_NEAREST,
    F64_SQRT,
    F64_ADD,
    F64_SUB,
    F64_MUL,
    F64_DIV,
    F64_MIN,
    F64_MAX,
    F64_COPYSIGN,
    I32_WRAP_I64,
    I32_TRUNC_F32_S,
    I32_TRUNC_F32_U,
    I32_TRUNC_F64_S,
    I32_TRUNC_F64_U,
    I64_EXTEND_I32_S,
    I64_EXTEND_I32_U,
    I64_TRUNC_F32_S,
    I64_TRUNC_F32_U,
    I64_TRUNC_F64_S,
    I64_TRUNC_F64_U,
    F32_CONVERT_I32_S,
    F32_CONVERT_I32_U,
    F32_CONVERT_I64_S,
    F32_CONVERT_I64_U,
    F32_DEMOTE_F64,
    F64_CONVERT_I32_S,
    F64_CONVERT_I32_U,
    F64_CONVERT_I64_S,
    F64_CONVERT_I64_U,
    F64_PROMOTE_F32,
    I32_REINTERPRET_F32,
    I64_REINTERPRET_F64,
    F32_REINTERPRET_I32,
    F64_REINTERPRET_I64,
    I32_EXTEND8_S,
    I32_EXTEND16_S,
    I64_EXTEND8_S,
    I64_EXTEND16_S,
    I64_EXTEND32_S,
}

/**
 * One decoded instruction. Immediates are packed: [a]/[b] hold integer
 * immediates (indices, align/offset, constants), [f] float constants,
 * [targets] branch-table label indices, [blockType] the raw block type
 * (-64 empty, negative valtype encoding, or a type index).
 */
public data class WasmInstr(
    val op: WasmOp,
    val a: Long = 0L,
    val b: Long = 0L,
    val f: Double = 0.0,
    val blockType: Long = -64L,
    val targets: List<Int> = emptyList(),
)

/** A function body: declared locals plus instructions (excluding final END). */
public data class WasmFunctionBody(
    val locals: List<WasmValueType>,
    val instructions: List<WasmInstr>,
)

/**
 * A parsed module of the supported subset: types, imports, functions,
 * one optional memory, globals, exports, start, code and data.
 * Tables/elements are rejected by the parser (no indirect-call targets);
 * call_indirect validates but traps at runtime in this subset.
 */
public class WasmModule(
    public val types: List<WasmFuncType>,
    public val imports: List<WasmImport>,
    public val functionTypeIndices: List<Int>,
    public val memory: WasmLimits?,
    public val globals: List<WasmGlobal>,
    public val exports: List<WasmExport>,
    public val startFunction: Int?,
    public val code: List<WasmFunctionBody>,
    public val data: List<WasmDataSegment>,
    public val customSections: List<String>,
) {
    /** Imported functions, in index order. */
    public val importedFunctions: List<WasmImport>
        get() = imports.filter { it.kind is WasmImportKind.Function }

    /** Total function count (imported + defined). */
    public val functionCount: Int get() = importedFunctions.size + functionTypeIndices.size

    /** Signature of function [index], or null when out of range. */
    public fun functionType(index: Int): WasmFuncType? {
        val imported = importedFunctions
        val typeIndex =
            if (index < imported.size) {
                (imported[index].kind as WasmImportKind.Function).typeIndex
            } else {
                functionTypeIndices.getOrNull(index - imported.size) ?: return null
            }
        return types.getOrNull(typeIndex)
    }

    /** Export by name, or null. */
    public fun export(name: String): WasmExport? = exports.firstOrNull { it.name == name }

    /** Exported function index by name, or null. */
    public fun exportedFunction(name: String): Int? = export(name)?.takeIf { it.kind == WasmExportKind.FUNCTION }?.index

    /** True when the module declares or imports a memory. */
    public val hasMemory: Boolean
        get() = memory != null || imports.any { it.kind is WasmImportKind.Memory }

    /** Effective memory limits (defined wins over imported). */
    public val memoryLimits: WasmLimits?
        get() =
            memory ?: imports.firstNotNullOfOrNull {
                (it.kind as? WasmImportKind.Memory)?.limits
            }
}

/** Parse failure with byte offset. */
public class WasmParseException(
    public val offset: Int,
    message: String,
) : RuntimeException("wasm parse error at $offset: $message")

/** Hard caps applied while parsing untrusted modules. */
public data class WasmParseLimits(
    val maxModuleBytes: Int = 4 * 1_048_576,
    val maxTypes: Int = 1_024,
    val maxFunctions: Int = 4_096,
    val maxImports: Int = 256,
    val maxGlobals: Int = 1_024,
    val maxExports: Int = 1_024,
    val maxLocalsPerFunction: Int = 1_024,
    val maxInstructionsPerFunction: Int = 100_000,
    val maxDataSegments: Int = 1_024,
    val maxNameLength: Int = 256,
)

/**
 * Binary parser for the supported Wasm subset. Rejects anything outside
 * the subset with a [WasmParseException] instead of guessing: unknown
 * sections in wrong order, tables, element segments, reference types,
 * SIMD and threads opcodes are all refused.
 */
public class WasmParser(
    private val limits: WasmParseLimits = WasmParseLimits(),
) {
    /** Parses [bytes] into a [WasmModule]. */
    public fun parse(bytes: ByteArray): WasmModule {
        if (bytes.size > limits.maxModuleBytes) {
            throw WasmParseException(0, "module too large: ${bytes.size} bytes")
        }
        val reader = Reader(bytes)
        val magic = reader.readBytes(4)
        if (!magic.contentEquals(byteArrayOf(0, 0x61, 0x73, 0x6D))) {
            throw WasmParseException(0, "bad magic")
        }
        val version = reader.readBytes(4)
        if (!version.contentEquals(byteArrayOf(1, 0, 0, 0))) {
            throw WasmParseException(4, "unsupported version")
        }

        var types: List<WasmFuncType> = emptyList()
        var imports: List<WasmImport> = emptyList()
        var functionTypeIndices: List<Int> = emptyList()
        var memory: WasmLimits? = null
        var globals: List<WasmGlobal> = emptyList()
        var exports: List<WasmExport> = emptyList()
        var startFunction: Int? = null
        var code: List<WasmFunctionBody> = emptyList()
        var data: List<WasmDataSegment> = emptyList()
        val customSections = ArrayList<String>()
        var lastSection = -1

        while (!reader.exhausted()) {
            val sectionStart = reader.position
            val id = reader.readByte()
            val size = reader.readU32()
            if (size > reader.remaining()) {
                throw WasmParseException(sectionStart, "section $id overruns module")
            }
            val sectionEnd = reader.position + size.toInt()
            if (id == 0) {
                val name = reader.readName()
                customSections.add(name)
                reader.skipTo(sectionEnd)
                continue
            }
            if (id !in 1..12) throw WasmParseException(sectionStart, "unknown section $id")
            if (id <= lastSection) {
                throw WasmParseException(sectionStart, "section $id out of order")
            }
            lastSection = id
            when (id) {
                1 -> types = readTypes(reader)
                2 -> imports = readImports(reader)
                3 -> functionTypeIndices = readFunctionSection(reader)
                4 -> throw WasmParseException(sectionStart, "tables not in subset")
                5 -> memory = readMemorySection(reader)
                6 -> globals = readGlobals(reader)
                7 -> exports = readExports(reader)
                8 -> startFunction = reader.readU32().toInt()
                9 -> throw WasmParseException(sectionStart, "element segments not in subset")
                10 -> code = readCode(reader)
                11 -> data = readData(reader)
                12 -> reader.readU32() // data count, cross-checked by validator
            }
            if (reader.position != sectionEnd) {
                throw WasmParseException(
                    reader.position,
                    "section $id size mismatch: ended at ${reader.position}, expected $sectionEnd",
                )
            }
        }
        return WasmModule(
            types,
            imports,
            functionTypeIndices,
            memory,
            globals,
            exports,
            startFunction,
            code,
            data,
            customSections,
        )
    }

    private fun readTypes(reader: Reader): List<WasmFuncType> {
        val count = reader.readCount(limits.maxTypes, "types")
        return List(count) {
            val form = reader.readByte()
            if (form != 0x60) throw WasmParseException(reader.position - 1, "expected functype 0x60")
            val params = readValueTypes(reader)
            val results = readValueTypes(reader)
            WasmFuncType(params, results)
        }
    }

    private fun readValueTypes(reader: Reader): List<WasmValueType> {
        val count = reader.readCount(256, "value types")
        return List(count) {
            val byte = reader.readByte()
            WasmValueType.fromByte(byte)
                ?: throw WasmParseException(reader.position - 1, "unsupported valtype 0x${byte.toString(16)}")
        }
    }

    private fun readImports(reader: Reader): List<WasmImport> {
        val count = reader.readCount(limits.maxImports, "imports")
        return List(count) {
            val module = reader.readName()
            val name = reader.readName()
            val kindByte = reader.readByte()
            val kind: WasmImportKind =
                when (kindByte) {
                    0 -> WasmImportKind.Function(reader.readU32().toInt())
                    1 -> throw WasmParseException(reader.position - 1, "table imports not in subset")
                    2 -> WasmImportKind.Memory(readLimits(reader))
                    3 -> {
                        val type = readSingleValueType(reader)
                        val mutable = readMutability(reader)
                        WasmImportKind.Global(type, mutable)
                    }
                    else -> throw WasmParseException(reader.position - 1, "unknown import kind $kindByte")
                }
            WasmImport(module, name, kind)
        }
    }

    private fun readFunctionSection(reader: Reader): List<Int> {
        val count = reader.readCount(limits.maxFunctions, "functions")
        return List(count) { reader.readU32().toInt() }
    }

    private fun readMemorySection(reader: Reader): WasmLimits {
        val count = reader.readCount(1, "memories")
        if (count == 0) throw WasmParseException(reader.position, "empty memory section")
        return readLimits(reader)
    }

    private fun readLimits(reader: Reader): WasmLimits {
        val flags = reader.readU32()
        if (flags > 1L) throw WasmParseException(reader.position, "shared/64-bit memory not in subset")
        val min = reader.readU32()
        val max = if (flags == 1L) reader.readU32() else null
        return WasmLimits(min, max)
    }

    private fun readSingleValueType(reader: Reader): WasmValueType {
        val byte = reader.readByte()
        return WasmValueType.fromByte(byte)
            ?: throw WasmParseException(reader.position - 1, "unsupported valtype")
    }

    private fun readMutability(reader: Reader): Boolean =
        when (val b = reader.readByte()) {
            0 -> false
            1 -> true
            else -> throw WasmParseException(reader.position - 1, "bad mutability $b")
        }

    private fun readGlobals(reader: Reader): List<WasmGlobal> {
        val count = reader.readCount(limits.maxGlobals, "globals")
        return List(count) {
            val type = readSingleValueType(reader)
            val mutable = readMutability(reader)
            val init = readExpression(reader)
            WasmGlobal(type, mutable, init)
        }
    }

    private fun readExports(reader: Reader): List<WasmExport> {
        val count = reader.readCount(limits.maxExports, "exports")
        return List(count) {
            val name = reader.readName()
            val kind =
                when (val b = reader.readByte()) {
                    0 -> WasmExportKind.FUNCTION
                    1 -> throw WasmParseException(reader.position - 1, "table exports not in subset")
                    2 -> WasmExportKind.MEMORY
                    3 -> WasmExportKind.GLOBAL
                    else -> throw WasmParseException(reader.position - 1, "unknown export kind $b")
                }
            WasmExport(name, kind, reader.readU32().toInt())
        }
    }

    private fun readCode(reader: Reader): List<WasmFunctionBody> {
        val count = reader.readCount(limits.maxFunctions, "code entries")
        return List(count) {
            val bodySize = reader.readU32().toInt()
            val bodyEnd = reader.position + bodySize
            val localGroups = reader.readCount(256, "local groups")
            val locals = ArrayList<WasmValueType>()
            repeat(localGroups) {
                val n = reader.readU32()
                if (locals.size + n > limits.maxLocalsPerFunction) {
                    throw WasmParseException(reader.position, "too many locals")
                }
                val type = readSingleValueType(reader)
                repeat(n.toInt()) { locals.add(type) }
            }
            val instructions = readExpression(reader)
            if (reader.position != bodyEnd) {
                throw WasmParseException(reader.position, "function body size mismatch")
            }
            WasmFunctionBody(locals, instructions)
        }
    }

    private fun readData(reader: Reader): List<WasmDataSegment> {
        val count = reader.readCount(limits.maxDataSegments, "data segments")
        return List(count) {
            val flag = reader.readU32()
            when (flag) {
                0L -> {
                    val offset = readExpression(reader)
                    val bytes = reader.readByteVector()
                    WasmDataSegment(offset, bytes)
                }
                1L -> throw WasmParseException(reader.position, "passive data segments not in subset")
                2L -> {
                    val memoryIndex = reader.readU32()
                    if (memoryIndex != 0L) {
                        throw WasmParseException(reader.position, "multi-memory not in subset")
                    }
                    val offset = readExpression(reader)
                    val bytes = reader.readByteVector()
                    WasmDataSegment(offset, bytes)
                }
                else -> throw WasmParseException(reader.position, "bad data segment flag $flag")
            }
        }
    }

    /**
     * Reads instructions up to the matching END at depth zero; the final
     * END is consumed but not included in the result.
     */
    private fun readExpression(reader: Reader): List<WasmInstr> {
        val out = ArrayList<WasmInstr>()
        var depth = 0
        while (true) {
            if (out.size > limits.maxInstructionsPerFunction) {
                throw WasmParseException(reader.position, "too many instructions")
            }
            val instr = readInstruction(reader)
            when (instr.op) {
                WasmOp.BLOCK, WasmOp.LOOP, WasmOp.IF -> depth++
                WasmOp.END -> {
                    if (depth == 0) return out
                    depth--
                }
                else -> Unit
            }
            out.add(instr)
        }
    }

    private fun readInstruction(reader: Reader): WasmInstr {
        val offset = reader.position
        val opcode = reader.readByte()
        val op =
            OPCODE_MAP[opcode]
                ?: throw WasmParseException(offset, "unsupported opcode 0x${opcode.toString(16)}")
        return when (op) {
            WasmOp.BLOCK, WasmOp.LOOP, WasmOp.IF ->
                WasmInstr(op, blockType = reader.readS33())
            WasmOp.BR, WasmOp.BR_IF ->
                WasmInstr(op, a = reader.readU32())
            WasmOp.BR_TABLE -> {
                val count = reader.readCount(1024, "br_table targets")
                val targets = List(count) { reader.readU32().toInt() }
                val default = reader.readU32().toInt()
                WasmInstr(op, a = default.toLong(), targets = targets)
            }
            WasmOp.CALL -> WasmInstr(op, a = reader.readU32())
            WasmOp.CALL_INDIRECT -> {
                val typeIndex = reader.readU32()
                val tableIndex = reader.readU32()
                WasmInstr(op, a = typeIndex, b = tableIndex)
            }
            WasmOp.SELECT_TYPED -> {
                val types = readValueTypes(reader)
                if (types.size != 1) {
                    throw WasmParseException(offset, "typed select needs exactly one type")
                }
                WasmInstr(op, a = types[0].ordinal.toLong())
            }
            WasmOp.LOCAL_GET, WasmOp.LOCAL_SET, WasmOp.LOCAL_TEE,
            WasmOp.GLOBAL_GET, WasmOp.GLOBAL_SET,
            -> WasmInstr(op, a = reader.readU32())
            WasmOp.MEMORY_SIZE, WasmOp.MEMORY_GROW -> {
                val reserved = reader.readByte()
                if (reserved != 0) throw WasmParseException(offset, "memory index must be 0")
                WasmInstr(op)
            }
            WasmOp.I32_CONST -> WasmInstr(op, a = reader.readS32().toLong())
            WasmOp.I64_CONST -> WasmInstr(op, a = reader.readS64())
            WasmOp.F32_CONST -> WasmInstr(op, f = Float.fromBits(reader.readRawInt32()).toDouble())
            WasmOp.F64_CONST -> WasmInstr(op, f = Double.fromBits(reader.readRawInt64()))
            else ->
                if (isMemoryAccess(op)) {
                    val align = reader.readU32()
                    val memOffset = reader.readU32()
                    WasmInstr(op, a = align, b = memOffset)
                } else {
                    WasmInstr(op)
                }
        }
    }

    private fun isMemoryAccess(op: WasmOp): Boolean = op in MEMORY_ACCESS_OPS

    private inner class Reader(
        private val bytes: ByteArray,
    ) {
        var position: Int = 0
            private set

        fun exhausted(): Boolean = position >= bytes.size

        fun remaining(): Int = bytes.size - position

        fun skipTo(target: Int) {
            if (target > bytes.size) throw WasmParseException(position, "skip past end")
            position = target
        }

        fun readByte(): Int {
            if (position >= bytes.size) throw WasmParseException(position, "unexpected end")
            return bytes[position++].toInt() and 0xFF
        }

        fun readBytes(count: Int): ByteArray {
            if (count < 0 || position + count > bytes.size) {
                throw WasmParseException(position, "unexpected end reading $count bytes")
            }
            val out = bytes.copyOfRange(position, position + count)
            position += count
            return out
        }

        /** Unsigned LEB128, at most 5 bytes, value fits u32. */
        fun readU32(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val byte = readByte()
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) break
                shift += 7
                if (shift >= 35) throw WasmParseException(position, "LEB128 too long for u32")
            }
            if (result > 0xFFFFFFFFL) throw WasmParseException(position, "u32 overflow")
            return result
        }

        /** Unsigned LEB128 up to 64 bits. */
        fun readU64(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val byte = readByte()
                if (shift == 63 && (byte and 0x7E) != 0) {
                    throw WasmParseException(position, "u64 overflow")
                }
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) break
                shift += 7
                if (shift >= 70) throw WasmParseException(position, "LEB128 too long for u64")
            }
            return result
        }

        /** Signed LEB128 up to 32 bits. */
        fun readS32(): Int {
            var result = 0L
            var shift = 0
            var byte: Int
            do {
                byte = readByte()
                result = result or ((byte and 0x7F).toLong() shl shift)
                shift += 7
                if (shift > 35) throw WasmParseException(position, "LEB128 too long for s32")
            } while (byte and 0x80 != 0)
            if (shift < 64 && (byte and 0x40) != 0) {
                result = result or (-1L shl shift)
            }
            return result.toInt()
        }

        /** Signed LEB128 up to 64 bits. */
        fun readS64(): Long {
            var result = 0L
            var shift = 0
            var byte: Int
            do {
                byte = readByte()
                if (shift < 64) {
                    result = result or ((byte and 0x7F).toLong() shl shift)
                }
                shift += 7
                if (shift > 70) throw WasmParseException(position, "LEB128 too long for s64")
            } while (byte and 0x80 != 0)
            if (shift < 64 && (byte and 0x40) != 0) {
                result = result or (-1L shl shift)
            }
            return result
        }

        /** Signed 33-bit block type. */
        fun readS33(): Long {
            var result = 0L
            var shift = 0
            var byte: Int
            do {
                byte = readByte()
                result = result or ((byte and 0x7F).toLong() shl shift)
                shift += 7
                if (shift > 35) throw WasmParseException(position, "block type too long")
            } while (byte and 0x80 != 0)
            if (shift < 64 && (byte and 0x40) != 0) {
                result = result or (-1L shl shift)
            }
            return result
        }

        /** Raw little-endian i32 (float constants are not LEB128). */
        fun readRawInt32(): Int {
            val bytes = readBytes(4)
            return (bytes[0].toInt() and 0xFF) or
                ((bytes[1].toInt() and 0xFF) shl 8) or
                ((bytes[2].toInt() and 0xFF) shl 16) or
                ((bytes[3].toInt() and 0xFF) shl 24)
        }

        /** Raw little-endian i64. */
        fun readRawInt64(): Long {
            val bytes = readBytes(8)
            var value = 0L
            for (i in 7 downTo 0) {
                value = (value shl 8) or (bytes[i].toLong() and 0xFFL)
            }
            return value
        }

        fun readCount(
            max: Int,
            what: String,
        ): Int {
            val count = readU32()
            if (count > max) {
                throw WasmParseException(position, "too many $what: $count > $max")
            }
            return count.toInt()
        }

        fun readName(): String {
            val length = readU32()
            if (length > limits.maxNameLength) {
                throw WasmParseException(position, "name too long: $length")
            }
            val raw = readBytes(length.toInt())
            return try {
                raw.decodeToString(throwOnInvalidSequence = true)
            } catch (_: IllegalArgumentException) {
                throw WasmParseException(position, "name is not valid UTF-8")
            }
        }

        fun readByteVector(): ByteArray {
            val length = readU32()
            if (length > remaining()) {
                throw WasmParseException(position, "byte vector overruns module")
            }
            return readBytes(length.toInt())
        }
    }

    private companion object {
        val MEMORY_ACCESS_OPS: Set<WasmOp> =
            setOf(
                WasmOp.I32_LOAD,
                WasmOp.I64_LOAD,
                WasmOp.F32_LOAD,
                WasmOp.F64_LOAD,
                WasmOp.I32_LOAD8_S,
                WasmOp.I32_LOAD8_U,
                WasmOp.I32_LOAD16_S,
                WasmOp.I32_LOAD16_U,
                WasmOp.I64_LOAD8_S,
                WasmOp.I64_LOAD8_U,
                WasmOp.I64_LOAD16_S,
                WasmOp.I64_LOAD16_U,
                WasmOp.I64_LOAD32_S,
                WasmOp.I64_LOAD32_U,
                WasmOp.I32_STORE,
                WasmOp.I64_STORE,
                WasmOp.F32_STORE,
                WasmOp.F64_STORE,
                WasmOp.I32_STORE8,
                WasmOp.I32_STORE16,
                WasmOp.I64_STORE8,
                WasmOp.I64_STORE16,
                WasmOp.I64_STORE32,
            )

        val OPCODE_MAP: Map<Int, WasmOp> =
            mapOf(
                0x00 to WasmOp.UNREACHABLE,
                0x01 to WasmOp.NOP,
                0x02 to WasmOp.BLOCK,
                0x03 to WasmOp.LOOP,
                0x04 to WasmOp.IF,
                0x05 to WasmOp.ELSE,
                0x0B to WasmOp.END,
                0x0C to WasmOp.BR,
                0x0D to WasmOp.BR_IF,
                0x0E to WasmOp.BR_TABLE,
                0x0F to WasmOp.RETURN,
                0x10 to WasmOp.CALL,
                0x11 to WasmOp.CALL_INDIRECT,
                0x1A to WasmOp.DROP,
                0x1B to WasmOp.SELECT,
                0x1C to WasmOp.SELECT_TYPED,
                0x20 to WasmOp.LOCAL_GET,
                0x21 to WasmOp.LOCAL_SET,
                0x22 to WasmOp.LOCAL_TEE,
                0x23 to WasmOp.GLOBAL_GET,
                0x24 to WasmOp.GLOBAL_SET,
                0x28 to WasmOp.I32_LOAD,
                0x29 to WasmOp.I64_LOAD,
                0x2A to WasmOp.F32_LOAD,
                0x2B to WasmOp.F64_LOAD,
                0x2C to WasmOp.I32_LOAD8_S,
                0x2D to WasmOp.I32_LOAD8_U,
                0x2E to WasmOp.I32_LOAD16_S,
                0x2F to WasmOp.I32_LOAD16_U,
                0x30 to WasmOp.I64_LOAD8_S,
                0x31 to WasmOp.I64_LOAD8_U,
                0x32 to WasmOp.I64_LOAD16_S,
                0x33 to WasmOp.I64_LOAD16_U,
                0x34 to WasmOp.I64_LOAD32_S,
                0x35 to WasmOp.I64_LOAD32_U,
                0x36 to WasmOp.I32_STORE,
                0x37 to WasmOp.I64_STORE,
                0x38 to WasmOp.F32_STORE,
                0x39 to WasmOp.F64_STORE,
                0x3A to WasmOp.I32_STORE8,
                0x3B to WasmOp.I32_STORE16,
                0x3C to WasmOp.I64_STORE8,
                0x3D to WasmOp.I64_STORE16,
                0x3E to WasmOp.I64_STORE32,
                0x3F to WasmOp.MEMORY_SIZE,
                0x40 to WasmOp.MEMORY_GROW,
                0x41 to WasmOp.I32_CONST,
                0x42 to WasmOp.I64_CONST,
                0x43 to WasmOp.F32_CONST,
                0x44 to WasmOp.F64_CONST,
                0x45 to WasmOp.I32_EQZ,
                0x46 to WasmOp.I32_EQ,
                0x47 to WasmOp.I32_NE,
                0x48 to WasmOp.I32_LT_S,
                0x49 to WasmOp.I32_LT_U,
                0x4A to WasmOp.I32_GT_S,
                0x4B to WasmOp.I32_GT_U,
                0x4C to WasmOp.I32_LE_S,
                0x4D to WasmOp.I32_LE_U,
                0x4E to WasmOp.I32_GE_S,
                0x4F to WasmOp.I32_GE_U,
                0x50 to WasmOp.I64_EQZ,
                0x51 to WasmOp.I64_EQ,
                0x52 to WasmOp.I64_NE,
                0x53 to WasmOp.I64_LT_S,
                0x54 to WasmOp.I64_LT_U,
                0x55 to WasmOp.I64_GT_S,
                0x56 to WasmOp.I64_GT_U,
                0x57 to WasmOp.I64_LE_S,
                0x58 to WasmOp.I64_LE_U,
                0x59 to WasmOp.I64_GE_S,
                0x5A to WasmOp.I64_GE_U,
                0x5B to WasmOp.F32_EQ,
                0x5C to WasmOp.F32_NE,
                0x5D to WasmOp.F32_LT,
                0x5E to WasmOp.F32_GT,
                0x5F to WasmOp.F32_LE,
                0x60 to WasmOp.F32_GE,
                0x61 to WasmOp.F64_EQ,
                0x62 to WasmOp.F64_NE,
                0x63 to WasmOp.F64_LT,
                0x64 to WasmOp.F64_GT,
                0x65 to WasmOp.F64_LE,
                0x66 to WasmOp.F64_GE,
                0x67 to WasmOp.I32_CLZ,
                0x68 to WasmOp.I32_CTZ,
                0x69 to WasmOp.I32_POPCNT,
                0x6A to WasmOp.I32_ADD,
                0x6B to WasmOp.I32_SUB,
                0x6C to WasmOp.I32_MUL,
                0x6D to WasmOp.I32_DIV_S,
                0x6E to WasmOp.I32_DIV_U,
                0x6F to WasmOp.I32_REM_S,
                0x70 to WasmOp.I32_REM_U,
                0x71 to WasmOp.I32_AND,
                0x72 to WasmOp.I32_OR,
                0x73 to WasmOp.I32_XOR,
                0x74 to WasmOp.I32_SHL,
                0x75 to WasmOp.I32_SHR_S,
                0x76 to WasmOp.I32_SHR_U,
                0x77 to WasmOp.I32_ROTL,
                0x78 to WasmOp.I32_ROTR,
                0x79 to WasmOp.I64_CLZ,
                0x7A to WasmOp.I64_CTZ,
                0x7B to WasmOp.I64_POPCNT,
                0x7C to WasmOp.I64_ADD,
                0x7D to WasmOp.I64_SUB,
                0x7E to WasmOp.I64_MUL,
                0x7F to WasmOp.I64_DIV_S,
                0x80 to WasmOp.I64_DIV_U,
                0x81 to WasmOp.I64_REM_S,
                0x82 to WasmOp.I64_REM_U,
                0x83 to WasmOp.I64_AND,
                0x84 to WasmOp.I64_OR,
                0x85 to WasmOp.I64_XOR,
                0x86 to WasmOp.I64_SHL,
                0x87 to WasmOp.I64_SHR_S,
                0x88 to WasmOp.I64_SHR_U,
                0x89 to WasmOp.I64_ROTL,
                0x8A to WasmOp.I64_ROTR,
                0x8B to WasmOp.F32_ABS,
                0x8C to WasmOp.F32_NEG,
                0x8D to WasmOp.F32_CEIL,
                0x8E to WasmOp.F32_FLOOR,
                0x8F to WasmOp.F32_TRUNC,
                0x90 to WasmOp.F32_NEAREST,
                0x91 to WasmOp.F32_SQRT,
                0x92 to WasmOp.F32_ADD,
                0x93 to WasmOp.F32_SUB,
                0x94 to WasmOp.F32_MUL,
                0x95 to WasmOp.F32_DIV,
                0x96 to WasmOp.F32_MIN,
                0x97 to WasmOp.F32_MAX,
                0x98 to WasmOp.F32_COPYSIGN,
                0x99 to WasmOp.F64_ABS,
                0x9A to WasmOp.F64_NEG,
                0x9B to WasmOp.F64_CEIL,
                0x9C to WasmOp.F64_FLOOR,
                0x9D to WasmOp.F64_TRUNC,
                0x9E to WasmOp.F64_NEAREST,
                0x9F to WasmOp.F64_SQRT,
                0xA0 to WasmOp.F64_ADD,
                0xA1 to WasmOp.F64_SUB,
                0xA2 to WasmOp.F64_MUL,
                0xA3 to WasmOp.F64_DIV,
                0xA4 to WasmOp.F64_MIN,
                0xA5 to WasmOp.F64_MAX,
                0xA6 to WasmOp.F64_COPYSIGN,
                0xA7 to WasmOp.I32_WRAP_I64,
                0xA8 to WasmOp.I32_TRUNC_F32_S,
                0xA9 to WasmOp.I32_TRUNC_F32_U,
                0xAA to WasmOp.I32_TRUNC_F64_S,
                0xAB to WasmOp.I32_TRUNC_F64_U,
                0xAC to WasmOp.I64_EXTEND_I32_S,
                0xAD to WasmOp.I64_EXTEND_I32_U,
                0xAE to WasmOp.I64_TRUNC_F32_S,
                0xAF to WasmOp.I64_TRUNC_F32_U,
                0xB0 to WasmOp.I64_TRUNC_F64_S,
                0xB1 to WasmOp.I64_TRUNC_F64_U,
                0xB2 to WasmOp.F32_CONVERT_I32_S,
                0xB3 to WasmOp.F32_CONVERT_I32_U,
                0xB4 to WasmOp.F32_CONVERT_I64_S,
                0xB5 to WasmOp.F32_CONVERT_I64_U,
                0xB6 to WasmOp.F32_DEMOTE_F64,
                0xB7 to WasmOp.F64_CONVERT_I32_S,
                0xB8 to WasmOp.F64_CONVERT_I32_U,
                0xB9 to WasmOp.F64_CONVERT_I64_S,
                0xBA to WasmOp.F64_CONVERT_I64_U,
                0xBB to WasmOp.F64_PROMOTE_F32,
                0xBC to WasmOp.I32_REINTERPRET_F32,
                0xBD to WasmOp.I64_REINTERPRET_F64,
                0xBE to WasmOp.F32_REINTERPRET_I32,
                0xBF to WasmOp.F64_REINTERPRET_I64,
                0xC0 to WasmOp.I32_EXTEND8_S,
                0xC1 to WasmOp.I32_EXTEND16_S,
                0xC2 to WasmOp.I64_EXTEND8_S,
                0xC3 to WasmOp.I64_EXTEND16_S,
                0xC4 to WasmOp.I64_EXTEND32_S,
            )
    }
}
