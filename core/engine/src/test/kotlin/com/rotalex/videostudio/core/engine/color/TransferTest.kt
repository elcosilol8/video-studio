package com.rotalex.videostudio.core.engine.color

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TransferTest {
    private fun assertRoundTrip(
        tf: TransferFunction,
        values: List<Double>,
    ) {
        for (value in values) {
            val back = tf.decode(tf.encode(value))
            assertEquals(value, back, 1e-6, "${tf.name} round trip $value")
        }
    }

    @Test
    fun `srgb known values`() {
        assertEquals(0.0, SrgbTransfer.encode(0.0), 1e-12)
        assertEquals(1.0, SrgbTransfer.encode(1.0), 1e-12)
        // Linear 0.5 -> sRGB ~0.73536
        assertEquals(0.73536, SrgbTransfer.encode(0.5), 1e-4)
        // sRGB 0.5 -> linear ~0.21404
        assertEquals(0.21404, SrgbTransfer.decode(0.5), 1e-4)
        // Linear segment below threshold.
        assertEquals(12.92 * 0.001, SrgbTransfer.encode(0.001), 1e-9)
        assertRoundTrip(SrgbTransfer, listOf(0.0, 0.001, 0.18, 0.5, 1.0))
    }

    @Test
    fun `gamma transfer`() {
        val gamma = GammaTransfer(2.2)
        assertEquals(1.0, gamma.encode(1.0), 1e-12)
        assertEquals(0.7297, gamma.encode(0.5), 1e-3)
        assertRoundTrip(gamma, listOf(0.01, 0.18, 0.5, 1.0))
        // Negative values use signed extension.
        assertTrue(gamma.encode(-0.5) < 0.0)
        assertEquals(-0.5, gamma.decode(gamma.encode(-0.5)), 1e-9)
    }

    @Test
    fun `rec709 oetf and bt1886`() {
        assertEquals(0.0, Rec709Transfer.encode(0.0), 1e-12)
        assertEquals(1.0, Rec709Transfer.encode(1.0), 1e-3)
        // Linear segment: 4.5 * 0.01
        assertEquals(0.045, Rec709Transfer.encode(0.01), 1e-9)
        // BT.1886 decode is gamma 2.4.
        assertEquals(
            Math.pow(0.5, 2.4),
            Rec709Transfer.decode(0.5),
            1e-12,
        )
        // Exact OETF inverse round-trips.
        for (value in listOf(0.001, 0.018, 0.18, 0.5, 1.0)) {
            assertEquals(
                value,
                Rec709Transfer.decodeOetfInverse(
                    Rec709Transfer.encode(value),
                ),
                1e-6,
            )
        }
    }

    @Test
    fun `pq known values`() {
        assertEquals(0.0, PqTransfer.encode(0.0), 1e-9)
        assertEquals(1.0, PqTransfer.encode(1.0), 1e-9)
        assertEquals(1.0, PqTransfer.encodeNits(10000.0), 1e-9)
        // 100 nits -> PQ signal ~0.5081
        assertEquals(0.5081, PqTransfer.encodeNits(100.0), 1e-3)
        // 1000 nits -> ~0.7518
        assertEquals(0.7518, PqTransfer.encodeNits(1000.0), 1e-3)
        // SDR reference white 203 nits -> ~0.5807
        assertEquals(0.5807, PqTransfer.sdrReferenceWhiteSignal(), 1e-3)
        assertEquals(
            1000.0,
            PqTransfer.decodeToNits(PqTransfer.encodeNits(1000.0)),
            1e-6,
        )
        assertRoundTrip(PqTransfer, listOf(0.0, 0.001, 0.01, 0.1, 0.5, 1.0))
    }

    @Test
    fun `pq is monotonic`() {
        var previous = -1.0
        for (nits in listOf(0.0, 1.0, 10.0, 100.0, 400.0, 1000.0, 4000.0, 10000.0)) {
            val signal = PqTransfer.encodeNits(nits)
            assertTrue(signal > previous)
            previous = signal
        }
    }

    @Test
    fun `hlg known values and round trip`() {
        assertEquals(0.0, HlgTransfer.encode(0.0), 1e-12)
        assertEquals(0.5, HlgTransfer.encode(1.0 / 12.0), 1e-9)
        assertEquals(1.0, HlgTransfer.encode(1.0), 1e-3)
        assertEquals(1.0 / 12.0, HlgTransfer.decode(0.5), 1e-9)
        assertRoundTrip(HlgTransfer, listOf(0.0, 0.01, 1.0 / 12.0, 0.25, 0.5, 1.0))
    }

    @Test
    fun `hlg ootf scales by luminance`() {
        val scene = Vec3(0.5, 0.5, 0.5)
        val display = HlgTransfer.hlgOotf(scene, 1000.0)
        // Gray: Ys = 0.5, gamma 1.2 at 1000 nits.
        val expected = 1000.0 * 0.5 * Math.pow(0.5, 0.2)
        assertEquals(expected, display.y, 1e-6)
        // Inverse OOTF recovers scene values.
        val back = HlgTransfer.hlgInverseOotf(display, 1000.0)
        assertEquals(scene.y, back.y, 1e-6)
        assertEquals(1.2, HlgTransfer.hlgGamma(1000.0), 1e-9)
        assertTrue(HlgTransfer.hlgGamma(4000.0) > 1.2)
    }

    @Test
    fun `linear and log transfers`() {
        assertEquals(0.42, LinearTransfer.encode(0.42), 1e-12)
        val log = LogTransfer()
        assertRoundTrip(log, listOf(0.01, 0.18, 0.5, 1.0))
    }

    @Test
    fun `transfer registry`() {
        assertNotNull(TransferFunctions.byName("smpte2084"))
        assertNotNull(TransferFunctions.byName("arib-std-b67"))
        assertNotNull(TransferFunctions.byName("bt709"))
        assertNotNull(TransferFunctions.byName("iec61966-2-1"))
        assertNull(TransferFunctions.byName("nope"))
        assertTrue(TransferFunctions.isHdr("pq"))
        assertTrue(TransferFunctions.isHdr("hlg"))
        assertFalse(TransferFunctions.isHdr("srgb"))
    }

    @Test
    fun `convert signal srgb to rec2020 pq`() {
        val srgbWhite = Vec3.ONE
        val converted =
            convertSignal(
                srgbWhite,
                RgbColorSpace.SRGB,
                SrgbTransfer,
                RgbColorSpace.REC2020,
                PqTransfer,
            )
        // Linear white 1.0 in PQ-normalized domain is 10000 nits -> 1.0.
        assertEquals(1.0, converted.x, 1e-6)
        assertEquals(1.0, converted.y, 1e-6)
        assertEquals(1.0, converted.z, 1e-6)
        // Round trip back.
        val back =
            convertSignal(
                converted,
                RgbColorSpace.REC2020,
                PqTransfer,
                RgbColorSpace.SRGB,
                SrgbTransfer,
            )
        assertEquals(1.0, back.x, 1e-6)
    }

    @Test
    fun `exposure stops`() {
        val doubled = applyExposureStops(Vec3(0.25, 0.5, 1.0), 1.0)
        assertEquals(0.5, doubled.x, 1e-12)
        assertEquals(2.0, stopsToMultiplier(1.0), 1e-12)
        assertEquals(0.5, stopsToMultiplier(-1.0), 1e-12)
        assertEquals(2.0, multiplierToStops(4.0), 1e-12)
        assertEquals(
            1.5,
            multiplierToStops(stopsToMultiplier(1.5)),
            1e-12,
        )
    }

    @Test
    fun `rgb encode decode per component`() {
        val linear = Vec3(0.1, 0.5, 0.9)
        val signal = SrgbTransfer.encodeRgb(linear)
        val back = SrgbTransfer.decodeRgb(signal)
        assertEquals(linear.x, back.x, 1e-9)
        assertEquals(linear.y, back.y, 1e-9)
        assertEquals(linear.z, back.z, 1e-9)
    }
}
