package com.rotalex.videostudio.core.engine.raster

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Bench harness and decision gate (number 55): standard scenes, repeated
 * timing with warmup, median/p95 statistics, and a pass/fail gate comparing
 * a rasterizer against explicit thresholds before it becomes the default.
 */

/** One benchmark scene: a display list at a fixed canvas size. */
data class BenchScene(
    val name: String,
    val list: DisplayList,
    val width: Int,
    val height: Int,
    val background: ArgbColor = ArgbColor.WHITE,
) {
    /** Output pixels. */
    fun pixels(): Long = width.toLong() * height.toLong()
}

/** Timing result for one scene. Times in milliseconds. */
data class BenchResult(
    val sceneName: String,
    val rasterizerName: String,
    val iterations: Int,
    val medianMs: Double,
    val meanMs: Double,
    val p95Ms: Double,
    val minMs: Double,
    val maxMs: Double,
    val stdDevMs: Double,
    val pixelsPerSecond: Double,
    val checksum: Long,
) {
    /** Milliseconds per megapixel at the median. */
    fun msPerMegapixel(scenePixels: Long): Double = if (scenePixels == 0L) 0.0 else medianMs / (scenePixels / 1_000_000.0)
}

/** Gate thresholds; a rasterizer must satisfy every one. */
data class GateThresholds(
    val maxMedianMsPerScene: Double,
    val minPixelsPerSecond: Double,
    val maxP95ToMedianRatio: Double = 2.5,
    val requireDeterministic: Boolean = true,
    val requireBackdropEffects: Boolean = false,
)

/** Gate outcome with one reason per failure (empty when passed). */
data class GateVerdict(
    val passed: Boolean,
    val reasons: List<String>,
) {
    /** One-line summary. */
    fun summary(): String = if (passed) "PASS" else "FAIL: " + reasons.joinToString("; ")
}

/** Statistics helpers shared by bench and tests. */
object BenchStats {
    /** Median of [values] (sorted copy). */
    fun median(values: List<Double>): Double {
        require(values.isNotEmpty()) { "median of empty list" }
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    /** Percentile [p] in 0..100, nearest-rank. */
    fun percentile(
        values: List<Double>,
        p: Double,
    ): Double {
        require(values.isNotEmpty()) { "percentile of empty list" }
        require(p in 0.0..100.0) { "percentile out of range" }
        val sorted = values.sorted()
        val rank =
            kotlin.math
                .ceil(p / 100.0 * sorted.size)
                .toInt()
                .coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /** Arithmetic mean. */
    fun mean(values: List<Double>): Double {
        require(values.isNotEmpty()) { "mean of empty list" }
        return values.sum() / values.size
    }

    /** Population standard deviation. */
    fun stdDev(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = mean(values)
        val variance = values.sumOf { (it - m) * (it - m) } / values.size
        return sqrt(variance)
    }

    /** Coefficient of variation; high values mean noisy measurements. */
    fun coefficientOfVariation(values: List<Double>): Double {
        val m = mean(values)
        return if (m == 0.0) 0.0 else stdDev(values) / m
    }
}

/** Runs scenes against a rasterizer and evaluates the gate. */
object RasterBench {
    /**
     * Times [rasterizer] on [scenes]: [warmup] untimed renders, then
     * [iterations] timed renders per scene. [clock] returns nanoseconds;
     * injectable for tests. Checksums come from the last render and must be
     * stable across iterations for a deterministic rasterizer.
     */
    fun run(
        rasterizer: Rasterizer,
        scenes: List<BenchScene>,
        warmup: Int = 2,
        iterations: Int = 7,
        clock: () -> Long = { System.nanoTime() },
    ): List<BenchResult> {
        require(iterations > 0) { "iterations must be positive" }
        require(warmup >= 0) { "warmup must be >= 0" }
        return scenes.map { scene ->
            repeat(warmup) {
                rasterizer.rasterize(scene.list, scene.width, scene.height, scene.background)
            }
            val timesMs = mutableListOf<Double>()
            var checksum = 0L
            var stable = true
            repeat(iterations) {
                val start = clock()
                val buffer =
                    rasterizer.rasterize(
                        scene.list,
                        scene.width,
                        scene.height,
                        scene.background,
                    )
                val elapsed = clock() - start
                timesMs.add(elapsed / 1_000_000.0)
                val sum = buffer.checksum()
                if (timesMs.size == 1) {
                    checksum = sum
                } else if (sum != checksum) {
                    stable = false
                }
            }
            val median = BenchStats.median(timesMs)
            BenchResult(
                sceneName = scene.name,
                rasterizerName = rasterizer.name,
                iterations = iterations,
                medianMs = median,
                meanMs = BenchStats.mean(timesMs),
                p95Ms = BenchStats.percentile(timesMs, 95.0),
                minMs = timesMs.min(),
                maxMs = timesMs.max(),
                stdDevMs = BenchStats.stdDev(timesMs),
                pixelsPerSecond =
                    if (median <= 0.0) {
                        Double.POSITIVE_INFINITY
                    } else {
                        scene.pixels() / (median / 1000.0)
                    },
                checksum = if (stable) checksum else checksum xor 0x5DEECE66DL,
            )
        }
    }

    /** Evaluates [results] (plus rasterizer capabilities) against [thresholds]. */
    fun evaluateGate(
        rasterizer: Rasterizer,
        results: List<BenchResult>,
        thresholds: GateThresholds,
    ): GateVerdict {
        val reasons = mutableListOf<String>()
        if (results.isEmpty()) reasons.add("no bench results")
        for (result in results) {
            if (result.medianMs > thresholds.maxMedianMsPerScene) {
                reasons.add(
                    "${result.sceneName}: median ${formatMs(result.medianMs)}ms exceeds " +
                        "${formatMs(thresholds.maxMedianMsPerScene)}ms",
                )
            }
            if (result.pixelsPerSecond < thresholds.minPixelsPerSecond) {
                reasons.add(
                    "${result.sceneName}: ${result.pixelsPerSecond.toLong()} px/s below " +
                        "${thresholds.minPixelsPerSecond.toLong()} px/s",
                )
            }
            if (result.medianMs > 0.0 &&
                result.p95Ms / result.medianMs > thresholds.maxP95ToMedianRatio
            ) {
                reasons.add(
                    "${result.sceneName}: p95/median ratio " +
                        "${formatMs(result.p95Ms / result.medianMs)} exceeds " +
                        "${thresholds.maxP95ToMedianRatio} (unstable timing)",
                )
            }
        }
        if (thresholds.requireDeterministic && !rasterizer.capabilities.deterministic) {
            reasons.add("${rasterizer.name} does not declare deterministic output")
        }
        if (thresholds.requireBackdropEffects &&
            !rasterizer.capabilities.supportsBackdropEffects
        ) {
            reasons.add("${rasterizer.name} lacks backdrop effects (adjustment layers)")
        }
        return GateVerdict(reasons.isEmpty(), reasons)
    }

    /** Compares two result sets scene by scene; positive ratio = candidate faster. */
    fun compare(
        baseline: List<BenchResult>,
        candidate: List<BenchResult>,
    ): List<SceneComparison> {
        val candidateByName = candidate.associateBy { it.sceneName }
        return baseline.mapNotNull { base ->
            val cand = candidateByName[base.sceneName] ?: return@mapNotNull null
            SceneComparison(
                sceneName = base.sceneName,
                baselineMedianMs = base.medianMs,
                candidateMedianMs = cand.medianMs,
                speedup =
                    if (cand.medianMs <= 0.0) {
                        Double.POSITIVE_INFINITY
                    } else {
                        base.medianMs / cand.medianMs
                    },
                checksumMatch = base.checksum == cand.checksum,
            )
        }
    }

    /** Markdown report table. */
    fun reportMarkdown(
        results: List<BenchResult>,
        verdict: GateVerdict? = null,
    ): String {
        val sb = StringBuilder()
        sb.append("| scene | rasterizer | median ms | p95 ms | Mpx/s | checksum |\n")
        sb.append("|---|---|---:|---:|---:|---|\n")
        for (r in results) {
            sb.append("| ").append(r.sceneName)
            sb.append(" | ").append(r.rasterizerName)
            sb.append(" | ").append(formatMs(r.medianMs))
            sb.append(" | ").append(formatMs(r.p95Ms))
            sb.append(" | ").append(formatMs(r.pixelsPerSecond / 1_000_000.0))
            sb.append(" | ").append(r.checksum)
            sb.append(" |\n")
        }
        if (verdict != null) {
            sb.append("\nGate: ").append(verdict.summary()).append('\n')
        }
        return sb.toString()
    }

    /** JSON report (manual encoding; numbers at fixed precision). */
    fun reportJson(
        results: List<BenchResult>,
        verdict: GateVerdict? = null,
    ): String {
        val sb = StringBuilder()
        sb.append("{\"results\":[")
        results.forEachIndexed { index, r ->
            if (index > 0) sb.append(',')
            sb.append("{\"scene\":\"").append(escapeJson(r.sceneName)).append('"')
            sb.append(",\"rasterizer\":\"").append(escapeJson(r.rasterizerName)).append('"')
            sb.append(",\"iterations\":").append(r.iterations)
            sb.append(",\"medianMs\":").append(formatMs(r.medianMs))
            sb.append(",\"p95Ms\":").append(formatMs(r.p95Ms))
            sb.append(",\"pixelsPerSecond\":").append(r.pixelsPerSecond.toLong())
            sb.append(",\"checksum\":").append(r.checksum)
            sb.append('}')
        }
        sb.append(']')
        if (verdict != null) {
            sb.append(",\"gate\":{\"passed\":").append(verdict.passed)
            sb.append(",\"reasons\":[")
            verdict.reasons.forEachIndexed { index, reason ->
                if (index > 0) sb.append(',')
                sb.append('"').append(escapeJson(reason)).append('"')
            }
            sb.append("]}")
        }
        sb.append('}')
        return sb.toString()
    }

    private fun formatMs(value: Double): String {
        if (!value.isFinite()) return value.toString()
        val rounded = kotlin.math.round(value * 1000.0) / 1000.0
        return rounded.toString()
    }

    private fun escapeJson(text: String): String = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    /**
     * Standard scenes at a small canvas (default 270x480, quarter of a Reel):
     * cards with shadows/text, gradients, paths/strokes, image+blend, clips.
     * Deterministic content; safe to checksum.
     */
    fun standardScenes(
        width: Int = 270,
        height: Int = 480,
    ): List<BenchScene> {
        val w = width.toDouble()
        val h = height.toDouble()
        val navy = ArgbColor.rgb(10, 17, 40)
        val amber = ArgbColor.rgb(255, 195, 0)
        val cyan = ArgbColor.rgb(76, 201, 240)
        val cards =
            DisplayList.build {
                drawColor(navy)
                for (i in 0 until 6) {
                    val top = 24.0 + i * (h - 48.0) / 6.0
                    val cardRect = Rect(20.0, top, w - 20.0, top + (h - 48.0) / 6.0 - 12.0)
                    fillRRect(
                        cardRect,
                        14.0,
                        Paint.fill(ArgbColor.rgb(24, 34, 64)),
                        shadow = Shadow.card(8.0),
                    )
                    fillCircle(Vec2(48.0, cardRect.center().y), 14.0, Paint.fill(amber))
                    text(
                        "CARD ${i + 1}",
                        Vec2(76.0, cardRect.center().y + 6.0),
                        TextStyle(fontSize = 20.0, weight = FontWeight.Bold),
                        Paint.fill(ArgbColor.WHITE),
                    )
                }
            }
        val gradients =
            DisplayList.build {
                fillRect(
                    Rect(0.0, 0.0, w, h),
                    Paint.fill(Brush.vertical(Rect(0.0, 0.0, w, h), listOf(navy, cyan))),
                )
                fillCircle(
                    Vec2(w / 2, h / 3),
                    w / 3,
                    Paint.fill(Brush.radialIn(Rect(w / 6, h / 3 - w / 3, w * 5 / 6, h / 3 + w / 3), listOf(amber, ArgbColor.TRANSPARENT))),
                )
                fillRRect(
                    Rect(30.0, h * 0.62, w - 30.0, h * 0.62 + 90.0),
                    18.0,
                    Paint.fill(Brush.diagonal(Rect(30.0, h * 0.62, w - 30.0, h * 0.62 + 90.0), listOf(cyan, amber))),
                )
            }
        val paths =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                val star = Path.star(Vec2(w / 2, h / 3), w / 3, w / 6, 5)
                fillPath(star, Paint.fill(amber))
                strokePath(
                    Path.regularPolygon(Vec2(w / 2, h * 0.72), w / 3, 6),
                    Paint.stroke(navy, 6.0),
                )
                val wave = PathBuilder()
                wave.moveTo(0.0, h * 0.9)
                var x = 0.0
                while (x < w) {
                    wave.quadTo(x + 15.0, h * 0.9 - 24.0, x + 30.0, h * 0.9)
                    x += 30.0
                }
                strokePath(
                    wave.build(),
                    Paint(
                        Brush.Solid(cyan),
                        PaintStyle.Stroke,
                        StrokeStyle(4.0, StrokeCap.Round, dashPattern = listOf(10.0, 6.0)),
                    ),
                )
            }
        val image = PixelBuffer.checkerboard(64, 64, 8, cyan, navy)
        val images =
            DisplayList.build {
                drawColor(navy)
                image(image, Rect(20.0, 20.0, w - 20.0, h / 2))
                alphaLayer(0.6, BlendMode.Screen) {
                    fillCircle(Vec2(w / 2, h * 0.72), w / 3, Paint.fill(amber))
                }
                op(
                    DrawOp.ApplyBackdropEffect(
                        BackdropEffectKind.Saturation,
                        1.4,
                        Rect(0.0, h * 0.85, w, h),
                    ),
                )
            }
        val clips =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                withSave {
                    clipPath(Path.circle(Vec2(w / 2, h / 2), w / 2.5))
                    fillRect(
                        Rect(0.0, 0.0, w, h),
                        Paint.fill(Brush.diagonal(Rect(0.0, 0.0, w, h), listOf(amber, cyan, navy))),
                    )
                    text(
                        "CLIP",
                        Vec2(w / 2, h / 2 + 10.0),
                        TextStyle(fontSize = 36.0, align = TextAlign.Center, weight = FontWeight.Black),
                        Paint.fill(ArgbColor.WHITE),
                    )
                }
                strokeRRect(Rect(16.0, 16.0, w - 16.0, h - 16.0), 20.0, Paint.stroke(navy, 3.0))
            }
        return listOf(
            BenchScene("cards", cards, width, height),
            BenchScene("gradients", gradients, width, height),
            BenchScene("paths", paths, width, height),
            BenchScene("image-blend", images, width, height),
            BenchScene("clips-text", clips, width, height),
        )
    }

    /** Default gate for quarter-Reel scenes on the software rasterizer. */
    fun defaultThresholds(): GateThresholds =
        GateThresholds(
            maxMedianMsPerScene = 250.0,
            minPixelsPerSecond = 500_000.0,
            maxP95ToMedianRatio = 3.0,
            requireDeterministic = true,
            requireBackdropEffects = true,
        )

    /** Scene with [count] identical cards; scaling probe for the gate. */
    fun cardGridScene(
        count: Int,
        width: Int = 270,
        height: Int = 480,
    ): BenchScene {
        require(count > 0) { "count must be positive" }
        val cols = max(1, sqrt(count.toDouble()).toInt())
        val rows = (count + cols - 1) / cols
        val cellW = width.toDouble() / cols
        val cellH = height.toDouble() / rows
        val list =
            DisplayList.build {
                drawColor(ArgbColor.rgb(10, 17, 40))
                for (i in 0 until count) {
                    val cx = (i % cols) * cellW
                    val cy = (i / cols) * cellH
                    fillRRect(
                        Rect(cx + 4.0, cy + 4.0, cx + cellW - 4.0, cy + cellH - 4.0),
                        8.0,
                        Paint.fill(ArgbColor.rgb(24, 34, 64)),
                    )
                }
            }
        return BenchScene("card-grid-$count", list, width, height)
    }
}

/** Baseline vs candidate for one scene. */
data class SceneComparison(
    val sceneName: String,
    val baselineMedianMs: Double,
    val candidateMedianMs: Double,
    val speedup: Double,
    val checksumMatch: Boolean,
) {
    /** True when the candidate is faster and pixel-identical. */
    fun isCleanWin(): Boolean = speedup > 1.0 && checksumMatch
}
