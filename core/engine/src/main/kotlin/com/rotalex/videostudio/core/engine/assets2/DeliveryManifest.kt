package com.rotalex.videostudio.core.engine.assets2

/**
 * Adaptive delivery manifests (HLS master/media playlists and a DASH MPD
 * subset) generated deterministically from a planned ladder. The factory
 * renders variants; this file describes how players discover them.
 */

data class DeliveryVariant(
    val uri: String,
    val rung: LadderRung,
    val videoCodec: VideoCodec,
    val audioCodec: AudioCodec?,
    val audioGroupId: String? = null,
    val subtitleGroupId: String? = null,
) {
    /** RFC 6381 codec string for the video codec at this rung. */
    fun videoCodecString(): String =
        when (videoCodec) {
            VideoCodec.H264 -> h264CodecString(rung)
            VideoCodec.HEVC -> "hvc1.1.6.L${hevcLevel(rung)}.B0"
            VideoCodec.VP9 -> "vp09.00.${vp9Level(rung)}.08"
            VideoCodec.AV1 -> "av01.0.${av1Level(rung)}M.08"
            VideoCodec.VP8 -> "vp8"
            else -> videoCodec.id
        }

    fun audioCodecString(): String? =
        when (audioCodec) {
            AudioCodec.AAC -> "mp4a.40.2"
            AudioCodec.MP3 -> "mp4a.40.34"
            AudioCodec.OPUS -> "opus"
            AudioCodec.VORBIS -> "vorbis"
            AudioCodec.FLAC -> "fLaC"
            else -> audioCodec?.id
        }

    fun codecsAttribute(): String = listOfNotNull(videoCodecString(), audioCodecString()).joinToString(",")

    private fun h264CodecString(rung: LadderRung): String {
        // High profile, level by resolution/fps (ITU-T H.264 Table A-1, coarse).
        val macroblocks = (rung.dimensions.width / 16) * (rung.dimensions.height / 16)
        val level =
            when {
                macroblocks > 8704 -> "52" // >1080p -> 5.2
                macroblocks > 3600 -> "42" // 1080p -> 4.2
                macroblocks > 1620 -> "40" // 720p -> 4.0
                macroblocks > 920 -> "31"
                else -> "30"
            }
        return "avc1.6400$level"
    }

    private fun hevcLevel(rung: LadderRung): Int =
        when {
            rung.dimensions.height > 1080 -> 150 // 5.0
            rung.dimensions.height > 720 -> 123 // 4.1
            rung.dimensions.height > 540 -> 120 // 4.0
            else -> 93 // 3.1
        }

    private fun vp9Level(rung: LadderRung): String =
        when {
            rung.dimensions.height > 1080 -> "50"
            rung.dimensions.height > 720 -> "41"
            rung.dimensions.height > 480 -> "31"
            else -> "21"
        }

    private fun av1Level(rung: LadderRung): String =
        when {
            rung.dimensions.height > 1080 -> "08"
            rung.dimensions.height > 720 -> "05"
            rung.dimensions.height > 480 -> "04"
            else -> "03"
        }
}

data class AudioRendition(
    val uri: String,
    val groupId: String,
    val name: String,
    val language: String,
    val codec: AudioCodec,
    val bitrateBps: Long,
    val channels: Int,
    val isDefault: Boolean = false,
)

data class SubtitleRendition(
    val uri: String,
    val groupId: String,
    val name: String,
    val language: String,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
)

data class DeliveryManifest(
    val variants: List<DeliveryVariant>,
    val audioRenditions: List<AudioRendition> = emptyList(),
    val subtitleRenditions: List<SubtitleRendition> = emptyList(),
    val segmentDurationMs: Long = 6000,
    val durationMs: Long = 0,
    val isLive: Boolean = false,
) {
    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (variants.isEmpty()) issues.error("manifest.empty", "variants", "no variants")
        val uris =
            variants.map { it.uri } + audioRenditions.map { it.uri } +
                subtitleRenditions.map { it.uri }
        if (uris.size != uris.toSet().size) {
            issues.error("manifest.uri.duplicate", "variants", "duplicate URIs")
        }
        for (variant in variants) {
            if (variant.uri.isBlank()) {
                issues.error("manifest.uri.blank", "variants", "blank variant URI")
            }
            if (variant.audioGroupId != null &&
                audioRenditions.none { it.groupId == variant.audioGroupId }
            ) {
                issues.error(
                    "manifest.audio.group",
                    "variants",
                    "audio group ${variant.audioGroupId} has no renditions",
                )
            }
            if (variant.subtitleGroupId != null &&
                subtitleRenditions.none { it.groupId == variant.subtitleGroupId }
            ) {
                issues.error(
                    "manifest.subtitle.group",
                    "variants",
                    "subtitle group ${variant.subtitleGroupId} has no renditions",
                )
            }
        }
        val bitrates = variants.map { it.rung.totalBitrateBps }
        if (bitrates != bitrates.sortedDescending()) {
            issues.warning(
                "manifest.order",
                "variants",
                "variants are not sorted by descending bitrate",
            )
        }
        if (segmentDurationMs <= 0) {
            issues.error("manifest.segment", "segmentDurationMs", "must be positive")
        }
        return issues.build()
    }

    /** HLS master playlist (RFC 8216 subset). */
    fun toHlsMasterPlaylist(): String {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        sb.append("#EXT-X-VERSION:7\n")
        sb.append("#EXT-X-INDEPENDENT-SEGMENTS\n")
        for (audio in audioRenditions) {
            sb
                .append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"")
                .append(audio.groupId)
                .append("\",NAME=\"")
                .append(audio.name)
                .append("\",LANGUAGE=\"")
                .append(audio.language)
                .append("\",DEFAULT=")
                .append(if (audio.isDefault) "YES" else "NO")
                .append(",AUTOSELECT=YES,CHANNELS=\"")
                .append(audio.channels)
                .append("\",URI=\"")
                .append(audio.uri)
                .append("\"\n")
        }
        for (subtitle in subtitleRenditions) {
            sb
                .append("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"")
                .append(subtitle.groupId)
                .append("\",NAME=\"")
                .append(subtitle.name)
                .append("\",LANGUAGE=\"")
                .append(subtitle.language)
                .append("\",DEFAULT=")
                .append(if (subtitle.isDefault) "YES" else "NO")
                .append(",AUTOSELECT=YES,FORCED=")
                .append(if (subtitle.isForced) "YES" else "NO")
                .append(",URI=\"")
                .append(subtitle.uri)
                .append("\"\n")
        }
        for (variant in variants) {
            sb
                .append("#EXT-X-STREAM-INF:BANDWIDTH=")
                .append(variant.rung.totalBitrateBps)
                .append(",AVERAGE-BANDWIDTH=")
                .append((variant.rung.totalBitrateBps * 0.92).toLong())
                .append(",CODECS=\"")
                .append(variant.codecsAttribute())
                .append('"')
                .append(",RESOLUTION=")
                .append(variant.rung.dimensions.width)
                .append('x')
                .append(variant.rung.dimensions.height)
                .append(",FRAME-RATE=")
                .append(String.format(java.util.Locale.US, "%.3f", variant.rung.frameRate.value))
            if (variant.audioGroupId != null) {
                sb.append(",AUDIO=\"").append(variant.audioGroupId).append('"')
            }
            if (variant.subtitleGroupId != null) {
                sb.append(",SUBTITLES=\"").append(variant.subtitleGroupId).append('"')
            }
            sb.append('\n').append(variant.uri).append('\n')
        }
        return sb.toString()
    }

    /**
     * HLS media playlist for one variant using a segment URI template
     * containing `{index}` (zero-padded to 5 digits when `{index:05d}`).
     */
    fun toHlsMediaPlaylist(segmentUriTemplate: String): String {
        val segmentCount = SegmentPlanner.segmentCount(durationMs, segmentDurationMs)
        val targetDuration = (segmentDurationMs + 999) / 1000
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        sb.append("#EXT-X-VERSION:7\n")
        sb.append("#EXT-X-TARGETDURATION:").append(targetDuration).append('\n')
        sb.append("#EXT-X-MEDIA-SEQUENCE:0\n")
        sb.append("#EXT-X-PLAYLIST-TYPE:").append(if (isLive) "EVENT" else "VOD").append('\n')
        var remaining = durationMs
        for (index in 0 until segmentCount) {
            val thisDuration = minOf(segmentDurationMs, remaining)
            sb
                .append("#EXTINF:")
                .append(String.format(java.util.Locale.US, "%.3f", thisDuration / 1000.0))
                .append(",\n")
            sb
                .append(
                    segmentUriTemplate
                        .replace("{index:05d}", index.toString().padStart(5, '0'))
                        .replace("{index}", index.toString()),
                ).append('\n')
            remaining -= thisDuration
        }
        if (!isLive) sb.append("#EXT-X-ENDLIST\n")
        return sb.toString()
    }

    /** DASH MPD (ISO 23009-1 subset, static profile). */
    fun toDashMpd(): String {
        val sb = StringBuilder()
        val durationIso = iso8601Duration(durationMs)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" ")
        sb.append("type=\"").append(if (isLive) "dynamic" else "static").append("\" ")
        sb.append("mediaPresentationDuration=\"").append(durationIso).append("\" ")
        sb.append("minBufferTime=\"PT2S\" ")
        sb.append("profiles=\"urn:mpeg:dash:profile:isoff-live:2011\">\n")
        sb.append("  <Period duration=\"").append(durationIso).append("\">\n")
        // Video adaptation set
        val firstVideo = variants.firstOrNull()
        if (firstVideo != null) {
            sb.append("    <AdaptationSet mimeType=\"video/mp4\" segmentAlignment=\"true\" ")
            sb.append("maxWidth=\"").append(variants.maxOf { it.rung.dimensions.width })
            sb.append("\" maxHeight=\"").append(variants.maxOf { it.rung.dimensions.height })
            sb.append("\" maxFrameRate=\"").append(firstVideo.rung.frameRate).append("\">\n")
            sb
                .append("      <SegmentTemplate timescale=\"1000\" duration=\"")
                .append(segmentDurationMs)
                .append("\" media=\"\$RepresentationID\$/seg-\$Number%05d\$.m4s\" ")
                .append("initialization=\"\$RepresentationID\$/init.mp4\" startNumber=\"0\"/>\n")
            for ((index, variant) in variants.withIndex()) {
                sb
                    .append("      <Representation id=\"v")
                    .append(index)
                    .append("\" codecs=\"")
                    .append(variant.videoCodecString())
                    .append("\" bandwidth=\"")
                    .append(variant.rung.videoBitrateBps)
                    .append("\" width=\"")
                    .append(variant.rung.dimensions.width)
                    .append("\" height=\"")
                    .append(variant.rung.dimensions.height)
                    .append("\" frameRate=\"")
                    .append(variant.rung.frameRate)
                    .append("\"/>\n")
            }
            sb.append("    </AdaptationSet>\n")
        }
        for (audio in audioRenditions) {
            sb
                .append("    <AdaptationSet mimeType=\"audio/mp4\" lang=\"")
                .append(audio.language)
                .append("\" segmentAlignment=\"true\">\n")
            sb
                .append("      <SegmentTemplate timescale=\"1000\" duration=\"")
                .append(segmentDurationMs)
                .append("\" media=\"audio-")
                .append(audio.language)
                .append("/seg-\$Number%05d\$.m4s\" initialization=\"audio-")
                .append(audio.language)
                .append("/init.mp4\" startNumber=\"0\"/>\n")
            sb
                .append("      <Representation id=\"a-")
                .append(audio.language)
                .append("\" codecs=\"")
                .append(audioCodecString(audio.codec))
                .append("\" bandwidth=\"")
                .append(audio.bitrateBps)
                .append("\" audioSamplingRate=\"48000\">\n")
            sb
                .append("        <AudioChannelConfiguration ")
                .append("schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" ")
                .append("value=\"")
                .append(audio.channels)
                .append("\"/>\n")
            sb.append("      </Representation>\n")
            sb.append("    </AdaptationSet>\n")
        }
        for (subtitle in subtitleRenditions) {
            sb
                .append("    <AdaptationSet mimeType=\"text/vtt\" lang=\"")
                .append(subtitle.language)
                .append("\">\n")
            sb
                .append("      <Representation id=\"s-")
                .append(subtitle.language)
                .append("\" bandwidth=\"2000\">\n")
            sb.append("        <BaseURL>").append(subtitle.uri).append("</BaseURL>\n")
            sb.append("      </Representation>\n")
            sb.append("    </AdaptationSet>\n")
        }
        sb.append("  </Period>\n")
        sb.append("</MPD>\n")
        return sb.toString()
    }

    private fun audioCodecString(codec: AudioCodec): String =
        when (codec) {
            AudioCodec.AAC -> "mp4a.40.2"
            AudioCodec.MP3 -> "mp4a.40.34"
            AudioCodec.OPUS -> "opus"
            else -> codec.id
        }

    companion object {
        /** ISO-8601 duration, e.g. `PT1H2M3.500S`. */
        fun iso8601Duration(durationMs: Long): String {
            if (durationMs <= 0) return "PT0S"
            val hours = durationMs / 3_600_000
            val minutes = (durationMs / 60_000) % 60
            val seconds = (durationMs % 60_000) / 1000.0
            val sb = StringBuilder("PT")
            if (hours > 0) sb.append(hours).append('H')
            if (minutes > 0) sb.append(minutes).append('M')
            if (seconds > 0 || (hours == 0L && minutes == 0L)) {
                if (seconds == seconds.toLong().toDouble()) {
                    sb.append(seconds.toLong()).append('S')
                } else {
                    val secondsText =
                        String
                            .format(java.util.Locale.US, "%.3f", seconds)
                            .trimEnd('0')
                            .trimEnd('.')
                    sb.append(secondsText).append('S')
                }
            }
            return sb.toString()
        }

        /**
         * Builds a manifest from a transcode plan's transcode variants,
         * deriving playlist URIs from variant ids.
         */
        fun fromPlan(
            plan: TranscodePlan,
            durationMs: Long,
            baseUri: String = "",
            audioRenditions: List<AudioRendition> = emptyList(),
            subtitleRenditions: List<SubtitleRendition> = emptyList(),
        ): DeliveryManifest {
            val variants =
                plan.variants
                    .filter { it.kind == VariantKind.TRANSCODE && it.dimensions != null }
                    .map { variant ->
                        DeliveryVariant(
                            uri = baseUri + variant.id + "/playlist.m3u8",
                            rung =
                                LadderRung(
                                    dimensions = variant.dimensions!!,
                                    videoBitrateBps = variant.videoBitrateBps ?: 0,
                                    audioBitrateBps = variant.audioBitrateBps ?: 0,
                                    frameRate = variant.frameRate ?: Rational.FPS_30,
                                ),
                            videoCodec = variant.videoCodec ?: VideoCodec.H264,
                            audioCodec = variant.audioCodec,
                            audioGroupId =
                                if (audioRenditions.isNotEmpty()) {
                                    audioRenditions.first().groupId
                                } else {
                                    null
                                },
                            subtitleGroupId =
                                if (subtitleRenditions.isNotEmpty()) {
                                    subtitleRenditions.first().groupId
                                } else {
                                    null
                                },
                        )
                    }.sortedByDescending { it.rung.totalBitrateBps }
            return DeliveryManifest(
                variants = variants,
                audioRenditions = audioRenditions,
                subtitleRenditions = subtitleRenditions,
                durationMs = durationMs,
            )
        }
    }
}
