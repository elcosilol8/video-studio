package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class Software3dCodecTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    @Test
    fun vec3AndMat4() {
        val a = Vec3(1.0, 0.0, 0.0)
        val b = Vec3(0.0, 1.0, 0.0)
        assertEquals(Vec3(0.0, 0.0, 1.0), a.cross(b))
        assertEquals(0.0, a.dot(b), 1e-12)
        val rotated = Mat4.rotationY(PI / 2.0).transformPoint(Vec3(1.0, 0.0, 0.0))
        assertEquals(0.0, rotated.x, 1e-9)
        assertEquals(-1.0, rotated.z, 1e-9)
        val moved =
            (
                Mat4.translation(Vec3(10.0, 0.0, 0.0)) *
                    Mat4.scaling(Vec3(2.0, 2.0, 2.0))
            ).transformPoint(Vec3(1.0, 1.0, 1.0))
        assertEquals(Vec3(12.0, 2.0, 2.0), moved)
        val identity = Mat4.identity().transformPoint(Vec3(3.0, 4.0, 5.0))
        assertEquals(Vec3(3.0, 4.0, 5.0), identity)
    }

    @Test
    fun meshFactoryCountsAndBounds() {
        val cube = MeshFactory.cube(2.0)
        assertEquals(8, cube.vertices.size)
        assertEquals(12, cube.triangles.size)
        val (lo, hi) = cube.bounds()
        assertEquals(Vec3(-1.0, -1.0, -1.0), lo)
        assertEquals(Vec3(1.0, 1.0, 1.0), hi)
        val sphere = MeshFactory.sphere(1.0, 16, 10)
        assertTrue(sphere.triangles.size == 16 * 10 * 2)
        assertTrue(sphere.vertices.all { abs(it.length() - 1.0) < 0.02 })
        assertTrue(MeshFactory.torus().triangles.isNotEmpty())
        assertTrue(MeshFactory.cylinder().triangles.isNotEmpty())
        assertEquals(8, MeshFactory.octahedron().triangles.size)
        assertEquals(20, MeshFactory.icosahedron().triangles.size)
        val extruded =
            MeshFactory.extrude(
                PathMath.star(Vec2.ZERO, 1.0, 0.45, 5),
                depth = 0.4,
            )
        assertTrue(extruded.triangles.isNotEmpty())
        val word = MeshFactory.extrudedWord("HAZLO")
        assertTrue(word.triangles.size > 100)
        val voxels =
            MeshFactory.voxelColumns(
                listOf(listOf(1, 2), listOf(3, 1)),
            )
        assertEquals(7 * 12, voxels.triangles.size)
    }

    @Test
    fun objRoundTrip() {
        val cube = MeshFactory.cube(1.4)
        val text = MeshFactory.toObj(cube)
        val parsed = MeshFactory.parseObj(text)
        assertEquals(cube.vertices.size, parsed.vertices.size)
        assertEquals(cube.triangles.size, parsed.triangles.size)
        assertEquals(cube.vertices[3].x, parsed.vertices[3].x, 1e-9)
        // Negative indices and vt/vn suffixes are handled.
        val manual =
            MeshFactory.parseObj(
                """
                v 0 0 0
                v 1 0 0
                v 0 1 0
                f -3/1/1 -2/2/1 -1/3/1
                """.trimIndent(),
            )
        assertEquals(1, manual.triangles.size)
    }

    @Test
    fun rendererCullsAndSortsFaces() {
        val renderer = SoftwareRenderer(box)
        val camera = Camera3D(eye = Vec3(0.0, 0.0, 5.0))
        val faces =
            renderer.projectFaces(
                listOf(SceneObject(MeshFactory.cube(2.0))),
                camera,
            )
        // Only the front face (2 triangles) faces the camera head-on.
        assertEquals(2, faces.size)
        val angled =
            renderer.projectFaces(
                listOf(
                    SceneObject(
                        MeshFactory.cube(2.0),
                        rotation = Vec3(0.5, 0.7, 0.0),
                    ),
                ),
                camera,
            )
        assertEquals(6, angled.size) // 3 visible faces
        assertTrue(
            angled.zipWithNext().all { (a, b) -> a.depth >= b.depth },
            "painter far-to-near",
        )
        val wire =
            renderer.projectFaces(
                listOf(SceneObject(MeshFactory.cube(2.0), wireframe = true)),
                camera,
                cullBackFaces = false,
            )
        assertEquals(12, wire.size)
    }

    @Test
    fun nearPlaneClipping() {
        val renderer = SoftwareRenderer(box)
        val clipped =
            renderer.clipNearPlane(
                listOf(
                    Vec3(-1.0, -1.0, -2.0),
                    Vec3(1.0, -1.0, -2.0),
                    Vec3(0.0, 1.0, 0.5),
                ),
                near = 0.1,
            )
        assertTrue(clipped.size >= 3)
        assertTrue(clipped.all { it.z <= -0.1 + 1e-9 })
        val behind =
            renderer.clipNearPlane(
                listOf(Vec3(0.0, 0.0, 1.0), Vec3(1.0, 0.0, 1.0), Vec3(0.0, 1.0, 1.0)),
                near = 0.1,
            )
        assertTrue(behind.isEmpty())
    }

    @Test
    fun shadingRespondsToLightDirection() {
        val renderer = SoftwareRenderer(box)
        val light = Light3D(direction = Vec3(0.0, -1.0, 0.0), ambient = 0.2)
        val top =
            renderer.shade(
                Rgba.WHITE,
                Vec3.UP,
                light,
                Vec3(0.0, 5.0, 5.0),
                Vec3.ZERO,
            )
        val bottom =
            renderer.shade(
                Rgba.WHITE,
                Vec3(0.0, -1.0, 0.0),
                light,
                Vec3(0.0, 5.0, 5.0),
                Vec3.ZERO,
            )
        assertTrue(top.r > bottom.r)
        assertTrue(bottom.r >= 0.19)
    }

    @Test
    fun cameraOrbitKeepsRadius() {
        for (i in 0..20) {
            val camera = Camera3D.orbit(i * 0.37, radius = 5.2)
            assertEquals(5.2, camera.eye.distanceTo(camera.target), 0.01)
        }
        val dolly = Camera3D.dolly(1.5)
        assertTrue(dolly.eye.length() > 2.0)
    }

    @Test
    fun turntableTerrainExplodedFrames() {
        val frame = turntableFrame(MeshFactory.torus(1.0, 0.4, 20, 12), box, 1.3)
        assertTrue(frame.commands.size > 50)
        assertEquals(
            frame.contentHash(),
            turntableFrame(MeshFactory.torus(1.0, 0.4, 20, 12), box, 1.3).contentHash(),
        )
        assertTrue(terrainFrame(box, 2.0).commands.isNotEmpty())
        val terrain = terrainMesh(segments = 10)
        assertEquals(10 * 10 * 2, terrain.triangles.size)
        val exploded =
            explodedFrame(
                listOf(
                    MeshFactory.cube(0.8).translated(Vec3(-0.6, 0.0, 0.0)) to Rgba.WHITE,
                    MeshFactory.cube(0.8).translated(Vec3(0.6, 0.0, 0.0)) to Rgba.BLACK,
                ),
                box,
                t = 1.0,
                explodePhase = 0.8,
            )
        assertTrue(exploded.commands.isNotEmpty())
        val morphed =
            morphMeshes(
                MeshFactory.sphere(1.0, 8, 6),
                MeshFactory.sphere(1.6, 8, 6),
                progress = 0.5,
            )
        assertTrue(morphed.vertices.maxOf { it.length() } in 1.1..1.5)
        val displaced = displacedMesh(MeshFactory.sphere(1.0, 10, 8), t = 1.0)
        assertTrue(displaced.vertices.any { abs(it.length() - 1.0) > 0.01 })
    }

    private fun testTone(
        seconds: Double = 0.8,
        sampleRate: Int = 22050,
    ): DoubleArray =
        DoubleArray((seconds * sampleRate).toInt()) { i ->
            val t = i.toDouble() / sampleRate
            (sin(TAU * 440.0 * t) * 0.55 + sin(TAU * 880.0 * t) * 0.25) *
                envelope(t / seconds, 0.04, 0.12)
        }

    @Test
    fun mdctPerfectReconstructionLossless() {
        val samples = testTone(0.5)
        val config =
            CodecConfig(
                sampleRate = 22050,
                frameSize = 256,
                keepPerFrame = 256,
                quantStep = 0.00005,
                noiseFill = false,
            )
        val encoded = TextCodecEncoder(config).encode(samples)
        val decoded = TextCodecDecoder().decode(encoded)
        assertEquals(samples.size, decoded.size)
        val snr = signalToNoiseDb(samples, decoded)
        assertTrue(snr > 45.0, "lossless-ish SNR $snr dB")
    }

    @Test
    fun sparseCodecKeepsToneRecognizable() {
        val samples = testTone(0.8)
        val config = CodecConfig(sampleRate = 22050, frameSize = 512, keepPerFrame = 24)
        val encoded = TextCodecEncoder(config).encode(samples)
        val decoded = TextCodecDecoder().decode(encoded)
        val snr = signalToNoiseDb(samples, decoded)
        assertTrue(snr > 6.0, "sparse SNR $snr dB")
        assertEquals(
            440.0,
            Fft.dominantFrequency(decoded.copyOfRange(4000, 12000), 22050),
            14.0,
        )
        // Sparsity: far fewer coefficients than PCM samples.
        assertTrue(encoded.coeffCount < samples.size / 4)
    }

    @Test
    fun textFormatRoundTripVerboseAndCompact() {
        val samples = testTone(0.4)
        val encoded =
            TextCodecEncoder(
                CodecConfig(sampleRate = 22050, frameSize = 256, keepPerFrame = 18),
            ).encode(samples, seed = 42L)
        for (compact in listOf(false, true)) {
            val text = TextCodecFormat.serialize(encoded, compact = compact)
            assertTrue(text.contains("<sound"))
            val parsed = TextCodecFormat.parse(text)
            assertEquals(encoded.config.frameSize, parsed.config.frameSize)
            assertEquals(encoded.totalSamplesPerChannel, parsed.totalSamplesPerChannel)
            assertEquals(encoded.seed, parsed.seed)
            assertEquals(encoded.coeffCount, parsed.coeffCount)
            val decoded = TextCodecDecoder().decode(parsed)
            assertTrue(signalToNoiseDb(samples, decoded) > 5.0)
            val kbps = TextCodecFormat.bitrateKbps(text, encoded.durationSeconds)
            assertTrue(kbps in 1.0..800.0, "bitrate $kbps")
        }
    }

    @Test
    fun bandEdgesAreMonotonic() {
        val edges = bandEdges(512, 10)
        assertEquals(0, edges.first())
        assertEquals(512, edges.last())
        assertTrue(edges.toList().zipWithNext().all { (a, b) -> b > a })
        assertEquals(0, bandOfBin(0, edges))
        assertEquals(9, bandOfBin(511, edges))
        assertEquals(
            440.0,
            Mdct.binFrequency(20, 512, 22050),
            30.0,
        )
    }

    @Test
    fun streamingEncoderMatchesBatchShape() {
        val samples = testTone(0.6)
        val config = CodecConfig(sampleRate = 22050, frameSize = 256, keepPerFrame = 16)
        val streaming = StreamingTextEncoder(config)
        val frames = ArrayList<CodecFrame>()
        var offset = 0
        while (offset < samples.size) {
            val take = minOf(3000, samples.size - offset)
            frames.addAll(streaming.push(samples.copyOfRange(offset, offset + take)))
            offset += take
        }
        val (tail, total) = streaming.finish()
        frames.addAll(tail)
        assertEquals(samples.size, total)
        assertTrue(frames.isNotEmpty())
        assertTrue(frames.zipWithNext().all { (a, b) -> b.index == a.index + 1 })
        val decoded =
            TextCodecDecoder().decode(
                EncodedSound(config, total, frames),
            )
        assertTrue(signalToNoiseDb(samples, decoded) > 5.0)
    }

    @Test
    fun fftFindsDominantFrequency() {
        val samples =
            DoubleArray(8192) { i ->
                sin(TAU * 660.0 * i / 22050.0) * 0.8 +
                    sin(TAU * 220.0 * i / 22050.0) * 0.3
            }
        assertEquals(660.0, Fft.dominantFrequency(samples, 22050), 8.0)
        val magnitudes = Fft.magnitudes(samples)
        assertTrue(magnitudes.max() > 0.25)
        // FFT/IFFT round trip.
        val spectrum = Fft.forward(samples.copyOfRange(0, 1024))
        val back = Fft.inverse(spectrum)
        for (i in 0 until 1024) {
            assertEquals(samples[i], back[i], 1e-9)
        }
    }

    @Test
    fun codecSweepReportsTradeoff() {
        val samples = testTone(0.5)
        val encoder =
            TextCodecEncoder(
                CodecConfig(sampleRate = 22050, frameSize = 256),
            )
        val sweep = encoder.sweep(samples, listOf(6, 24, 96))
        assertEquals(3, sweep.size)
        // More coefficients -> better SNR.
        assertTrue(sweep[2].third > sweep[0].third)
        assertTrue(sweep.all { it.second > 0.0 })
    }

    @Test
    fun waveformAndSpectrumFrames() {
        val samples = testTone(0.5)
        assertTrue(
            waveformFrame(samples, box.inset(16.0, 170.0), 0.5, playhead = 0.4)
                .commands
                .isNotEmpty(),
        )
        assertTrue(
            spectrumFrame(samples, box.inset(16.0, 170.0), 0.5)
                .commands
                .isNotEmpty(),
        )
    }
}
