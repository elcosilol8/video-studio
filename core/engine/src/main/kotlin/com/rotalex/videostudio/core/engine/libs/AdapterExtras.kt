package com.rotalex.videostudio.core.engine.libs

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cross-adapter glue (#96): the pieces that make the chosen libraries
 * usable as one system — PNG encoding for previews/goldens, zip
 * writing for dotLottie export, applying dynamic properties back into
 * Lottie JSON, a typed scene schema for JS preset scripts, a memory
 * ABI for Wasm plugins, font subset planning, and biquad/compressor
 * DSP for the audio path. All deterministic, all owned code.
 */

// ---------------------------------------------------------------------------
// PNG encoder (real; previews and golden images without a codec library)
// ---------------------------------------------------------------------------

object PngEncoder {
    fun encode(pixels: PixelBuffer): ByteArray {
        val writer = ByteWriter()
        writer.bytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteWriter()
        ihdr.u32be(pixels.width.toLong())
        ihdr.u32be(pixels.height.toLong())
        ihdr.u8(8) // bit depth
        ihdr.u8(6) // RGBA
        ihdr.u8(0)
        ihdr.u8(0)
        ihdr.u8(0)
        writeChunk(writer, "IHDR", ihdr.toByteArray())

        // Raw scanlines with per-row filter choice (None vs Sub vs Up by
        // sum of absolute signed bytes — the standard heuristic).
        val raw = ByteWriter(pixels.height * (1 + pixels.width * 4))
        var previousRow = ByteArray(pixels.width * 4)
        for (y in 0 until pixels.height) {
            val row = ByteArray(pixels.width * 4)
            for (x in 0 until pixels.width) {
                val pixel = pixels[x, y]
                row[x * 4] = ((pixel ushr 16) and 0xFF).toByte()
                row[x * 4 + 1] = ((pixel ushr 8) and 0xFF).toByte()
                row[x * 4 + 2] = (pixel and 0xFF).toByte()
                row[x * 4 + 3] = ((pixel ushr 24) and 0xFF).toByte()
            }
            val candidates =
                listOf(
                    0 to row,
                    1 to filterSub(row),
                    2 to filterUp(row, previousRow),
                    3 to filterAverage(row, previousRow),
                    4 to filterPaeth(row, previousRow),
                )
            val (filterType, filtered) =
                candidates.minByOrNull { (_, data) ->
                    data.sumOf { abs(it.toInt()) }
                }!!
            raw.u8(filterType)
            raw.bytes(filtered)
            previousRow = row
        }
        val compressed = deflateZlib(raw.toByteArray())
        writeChunk(writer, "IDAT", compressed)
        writeChunk(writer, "IEND", ByteArray(0))
        return writer.toByteArray()
    }

    private fun writeChunk(
        writer: ByteWriter,
        type: String,
        data: ByteArray,
    ) {
        writer.u32be(data.size.toLong())
        val crcStart = writer.size
        writer.ascii(type)
        writer.bytes(data)
        val bytes = writer.toByteArray()
        val crc = Deterministic.crc32(bytes, crcStart, 4 + data.size)
        writer.u32be(crc.toLong() and 0xFFFFFFFFL)
    }

    private fun filterSub(row: ByteArray): ByteArray {
        val out = ByteArray(row.size)
        for (i in row.indices) {
            val left = if (i >= 4) row[i - 4].toInt() and 0xFF else 0
            out[i] = ((row[i].toInt() and 0xFF) - left).toByte()
        }
        return out
    }

    private fun filterUp(
        row: ByteArray,
        previous: ByteArray,
    ): ByteArray {
        val out = ByteArray(row.size)
        for (i in row.indices) {
            out[i] = ((row[i].toInt() and 0xFF) - (previous[i].toInt() and 0xFF)).toByte()
        }
        return out
    }

    private fun filterAverage(
        row: ByteArray,
        previous: ByteArray,
    ): ByteArray {
        val out = ByteArray(row.size)
        for (i in row.indices) {
            val left = if (i >= 4) row[i - 4].toInt() and 0xFF else 0
            val up = previous[i].toInt() and 0xFF
            out[i] = ((row[i].toInt() and 0xFF) - (left + up) / 2).toByte()
        }
        return out
    }

    private fun filterPaeth(
        row: ByteArray,
        previous: ByteArray,
    ): ByteArray {
        val out = ByteArray(row.size)
        for (i in row.indices) {
            val a = if (i >= 4) row[i - 4].toInt() and 0xFF else 0
            val b = previous[i].toInt() and 0xFF
            val c = if (i >= 4) previous[i - 4].toInt() and 0xFF else 0
            out[i] = ((row[i].toInt() and 0xFF) - paethPredictor(a, b, c)).toByte()
        }
        return out
    }

    fun paethPredictor(
        a: Int,
        b: Int,
        c: Int,
    ): Int {
        val p = a + b - c
        val pa = abs(p - a)
        val pb = abs(p - b)
        val pc = abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    private fun deflateZlib(data: ByteArray): ByteArray {
        val deflater = java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION, false)
        try {
            deflater.setInput(data)
            deflater.finish()
            val buffer = ByteArray(data.size + 1024)
            var total = 0
            while (!deflater.finished()) {
                total += deflater.deflate(buffer, total, buffer.size - total)
            }
            return buffer.copyOf(total)
        } finally {
            deflater.end()
        }
    }
}

// ---------------------------------------------------------------------------
// Zip writer + dotLottie export
// ---------------------------------------------------------------------------

object ZipWriter {
    data class Entry(
        val name: String,
        val data: ByteArray,
        val deflate: Boolean = true,
    ) {
        override fun equals(other: Any?): Boolean = other is Entry && name == other.name && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * name.hashCode() + data.contentHashCode()
    }

    /**
     * Deterministic zip: fixed DOS timestamp (1980-01-01), entries in
     * given order, no extra fields. Same input, same bytes — required
     * for content-addressed preset packs.
     */
    fun write(entries: List<Entry>): ByteArray {
        val writer = ByteWriter()

        data class Central(
            val name: String,
            val method: Int,
            val crc: Long,
            val compressedSize: Int,
            val size: Int,
            val offset: Int,
        )
        val centrals = mutableListOf<Central>()
        for (entry in entries) {
            require(!entry.name.contains("..") && !entry.name.startsWith("/")) {
                "unsafe zip entry name ${entry.name}"
            }
            val offset = writer.size
            val crc = Deterministic.crc32(entry.data).toLong() and 0xFFFFFFFFL
            val compressed =
                if (entry.deflate && entry.data.size > 64) {
                    deflateRaw(entry.data)
                } else {
                    entry.data
                }
            val method = if (compressed !== entry.data && compressed.size < entry.data.size) 8 else 0
            val payload = if (method == 8) compressed else entry.data
            writer.u32le(0x04034b50)
            writer.u16le(20)
            writer.u16le(0x0800) // UTF-8 flag
            writer.u16le(method)
            writer.u16le(0)
            writer.u16le(0x21) // 1980-01-01
            writer.u32le(crc)
            writer.u32le(payload.size.toLong())
            writer.u32le(entry.data.size.toLong())
            writer.u16le(entry.name.encodeToByteArray().size)
            writer.u16le(0)
            writer.bytes(entry.name.encodeToByteArray())
            writer.bytes(payload)
            centrals += Central(entry.name, method, crc, payload.size, entry.data.size, offset)
        }
        val directoryOffset = writer.size
        for (central in centrals) {
            writer.u32le(0x02014b50)
            writer.u16le(20)
            writer.u16le(20)
            writer.u16le(0x0800)
            writer.u16le(central.method)
            writer.u16le(0)
            writer.u16le(0x21)
            writer.u32le(central.crc)
            writer.u32le(central.compressedSize.toLong())
            writer.u32le(central.size.toLong())
            writer.u16le(central.name.encodeToByteArray().size)
            writer.u16le(0)
            writer.u16le(0)
            writer.u16le(0)
            writer.u16le(0)
            writer.u32le(0)
            writer.u32le(central.offset.toLong())
            writer.bytes(central.name.encodeToByteArray())
        }
        val directorySize = writer.size - directoryOffset
        writer.u32le(0x06054b50)
        writer.u16le(0)
        writer.u16le(0)
        writer.u16le(centrals.size)
        writer.u16le(centrals.size)
        writer.u32le(directorySize.toLong())
        writer.u32le(directoryOffset.toLong())
        writer.u16le(0)
        return writer.toByteArray()
    }

    private fun deflateRaw(data: ByteArray): ByteArray {
        val deflater = java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val buffer = ByteArray(data.size + 64)
            var total = 0
            while (!deflater.finished()) {
                total += deflater.deflate(buffer, total, buffer.size - total)
            }
            return buffer.copyOf(total)
        } finally {
            deflater.end()
        }
    }
}

object DotLottieWriter {
    fun write(
        animations: Map<String, String>,
        images: Map<String, ByteArray> = emptyMap(),
        generator: String = "video-studio",
        author: String = "",
    ): ByteArray {
        require(animations.isNotEmpty()) { "dotLottie needs at least one animation" }
        val manifest =
            jsonObj {
                put("version", "1.0")
                put("generator", generator)
                if (author.isNotEmpty()) put("author", author)
                put(
                    "animations",
                    JsonValue.Arr(
                        animations.keys.sorted().map { id ->
                            jsonObj { put("id", id) }
                        },
                    ),
                )
            }
        val entries = mutableListOf<ZipWriter.Entry>()
        entries += ZipWriter.Entry("manifest.json", manifest.render().encodeToByteArray())
        for ((id, json) in animations.toSortedMap()) {
            entries += ZipWriter.Entry(DotLottie.animationPath(id), json.encodeToByteArray())
        }
        for ((name, bytes) in images.toSortedMap()) {
            entries += ZipWriter.Entry("images/$name", bytes, deflate = false)
        }
        return ZipWriter.write(entries)
    }
}

// ---------------------------------------------------------------------------
// Applying dynamic properties back into Lottie JSON (export variant)
// ---------------------------------------------------------------------------

object LottieDynamicApplier {
    /**
     * Returns new Lottie JSON with recolor/text/opacity applied to
     * matching layers, so a variant can be exported as a standalone
     * file (e.g. per-account brand color) instead of only at runtime.
     */
    fun apply(
        json: String,
        properties: List<DynamicProperty>,
    ): LibResult<String> =
        JsonParser.parse(json).map { root ->
            val obj = root as? JsonValue.Obj ?: libFail(LibError.InvalidInput("Lottie root must be object"))
            val layers = obj.arr("layers") ?: return@map obj.render()
            val newLayers =
                layers.items.map { item ->
                    val layer = item as? JsonValue.Obj ?: return@map item
                    applyToLayer(layer, properties)
                }
            obj.with("layers", JsonValue.Arr(newLayers)).render()
        }

    private fun applyToLayer(
        layer: JsonValue.Obj,
        properties: List<DynamicProperty>,
    ): JsonValue.Obj {
        val name = layer.str("nm") ?: ""
        var result = layer
        for (property in properties) {
            if (!property.matches(name)) continue
            result =
                when (property) {
                    is DynamicProperty.Recolor -> recolorLayer(result, property.color)
                    is DynamicProperty.SetText -> setLayerText(result, property.text)
                    is DynamicProperty.SetOpacity -> setLayerOpacity(result, property.opacity)
                    is DynamicProperty.SetProgress -> result
                }
        }
        return result
    }

    private fun recolorLayer(
        layer: JsonValue.Obj,
        color: Rgba,
    ): JsonValue.Obj {
        var result = layer
        if (result.has("sc")) {
            result = result.with("sc", JsonValue.Str(color.toHex().lowercase()))
        }
        val shapes = result.arr("shapes")
        if (shapes != null) {
            result =
                result.with(
                    "shapes",
                    JsonValue.Arr(shapes.items.map { recolorShape(it, color) }),
                )
        }
        return result
    }

    private fun recolorShape(
        shape: JsonValue,
        color: Rgba,
    ): JsonValue {
        val obj = shape as? JsonValue.Obj ?: return shape
        var result = obj
        if (obj.str("ty") == "fl" || obj.str("ty") == "st") {
            val colorJson =
                jsonObj {
                    put("a", 0)
                    put(
                        "k",
                        JsonValue.Arr(
                            listOf(
                                JsonValue.Num.of(color.r),
                                JsonValue.Num.of(color.g),
                                JsonValue.Num.of(color.b),
                                JsonValue.Num.of(color.a),
                            ),
                        ),
                    )
                }
            result = result.with("c", colorJson)
        }
        val items = result.arr("it")
        if (items != null) {
            result = result.with("it", JsonValue.Arr(items.items.map { recolorShape(it, color) }))
        }
        return result
    }

    private fun setLayerText(
        layer: JsonValue.Obj,
        text: String,
    ): JsonValue.Obj {
        val t = layer.obj("t") ?: return layer
        val d = t.obj("d") ?: return layer
        val k = d.arr("k") ?: return layer
        val first = k.items.firstOrNull() as? JsonValue.Obj ?: return layer
        val s = first.obj("s") ?: return layer
        val newS = s.with("t", JsonValue.Str(text))
        val newFirst = first.with("s", newS)
        val newK = JsonValue.Arr(listOf(newFirst) + k.items.drop(1))
        return layer.with("t", t.with("d", d.with("k", newK)))
    }

    private fun setLayerOpacity(
        layer: JsonValue.Obj,
        opacity: Double,
    ): JsonValue.Obj {
        val ks = layer.obj("ks") ?: return layer
        val opacityJson =
            jsonObj {
                put("a", 0)
                put("k", Numeric.clamp01(opacity) * 100.0)
            }
        return layer.with("ks", ks.with("o", opacityJson))
    }
}

// ---------------------------------------------------------------------------
// Typed scene schema for JS preset scripts
// ---------------------------------------------------------------------------

/**
 * A preset script returns a plain object; this validates and types it
 * before the engine consumes it. Unknown keys are reported (typos in
 * scripts are the #1 preset bug), numbers must be finite, strings are
 * length-capped.
 */
data class SceneProps(
    val numbers: Map<String, Double>,
    val strings: Map<String, String>,
    val booleans: Map<String, Boolean>,
    val colors: Map<String, Rgba>,
    val warnings: List<String>,
) {
    fun number(
        name: String,
        default: Double = 0.0,
    ): Double = numbers[name] ?: default

    fun string(
        name: String,
        default: String = "",
    ): String = strings[name] ?: default

    fun boolean(
        name: String,
        default: Boolean = false,
    ): Boolean = booleans[name] ?: default

    fun color(
        name: String,
        default: Rgba = Rgba.BLACK,
    ): Rgba = colors[name] ?: default
}

data class SceneSchema(
    val numberKeys: Set<String> = emptySet(),
    val stringKeys: Set<String> = emptySet(),
    val booleanKeys: Set<String> = emptySet(),
    val colorKeys: Set<String> = emptySet(),
    val requiredKeys: Set<String> = emptySet(),
    val maxStringLength: Int = 4096,
) {
    val allKeys: Set<String> get() = numberKeys + stringKeys + booleanKeys + colorKeys

    fun validate(value: JsValue): LibResult<SceneProps> {
        val obj =
            value as? JsValue.Obj
                ?: return LibResult.Err(LibError.InvalidInput("preset script must return an object, got ${JsEquality.typeOf(value)}"))
        val warnings = mutableListOf<String>()
        val numbers = mutableMapOf<String, Double>()
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()
        val colors = mutableMapOf<String, Rgba>()
        for ((key, entry) in obj.entries) {
            when {
                key in numberKeys -> {
                    val number = entry.toNumber()
                    if (!number.isFinite()) {
                        return LibResult.Err(LibError.InvalidInput("scene prop '$key' must be finite, got $number"))
                    }
                    numbers[key] = number
                }
                key in stringKeys -> {
                    val text = entry.toJsString()
                    if (text.length > maxStringLength) {
                        return LibResult.Err(
                            LibError.ResourceLimit("scene string '$key'", maxStringLength.toLong(), text.length.toLong()),
                        )
                    }
                    strings[key] = text
                }
                key in booleanKeys -> booleans[key] = entry.truthy
                key in colorKeys -> {
                    val color =
                        parseColor(entry)
                            ?: return LibResult.Err(LibError.InvalidInput("scene prop '$key' is not a color: ${entry.toJsString()}"))
                    colors[key] = color
                }
                else -> warnings += "unknown scene prop '$key' (ignored)"
            }
        }
        val missing = requiredKeys.filter { it !in obj.entries }
        if (missing.isNotEmpty()) {
            return LibResult.Err(LibError.InvalidInput("missing required scene props: $missing"))
        }
        return LibResult.Ok(SceneProps(numbers, strings, booleans, colors, warnings))
    }

    private fun parseColor(value: JsValue): Rgba? =
        when (value) {
            is JsValue.Str -> Rgba.fromHex(value.value)
            is JsValue.Arr -> {
                val numbers = value.items.map { it.toNumber() }
                when (numbers.size) {
                    3 -> Rgba.fromLottie(numbers.map { if (it > 1.0) it / 255.0 else it })
                    4 ->
                        Rgba.fromLottie(
                            numbers.mapIndexed { index, v ->
                                if (index < 3 && v > 1.0) v / 255.0 else v
                            },
                        )
                    else -> null
                }
            }
            is JsValue.Num -> {
                val argb = value.value.toLong()
                Rgba(
                    ((argb shr 16) and 0xFF) / 255.0,
                    ((argb shr 8) and 0xFF) / 255.0,
                    (argb and 0xFF) / 255.0,
                    ((argb shr 24) and 0xFF) / 255.0,
                )
            }
            else -> null
        }

    companion object {
        /** Common preset surface: progress-driven transform + text + brand color. */
        val PRESET =
            SceneSchema(
                numberKeys = setOf("progress", "scale", "rotation", "opacity", "x", "y", "blur", "speed"),
                stringKeys = setOf("title", "subtitle", "body", "cta"),
                booleanKeys = setOf("visible", "loop", "reverse"),
                colorKeys = setOf("color", "background", "accent"),
            )
    }
}

// ---------------------------------------------------------------------------
// Wasm plugin ABI: frame parameters through linear memory
// ---------------------------------------------------------------------------

/**
 * Convention for Wasm preset plugins: host writes a fixed-layout
 * parameter block at [PARAM_OFFSET], calls `render_frame(ptr)`, guest
 * writes results at [RESULT_OFFSET]. Strings are length-prefixed
 * UTF-8 in a scratch region. Layout is versioned; guest must export
 * `abi_version() -> i32`.
 */
object WasmPluginAbi {
    const val ABI_VERSION: Int = 1
    const val PARAM_OFFSET: Int = 0
    const val RESULT_OFFSET: Int = 4096
    const val STRING_OFFSET: Int = 8192
    const val PARAM_BYTES: Int = 64
    const val RESULT_BYTES: Int = 64

    data class FrameParams(
        val frame: Long,
        val timeSeconds: Double,
        val progress: Double,
        val width: Int,
        val height: Int,
        val seed: Long,
        val density: Double = 1.0,
    )

    data class FrameResult(
        val opacity: Double,
        val scale: Double,
        val rotationDegrees: Double,
        val offsetX: Double,
        val offsetY: Double,
        val flags: Int,
    ) {
        val visible: Boolean get() = flags and 0x01 != 0
        val finished: Boolean get() = flags and 0x02 != 0
    }

    fun encodeParams(params: FrameParams): ByteArray {
        val writer = ByteWriter(PARAM_BYTES)
        writer.u32le(ABI_VERSION.toLong())
        writer.u32le(params.width.toLong())
        writer.u32le(params.height.toLong())
        writer.u32le(0)
        writer.u64le(params.frame)
        writer.f64le(params.timeSeconds)
        writer.f64le(Numeric.clamp01(params.progress))
        writer.u64le(params.seed)
        writer.f64le(params.density)
        val bytes = writer.toByteArray()
        return bytes.copyOf(PARAM_BYTES)
    }

    fun decodeParams(bytes: ByteArray): FrameParams {
        require(bytes.size >= PARAM_BYTES) { "param block too small" }
        val reader = ByteReader(bytes)
        val version = reader.u32le().toInt()
        require(version == ABI_VERSION) { "abi version $version != $ABI_VERSION" }
        val width = reader.u32le().toInt()
        val height = reader.u32le().toInt()
        reader.u32le()
        val frame = reader.u64le()
        val time = reader.f64le()
        val progress = reader.f64le()
        val seed = reader.u64le()
        val density = reader.f64le()
        return FrameParams(frame, time, progress, width, height, seed, density)
    }

    fun encodeResult(result: FrameResult): ByteArray {
        val writer = ByteWriter(RESULT_BYTES)
        writer.f64le(result.opacity)
        writer.f64le(result.scale)
        writer.f64le(result.rotationDegrees)
        writer.f64le(result.offsetX)
        writer.f64le(result.offsetY)
        writer.u32le(result.flags.toLong())
        writer.u32le(0)
        return writer.toByteArray().copyOf(RESULT_BYTES)
    }

    fun decodeResult(bytes: ByteArray): FrameResult {
        require(bytes.size >= RESULT_BYTES) { "result block too small" }
        val reader = ByteReader(bytes)
        return FrameResult(
            opacity = reader.f64le(),
            scale = reader.f64le(),
            rotationDegrees = reader.f64le(),
            offsetX = reader.f64le(),
            offsetY = reader.f64le(),
            flags = reader.u32le().toInt(),
        )
    }

    fun encodeString(text: String): ByteArray {
        val utf8 = text.encodeToByteArray()
        val writer = ByteWriter(4 + utf8.size)
        writer.u32le(utf8.size.toLong())
        writer.bytes(utf8)
        return writer.toByteArray()
    }

    fun decodeString(
        bytes: ByteArray,
        offset: Int = 0,
    ): String {
        val reader = ByteReader(bytes, offset)
        val length = reader.u32le().toInt()
        require(length >= 0 && length <= reader.remaining) { "string length $length out of bounds" }
        return reader.bytes(length).decodeToString()
    }

    /** Validates a plugin module against the ABI before instantiation. */
    fun validatePlugin(module: WasmModule): List<String> {
        val problems = mutableListOf<String>()
        val abiVersion = module.exportedFunctionType("abi_version")
        if (abiVersion == null) {
            problems += "missing export abi_version() -> i32"
        } else if (abiVersion.params.isNotEmpty() || abiVersion.results != listOf(WasmValueType.I32)) {
            problems += "abi_version signature ${abiVersion.signature()} != () -> (i32)"
        }
        val renderFrame = module.exportedFunctionType("render_frame")
        if (renderFrame == null) {
            problems += "missing export render_frame(i32) -> i32"
        } else if (renderFrame.params != listOf(WasmValueType.I32) || renderFrame.results != listOf(WasmValueType.I32)) {
            problems += "render_frame signature ${renderFrame.signature()} != (i32) -> (i32)"
        }
        if (!module.hasMemory) problems += "plugin must export or import memory"
        if (module.exports.none { it.kind == WasmExportKind.MEMORY }) {
            problems += "plugin must export its memory as 'memory'"
        }
        return problems
    }

    /** Drives one frame through an instance following the ABI. */
    fun renderFrame(
        instance: WasmInstance,
        params: FrameParams,
        budget: WasmBudget = WasmBudget.PER_FRAME,
    ): LibResult<FrameResult> {
        val version = instance.call("abi_version", emptyList(), budget)
        val versionValue =
            (version.valueOrNull()?.firstOrNull() as? WasmValue.I32)?.value
                ?: return LibResult.Err(LibError.InvalidInput("abi_version call failed: ${version.errorOrNull()?.message}"))
        if (versionValue != ABI_VERSION) {
            return LibResult.Err(LibError.Unsupported("plugin abi_version $versionValue != $ABI_VERSION", "abi"))
        }
        instance.writeMemory(PARAM_OFFSET, encodeParams(params)).let {
            if (it is LibResult.Err) return it
        }
        val status = instance.call("render_frame", listOf(WasmValue.I32(PARAM_OFFSET)), budget)
        val statusValue =
            (status.valueOrNull()?.firstOrNull() as? WasmValue.I32)?.value
                ?: return LibResult.Err(LibError.Trap("render_frame failed: ${status.errorOrNull()?.message}", "plugin"))
        if (statusValue != 0) {
            return LibResult.Err(LibError.Trap("render_frame returned status $statusValue", "plugin"))
        }
        return instance.readMemory(RESULT_OFFSET, RESULT_BYTES).map { decodeResult(it) }
    }
}

// ---------------------------------------------------------------------------
// Font subset planning
// ---------------------------------------------------------------------------

object FontSubsetPlanner {
    data class SubsetPlan(
        val codePoints: List<Int>,
        val glyphIds: List<Int>,
        val missing: List<Int>,
        val unicodeRangeCss: String,
        val estimatedBytes: Int,
    )

    fun plan(
        face: FontFace,
        texts: List<String>,
    ): SubsetPlan {
        val codePoints =
            texts
                .flatMap { UnicodeText.codePoints(it) }
                .filter { it > 0x20 }
                .distinct()
                .sorted()
        val present = codePoints.filter { face.hasGlyph(it) }
        val missing = codePoints.filter { !face.hasGlyph(it) }
        val glyphIds = (listOf(0) + present.map { face.glyphId(it) }).distinct().sorted()
        return SubsetPlan(
            codePoints = present,
            glyphIds = glyphIds,
            missing = missing,
            unicodeRangeCss = unicodeRangeCss(present),
            estimatedBytes = estimateSubsetBytes(face, glyphIds.size),
        )
    }

    /** CSS unicode-range with consecutive runs collapsed: U+0041-005A, U+00E9 */
    fun unicodeRangeCss(codePoints: List<Int>): String {
        if (codePoints.isEmpty()) return ""
        val sorted = codePoints.distinct().sorted()
        val parts = mutableListOf<String>()
        var start = sorted[0]
        var previous = sorted[0]

        fun flush() {
            parts +=
                if (start == previous) {
                    "U+%04X".format(start)
                } else {
                    "U+%04X-%04X".format(start, previous)
                }
        }
        for (code in sorted.drop(1)) {
            if (code == previous + 1) {
                previous = code
            } else {
                flush()
                start = code
                previous = code
            }
        }
        flush()
        return parts.joinToString(", ")
    }

    private fun estimateSubsetBytes(
        face: FontFace,
        glyphCount: Int,
    ): Int {
        if (face.numGlyphs == 0) return face.byteSize
        val glyphRatio = glyphCount.toDouble() / face.numGlyphs
        // Tables that do not shrink with glyph count (name, head, OS/2...).
        val fixedBytes =
            face.tables
                .filter { it.tag !in setOf("glyf", "CFF ", "hmtx", "loca", "cmap") }
                .sumOf { it.length }
        val variableBytes =
            face.tables
                .filter { it.tag in setOf("glyf", "CFF ", "hmtx", "loca") }
                .sumOf { (it.length * glyphRatio).toInt() }
        return fixedBytes + variableBytes + 1024
    }

    fun fontFaceCss(
        family: String,
        url: String,
        weight: Int,
        italic: Boolean,
        unicodeRange: String,
    ): String =
        buildString {
            append("@font-face {\n")
            append("  font-family: '$family';\n")
            append("  src: url('$url') format('woff2');\n")
            append("  font-weight: $weight;\n")
            append("  font-style: ${if (italic) "italic" else "normal"};\n")
            append("  font-display: swap;\n")
            if (unicodeRange.isNotEmpty()) append("  unicode-range: $unicodeRange;\n")
            append("}\n")
        }
}

// ---------------------------------------------------------------------------
// Biquad filters + compressor (audio path DSP)
// ---------------------------------------------------------------------------

enum class BiquadType { LOWPASS, HIGHPASS, BANDPASS, NOTCH, PEAKING, LOW_SHELF, HIGH_SHELF }

/** RBJ Audio EQ Cookbook biquad, direct form I, per-channel state. */
class BiquadFilter(
    type: BiquadType,
    sampleRate: Int,
    frequencyHz: Double,
    q: Double = 0.7071,
    gainDb: Double = 0.0,
) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double

    init {
        require(sampleRate > 0 && frequencyHz > 0 && frequencyHz < sampleRate / 2.0)
        require(q > 0)
        val omega = 2 * PI * frequencyHz / sampleRate
        val alpha = sin(omega) / (2 * q)
        val cosOmega = cos(omega)
        val a = 10.0.pow(gainDb / 40.0)
        val coefficients =
            when (type) {
                BiquadType.LOWPASS ->
                    doubleArrayOf(
                        (1 - cosOmega) / 2,
                        1 - cosOmega,
                        (1 - cosOmega) / 2,
                        1 + alpha,
                        -2 * cosOmega,
                        1 - alpha,
                    )
                BiquadType.HIGHPASS ->
                    doubleArrayOf(
                        (1 + cosOmega) / 2,
                        -(1 + cosOmega),
                        (1 + cosOmega) / 2,
                        1 + alpha,
                        -2 * cosOmega,
                        1 - alpha,
                    )
                BiquadType.BANDPASS ->
                    doubleArrayOf(
                        alpha,
                        0.0,
                        -alpha,
                        1 + alpha,
                        -2 * cosOmega,
                        1 - alpha,
                    )
                BiquadType.NOTCH ->
                    doubleArrayOf(
                        1.0,
                        -2 * cosOmega,
                        1.0,
                        1 + alpha,
                        -2 * cosOmega,
                        1 - alpha,
                    )
                BiquadType.PEAKING ->
                    doubleArrayOf(
                        1 + alpha * a,
                        -2 * cosOmega,
                        1 - alpha * a,
                        1 + alpha / a,
                        -2 * cosOmega,
                        1 - alpha / a,
                    )
                BiquadType.LOW_SHELF -> {
                    val sqrtA = sqrt(a)
                    doubleArrayOf(
                        a * ((a + 1) - (a - 1) * cosOmega + 2 * sqrtA * alpha),
                        2 * a * ((a - 1) - (a + 1) * cosOmega),
                        a * ((a + 1) - (a - 1) * cosOmega - 2 * sqrtA * alpha),
                        (a + 1) + (a - 1) * cosOmega + 2 * sqrtA * alpha,
                        -2 * ((a - 1) + (a + 1) * cosOmega),
                        (a + 1) + (a - 1) * cosOmega - 2 * sqrtA * alpha,
                    )
                }
                BiquadType.HIGH_SHELF -> {
                    val sqrtA = sqrt(a)
                    doubleArrayOf(
                        a * ((a + 1) + (a - 1) * cosOmega + 2 * sqrtA * alpha),
                        -2 * a * ((a - 1) + (a + 1) * cosOmega),
                        a * ((a + 1) + (a - 1) * cosOmega - 2 * sqrtA * alpha),
                        (a + 1) - (a - 1) * cosOmega + 2 * sqrtA * alpha,
                        2 * ((a - 1) - (a + 1) * cosOmega),
                        (a + 1) - (a - 1) * cosOmega - 2 * sqrtA * alpha,
                    )
                }
            }
        val a0 = coefficients[3]
        b0 = coefficients[0] / a0
        b1 = coefficients[1] / a0
        b2 = coefficients[2] / a0
        a1 = coefficients[4] / a0
        a2 = coefficients[5] / a0
    }

    fun process(pcm: PcmBuffer): PcmBuffer {
        val out = FloatArray(pcm.samples.size)
        val xHistory = Array(pcm.channels) { DoubleArray(2) }
        val yHistory = Array(pcm.channels) { DoubleArray(2) }
        for (frame in 0 until pcm.frameCount) {
            for (channel in 0 until pcm.channels) {
                val x = pcm[frame, channel].toDouble()
                val y =
                    b0 * x + b1 * xHistory[channel][0] + b2 * xHistory[channel][1] -
                        a1 * yHistory[channel][0] - a2 * yHistory[channel][1]
                xHistory[channel][1] = xHistory[channel][0]
                xHistory[channel][0] = x
                yHistory[channel][1] = yHistory[channel][0]
                yHistory[channel][0] = y
                out[frame * pcm.channels + channel] = y.toFloat().coerceIn(-1f, 1f)
            }
        }
        return PcmBuffer(pcm.sampleRate, pcm.channels, out)
    }

    /** Magnitude response at [frequencyHz] in dB, for UI curves and tests. */
    fun magnitudeDb(
        sampleRate: Int,
        frequencyHz: Double,
    ): Double {
        val omega = 2 * PI * frequencyHz / sampleRate
        val cos1 = cos(omega)
        val sin1 = sin(omega)
        val cos2 = cos(2 * omega)
        val sin2 = sin(2 * omega)
        val numeratorReal = b0 + b1 * cos1 + b2 * cos2
        val numeratorImag = -(b1 * sin1 + b2 * sin2)
        val denominatorReal = 1 + a1 * cos1 + a2 * cos2
        val denominatorImag = -(a1 * sin1 + a2 * sin2)
        val numerator = sqrt(numeratorReal * numeratorReal + numeratorImag * numeratorImag)
        val denominator = sqrt(denominatorReal * denominatorReal + denominatorImag * denominatorImag)
        return 20 * kotlin.math.log10(max(numerator / max(denominator, 1e-12), 1e-12))
    }
}

object AudioCompressor {
    data class Settings(
        val thresholdDb: Double = -18.0,
        val ratio: Double = 4.0,
        val attackMs: Double = 10.0,
        val releaseMs: Double = 100.0,
        val makeupGainDb: Double = 0.0,
        val kneeDb: Double = 6.0,
    ) {
        init {
            require(ratio >= 1.0 && attackMs > 0 && releaseMs > 0 && kneeDb >= 0)
        }
    }

    /**
     * Feed-forward compressor with soft knee and linked stereo gain.
     * Offline render path, so the detector looks ahead by the attack
     * time: the envelope is already closing when a peak arrives
     * instead of letting the first cycle through uncompressed.
     */
    fun process(
        pcm: PcmBuffer,
        settings: Settings = Settings(),
    ): PcmBuffer {
        val attackCoeff = coefficient(settings.attackMs, pcm.sampleRate)
        val releaseCoeff = coefficient(settings.releaseMs, pcm.sampleRate)
        val makeup = AudioDsp.gainDbToLinear(settings.makeupGainDb)
        val out = FloatArray(pcm.samples.size)
        val lookaheadFrames =
            (settings.attackMs * pcm.sampleRate / 1000.0)
                .toInt()
                .coerceIn(0, pcm.frameCount)
        // Detector runs on the undelayed signal; the gain it computes
        // for frame f is applied to frame f - lookahead, which is the
        // signal-delay half of lookahead compression.
        val gains = DoubleArray(pcm.frameCount)
        var envelope = 0.0
        for (frame in 0 until pcm.frameCount) {
            var level = 0.0
            for (channel in 0 until pcm.channels) {
                level = max(level, abs(pcm[frame, channel].toDouble()))
            }
            val coeff = if (level > envelope) attackCoeff else releaseCoeff
            envelope = coeff * envelope + (1 - coeff) * level
            val envelopeDb = AudioDsp.linearToDb(max(envelope, 1e-9))
            gains[frame] = AudioDsp.gainDbToLinear(gainReductionDb(envelopeDb, settings)) * makeup
        }
        for (frame in 0 until pcm.frameCount) {
            val gain = gains[minOf(frame + lookaheadFrames, pcm.frameCount - 1)]
            for (channel in 0 until pcm.channels) {
                out[frame * pcm.channels + channel] =
                    (pcm[frame, channel] * gain).toFloat().coerceIn(-1f, 1f)
            }
        }
        return PcmBuffer(pcm.sampleRate, pcm.channels, out)
    }

    fun gainReductionDb(
        levelDb: Double,
        settings: Settings,
    ): Double {
        val over = levelDb - settings.thresholdDb
        val slope = 1.0 - 1.0 / settings.ratio
        return when {
            settings.kneeDb == 0.0 -> if (over > 0) -over * slope else 0.0
            over <= -settings.kneeDb / 2 -> 0.0
            over >= settings.kneeDb / 2 -> -over * slope
            else -> {
                val x = over + settings.kneeDb / 2
                -slope * x * x / (2 * settings.kneeDb)
            }
        }
    }

    private fun coefficient(
        timeMs: Double,
        sampleRate: Int,
    ): Double = kotlin.math.exp(-1.0 / (timeMs / 1000.0 * sampleRate))

    /** Brick-wall limiter: compressor with infinite ratio + ceiling. */
    fun limit(
        pcm: PcmBuffer,
        ceilingDb: Double = -1.0,
    ): PcmBuffer {
        val compressed =
            process(
                pcm,
                Settings(thresholdDb = ceilingDb, ratio = 20.0, attackMs = 1.0, releaseMs = 50.0, kneeDb = 0.0),
            )
        val ceiling = AudioDsp.gainDbToLinear(ceilingDb).toFloat()
        return PcmBuffer(
            compressed.sampleRate,
            compressed.channels,
            FloatArray(compressed.samples.size) { compressed.samples[it].coerceIn(-ceiling, ceiling) },
        )
    }
}
