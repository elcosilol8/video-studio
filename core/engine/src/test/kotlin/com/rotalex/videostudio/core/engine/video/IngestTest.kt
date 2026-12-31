package com.rotalex.videostudio.core.engine.video

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class IngestTest {
    private fun phoneClip(): SourceProbe =
        SourceProbe(
            codec = "h264",
            width = 1920,
            height = 1080,
            pixelFormat = PixelFormat.NV12,
            frameRate = FrameRate.FPS_30,
            constantFrameRate = false,
            rotationDegrees = 90,
            color = ColorMetadata.UNSPECIFIED,
            frameCount = 900,
            durationSeconds = Rational(30, 1),
            hasAudio = true,
            audioSampleRate = 44100,
            audioChannels = 1,
        )

    @Test
    fun `display dimensions apply rotation and sar`() {
        val rotated = phoneClip()
        assertEquals(1080, rotated.displayWidth)
        assertEquals(1920, rotated.displayHeight)
        val anamorphic =
            SourceProbe(
                codec = "mpeg2video",
                width = 720,
                height = 480,
                pixelFormat = PixelFormat.YUV420P,
                frameRate = FrameRate.FPS_29_97,
                constantFrameRate = true,
                sampleAspectRatio = Rational(32, 27),
            )
        assertEquals(853, anamorphic.displayWidth)
        assertEquals(480, anamorphic.displayHeight)
    }

    @Test
    fun `plan normalizes phone clip`() {
        val plan = Ingest.plan(phoneClip())
        assertFalse(plan.passthrough)
        assertEquals(1080, plan.outputWidth)
        assertEquals(1920, plan.outputHeight)
        assertEquals(PixelFormat.YUV422P10, plan.outputPixelFormat)
        val descriptions = plan.steps.map { it.describe() }
        assertTrue(descriptions.any { it.startsWith("bake-rotation") })
        assertTrue(descriptions.any { it.startsWith("cfr") })
        assertTrue(descriptions.any { it.startsWith("pixfmt") })
        assertTrue(descriptions.any { it.startsWith("encode-ffv1") })
        assertTrue(descriptions.any { it == "build-frame-index" })
        assertTrue(descriptions.any { it.startsWith("extract-audio") })
        assertTrue(descriptions.any { it.startsWith("tag-color") })
        // Rotation is fixed before encoding.
        assertTrue(
            descriptions.indexOfFirst { it.startsWith("bake-rotation") } <
                descriptions.indexOfFirst { it.startsWith("encode-ffv1") },
        )
    }

    @Test
    fun `already normalized source passes through`() {
        val source =
            SourceProbe(
                codec = "ffv1",
                width = 1920,
                height = 1080,
                pixelFormat = PixelFormat.YUV422P10,
                frameRate = FrameRate.FPS_25,
                constantFrameRate = true,
                color = ColorMetadata.BT709_LIMITED,
                frameCount = 250,
            )
        assertTrue(Ingest.satisfiesContract(source))
        val plan = Ingest.plan(source)
        assertTrue(plan.passthrough)
        assertTrue(plan.steps.isEmpty())
        assertEquals("passthrough", plan.summary())
    }

    @Test
    fun `anamorphic source gets squared`() {
        val source =
            SourceProbe(
                codec = "h264",
                width = 720,
                height = 480,
                pixelFormat = PixelFormat.YUV420P,
                frameRate = FrameRate.FPS_25,
                constantFrameRate = true,
                sampleAspectRatio = Rational(64, 45),
                color = ColorMetadata.BT709_LIMITED,
            )
        val plan = Ingest.plan(source)
        assertEquals(1024, plan.outputWidth)
        assertTrue(
            plan.steps.any { it is IngestStep.SquarePixels },
        )
    }

    @Test
    fun `odd dimensions are padded even`() {
        val source =
            SourceProbe(
                codec = "h264",
                width = 853,
                height = 479,
                pixelFormat = PixelFormat.YUV420P,
                frameRate = FrameRate.FPS_30,
                constantFrameRate = true,
                color = ColorMetadata.BT709_LIMITED,
            )
        val plan = Ingest.plan(source)
        assertEquals(854, plan.outputWidth)
        assertEquals(480, plan.outputHeight)
    }

    @Test
    fun `color inference by resolution and transfer`() {
        val hd = phoneClip().copy(rotationDegrees = 0)
        assertEquals(ColorMetadata.BT709_LIMITED, Ingest.inferColor(hd))
        val uhd = hd.copy(width = 3840, height = 2160)
        assertEquals("bt2020", Ingest.inferColor(uhd).primaries)
        val sd = hd.copy(width = 720, height = 480)
        assertEquals("smpte170m", Ingest.inferColor(sd).matrix)
        val pq =
            hd.copy(
                color = ColorMetadata("unknown", "unknown", "smpte2084", "unknown"),
            )
        assertEquals(ColorMetadata.BT2020_PQ, Ingest.inferColor(pq))
        // Explicit metadata is never overridden.
        val explicit = hd.copy(color = ColorMetadata.BT2020_HLG)
        assertEquals(ColorMetadata.BT2020_HLG, Ingest.inferColor(explicit))
    }

    @Test
    fun `hdr source keeps 10 bit and is flagged`() {
        val source =
            SourceProbe(
                codec = "hevc",
                width = 3840,
                height = 2160,
                pixelFormat = PixelFormat.P010,
                frameRate = FrameRate.FPS_59_94,
                constantFrameRate = true,
                color = ColorMetadata.BT2020_PQ,
            )
        assertTrue(source.isHdr)
        val plan = Ingest.plan(source)
        assertEquals(10, plan.outputPixelFormat.bitDepth)
        assertEquals(ColorMetadata.BT2020_PQ, plan.outputColor)
    }

    @Test
    fun `reject reasons`() {
        val tooBig = phoneClip().copy(width = 15360, height = 8640)
        assertTrue(Ingest.rejectReasons(tooBig).isNotEmpty())
        val tooFast = phoneClip().copy(frameRate = FrameRate(240, 1))
        assertTrue(
            Ingest.rejectReasons(tooFast).any { it.contains("frame rate") },
        )
        val badRotation = phoneClip().copy(rotationDegrees = 45)
        assertTrue(
            Ingest.rejectReasons(badRotation).any { it.contains("rotation") },
        )
        assertThrows<IllegalArgumentException> { Ingest.plan(tooBig) }
    }

    @Test
    fun `fingerprint deterministic and sensitive`() {
        val source = phoneClip()
        val plan = Ingest.plan(source)
        val a = Ingest.fingerprint(source, plan, 900)
        val b = Ingest.fingerprint(source, plan, 900)
        assertEquals(a, b)
        assertTrue(a.startsWith("ffv1-"))
        val different = Ingest.fingerprint(source, plan, 901)
        assertFalse(a == different)
    }

    @Test
    fun `manifest round trips through text`() {
        val source = phoneClip()
        val plan = Ingest.plan(source)
        val manifest = Ingest.manifest(source, plan, 900)
        assertEquals(Rational(30, 1), manifest.duration)
        val parsed = IngestManifest.parse(manifest.serialize())
        assertEquals(manifest, parsed)
    }

    @Test
    fun `expected output frames`() {
        val vfr = phoneClip()
        assertEquals(900L, Ingest.expectedOutputFrames(vfr))
        val cfr = vfr.copy(constantFrameRate = true, frameCount = 1234)
        assertEquals(1234L, Ingest.expectedOutputFrames(cfr))
    }

    @Test
    fun `slice count scales with resolution`() {
        assertTrue(
            Ingest.sliceCountFor(3840, 2160) >=
                Ingest.sliceCountFor(640, 360),
        )
        assertTrue(Ingest.sliceCountFor(640, 360) >= 1)
    }

    @Test
    fun `pixel format byte estimates`() {
        assertEquals(1.5, PixelFormat.YUV420P.bytesPerPixel, 1e-9)
        assertEquals(4.0, PixelFormat.YUV422P10.bytesPerPixel, 1e-9)
        assertEquals(3.0, PixelFormat.RGB24.bytesPerPixel, 1e-9)
        assertEquals(4.0, PixelFormat.RGBA.bytesPerPixel, 1e-9)
        assertTrue(PixelFormat.YUVA444P10.hasAlpha)
    }

    @Test
    fun `estimated raw bytes`() {
        val plan = Ingest.plan(phoneClip())
        val bytes = plan.estimatedRawBytes(900)
        assertTrue(bytes > 0)
        assertEquals(bytes * 2, plan.estimatedRawBytes(1800))
    }

    @Test
    fun `same shape comparison`() {
        val a = phoneClip()
        val b = phoneClip().copy(codec = "hevc")
        assertTrue(Ingest.sameShape(a, b))
        assertFalse(Ingest.sameShape(a, b.copy(width = 1280)))
    }
}
