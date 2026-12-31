package com.rotalex.videostudio.core.engine.web

import kotlin.math.max

/** Effects stack, audio mixer, text and color panels (#91). */
data class EffectStackState(
    val clipId: String,
    val effects: List<AppliedEffect> = emptyList(),
    val selectedIndex: Int? = null,
) {
    fun add(effectId: String): EffectStackState {
        val applied = EffectCatalog.appliedDefaults(effectId) ?: return this
        return copy(effects = effects + applied, selectedIndex = effects.size)
    }

    fun remove(index: Int): EffectStackState =
        if (index !in effects.indices) {
            this
        } else {
            copy(
                effects = effects.filterIndexed { i, _ -> i != index },
                selectedIndex = null,
            )
        }

    fun move(
        from: Int,
        to: Int,
    ): EffectStackState {
        if (from !in effects.indices || to !in effects.indices) return this
        val list = effects.toMutableList()
        val item = list.removeAt(from)
        list.add(to, item)
        return copy(effects = list, selectedIndex = to)
    }

    fun toggle(index: Int): EffectStackState =
        copy(
            effects =
                effects.mapIndexed { i, e ->
                    if (i == index) e.copy(enabled = !e.enabled) else e
                },
        )

    fun setParam(
        index: Int,
        param: String,
        value: Double,
    ): EffectStackState {
        val effect = effects.getOrNull(index) ?: return this
        val def = EffectCatalog.byId(effect.effectId) ?: return this
        val schema = def.params.firstOrNull { it.name == param } ?: return this
        val updated = effect.copy(values = effect.values + (param to schema.clamp(value)))
        return copy(effects = effects.mapIndexed { i, e -> if (i == index) updated else e })
    }

    fun setMix(
        index: Int,
        mix: Double,
    ): EffectStackState =
        copy(
            effects =
                effects.mapIndexed { i, e ->
                    if (i == index) e.copy(mix = mix.coerceIn(0.0, 1.0)) else e
                },
        )

    fun duplicate(index: Int): EffectStackState {
        val effect = effects.getOrNull(index) ?: return this
        val list = effects.toMutableList()
        list.add(index + 1, effect.copy())
        return copy(effects = list, selectedIndex = index + 1)
    }

    fun enabledEffects(): List<AppliedEffect> = effects.filter { it.enabled }

    fun toJson() =
        jsonObj {
            "clipId" to clipId
            "effects" to jsonArr(effects.map { it.toJson() })
        }
}

data class MixerChannel(
    val trackId: String,
    val name: String,
    val volumeDb: Double = 0.0,
    val pan: Double = 0.0,
    val muted: Boolean = false,
    val solo: Boolean = false,
    val peakDb: Double = -120.0,
)

data class MixerState(
    val channels: List<MixerChannel> = emptyList(),
    val masterDb: Double = 0.0,
    val masterMuted: Boolean = false,
) {
    fun update(
        trackId: String,
        transform: (MixerChannel) -> MixerChannel,
    ): MixerState = copy(channels = channels.map { if (it.trackId == trackId) transform(it) else it })

    fun audibleChannels(): List<MixerChannel> {
        if (masterMuted) return emptyList()
        val solos = channels.filter { it.solo }
        return (if (solos.isNotEmpty()) solos else channels).filter { !it.muted }
    }

    /** Stereo gains for a channel: constant-power pan law. */
    fun gains(channel: MixerChannel): Pair<Double, Double> {
        if (channel !in audibleChannels()) return 0.0 to 0.0
        val linear = Waveform.fromDb(channel.volumeDb + masterDb)
        val angle = (channel.pan.coerceIn(-1.0, 1.0) + 1) * Math.PI / 4
        return linear * kotlin.math.cos(angle) to linear * kotlin.math.sin(angle)
    }

    fun estimatedPeakDb(): Double {
        val sum = audibleChannels().sumOf { Waveform.fromDb(it.peakDb + it.volumeDb) }
        return Waveform.toDb(sum) + masterDb
    }

    fun clippingRisk(): Boolean = estimatedPeakDb() > -0.3

    companion object {
        fun fromDocument(doc: TimelineDocument): MixerState =
            MixerState(
                doc.tracks.filter { it.kind == TrackKind.AUDIO }.map { track ->
                    MixerChannel(track.id, track.name, muted = track.muted, solo = track.solo)
                },
            )
    }
}

data class TextPanelState(
    val text: String = "",
    val styleId: String = "subtitle-clean",
    val fontId: String = "inter",
    val fontSizePx: Int = 48,
    val fontWeight: Int = 600,
    val color: String = "#FFFFFF",
    val background: String? = "#000000",
    val align: String = "center",
    val lineHeight: Double = 1.2,
    val letterSpacingPx: Double = 0.0,
    val uppercase: Boolean = false,
) {
    fun applyStyle(styleId: String): TextPanelState {
        val style = FontCatalog.textStyle(styleId) ?: return this
        return copy(
            styleId = styleId,
            fontId = style.fontId,
            fontSizePx = style.fontSizePx,
            fontWeight = style.fontWeight,
            color = style.color,
            background = style.background,
            align = style.align,
        )
    }

    fun displayText(): String = if (uppercase) text.uppercase() else text

    fun estimatedLines(
        canvasWidthPx: Int,
        paddingPx: Int = 64,
    ): Int {
        if (text.isBlank()) return 0
        val avgCharWidth = fontSizePx * 0.52 + letterSpacingPx
        val charsPerLine = max(1, ((canvasWidthPx - paddingPx) / avgCharWidth).toInt())
        return text.split('\n').sumOf { line ->
            max(1, (line.length + charsPerLine - 1) / charsPerLine)
        }
    }

    fun estimatedHeightPx(canvasWidthPx: Int): Int = (estimatedLines(canvasWidthPx) * fontSizePx * lineHeight).toInt()

    fun fitsCanvas(
        canvasWidthPx: Int,
        canvasHeightPx: Int,
        maxHeightFraction: Double = 0.4,
    ): Boolean = estimatedHeightPx(canvasWidthPx) <= canvasHeightPx * maxHeightFraction

    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (FontCatalog.font(fontId) == null) issues += "unknown font"
        if (fontSizePx !in 8..400) issues += "font size out of range"
        if (Rgba.parse(color) == null) issues += "invalid color"
        if (align !in setOf("left", "center", "right", "justify")) issues += "invalid align"
        return issues
    }
}

data class ColorGradeState(
    val exposure: Double = 0.0,
    val contrast: Double = 0.0,
    val highlights: Double = 0.0,
    val shadows: Double = 0.0,
    val whites: Double = 0.0,
    val blacks: Double = 0.0,
    val temperature: Double = 0.0,
    val tint: Double = 0.0,
    val vibrance: Double = 0.0,
    val saturation: Double = 0.0,
    val lutId: String? = null,
    val lutIntensity: Double = 100.0,
) {
    fun isNeutral(): Boolean =
        listOf(
            exposure,
            contrast,
            highlights,
            shadows,
            whites,
            blacks,
            temperature,
            tint,
            vibrance,
            saturation,
        ).all { it == 0.0 } &&
            lutId == null

    /** Applies the grade to one pixel (preview approximation; engine does final). */
    fun applyToPixel(pixel: Rgba): Rgba {
        if (isNeutral()) return pixel

        fun channel(
            value: Int,
            isRed: Boolean,
            isBlue: Boolean,
        ): Int {
            var v = value / 255.0
            v *= Math.pow(2.0, exposure / 50.0)
            v = (v - 0.5) * (1 + contrast / 100.0) + 0.5
            val luma = v
            if (luma > 0.5) {
                v += highlights / 400.0 * (luma - 0.5) * 2
            } else {
                v += shadows / 400.0 * (0.5 - luma) * 2
            }
            v += whites / 1000.0
            v += blacks / 1000.0
            if (isRed) v += temperature / 500.0
            if (isBlue) v -= temperature / 500.0
            return Math.round(v.coerceIn(0.0, 1.0) * 255).toInt()
        }
        var r = channel(pixel.r, true, false)
        var g = channel(pixel.g, false, false)
        var b = channel(pixel.b, false, true)
        val gray = (0.2126 * r + 0.7152 * g + 0.0722 * b)
        val satFactor = 1 + (saturation + vibrance / 2) / 100.0
        r = (gray + (r - gray) * satFactor).toInt().coerceIn(0, 255)
        g = (gray + (g - gray) * satFactor).toInt().coerceIn(0, 255)
        b = (gray + (b - gray) * satFactor).toInt().coerceIn(0, 255)
        return Rgba(r, g, b, pixel.a)
    }

    fun toEffectValues(): Map<String, Double> =
        mapOf(
            "brightness" to exposure,
            "contrast" to contrast,
            "saturation" to saturation,
            "temperature" to temperature,
        )

    companion object {
        val PRESETS =
            mapOf(
                "neutral" to ColorGradeState(),
                "warm" to ColorGradeState(temperature = 25.0, vibrance = 15.0, contrast = 8.0),
                "cool" to ColorGradeState(temperature = -25.0, saturation = -5.0, contrast = 10.0),
                "vivid" to ColorGradeState(saturation = 30.0, vibrance = 25.0, contrast = 15.0),
                "muted" to ColorGradeState(saturation = -35.0, contrast = -10.0, blacks = 15.0),
                "noir" to ColorGradeState(saturation = -100.0, contrast = 35.0, blacks = -20.0),
            )
    }
}

data class BatchRenderState(
    val videoIds: List<String> = emptyList(),
    val presetId: String = "reels-1080x1920",
    val staggerMinutes: Int = 0,
) {
    fun validate(videos: List<VideoDto>): List<String> {
        val issues = mutableListOf<String>()
        if (videoIds.isEmpty()) issues += "no videos selected"
        if (videoIds.size > 50) issues += "at most 50 videos per batch"
        val preset = ExportPresets.byId(presetId)
        if (preset == null) {
            issues += "unknown preset"
        } else {
            videos.filter { it.id in videoIds }.forEach { video ->
                preset.validate(video).forEach { issues += "${video.title}: $it" }
            }
        }
        return issues
    }

    fun estimatedTotalMs(
        videos: List<VideoDto>,
        renderSpeedFactor: Double = 2.0,
    ): Long =
        videos.filter { it.id in videoIds }.sumOf {
            (it.durationMs * renderSpeedFactor).toLong()
        }

    fun scheduleTimes(startMs: Long): List<Long> = videoIds.indices.map { startMs + it * staggerMinutes * 60_000L }
}
