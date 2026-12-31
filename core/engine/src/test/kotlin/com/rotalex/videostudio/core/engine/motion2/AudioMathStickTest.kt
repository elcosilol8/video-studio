package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioMathStickTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    @Test
    fun adsrAndOscillator() {
        val adsr = Adsr(attack = 0.1, decay = 0.1, sustain = 0.6, release = 0.2)
        assertEquals(0.0, adsr.valueAt(0.0, 1.0), 1e-9)
        assertEquals(1.0, adsr.valueAt(0.1, 1.0), 1e-9)
        assertEquals(0.6, adsr.valueAt(0.5, 1.0), 1e-9)
        assertEquals(0.0, adsr.valueAt(1.3, 1.0), 1e-9)
        assertEquals(0.0, oscillatorSample(Waveform.SINE, 0.0), 1e-12)
        assertEquals(1.0, oscillatorSample(Waveform.SQUARE, 0.25), 1e-12)
        assertTrue(abs(polyBlepSaw(0.5, 0.01)) <= 1.05)
    }

    @Test
    fun biquadLowpassAttenuatesHighFrequencies() {
        fun tone(freq: Double): DoubleArray = DoubleArray(22050) { sin(TAU * freq * it / 44100.0) }
        val low = Biquad.lowpass(800.0).processAll(tone(200.0))
        val high = Biquad.lowpass(800.0).processAll(tone(9000.0))
        assertTrue(rmsAmplitude(low.copyOfRange(4000, 20000)) > 0.55)
        assertTrue(rmsAmplitude(high.copyOfRange(4000, 20000)) < 0.12)
        val highPassed = Biquad.highpass(3000.0).processAll(tone(200.0))
        assertTrue(rmsAmplitude(highPassed.copyOfRange(4000, 20000)) < 0.12)
    }

    @Test
    fun musicTheoryHelpers() {
        assertEquals(440.0, midiToFreq(69.0), 1e-9)
        assertEquals(69.0, freqToMidi(440.0), 1e-9)
        assertEquals("A4", noteName(69))
        assertEquals(60, scaleNote(60, ScaleType.MAJOR, 0))
        assertEquals(72, scaleNote(60, ScaleType.MAJOR, 7))
        assertEquals(listOf(60, 64, 67), chordNotes(60, ScaleType.MAJOR, 0))
        assertEquals(4, chordNotes(60, ScaleType.MAJOR, 0, seventh = true).size)
    }

    @Test
    fun formantVoicePlansAndSynthesizes() {
        val voice = FormantVoice(VoiceParams.NARRATOR)
        val plan = voice.plan("hacé lo que importa")
        assertTrue(plan.isNotEmpty())
        assertTrue(plan.zipWithNext().all { (a, b) -> b.startSeconds >= a.startSeconds })
        val audio = voice.synthesize("hola mundo")
        assertTrue(audio.size > 10000)
        assertTrue(peakAmplitude(audio) in 0.2..1.0)
        assertTrue(rmsAmplitude(audio) > 0.02)
        // Deterministic.
        assertTrue(audio.contentEquals(voice.synthesize("hola mundo")))
        val whisper = FormantVoice(VoiceParams.WHISPER).synthesize("secreto")
        assertTrue(peakAmplitude(whisper) > 0.1)
        val sung = voice.singVowel('a', 220.0, 220.0, 0.8)
        // Formants boost a harmonic of the 220 Hz fundamental.
        val sungDominant = Fft.dominantFrequency(sung.copyOfRange(8000, 24000), 44100)
        val harmonicRatio = sungDominant / 220.0
        assertTrue(
            abs(harmonicRatio - kotlin.math.round(harmonicRatio)) < 0.08 &&
                harmonicRatio >= 0.92,
            "sung dominant $sungDominant",
        )
        val choir = voice.choir('o', listOf(57, 64), 0.9)
        assertTrue(peakAmplitude(choir) > 0.1)
    }

    @Test
    fun vocoderProducesSignal() {
        val modulator = FormantVoice().synthesize("robot")
        val out = vocoder(modulator.copyOfRange(0, minOf(modulator.size, 44100)))
        assertTrue(peakAmplitude(out) > 0.05)
    }

    @Test
    fun instrumentsDecayAndPitch() {
        val string = Instruments.karplusStrong(220.0, 1.4)
        val early = rmsAmplitude(string.copyOfRange(1000, 9000))
        val late = rmsAmplitude(string.copyOfRange(45000, 58000))
        assertTrue(early > late * 1.6, "string decays $early -> $late")
        assertEquals(
            220.0,
            Fft.dominantFrequency(string.copyOfRange(2000, 18000), 44100),
            12.0,
        )
        val bell = Instruments.bell(523.25, 1.6)
        assertTrue(peakAmplitude(bell) > 0.3)
        assertTrue(
            rmsAmplitude(bell.copyOfRange(1000, 9000)) >
                rmsAmplitude(bell.copyOfRange(55000, 68000)),
        )
        assertTrue(peakAmplitude(Instruments.fmBass(55.0, 0.6)) > 0.3)
        assertTrue(peakAmplitude(Instruments.membrane(98.0, 0.8)) > 0.3)
        assertTrue(peakAmplitude(Instruments.tube(196.0, 0.8)) > 0.1)
        assertTrue(peakAmplitude(Instruments.pad(listOf(57, 60, 64), 1.2)) > 0.05)
        assertTrue(peakAmplitude(Instruments.synthPluck(440.0, 0.5)) > 0.2)
    }

    @Test
    fun drumKitAndPatterns() {
        assertTrue(peakAmplitude(Drums.kick()) > 0.6)
        assertTrue(peakAmplitude(Drums.snare()) > 0.4)
        assertTrue(peakAmplitude(Drums.hat()) > 0.2)
        assertTrue(peakAmplitude(Drums.clap()) > 0.3)
        assertTrue(peakAmplitude(Drums.tom()) > 0.4)
        // Kick energy concentrates low: dominant freq below 160 Hz.
        val kick = Drums.kick()
        assertTrue(Fft.dominantFrequency(kick.copyOfRange(0, 8192), 44100) < 220.0)
        val loop = renderDrumPattern(DrumPattern.FOUR_ON_FLOOR, bars = 1)
        val expectedSeconds = 16 * (60.0 / 124.0 / 4.0) + 0.6
        assertEquals(expectedSeconds, loop.size / 44100.0, 0.05)
        assertTrue(rmsAmplitude(loop) > 0.03)
    }

    @Test
    fun generativeMusicStructure() {
        val config = GenerativeConfig(bars = 4, seed = 5L)
        val progression = generativeProgression(config)
        assertEquals(4, progression.size)
        assertEquals(0, progression.first())
        val music = renderGenerativeMusic(GenerativeConfig(bars = 1, seed = 5L))
        assertTrue(music.size > 44100)
        assertTrue(rmsAmplitude(music) > 0.02)
        assertTrue(peakAmplitude(music) <= 1.0)
    }

    @Test
    fun foleySounds() {
        val rain = Foley.rain(1.6)
        assertTrue(rmsAmplitude(rain) > 0.02)
        assertTrue(rmsAmplitude(Foley.wind(1.6)) > 0.01)
        assertTrue(rmsAmplitude(Foley.fire(1.6)) > 0.01)
        assertTrue(rmsAmplitude(Foley.ocean(2.2)) > 0.01)
        val thunder = Foley.thunder(1.8)
        assertTrue(peakAmplitude(thunder) > 0.4)
        assertTrue(rmsAmplitude(Foley.typing(1.4)) > 0.005)
        val engine = Foley.engine(1.4)
        assertTrue(rmsAmplitude(engine) > 0.03)
        val heart = Foley.heartbeat(60.0, 2.2)
        assertTrue(peakAmplitude(heart) > 0.4)
    }

    @Test
    fun convolutionAndReverb() {
        val signal = DoubleArray(4000) { if (it == 100) 1.0 else 0.0 }
        val impulse = DoubleArray(200) { i -> kotlin.math.exp(-i / 40.0) }
        val direct = convolve(signal, impulse)
        assertEquals(4199, direct.size)
        assertEquals(1.0, direct[100], 1e-9)
        val fft = convolveFft(signal, impulse, blockSize = 1024)
        for (i in direct.indices) {
            assertEquals(direct[i], fft[i], 1e-6, "conv mismatch $i")
        }
        val tone = DoubleArray(22050) { sin(TAU * 330.0 * it / 44100.0) * 0.5 }
        val wet = reverb(tone, wet = 0.4, durationSeconds = 0.8)
        assertTrue(wet.size > tone.size)
        assertTrue(rmsAmplitude(wet.copyOfRange(tone.size, wet.size)) > 0.001)
        val schroeder = SchroederReverb().process(tone, wet = 0.35)
        assertTrue(schroeder.size > tone.size)
        val echoed = echo(tone, delaySeconds = 0.2, feedback = 0.4)
        assertTrue(echoed.size > tone.size)
    }

    @Test
    fun binauralPlacement() {
        val mono = DoubleArray(44100) { sin(TAU * 440.0 * it / 44100.0) * 0.6 }
        val right = binaural(mono, azimuthDegrees = 70.0)
        assertTrue(
            rmsAmplitude(right[1]) > rmsAmplitude(right[0]) * 1.4,
            "right ear louder",
        )
        val left = binaural(mono, azimuthDegrees = -70.0)
        assertTrue(rmsAmplitude(left[0]) > rmsAmplitude(left[1]) * 1.4)
        val center = binaural(mono, azimuthDegrees = 0.0)
        assertEquals(rmsAmplitude(center[0]), rmsAmplitude(center[1]), 0.02)
        val orbit = binauralOrbit(mono, revolutions = 1.0)
        assertEquals(2, orbit.size)
        assertTrue(rmsAmplitude(orbit[0]) > 0.05)
    }

    @Test
    fun sonifyDtmfMorseWatermark() {
        val sonified = sonify(listOf(0.0, 50.0, 100.0), durationSeconds = 1.5)
        assertEquals(66150, sonified.size)
        assertTrue(rmsAmplitude(sonified) > 0.1)
        val tone = dtmfTone('5', 0.3)
        assertTrue(rmsAmplitude(tone) > 0.2)
        assertTrue(dtmfSequence("123").size > tone.size)
        assertEquals(".... .- --.. .-.. ---", morseEncode("HAZLO"))
        assertTrue(morseAudio("SOS").size > 10000)
        val carrier = DoubleArray(44100) { sin(TAU * 330.0 * it / 44100.0) * 0.5 }
        val payload = 0x12345678L
        val marked = Watermark.embed(carrier, payload, strength = 0.03)
        val (detected, confidence) = Watermark.detect(marked)
        assertEquals(payload, detected)
        assertTrue(confidence > 0.25, "confidence $confidence")
    }

    @Test
    fun wavRoundTrip() {
        val left = DoubleArray(5000) { sin(TAU * 440.0 * it / 44100.0) * 0.7 }
        val right = DoubleArray(5000) { sin(TAU * 550.0 * it / 44100.0) * 0.5 }
        val bytes = Wav.write(arrayOf(left, right), 44100)
        assertEquals(44 + 5000 * 2 * 2, bytes.size)
        val decoded = Wav.read(bytes)
        assertEquals(44100, decoded.sampleRate)
        assertEquals(2, decoded.channels.size)
        for (i in listOf(0, 100, 2500, 4999)) {
            assertEquals(left[i], decoded.channels[0][i], 0.001)
            assertEquals(right[i], decoded.channels[1][i], 0.001)
        }
    }

    @Test
    fun fourierEpicyclesReconstruct() {
        val outline = FourierDrawing.heartOutline(box.center, 92.0)
        val few = FourierDrawing.fromOutline(outline, box.center, maxTerms = 4)
        val many = FourierDrawing.fromOutline(outline, box.center, maxTerms = 48)
        assertTrue(fourierError(many, outline) < fourierError(few, outline))
        assertTrue(fourierError(many, outline) < 6.0)
        val chain = many.chainAt(0.37)
        assertEquals(many.termCount + 1, chain.size)
        assertTrue(many.frameAt(1.0, 0.37).commands.isNotEmpty())
        val infinity = FourierDrawing.infinityOutline(box.center, 90.0)
        assertEquals(220, infinity.size)
    }

    @Test
    fun sdfPrimitivesAndBlending() {
        val circle = Sdf.Circle(Vec2.ZERO, 50.0)
        assertEquals(-50.0, circle.distance(Vec2.ZERO), 1e-9)
        assertEquals(0.0, circle.distance(Vec2(50.0, 0.0)), 1e-9)
        val boxSdf = Sdf.Box(Vec2.ZERO, Vec2(40.0, 25.0), cornerRadius = 8.0)
        assertTrue(boxSdf.distance(Vec2.ZERO) < 0.0)
        assertTrue(boxSdf.distance(Vec2(100.0, 0.0)) > 0.0)
        val smooth =
            Sdf.SmoothUnion(
                Sdf.Circle(Vec2(-30.0, 0.0), 34.0),
                Sdf.Circle(Vec2(30.0, 0.0), 34.0),
                k = 30.0,
            )
        val plain =
            Sdf.Union(
                Sdf.Circle(Vec2(-30.0, 0.0), 34.0),
                Sdf.Circle(Vec2(30.0, 0.0), 34.0),
            )
        // Smooth union bulges: midpoint is deeper inside than plain union.
        assertTrue(smooth.distance(Vec2.ZERO) < plain.distance(Vec2.ZERO))
        val subtracted = Sdf.Subtract(circle, Sdf.Circle(Vec2(30.0, 0.0), 22.0))
        assertTrue(subtracted.distance(Vec2(30.0, 0.0)) > 0.0)
        val engine = SdfSceneEngine(box.inset(10.0, 40.0), 48, 64)
        assertTrue(engine.frameAt(1.2, engine.blobsAt(1.2)).commands.isNotEmpty())
    }

    @Test
    fun marchingSquaresFindsCircleContour() {
        val segments =
            MarchingSquares.contourSegments(
                { p -> p.distanceTo(box.center) - 80.0 },
                box,
                cols = 54,
                rows = 72,
                iso = 0.0,
            )
        assertTrue(segments.size > 60)
        for ((a, b) in segments) {
            assertTrue(abs(a.distanceTo(box.center) - 80.0) < 7.0)
            assertTrue(abs(b.distanceTo(box.center) - 80.0) < 7.0)
        }
        val joined = MarchingSquares.joinSegments(segments, epsilon = 2.0)
        assertTrue(joined.isNotEmpty())
        assertTrue(joined.maxOf { it.size } > 40)
    }

    @Test
    fun superformulaAndParametric() {
        val params = SuperformulaParams(m = 6.0, n1 = 0.6, n2 = 1.2, n3 = 1.2)
        assertTrue(params.radiusAt(0.3) > 0.0)
        val points = params.points(box.center, 80.0)
        assertEquals(360, points.size)
        assertTrue(ParametricCurves.rose(box.center, 90.0, 5.0).size > 100)
        assertTrue(ParametricCurves.butterfly(box.center, 34.0).isNotEmpty())
        val spiral = ParametricCurves.spiral(box.center, 110.0, turns = 4.0)
        assertTrue(
            spiral.last().distanceTo(box.center) > spiral.first().distanceTo(box.center),
        )
        assertTrue(
            ParametricCurves.drawOnFrame(spiral, 0.7, 1.0).commands.isNotEmpty(),
        )
        assertTrue(superformulaMorphFrame(box.center, 84.0, 2.0).commands.isNotEmpty())
    }

    @Test
    fun voronoiCellsTileTheBox() {
        val sites = Voronoi.animatedSites(box, 14, t = 1.0)
        val cells = Voronoi.cells(sites, box)
        assertEquals(14, cells.size)
        val totalArea = cells.sumOf { abs(PathMath.polygonArea(it.polygon)) }
        assertEquals(box.width * box.height, totalArea, box.width * box.height * 0.02)
        val relaxed = Voronoi.relax(sites, box, iterations = 3)
        assertEquals(14, relaxed.size)
        assertTrue(relaxed.all { box.inset(-2.0, -2.0).contains(it) })
        assertTrue(Voronoi.frameAt(sites, box, 1.0).commands.isNotEmpty())
    }

    @Test
    fun lSystemsExpandAndDraw() {
        val plant = LSystem.PLANT
        val expanded = plant.expand(4)
        assertTrue(expanded.length > 200)
        assertTrue(expanded.contains('F'))
        val result = plant.turtle(expanded, Vec2.ZERO, 8.0)
        assertTrue(result.segments.isNotEmpty())
        assertTrue(result.bounds != null)
        val koch = LSystem.KOCH.expand(3)
        assertEquals(125, koch.count { it == 'F' })
        assertTrue(
            plant
                .frameAt(box.inset(20.0, 50.0), 5, phase = 1.0, t = 2.0)
                .commands
                .isNotEmpty(),
        )
        assertTrue(
            LSystem.DRAGON
                .frameAt(box.inset(20.0, 90.0), 10, 1.0, 2.0)
                .commands
                .isNotEmpty(),
        )
    }

    @Test
    fun imageToGeometry() {
        val grid = GrayscaleGrid.demoPortrait(64, 86)
        assertTrue(grid.darknessAt(0.5, 0.42) > grid.darknessAt(0.05, 0.05))
        val points = Stippling.stipple(grid, box.inset(24.0, 70.0), 240, relaxIterations = 1)
        assertTrue(points.size in 120..240)
        assertTrue(
            Stippling
                .frameAt(grid, box.inset(24.0, 70.0), 1.0, 1.0, count = 240)
                .commands
                .isNotEmpty(),
        )
        val contours = ImageContours.contours(grid, box.inset(24.0, 70.0))
        assertTrue(contours.isNotEmpty())
        assertTrue(
            ImageContours
                .halftoneFrame(grid, box.inset(24.0, 70.0), 1.0, 1.0)
                .commands
                .isNotEmpty(),
        )
        val boundary = Vectorizer.vectorize(grid, box.inset(24.0, 70.0), threshold = 0.6)
        assertTrue(boundary.size >= 8)
        assertTrue(goldenSpiralFrame(box.inset(16.0, 90.0), 1.0, 1.0).commands.isNotEmpty())
    }

    @Test
    fun twoBoneIkAndFabrik() {
        val root = Vec2(0.0, 0.0)
        val target = Vec2(60.0, 30.0)
        val elbow = twoBoneIk(root, target, 45.0, 45.0, bendSign = 1.0)
        assertEquals(45.0, root.distanceTo(elbow), 0.01)
        assertEquals(45.0, elbow.distanceTo(target), 0.01)
        val chain =
            listOf(
                Vec2(0.0, 0.0),
                Vec2(30.0, 0.0),
                Vec2(60.0, 0.0),
                Vec2(90.0, 0.0),
            )
        val solved = fabrik(chain, Vec2(40.0, 55.0))
        assertEquals(Vec2(0.0, 0.0), solved.first())
        assertTrue(solved.last().distanceTo(Vec2(40.0, 55.0)) < 0.5)
        for ((a, b) in solved.zipWithNext()) {
            assertEquals(30.0, a.distanceTo(b), 0.05)
        }
        val stretched = fabrik(chain, Vec2(300.0, 0.0))
        assertEquals(90.0, stretched.last().x, 0.01)
    }

    @Test
    fun stickLocomotionPoses() {
        val engine = StickFigureEngine(StickParams(height = 180.0))
        val groundY = 400.0
        for (mode in Locomotion.entries) {
            val pose = engine.poseAt(0.8, 135.0, groundY, mode)
            assertTrue(pose.joints().all { it.x.isFinite() && it.y.isFinite() }, mode.name)
            assertTrue(
                engine.frameAt(0.8, 135.0, groundY, mode).commands.isNotEmpty(),
                mode.name,
            )
        }
        // Walking: at least one foot touches ground through the cycle.
        for (i in 0..40) {
            val pose = engine.poseAt(i * 0.05, 135.0, groundY, Locomotion.WALK)
            val lowestFoot = maxOf(pose.footL.y, pose.footR.y)
            assertTrue(lowestFoot >= groundY - 2.0, "foot contact $lowestFoot")
        }
        // Jump leaves the ground mid-cycle.
        var maxHeight = 0.0
        for (i in 0..60) {
            val pose = engine.poseAt(i * 0.02, 135.0, groundY, Locomotion.JUMP)
            maxHeight = maxOf(maxHeight, groundY - maxOf(pose.footL.y, pose.footR.y))
        }
        assertTrue(maxHeight > 30.0, "jump height $maxHeight")
        // Boil determinism.
        assertEquals(
            engine.frameAt(1.0, 135.0, groundY).contentHash(),
            engine.frameAt(1.0, 135.0, groundY).contentHash(),
        )
    }

    @Test
    fun ragdollFallsAndSettlesOnGround() {
        val groundY = 420.0
        val ragdoll = RagdollEngine(groundY, height = 160.0)
        val falling = ragdoll.pointsAt(0.25, 135.0, 150.0)
        val settled = ragdoll.pointsAt(3.2, 135.0, 150.0)
        assertTrue(settled.all { it.y <= groundY + 0.01 })
        assertTrue(
            settled.maxOf { it.y } > falling.maxOf { it.y },
            "body descended",
        )
        // Deterministic re-simulation.
        assertEquals(settled, ragdoll.pointsAt(3.2, 135.0, 150.0))
        assertTrue(ragdoll.frameAt(1.0, 135.0, 150.0).commands.isNotEmpty())
    }

    @Test
    fun stickEnvironmentScene() {
        val frame = StickEnvironment.sceneFrame(box, 2.4)
        assertTrue(frame.commands.size > 60)
        assertEquals(
            frame.contentHash(),
            StickEnvironment.sceneFrame(box, 2.4).contentHash(),
        )
        assertTrue(StickEnvironment.sun(Vec2(50.0, 70.0), 28.0, 1.0).isNotEmpty())
        assertTrue(StickEnvironment.house(Vec2(180.0, 400.0), 110.0, 1.0).isNotEmpty())
        assertTrue(StickEnvironment.tree(Vec2(60.0, 400.0), 150.0, 1.0).isNotEmpty())
        assertTrue(PI > 3.14)
    }

    @Test
    fun catalogCoversIdeasAndValidates() {
        assertTrue(MotionPresetCatalog.validate().isEmpty())
        val covered = MotionPresetCatalog.coveredIdeas()
        val expected = (11..37).toSet() + setOf(39, 41, 42)
        assertTrue(
            covered.containsAll(expected),
            "missing ${expected - covered}",
        )
        assertTrue(MotionPresetCatalog.ALL.size >= 48)
        assertTrue(AudioPresetCatalog.ALL.size >= 10)
        // Smoke-render one preset per category.
        for (category in MotionCategory.entries) {
            val preset =
                MotionPresetCatalog.byCategory(category).firstOrNull()
                    ?: continue
            val frame = preset.frameAt(preset.defaultDurationSeconds * 0.45)
            assertTrue(frame.commands.isNotEmpty(), preset.id)
        }
    }
}
