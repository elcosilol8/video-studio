package com.rotalex.videostudio.core.engine.web

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Preview player, asset browser and render/export panel models (#91). */

enum class PlaybackState { STOPPED, PLAYING, PAUSED, BUFFERING, SCRUBBING }

data class PreviewState(
    val state: PlaybackState = PlaybackState.STOPPED,
    val frame: Long = 0,
    val fps: Int = 30,
    val durationFrames: Long = 0,
    val rate: Double = 1.0,
    val loop: Boolean = false,
    val inFrame: Long? = null,
    val outFrame: Long? = null,
    val volume: Double = 0.8,
    val muted: Boolean = false,
    val quality: PreviewQuality = PreviewQuality.AUTO,
    val showSafeAreas: Boolean = false,
    val showGuides: Boolean = false,
    val showGrid: Boolean = false,
    val zoom: Double = 1.0,
    val panX: Double = 0.0,
    val panY: Double = 0.0,
    val bufferedUntilFrame: Long = 0,
) {
    val rangeStart get() = inFrame ?: 0
    val rangeEnd get() = outFrame ?: durationFrames

    /** Advances playback by wall time; returns new state. Deterministic in dtMs. */
    fun advance(dtMs: Long): PreviewState {
        if (state != PlaybackState.PLAYING) return this
        val deltaFrames = (dtMs * fps * rate / 1000.0).toLong()
        var next = frame + deltaFrames
        if (rate > 0 && next >= rangeEnd) {
            return if (loop) {
                copy(
                    frame =
                        rangeStart + (next - rangeEnd) %
                            max(1, rangeEnd - rangeStart),
                )
            } else {
                copy(frame = max(rangeStart, rangeEnd - 1), state = PlaybackState.PAUSED)
            }
        }
        if (rate < 0 && next <= rangeStart) {
            return if (loop) {
                copy(
                    frame =
                        rangeEnd - 1 - (rangeStart - next) %
                            max(1, rangeEnd - rangeStart),
                )
            } else {
                copy(frame = rangeStart, state = PlaybackState.PAUSED)
            }
        }
        if (next > bufferedUntilFrame && bufferedUntilFrame < durationFrames) {
            return copy(frame = next, state = PlaybackState.BUFFERING)
        }
        return copy(frame = next)
    }

    fun play(rate: Double = 1.0) = copy(state = PlaybackState.PLAYING, rate = rate)

    fun pause() = copy(state = PlaybackState.PAUSED)

    fun stop() = copy(state = PlaybackState.STOPPED, frame = rangeStart)

    fun toggle() = if (state == PlaybackState.PLAYING) pause() else play()

    fun seek(frame: Long) =
        copy(
            frame = frame.coerceIn(0, max(0, durationFrames - 1)),
            state = if (state == PlaybackState.PLAYING) state else PlaybackState.PAUSED,
        )

    fun step(frames: Long) = seek(frame + frames).copy(state = PlaybackState.PAUSED)

    fun shuttle(direction: Int): PreviewState {
        // J/L shuttle: repeated presses multiply speed 1x, 2x, 4x, 8x.
        val current = if (state == PlaybackState.PLAYING) rate else 0.0
        val next =
            when {
                direction > 0 && current <= 0 -> 1.0
                direction > 0 -> min(8.0, current * 2)
                direction < 0 && current >= 0 -> -1.0
                else -> max(-8.0, current * 2)
            }
        return play(next)
    }

    fun setVolume(v: Double) = copy(volume = v.coerceIn(0.0, 1.0), muted = v <= 0)

    fun effectiveVolume() = if (muted) 0.0 else volume

    fun bufferedFraction(): Double = if (durationFrames <= 0) 0.0 else bufferedUntilFrame.toDouble() / durationFrames

    fun timecode(): String = Timecode.fromFrames(frame, fps).toString()

    fun remainingMs(): Long = FrameMath.framesToMs(max(0, durationFrames - frame), fps)
}

enum class PreviewQuality(
    val scale: Double,
    val label: String,
) {
    AUTO(0.0, "Auto"),
    FULL(1.0, "Full"),
    HALF(0.5, "1/2"),
    QUARTER(0.25, "1/4"),
    EIGHTH(0.125, "1/8"),
    ;

    fun renderSize(
        width: Int,
        height: Int,
        devicePixelRatio: Double = 1.0,
    ): Pair<Int, Int> {
        val s = if (this == AUTO) min(1.0, devicePixelRatio) else scale
        return max(2, (width * s).toInt() / 2 * 2) to max(2, (height * s).toInt() / 2 * 2)
    }

    companion object {
        /** Auto quality from measured frame render time vs frame budget. */
        fun autoFor(
            renderMsPerFrame: Double,
            fps: Int,
        ): PreviewQuality {
            val budget = 1000.0 / fps
            return when {
                renderMsPerFrame <= budget * 0.8 -> FULL
                renderMsPerFrame <= budget * 1.6 -> HALF
                renderMsPerFrame <= budget * 3.2 -> QUARTER
                else -> EIGHTH
            }
        }
    }
}

data class SafeAreas(
    val actionSafe: Double = 0.05,
    val titleSafe: Double = 0.10,
    val platform: String = "generic",
) {
    fun rects(
        width: Int,
        height: Int,
    ): Map<String, IntArray> {
        fun inset(fraction: Double): IntArray {
            val ix = (width * fraction).toInt()
            val iy = (height * fraction).toInt()
            return intArrayOf(ix, iy, width - 2 * ix, height - 2 * iy)
        }
        return mapOf("action" to inset(actionSafe), "title" to inset(titleSafe))
    }

    companion object {
        /** Vertical short-form UI overlays eat the bottom/right; values are fractions. */
        val PRESETS =
            mapOf(
                "generic" to SafeAreas(0.05, 0.10, "generic"),
                "reels" to SafeAreas(0.06, 0.12, "reels"),
                "tiktok" to SafeAreas(0.06, 0.14, "tiktok"),
                "shorts" to SafeAreas(0.05, 0.11, "shorts"),
                "broadcast" to SafeAreas(0.035, 0.05, "broadcast"),
            )

        fun bottomOverlayPx(
            platform: String,
            height: Int,
        ): Int =
            when (platform) {
                "reels" -> (height * 0.22).toInt()
                "tiktok" -> (height * 0.25).toInt()
                "shorts" -> (height * 0.20).toInt()
                else -> 0
            }
    }
}

enum class AssetViewMode { GRID, LIST }

enum class AssetSort { NAME, NEWEST, OLDEST, SIZE, DURATION }

data class AssetBrowserState(
    val query: String = "",
    val kindFilter: AssetKind? = null,
    val folder: String = "",
    val sort: AssetSort = AssetSort.NEWEST,
    val viewMode: AssetViewMode = AssetViewMode.GRID,
    val selectedIds: Set<String> = emptySet(),
    val favoritesOnly: Boolean = false,
    val favorites: Set<String> = emptySet(),
    val tagFilter: String? = null,
) {
    fun apply(assets: List<AssetDto>): List<AssetDto> {
        var out = assets
        if (folder.isNotEmpty()) {
            out =
                out.filter {
                    it.folder == folder ||
                        it.folder.startsWith("$folder/")
                }
        }
        kindFilter?.let { kind -> out = out.filter { it.kind == kind } }
        tagFilter?.let { tag -> out = out.filter { tag in it.tags } }
        if (favoritesOnly) out = out.filter { it.id in favorites }
        val q = query.trim().lowercase()
        if (q.isNotEmpty()) {
            out =
                out.filter {
                    it.name.lowercase().contains(q) || it.tags.any { t -> t.contains(q) }
                }
        }
        return when (sort) {
            AssetSort.NAME -> out.sortedBy { it.name.lowercase() }
            AssetSort.NEWEST -> out.sortedByDescending { it.createdAtMs }
            AssetSort.OLDEST -> out.sortedBy { it.createdAtMs }
            AssetSort.SIZE -> out.sortedByDescending { it.sizeBytes }
            AssetSort.DURATION -> out.sortedByDescending { it.durationMs ?: 0 }
        }
    }

    fun folders(assets: List<AssetDto>): List<String> =
        assets
            .map { it.folder }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

    fun toggleSelect(
        id: String,
        additive: Boolean,
    ): AssetBrowserState =
        copy(
            selectedIds =
                when {
                    !additive -> setOf(id)
                    id in selectedIds -> selectedIds - id
                    else -> selectedIds + id
                },
        )

    fun toggleFavorite(id: String): AssetBrowserState =
        copy(
            favorites = if (id in favorites) favorites - id else favorites + id,
        )

    fun totalSize(assets: List<AssetDto>): Long = assets.filter { it.id in selectedIds }.sumOf { it.sizeBytes }
}

object DragDrop {
    data class Payload(
        val assetIds: List<String>,
        val sourceFolder: String,
        val mimeTypes: List<String>,
    )

    fun canDropOnTimeline(
        payload: Payload,
        trackKind: TrackKind,
    ): Boolean =
        payload.mimeTypes.all { mime ->
            when (trackKind) {
                TrackKind.VIDEO -> mime.startsWith("video/") || mime.startsWith("image/")
                TrackKind.AUDIO -> mime.startsWith("audio/")
                TrackKind.TEXT, TrackKind.CAPTION ->
                    mime.startsWith("text/") ||
                        mime.contains("subrip")
                TrackKind.EFFECT -> true
            }
        }

    fun dropFrame(
        px: Double,
        viewport: Viewport,
        snapCandidates: List<Long>,
        snapThresholdFrames: Long,
    ): Long {
        val frame = max(0, viewport.pxToFrame(px))
        return FrameMath.snap(frame, snapCandidates, snapThresholdFrames)
    }

    fun defaultDurationFrames(
        asset: AssetDto,
        fps: Int,
        imageSeconds: Int = 4,
    ): Long =
        asset.durationMs?.let { FrameMath.msToFrames(it, fps) }
            ?: (imageSeconds.toLong() * fps)
}

data class ExportPreset(
    val id: String,
    val nameEs: String,
    val nameEn: String,
    val platform: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val format: String,
    val videoBitrateKbps: Int,
    val audioBitrateKbps: Int,
    val maxDurationMs: Long? = null,
    val maxSizeBytes: Long? = null,
) {
    fun estimatedSizeBytes(durationMs: Long): Long = (videoBitrateKbps + audioBitrateKbps).toLong() * 1000 / 8 * durationMs / 1000

    fun validate(video: VideoDto): List<String> {
        val issues = mutableListOf<String>()
        maxDurationMs?.let {
            if (video.durationMs > it) {
                issues += "duration ${video.durationMs}ms exceeds $platform limit ${it}ms"
            }
        }
        maxSizeBytes?.let {
            if (estimatedSizeBytes(video.durationMs) > it) {
                issues += "estimated size exceeds $platform limit"
            }
        }
        if (video.width != width || video.height != height) {
            issues += "canvas ${video.width}x${video.height} will be scaled to ${width}x$height"
        }
        return issues
    }

    fun toJson() =
        jsonObj {
            "id" to id
            "platform" to platform
            "width" to width
            "height" to height
            "fps" to fps
            "format" to format
            "videoBitrateKbps" to videoBitrateKbps
            "audioBitrateKbps" to audioBitrateKbps
            putIf("maxDurationMs", maxDurationMs?.let { JsonNumber.of(it) })
            putIf("maxSizeBytes", maxSizeBytes?.let { JsonNumber.of(it) })
        }
}

object ExportPresets {
    val ALL =
        listOf(
            ExportPreset(
                "reels-1080x1920",
                "Reels 1080×1920",
                "Reels 1080x1920",
                "instagram",
                1080,
                1920,
                30,
                "mp4",
                12000,
                192,
                90_000,
                250L shl 20,
            ),
            ExportPreset(
                "reels-720x1280",
                "Reels 720×1280",
                "Reels 720x1280",
                "instagram",
                720,
                1280,
                30,
                "mp4",
                6000,
                160,
                90_000,
                250L shl 20,
            ),
            ExportPreset(
                "tiktok-1080x1920",
                "TikTok 1080×1920",
                "TikTok 1080x1920",
                "tiktok",
                1080,
                1920,
                30,
                "mp4",
                12000,
                192,
                600_000,
                2L shl 30,
            ),
            ExportPreset(
                "shorts-1080x1920",
                "Shorts 1080×1920",
                "Shorts 1080x1920",
                "youtube",
                1080,
                1920,
                30,
                "mp4",
                12000,
                192,
                180_000,
                256L shl 20,
            ),
            ExportPreset(
                "youtube-1920x1080",
                "YouTube 1080p",
                "YouTube 1080p",
                "youtube",
                1920,
                1080,
                30,
                "mp4",
                16000,
                320,
                null,
                256L shl 30,
            ),
            ExportPreset("youtube-3840x2160", "YouTube 4K", "YouTube 4K", "youtube", 3840, 2160, 30, "mp4", 45000, 320, null, 256L shl 30),
            ExportPreset("square-1080", "Cuadrado 1080×1080", "Square 1080x1080", "generic", 1080, 1080, 30, "mp4", 10000, 192),
            ExportPreset("portrait-1080x1350", "Vertical 4:5", "Portrait 4:5", "instagram", 1080, 1350, 30, "mp4", 10000, 192, 90_000),
            ExportPreset(
                "threads-1080x1920",
                "Threads vertical",
                "Threads vertical",
                "threads",
                1080,
                1920,
                30,
                "mp4",
                10000,
                192,
                300_000,
            ),
            ExportPreset("x-1280x720", "X 720p", "X 720p", "x", 1280, 720, 30, "mp4", 8000, 192, 140_000, 512L shl 20),
            ExportPreset("gif-540", "GIF 540px", "GIF 540px", "generic", 540, 960, 15, "gif", 0, 0, 15_000, 20L shl 20),
            ExportPreset("webm-1080x1920", "WebM vertical", "WebM vertical", "web", 1080, 1920, 30, "webm", 8000, 160),
            ExportPreset("master-prores", "Máster ProRes", "ProRes master", "master", 1080, 1920, 30, "mov", 220000, 1536),
            ExportPreset("draft-360x640", "Borrador rápido", "Fast draft", "draft", 360, 640, 24, "mp4", 1500, 96),
        )

    fun byId(id: String) = ALL.firstOrNull { it.id == id }

    fun forPlatform(platform: String) = ALL.filter { it.platform == platform }

    fun bestFor(
        width: Int,
        height: Int,
    ): ExportPreset =
        ALL
            .filter { it.platform != "master" && it.platform != "draft" }
            .minByOrNull { abs(it.width - width) + abs(it.height - height) } ?: ALL.first()
}

data class RenderPanelState(
    val presetId: String = "reels-1080x1920",
    val jobs: List<RenderJobDto> = emptyList(),
    val progressByJob: Map<String, RenderProgress> = emptyMap(),
    val includeCaptions: Boolean = true,
    val burnCaptions: Boolean = true,
    val filenameTemplate: String = "{project}-{video}-{date}",
) {
    fun activeJobs() = jobs.filter { !it.isTerminal }

    fun overallFraction(): Double {
        val active = activeJobs()
        if (active.isEmpty()) return 1.0
        val total = active.sumOf { it.framesTotal }
        if (total <= 0) return 0.0
        return active
            .sumOf { progressByJob[it.id]?.framesDone ?: it.framesDone }
            .toDouble() / total
    }

    fun applyProgress(progress: RenderProgress): RenderPanelState {
        val jobs =
            jobs.map { job ->
                if (job.id != progress.jobId) {
                    job
                } else {
                    job.copy(
                        status = RenderStatus.valueOf(progress.phase.name),
                        framesDone = progress.framesDone,
                        framesTotal = max(job.framesTotal, progress.framesTotal),
                        finishedAtMs = if (progress.isTerminal) progress.atMs else job.finishedAtMs,
                        errorCode = progress.errorCode ?: job.errorCode,
                    )
                }
            }
        return copy(jobs = jobs, progressByJob = progressByJob + (progress.jobId to progress))
    }

    fun outputFilename(
        project: String,
        video: String,
        dateIso: String,
        format: String,
    ): String {
        val raw =
            filenameTemplate
                .replace("{project}", project)
                .replace("{video}", video)
                .replace("{date}", dateIso)
        val safe = Slugs.fromName(raw.replace('.', '-'))
        return "$safe.$format"
    }

    fun etaText(
        jobId: String,
        locale: String = "es",
    ): String {
        val eta = progressByJob[jobId]?.etaMs ?: return if (locale.startsWith("es")) "calculando…" else "estimating…"
        return formatDuration(eta, locale)
    }

    companion object {
        fun formatDuration(
            ms: Long,
            locale: String = "es",
        ): String {
            val seconds = (ms + 999) / 1000
            val es = locale.startsWith("es")
            return when {
                seconds < 60 -> if (es) "${seconds}s restantes" else "${seconds}s left"
                seconds < 3600 ->
                    "${seconds / 60}m ${seconds % 60}s" +
                        if (es) " restantes" else " left"
                else ->
                    "${seconds / 3600}h ${(seconds % 3600) / 60}m" +
                        if (es) " restantes" else " left"
            }
        }

        fun formatBytes(
            bytes: Long,
            locale: String = "es",
        ): String {
            val units = listOf("B", "KB", "MB", "GB", "TB")
            var value = bytes.toDouble()
            var unit = 0
            while (value >= 1024 && unit < units.lastIndex) {
                value /= 1024
                unit++
            }
            val text =
                if (unit == 0) {
                    value.toLong().toString()
                } else {
                    "%.1f".format(java.util.Locale.US, value)
                }
            return text.let { if (locale.startsWith("es")) it.replace('.', ',') else it } +
                " " + units[unit]
        }
    }
}
