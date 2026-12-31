package com.rotalex.videostudio.core.engine.temporal

import com.rotalex.videostudio.core.engine.masks.Point2
import com.rotalex.videostudio.core.engine.masks.Rgba
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TemporalTest {
    private fun frame(
        color: Rgba,
        size: Int = 4,
    ): Array<Rgba> = Array(size) { color }

    @Test
    fun `echo dependencies span past frames`() {
        val params = EchoParams(echoCount = 3, spacingFrames = 2)
        assertEquals(listOf(10, 8, 6, 4), Echo.dependencies(10, params))
        assertEquals(listOf(10, 12, 14, 16), Echo.dependencies(10, params, direction = 1))
        assertEquals(6, params.spanFrames)
        assertEquals(1.0, params.weight(0))
        assertTrue(params.weight(2) < params.weight(1))
    }

    @Test
    fun `echo operators combine copies`() {
        val frames =
            listOf(
                frame(Rgba(1f, 0f, 0f, 1f)),
                frame(Rgba(0f, 1f, 0f, 1f)),
                frame(Rgba(0f, 0f, 1f, 1f)),
            )
        val maximum = Echo.combine(frames, EchoParams(operator = EchoOperator.MAXIMUM))
        assertEquals(Rgba(1f, 1f, 1f, 1f), maximum[0])
        val minimum = Echo.combine(frames, EchoParams(operator = EchoOperator.MINIMUM))
        assertEquals(Rgba(0f, 0f, 0f, 1f), minimum[0])
        val average =
            Echo.combine(
                frames,
                EchoParams(operator = EchoOperator.AVERAGE, decay = 1.0),
            )
        assertEquals(1f / 3f, average[0].r, 0.001f)
        val behind = Echo.combine(frames, EchoParams(operator = EchoOperator.COMPOSITE_BEHIND))
        assertEquals(1f, behind[0].r, 0.001f) // current frame on top, opaque
        val single = Echo.combine(listOf(frames.first()), EchoParams())
        assertEquals(frames.first()[0], single[0])
    }

    @Test
    fun `echo add gain and decay planning`() {
        val params = EchoParams(echoCount = 2, decay = 0.5)
        assertEquals(1.75, Echo.peakGain(params), 0.001)
        assertTrue(Echo.echoesToDecay(0.5, 0.01) in 6..8)
        assertEquals(1, Echo.echoesToDecay(0.0))
    }

    @Test
    fun `motion energy and strobe and shutter`() {
        val frames = listOf(frame(Rgba.BLACK), frame(Rgba.WHITE), frame(Rgba.WHITE))
        val energy = Echo.motionEnergy(frames)
        assertTrue(energy.all { it > 0.9f })
        assertEquals(0, Echo.strobeSourceFrame(0, 3))
        assertEquals(0, Echo.strobeSourceFrame(2, 3))
        assertEquals(3, Echo.strobeSourceFrame(4, 3))
        val samples = Echo.shutterSamples(10.0, 180.0, 4)
        assertEquals(4, samples.size)
        assertEquals(1.0, samples.sumOf { it.second }, 1e-9)
        assertTrue(samples.first().first < 10.0 && samples.last().first > 10.0)
        val blurred =
            Echo.accumulate(
                listOf(frame(Rgba.BLACK) to 1.0, frame(Rgba.WHITE) to 1.0),
            )
        assertEquals(0.5f, blurred[0].r, 0.001f)
    }

    @Test
    fun `time displacement maps and edge modes`() {
        assertEquals(5000L, TimeDisplacement.displacedTimeMs(10_000, 0.5, 10_000))
        assertEquals(10_000L, TimeDisplacement.displacedTimeMs(10_000, 0.0, 10_000))
        assertEquals(0L, TimeDisplacement.applyEdgeMode(-500, 10_000, TimeEdgeMode.CLAMP))
        assertNull(TimeDisplacement.applyEdgeMode(-1, 10_000, TimeEdgeMode.HOLD_TRANSPARENT))
        assertEquals(9_501L, TimeDisplacement.applyEdgeMode(-500, 10_000, TimeEdgeMode.LOOP))
        assertEquals(9_500L, TimeDisplacement.applyEdgeMode(10_500, 10_000, TimeEdgeMode.PING_PONG))
        assertEquals(500L, TimeDisplacement.applyEdgeMode(-500, 10_000, TimeEdgeMode.PING_PONG))

        val gradient = TimeDisplacement.gradientMap(11, 1)
        assertEquals(0f, gradient.first())
        assertEquals(1f, gradient.last())
        val radial = TimeDisplacement.radialMap(11, 11)
        assertTrue(radial[5 * 11 + 5] < radial[0])
        val fromLuma = TimeDisplacement.mapFromLuma(floatArrayOf(0f, 1f), invert = true)
        assertEquals(1f, fromLuma[0])
        assertEquals(0f, fromLuma[1])
        val required = TimeDisplacement.requiredSourceFrames(100, gradient, 20)
        assertEquals(80..100, required)
    }

    @Test
    fun `time remap speed freeze reverse and inverse`() {
        val remap =
            TimeRemap(
                listOf(
                    RemapKeyframe(0, 0),
                    RemapKeyframe(1000, 2000), // 2x
                    RemapKeyframe(2000, 2000), // freeze
                    RemapKeyframe(3000, 1000), // reverse
                ),
            )
        assertEquals(1000L, remap.sourceTimeAt(500))
        assertEquals(2000L, remap.sourceTimeAt(1500))
        assertEquals(2.0, remap.speedAt(500), 0.001)
        assertTrue(remap.isFrozenAt(1500))
        assertTrue(remap.hasReverse)
        assertEquals(3000L, remap.outputDurationMs)
        assertEquals(500L, remap.outputTimeFor(1000))
        assertNull(remap.outputTimeFor(5000))
        val constant = TimeRemap.constantSpeed(0.5, 2000)
        assertEquals(500L, constant.sourceTimeAt(1000))
        val freeze = TimeRemap.freezeThenPlay(5000, 1000, 1000)
        assertEquals(5000L, freeze.sourceTimeAt(500))
        assertEquals(5500L, freeze.sourceTimeAt(1500))
    }

    @Test
    fun `rolling shutter rows and skew`() {
        assertEquals(1000L, RollingShutter.rowTimeMs(1000, 0, 100, 30))
        assertEquals(1030L, RollingShutter.rowTimeMs(1000, 99, 100, 30))
        assertEquals(30.0, RollingShutter.skewPx(1000.0, 30), 0.001)
    }

    @Test
    fun `chroma key alpha for green screen`() {
        val params = ChromaKeyParams(keyColor = Rgba(0f, 1f, 0f), similarity = 0.35, smoothness = 0.12)
        assertEquals(0.0, ChromaKey.alpha(Rgba(0f, 1f, 0f), params), 0.001)
        assertEquals(1.0, ChromaKey.alpha(Rgba(1f, 0.6f, 0.5f), params), 0.001)
        assertEquals(1, ChromaKey.dominantChannel(params.keyColor))
        val distance = ChromaKey.chromaDistance(Rgba(0f, 1f, 0f), Rgba(0f, 1f, 0f))
        assertEquals(0.0, distance, 1e-9)
    }

    @Test
    fun `despill reduces green channel toward others`() {
        val params = ChromaKeyParams(keyColor = Rgba(0f, 1f, 0f), spillSuppression = 1.0)
        val spilled = Rgba(0.4f, 0.9f, 0.4f)
        val cleaned = ChromaKey.despill(spilled, params)
        assertEquals(0.4f, cleaned.g, 0.001f)
        val untouched = ChromaKey.despill(Rgba(0.8f, 0.3f, 0.3f), params)
        assertEquals(0.3f, untouched.g, 0.001f)
    }

    @Test
    fun `key frame report and suggested params`() {
        val params = ChromaKeyParams(keyColor = Rgba(0f, 1f, 0f))
        val pixels = arrayOf(Rgba(0f, 1f, 0f), Rgba(1f, 0.5f, 0.4f), Rgba(0.1f, 0.9f, 0.1f))
        val keyed = ChromaKey.keyFrame(pixels, params)
        assertEquals(0f, keyed[0].a, 0.01f)
        assertEquals(1f, keyed[1].a, 0.01f)
        val report = ChromaKey.report(pixels, params)
        assertTrue(report.transparentRatio > 0.0)
        assertTrue(report.opaqueRatio > 0.0)
        val suggested =
            ChromaKey.suggestParams(
                listOf(Rgba(0.05f, 0.95f, 0.05f), Rgba(0.1f, 0.9f, 0.1f), Rgba(0f, 1f, 0f)),
            )
        assertTrue(suggested.keyColor.g > 0.85f)
        assertTrue(suggested.similarity in 0.05..0.8)
    }

    @Test
    fun `luma and difference keys`() {
        assertEquals(0.0, ChromaKey.lumaAlpha(Rgba.BLACK, 0.2, 0.1), 0.001)
        assertEquals(1.0, ChromaKey.lumaAlpha(Rgba.WHITE, 0.2, 0.1), 0.001)
        assertEquals(0.0, ChromaKey.lumaAlpha(Rgba.WHITE, 0.2, 0.1, invert = true), 0.001)
        assertEquals(0.0, ChromaKey.differenceAlpha(Rgba(0.5f, 0.5f, 0.5f), Rgba(0.5f, 0.5f, 0.5f)), 0.001)
        assertEquals(1.0, ChromaKey.differenceAlpha(Rgba.WHITE, Rgba.BLACK), 0.001)
        val garbage = ChromaKey.garbageMatte(FloatArray(100) { 1f }, 10, 10, 0.2, 0.2, 0.8, 0.8)
        assertEquals(0f, garbage[0])
        assertEquals(1f, garbage[55])
    }

    @Test
    fun `camera projection centre scale and behind`() {
        val camera = Camera25D(focalLengthPx = 1000.0, viewportWidthPx = 1080.0, viewportHeightPx = 1920.0)
        val centre = camera.project(Vec3(0.0, 0.0, 1000.0))
        assertNotNull(centre)
        assertEquals(Point2(540.0, 960.0), centre!!.screen)
        assertEquals(1.0, centre.scale, 0.001)
        val closer = camera.project(Vec3(100.0, 0.0, 500.0))!!
        assertEquals(2.0, closer.scale, 0.001)
        assertEquals(740.0, closer.screen.x, 0.001)
        assertNull(camera.project(Vec3(0.0, 0.0, -100.0)))
        assertTrue(camera.verticalFovDeg > camera.horizontalFovDeg)
        val focal = camera.focalForVerticalFov(camera.verticalFovDeg)
        assertEquals(1000.0, focal, 0.5)
    }

    @Test
    fun `parallax nearer layers move more`() {
        val camera = Camera25D(focalLengthPx = 1000.0)
        val near = camera.parallaxShift(500.0, Point2(10.0, 0.0))
        val far = camera.parallaxShift(2000.0, Point2(10.0, 0.0))
        assertTrue(abs(near.x) > abs(far.x))
        assertTrue(near.x < 0) // camera right -> scene left
    }

    @Test
    fun `scene projection sorts back to front and facing`() {
        val camera = Camera25D(focalLengthPx = 1000.0)
        val back = Layer25D("back", Vec3(0.0, 0.0, 2000.0), 800.0, 800.0)
        val front = Layer25D("front", Vec3(0.0, 0.0, 800.0), 400.0, 400.0)
        val projected = Scene25D.projectScene(camera, listOf(front, back))
        assertEquals(listOf("back", "front"), projected.map { it.layer.id })
        assertTrue(projected.all { it.facingCamera })
        val flipped = Layer25D("flip", Vec3(0.0, 0.0, 1000.0), 100.0, 100.0, rotationYDeg = 180.0)
        assertFalse(Scene25D.projectLayer(camera, flipped)!!.facingCamera)
        assertNotNull(projected.first().screenBounds())
    }

    @Test
    fun `defocus fog and dolly zoom`() {
        assertEquals(0.0, Scene25D.defocusBlurPx(1000.0, 1000.0, 2.0))
        assertTrue(Scene25D.defocusBlurPx(2000.0, 1000.0, 2.0) > 0.0)
        assertEquals(0.5, Scene25D.fogFactor(1500.0, 1000.0, 2000.0), 0.001)
        val fogged = Scene25D.applyFog(Rgba.BLACK, Rgba.WHITE, 0.5)
        assertEquals(0.5f, fogged.r, 0.001f)
        assertEquals(2000.0, Scene25D.dollyZoomFocal(1000.0, 1000.0, 2000.0), 0.001)
    }

    @Test
    fun `lighting ambient point spot parallel`() {
        val ambient = listOf(Light25D("a", LightKind.AMBIENT, intensity = 0.3))
        val ambientLight = Lighting25D.irradiance(Vec3.ZERO, Vec3(0.0, 0.0, -1.0), ambient)
        assertEquals(0.3f, ambientLight.r, 0.001f)

        val point =
            listOf(
                Light25D("p", LightKind.POINT, intensity = 1.0, position = Vec3(0.0, 0.0, -500.0)),
            )
        val lit = Lighting25D.irradiance(Vec3(0.0, 0.0, 1000.0), Vec3(0.0, 0.0, -1.0), point)
        assertTrue(lit.r > 0.0f)
        val backFacing = Lighting25D.irradiance(Vec3(0.0, 0.0, 1000.0), Vec3(0.0, 0.0, 1.0), point)
        assertEquals(0f, backFacing.r, 0.001f)

        val spot =
            listOf(
                Light25D(
                    "s",
                    LightKind.SPOT,
                    position = Vec3(0.0, 0.0, 0.0),
                    direction = Vec3(0.0, 0.0, 1.0),
                    coneAngleDeg = 20.0,
                ),
            )
        val inCone = Lighting25D.irradiance(Vec3(0.0, 0.0, 1000.0), Vec3(0.0, 0.0, -1.0), spot)
        val outCone = Lighting25D.irradiance(Vec3(900.0, 0.0, 1000.0), Vec3(0.0, 0.0, -1.0), spot)
        assertTrue(inCone.r > outCone.r)
    }

    @Test
    fun `shadow quad projection and softness`() {
        val layer = Layer25D("card", Vec3(0.0, 0.0, 1000.0), 200.0, 200.0, castsShadow = true)
        val light =
            Light25D(
                "sun",
                LightKind.PARALLEL,
                direction = Vec3(0.5, 0.0, 1.0),
                castsShadow = true,
            )
        val quad = Lighting25D.shadowQuad(layer, light, receiverZ = 2000.0)
        assertNotNull(quad)
        assertEquals(4, quad!!.size)
        assertTrue(quad.all { it.z == 2000.0 })
        assertTrue(quad.first().x > -100.0) // shifted by light direction
        assertNull(
            Lighting25D.shadowQuad(layer, Light25D("amb", LightKind.AMBIENT), 2000.0),
        )
        assertTrue(Lighting25D.shadowBlurPx(1000.0, 3000.0) > Lighting25D.shadowBlurPx(1000.0, 1200.0))
        assertTrue(Lighting25D.shadowOpacity(0.8, 48.0) < 0.8)
    }

    @Test
    fun `vec3 math`() {
        val a = Vec3(1.0, 2.0, 3.0)
        val b = Vec3(4.0, 5.0, 6.0)
        assertEquals(32.0, a.dot(b))
        assertEquals(Vec3(-3.0, 6.0, -3.0), a.cross(b))
        assertEquals(1.0, a.normalized().length, 1e-9)
        assertEquals(Vec3(2.5, 3.5, 4.5), a.lerp(b, 0.5))
    }
}
