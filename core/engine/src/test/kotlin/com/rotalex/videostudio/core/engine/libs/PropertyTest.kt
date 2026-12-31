package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * Deterministic property checks: seeded generators, no randomness
 * without a seed, failures reproduce exactly.
 */
class PropertyTest {
    @Test
    fun `json round trip over generated values`() {
        val rng = Deterministic.Rng(20261230)

        fun generate(depth: Int): JsonValue {
            val choice = if (depth > 4) rng.nextInt(4) else rng.nextInt(7)
            return when (choice) {
                0 -> JsonValue.Null
                1 -> JsonValue.Bool(rng.nextBoolean())
                2 -> JsonValue.Num.of(rng.nextInt(200000) - 100000)
                3 ->
                    JsonValue.Str(
                        buildString {
                            repeat(rng.nextInt(12)) {
                                append("abcXYZ 019é\"\\\n\t"[rng.nextInt(14)])
                            }
                        },
                    )
                4, 5 -> JsonValue.Arr(List(rng.nextInt(5)) { generate(depth + 1) })
                else ->
                    JsonValue.Obj(
                        List(rng.nextInt(5)) { index -> "k$index-${rng.nextInt(1000)}" to generate(depth + 1) }
                            .distinctBy { it.first },
                    )
            }
        }
        repeat(500) {
            val value = generate(0)
            val rendered = value.render()
            val parsed = JsonParser.parseOrThrow(rendered)
            assertEquals(value, parsed, "round trip failed for $rendered")
            val canonical = JsonValue.canonicalValue(value).render()
            assertEquals(canonical, JsonValue.canonicalValue(parsed).render())
        }
    }

    @Test
    fun `js arithmetic matches kotlin over generated expressions`() {
        val rng = Deterministic.Rng(777)
        val engine = FakeJsEngine(JsBindingRegistry())

        fun expression(depth: Int): Pair<String, Double> {
            if (depth > 3 || rng.nextInt(3) == 0) {
                val value = rng.nextInt(21) - 10
                return value.toString() to value.toDouble()
            }
            val (leftText, leftValue) = expression(depth + 1)
            val (rightText, rightValue) = expression(depth + 1)
            return when (rng.nextInt(4)) {
                0 -> "($leftText + $rightText)" to leftValue + rightValue
                1 -> "($leftText - $rightText)" to leftValue - rightValue
                2 -> "($leftText * $rightText)" to leftValue * rightValue
                else -> {
                    if (rightValue == 0.0) {
                        "($leftText + 1)" to leftValue + 1
                    } else {
                        "($leftText / $rightText)" to leftValue / rightValue
                    }
                }
            }
        }
        repeat(300) {
            val (text, expected) = expression(0)
            val result = engine.evaluate(JsEvalRequest(text)) as LibResult.Ok
            val actual = (result.value.value as JsValue.Num).value
            assertEquals(expected, actual, 1e-9, "expression $text")
        }
    }

    @Test
    fun `wasm arithmetic modules match kotlin`() {
        val rng = Deterministic.Rng(31337)
        val runtime = FakeWasmRuntime()
        repeat(100) {
            val a = rng.nextInt(2001) - 1000
            val b = rng.nextInt(2001) - 1000
            val op = rng.nextInt(3)
            val builder = WasmModuleBuilder()
            val type = builder.type(listOf(WasmValueType.I32, WasmValueType.I32), listOf(WasmValueType.I32))
            val opcode =
                when (op) {
                    0 -> WasmAsm.I32_ADD
                    1 -> WasmAsm.I32_SUB
                    else -> WasmAsm.I32_MUL
                }
            val function =
                builder.function(
                    type,
                    emptyList(),
                    WasmAsm.concat(WasmAsm.localGet(0), WasmAsm.localGet(1), opcode, WasmAsm.END),
                )
            builder.exportFunction("op", function)
            val module = (runtime.compile(builder.build()) as LibResult.Ok).value
            val instance = (runtime.instantiate(module, WasmHostRegistry()) as LibResult.Ok).value
            val result = instance.call("op", listOf(WasmValue.I32(a), WasmValue.I32(b))) as LibResult.Ok
            val expected =
                when (op) {
                    0 -> a + b
                    1 -> a - b
                    else -> a * b
                }
            assertEquals(expected, (result.value[0] as WasmValue.I32).value)
        }
    }

    @Test
    fun `lottie sampling stays finite and bounded over generated keyframes`() {
        val rng = Deterministic.Rng(555)
        repeat(50) {
            val keyframes =
                (0 until 5).map { index ->
                    Keyframe(
                        timeFrames = index * 15.0,
                        startValues = listOf(rng.nextDouble() * 200 - 100, rng.nextDouble() * 200 - 100),
                        easingOut = CubicBezierEasing(rng.nextDouble(), rng.nextDouble(), rng.nextDouble(), rng.nextDouble()),
                    )
                }
            val property = AnimatableProperty(null, keyframes)
            for (frame in 0..60 step 3) {
                val values = property.sample(frame.toDouble())
                assertTrue(values.all { it.isFinite() }, "frame $frame values $values")
            }
            assertEquals(keyframes.first().startValues, property.sample(0.0))
        }
    }

    @Test
    fun `audio dsp invariants over generated buffers`() {
        val rng = Deterministic.Rng(999)
        repeat(30) {
            val frames = 1000 + rng.nextInt(5000)
            val samples = FloatArray(frames * 2) { (rng.nextDouble() * 2 - 1).toFloat() * 0.9f }
            val pcm = PcmBuffer(48_000, 2, samples)
            val normalized = AudioDsp.normalize(pcm, targetPeakDb = -3.0)
            assertEquals(AudioDsp.gainDbToLinear(-3.0), normalized.peak(), 0.001)
            val mono = AudioDsp.toMono(pcm)
            assertTrue(mono.peak() <= pcm.peak() + 1e-6)
            val resampled = AudioDsp.resample(pcm, 44_100)
            assertEquals(pcm.durationSeconds, resampled.durationSeconds, 0.001)
            assertTrue(resampled.peak() <= 1.0)
            val wav = WavCodec.encode(pcm)
            val decoded = (WavCodec.decode(wav) as LibResult.Ok).value
            assertEquals(pcm.frameCount, decoded.frameCount)
        }
    }

    @Test
    fun `image resize invariants`() {
        val rng = Deterministic.Rng(4242)
        repeat(20) {
            val width = 8 + rng.nextInt(120)
            val height = 8 + rng.nextInt(120)
            val pixels = PixelBuffer(width, height)
            for (i in pixels.pixels.indices) {
                pixels.pixels[i] = PixelBuffer.argb(255, rng.nextInt(256), rng.nextInt(256), rng.nextInt(256))
            }
            val targetWidth = 4 + rng.nextInt(80)
            val targetHeight = 4 + rng.nextInt(80)
            val resized = ImageOps.resizeBilinear(pixels, targetWidth, targetHeight)
            assertEquals(targetWidth, resized.width)
            assertEquals(targetHeight, resized.height)
            val png = PngEncoder.encode(resized)
            val info = (ImageSniffer.sniff(png) as LibResult.Ok).value
            assertEquals(targetWidth, info.width)
            val rotated = ImageOps.applyOrientation(pixels, ExifOrientation.ROTATE_180)
            val back = ImageOps.applyOrientation(rotated, ExifOrientation.ROTATE_180)
            assertTrue(pixels.pixels.contentEquals(back.pixels))
            val blurred = ImageOps.boxBlur(pixels, 2)
            assertEquals(width, blurred.width)
            assertTrue(abs(blurred.averageColor().r - pixels.averageColor().r) < 0.05)
        }
    }

    @Test
    fun `semver ordering is total over generated versions`() {
        val rng = Deterministic.Rng(1212)
        val versions =
            List(200) {
                SemVer(
                    rng.nextInt(4),
                    rng.nextInt(10),
                    rng.nextInt(10),
                    if (rng.nextBoolean()) listOf("rc", rng.nextInt(5).toString()) else emptyList(),
                )
            }
        val sorted = versions.sorted()
        for (i in 0 until sorted.size - 1) {
            assertTrue(sorted[i] <= sorted[i + 1])
        }
        for (version in versions) {
            assertEquals(version, SemVer.parseOrThrow(version.toString()))
        }
    }

    @Test
    fun `lockfile diff and upgrade policy`() {
        val old = Lockfile.fromCatalog(LibraryCatalog.CHOSEN.values.toList(), "2026-12-30")
        val rendered = old.render()
        val parsed = (Lockfile.parse(rendered) as LibResult.Ok).value
        assertEquals(old.dependencies.size, parsed.dependencies.size)
        assertTrue(LockfileDiff.diff(old, parsed).isEmpty())

        val bumped =
            Lockfile(
                "2027-01-15",
                old.dependencies.map { dependency ->
                    when {
                        dependency.artifact == "compottie" -> dependency.copy(version = "2.4.1")
                        dependency.artifact == "quickjs-kt" -> dependency.copy(version = "2.0.0")
                        dependency.artifact == "coil-compose" -> dependency.copy(version = "3.8.0")
                        else -> dependency
                    }
                } + LockedDependency("com.example", "new-lib", "1.0.0"),
            )
        val changes = LockfileDiff.diff(old, bumped)
        assertEquals(4, changes.size)
        val assessments = UpgradePolicy.assess(changes)
        val byModule = assessments.associateBy { it.change.moduleKey }
        assertEquals(
            UpgradeDecision.AUTO_APPROVE,
            byModule.getValue("io.github.alexzhirkevich:compottie").decision,
        )
        assertEquals(
            UpgradeDecision.BLOCKED,
            byModule.getValue("io.github.dokar3:quickjs-kt").decision,
        )
        assertEquals(
            UpgradeDecision.NEEDS_REVIEW,
            byModule.getValue("io.coil-kt.coil3:coil-compose").decision,
        )
        assertEquals(
            UpgradeDecision.NEEDS_REVIEW,
            byModule.getValue("com.example:new-lib").decision,
        )
        assertTrue(UpgradePolicy.summary(assessments).contains("BLOCK"))
        assertEquals(BumpKind.MAJOR, LockfileDiff.classify(SemVer(1, 9, 9), SemVer(2, 0, 0)))
        assertEquals(BumpKind.DOWNGRADE, LockfileDiff.classify(SemVer(2, 0, 0), SemVer(1, 9, 9)))
    }

    @Test
    fun `capability matrix answers and gaps`() {
        assertTrue(CapabilityMatrix.supports("compottie", Capability.LOTTIE_EXPRESSIONS, LibTarget.JVM))
        assertFalse(CapabilityMatrix.supports("compottie-lite", Capability.LOTTIE_EXPRESSIONS, LibTarget.JVM))
        assertTrue(CapabilityMatrix.supports("chicory", Capability.WASM_AOT, LibTarget.JVM))
        assertFalse(CapabilityMatrix.supports("chicory", Capability.WASM_INTERPRET, LibTarget.IOS_ARM64))
        assertTrue(CapabilityMatrix.supports("chasm", Capability.WASM_INTERPRET, LibTarget.IOS_ARM64))
        val gaps =
            CapabilityMatrix.gaps(
                LibTarget.IOS_ARM64,
                setOf(Capability.WASM_AOT, Capability.WASM_SIMD, Capability.LOTTIE_RENDER),
            )
        assertEquals(setOf(Capability.WASM_AOT, Capability.WASM_SIMD), gaps)
        val table = CapabilityMatrix.markdownTable(listOf(LibTarget.JVM, LibTarget.IOS_ARM64))
        assertTrue(table.contains("lottie render"))
        assertTrue(table.contains("compottie"))
    }
}
