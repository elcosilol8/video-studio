package com.rotalex.videostudio.core.engine.encode

import com.rotalex.videostudio.core.engine.segments.FrameRate

/**
 * ffmpeg command construction as data (ideas 57/72): argument vectors,
 * never shell strings. Callers spawn processes; this layer guarantees the
 * argument order, GOP policy, color tagging and audio handling are the
 * ones the CAS identity claims.
 */

/** Audio side of an encode command. */
public sealed interface AudioPlan {
    /** No audio stream. */
    public data object None : AudioPlan

    /** AAC encode at a fixed bitrate from a second input. */
    public data class Aac(
        public val bitsPerSecond: Long,
        public val sampleRate: Int = 48000,
        public val channels: Int = 2,
    ) : AudioPlan {
        init {
            require(bitsPerSecond > 0L) { "audio bitrate must be positive" }
            require(sampleRate > 0 && channels in 1..8) { "bad audio format" }
        }
    }

    /** Stream-copy audio (segment concat / remux). */
    public data object Copy : AudioPlan

    /** ffmpeg audio arguments for input index [audioInputIndex]. */
    public fun ffmpegArguments(audioInputIndex: Int): List<String> =
        when (this) {
            None -> listOf("-an")
            Copy -> listOf("-map", "$audioInputIndex:a?", "-c:a", "copy")
            is Aac ->
                listOf(
                    "-map",
                    "$audioInputIndex:a",
                    "-c:a",
                    "aac",
                    "-b:a",
                    bitsPerSecond.toString(),
                    "-ar",
                    sampleRate.toString(),
                    "-ac",
                    channels.toString(),
                )
        }
}

/** A complete ffmpeg invocation as data. */
public data class FfmpegCommand(
    public val arguments: List<String>,
    public val stdinIsRawVideo: Boolean,
    public val outputName: String,
) {
    init {
        require(arguments.isNotEmpty() && arguments.first() == "ffmpeg") { "command must start with ffmpeg" }
        require(outputName.isNotBlank()) { "outputName required" }
    }

    /** Display form with conservative quoting; execution uses [arguments]. */
    public fun displayString(): String =
        arguments.joinToString(" ") { arg ->
            if (arg.any { it.isWhitespace() || it == '\'' || it == '"' }) "'" + arg.replace("'", "'\\''") + "'" else arg
        }
}

/** Command builders for the pipe, PNG and segment paths. */
public object FfmpegCommands {
    private fun base(): MutableList<String> = mutableListOf("ffmpeg", "-hide_banner", "-nostdin", "-y")

    /**
     * Rawvideo pipe encode: renderer writes frames to stdin, ffmpeg encodes
     * one segment (or a whole timeline) with exact GOP policy.
     */
    public fun rawVideoPipeEncode(
        pipe: RawVideoPipePlan,
        profile: EncodeProfile,
        color: ColorDescription,
        audio: AudioPlan,
        audioInputPath: String?,
        outputName: String,
        threads: Int = 0,
    ): FfmpegCommand {
        require(pipe.isExportLegal) { "drop-frames pipe is preview-only, not export" }
        require(profile.gopSize > 0) { "gopSize must be positive" }
        val args = base()
        args.addAll(pipe.ffmpegInputArguments())
        var audioIndex = -1
        if (audio !is AudioPlan.None && audioInputPath != null) {
            args.add("-i")
            args.add(audioInputPath)
            audioIndex = 1
        }
        args.add("-map")
        args.add("0:v")
        args.addAll(profile.ffmpegArguments())
        args.addAll(color.ffmpegArguments())
        if (threads > 0) {
            args.add("-threads")
            args.add(threads.toString())
        }
        if (audioIndex >= 0) {
            args.addAll(audio.ffmpegArguments(audioIndex))
        } else if (audio is AudioPlan.None) {
            args.add("-an")
        }
        args.add("-frames:v")
        args.add(pipe.totalFrames.toString())
        args.add("-movflags")
        args.add("+faststart")
        args.add(outputName)
        return FfmpegCommand(args, stdinIsRawVideo = true, outputName = outputName)
    }

    /** PNG-sequence encode: the fallback transport, same encode policy. */
    public fun pngSequenceEncode(
        framePattern: String,
        frameRate: FrameRate,
        profile: EncodeProfile,
        color: ColorDescription,
        audio: AudioPlan,
        audioInputPath: String?,
        outputName: String,
    ): FfmpegCommand {
        require(framePattern.isNotBlank()) { "framePattern required" }
        val args = base()
        args.add("-framerate")
        args.add(frameRate.numerator.toString() + "/" + frameRate.denominator)
        args.add("-i")
        args.add(framePattern)
        var audioIndex = -1
        if (audio !is AudioPlan.None && audioInputPath != null) {
            args.add("-i")
            args.add(audioInputPath)
            audioIndex = 1
        }
        args.add("-map")
        args.add("0:v")
        args.addAll(profile.ffmpegArguments())
        args.addAll(color.ffmpegArguments())
        if (audioIndex >= 0) {
            args.addAll(audio.ffmpegArguments(audioIndex))
        } else if (audio is AudioPlan.None) {
            args.add("-an")
        }
        args.add("-movflags")
        args.add("+faststart")
        args.add(outputName)
        return FfmpegCommand(args, stdinIsRawVideo = false, outputName = outputName)
    }

    /** Single-segment encode from a pipe, trimmed to the segment range. */
    public fun segmentPipeEncode(
        pipe: RawVideoPipePlan,
        profile: EncodeProfile,
        color: ColorDescription,
        outputName: String,
    ): FfmpegCommand = rawVideoPipeEncode(pipe, profile, color, AudioPlan.None, null, outputName)

    /** Probe command for verifying an encoded segment (ffprobe as data). */
    public fun probeArguments(path: String): List<String> {
        require(path.isNotBlank()) { "path required" }
        return listOf(
            "ffprobe",
            "-hide_banner",
            "-v",
            "error",
            "-select_streams",
            "v:0",
            "-show_entries",
            "stream=codec_name,profile,level,width,height,pix_fmt,r_frame_rate,color_primaries,color_transfer,color_space,color_range,nb_frames",
            "-show_entries",
            "format=duration,size",
            "-of",
            "json",
            path,
        )
    }

    /** Keyframe check command: first packet must be a keyframe. */
    public fun firstPacketProbeArguments(path: String): List<String> {
        require(path.isNotBlank()) { "path required" }
        return listOf(
            "ffprobe",
            "-hide_banner",
            "-v",
            "error",
            "-select_streams",
            "v:0",
            "-read_intervals",
            "%+#1",
            "-show_entries",
            "packet=flags,pts_time",
            "-of",
            "csv=p=0",
            path,
        )
    }
}
