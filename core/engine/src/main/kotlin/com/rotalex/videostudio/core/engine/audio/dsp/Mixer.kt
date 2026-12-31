package com.rotalex.videostudio.core.engine.audio.dsp

import kotlin.math.*

/**
 * Idea 68 v2 — mezcla completa: timeline de clips, pistas, buses con inserts,
 * automatización (gain/pan), ducking por bus, SFX por evento y cadena master
 * EQ -> compresor -> normalización loudness -> limiter. Render determinista:
 * misma entrada = mismas muestras exactas.
 */

fun secondsToSamples(
    seconds: Double,
    sr: Int,
): Int = (seconds * sr).roundToInt()

fun samplesToSeconds(
    samples: Int,
    sr: Int,
): Double = samples.toDouble() / sr

fun beatToSample(
    beat: Double,
    bpm: Double,
    sr: Int,
): Int = secondsToSamples(beat * 60.0 / bpm, sr)

/** Cuantiza un instante a la grilla de beats más cercana. */
fun quantizeToBeat(
    sample: Int,
    bpm: Double,
    sr: Int,
    subdivision: Double = 1.0,
): Int {
    val beatSamples = 60.0 / bpm * sr / subdivision
    return (sample / beatSamples).roundToInt().let { (it * beatSamples).roundToInt() }
}

enum class AutomationMode { LINEAR, SMOOTH, STEP }

data class AutomationPoint(
    val sample: Int,
    val value: Double,
) {
    init {
        require(sample >= 0)
    }
}

class AutomationLane(
    points: List<AutomationPoint>,
    val mode: AutomationMode = AutomationMode.LINEAR,
    val defaultValue: Double = 0.0,
) {
    val points: List<AutomationPoint> = points.sortedBy { it.sample }

    fun valueAt(sample: Int): Double {
        if (points.isEmpty()) return defaultValue
        if (sample <= points.first().sample) return points.first().value
        if (sample >= points.last().sample) return points.last().value
        val idx = points.binarySearchBy(sample) { it.sample }
        if (idx >= 0) return points[idx].value
        val hi = -idx - 1
        val a = points[hi - 1]
        val b = points[hi]
        val t = (sample - a.sample).toDouble() / (b.sample - a.sample)
        return when (mode) {
            AutomationMode.STEP -> a.value
            AutomationMode.LINEAR -> a.value + (b.value - a.value) * t
            AutomationMode.SMOOTH -> a.value + (b.value - a.value) * fadeGain(t, FadeCurve.SMOOTHSTEP)
        }
    }

    fun render(n: Int): DoubleArray = DoubleArray(n) { valueAt(it) }
}

data class Clip(
    val samples: DoubleArray,
    val startSample: Int,
    val gainDb: Double = 0.0,
    val pan: Double = 0.0,
    val fadeInSamples: Int = 0,
    val fadeOutSamples: Int = 0,
    val offsetSamples: Int = 0,
    val lengthSamples: Int = -1,
    val loop: Boolean = false,
) {
    init {
        require(startSample >= 0 && offsetSamples >= 0)
    }

    val effectiveLength: Int get() =
        if (lengthSamples >= 0) {
            lengthSamples
        } else {
            maxOf(0, samples.size - offsetSamples)
        }
    val endSample: Int get() = startSample + effectiveLength

    fun sampleAt(i: Int): Double { // i relativo al clip
        if (i < 0 || i >= effectiveLength) return 0.0
        val src = offsetSamples + i
        val v =
            when {
                src < samples.size -> samples[src]
                loop && samples.isNotEmpty() -> samples[src % samples.size]
                else -> 0.0
            }
        var g = dbToLin(gainDb)
        if (fadeInSamples > 0 && i < fadeInSamples) g *= fadeGain(i.toDouble() / fadeInSamples, FadeCurve.EQUAL_POWER)
        if (fadeOutSamples > 0 && i >= effectiveLength - fadeOutSamples) {
            g *= fadeGain((effectiveLength - 1 - i).toDouble() / fadeOutSamples, FadeCurve.EQUAL_POWER)
        }
        return v * g
    }
}

data class Track(
    val name: String,
    val bus: String,
    val clips: List<Clip> = emptyList(),
    val gainDb: Double = 0.0,
    val pan: Double = 0.0,
    val mute: Boolean = false,
    val solo: Boolean = false,
    val gainAutomationDb: AutomationLane? = null,
    val panAutomation: AutomationLane? = null,
)

data class Bus(
    val name: String,
    val gainDb: Double = 0.0,
    val pan: Double = 0.0,
    val mute: Boolean = false,
    val solo: Boolean = false,
    val eq: List<EqBand> = emptyList(),
    val compressor: CompressorParams? = null,
    val duckVoiceIntervals: List<Interval> = emptyList(),
    val duckParams: DuckParams = DuckParams(),
    val sfxEvents: List<SfxEvent> = emptyList(),
)

data class MasterChain(
    val eq: List<EqBand> = emptyList(),
    val compressor: CompressorParams? = null,
    val limiter: LimiterParams? = LimiterParams(),
    val normalizeTargetLufs: Double? = null,
    val ceilingDbtp: Double = -1.0,
)

data class Mixer(
    val sr: Int = 48000,
    val durationSamples: Int,
    val tracks: List<Track> = emptyList(),
    val buses: List<Bus> = emptyList(),
    val master: MasterChain = MasterChain(),
    val sfxMaxPerSecond: Int = Int.MAX_VALUE,
) {
    init {
        require(durationSamples >= 0 && sr > 0)
        val busNames = buses.map { it.name }.toSet()
        require(busNames.size == buses.size) { "buses duplicados" }
        require(tracks.all { it.bus in busNames }) { "track apunta a bus inexistente" }
    }
}

data class BusReport(
    val name: String,
    val peakDb: Double,
    val rmsDb: Double,
    val active: Boolean,
)

data class RenderResult(
    val left: DoubleArray,
    val right: DoubleArray,
    val sr: Int,
    val loudness: LoudnessReport,
    val buses: List<BusReport>,
    val sfxReport: SfxPlacementReport,
    val normalizeGainDb: Double,
    val masterGainReductionDb: Double,
) {
    val durationSeconds: Double get() = samplesToSeconds(left.size, sr)

    fun interleaved(): DoubleArray = DoubleArray(left.size * 2) { if (it % 2 == 0) left[it / 2] else right[it / 2] }
}

fun renderMix(mixer: Mixer): RenderResult {
    val n = mixer.durationSamples
    val sr = mixer.sr
    val anySoloTrack = mixer.tracks.any { it.solo }
    val anySoloBus = mixer.buses.any { it.solo }
    val masterL = DoubleArray(n)
    val masterR = DoubleArray(n)
    val busReports = mutableListOf<BusReport>()
    var sfxPlaced = 0
    var sfxDropped = 0
    var sfxClipped = 0

    for (bus in mixer.buses) {
        val busActive = !bus.mute && (!anySoloBus || bus.solo)
        val bl = DoubleArray(n)
        val br = DoubleArray(n)
        if (busActive) {
            for (track in mixer.tracks.filter { it.bus == bus.name }) {
                if (track.mute || (anySoloTrack && !track.solo)) continue
                for (clip in track.clips) {
                    val end = minOf(n, clip.endSample)
                    for (i in clip.startSample until end) {
                        val pan = track.panAutomation?.valueAt(i) ?: (track.pan + clip.pan).coerceIn(-1.0, 1.0)
                        val (gl, gr) = panGains(pan)
                        val autoDb = track.gainAutomationDb?.valueAt(i) ?: 0.0
                        val v = clip.sampleAt(i - clip.startSample) * dbToLin(track.gainDb + autoDb)
                        bl[i] += v * gl * sqrt(2.0)
                        br[i] += v * gr * sqrt(2.0)
                    }
                }
            }
            if (bus.sfxEvents.isNotEmpty()) {
                val rep = placeSfxEvents(bl, br, bus.sfxEvents, sr, mixer.sfxMaxPerSecond)
                sfxPlaced += rep.placed
                sfxDropped += rep.droppedByDensity
                sfxClipped += rep.clippedSamples
            }
            // inserts: EQ por canal (instancias separadas, mismo diseño)
            var l = bl
            var r = br
            if (bus.eq.isNotEmpty()) {
                l = ParametricEq(bus.eq, sr.toDouble()).processBlock(l)
                r = ParametricEq(bus.eq, sr.toDouble()).processBlock(r)
            }
            if (bus.compressor != null) {
                l = compress(l, bus.compressor, sr.toDouble()).samples
                r = compress(r, bus.compressor, sr.toDouble()).samples
            }
            if (bus.duckVoiceIntervals.isNotEmpty()) {
                val g = duckGainFromIntervals(n, bus.duckVoiceIntervals, bus.duckParams, sr.toDouble())
                l = applyGainCurve(l, g)
                r = applyGainCurve(r, g)
            }
            val (bgl, bgr) = panGains(bus.pan)
            val bg = dbToLin(bus.gainDb)
            for (i in 0 until n) {
                masterL[i] += l[i] * bg * bgl * sqrt(2.0)
                masterR[i] += r[i] * bg * bgr * sqrt(2.0)
            }
            // nota: pan de bus en centro = ganancia 1 por canal (gl*sqrt2=1)
            busReports +=
                BusReport(
                    bus.name,
                    linToDb(maxOf(peak(l), peak(r))),
                    linToDb(rms(l + r)),
                    active = true,
                )
        } else {
            busReports += BusReport(bus.name, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, active = false)
        }
    }

    var l = masterL
    var r = masterR
    if (mixer.master.eq.isNotEmpty()) {
        l = ParametricEq(mixer.master.eq, sr.toDouble()).processBlock(l)
        r = ParametricEq(mixer.master.eq, sr.toDouble()).processBlock(r)
    }
    var masterGr = 0.0
    if (mixer.master.compressor != null) {
        val cl = compress(l, mixer.master.compressor, sr.toDouble())
        val cr = compress(r, mixer.master.compressor, sr.toDouble())
        l = cl.samples
        r = cr.samples
        masterGr = minOf(cl.maxReductionDb, cr.maxReductionDb)
    }
    var normalizeGain = 0.0
    if (mixer.master.normalizeTargetLufs != null) {
        val (norm, g) =
            normalizeLoudness(
                listOf(l, r),
                mixer.master.normalizeTargetLufs,
                mixer.master.ceilingDbtp,
                sr.toDouble(),
            )
        l = norm[0]
        r = norm[1]
        normalizeGain = g
    }
    if (mixer.master.limiter != null) {
        l = limitLookahead(l, mixer.master.limiter, sr.toDouble()).samples
        r = limitLookahead(r, mixer.master.limiter, sr.toDouble()).samples
    }
    return RenderResult(
        l,
        r,
        sr,
        analyzeLoudness(listOf(l, r), sr.toDouble()),
        busReports,
        SfxPlacementReport(sfxPlaced, sfxDropped, sfxClipped),
        normalizeGain,
        masterGr,
    )
}
