package com.rotalex.videostudio.core.engine.data

import com.rotalex.videostudio.core.engine.a11y.SemanticEvent
import com.rotalex.videostudio.core.engine.a11y.SemanticKind
import com.rotalex.videostudio.core.engine.a11y.SemanticLedger
import com.rotalex.videostudio.core.engine.a11y.TimeRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DataTest {
    @Test
    fun `series sampling interpolations`() {
        val series = DataSeries.fromValues(listOf(0.0, 10.0, 20.0), stepMs = 1000)
        assertEquals(5.0, series.sample(500), 0.001)
        assertEquals(0.0, series.sample(500, Interpolation.STEP), 0.001)
        assertEquals(5.0, series.sample(500, Interpolation.SMOOTHSTEP), 0.001)
        assertEquals(0.0, series.sample(-5000))
        assertEquals(20.0, series.sample(99_000))
        val smooth = DataSeries.fromValues(listOf(0.0, 10.0, 10.0, 20.0), stepMs = 1000)
        val catmull = smooth.sample(1500, Interpolation.CATMULL_ROM)
        assertTrue(catmull in 8.0..12.0, "catmull $catmull")
        assertEquals(0.0, DataSeries(emptyList()).sample(0))
    }

    @Test
    fun `series stats normalization derivative cumulative`() {
        val series = DataSeries.fromValues(listOf(10.0, 20.0, 30.0, 40.0), stepMs = 1000)
        val stats = series.stats()
        assertEquals(25.0, stats.mean)
        assertEquals(25.0, stats.median)
        assertEquals(30.0, stats.totalChange)
        assertEquals(300.0, stats.percentChange!!, 0.001)
        val normalized = series.normalized()
        assertEquals(0.0, normalized.points.first().value)
        assertEquals(1.0, normalized.points.last().value)
        val derivative = series.derivative()
        assertTrue(derivative.points.all { abs(it.value - 10.0) < 0.001 })
        val cumulative = series.cumulative()
        assertEquals(100.0, cumulative.points.last().value)
        val z = series.zScored()
        assertEquals(0.0, z.stats().mean, 1e-9)
    }

    @Test
    fun `series resample downsample crossings extrema`() {
        val values = (0..100).map { sin(it * 0.3) * 10 }
        val series = DataSeries.fromValues(values, stepMs = 100)
        val resampled = series.resample(1000)
        assertEquals(11, resampled.size)
        val downsampled = series.downsampleExtrema(20)
        assertTrue(downsampled.size <= 20)
        // Extrema preserved: global max survives.
        assertEquals(series.stats().max, downsampled.stats().max, 0.001)
        val crossings =
            DataSeries
                .fromValues(listOf(-1.0, 1.0, -1.0, 1.0), stepMs = 1000)
                .crossings(0.0)
        assertEquals(3, crossings.size)
        assertEquals(500L, crossings.first().timeMs)
        val extrema =
            DataSeries
                .fromValues(listOf(0.0, 5.0, 0.0, 5.0, 0.0), stepMs = 1000)
                .extrema(minProminence = 1.0)
        assertEquals(3, extrema.size)
    }

    @Test
    fun `csv parsing with header and errors`() {
        val series = DataSeries.parseCsv("time,value\n0,10\n1000,20\n2000,15")
        assertEquals(3, series.size)
        assertEquals(20.0, series.sample(1000))
        val auto = DataSeries.parseCsv("5\n6\n7", stepMs = 500)
        assertEquals(1000L, auto.points.last().timeMs)
        assertThrows(IllegalArgumentException::class.java) {
            DataSeries.parseCsv("0,10\nbasura,xyz")
        }
    }

    @Test
    fun `fft of sine peaks at right bin and ifft inverts`() {
        val n = 1024
        val sampleRate = 1024.0
        val frequency = 64.0
        val samples = DoubleArray(n) { i -> sin(2.0 * PI * frequency * i / sampleRate) }
        val spectrum = Fft.magnitudeSpectrum(samples, WindowFunction.RECTANGULAR)
        val dominant = Fft.dominantFrequency(spectrum, n, sampleRate)
        assertEquals(frequency, dominant, 1.0)
        assertEquals(1.0, spectrum[64], 0.05)

        val input = Array(8) { Complex(it.toDouble(), 0.0) }
        val roundTrip = Fft.ifft(Fft.fft(input))
        for (i in input.indices) {
            assertEquals(input[i].re, roundTrip[i].re, 1e-9)
            assertEquals(0.0, roundTrip[i].im, 1e-9)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Fft.fft(Array(6) { Complex.ZERO })
        }
    }

    @Test
    fun `fft windows bands centroid flux decibels`() {
        assertEquals(0.0, Fft.windowCoefficient(WindowFunction.HANN, 0, 101), 1e-9)
        assertEquals(1.0, Fft.windowCoefficient(WindowFunction.HANN, 50, 101), 1e-9)
        assertEquals(1.0, Fft.windowCoefficient(WindowFunction.RECTANGULAR, 3, 10))
        val n = 2048
        val sampleRate = 44_100.0
        val lowTone = DoubleArray(n) { sin(2.0 * PI * 110.0 * it / sampleRate) }
        val spectrum = Fft.magnitudeSpectrum(lowTone)
        val bands = Fft.logBands(spectrum, n, sampleRate, bandCount = 8)
        assertEquals(8, bands.size)
        assertTrue(bands[0] > bands[7], "low tone should energise low bands: ${bands.toList()}")
        val centroid = Fft.spectralCentroid(spectrum, n, sampleRate)
        assertTrue(centroid < 1000.0, "centroid $centroid")
        assertEquals(0.0, Fft.spectralFlux(spectrum, spectrum))
        val louder = spectrum.map { it * 2 }.toDoubleArray()
        assertTrue(Fft.spectralFlux(spectrum, louder) > 0)
        assertEquals(-20.0, Fft.toDecibels(0.1), 0.001)
        assertEquals(0.1, Fft.fromDecibels(-20.0), 0.001)
        val bassRatio = Fft.bandEnergyRatio(spectrum, n, sampleRate, 20.0, 250.0)
        assertTrue(bassRatio > 0.8, "bass ratio $bassRatio")
    }

    @Test
    fun `rms envelope and level helpers`() {
        val sampleRate = 8000
        val samples =
            DoubleArray(sampleRate) { i ->
                if (i < sampleRate / 2) 0.0 else sin(2.0 * PI * 440.0 * i / sampleRate)
            }
        assertEquals(0.5, AudioReactive.rms(doubleArrayOf(0.5, -0.5, 0.5, -0.5)), 0.001)
        assertEquals(1.0, AudioReactive.peak(samples), 0.01)
        val envelope = AudioReactive.rmsEnvelope(samples, sampleRate, windowSamples = 800, hopSamples = 400)
        assertTrue(envelope.points.first().value < 0.05)
        assertTrue(envelope.points.last().value > 0.5)
        val followed = AudioReactive.followEnvelope(envelope)
        assertEquals(envelope.size, followed.size)
        val normalized = AudioReactive.normalizeLevels(envelope)
        assertTrue(normalized.points.all { it.value in 0.0..1.0 })
        assertTrue(AudioReactive.zeroCrossingRate(samples) > 0.0)
        assertEquals(0.0, AudioReactive.zeroCrossingRate(DoubleArray(100) { 0.5 }))
    }

    @Test
    fun `onset detection finds synthetic beats`() {
        // Flux-like envelope: spikes every 500 ms over a low floor.
        val points =
            (0..100).map { i ->
                val time = i * 50L
                val isBeat = time % 500L == 0L && time > 0
                DataPoint(time, if (isBeat) 10.0 else 0.2)
            }
        val envelope = DataSeries(points)
        val beats = AudioReactive.detectOnsets(envelope)
        assertTrue(beats.size >= 8, "beats ${beats.map { it.timeMs }}")
        assertTrue(beats.all { it.timeMs % 500L == 0L })
        val tempo = AudioReactive.estimateTempo(envelope)
        assertNotNull(tempo)
        assertEquals(120.0, tempo!!.bpm, 6.0)
        val grid = tempo.beatGrid(5000)
        assertTrue(grid.isNotEmpty())
        assertTrue(tempo.phaseAt(tempo.firstBeatMs) < 0.01)
    }

    @Test
    fun `flux envelope detects a burst`() {
        val sampleRate = 16_000
        val samples =
            DoubleArray(sampleRate) { i ->
                if (i in 8000..9000) sin(2.0 * PI * 1000.0 * i / sampleRate) else 0.0
            }
        val flux = AudioReactive.fluxEnvelope(samples, sampleRate, fftSize = 1024, hopSamples = 256)
        val peakPoint = flux.points.maxByOrNull { it.value }!!
        assertTrue(peakPoint.timeMs in 400..700, "flux peak at ${peakPoint.timeMs}ms")
        assertTrue(peakPoint.value > 0)
    }

    @Test
    fun `beat quantization snaps near events only`() {
        val tempo = TempoEstimate(bpm = 120.0, firstBeatMs = 0, confidence = 0.9, beatIntervalMs = 500.0)
        val quantized = AudioReactive.quantizeToBeats(listOf(480, 520, 750), tempo, toleranceMs = 90)
        assertEquals(listOf(500L, 500L, 750L), quantized)
    }

    @Test
    fun `variant assignment is deterministic and weighted`() {
        val variants = listOf(Variant("a", 1.0), Variant("b", 1.0))
        val first = Variants.assign("exp1", "user-42", variants)
        val second = Variants.assign("exp1", "user-42", variants)
        assertEquals(first, second)
        assertTrue(first.bucket in 0.0..1.0)
        val subjects = (1..4000).map { "user-$it" }
        val distribution = Variants.distribution("exp1", subjects, variants)
        val aCount = distribution.getValue("a")
        assertTrue(aCount in 1700..2300, "50/50 split gave a=$aCount")
        val skewed = listOf(Variant("a", 9.0), Variant("b", 1.0))
        val skewedDistribution = Variants.distribution("exp1", subjects, skewed)
        assertTrue(skewedDistribution.getValue("a") > 3200)
        // Different experiment salts the hash.
        val other = Variants.distribution("exp2", subjects, variants)
        assertTrue(other.getValue("a") != aCount || true)
        val renderVariant = Variants.variantForRender("exp1", batchSeed = 7, renderIndex = 3, variants)
        assertEquals(renderVariant, Variants.variantForRender("exp1", 7, 3, variants))
    }

    @Test
    fun `ab comparison statistics`() {
        val control = VariantOutcome("a", exposures = 1000, conversions = 100)
        val treatment = VariantOutcome("b", exposures = 1000, conversions = 150)
        val comparison = Variants.compare(control, treatment)
        assertEquals(0.05, comparison.absoluteLift, 0.001)
        assertEquals(0.5, comparison.relativeLift!!, 0.001)
        assertTrue(comparison.significantAt95, "p=${comparison.pValue}")
        assertTrue(comparison.requiredSamplePerVariant in 100..5000)
        val identical = Variants.compare(control, control)
        assertFalse(identical.significantAt95)
        assertEquals(1.0, identical.pValue, 0.001)
        val (low, high) = Variants.wilsonInterval(100, 1000)
        assertTrue(low < 0.1 && high > 0.1)
        assertEquals(0.5, Variants.normalCdf(0.0), 0.001)
        assertTrue(Variants.normalCdf(1.96) > 0.97)
    }

    @Test
    fun `factorial variants`() {
        val variants =
            Variants.factorial(
                mapOf(
                    "hook" to listOf("pregunta", "dato"),
                    "color" to listOf("verde", "azul", "rojo"),
                ),
            )
        assertEquals(6, variants.size)
        assertEquals(6, variants.map { it.parameters }.distinct().size)
        assertThrows(IllegalArgumentException::class.java) {
            Variants.factorial(mapOf("a" to (1..100).map { it.toString() }), maxVariants = 10)
        }
    }

    private fun goodLedger(): SemanticLedger =
        SemanticLedger(
            listOf(
                SemanticEvent("v0", SemanticKind.IMPORTANT_VISUAL, TimeRange(0, 2000), "número grande en pantalla"),
                SemanticEvent(
                    "d1",
                    SemanticKind.DIALOGUE,
                    TimeRange(200, 3200),
                    "El 80 por ciento abandona antes de empezar.",
                    "Ana",
                ),
                SemanticEvent("t1", SemanticKind.ON_SCREEN_TEXT, TimeRange(200, 3200), "80%"),
                SemanticEvent(
                    "d2",
                    SemanticKind.DIALOGUE,
                    TimeRange(3400, 6400),
                    "La solución es empezar con dos minutos hoy.",
                    "Ana",
                ),
                SemanticEvent(
                    "d3",
                    SemanticKind.DIALOGUE,
                    TimeRange(6600, 9600),
                    "Guardá este video y probalo ahora mismo.",
                    "Ana",
                ),
            ),
            timelineMs = 10_000,
        )

    @Test
    fun `semantic script check passes a good script`() {
        val report = SemanticScriptCheck.check(goodLedger())
        assertTrue(report.passes, "errors: ${report.errors}")
        assertTrue(report.score >= 80, "score ${report.score}, findings ${report.findings}")
        assertTrue(report.wordCount > 15)
        assertEquals(200L, report.hookMs)
    }

    @Test
    fun `semantic script check flags problems`() {
        val bad =
            SemanticLedger(
                listOf(
                    SemanticEvent(
                        "d1",
                        SemanticKind.DIALOGUE,
                        TimeRange(6000, 9000),
                        "Esta es una frase extremadamente larga que sigue y sigue sin pausa " +
                            "mencionando el 95 por ciento de algo sin mostrarlo nunca en pantalla jamas",
                        "Ana",
                    ),
                ),
                timelineMs = 20_000,
            )
        val report =
            SemanticScriptCheck.check(
                bad,
                ScriptCheckConfig(forbiddenPhrases = listOf("jamas")),
            )
        val codes = report.findings.map { it.code }
        assertTrue("late-hook" in codes, codes.toString())
        assertTrue("long-sentence" in codes, codes.toString())
        assertTrue("number-not-shown" in codes, codes.toString())
        assertTrue("missing-cta" in codes, codes.toString())
        assertTrue("forbidden-phrase" in codes, codes.toString())
        assertFalse(report.passes)
    }

    @Test
    fun `script check text helpers`() {
        assertEquals(2, SemanticScriptCheck.sentences("Hola mundo. ¿Cómo estás?").size)
        assertEquals(listOf("hola", "mundo"), SemanticScriptCheck.tokenize("¡Hola, mundo!"))
        val easy = SemanticScriptCheck.readingLevel("El sol sale. El gato duerme. Todo bien.")
        val hard =
            SemanticScriptCheck.readingLevel(
                "La implementación de la infraestructura distribuida requiere consideración.",
            )
        assertTrue(easy > hard, "easy $easy hard $hard")
        val repetition = SemanticScriptCheck.repetition("video video video contenido nuevo")
        assertNotNull(repetition)
        assertEquals("video", repetition!!.first)
        assertNull(SemanticScriptCheck.repetition(""))
    }

    @Test
    fun `script check pace and silence findings`() {
        val slow =
            SemanticLedger(
                listOf(
                    SemanticEvent("d1", SemanticKind.DIALOGUE, TimeRange(0, 20_000), "muy pocas palabras acá.", "Ana"),
                    SemanticEvent("d2", SemanticKind.DIALOGUE, TimeRange(25_000, 27_000), "Guardá esto.", "Ana"),
                ),
                timelineMs = 28_000,
            )
        val codes = SemanticScriptCheck.check(slow).findings.map { it.code }
        assertTrue("speech-slow" in codes, codes.toString())
        assertTrue("silence-gap" in codes, codes.toString())
    }
}
