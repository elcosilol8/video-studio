package com.rotalex.videostudio.core.engine.engine2.kernel

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Vec2
import com.rotalex.videostudio.core.engine.engine2.measure.EnvFingerprint
import com.rotalex.videostudio.core.engine.engine2.measure.Measurement
import com.rotalex.videostudio.core.engine.engine2.measure.MeasurementBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class KernelGateTest {
    private fun fingerprint(): EnvFingerprint =
        EnvFingerprint(
            "cpu-a",
            8,
            16L * 1024 * 1024 * 1024,
            "Linux",
            "6.8",
            "21",
            "2.0.0",
            "nvme",
        )

    private fun measurement(
        name: String,
        base: Double,
        swap: Boolean = false,
    ): Measurement {
        val builder = MeasurementBuilder(name, fingerprint())
        val durations = listOf(1.0, 1.01, 0.99, 1.005, 0.995, 1.002, 0.998, 1.001, 0.999)
        durations.forEachIndexed { i, factor ->
            builder.sampleMillis(
                base * factor,
                LogicalTime(i * 1000L),
                swapInPages = if (swap && i == 1) 5 else 0,
            )
        }
        return builder.build()
    }

    private fun candidate(
        speedupBase: Double,
        parity: ParityResult = ParityResult(0.001, 0.0001, 0, 10000, 1.0 / 255),
        compileMillis: Double = 100.0,
        swap: Boolean = false,
    ): KernelCandidate =
        KernelCandidate(
            spec = KernelSpec("blur", 1, "gaussian blur", 4_000_000, 4_000_000, expectedCallsPerRender = 1800),
            backend = KernelBackend.SKSL_GPU,
            parity = parity,
            compileMillis = compileMillis,
            residentMemoryBytes = 10_000_000,
            measurement = measurement("blur-sksl", speedupBase, swap),
        )

    @Test
    fun gateAdoptsProvenKernel() {
        val reference = measurement("blur-kotlin", 10.0)
        val decision = KernelGate.evaluate(reference, candidate(speedupBase = 3.0))
        assertTrue(decision.adopted, decision.render())
        assertTrue(decision.speedup!! > 3.0)
        assertTrue(decision.breakEvenCalls!! < 100)
    }

    @Test
    fun gateRejectsSmallSpeedup() {
        val reference = measurement("blur-kotlin", 10.0)
        val decision = KernelGate.evaluate(reference, candidate(speedupBase = 9.0))
        assertFalse(decision.adopted)
        assertTrue(GateFailure.SPEEDUP_TOO_SMALL in decision.failures)
    }

    @Test
    fun gateRejectsParityFailure() {
        val reference = measurement("blur-kotlin", 10.0)
        val badParity = ParityResult(0.5, 0.1, 5000, 10000, 1.0 / 255)
        val decision = KernelGate.evaluate(reference, candidate(3.0, parity = badParity))
        assertFalse(decision.adopted)
        assertTrue(GateFailure.PARITY in decision.failures)
    }

    @Test
    fun gateRejectsSwapContaminatedProfiling() {
        val reference = measurement("blur-kotlin", 10.0)
        val decision = KernelGate.evaluate(reference, candidate(3.0, swap = true))
        assertFalse(decision.adopted)
        assertTrue(GateFailure.INVALID_MEASUREMENT in decision.failures)
    }

    @Test
    fun gateRejectsSlowAmortization() {
        val reference = measurement("blur-kotlin", 10.0)
        // Saving 7ms/call, compile 10 minutes: never amortizes.
        val decision = KernelGate.evaluate(reference, candidate(3.0, compileMillis = 600_000.0))
        assertFalse(decision.adopted)
        assertTrue(GateFailure.AMORTIZATION in decision.failures)
    }

    @Test
    fun registryFallsBackToPureKotlin() {
        val registry = KernelRegistry()
        val spec = KernelSpec("blur", 1, "blur", 100, 100, 1800)
        registry.register(spec)
        assertEquals(KernelBackend.PURE_KOTLIN, registry.selectedBackend("blur-v1"))
        assertFalse(registry.requireAdopted("blur-v1", KernelBackend.JNI_NATIVE).isOk)
        val reference = measurement("blur-kotlin", 10.0)
        val decision = KernelGate.evaluate(reference, candidate(3.0))
        registry.recordDecision(decision)
        assertEquals(KernelBackend.SKSL_GPU, registry.selectedBackend("blur-v1"))
        assertTrue(registry.requireAdopted("blur-v1", KernelBackend.SKSL_GPU).isOk)
        // Version bump invalidates adoption.
        assertEquals(KernelBackend.PURE_KOTLIN, registry.selectedBackend("blur-v2"))
    }

    @Test
    fun parityCompare() {
        val reference = FloatArray(400) { 0.5f }
        val identical = ParityResult.compare(reference, reference.copyOf())
        assertTrue(identical.withinTolerance)
        assertEquals(0.0, identical.maxAbsDiff, 1e-9)
        val shifted = FloatArray(400) { 0.9f }
        assertFalse(ParityResult.compare(reference, shifted).withinTolerance)
    }
}

class ReferenceKernelsTest {
    @Test
    fun boxBlurSolidStaysSolid() {
        val image = RgbaImage.solid(16, 16, 0.25f, 0.5f, 0.75f)
        val blurred = ReferenceKernels.boxBlur(image, 3)
        assertEquals(0.25f, blurred.get(8, 8, 0), 1e-6f)
        assertEquals(0.5f, blurred.get(8, 8, 1), 1e-6f)
    }

    @Test
    fun blurSpreadsImpulse() {
        val image = RgbaImage.solid(21, 21, 0f, 0f, 0f)
        image.set(10, 10, 1f, 1f, 1f, 1f)
        val blurred = ReferenceKernels.gaussianBlurExact(image, 2.0)
        assertTrue(blurred.get(10, 10, 0) > blurred.get(15, 10, 0))
        assertTrue(blurred.get(15, 10, 0) > 0f)
        val total = blurred.pixels.filterIndexed { i, _ -> i % 4 == 0 }.sum()
        assertEquals(1.0f, total, 0.05f)
    }

    @Test
    fun compositeModes() {
        val dst = RgbaImage.solid(4, 4, 0.5f, 0.5f, 0.5f)
        val src = RgbaImage.solid(4, 4, 0.5f, 0.5f, 0.5f)
        val multiply = ReferenceKernels.composite(dst, src, 1f, ReferenceKernels.BlendMode.MULTIPLY)
        assertEquals(0.25f, multiply.get(0, 0, 0), 1e-6f)
        val screen = ReferenceKernels.composite(dst, src, 1f, ReferenceKernels.BlendMode.SCREEN)
        assertEquals(0.75f, screen.get(0, 0, 0), 1e-6f)
        val half = ReferenceKernels.composite(dst, src, 0.5f, ReferenceKernels.BlendMode.NORMAL)
        assertEquals(0.5f, half.get(0, 0, 0), 1e-6f)
    }

    @Test
    fun colorGradeExposureAndSaturation() {
        val image = RgbaImage.solid(4, 4, 0.25f, 0.25f, 0.25f)
        val brighter =
            ReferenceKernels.colorGrade(
                image,
                ReferenceKernels.ColorGrade(exposureEv = 1.0),
            )
        assertEquals(0.5f, brighter.get(0, 0, 0), 0.01f)
        val color = RgbaImage.solid(4, 4, 1f, 0f, 0f)
        val gray =
            ReferenceKernels.colorGrade(
                color,
                ReferenceKernels.ColorGrade(saturation = 0.0),
            )
        assertEquals(gray.get(0, 0, 0), gray.get(0, 0, 1), 1e-6f)
        assertEquals(gray.get(0, 0, 1), gray.get(0, 0, 2), 1e-6f)
    }

    @Test
    fun resizeAndRotate() {
        val image = RgbaImage.gradient(100, 100)
        val small = ReferenceKernels.resizeBilinear(image, 50, 50)
        assertEquals(50, small.width)
        assertTrue(abs(small.get(25, 25, 0) - 0.5f) < 0.05f)
        val rotated = ReferenceKernels.rotate(RgbaImage.solid(10, 10, 1f, 0f, 0f), 0.0)
        assertEquals(1f, rotated.get(5, 5, 0), 0.01f)
    }

    @Test
    fun chromaKeyRemovesGreen() {
        val image = RgbaImage.solid(4, 4, 0f, 1f, 0f)
        val keyed = ReferenceKernels.chromaKey(image, 0f, 1f, 0f, 0.1f, 0.2f)
        assertEquals(0f, keyed.get(0, 0, 3), 1e-6f)
        val subject = RgbaImage.solid(4, 4, 1f, 0.5f, 0.5f)
        val kept = ReferenceKernels.chromaKey(subject, 0f, 1f, 0f, 0.1f, 0.2f)
        assertEquals(1f, kept.get(0, 0, 3), 1e-6f)
    }

    @Test
    fun imageOpsHistogramOtsuMorphology() {
        val image =
            RgbaImage(
                10,
                10,
                FloatArray(400) { i ->
                    if ((i / 4) % 10 < 5) 0f else 1f
                },
            )
        // Fix alpha channel to 1.
        for (i in image.pixels.indices step 4) image.pixels[i + 3] = 1f
        val threshold = ImageOps.otsuThreshold(image)
        assertTrue(threshold in 0.0..1.0)
        val stats = ImageOps.stats(image)
        assertEquals(0.5, stats.meanLuma, 0.05)
        val dilated = ImageOps.dilate(image, 1)
        assertTrue(ImageOps.stats(dilated).meanLuma > stats.meanLuma)
        val mask = ImageOps.floodFillMask(image, 0, 0, 0.1f)
        assertEquals(50, mask.count { it })
        val dist = ImageOps.distanceTransform(mask, 10, 10)
        assertTrue(dist[0] > 0f)
    }

    @Test
    fun sdfShapesAndMask() {
        val circle = SdfShapes.circle(Vec2(50.0, 50.0), 20.0)
        assertTrue(circle.distance(Vec2(50.0, 50.0)) < 0)
        assertEquals(0.0, circle.distance(Vec2(70.0, 50.0)), 1e-9)
        assertTrue(circle.distance(Vec2(100.0, 50.0)) > 0)
        val mask = SdfShapes.rasterizeMask(circle, 100, 100)
        assertEquals(1f, mask[50 * 100 + 50], 1e-6f)
        assertEquals(0f, mask[0], 1e-6f)
        val coverage = SdfShapes.coverage(circle, 100.0, 100.0)
        assertEquals(Math.PI * 400 / 10_000, coverage, 0.01)
        val blended =
            SdfShapes.smoothUnion(
                SdfShapes.circle(Vec2(40.0, 50.0), 15.0),
                SdfShapes.circle(Vec2(60.0, 50.0), 15.0),
                smoothness = 10.0,
            )
        assertTrue(blended.distance(Vec2(50.0, 50.0)) < 0)
    }

    @Test
    fun audioKernels() {
        val sampleRate = 48000
        val sine =
            DoubleArray(sampleRate) { i ->
                0.5 * kotlin.math.sin(2 * Math.PI * 440 * i / sampleRate)
            }
        assertEquals(0.5, AudioKernels.peak(sine), 0.01)
        assertEquals(0.5 / kotlin.math.sqrt(2.0), AudioKernels.rms(sine), 0.01)
        val lufs = AudioKernels.integratedLufs(sine, sampleRate)
        assertTrue(lufs in -20.0..-5.0, "lufs=$lufs")
        val gain = AudioKernels.normalizationGainDb(sine, sampleRate, targetLufs = -14.0)
        val normalized = AudioKernels.gainDb(sine, gain)
        assertTrue(AudioKernels.peak(normalized) <= 0.9)
        val resampled = AudioKernels.resample(sine, 48000, 24000)
        assertEquals(sampleRate / 2, resampled.size)
        val limited = AudioKernels.softLimit(DoubleArray(100) { 2.0 }, ceilingDb = -1.0)
        assertTrue(limited.all { it <= 0.9 })
        val silence = AudioKernels.silenceRegions(DoubleArray(48000), sampleRate)
        assertEquals(1, silence.size)
    }
}

class SkSlValidatorTest {
    private val validShader =
        """
        uniform float uFrameTime;
        uniform float2 uResolution;
        uniform float4 uColor;
        half4 main(float2 coord) {
            float2 uv = coord / uResolution;
            float pulse = 0.5 + 0.5 * sin(uFrameTime);
            return half4(uColor.rgb * pulse * uv.x, uColor.a);
        }
        """.trimIndent()

    @Test
    fun validShaderPasses() {
        val report = SkSlValidator.validate(validShader)
        assertTrue(report.isValid, report.render())
        assertEquals(3, report.uniforms.size)
        assertTrue("main" in report.functions)
    }

    @Test
    fun forbiddenConstructsRejected() {
        val shader =
            """
            uniform float uFrameTime;
            half4 main(float2 coord) {
                float d = dFdx(coord.x) + uFrameTime;
                return half4(d, d, d, 1.0);
            }
            """.trimIndent()
        val report = SkSlValidator.validate(shader)
        assertFalse(report.isValid)
        assertTrue(report.problems.any { it.code.startsWith("forbidden") })
    }

    @Test
    fun unboundedLoopAndMissingMain() {
        val shader = "uniform float uX;\nfloat helper() { while (true) { } return uX; }"
        val report = SkSlValidator.validate(shader)
        assertFalse(report.isValid)
        assertTrue(report.problems.any { it.code == "missing_main" })
    }

    @Test
    fun boundedLoopOkHugeLoopRejected() {
        val ok =
            """
            uniform float uFrameTime;
            half4 main(float2 coord) {
                float acc = 0.0;
                for (int i = 0; i < 16; i++) { acc += uFrameTime; }
                return half4(acc, acc, acc, 1.0);
            }
            """.trimIndent()
        assertTrue(SkSlValidator.validate(ok).isValid)
        val huge = ok.replace("< 16", "< 100000")
        assertFalse(SkSlValidator.validate(huge).isValid)
    }

    @Test
    fun bindingCheck() {
        val report = SkSlValidator.validate(validShader)
        val good =
            mapOf(
                "uFrameTime" to UniformType.FLOAT,
                "uResolution" to UniformType.FLOAT2,
                "uColor" to UniformType.FLOAT4,
            )
        assertTrue(SkSlValidator.checkBindings(report, good).isEmpty())
        val missing = good - "uColor"
        assertTrue(SkSlValidator.checkBindings(report, missing).isNotEmpty())
        val wrongType = good + ("uColor" to UniformType.FLOAT)
        assertTrue(SkSlValidator.checkBindings(report, wrongType).isNotEmpty())
    }

    @Test
    fun jniSpecValidation() {
        val good =
            JniBridgeSpec(
                "blur-v1",
                "videostudio_kernels",
                "Java_com_rotalex_Blur_run",
                JniBridgeSpec.Ownership.CALLER_OWNS,
                JniBridgeSpec.Ownership.CALLER_OWNS,
                true,
            )
        assertTrue(good.validate().isEmpty())
        val bad = good.copy(symbol = "blur_run")
        assertTrue(bad.validate().isNotEmpty())
    }
}
