package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CasKeyV2Test {
    private fun components(
        account: String = "cuenta-a",
        density: Density = Density.X1,
        frameStart: Long = 0,
        frameEnd: Long = 60,
    ): CasKeyComponents =
        CasKeyComponents(
            account = AccountId(account),
            project = ProjectId("proyecto-1"),
            kind = ChunkKind.FRAMES,
            density = density,
            canvas = Canvas.VERTICAL_1080,
            frameStart = frameStart,
            frameEndExclusive = frameEnd,
            frameRate = FrameRate.FPS_30,
            colorSpace = ColorSpace.SRGB,
            alpha = AlphaMode.OPAQUE,
            presetId = "preset-x",
            presetVersion = 3,
            paramsDigest = IdentityDigests.paramsDigest(mapOf("titulo" to "hola", "color" to "rojo")),
            assetsDigest = IdentityDigests.assetsDigest(listOf(Hashing.sha256Hex("asset1"))),
            engineVersion = "2.0.0",
            encoderProfile = "h264-reel-v1",
        )

    @Test
    fun accountChangesIdentity() {
        val a = CasKeyV2(components(account = "cuenta-a"))
        val b = CasKeyV2(components(account = "cuenta-b"))
        assertNotEquals(a.digest, b.digest)
        assertTrue(a.storagePath().contains("cuenta-a"))
        assertTrue(b.storagePath().contains("cuenta-b"))
    }

    @Test
    fun densityChangesIdentity() {
        val x1 = CasKeyV2(components(density = Density.X1))
        val x2 = CasKeyV2(components(density = Density.X2))
        val x15 = CasKeyV2(components(density = Density.of(3, 2)))
        assertNotEquals(x1.digest, x2.digest)
        assertNotEquals(x1.digest, x15.digest)
        assertTrue(x2.storagePath().contains("d2_1"))
        assertTrue(x15.storagePath().contains("d3_2"))
    }

    @Test
    fun sameComponentsSameDigest() {
        assertEquals(CasKeyV2(components()).digest, CasKeyV2(components()).digest)
        assertEquals(
            CasKeyV2(components()).toTransportString(),
            CasKeyV2(components()).toTransportString(),
        )
    }

    @Test
    fun transportRoundTrip() {
        val key = CasKeyV2(components(density = Density.of(3, 2), frameStart = 120, frameEnd = 240))
        val parsed = CasKeyV2.parse(key.toTransportString())
        assertTrue(parsed.isOk)
        assertEquals(key.digest, parsed.valueOrNull()?.digest)
        assertEquals(key.components, parsed.valueOrNull()?.components)
    }

    @Test
    fun legacyKeysRejectedNotServed() {
        val legacyForms =
            listOf(
                "cas1:preset-x/abc/0-60",
                "v1:whatever",
                Hashing.sha256Hex("bare"),
                "preset-x/params/0-60",
            )
        for (legacy in legacyForms) {
            val parsed = CasKeyV2.parse(legacy)
            assertFalse(parsed.isOk, "legacy key accepted: $legacy")
            assertEquals("legacy_key_rejected", parsed.errorOrNull()?.code)
        }
    }

    @Test
    fun nonCanonicalEncodingRejected() {
        val key = CasKeyV2(components())
        val tampered = key.toTransportString().replace("density=1:1;", "density=3:2/2;")
        assertFalse(CasKeyV2.parse(tampered).isOk)
        val wrongVersion = key.toTransportString().replace("v=1:2;", "v=1:1;")
        assertFalse(CasKeyV2.parse(wrongVersion).isOk)
    }

    @Test
    fun builderRequiresAccountAndDensity() {
        val missing =
            CasKeyBuilder()
                .project(ProjectId("p1"))
                .frames(0, 60)
                .preset("preset-x", 1)
                .paramsDigest(Hashing.sha256Hex("p"))
                .engineVersion("2.0.0")
                .build()
        assertFalse(missing.isOk)
        val complete =
            CasKeyBuilder()
                .account(AccountId("cuenta-a"))
                .project(ProjectId("p1"))
                .density(Density.X2)
                .frames(0, 60)
                .preset("preset-x", 1)
                .paramsDigest(Hashing.sha256Hex("p"))
                .engineVersion("2.0.0")
                .build()
        assertTrue(complete.isOk)
    }

    @Test
    fun densityParsingExact() {
        assertEquals(Density.X2, Density.parse("2").valueOrNull())
        assertEquals(Density.of(3, 2), Density.parse("3/2").valueOrNull())
        assertEquals(Density.of(3, 2), Density.parse("1.5").valueOrNull())
        assertEquals(Density.of(1, 3), Density.parse("1/3").valueOrNull())
        assertFalse(Density.parse("abc").isOk)
        assertFalse(Density.parse("0").isOk)
        assertFalse(Density.parse("100").isOk)
        assertEquals("d1_3", Density.of(1, 3).bucket())
        assertEquals(540, Density.of(1, 2).scaleDimension(1080))
        assertEquals(1620, Density.of(3, 2).scaleDimension(1080))
    }

    @Test
    fun densitySnapToSupported() {
        val supported = listOf(Density.of(1, 2), Density.X1, Density.X2)
        assertEquals(Density.X1, Density.snap(Density.of(9, 10), supported))
        assertEquals(Density.X2, Density.snap(Density.of(19, 10), supported))
        assertEquals(Density.of(1, 2), Density.snap(Density.of(3, 5), supported))
    }

    @Test
    fun frameRateExactRational() {
        val ntsc = FrameRate.NTSC_29_97
        // 1001 frames at 30000/1001 fps = exactly 33.4 seconds... check micros.
        val micros = ntsc.frameToMicros(30000)
        assertEquals(1001L * 1_000_000L, micros)
        assertEquals(30000L, ntsc.microsToFrame(micros))
        assertEquals(Rational(30000, 1001), ntsc.rate)
    }

    @Test
    fun paramsDigestOrderIndependentAssetsOrderDependent() {
        val a = IdentityDigests.paramsDigest(mapOf("x" to "1", "y" to "2"))
        val b = IdentityDigests.paramsDigest(mapOf("y" to "2", "x" to "1"))
        assertEquals(a, b)
        val asset1 = Hashing.sha256Hex("a")
        val asset2 = Hashing.sha256Hex("b")
        assertNotEquals(
            IdentityDigests.assetsDigest(listOf(asset1, asset2)),
            IdentityDigests.assetsDigest(listOf(asset2, asset1)),
        )
    }

    @Test
    fun canvasPixelSizeByDensity() {
        assertEquals(1080, Canvas.VERTICAL_1080.pixelWidth(Density.X1))
        assertEquals(2160, Canvas.VERTICAL_1080.pixelWidth(Density.X2))
        assertEquals(540, Canvas.VERTICAL_1080.pixelWidth(Density.of(1, 2)))
        assertTrue(Canvas.VERTICAL_1080.isVertical)
        assertEquals(Rational(9, 16), Canvas.VERTICAL_1080.aspect)
    }
}
