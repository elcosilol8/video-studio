package com.rotalex.videostudio.core.engine.libs

import kotlin.math.abs

/**
 * WebAssembly runtime adapter contract (#96).
 *
 * Chosen libraries: Chicory (com.dylibso.chicory, Apache-2.0) on the
 * JVM — pure Java, zero JNI, interpreter + AOT-to-bytecode compiler —
 * and Chasm (io.github.charlietap.chasm, MIT OR Apache-2.0) where a
 * KMP target is required (Android/iOS/Native/JS). Both sit behind this
 * one interface; the integrating module picks per target. Wasmtime /
 * Wasmer via JNI were rejected: native artifacts per ABI, exactly the
 * distribution pain the .so+JNI route already carries. See
 * docs/numero-96.md.
 *
 * This file owns the module model: a real binary parser (LEB128,
 * sections, types, imports/exports, code), validation of the subset
 * we accept, host-import contracts, fuel/memory budgets, and a
 * deterministic fake interpreter for the numeric core subset so
 * preset/plugin logic is testable without either runtime.
 */

// ---------------------------------------------------------------------------
// LEB128
// ---------------------------------------------------------------------------

object Leb128 {
    fun encodeUnsigned(value: Long): ByteArray {
        val out = mutableListOf<Byte>()
        var v = value
        do {
            var byte = (v and 0x7F).toInt()
            v = v ushr 7
            if (v != 0L) byte = byte or 0x80
            out += byte.toByte()
        } while (v != 0L)
        return out.toByteArray()
    }

    fun encodeSigned(value: Long): ByteArray {
        val out = mutableListOf<Byte>()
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
            out += byte.toByte()
        }
        return out.toByteArray()
    }

    fun decodeUnsigned(
        reader: ByteReader,
        maxBytes: Int = 10,
    ): Long {
        var result = 0L
        var shift = 0
        var count = 0
        while (true) {
            val byte = reader.u8()
            count++
            if (count > maxBytes) libFail(LibError.ParseFailure("LEB128 too long", reader.pos))
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
            if (shift >= 64) libFail(LibError.ParseFailure("LEB128 overflow", reader.pos))
        }
    }

    fun decodeSigned(
        reader: ByteReader,
        maxBytes: Int = 10,
    ): Long {
        var result = 0L
        var shift = 0
        var count = 0
        var byte = 0
        while (true) {
            byte = reader.u8()
            count++
            if (count > maxBytes) libFail(LibError.ParseFailure("signed LEB128 too long", reader.pos))
            result = result or ((byte and 0x7F).toLong() shl shift)
            shift += 7
            if (byte and 0x80 == 0) break
            if (shift >= 70) libFail(LibError.ParseFailure("signed LEB128 overflow", reader.pos))
        }
        if (shift < 64 && byte and 0x40 != 0) result = result or (-1L shl shift)
        return result
    }

    fun decodeU32(reader: ByteReader): Int {
        val value = decodeUnsigned(reader, maxBytes = 5)
        if (value > 0xFFFFFFFFL) libFail(LibError.ParseFailure("u32 LEB128 overflow", reader.pos))
        return value.toInt()
    }

    fun decodeI32(reader: ByteReader): Int = decodeSigned(reader, maxBytes = 5).toInt()

    fun decodeI64(reader: ByteReader): Long = decodeSigned(reader, maxBytes = 10)
}

// ---------------------------------------------------------------------------
// Module model
// ---------------------------------------------------------------------------

enum class WasmValueType(
    val code: Int,
    val label: String,
) {
    I32(0x7F, "i32"),
    I64(0x7E, "i64"),
    F32(0x7D, "f32"),
    F64(0x7C, "f64"),
    V128(0x7B, "v128"),
    FUNCREF(0x70, "funcref"),
    EXTERNREF(0x6F, "externref"),
    ;

    val isNumeric: Boolean get() = this == I32 || this == I64 || this == F32 || this == F64

    companion object {
        fun fromCode(code: Int): WasmValueType? = entries.firstOrNull { it.code == code }
    }
}

data class WasmFuncType(
    val params: List<WasmValueType>,
    val results: List<WasmValueType>,
) {
    fun signature(): String = "(${params.joinToString(" ") { it.label }}) -> (${results.joinToString(" ") { it.label }})"
}

enum class WasmImportKind { FUNCTION, TABLE, MEMORY, GLOBAL }

enum class WasmExportKind { FUNCTION, TABLE, MEMORY, GLOBAL }

data class WasmLimits(
    val min: Long,
    val max: Long?,
    val shared: Boolean = false,
    val memory64: Boolean = false,
) {
    fun validate(maxAllowedPages: Long): String? {
        if (min < 0) return "negative minimum"
        if (max != null && max < min) return "max $max < min $min"
        if (min > maxAllowedPages) return "min $min pages exceeds budget $maxAllowedPages"
        return null
    }
}

data class WasmImport(
    val module: String,
    val name: String,
    val kind: WasmImportKind,
    val typeIndex: Int? = null,
    val limits: WasmLimits? = null,
    val globalType: WasmValueType? = null,
    val globalMutable: Boolean = false,
)

data class WasmExport(
    val name: String,
    val kind: WasmExportKind,
    val index: Int,
)

data class WasmGlobal(
    val type: WasmValueType,
    val mutable: Boolean,
    val initExpr: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is WasmGlobal && type == other.type && mutable == other.mutable && initExpr.contentEquals(other.initExpr)

    override fun hashCode(): Int = 31 * type.hashCode() + initExpr.contentHashCode()
}

data class WasmFunctionBody(
    val locals: List<WasmValueType>,
    val code: ByteArray,
    val typeIndex: Int,
) {
    override fun equals(other: Any?): Boolean = other is WasmFunctionBody && locals == other.locals && code.contentEquals(other.code)

    override fun hashCode(): Int = 31 * locals.hashCode() + code.contentHashCode()
}

data class WasmModule(
    val types: List<WasmFuncType>,
    val imports: List<WasmImport>,
    val functionTypeIndices: List<Int>,
    val tables: List<WasmLimits>,
    val memories: List<WasmLimits>,
    val globals: List<WasmGlobal>,
    val exports: List<WasmExport>,
    val startFunctionIndex: Int?,
    val elementSegmentCount: Int,
    val dataSegmentCount: Int,
    val code: List<WasmFunctionBody>,
    val customSections: List<String>,
    val byteSize: Int,
) {
    val importedFunctions: List<WasmImport> get() = imports.filter { it.kind == WasmImportKind.FUNCTION }
    val totalFunctions: Int get() = importedFunctions.size + code.size

    fun export(name: String): WasmExport? = exports.firstOrNull { it.name == name }

    fun exportedFunctions(): List<WasmExport> = exports.filter { it.kind == WasmExportKind.FUNCTION }

    fun functionType(functionIndex: Int): WasmFuncType? {
        val imported = importedFunctions
        val typeIndex =
            if (functionIndex < imported.size) {
                imported[functionIndex].typeIndex
            } else {
                functionTypeIndices.getOrNull(functionIndex - imported.size)
            } ?: return null
        return types.getOrNull(typeIndex)
    }

    fun exportedFunctionType(name: String): WasmFuncType? {
        val export = export(name)?.takeIf { it.kind == WasmExportKind.FUNCTION } ?: return null
        return functionType(export.index)
    }

    val hasMemory: Boolean get() = memories.isNotEmpty() || imports.any { it.kind == WasmImportKind.MEMORY }
    val usesSimd: Boolean get() = types.any { type -> type.params.any { it == WasmValueType.V128 } }
}

// ---------------------------------------------------------------------------
// Binary parser
// ---------------------------------------------------------------------------

object WasmParser {
    private val MAGIC = byteArrayOf(0x00, 0x61, 0x73, 0x6D)

    fun isWasm(bytes: ByteArray): Boolean = bytes.size >= 8 && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    fun parse(bytes: ByteArray): LibResult<WasmModule> = LibResult.catching { parseOrThrow(bytes) }

    fun parseOrThrow(bytes: ByteArray): WasmModule {
        if (!isWasm(bytes)) libFail(LibError.ParseFailure("missing \\0asm magic", 0))
        val reader = ByteReader(bytes, 4)
        val version = reader.u32le()
        if (version != 1L) libFail(LibError.Unsupported("wasm version $version (only 1 supported)", "version"))

        var types = emptyList<WasmFuncType>()
        val imports = mutableListOf<WasmImport>()
        var functionTypeIndices = emptyList<Int>()
        val tables = mutableListOf<WasmLimits>()
        val memories = mutableListOf<WasmLimits>()
        val globals = mutableListOf<WasmGlobal>()
        val exports = mutableListOf<WasmExport>()
        var start: Int? = null
        var elementCount = 0
        var dataCount = 0
        var declaredDataCount: Int? = null
        val code = mutableListOf<WasmFunctionBody>()
        val customSections = mutableListOf<String>()
        var lastSectionId = -1

        while (!reader.exhausted) {
            val sectionId = reader.u8()
            val sectionSize = Leb128.decodeU32(reader)
            if (sectionSize < 0 || reader.remaining < sectionSize) {
                libFail(LibError.ParseFailure("section $sectionId size $sectionSize exceeds module", reader.pos))
            }
            val sectionEnd = reader.pos + sectionSize
            val section = ByteReader(bytes.copyOfRange(reader.pos, sectionEnd))
            if (sectionId != 0) {
                if (sectionId <= lastSectionId) {
                    libFail(LibError.ParseFailure("section $sectionId out of order (after $lastSectionId)", reader.pos))
                }
                lastSectionId = sectionId
            }
            when (sectionId) {
                0 -> customSections += readName(section)
                1 -> types = readTypes(section)
                2 -> imports += readImports(section)
                3 -> functionTypeIndices = readVector(section) { Leb128.decodeU32(it) }
                4 -> tables += readVector(section) { readTableType(it) }
                5 -> memories += readVector(section) { readLimits(it) }
                6 -> globals += readVector(section) { readGlobal(it) }
                7 -> exports += readVector(section) { readExport(it) }
                8 -> start = Leb128.decodeU32(section)
                9 -> elementCount = readVectorCount(section)
                10 -> code += readCode(section, functionTypeIndices)
                11 -> dataCount = readVectorCount(section)
                12 -> declaredDataCount = Leb128.decodeU32(section)
                else -> libFail(LibError.Unsupported("wasm section id $sectionId", "section-$sectionId"))
            }
            reader.pos = sectionEnd
        }

        if (functionTypeIndices.size != code.size && code.isNotEmpty()) {
            libFail(
                LibError.ParseFailure(
                    "function section declares ${functionTypeIndices.size} but code section has ${code.size}",
                    bytes.size,
                ),
            )
        }
        if (declaredDataCount != null && declaredDataCount != dataCount) {
            libFail(LibError.ParseFailure("data count $declaredDataCount != data segments $dataCount", bytes.size))
        }

        return WasmModule(
            types = types,
            imports = imports,
            functionTypeIndices = functionTypeIndices,
            tables = tables,
            memories = memories,
            globals = globals,
            exports = exports,
            startFunctionIndex = start,
            elementSegmentCount = elementCount,
            dataSegmentCount = dataCount,
            code = code,
            customSections = customSections,
            byteSize = bytes.size,
        )
    }

    private fun <T> readVector(
        reader: ByteReader,
        read: (ByteReader) -> T,
    ): List<T> {
        val count = Leb128.decodeU32(reader)
        if (count < 0 || count > 1_000_000) {
            libFail(LibError.ParseFailure("implausible vector length $count", reader.pos))
        }
        return List(count) { read(reader) }
    }

    private fun readVectorCount(reader: ByteReader): Int {
        // Element/data segments: we count and skip; contents are the
        // runtime's business, but bounds are still enforced by the
        // section slice.
        val count = Leb128.decodeU32(reader)
        if (count < 0 || count > 1_000_000) {
            libFail(LibError.ParseFailure("implausible segment count $count", reader.pos))
        }
        return count
    }

    private fun readName(reader: ByteReader): String {
        val length = Leb128.decodeU32(reader)
        if (length < 0 || length > reader.remaining) {
            libFail(LibError.ParseFailure("name length $length exceeds section", reader.pos))
        }
        return reader.bytes(length).decodeToString()
    }

    private fun readValueType(reader: ByteReader): WasmValueType {
        val code = reader.u8()
        return WasmValueType.fromCode(code)
            ?: libFail(LibError.Unsupported("value type 0x${code.toString(16)}", "value-type"))
    }

    private fun readTypes(reader: ByteReader): List<WasmFuncType> =
        readVector(reader) { r ->
            val form = r.u8()
            if (form != 0x60) libFail(LibError.ParseFailure("expected func type form 0x60, got 0x${form.toString(16)}", r.pos))
            val params = readVector(r) { readValueType(it) }
            val results = readVector(r) { readValueType(it) }
            WasmFuncType(params, results)
        }

    private fun readLimits(reader: ByteReader): WasmLimits {
        val flags = Leb128.decodeU32(reader)
        val hasMax = flags and 0x01 != 0
        val shared = flags and 0x02 != 0
        val memory64 = flags and 0x04 != 0
        val min = if (memory64) Leb128.decodeUnsigned(reader) else Leb128.decodeU32(reader).toLong() and 0xFFFFFFFFL
        val max =
            if (hasMax) {
                if (memory64) Leb128.decodeUnsigned(reader) else Leb128.decodeU32(reader).toLong() and 0xFFFFFFFFL
            } else {
                null
            }
        return WasmLimits(min, max, shared, memory64)
    }

    private fun readTableType(reader: ByteReader): WasmLimits {
        readValueType(reader) // element type
        return readLimits(reader)
    }

    private fun readImports(reader: ByteReader): List<WasmImport> =
        readVector(reader) { r ->
            val module = readName(r)
            val name = readName(r)
            when (val kind = r.u8()) {
                0x00 -> WasmImport(module, name, WasmImportKind.FUNCTION, typeIndex = Leb128.decodeU32(r))
                0x01 -> WasmImport(module, name, WasmImportKind.TABLE, limits = readTableType(r))
                0x02 -> WasmImport(module, name, WasmImportKind.MEMORY, limits = readLimits(r))
                0x03 -> {
                    val type = readValueType(r)
                    val mutable = r.u8() != 0
                    WasmImport(module, name, WasmImportKind.GLOBAL, globalType = type, globalMutable = mutable)
                }
                else -> libFail(LibError.ParseFailure("unknown import kind $kind", r.pos))
            }
        }

    private fun readGlobal(reader: ByteReader): WasmGlobal {
        val type = readValueType(reader)
        val mutable = reader.u8() != 0
        val expr = readInitExpr(reader)
        return WasmGlobal(type, mutable, expr)
    }

    /** Constant expression: instructions up to the terminating 0x0B. */
    private fun readInitExpr(reader: ByteReader): ByteArray {
        val start = reader.pos
        var depth = 0
        while (!reader.exhausted) {
            val opcode = reader.u8()
            when (opcode) {
                0x0B -> {
                    if (depth == 0) return reader.bytes.copyOfRange(start, reader.pos)
                    depth--
                }
                0x02, 0x03, 0x04 -> {
                    depth++
                    skipBlockType(reader)
                }
                0x41 -> Leb128.decodeI32(reader)
                0x42 -> Leb128.decodeI64(reader)
                0x43 -> reader.skip(4)
                0x44 -> reader.skip(8)
                0x23, 0xD0, 0xD2 -> Leb128.decodeU32(reader)
                0xD1 -> Unit
                0xFB -> Leb128.decodeU32(reader) // GC prefix (best effort)
                else -> libFail(LibError.Unsupported("init expr opcode 0x${opcode.toString(16)}", "init-expr"))
            }
        }
        libFail(LibError.ParseFailure("unterminated init expression", start))
    }

    private fun skipBlockType(reader: ByteReader) {
        val byte = reader.peekU8()
        if (byte == 0x40 || WasmValueType.fromCode(byte) != null) {
            reader.u8()
        } else {
            Leb128.decodeSigned(reader, maxBytes = 5)
        }
    }

    private fun readExport(reader: ByteReader): WasmExport {
        val name = readName(reader)
        val kind =
            when (val code = reader.u8()) {
                0x00 -> WasmExportKind.FUNCTION
                0x01 -> WasmExportKind.TABLE
                0x02 -> WasmExportKind.MEMORY
                0x03 -> WasmExportKind.GLOBAL
                else -> libFail(LibError.ParseFailure("unknown export kind $code", reader.pos))
            }
        return WasmExport(name, kind, Leb128.decodeU32(reader))
    }

    private fun readCode(
        reader: ByteReader,
        typeIndices: List<Int>,
    ): List<WasmFunctionBody> {
        val count = Leb128.decodeU32(reader)
        if (count < 0 || count > 1_000_000) libFail(LibError.ParseFailure("implausible code count $count", reader.pos))
        return List(count) { index ->
            val bodySize = Leb128.decodeU32(reader)
            if (bodySize < 0 || bodySize > reader.remaining) {
                libFail(LibError.ParseFailure("function body size $bodySize exceeds section", reader.pos))
            }
            val bodyEnd = reader.pos + bodySize
            val localDecls =
                readVector(reader) { r ->
                    val n = Leb128.decodeU32(r)
                    val type = readValueType(r)
                    n to type
                }
            val locals = mutableListOf<WasmValueType>()
            for ((n, type) in localDecls) {
                if (n < 0 || locals.size + n > 100_000) {
                    libFail(LibError.ParseFailure("too many locals", reader.pos))
                }
                repeat(n) { locals += type }
            }
            val codeBytes = reader.bytes.copyOfRange(reader.pos, bodyEnd)
            reader.pos = bodyEnd
            WasmFunctionBody(locals, codeBytes, typeIndices.getOrElse(index) { -1 })
        }
    }
}

// ---------------------------------------------------------------------------
// Validation / policy
// ---------------------------------------------------------------------------

data class WasmPolicy(
    val maxModuleBytes: Int = 16 * 1024 * 1024,
    val maxMemoryPages: Long = 256, // 16 MiB
    val maxFunctions: Int = 10_000,
    val maxImports: Int = 256,
    val allowedImportModules: Set<String> = setOf("env", "host", "wasi_snapshot_preview1"),
    val allowWasi: Boolean = false,
    val allowSimd: Boolean = false,
    val allowThreads: Boolean = false,
    val allowStartFunction: Boolean = false,
    val requiredExports: List<String> = emptyList(),
) {
    companion object {
        /** Preset/plugin modules: pure compute, host imports only, no WASI. */
        val PLUGIN = WasmPolicy()
        val WASI_TOOL = WasmPolicy(allowWasi = true, allowStartFunction = true, maxMemoryPages = 1024)
    }
}

data class WasmValidation(
    val problems: List<String>,
    val warnings: List<String>,
) {
    val ok: Boolean get() = problems.isEmpty()
}

object WasmValidator {
    fun validate(
        module: WasmModule,
        policy: WasmPolicy = WasmPolicy.PLUGIN,
    ): WasmValidation {
        val problems = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (module.byteSize > policy.maxModuleBytes) {
            problems += "module ${module.byteSize} bytes exceeds limit ${policy.maxModuleBytes}"
        }
        if (module.totalFunctions > policy.maxFunctions) {
            problems += "${module.totalFunctions} functions exceeds limit ${policy.maxFunctions}"
        }
        if (module.imports.size > policy.maxImports) {
            problems += "${module.imports.size} imports exceeds limit ${policy.maxImports}"
        }
        for (imp in module.imports) {
            if (imp.module !in policy.allowedImportModules) {
                problems += "import from disallowed module '${imp.module}' (${imp.name})"
            }
            if (imp.module == "wasi_snapshot_preview1" && !policy.allowWasi) {
                problems += "WASI import '${imp.name}' but WASI is disabled by policy"
            }
            if (imp.kind == WasmImportKind.FUNCTION) {
                val typeIndex = imp.typeIndex
                if (typeIndex == null || typeIndex !in module.types.indices) {
                    problems += "import '${imp.module}.${imp.name}' has invalid type index $typeIndex"
                }
            }
            imp.limits?.validate(policy.maxMemoryPages)?.let {
                problems += "import '${imp.name}' limits: $it"
            }
        }
        for (memory in module.memories) {
            memory.validate(policy.maxMemoryPages)?.let { problems += "memory limits: $it" }
            if (memory.shared && !policy.allowThreads) problems += "shared memory requires threads policy"
            if (memory.memory64) warnings += "memory64 module: verify runtime support (Chasm lacks Memory64)"
        }
        if (module.usesSimd && !policy.allowSimd) {
            problems += "SIMD (v128) used but policy disallows it (Chasm lacks vector instructions)"
        }
        if (module.startFunctionIndex != null && !policy.allowStartFunction) {
            problems += "start function present but policy disallows it"
        }
        val exportNames = module.exports.map { it.name }
        val duplicates = exportNames.groupBy { it }.filterValues { it.size > 1 }.keys
        if (duplicates.isNotEmpty()) problems += "duplicate exports: $duplicates"
        for (required in policy.requiredExports) {
            if (module.export(required) == null) problems += "required export '$required' missing"
        }
        for (export in module.exports) {
            val limit =
                when (export.kind) {
                    WasmExportKind.FUNCTION -> module.totalFunctions
                    WasmExportKind.TABLE -> module.tables.size + module.imports.count { it.kind == WasmImportKind.TABLE }
                    WasmExportKind.MEMORY -> module.memories.size + module.imports.count { it.kind == WasmImportKind.MEMORY }
                    WasmExportKind.GLOBAL -> module.globals.size + module.imports.count { it.kind == WasmImportKind.GLOBAL }
                }
            if (export.index !in 0 until limit) {
                problems += "export '${export.name}' index ${export.index} out of range (limit $limit)"
            }
        }
        if (module.customSections.any { it == "name" }) {
            warnings += "name section present (debug names ship in the module)"
        }
        return WasmValidation(problems, warnings)
    }
}

// ---------------------------------------------------------------------------
// Values, host imports, runtime contract
// ---------------------------------------------------------------------------

sealed interface WasmValue {
    val type: WasmValueType

    data class I32(
        val value: Int,
    ) : WasmValue {
        override val type: WasmValueType = WasmValueType.I32
    }

    data class I64(
        val value: Long,
    ) : WasmValue {
        override val type: WasmValueType = WasmValueType.I64
    }

    data class F32(
        val value: Float,
    ) : WasmValue {
        override val type: WasmValueType = WasmValueType.F32
    }

    data class F64(
        val value: Double,
    ) : WasmValue {
        override val type: WasmValueType = WasmValueType.F64
    }

    fun toDouble(): Double =
        when (this) {
            is I32 -> value.toDouble()
            is I64 -> value.toDouble()
            is F32 -> value.toDouble()
            is F64 -> value
        }

    companion object {
        fun zero(type: WasmValueType): WasmValue =
            when (type) {
                WasmValueType.I32 -> I32(0)
                WasmValueType.I64 -> I64(0)
                WasmValueType.F32 -> F32(0f)
                WasmValueType.F64 -> F64(0.0)
                else -> libFail(LibError.Unsupported("no zero value for ${type.label}", type.label))
            }

        fun coerce(
            value: WasmValue,
            target: WasmValueType,
        ): WasmValue? {
            if (value.type == target) return value
            return when (target) {
                WasmValueType.I32 -> I32(value.toDouble().toInt())
                WasmValueType.I64 -> I64(value.toDouble().toLong())
                WasmValueType.F32 -> F32(value.toDouble().toFloat())
                WasmValueType.F64 -> F64(value.toDouble())
                else -> null
            }
        }
    }
}

fun interface WasmHostFunction {
    fun call(args: List<WasmValue>): List<WasmValue>
}

data class WasmHostImport(
    val module: String,
    val name: String,
    val type: WasmFuncType,
    val function: WasmHostFunction,
)

class WasmHostRegistry {
    private val imports = linkedMapOf<String, WasmHostImport>()

    fun register(imp: WasmHostImport): WasmHostRegistry =
        apply {
            val key = "${imp.module}.${imp.name}"
            require(key !in imports) { "duplicate host import $key" }
            imports[key] = imp
        }

    fun register(
        module: String,
        name: String,
        params: List<WasmValueType>,
        results: List<WasmValueType>,
        f: (List<WasmValue>) -> List<WasmValue>,
    ): WasmHostRegistry = register(WasmHostImport(module, name, WasmFuncType(params, results), WasmHostFunction(f)))

    fun get(
        module: String,
        name: String,
    ): WasmHostImport? = imports["$module.$name"]

    fun all(): List<WasmHostImport> = imports.values.toList()

    /** Imports the module needs that this registry cannot satisfy. */
    fun missingFor(module: WasmModule): List<WasmImport> = module.importedFunctions.filter { get(it.module, it.name) == null }

    fun signatureMismatches(module: WasmModule): List<String> {
        val problems = mutableListOf<String>()
        for (imp in module.importedFunctions) {
            val host = get(imp.module, imp.name) ?: continue
            val expected = imp.typeIndex?.let { module.types.getOrNull(it) } ?: continue
            if (host.type != expected) {
                problems += "${imp.module}.${imp.name}: host ${host.type.signature()} != module ${expected.signature()}"
            }
        }
        return problems
    }
}

/** Deterministic host imports: injected time/seed, logging, math helpers. */
object WasmStandardHost {
    fun registry(
        seed: Long,
        timeSeconds: Double,
    ): WasmHostRegistry {
        val rng = Deterministic.Rng(seed)
        return WasmHostRegistry()
            .register("host", "time_seconds", emptyList(), listOf(WasmValueType.F64)) {
                listOf(WasmValue.F64(timeSeconds))
            }.register("host", "random_f64", emptyList(), listOf(WasmValueType.F64)) {
                listOf(WasmValue.F64(rng.nextDouble()))
            }.register("host", "random_i32", listOf(WasmValueType.I32), listOf(WasmValueType.I32)) { args ->
                val bound = (args.firstOrNull() as? WasmValue.I32)?.value ?: 0
                if (bound <= 0) libFail(LibError.Trap("random_i32 bound must be positive", "host"))
                listOf(WasmValue.I32(rng.nextInt(bound)))
            }.register("host", "log_i32", listOf(WasmValueType.I32), emptyList()) { emptyList() }
            .register("env", "abort", listOf(WasmValueType.I32), emptyList()) { args ->
                libFail(LibError.Trap("guest called abort(${(args.firstOrNull() as? WasmValue.I32)?.value})", "abort"))
            }
    }
}

data class WasmBudget(
    val fuel: Long = 10_000_000,
    val maxMemoryPages: Long = 256,
    val maxCallDepth: Int = 512,
) {
    init {
        require(fuel > 0 && maxMemoryPages > 0 && maxCallDepth > 0)
    }

    companion object {
        val PER_FRAME = WasmBudget(fuel = 2_000_000, maxMemoryPages = 64, maxCallDepth = 256)
        val SETUP = WasmBudget(fuel = 50_000_000, maxMemoryPages = 256, maxCallDepth = 512)
    }
}

interface WasmInstance {
    val module: WasmModule

    fun call(
        exportName: String,
        args: List<WasmValue>,
        budget: WasmBudget = WasmBudget.PER_FRAME,
    ): LibResult<List<WasmValue>>

    fun memorySizePages(): Long

    fun readMemory(
        offset: Int,
        length: Int,
    ): LibResult<ByteArray>

    fun writeMemory(
        offset: Int,
        bytes: ByteArray,
    ): LibResult<Unit>

    fun close()
}

interface WasmRuntime : LibraryAdapter {
    fun compile(
        bytes: ByteArray,
        policy: WasmPolicy = WasmPolicy.PLUGIN,
    ): LibResult<WasmModule>

    fun instantiate(
        module: WasmModule,
        host: WasmHostRegistry,
        budget: WasmBudget = WasmBudget.SETUP,
    ): LibResult<WasmInstance>
}

// ---------------------------------------------------------------------------
// Fake runtime: numeric-core interpreter
// ---------------------------------------------------------------------------

/**
 * Executes the numeric core subset (i32/i64/f32/f64 arithmetic,
 * locals/globals, structured control flow, calls, linear memory
 * load/store, host imports) with fuel metering. Unsupported opcodes
 * trap with their hex value instead of silently misbehaving.
 */
private sealed interface WasmFlow {
    data object Normal : WasmFlow

    data object Return : WasmFlow

    /** Branch to label [targetId]; [endsToSkip] `end` opcodes separate
     *  the branch site from the end of the target construct. */
    data class Branch(
        val targetId: Int,
        val endsToSkip: Int,
    ) : WasmFlow
}

private const val WASM_END = 0x0B
private const val WASM_ELSE = 0x05

class FakeWasmRuntime : WasmRuntime {
    override val adapterId: String = "wasm-fake"
    private var closed = false

    override fun health(): AdapterHealth =
        AdapterHealth(
            adapterId,
            if (closed) AdapterState.CLOSED else AdapterState.DEGRADED,
            libraryCoordinate = null,
            detail = "deterministic fake interpreter (numeric core subset); real adapters: Chicory (JVM), Chasm (KMP)",
            capabilities = setOf("compile", "instantiate", "fuel-budget", "memory"),
        )

    override fun close() {
        closed = true
    }

    override fun compile(
        bytes: ByteArray,
        policy: WasmPolicy,
    ): LibResult<WasmModule> {
        if (closed) return LibResult.Err(LibError.NotAvailable("runtime closed"))
        return WasmParser.parse(bytes).flatMap { module ->
            val validation = WasmValidator.validate(module, policy)
            if (validation.ok) {
                LibResult.Ok(module)
            } else {
                LibResult.Err(LibError.InvalidInput(validation.problems.joinToString("; ")))
            }
        }
    }

    override fun instantiate(
        module: WasmModule,
        host: WasmHostRegistry,
        budget: WasmBudget,
    ): LibResult<WasmInstance> {
        if (closed) return LibResult.Err(LibError.NotAvailable("runtime closed"))
        val missing = host.missingFor(module)
        if (missing.isNotEmpty()) {
            return LibResult.Err(
                LibError.InvalidInput(
                    "missing host imports: " + missing.joinToString { "${it.module}.${it.name}" },
                ),
            )
        }
        val mismatches = host.signatureMismatches(module)
        if (mismatches.isNotEmpty()) {
            return LibResult.Err(LibError.InvalidInput(mismatches.joinToString("; ")))
        }
        return LibResult.catching { FakeWasmInstance(module, host, budget) }
    }
}

internal class FakeWasmInstance(
    override val module: WasmModule,
    private val host: WasmHostRegistry,
    private val setupBudget: WasmBudget,
) : WasmInstance {
    private val pageSize = 65_536
    private var memory: ByteArray
    private val globals: MutableList<WasmValue>
    private var closed = false

    init {
        val declaredPages = module.memories.firstOrNull()?.min ?: 0
        if (declaredPages > setupBudget.maxMemoryPages) {
            libFail(
                LibError.ResourceLimit("memory pages", setupBudget.maxMemoryPages, declaredPages),
            )
        }
        memory = ByteArray((declaredPages * pageSize).toInt())
        globals =
            module.globals
                .map { global ->
                    evalInitExpr(global.initExpr, global.type)
                }.toMutableList()
        // Imported globals precede defined ones in index space; the fake
        // only supports defined globals and declares it via trap on use.
        val importedGlobals = module.imports.count { it.kind == WasmImportKind.GLOBAL }
        repeat(importedGlobals) { globals.add(0, WasmValue.I32(0)) }
    }

    private fun evalInitExpr(
        expr: ByteArray,
        type: WasmValueType,
    ): WasmValue {
        val reader = ByteReader(expr)
        var value: WasmValue = WasmValue.zero(type)
        while (!reader.exhausted) {
            when (val opcode = reader.u8()) {
                0x0B -> return value
                0x41 -> value = WasmValue.I32(Leb128.decodeI32(reader))
                0x42 -> value = WasmValue.I64(Leb128.decodeI64(reader))
                0x43 -> value = WasmValue.F32(reader.f32le())
                0x44 -> value = WasmValue.F64(reader.f64le())
                else -> libFail(LibError.Unsupported("init expr opcode 0x${opcode.toString(16)}", "init-expr"))
            }
        }
        return value
    }

    override fun memorySizePages(): Long = (memory.size / pageSize).toLong()

    override fun readMemory(
        offset: Int,
        length: Int,
    ): LibResult<ByteArray> {
        if (offset < 0 || length < 0 || offset + length > memory.size) {
            return LibResult.Err(LibError.Trap("memory read out of bounds: $offset+$length/${memory.size}", "memory"))
        }
        return LibResult.Ok(memory.copyOfRange(offset, offset + length))
    }

    override fun writeMemory(
        offset: Int,
        bytes: ByteArray,
    ): LibResult<Unit> {
        if (offset < 0 || offset + bytes.size > memory.size) {
            return LibResult.Err(LibError.Trap("memory write out of bounds: $offset+${bytes.size}/${memory.size}", "memory"))
        }
        bytes.copyInto(memory, offset)
        return LibResult.Ok(Unit)
    }

    override fun close() {
        closed = true
    }

    override fun call(
        exportName: String,
        args: List<WasmValue>,
        budget: WasmBudget,
    ): LibResult<List<WasmValue>> {
        if (closed) return LibResult.Err(LibError.NotAvailable("instance closed"))
        val export =
            module.export(exportName)
                ?: return LibResult.Err(LibError.InvalidInput("no export '$exportName'"))
        if (export.kind != WasmExportKind.FUNCTION) {
            return LibResult.Err(LibError.InvalidInput("export '$exportName' is not a function"))
        }
        val type =
            module.functionType(export.index)
                ?: return LibResult.Err(LibError.InvalidInput("export '$exportName' has no type"))
        if (args.size != type.params.size) {
            return LibResult.Err(
                LibError.InvalidInput("'$exportName' expects ${type.params.size} args, got ${args.size}"),
            )
        }
        val coerced =
            args.mapIndexed { index, arg ->
                WasmValue.coerce(arg, type.params[index])
                    ?: return LibResult.Err(LibError.InvalidInput("arg $index cannot coerce to ${type.params[index].label}"))
            }
        return LibResult.catching {
            val executor = Executor(budget)
            executor.callFunction(export.index, coerced, depth = 0)
        }
    }

    private inner class Executor(
        private val budget: WasmBudget,
    ) {
        private var fuelLeft: Long = budget.fuel
        private val labels = ArrayDeque<Int>() // label ids, innermost last
        private var nextLabelId: Int = 0

        private fun branchFlow(depth: Int): WasmFlow.Branch {
            val labelId =
                labels.getOrNull(labels.size - 1 - depth)
                    ?: libFail(LibError.Trap("branch depth $depth out of range", "branch"))
            return WasmFlow.Branch(labelId, depth + 1)
        }

        /** Skips [count] unmatched `end` opcodes (nested constructs and
         *  `else` arms in between are stepped over). */
        private fun skipEnds(
            reader: ByteReader,
            count: Int,
        ) {
            var nesting = 0
            var remaining = count
            while (!reader.exhausted && remaining > 0) {
                when (val opcode = reader.u8()) {
                    0x02, 0x03, 0x04 -> {
                        nesting++
                        skipBlockType(reader)
                    }
                    0x05 -> Unit // else of a construct being exited or nested
                    0x0B -> if (nesting > 0) nesting-- else remaining--
                    else -> skipImmediates(opcode, reader)
                }
            }
            lastTerminator = WASM_END
        }

        fun burn(amount: Long = 1) {
            fuelLeft -= amount
            if (fuelLeft < 0) libFail(LibError.Timeout(0, "wasm fuel budget ${budget.fuel} exhausted"))
        }

        fun callFunction(
            index: Int,
            args: List<WasmValue>,
            depth: Int,
        ): List<WasmValue> {
            burn(8)
            if (depth > budget.maxCallDepth) {
                libFail(LibError.Trap("call depth ${budget.maxCallDepth} exceeded", "stack-overflow"))
            }
            val imported = module.importedFunctions
            if (index < imported.size) {
                val imp = imported[index]
                val hostImport =
                    host.get(imp.module, imp.name)
                        ?: libFail(LibError.Trap("missing host import ${imp.module}.${imp.name}", "import"))
                return hostImport.function.call(args)
            }
            val body =
                module.code.getOrNull(index - imported.size)
                    ?: libFail(LibError.Trap("function index $index out of range", "call"))
            val type =
                module.types.getOrNull(body.typeIndex)
                    ?: libFail(LibError.Trap("function $index has invalid type", "call"))
            val locals = (args + body.locals.map { WasmValue.zero(it) }).toMutableList()
            val stack = ArrayDeque<WasmValue>()
            val reader = ByteReader(body.code)
            val baseLabels = labels.size
            val flow = execute(reader, locals, stack, type, depth, blockDepth = 0)
            while (labels.size > baseLabels) labels.removeLast()
            if (flow is WasmFlow.Branch) {
                libFail(LibError.Trap("branch escapes function", "branch"))
            }
            val results = mutableListOf<WasmValue>()
            repeat(type.results.size) {
                if (stack.isEmpty()) libFail(LibError.Trap("function returned too few values", "return"))
                results.add(0, stack.removeLast())
            }
            return results
        }

        /**
         * Executes until the matching `end` of the enclosing block.
         * [blockDepth] is informational; branch unwinding is by WasmFlow.
         */
        private fun execute(
            reader: ByteReader,
            locals: MutableList<WasmValue>,
            stack: ArrayDeque<WasmValue>,
            funcType: WasmFuncType,
            depth: Int,
            blockDepth: Int,
        ): WasmFlow {
            while (!reader.exhausted) {
                burn()
                val opcode = reader.u8()
                when (opcode) {
                    0x00 -> libFail(LibError.Trap("unreachable executed", "unreachable"))
                    0x01 -> Unit // nop
                    0x02, 0x03 -> { // block / loop
                        val isLoop = opcode == 0x03
                        skipBlockType(reader)
                        val blockStart = reader.pos
                        val labelId = nextLabelId++
                        labels.addLast(labelId)
                        try {
                            while (true) {
                                reader.pos = blockStart
                                when (val flow = execute(reader, locals, stack, funcType, depth, blockDepth + 1)) {
                                    WasmFlow.Normal -> break
                                    WasmFlow.Return -> return WasmFlow.Return
                                    is WasmFlow.Branch -> {
                                        if (flow.targetId != labelId) return flow
                                        if (isLoop) continue
                                        skipEnds(reader, flow.endsToSkip)
                                        break
                                    }
                                }
                            }
                        } finally {
                            labels.remove(labelId)
                        }
                    }
                    0x04 -> { // if
                        skipBlockType(reader)
                        val condition = popI32(stack)
                        val labelId = nextLabelId++
                        labels.addLast(labelId)
                        try {
                            val flow =
                                if (condition != 0) {
                                    val armFlow = execute(reader, locals, stack, funcType, depth, blockDepth + 1)
                                    // Skip an else arm if present.
                                    if (armFlow == WasmFlow.Normal && lastTerminator == WASM_ELSE) {
                                        skipBlock(reader)
                                    }
                                    armFlow
                                } else {
                                    skipBlock(reader)
                                    if (lastTerminator == WASM_ELSE) {
                                        execute(reader, locals, stack, funcType, depth, blockDepth + 1)
                                    } else {
                                        WasmFlow.Normal
                                    }
                                }
                            when (flow) {
                                WasmFlow.Normal -> Unit
                                WasmFlow.Return -> return WasmFlow.Return
                                is WasmFlow.Branch ->
                                    if (flow.targetId == labelId) {
                                        skipEnds(reader, flow.endsToSkip)
                                    } else {
                                        return flow
                                    }
                            }
                        } finally {
                            labels.remove(labelId)
                        }
                    }
                    0x05 -> {
                        lastTerminator = WASM_ELSE
                        return WasmFlow.Normal
                    } // else
                    0x0B -> {
                        lastTerminator = WASM_END
                        return WasmFlow.Normal
                    } // end
                    0x0C -> return branchFlow(Leb128.decodeU32(reader)) // br
                    0x0D -> { // br_if
                        val target = Leb128.decodeU32(reader)
                        if (popI32(stack) != 0) return branchFlow(target)
                    }
                    0x0E -> { // br_table
                        val count = Leb128.decodeU32(reader)
                        val targets = List(count) { Leb128.decodeU32(reader) }
                        val default = Leb128.decodeU32(reader)
                        val index = popI32(stack)
                        return branchFlow(if (index in targets.indices) targets[index] else default)
                    }
                    0x0F -> return WasmFlow.Return // return
                    0x10 -> { // call
                        val index = Leb128.decodeU32(reader)
                        val calleeType =
                            module.functionType(index)
                                ?: libFail(LibError.Trap("call to unknown function $index", "call"))
                        val args = popArgs(stack, calleeType.params.size)
                        val results = callFunction(index, args, depth + 1)
                        results.forEach { stack.addLast(it) }
                    }
                    0x11 -> libFail(LibError.Unsupported("call_indirect in fake runtime", "call_indirect"))
                    0x1A -> pop(stack) // drop
                    0x1B -> { // select
                        val condition = popI32(stack)
                        val b = pop(stack)
                        val a = pop(stack)
                        stack.addLast(if (condition != 0) a else b)
                    }
                    0x1C -> { // select with result type
                        val count = Leb128.decodeU32(reader)
                        repeat(count) { reader.u8() }
                        val condition = popI32(stack)
                        val b = pop(stack)
                        val a = pop(stack)
                        stack.addLast(if (condition != 0) a else b)
                    }
                    0x20 -> stack.addLast(localAt(locals, Leb128.decodeU32(reader))) // local.get
                    0x21 -> { // local.set
                        val index = Leb128.decodeU32(reader)
                        setLocal(locals, index, pop(stack))
                    }
                    0x22 -> { // local.tee
                        val index = Leb128.decodeU32(reader)
                        val value = stack.lastOrNull() ?: libFail(LibError.Trap("stack underflow", "stack"))
                        setLocal(locals, index, value)
                    }
                    0x23 -> { // global.get
                        val index = Leb128.decodeU32(reader)
                        stack.addLast(globals.getOrNull(index) ?: libFail(LibError.Trap("global $index out of range", "global")))
                    }
                    0x24 -> { // global.set
                        val index = Leb128.decodeU32(reader)
                        if (index !in globals.indices) libFail(LibError.Trap("global $index out of range", "global"))
                        globals[index] = pop(stack)
                    }
                    in 0x28..0x3E -> executeMemory(opcode, reader, stack)
                    0x3F -> { // memory.size
                        reader.u8()
                        stack.addLast(WasmValue.I32(memorySizePages().toInt()))
                    }
                    0x40 -> { // memory.grow
                        reader.u8()
                        val delta = popI32(stack)
                        val oldPages = memorySizePages()
                        val newPages = oldPages + delta
                        if (delta < 0 || newPages > budget.maxMemoryPages) {
                            stack.addLast(WasmValue.I32(-1))
                        } else {
                            memory = memory.copyOf((newPages * pageSize).toInt())
                            stack.addLast(WasmValue.I32(oldPages.toInt()))
                        }
                    }
                    0x41 -> stack.addLast(WasmValue.I32(Leb128.decodeI32(reader)))
                    0x42 -> stack.addLast(WasmValue.I64(Leb128.decodeI64(reader)))
                    0x43 -> stack.addLast(WasmValue.F32(reader.f32le()))
                    0x44 -> stack.addLast(WasmValue.F64(reader.f64le()))
                    in 0x45..0xC4 -> executeNumeric(opcode, stack)
                    0xD0 -> {
                        reader.u8()
                        libFail(LibError.Unsupported("ref.null in fake runtime", "ref"))
                    }
                    0xD1 -> libFail(LibError.Unsupported("ref.is_null in fake runtime", "ref"))
                    0xD2 -> {
                        Leb128.decodeU32(reader)
                        libFail(LibError.Unsupported("ref.func in fake runtime", "ref"))
                    }
                    0xFC -> executeMisc(reader, stack)
                    0xFD -> libFail(LibError.Unsupported("SIMD opcode in fake runtime", "simd"))
                    0xFE -> libFail(LibError.Unsupported("atomic opcode in fake runtime", "threads"))
                    else ->
                        libFail(
                            LibError.Unsupported("opcode 0x${opcode.toString(16)} in fake runtime", "opcode-$opcode"),
                        )
                }
            }
            lastTerminator = WASM_END
            return WasmFlow.Normal
        }

        private var lastTerminator: Int = WASM_END

        private fun skipBlockType(reader: ByteReader) {
            val byte = reader.peekU8()
            if (byte == 0x40 || WasmValueType.fromCode(byte) != null) {
                reader.u8()
            } else {
                Leb128.decodeSigned(reader, maxBytes = 5)
            }
        }

        /** Skips to the matching else/end, respecting nesting and immediates. */
        private fun skipBlock(reader: ByteReader) {
            var depth = 0
            while (!reader.exhausted) {
                val opcode = reader.u8()
                when (opcode) {
                    0x02, 0x03, 0x04 -> {
                        depth++
                        skipBlockType(reader)
                    }
                    0x05 ->
                        if (depth == 0) {
                            lastTerminator = WASM_ELSE
                            return
                        }
                    0x0B -> {
                        if (depth == 0) {
                            lastTerminator = WASM_END
                            return
                        }
                        depth--
                    }
                    else -> skipImmediates(opcode, reader)
                }
            }
            lastTerminator = WASM_END
        }

        private fun skipImmediates(
            opcode: Int,
            reader: ByteReader,
        ) {
            when (opcode) {
                0x0C, 0x0D, 0x10, 0x20, 0x21, 0x22, 0x23, 0x24, 0xD2 -> Leb128.decodeU32(reader)
                0x0E -> {
                    val count = Leb128.decodeU32(reader)
                    repeat(count + 1) { Leb128.decodeU32(reader) }
                }
                0x11 -> {
                    Leb128.decodeU32(reader)
                    reader.u8()
                }
                0x1C -> {
                    val n = Leb128.decodeU32(reader)
                    repeat(n) { reader.u8() }
                }
                in 0x28..0x3E -> {
                    Leb128.decodeU32(reader)
                    Leb128.decodeU32(reader)
                }
                0x3F, 0x40, 0xD0 -> reader.u8()
                0x41 -> Leb128.decodeI32(reader)
                0x42 -> Leb128.decodeI64(reader)
                0x43 -> reader.skip(4)
                0x44 -> reader.skip(8)
                0xFC -> {
                    val sub = Leb128.decodeU32(reader)
                    when (sub) {
                        8 -> {
                            Leb128.decodeU32(reader)
                            reader.u8()
                        }
                        9, 11, 13, 15, 17 -> Leb128.decodeU32(reader)
                        10, 12, 14, 16 -> {
                            reader.u8()
                            reader.u8()
                        }
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }

        private fun pop(stack: ArrayDeque<WasmValue>): WasmValue =
            if (stack.isEmpty()) libFail(LibError.Trap("stack underflow", "stack")) else stack.removeLast()

        private fun popI32(stack: ArrayDeque<WasmValue>): Int =
            when (val v = pop(stack)) {
                is WasmValue.I32 -> v.value
                else -> libFail(LibError.Trap("expected i32, got ${v.type.label}", "type"))
            }

        private fun popI64(stack: ArrayDeque<WasmValue>): Long =
            when (val v = pop(stack)) {
                is WasmValue.I64 -> v.value
                is WasmValue.I32 -> v.value.toLong()
                else -> libFail(LibError.Trap("expected i64, got ${v.type.label}", "type"))
            }

        private fun popF64(stack: ArrayDeque<WasmValue>): Double = pop(stack).toDouble()

        private fun popArgs(
            stack: ArrayDeque<WasmValue>,
            count: Int,
        ): List<WasmValue> {
            val args = mutableListOf<WasmValue>()
            repeat(count) { args.add(0, pop(stack)) }
            return args
        }

        private fun localAt(
            locals: List<WasmValue>,
            index: Int,
        ): WasmValue = locals.getOrNull(index) ?: libFail(LibError.Trap("local $index out of range", "local"))

        private fun setLocal(
            locals: MutableList<WasmValue>,
            index: Int,
            value: WasmValue,
        ) {
            if (index !in locals.indices) libFail(LibError.Trap("local $index out of range", "local"))
            locals[index] = value
        }

        private fun executeMemory(
            opcode: Int,
            reader: ByteReader,
            stack: ArrayDeque<WasmValue>,
        ) {
            Leb128.decodeU32(reader) // align
            val offset = Leb128.decodeU32(reader).toLong() and 0xFFFFFFFFL
            // Stores push address then value, so the value pops first.
            val storeBits: Long =
                when (opcode) {
                    0x36, 0x3A, 0x3B -> popI32(stack).toLong()
                    0x37, 0x3C, 0x3D, 0x3E -> popI64(stack)
                    0x38 ->
                        (pop(stack) as? WasmValue.F32)?.value?.toBits()?.toLong()
                            ?: libFail(LibError.Trap("expected f32", "type"))
                    0x39 -> popF64(stack).toBits()
                    else -> 0L
                }
            val address = (popI32(stack).toLong() and 0xFFFFFFFFL) + offset

            fun check(size: Int): Int {
                if (address < 0 || address + size > memory.size) {
                    libFail(LibError.Trap("memory access out of bounds: $address+$size/${memory.size}", "memory"))
                }
                return address.toInt()
            }

            fun loadInt(
                size: Int,
                signed: Boolean,
            ): Long {
                val at = check(size)
                var value = 0L
                for (i in 0 until size) value = value or ((memory[at + i].toLong() and 0xFF) shl (8 * i))
                if (signed && size < 8) {
                    val shift = 64 - size * 8
                    value = (value shl shift) shr shift
                }
                return value
            }

            fun storeInt(
                size: Int,
                value: Long,
            ) {
                val at = check(size)
                for (i in 0 until size) memory[at + i] = (value ushr (8 * i)).toByte()
            }
            when (opcode) {
                0x28 -> stack.addLast(WasmValue.I32(loadInt(4, true).toInt()))
                0x29 -> stack.addLast(WasmValue.I64(loadInt(8, true)))
                0x2A -> stack.addLast(WasmValue.F32(Float.fromBits(loadInt(4, false).toInt())))
                0x2B -> stack.addLast(WasmValue.F64(Double.fromBits(loadInt(8, false))))
                0x2C -> stack.addLast(WasmValue.I32(loadInt(1, true).toInt()))
                0x2D -> stack.addLast(WasmValue.I32(loadInt(1, false).toInt()))
                0x2E -> stack.addLast(WasmValue.I32(loadInt(2, true).toInt()))
                0x2F -> stack.addLast(WasmValue.I32(loadInt(2, false).toInt()))
                0x30 -> stack.addLast(WasmValue.I64(loadInt(1, true)))
                0x31 -> stack.addLast(WasmValue.I64(loadInt(1, false)))
                0x32 -> stack.addLast(WasmValue.I64(loadInt(2, true)))
                0x33 -> stack.addLast(WasmValue.I64(loadInt(2, false)))
                0x34 -> stack.addLast(WasmValue.I64(loadInt(4, true)))
                0x35 -> stack.addLast(WasmValue.I64(loadInt(4, false)))
                0x36 -> storeInt(4, storeBits)
                0x37 -> storeInt(8, storeBits)
                0x38 -> storeInt(4, storeBits)
                0x39 -> storeInt(8, storeBits)
                0x3A -> storeInt(1, storeBits)
                0x3B -> storeInt(2, storeBits)
                0x3C -> storeInt(1, storeBits)
                0x3D -> storeInt(2, storeBits)
                0x3E -> storeInt(4, storeBits)
                else -> libFail(LibError.Unsupported("memory opcode 0x${opcode.toString(16)}", "memory"))
            }
        }

        private fun executeMisc(
            reader: ByteReader,
            stack: ArrayDeque<WasmValue>,
        ) {
            when (val sub = Leb128.decodeU32(reader)) {
                0, 2 -> stack.addLast(WasmValue.I32(saturateI32(popF64(stack)))) // i32.trunc_sat_f32_s / f64_s
                1, 3 -> stack.addLast(WasmValue.I32(saturateU32(popF64(stack))))
                4, 6 -> stack.addLast(WasmValue.I64(saturateI64(popF64(stack))))
                5, 7 -> stack.addLast(WasmValue.I64(saturateU64(popF64(stack))))
                else -> libFail(LibError.Unsupported("misc opcode 0xFC $sub in fake runtime", "misc"))
            }
        }

        private fun saturateU32(v: Double): Int =
            when {
                v.isNaN() -> 0
                v >= 4294967295.0 -> -1
                v <= 0.0 -> 0
                else -> v.toLong().toInt()
            }

        private fun saturateI64(v: Double): Long =
            when {
                v.isNaN() -> 0L
                v >= Long.MAX_VALUE.toDouble() -> Long.MAX_VALUE
                v <= Long.MIN_VALUE.toDouble() -> Long.MIN_VALUE
                else -> v.toLong()
            }

        private fun saturateU64(v: Double): Long =
            when {
                v.isNaN() -> 0L
                v >= 18446744073709551615.0 -> -1L
                v <= 0.0 -> 0L
                else -> v.toULong().toLong()
            }

        private fun saturateI32(v: Double): Int =
            when {
                v.isNaN() -> 0
                v >= Int.MAX_VALUE.toDouble() -> Int.MAX_VALUE
                v <= Int.MIN_VALUE.toDouble() -> Int.MIN_VALUE
                else -> v.toInt()
            }

        private fun executeNumeric(
            opcode: Int,
            stack: ArrayDeque<WasmValue>,
        ) {
            fun i32Binary(f: (Int, Int) -> Int) {
                val b = popI32(stack)
                val a = popI32(stack)
                stack.addLast(WasmValue.I32(f(a, b)))
            }

            fun i32Compare(f: (Int, Int) -> Boolean) {
                val b = popI32(stack)
                val a = popI32(stack)
                stack.addLast(WasmValue.I32(if (f(a, b)) 1 else 0))
            }

            fun i64Binary(f: (Long, Long) -> Long) {
                val b = popI64(stack)
                val a = popI64(stack)
                stack.addLast(WasmValue.I64(f(a, b)))
            }

            fun i64Compare(f: (Long, Long) -> Boolean) {
                val b = popI64(stack)
                val a = popI64(stack)
                stack.addLast(WasmValue.I32(if (f(a, b)) 1 else 0))
            }

            fun f64Binary(f: (Double, Double) -> Double) {
                val b = popF64(stack)
                val a = popF64(stack)
                stack.addLast(WasmValue.F64(f(a, b)))
            }

            fun f64Compare(f: (Double, Double) -> Boolean) {
                val b = popF64(stack)
                val a = popF64(stack)
                stack.addLast(WasmValue.I32(if (f(a, b)) 1 else 0))
            }

            fun f32Binary(f: (Float, Float) -> Float) {
                val b = popF64(stack).toFloat()
                val a = popF64(stack).toFloat()
                stack.addLast(WasmValue.F32(f(a, b)))
            }

            when (opcode) {
                // i32 comparisons / arithmetic
                0x45 -> stack.addLast(WasmValue.I32(if (popI32(stack) == 0) 1 else 0))
                0x46 -> i32Compare { a, b -> a == b }
                0x47 -> i32Compare { a, b -> a != b }
                0x48 -> i32Compare { a, b -> a < b }
                0x49 -> i32Compare { a, b -> a.toUInt() < b.toUInt() }
                0x4A -> i32Compare { a, b -> a > b }
                0x4B -> i32Compare { a, b -> a.toUInt() > b.toUInt() }
                0x4C -> i32Compare { a, b -> a <= b }
                0x4D -> i32Compare { a, b -> a.toUInt() <= b.toUInt() }
                0x4E -> i32Compare { a, b -> a >= b }
                0x4F -> i32Compare { a, b -> a.toUInt() >= b.toUInt() }
                0x50 -> stack.addLast(WasmValue.I32(if (popI64(stack) == 0L) 1 else 0))
                0x51 -> i64Compare { a, b -> a == b }
                0x52 -> i64Compare { a, b -> a != b }
                0x53 -> i64Compare { a, b -> a < b }
                0x54 -> i64Compare { a, b -> a.toULong() < b.toULong() }
                0x55 -> i64Compare { a, b -> a > b }
                0x56 -> i64Compare { a, b -> a.toULong() > b.toULong() }
                0x57 -> i64Compare { a, b -> a <= b }
                0x58 -> i64Compare { a, b -> a.toULong() <= b.toULong() }
                0x59 -> i64Compare { a, b -> a >= b }
                0x5A -> i64Compare { a, b -> a.toULong() >= b.toULong() }
                0x5B -> {
                    val b = popF64(stack)
                    val a = popF64(stack)
                    stack.addLast(WasmValue.I32(if (a == b) 1 else 0))
                }
                0x5C -> {
                    val b = popF64(stack)
                    val a = popF64(stack)
                    stack.addLast(WasmValue.I32(if (a != b) 1 else 0))
                }
                0x5D -> {
                    val b = popF64(stack)
                    val a = popF64(stack)
                    stack.addLast(WasmValue.I32(if (a < b) 1 else 0))
                }
                0x5E -> {
                    val b = popF64(stack)
                    val a = popF64(stack)
                    stack.addLast(WasmValue.I32(if (a > b) 1 else 0))
                }
                0x5F -> {
                    val b = popF64(stack)
                    val a = popF64(stack)
                    stack.addLast(WasmValue.I32(if (a <= b) 1 else 0))
                }
                0x60 -> {
                    val b = popF64(stack)
                    val a = popF64(stack)
                    stack.addLast(WasmValue.I32(if (a >= b) 1 else 0))
                }
                0x61 -> f64Compare { a, b -> a == b }
                0x62 -> f64Compare { a, b -> a != b }
                0x63 -> f64Compare { a, b -> a < b }
                0x64 -> f64Compare { a, b -> a > b }
                0x65 -> f64Compare { a, b -> a <= b }
                0x66 -> f64Compare { a, b -> a >= b }
                0x67 -> stack.addLast(WasmValue.I32(Integer.numberOfLeadingZeros(popI32(stack))))
                0x68 -> stack.addLast(WasmValue.I32(Integer.numberOfTrailingZeros(popI32(stack))))
                0x69 -> stack.addLast(WasmValue.I32(Integer.bitCount(popI32(stack))))
                0x6A -> i32Binary { a, b -> a + b }
                0x6B -> i32Binary { a, b -> a - b }
                0x6C -> i32Binary { a, b -> a * b }
                0x6D ->
                    i32Binary { a, b ->
                        if (b == 0) libFail(LibError.Trap("integer divide by zero", "div-zero"))
                        if (a == Int.MIN_VALUE && b == -1) libFail(LibError.Trap("integer overflow", "overflow"))
                        a / b
                    }
                0x6E ->
                    i32Binary { a, b ->
                        if (b == 0) libFail(LibError.Trap("integer divide by zero", "div-zero"))
                        (a.toUInt() / b.toUInt()).toInt()
                    }
                0x6F ->
                    i32Binary { a, b ->
                        if (b == 0) libFail(LibError.Trap("integer remainder by zero", "div-zero"))
                        a % b
                    }
                0x70 ->
                    i32Binary { a, b ->
                        if (b == 0) libFail(LibError.Trap("integer remainder by zero", "div-zero"))
                        (a.toUInt() % b.toUInt()).toInt()
                    }
                0x71 -> i32Binary { a, b -> a and b }
                0x72 -> i32Binary { a, b -> a or b }
                0x73 -> i32Binary { a, b -> a xor b }
                0x74 -> i32Binary { a, b -> a shl (b and 31) }
                0x75 -> i32Binary { a, b -> a shr (b and 31) }
                0x76 -> i32Binary { a, b -> a ushr (b and 31) }
                0x77 -> i32Binary { a, b -> Integer.rotateLeft(a, b and 31) }
                0x78 -> i32Binary { a, b -> Integer.rotateRight(a, b and 31) }
                0x79 ->
                    stack.addLast(
                        WasmValue.I64(
                            java.lang.Long
                                .numberOfLeadingZeros(popI64(stack))
                                .toLong(),
                        ),
                    )
                0x7A ->
                    stack.addLast(
                        WasmValue.I64(
                            java.lang.Long
                                .numberOfTrailingZeros(popI64(stack))
                                .toLong(),
                        ),
                    )
                0x7B ->
                    stack.addLast(
                        WasmValue.I64(
                            java.lang.Long
                                .bitCount(popI64(stack))
                                .toLong(),
                        ),
                    )
                0x7C -> i64Binary { a, b -> a + b }
                0x7D -> i64Binary { a, b -> a - b }
                0x7E -> i64Binary { a, b -> a * b }
                0x7F ->
                    i64Binary { a, b ->
                        if (b == 0L) libFail(LibError.Trap("integer divide by zero", "div-zero"))
                        if (a == Long.MIN_VALUE && b == -1L) libFail(LibError.Trap("integer overflow", "overflow"))
                        a / b
                    }
                0x80 ->
                    i64Binary { a, b ->
                        if (b == 0L) libFail(LibError.Trap("integer divide by zero", "div-zero"))
                        (a.toULong() / b.toULong()).toLong()
                    }
                0x81 ->
                    i64Binary { a, b ->
                        if (b == 0L) libFail(LibError.Trap("integer remainder by zero", "div-zero"))
                        a % b
                    }
                0x82 ->
                    i64Binary { a, b ->
                        if (b == 0L) libFail(LibError.Trap("integer remainder by zero", "div-zero"))
                        (a.toULong() % b.toULong()).toLong()
                    }
                0x83 -> i64Binary { a, b -> a and b }
                0x84 -> i64Binary { a, b -> a or b }
                0x85 -> i64Binary { a, b -> a xor b }
                0x86 -> i64Binary { a, b -> a shl (b.toInt() and 63) }
                0x87 -> i64Binary { a, b -> a shr (b.toInt() and 63) }
                0x88 -> i64Binary { a, b -> a ushr (b.toInt() and 63) }
                0x89 -> i64Binary { a, b -> java.lang.Long.rotateLeft(a, b.toInt() and 63) }
                0x8A -> i64Binary { a, b -> java.lang.Long.rotateRight(a, b.toInt() and 63) }
                0x8B -> stack.addLast(WasmValue.F32(abs(popF64(stack).toFloat())))
                0x8C -> stack.addLast(WasmValue.F32(-popF64(stack).toFloat()))
                0x8D -> stack.addLast(WasmValue.F32(kotlin.math.ceil(popF64(stack).toFloat())))
                0x8E -> stack.addLast(WasmValue.F32(kotlin.math.floor(popF64(stack).toFloat())))
                0x8F -> stack.addLast(WasmValue.F32(kotlin.math.truncate(popF64(stack).toFloat())))
                0x90 -> stack.addLast(WasmValue.F32(kotlin.math.round(popF64(stack).toFloat())))
                0x91 -> stack.addLast(WasmValue.F32(kotlin.math.sqrt(popF64(stack).toFloat())))
                0x92 -> f32Binary { a, b -> a + b }
                0x93 -> f32Binary { a, b -> a - b }
                0x94 -> f32Binary { a, b -> a * b }
                0x95 -> f32Binary { a, b -> a / b }
                0x96 -> f32Binary { a, b -> minOf(a, b) }
                0x97 -> f32Binary { a, b -> maxOf(a, b) }
                0x98 -> f32Binary { a, b -> if (b < 0) -abs(a) else abs(a) }
                0x99 -> stack.addLast(WasmValue.F64(abs(popF64(stack))))
                0x9A -> stack.addLast(WasmValue.F64(-popF64(stack)))
                0x9B -> stack.addLast(WasmValue.F64(kotlin.math.ceil(popF64(stack))))
                0x9C -> stack.addLast(WasmValue.F64(kotlin.math.floor(popF64(stack))))
                0x9D -> stack.addLast(WasmValue.F64(kotlin.math.truncate(popF64(stack))))
                0x9E -> stack.addLast(WasmValue.F64(kotlin.math.round(popF64(stack))))
                0x9F -> stack.addLast(WasmValue.F64(kotlin.math.sqrt(popF64(stack))))
                0xA0 -> f64Binary { a, b -> a + b }
                0xA1 -> f64Binary { a, b -> a - b }
                0xA2 -> f64Binary { a, b -> a * b }
                0xA3 -> f64Binary { a, b -> a / b }
                0xA4 -> f64Binary { a, b -> minOf(a, b) }
                0xA5 -> f64Binary { a, b -> maxOf(a, b) }
                0xA6 -> f64Binary { a, b -> if (b < 0) -abs(a) else abs(a) }
                // Conversions
                0xA7 -> stack.addLast(WasmValue.I32(popI64(stack).toInt()))
                0xA8 -> stack.addLast(WasmValue.I32(truncateF64ToI32(popF64(stack))))
                0xA9 -> stack.addLast(WasmValue.I32(truncateF64ToU32(popF64(stack))))
                0xAA -> stack.addLast(WasmValue.I32(truncateF64ToI32(popF64(stack))))
                0xAB -> stack.addLast(WasmValue.I32(truncateF64ToU32(popF64(stack))))
                0xAC -> stack.addLast(WasmValue.I64(popI32(stack).toLong()))
                0xAD -> stack.addLast(WasmValue.I64((popI32(stack).toUInt()).toLong()))
                0xAE -> stack.addLast(WasmValue.I64(truncateF64ToI64(popF64(stack))))
                0xAF -> stack.addLast(WasmValue.I64(truncateF64ToU64(popF64(stack))))
                0xB0 -> stack.addLast(WasmValue.I64(truncateF64ToI64(popF64(stack))))
                0xB1 -> stack.addLast(WasmValue.I64(truncateF64ToU64(popF64(stack))))
                0xB2 -> stack.addLast(WasmValue.F32(popI32(stack).toFloat()))
                0xB3 -> stack.addLast(WasmValue.F32(popI32(stack).toUInt().toFloat()))
                0xB4 -> stack.addLast(WasmValue.F32(popI64(stack).toFloat()))
                0xB5 -> stack.addLast(WasmValue.F32(popI64(stack).toULong().toFloat()))
                0xB6 -> stack.addLast(WasmValue.F32(popF64(stack).toFloat()))
                0xB7 -> stack.addLast(WasmValue.F64(popI32(stack).toDouble()))
                0xB8 -> stack.addLast(WasmValue.F64(popI32(stack).toUInt().toDouble()))
                0xB9 -> stack.addLast(WasmValue.F64(popI64(stack).toDouble()))
                0xBA -> stack.addLast(WasmValue.F64(popI64(stack).toULong().toDouble()))
                0xBB -> stack.addLast(WasmValue.F64(popF64(stack)))
                0xBC -> stack.addLast(WasmValue.I32(popF64(stack).toFloat().toBits()))
                0xBD -> stack.addLast(WasmValue.I64(popF64(stack).toBits()))
                0xBE -> stack.addLast(WasmValue.F32(Float.fromBits(popI32(stack))))
                0xBF -> stack.addLast(WasmValue.F64(Double.fromBits(popI64(stack))))
                0xC0 -> stack.addLast(WasmValue.I32(popI32(stack).toByte().toInt()))
                0xC1 -> stack.addLast(WasmValue.I32(popI32(stack).toShort().toInt()))
                0xC2 -> stack.addLast(WasmValue.I64(popI64(stack).toByte().toLong()))
                0xC3 -> stack.addLast(WasmValue.I64(popI64(stack).toShort().toLong()))
                0xC4 -> stack.addLast(WasmValue.I64(popI64(stack).toInt().toLong()))
                else -> libFail(LibError.Unsupported("numeric opcode 0x${opcode.toString(16)}", "opcode"))
            }
        }

        private fun truncateF64ToI32(v: Double): Int {
            if (v.isNaN()) libFail(LibError.Trap("invalid conversion to integer", "conversion"))
            if (v >= 2147483648.0 || v <= -2147483649.0) libFail(LibError.Trap("integer overflow", "conversion"))
            return v.toInt()
        }

        private fun truncateF64ToU32(v: Double): Int {
            if (v.isNaN()) libFail(LibError.Trap("invalid conversion to integer", "conversion"))
            if (v >= 4294967296.0 || v <= -1.0) libFail(LibError.Trap("integer overflow", "conversion"))
            return v.toLong().toInt()
        }

        private fun truncateF64ToI64(v: Double): Long {
            if (v.isNaN()) libFail(LibError.Trap("invalid conversion to integer", "conversion"))
            if (v >= 9223372036854775808.0 || v < -9223372036854775808.0) {
                libFail(LibError.Trap("integer overflow", "conversion"))
            }
            return v.toLong()
        }

        private fun truncateF64ToU64(v: Double): Long {
            if (v.isNaN()) libFail(LibError.Trap("invalid conversion to integer", "conversion"))
            if (v >= 18446744073709551616.0 || v <= -1.0) libFail(LibError.Trap("integer overflow", "conversion"))
            return v.toULong().toLong()
        }
    }
}

/** Builder for tiny hand-written modules (tests, fixtures, preset stubs). */
class WasmModuleBuilder {
    private val types = mutableListOf<WasmFuncType>()
    private val imports = mutableListOf<WasmImport>()
    private val functions = mutableListOf<Pair<Int, WasmFunctionBody>>()
    private val exports = mutableListOf<WasmExport>()
    private var memoryPages: Long? = null
    private var memoryMaxPages: Long? = null

    fun type(
        params: List<WasmValueType>,
        results: List<WasmValueType>,
    ): Int {
        val type = WasmFuncType(params, results)
        val existing = types.indexOf(type)
        if (existing >= 0) return existing
        types += type
        return types.size - 1
    }

    fun importFunction(
        module: String,
        name: String,
        typeIndex: Int,
    ): Int {
        imports += WasmImport(module, name, WasmImportKind.FUNCTION, typeIndex = typeIndex)
        return imports.count { it.kind == WasmImportKind.FUNCTION } - 1
    }

    fun memory(
        minPages: Long,
        maxPages: Long? = null,
    ): WasmModuleBuilder =
        apply {
            memoryPages = minPages
            memoryMaxPages = maxPages
        }

    fun function(
        typeIndex: Int,
        locals: List<WasmValueType>,
        code: ByteArray,
    ): Int {
        functions += typeIndex to WasmFunctionBody(locals, code, typeIndex)
        return imports.count { it.kind == WasmImportKind.FUNCTION } + functions.size - 1
    }

    fun exportFunction(
        name: String,
        functionIndex: Int,
    ): WasmModuleBuilder =
        apply {
            exports += WasmExport(name, WasmExportKind.FUNCTION, functionIndex)
        }

    fun exportMemory(name: String = "memory"): WasmModuleBuilder =
        apply {
            exports += WasmExport(name, WasmExportKind.MEMORY, 0)
        }

    fun build(): ByteArray {
        val out = ByteWriter()
        out.bytes(byteArrayOf(0, 0x61, 0x73, 0x6D))
        out.u32le(1)

        fun section(
            id: Int,
            body: ByteArray,
        ) {
            out.u8(id)
            out.bytes(Leb128.encodeUnsigned(body.size.toLong()))
            out.bytes(body)
        }

        fun vector(
            count: Int,
            write: (ByteWriter) -> Unit,
        ): ByteArray {
            val w = ByteWriter()
            w.bytes(Leb128.encodeUnsigned(count.toLong()))
            write(w)
            return w.toByteArray()
        }

        fun name(
            w: ByteWriter,
            text: String,
        ) {
            val bytes = text.encodeToByteArray()
            w.bytes(Leb128.encodeUnsigned(bytes.size.toLong()))
            w.bytes(bytes)
        }
        if (types.isNotEmpty()) {
            section(
                1,
                vector(types.size) { w ->
                    for (type in types) {
                        w.u8(0x60)
                        w.bytes(Leb128.encodeUnsigned(type.params.size.toLong()))
                        type.params.forEach { w.u8(it.code) }
                        w.bytes(Leb128.encodeUnsigned(type.results.size.toLong()))
                        type.results.forEach { w.u8(it.code) }
                    }
                },
            )
        }
        if (imports.isNotEmpty()) {
            section(
                2,
                vector(imports.size) { w ->
                    for (imp in imports) {
                        name(w, imp.module)
                        name(w, imp.name)
                        when (imp.kind) {
                            WasmImportKind.FUNCTION -> {
                                w.u8(0)
                                w.bytes(Leb128.encodeUnsigned((imp.typeIndex ?: 0).toLong()))
                            }
                            else -> libFail(LibError.Unsupported("builder import kind ${imp.kind}", "builder"))
                        }
                    }
                },
            )
        }
        if (functions.isNotEmpty()) {
            section(
                3,
                vector(functions.size) { w ->
                    for ((typeIndex, _) in functions) w.bytes(Leb128.encodeUnsigned(typeIndex.toLong()))
                },
            )
        }
        memoryPages?.let { min ->
            section(
                5,
                vector(1) { w ->
                    if (memoryMaxPages != null) {
                        w.bytes(Leb128.encodeUnsigned(1))
                        w.bytes(Leb128.encodeUnsigned(min))
                        w.bytes(Leb128.encodeUnsigned(memoryMaxPages!!))
                    } else {
                        w.bytes(Leb128.encodeUnsigned(0))
                        w.bytes(Leb128.encodeUnsigned(min))
                    }
                },
            )
        }
        if (exports.isNotEmpty()) {
            section(
                7,
                vector(exports.size) { w ->
                    for (export in exports) {
                        name(w, export.name)
                        w.u8(
                            when (export.kind) {
                                WasmExportKind.FUNCTION -> 0
                                WasmExportKind.TABLE -> 1
                                WasmExportKind.MEMORY -> 2
                                WasmExportKind.GLOBAL -> 3
                            },
                        )
                        w.bytes(Leb128.encodeUnsigned(export.index.toLong()))
                    }
                },
            )
        }
        if (functions.isNotEmpty()) {
            section(
                10,
                vector(functions.size) { w ->
                    for ((_, body) in functions) {
                        val bodyWriter = ByteWriter()
                        // Group consecutive locals of the same type.
                        val groups = mutableListOf<Pair<Int, WasmValueType>>()
                        for (local in body.locals) {
                            val last = groups.lastOrNull()
                            if (last != null && last.second == local) {
                                groups[groups.size - 1] = (last.first + 1) to local
                            } else {
                                groups += 1 to local
                            }
                        }
                        bodyWriter.bytes(Leb128.encodeUnsigned(groups.size.toLong()))
                        for ((count, type) in groups) {
                            bodyWriter.bytes(Leb128.encodeUnsigned(count.toLong()))
                            bodyWriter.u8(type.code)
                        }
                        bodyWriter.bytes(body.code)
                        val bodyBytes = bodyWriter.toByteArray()
                        w.bytes(Leb128.encodeUnsigned(bodyBytes.size.toLong()))
                        w.bytes(bodyBytes)
                    }
                },
            )
        }
        return out.toByteArray()
    }
}

/** Opcode helpers for hand-assembling fixture functions. */
object WasmAsm {
    fun i32Const(value: Int): ByteArray = byteArrayOf(0x41) + Leb128.encodeSigned(value.toLong())

    fun i64Const(value: Long): ByteArray = byteArrayOf(0x42) + Leb128.encodeSigned(value)

    fun localGet(index: Int): ByteArray = byteArrayOf(0x20) + Leb128.encodeUnsigned(index.toLong())

    fun localSet(index: Int): ByteArray = byteArrayOf(0x21) + Leb128.encodeUnsigned(index.toLong())

    fun call(index: Int): ByteArray = byteArrayOf(0x10) + Leb128.encodeUnsigned(index.toLong())

    fun block(blockType: Int = 0x40): ByteArray = byteArrayOf(0x02, blockType.toByte())

    fun loop(blockType: Int = 0x40): ByteArray = byteArrayOf(0x03, blockType.toByte())

    fun ifBlock(blockType: Int = 0x40): ByteArray = byteArrayOf(0x04, blockType.toByte())

    fun br(depth: Int): ByteArray = byteArrayOf(0x0C) + Leb128.encodeUnsigned(depth.toLong())

    fun brIf(depth: Int): ByteArray = byteArrayOf(0x0D) + Leb128.encodeUnsigned(depth.toLong())

    val END: ByteArray = byteArrayOf(0x0B)
    val ELSE: ByteArray = byteArrayOf(0x05)
    val RETURN: ByteArray = byteArrayOf(0x0F)
    val DROP: ByteArray = byteArrayOf(0x1A)
    val I32_ADD: ByteArray = byteArrayOf(0x6A)
    val I32_SUB: ByteArray = byteArrayOf(0x6B)
    val I32_MUL: ByteArray = byteArrayOf(0x6C)
    val I32_EQZ: ByteArray = byteArrayOf(0x45)
    val I32_LT_S: ByteArray = byteArrayOf(0x48)
    val I32_GE_S: ByteArray = byteArrayOf(0x4E)

    fun concat(vararg parts: ByteArray): ByteArray {
        val size = parts.sumOf { it.size }
        val out = ByteArray(size)
        var pos = 0
        for (part in parts) {
            part.copyInto(out, pos)
            pos += part.size
        }
        return out
    }
}
