package com.rotalex.videostudio.core.engine.encode

/**
 * Pixel format catalog (idea 57): the formats a rawvideo pipe can carry,
 * with exact bits-per-pixel so frame size and bandwidth math never guesses.
 * Values follow ffmpeg pix_fmt definitions; planar 10/12-bit formats store
 * samples in 16-bit words, which the effective bpp already reflects for
 * the packed pipe layout used here (tight rows, no stride padding).
 */

/** One rawvideo pixel format. */
public data class PixelFormat(
    public val ffmpegName: String,
    public val bitsPerPixel: Int,
    public val planes: Int,
    public val chromaSubsampling: String,
    public val hasAlpha: Boolean,
) {
    init {
        require(ffmpegName.isNotBlank()) { "ffmpegName required" }
        require(bitsPerPixel > 0) { "bitsPerPixel must be positive" }
        require(planes in 1..4) { "planes must be in 1..4" }
    }

    /** Bytes per pixel as a double (12 bpp = 1.5). */
    public val bytesPerPixel: Double get() = bitsPerPixel / 8.0

    /** True for 4:2:0 formats: width and height must be even. */
    public val requiresEvenDimensions: Boolean get() = chromaSubsampling == "4:2:0" || chromaSubsampling == "4:2:2"

    /** Tight frame size in bytes for [width]x[height], no stride padding. */
    public fun frameBytes(
        width: Int,
        height: Int,
    ): Long {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        if (requiresEvenDimensions) {
            require(width % 2 == 0 && height % 2 == 0) { "$ffmpegName requires even dimensions, got ${width}x$height" }
        }
        val bits = width.toLong() * height.toLong() * bitsPerPixel.toLong()
        return (bits + 7L) / 8L
    }

    /** Row stride in bytes for the primary plane under tight packing. */
    public fun rowBytes(width: Int): Long {
        require(width > 0) { "width must be positive" }
        return (width.toLong() * bitsPerPixel.toLong() + 7L) / 8L / planes.coerceAtLeast(1)
    }
}

/** Catalog lookup by ffmpeg name. */
public object PixelFormats {
    public val YUV420P: PixelFormat = PixelFormat("yuv420p", 12, 3, "4:2:0", false)
    public val YUVJ420P: PixelFormat = PixelFormat("yuvj420p", 12, 3, "4:2:0", false)
    public val YUV422P: PixelFormat = PixelFormat("yuv422p", 16, 3, "4:2:2", false)
    public val YUV444P: PixelFormat = PixelFormat("yuv444p", 24, 3, "4:4:4", false)
    public val YUV410P: PixelFormat = PixelFormat("yuv410p", 9, 3, "4:1:0", false)
    public val YUV411P: PixelFormat = PixelFormat("yuv411p", 12, 3, "4:1:1", false)
    public val GRAY: PixelFormat = PixelFormat("gray", 8, 1, "mono", false)
    public val GRAY16LE: PixelFormat = PixelFormat("gray16le", 16, 1, "mono", false)
    public val GRAY16BE: PixelFormat = PixelFormat("gray16be", 16, 1, "mono", false)
    public val YUV420P10LE: PixelFormat = PixelFormat("yuv420p10le", 15, 3, "4:2:0", false)
    public val YUV422P10LE: PixelFormat = PixelFormat("yuv422p10le", 20, 3, "4:2:2", false)
    public val YUV444P10LE: PixelFormat = PixelFormat("yuv444p10le", 30, 3, "4:4:4", false)
    public val YUV420P12LE: PixelFormat = PixelFormat("yuv420p12le", 18, 3, "4:2:0", false)
    public val YUV422P12LE: PixelFormat = PixelFormat("yuv422p12le", 24, 3, "4:2:2", false)
    public val YUV444P12LE: PixelFormat = PixelFormat("yuv444p12le", 36, 3, "4:4:4", false)
    public val NV12: PixelFormat = PixelFormat("nv12", 12, 2, "4:2:0", false)
    public val NV21: PixelFormat = PixelFormat("nv21", 12, 2, "4:2:0", false)
    public val NV16: PixelFormat = PixelFormat("nv16", 16, 2, "4:2:2", false)
    public val NV24: PixelFormat = PixelFormat("nv24", 24, 2, "4:4:4", false)
    public val P010LE: PixelFormat = PixelFormat("p010le", 15, 2, "4:2:0", false)
    public val P016LE: PixelFormat = PixelFormat("p016le", 24, 2, "4:2:0", false)
    public val RGB24: PixelFormat = PixelFormat("rgb24", 24, 1, "rgb", false)
    public val BGR24: PixelFormat = PixelFormat("bgr24", 24, 1, "rgb", false)
    public val RGBA: PixelFormat = PixelFormat("rgba", 32, 1, "rgb", true)
    public val BGRA: PixelFormat = PixelFormat("bgra", 32, 1, "rgb", true)
    public val ARGB: PixelFormat = PixelFormat("argb", 32, 1, "rgb", true)
    public val ABGR: PixelFormat = PixelFormat("abgr", 32, 1, "rgb", true)
    public val RGB48LE: PixelFormat = PixelFormat("rgb48le", 48, 1, "rgb", false)
    public val RGBA64LE: PixelFormat = PixelFormat("rgba64le", 64, 1, "rgb", true)
    public val GBRP: PixelFormat = PixelFormat("gbrp", 24, 3, "rgb", false)
    public val GBRP10LE: PixelFormat = PixelFormat("gbrp10le", 30, 3, "rgb", false)
    public val GBRP12LE: PixelFormat = PixelFormat("gbrp12le", 36, 3, "rgb", false)
    public val GBRAP: PixelFormat = PixelFormat("gbrap", 32, 4, "rgb", true)
    public val YUV420P16LE: PixelFormat = PixelFormat("yuv420p16le", 24, 3, "4:2:0", false)
    public val YUV422P16LE: PixelFormat = PixelFormat("yuv422p16le", 32, 3, "4:2:2", false)
    public val YUV444P16LE: PixelFormat = PixelFormat("yuv444p16le", 48, 3, "4:4:4", false)
    public val YUVA420P: PixelFormat = PixelFormat("yuva420p", 20, 4, "4:2:0", true)
    public val YUVA422P: PixelFormat = PixelFormat("yuva422p", 24, 4, "4:2:2", true)
    public val YUVA444P: PixelFormat = PixelFormat("yuva444p", 32, 4, "4:4:4", true)
    public val RGB565LE: PixelFormat = PixelFormat("rgb565le", 16, 1, "rgb", false)
    public val BGR565LE: PixelFormat = PixelFormat("bgr565le", 16, 1, "rgb", false)
    public val RGB555LE: PixelFormat = PixelFormat("rgb555le", 16, 1, "rgb", false)
    public val YUYV422: PixelFormat = PixelFormat("yuyv422", 16, 1, "4:2:2", false)
    public val UYVY422: PixelFormat = PixelFormat("uyvy422", 16, 1, "4:2:2", false)
    public val YVYU422: PixelFormat = PixelFormat("yvyu422", 16, 1, "4:2:2", false)
    public val PAL8: PixelFormat = PixelFormat("pal8", 8, 1, "paletted", false)
    public val MONOW: PixelFormat = PixelFormat("monow", 1, 1, "mono", false)
    public val MONOB: PixelFormat = PixelFormat("monob", 1, 1, "mono", false)

    /** Every catalogued format, declaration order. */
    public val ALL: List<PixelFormat> =
        listOf(
            YUV420P,
            YUVJ420P,
            YUV422P,
            YUV444P,
            YUV410P,
            YUV411P,
            GRAY,
            GRAY16LE,
            GRAY16BE,
            YUV420P10LE,
            YUV422P10LE,
            YUV444P10LE,
            YUV420P12LE,
            YUV422P12LE,
            YUV444P12LE,
            NV12,
            NV21,
            NV16,
            NV24,
            P010LE,
            P016LE,
            RGB24,
            BGR24,
            RGBA,
            BGRA,
            ARGB,
            ABGR,
            RGB48LE,
            RGBA64LE,
            GBRP,
            GBRP10LE,
            GBRP12LE,
            GBRAP,
            YUV420P16LE,
            YUV422P16LE,
            YUV444P16LE,
            YUVA420P,
            YUVA422P,
            YUVA444P,
            RGB565LE,
            BGR565LE,
            RGB555LE,
            YUYV422,
            UYVY422,
            YVYU422,
            PAL8,
            MONOW,
            MONOB,
        )
    private val byName: Map<String, PixelFormat> = ALL.associateBy { it.ffmpegName }

    /** Format by ffmpeg name, or null when unknown. */
    public fun byName(name: String): PixelFormat? = byName[name.lowercase()]

    /** Format by ffmpeg name; throws with the known set size on unknown input. */
    public fun require(name: String): PixelFormat =
        byName(name) ?: throw IllegalArgumentException("unknown pixel format: $name (${ALL.size} catalogued)")

    /** Formats with alpha, for overlay/alpha-matte pipes. */
    public fun withAlpha(): List<PixelFormat> = ALL.filter { it.hasAlpha }

    /** Formats at or below [maxBitsPerPixel], cheapest first. */
    public fun atMostBitsPerPixel(maxBitsPerPixel: Int): List<PixelFormat> =
        ALL.filter { it.bitsPerPixel <= maxBitsPerPixel }.sortedBy { it.bitsPerPixel }

    /**
     * Cheapest format preserving the requested chroma and alpha. This is the
     * pipe-format choice rule: never pipe RGBA when the encoder wants
     * yuv420p and alpha is already composited.
     */
    public fun cheapest(
        chromaSubsampling: String,
        needsAlpha: Boolean,
    ): PixelFormat? =
        ALL
            .filter { it.chromaSubsampling == chromaSubsampling && it.hasAlpha == needsAlpha }
            .minByOrNull { it.bitsPerPixel }
}
