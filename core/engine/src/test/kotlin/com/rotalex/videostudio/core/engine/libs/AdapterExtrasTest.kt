package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class AdapterExtrasTest {
    @Test
    fun `png encoder produces sniffable deterministic png`() {
        val pixels = PixelBuffer.gradient(64, 32, Rgba(0.1, 0.2, 0.3), Rgba(0.9, 0.8, 0.7))
        val png = PngEncoder.encode(pixels)
        val info = (ImageSniffer.sniff(png) as LibResult.Ok).value
        assertEquals(ImageFormat.PNG, info.format)
        assertEquals(64, info.width)
        assertEquals(32, info.height)
        assertTrue(png.contentEquals(PngEncoder.encode(pixels)))
        // Solid color compresses far below raw size.
        val solid = PngEncoder.encode(PixelBuffer(256, 256).fill(PixelBuffer.argb(255, 10, 20, 30)))
        assertTrue(solid.size < 4096, "solid png ${solid.size} bytes")
    }

    @Test
    fun `paeth predictor matches spec examples`() {
        assertEquals(10, PngEncoder.paethPredictor(10, 20, 30))
        assertEquals(20, PngEncoder.paethPredictor(10, 20, 5))
        assertEquals(0, PngEncoder.paethPredictor(0, 0, 0))
    }

    @Test
    fun `zip writer round trips through reader deterministically`() {
        val entries =
            listOf(
                ZipWriter.Entry("a.txt", "hello hello hello hello hello".encodeToByteArray()),
                ZipWriter.Entry("dir/b.bin", ByteArray(256) { it.toByte() }, deflate = false),
            )
        val zip = ZipWriter.write(entries)
        assertTrue(zip.contentEquals(ZipWriter.write(entries)))
        val listed = (ZipReader.listEntries(zip) as LibResult.Ok).value
        assertEquals(listOf("a.txt", "dir/b.bin"), listed.map { it.name })
        val read = (ZipReader.readEntry(zip, "dir/b.bin") as LibResult.Ok).value
        assertTrue(read.contentEquals(ByteArray(256) { it.toByte() }))
    }

    @Test
    fun `dotlottie writer and loader round trip`() {
        val animation = """{"v":"5.7","fr":30,"ip":0,"op":30,"w":100,"h":100,"layers":[]}"""
        val bytes =
            DotLottieWriter.write(
                animations = mapOf("main" to animation),
                images = mapOf("logo.png" to byteArrayOf(1, 2, 3)),
                author = "test",
            )
        val loaded = (DotLottieLoader.load(bytes) as LibResult.Ok).value
        assertEquals("test", loaded.manifest.author)
        assertEquals(100, loaded.compositions.getValue("main").width)
        assertEquals(listOf("images/logo.png"), loaded.imageEntries)
    }

    @Test
    fun `dynamic applier rewrites lottie json`() {
        val json =
            """
            {"v":"5.7","fr":30,"ip":0,"op":30,"w":100,"h":100,"layers":[
              {"ind":1,"nm":"bg","ty":1,"ip":0,"op":30,"sc":"#000000","sw":100,"sh":100,
               "ks":{"o":{"a":0,"k":100},"r":{"a":0,"k":0},"p":{"a":0,"k":[50,50,0]},
                     "a":{"a":0,"k":[50,50,0]},"s":{"a":0,"k":[100,100,100]}}},
              {"ind":2,"nm":"title","ty":5,"ip":0,"op":30,
               "ks":{"o":{"a":0,"k":100},"r":{"a":0,"k":0},"p":{"a":0,"k":[50,50,0]},
                     "a":{"a":0,"k":[0,0,0]},"s":{"a":0,"k":[100,100,100]}},
               "t":{"d":{"k":[{"s":{"t":"Old","f":"Inter","s":40}}]}}}
            ]}
            """.trimIndent()
        val applied =
            (
                LottieDynamicApplier.apply(
                    json,
                    listOf(
                        DynamicProperty.Recolor("bg", Rgba(1.0, 0.0, 0.0)),
                        DynamicProperty.SetText("title", "New"),
                        DynamicProperty.SetOpacity("bg", 0.5),
                    ),
                ) as LibResult.Ok
            ).value
        val comp = (LottieParser.parse(applied) as LibResult.Ok).value
        assertEquals(Rgba(1.0, 0.0, 0.0), comp.layers[0].solidColor)
        assertEquals(
            0.5,
            comp.layers[0]
                .transform.opacityPercent
                .sampleScalar(0.0) / 100.0,
            1e-9,
        )
        assertEquals("New", comp.layers[1].text)
    }

    @Test
    fun `scene schema validates script output`() {
        val engine = FakeJsEngine(JsStandardBindings.registry(1, 1.0, 30))
        val result =
            engine.evaluate(
                JsEvalRequest(
                    """
                    const t = host.clamp(host.time() / 2, 0, 1);
                    ({ progress: t, title: 'Hola', color: '#ffc300', visible: true, typo: 1 })
                    """.trimIndent(),
                ),
            ) as LibResult.Ok
        val props = (SceneSchema.PRESET.validate(result.value.value) as LibResult.Ok).value
        assertEquals(0.5, props.number("progress"), 1e-9)
        assertEquals("Hola", props.string("title"))
        assertEquals(Rgba.fromHex("#ffc300"), props.color("color"))
        assertTrue(props.boolean("visible"))
        assertTrue(props.warnings.any { it.contains("typo") })

        assertTrue(SceneSchema.PRESET.validate(JsValue.Num(3.0)) is LibResult.Err)
        assertTrue(
            SceneSchema.PRESET.validate(
                JsValue.Obj(mapOf("progress" to JsValue.Num(Double.NaN))),
            ) is LibResult.Err,
        )
        val required = SceneSchema(numberKeys = setOf("progress"), requiredKeys = setOf("progress"))
        assertTrue(required.validate(JsValue.Obj(emptyMap())) is LibResult.Err)
        val colorArray =
            SceneSchema(colorKeys = setOf("color")).validate(
                JsValue.Obj(mapOf("color" to JsValue.Arr(listOf(JsValue.Num(255.0), JsValue.Num(0.0), JsValue.Num(0.0))))),
            ) as LibResult.Ok
        assertEquals(Rgba(1.0, 0.0, 0.0), colorArray.value.color("color"))
    }

    @Test
    fun `wasm plugin abi encode decode and validation`() {
        val params =
            WasmPluginAbi.FrameParams(
                frame = 123,
                timeSeconds = 4.1,
                progress = 0.25,
                width = 1080,
                height = 1920,
                seed = 99,
                density = 2.0,
            )
        val decoded = WasmPluginAbi.decodeParams(WasmPluginAbi.encodeParams(params))
        assertEquals(params, decoded)
        val result = WasmPluginAbi.FrameResult(0.8, 1.2, 15.0, 3.0, -4.0, flags = 0x01)
        val decodedResult = WasmPluginAbi.decodeResult(WasmPluginAbi.encodeResult(result))
        assertEquals(result, decodedResult)
        assertTrue(decodedResult.visible)
        assertFalse(decodedResult.finished)
        assertEquals("héllo", WasmPluginAbi.decodeString(WasmPluginAbi.encodeString("héllo")))

        // A module without the ABI exports fails validation with reasons.
        val builder = WasmModuleBuilder()
        val type = builder.type(emptyList(), emptyList())
        val main = builder.function(type, emptyList(), WasmAsm.END)
        builder.exportFunction("main", main)
        val module = (WasmParser.parse(builder.build()) as LibResult.Ok).value
        val problems = WasmPluginAbi.validatePlugin(module)
        assertTrue(problems.any { it.contains("abi_version") })
        assertTrue(problems.any { it.contains("render_frame") })
        assertTrue(problems.any { it.contains("memory") })
    }

    @Test
    fun `wasm plugin end to end through fake runtime`() {
        // Plugin: abi_version() -> 1; render_frame(ptr) -> 0, writes
        // opacity=0.5 scale=1 at RESULT_OFFSET (4096): f64.store.
        val builder = WasmModuleBuilder()
        builder.memory(1, 1)
        val abiType = builder.type(emptyList(), listOf(WasmValueType.I32))
        val abi =
            builder.function(
                abiType,
                emptyList(),
                WasmAsm.concat(WasmAsm.i32Const(1), WasmAsm.END),
            )
        val renderType = builder.type(listOf(WasmValueType.I32), listOf(WasmValueType.I32))
        // f64.const 0.5 ; i32.const 4096 is address first: addr, value, f64.store
        val f64Const05 = byteArrayOf(0x44) + ByteWriter().apply { f64le(0.5) }.toByteArray()
        val f64Const1 = byteArrayOf(0x44) + ByteWriter().apply { f64le(1.0) }.toByteArray()
        val render =
            builder.function(
                renderType,
                emptyList(),
                WasmAsm.concat(
                    WasmAsm.i32Const(WasmPluginAbi.RESULT_OFFSET),
                    f64Const05,
                    byteArrayOf(0x39, 0x03, 0x00), // f64.store align=3 offset=0
                    WasmAsm.i32Const(WasmPluginAbi.RESULT_OFFSET + 8),
                    f64Const1,
                    byteArrayOf(0x39, 0x03, 0x00),
                    WasmAsm.i32Const(0),
                    WasmAsm.END,
                ),
            )
        builder.exportFunction("abi_version", abi)
        builder.exportFunction("render_frame", render)
        builder.exportMemory()
        val runtime = FakeWasmRuntime()
        val module = (runtime.compile(builder.build()) as LibResult.Ok).value
        assertTrue(WasmPluginAbi.validatePlugin(module).isEmpty())
        val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value
        val frameResult =
            WasmPluginAbi.renderFrame(
                instance,
                WasmPluginAbi.FrameParams(0, 0.0, 0.0, 1080, 1920, 1),
            ) as LibResult.Ok
        assertEquals(0.5, frameResult.value.opacity, 1e-12)
        assertEquals(1.0, frameResult.value.scale, 1e-12)
    }

    @Test
    fun `font subset planning and unicode range`() {
        val face = (SfntParser.parse(TestFontBuilder.build()) as LibResult.Ok).value
        val plan = FontSubsetPlanner.plan(face, listOf("AB A", "é"))
        assertEquals(listOf(0x41, 0x42, 0xE9), plan.codePoints)
        assertTrue(plan.missing.isEmpty())
        assertEquals("U+0041-0042, U+00E9", plan.unicodeRangeCss)
        assertTrue(plan.estimatedBytes < face.byteSize + 2048)
        val css = FontSubsetPlanner.fontFaceCss("Test Sans", "test.woff2", 700, false, plan.unicodeRangeCss)
        assertTrue(css.contains("unicode-range: U+0041-0042, U+00E9"))
        assertEquals("", FontSubsetPlanner.unicodeRangeCss(emptyList()))
        assertEquals("U+0041", FontSubsetPlanner.unicodeRangeCss(listOf(0x41)))
    }

    @Test
    fun `biquad lowpass attenuates highs keeps lows`() {
        val sampleRate = 48_000
        val low = PcmBuffer.sine(sampleRate, 1, 0.5, 100.0, 0.8)
        val high = PcmBuffer.sine(sampleRate, 1, 0.5, 12_000.0, 0.8)
        val filter = BiquadFilter(BiquadType.LOWPASS, sampleRate, 1000.0)
        val lowOut = filter.process(low)
        val highOut = BiquadFilter(BiquadType.LOWPASS, sampleRate, 1000.0).process(high)
        // Skip filter warm-up.
        val lowTail = AudioDsp.trim(lowOut, 0.25, 0.5)
        val highTail = AudioDsp.trim(highOut, 0.25, 0.5)
        assertTrue(lowTail.peak() > 0.7, "low peak ${lowTail.peak()}")
        assertTrue(highTail.peak() < 0.05, "high peak ${highTail.peak()}")
        assertTrue(abs(filter.magnitudeDb(sampleRate, 100.0)) < 0.5)
        assertTrue(filter.magnitudeDb(sampleRate, 12_000.0) < -30)
    }

    @Test
    fun `compressor and limiter control peaks`() {
        val loud = PcmBuffer.sine(48_000, 2, 0.5, 440.0, 0.99)
        val compressed =
            AudioCompressor.process(
                loud,
                AudioCompressor.Settings(thresholdDb = -20.0, ratio = 10.0, attackMs = 1.0),
            )
        assertTrue(compressed.peak() < loud.peak() * 0.6, "peak ${compressed.peak()}")
        val limited = AudioCompressor.limit(loud, ceilingDb = -3.0)
        assertTrue(limited.peak() <= AudioDsp.gainDbToLinear(-3.0) + 0.001)
        // Below threshold: no gain reduction.
        assertEquals(0.0, AudioCompressor.gainReductionDb(-30.0, AudioCompressor.Settings()), 1e-9)
        assertTrue(AudioCompressor.gainReductionDb(0.0, AudioCompressor.Settings()) < -10)
    }
}
