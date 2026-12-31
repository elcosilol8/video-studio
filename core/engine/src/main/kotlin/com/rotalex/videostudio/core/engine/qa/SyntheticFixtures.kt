package com.rotalex.videostudio.core.engine.qa

import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic synthetic fixtures (number 97): test patterns, moving
 * scenes and audio signals with known ground truth, so QA checks can be
 * validated against scenes whose correct answer is known by construction
 * instead of by eyeballing a render.
 */
public object SyntheticFrames {
    /** SMPTE-style colour bars (75% intensity). */
    public fun colorBars(
        width: Int,
        height: Int,
    ): ArgbFrame {
        val bars =
            listOf(
                Triple(192, 192, 192),
                Triple(192, 192, 0),
                Triple(0, 192, 192),
                Triple(0, 192, 0),
                Triple(192, 0, 192),
                Triple(192, 0, 0),
                Triple(0, 0, 192),
            )
        return ArgbFrame.of(width, height) { x, _ ->
            val bar = bars[minOf(bars.size - 1, x * bars.size / width)]
            ArgbFrame.packArgb(255, bar.first, bar.second, bar.third)
        }
    }

    /** Horizontal luma ramp 0..255: banding/quantisation detector. */
    public fun lumaRamp(
        width: Int,
        height: Int,
    ): ArgbFrame =
        ArgbFrame.of(width, height) { x, _ ->
            val v = if (width <= 1) 0 else x * 255 / (width - 1)
            ArgbFrame.packArgb(255, v, v, v)
        }

    /** Checkerboard with [cell] pixel squares: sharpness/scaling probe. */
    public fun checkerboard(
        width: Int,
        height: Int,
        cell: Int = 8,
    ): ArgbFrame {
        require(cell > 0) { "cell must be positive" }
        return ArgbFrame.of(width, height) { x, y ->
            if ((x / cell + y / cell) % 2 == 0) {
                ArgbFrame.packArgb(255, 255, 255, 255)
            } else {
                ArgbFrame.packArgb(255, 0, 0, 0)
            }
        }
    }

    /** Concentric circles: aliasing probe. */
    public fun concentricCircles(
        width: Int,
        height: Int,
        periodPx: Double = 16.0,
    ): ArgbFrame {
        val cx = width / 2.0
        val cy = height / 2.0
        return ArgbFrame.of(width, height) { x, y ->
            val distance = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
            val phase = (distance / periodPx) % 1.0
            val v = if (phase < 0.5) 255 else 0
            ArgbFrame.packArgb(255, v, v, v)
        }
    }

    /**
     * Moving box over a gradient background: frame [index] of [total].
     * Ground truth for motion, frozen-frame and loop-seam checks; with
     * [loop] the box returns to its start on the last frame.
     */
    public fun movingBoxFrame(
        width: Int,
        height: Int,
        index: Int,
        total: Int,
        loop: Boolean = false,
        boxSize: Int = 24,
    ): ArgbFrame {
        require(total > 1 && index in 0 until total) { "bad frame index" }
        val progress =
            if (loop) {
                // Triangle wave: out and back, seam-free.
                val phase = index.toDouble() / (total - 1)
                if (phase < 0.5) phase * 2 else 2 - phase * 2
            } else {
                index.toDouble() / (total - 1)
            }
        val boxX = ((width - boxSize) * progress).toInt()
        val boxY = height / 2 - boxSize / 2
        return ArgbFrame.of(width, height) { x, y ->
            if (x in boxX until boxX + boxSize && y in boxY until boxY + boxSize) {
                ArgbFrame.packArgb(255, 0xFF, 0xC3, 0x00)
            } else {
                val v = 16 + x * 48 / maxOf(1, width)
                ArgbFrame.packArgb(255, v, v, v + 16)
            }
        }
    }

    public fun movingBoxSequence(
        width: Int,
        height: Int,
        frames: Int,
        loop: Boolean = false,
    ): List<ArgbFrame> = (0 until frames).map { movingBoxFrame(width, height, it, frames, loop) }

    /** Text-like blocks: rows of word-shaped rectangles (caption stand-in). */
    public fun textBlocks(
        width: Int,
        height: Int,
        seed: Long = 1L,
        lines: Int = 3,
        foreground: Int = ArgbFrame.packArgb(255, 255, 255, 255),
        background: Int = ArgbFrame.packArgb(255, 0x0A, 0x11, 0x28),
    ): ArgbFrame {
        val rng = Xoshiro256StarStar(seed)
        val rects = mutableListOf<PixelRect>()
        val lineHeight = maxOf(8, height / (lines * 3))
        for (line in 0 until lines) {
            var x = width / 10
            val y = height / 4 + line * lineHeight * 2
            while (x < width * 8 / 10) {
                val wordWidth = 12 + rng.nextInt(48)
                rects += PixelRect(x, y, minOf(wordWidth, width - x), lineHeight)
                x += wordWidth + 8
            }
        }
        return ArgbFrame.of(width, height) { x, y ->
            if (rects.any { it.contains(x, y) }) foreground else background
        }
    }

    /** Seeded noise frame (deterministic): entropy/dither probe. */
    public fun noise(
        width: Int,
        height: Int,
        seed: Long = 1L,
        monochrome: Boolean = true,
    ): ArgbFrame {
        val rng = Xoshiro256StarStar(seed)
        return ArgbFrame.of(width, height) { _, _ ->
            if (monochrome) {
                val v = rng.nextInt(256)
                ArgbFrame.packArgb(255, v, v, v)
            } else {
                ArgbFrame.packArgb(255, rng.nextInt(256), rng.nextInt(256), rng.nextInt(256))
            }
        }
    }

    /** Vertical gradient between two colours (brand background stand-in). */
    public fun verticalGradient(
        width: Int,
        height: Int,
        topArgb: Int,
        bottomArgb: Int,
    ): ArgbFrame =
        ArgbFrame.of(width, height) { _, y ->
            val t = if (height <= 1) 0.0 else y.toDouble() / (height - 1)

            fun mix(shift: Int): Int {
                val a = (topArgb ushr shift) and 0xFF
                val b = (bottomArgb ushr shift) and 0xFF
                return (a + (b - a) * t).toInt().coerceIn(0, 255)
            }
            ArgbFrame.packArgb(255, mix(16), mix(8), mix(0))
        }
}

public object SyntheticAudio {
    /** Logarithmic sine sweep (chirp) for frequency-response checks. */
    public fun sweep(
        sampleRateHz: Int,
        durationMs: Long,
        fromHz: Double,
        toHz: Double,
        amplitude: Double = 0.5,
    ): PcmAudio {
        require(fromHz > 0 && toHz > fromHz) { "bad sweep range" }
        val frames = (durationMs * sampleRateHz / 1000).toInt()
        val out = FloatArray(frames)
        var phase = 0.0
        for (i in 0 until frames) {
            val t = i.toDouble() / frames
            val frequency = fromHz * Math.pow(toHz / fromHz, t)
            phase += 2.0 * Math.PI * frequency / sampleRateHz
            out[i] = (amplitude * sin(phase)).toFloat()
        }
        return PcmAudio(sampleRateHz, 1, out)
    }

    /** Click track at [bpm]: sync/beat-grid ground truth. */
    public fun clickTrack(
        sampleRateHz: Int,
        durationMs: Long,
        bpm: Double,
        amplitude: Double = 0.8,
    ): PcmAudio {
        require(bpm > 0) { "bpm must be positive" }
        val frames = (durationMs * sampleRateHz / 1000).toInt()
        val out = FloatArray(frames)
        val intervalFrames = (60.0 / bpm * sampleRateHz).toInt()
        val clickFrames = maxOf(1, sampleRateHz / 100) // 10 ms click
        var beat = 0
        while (beat * intervalFrames < frames) {
            val start = beat * intervalFrames
            for (i in 0 until clickFrames) {
                if (start + i >= frames) break
                val envelope = 1.0 - i.toDouble() / clickFrames
                out[start + i] = (amplitude * envelope * sin(2.0 * Math.PI * 2000.0 * i / sampleRateHz)).toFloat()
            }
            beat++
        }
        return PcmAudio(sampleRateHz, 1, out)
    }

    /** Pink-ish noise via filtered white noise (seeded): loudness fixture. */
    public fun pinkNoise(
        sampleRateHz: Int,
        durationMs: Long,
        seed: Long = 1L,
        amplitude: Double = 0.3,
    ): PcmAudio {
        val rng = Xoshiro256StarStar(seed)
        val frames = (durationMs * sampleRateHz / 1000).toInt()
        val out = FloatArray(frames)
        // Paul Kellet filter bank approximation.
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        for (i in 0 until frames) {
            val white = rng.nextDouble() * 2 - 1
            b0 = 0.99765 * b0 + white * 0.0990460
            b1 = 0.96300 * b1 + white * 0.2965164
            b2 = 0.57000 * b2 + white * 1.0526913
            val pink = b0 + b1 + b2 + white * 0.1848
            out[i] = (pink * amplitude * 0.25).toFloat().coerceIn(-1f, 1f)
        }
        return PcmAudio(sampleRateHz, 1, out)
    }

    /** Speech-like bursts: amplitude-modulated noise with pauses. */
    public fun speechLike(
        sampleRateHz: Int,
        durationMs: Long,
        seed: Long = 2L,
        amplitude: Double = 0.4,
    ): PcmAudio {
        val rng = Xoshiro256StarStar(seed)
        val frames = (durationMs * sampleRateHz / 1000).toInt()
        val out = FloatArray(frames)
        var i = 0
        while (i < frames) {
            val burstMs = 200 + rng.nextInt(600)
            val pauseMs = 100 + rng.nextInt(400)
            val burstFrames = minOf(frames - i, burstMs * sampleRateHz / 1000)
            val fundamental = 100.0 + rng.nextInt(80)
            for (j in 0 until burstFrames) {
                val t = j.toDouble() / sampleRateHz
                val envelope = sin(Math.PI * j / maxOf(1, burstFrames))
                val voice =
                    sin(2.0 * Math.PI * fundamental * t) * 0.6 +
                        sin(2.0 * Math.PI * fundamental * 2.7 * t) * 0.3 +
                        sin(2.0 * Math.PI * fundamental * 5.1 * t) * 0.1
                out[i + j] = (amplitude * envelope * voice).toFloat()
            }
            i += burstFrames + pauseMs * sampleRateHz / 1000
        }
        return PcmAudio(sampleRateHz, 1, out)
    }

    /** Concatenates clips of the same format. */
    public fun concat(clips: List<PcmAudio>): PcmAudio {
        require(clips.isNotEmpty()) { "no clips" }
        val first = clips.first()
        require(clips.all { it.sampleRateHz == first.sampleRateHz && it.channels == first.channels }) {
            "clip formats differ"
        }
        var total = 0
        for (clip in clips) total += clip.samplesCopy().size
        val out = FloatArray(total)
        var offset = 0
        for (clip in clips) {
            val samples = clip.samplesCopy()
            System.arraycopy(samples, 0, out, offset, samples.size)
            offset += samples.size
        }
        return PcmAudio(first.sampleRateHz, first.channels, out)
    }

    /** Applies a linear fade in/out (click-free fixture edges). */
    public fun withFades(
        audio: PcmAudio,
        fadeInMs: Long,
        fadeOutMs: Long,
    ): PcmAudio {
        val samples = audio.samplesCopy()
        val fadeInFrames = (fadeInMs * audio.sampleRateHz / 1000).toInt()
        val fadeOutFrames = (fadeOutMs * audio.sampleRateHz / 1000).toInt()
        for (frame in 0 until audio.frameCount) {
            var gain = 1.0
            if (fadeInFrames > 0 && frame < fadeInFrames) {
                gain = minOf(gain, frame.toDouble() / fadeInFrames)
            }
            val fromEnd = audio.frameCount - 1 - frame
            if (fadeOutFrames > 0 && fromEnd < fadeOutFrames) {
                gain = minOf(gain, fromEnd.toDouble() / fadeOutFrames)
            }
            for (channel in 0 until audio.channels) {
                val index = frame * audio.channels + channel
                samples[index] = (samples[index] * gain).toFloat()
            }
        }
        return PcmAudio(audio.sampleRateHz, audio.channels, samples)
    }
}

/**
 * Self-validation of the QA toolkit against synthetic ground truth: if these
 * fail, the checker is broken, not the render. Intended as a CI smoke suite.
 */
public object QaSelfCheck {
    public fun suite(): QaSuite {
        val suite = QaSuite("qa-self-check")
        suite.check("frozen-detection", "frozen detection ground truth") {
            val frames =
                (0 until 30).map {
                    FrameSummary.of(it, it * 33L, SyntheticFrames.movingBoxFrame(64, 64, 0, 30))
                }
            val issues = FrameSequenceQa.frozenRuns(frames, minRun = 15)
            if (issues.size == 1) {
                CheckResult.pass("frozen-detection", "frozen detection ground truth")
            } else {
                CheckResult.fail(
                    "frozen-detection",
                    "frozen detection ground truth",
                    "expected 1 frozen run, got ${issues.size}",
                    Severity.CRITICAL,
                )
            }
        }
        suite.check("motion-detection", "motion ground truth") {
            val sequence = SyntheticFrames.movingBoxSequence(64, 64, 10)
            val motion = FrameSequenceQa.motionMagnitudes(sequence)
            if (motion.all { it > 0.0 }) {
                CheckResult.pass("motion-detection", "motion ground truth")
            } else {
                CheckResult.fail(
                    "motion-detection",
                    "motion ground truth",
                    "moving box reported still frames",
                    Severity.CRITICAL,
                )
            }
        }
        suite.check("loop-seam", "loop seam ground truth") {
            val sequence = SyntheticFrames.movingBoxSequence(64, 64, 11, loop = true)
            FrameSequenceQa.loopSeam(sequence)
        }
        suite.check("loudness", "loudness ground truth") {
            val tone = PcmAudio.sine(48_000, 2000, 1000.0, amplitude = 0.19, channels = 2)
            AudioQa.audioGate(tone)
        }
        suite.check("determinism", "determinism ground truth") {
            DeterminismChecks.repeatRunCheck("determinism", "determinism ground truth", runs = 3) {
                ContentHash.fnv1a64(SyntheticFrames.noise(32, 32, seed = 7L).pixelsCopy())
            }
        }
        return suite
    }

    public fun run(): QaReport = suite().run()
}
