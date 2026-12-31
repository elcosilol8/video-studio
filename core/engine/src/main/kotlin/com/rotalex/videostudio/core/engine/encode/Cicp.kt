package com.rotalex.videostudio.core.engine.encode

/**
 * CICP color description (idea 72): ITU-T H.273 code points carried as data
 * through planning, ffmpeg arguments and CAS identity, so a segment can
 * never silently change color interpretation between encode and concat.
 * Unspecified (2) is representable but flagged: exports should be explicit.
 */

/** One H.273 code point. */
public data class CicpValue(
    public val code: Int,
    public val name: String,
) {
    init {
        require(code in 0..255) { "CICP code is a byte" }
        require(name.isNotBlank()) { "name required" }
    }

    /** True for the unspecified code point (2). */
    public val isUnspecified: Boolean get() = code == 2
}

/** Color primaries code points (H.273 Table 2). */
public object CicpPrimaries {
    public val RESERVED: CicpValue = CicpValue(0, "Reserved")
    public val BT709: CicpValue = CicpValue(1, "BT709")
    public val UNSPECIFIED: CicpValue = CicpValue(2, "Unspecified")
    public val BT470M: CicpValue = CicpValue(4, "BT470M")
    public val BT470BG: CicpValue = CicpValue(5, "BT470BG")
    public val SMPTE170M: CicpValue = CicpValue(6, "SMPTE170M")
    public val SMPTE240M: CicpValue = CicpValue(7, "SMPTE240M")
    public val FILM: CicpValue = CicpValue(8, "Film")
    public val BT2020: CicpValue = CicpValue(9, "BT2020")
    public val SMPTE428: CicpValue = CicpValue(10, "SMPTE428")
    public val SMPTE431: CicpValue = CicpValue(11, "SMPTE431")
    public val SMPTE432: CicpValue = CicpValue(12, "SMPTE432")
    public val EBU3213: CicpValue = CicpValue(22, "EBU3213")

    /** All catalogued primaries. */
    public val ALL: List<CicpValue> =
        listOf(
            RESERVED,
            BT709,
            UNSPECIFIED,
            BT470M,
            BT470BG,
            SMPTE170M,
            SMPTE240M,
            FILM,
            BT2020,
            SMPTE428,
            SMPTE431,
            SMPTE432,
            EBU3213,
        )

    /** Lookup by code, null when uncatalogued. */
    public fun byCode(code: Int): CicpValue? = ALL.firstOrNull { it.code == code }
}

/** Transfer characteristics code points (H.273 Table 3). */
public object CicpTransfer {
    public val RESERVED: CicpValue = CicpValue(0, "Reserved")
    public val BT709: CicpValue = CicpValue(1, "BT709")
    public val UNSPECIFIED: CicpValue = CicpValue(2, "Unspecified")
    public val GAMMA22: CicpValue = CicpValue(4, "Gamma22")
    public val GAMMA28: CicpValue = CicpValue(5, "Gamma28")
    public val SMPTE170M: CicpValue = CicpValue(6, "SMPTE170M")
    public val SMPTE240M: CicpValue = CicpValue(7, "SMPTE240M")
    public val LINEAR: CicpValue = CicpValue(8, "Linear")
    public val LOG100: CicpValue = CicpValue(9, "Log100")
    public val LOG316: CicpValue = CicpValue(10, "Log316")
    public val IEC61966_2_4: CicpValue = CicpValue(11, "IEC61966_2_4")
    public val BT1361: CicpValue = CicpValue(12, "BT1361")
    public val IEC61966_2_1_SRGB: CicpValue = CicpValue(13, "IEC61966_2_1_sRGB")
    public val BT2020_10BIT: CicpValue = CicpValue(14, "BT2020_10bit")
    public val BT2020_12BIT: CicpValue = CicpValue(15, "BT2020_12bit")
    public val SMPTE2084_PQ: CicpValue = CicpValue(16, "SMPTE2084_PQ")
    public val SMPTE428: CicpValue = CicpValue(17, "SMPTE428")
    public val ARIB_STD_B67_HLG: CicpValue = CicpValue(18, "ARIB_STD_B67_HLG")

    /** All catalogued transfer functions. */
    public val ALL: List<CicpValue> =
        listOf(
            RESERVED,
            BT709,
            UNSPECIFIED,
            GAMMA22,
            GAMMA28,
            SMPTE170M,
            SMPTE240M,
            LINEAR,
            LOG100,
            LOG316,
            IEC61966_2_4,
            BT1361,
            IEC61966_2_1_SRGB,
            BT2020_10BIT,
            BT2020_12BIT,
            SMPTE2084_PQ,
            SMPTE428,
            ARIB_STD_B67_HLG,
        )

    /** Lookup by code, null when uncatalogued. */
    public fun byCode(code: Int): CicpValue? = ALL.firstOrNull { it.code == code }

    /** True for PQ/HLG HDR transfer functions. */
    public fun isHdr(value: CicpValue): Boolean = value.code == 16 || value.code == 18
}

/** Matrix coefficients code points (H.273 Table 4). */
public object CicpMatrix {
    public val GBR: CicpValue = CicpValue(0, "GBR")
    public val BT709: CicpValue = CicpValue(1, "BT709")
    public val UNSPECIFIED: CicpValue = CicpValue(2, "Unspecified")
    public val FCC: CicpValue = CicpValue(4, "FCC")
    public val BT470BG: CicpValue = CicpValue(5, "BT470BG")
    public val SMPTE170M: CicpValue = CicpValue(6, "SMPTE170M")
    public val SMPTE240M: CicpValue = CicpValue(7, "SMPTE240M")
    public val YCGCO: CicpValue = CicpValue(8, "YCgCo")
    public val BT2020_NCL: CicpValue = CicpValue(9, "BT2020_NCL")
    public val BT2020_CL: CicpValue = CicpValue(10, "BT2020_CL")
    public val SMPTE2085: CicpValue = CicpValue(11, "SMPTE2085")
    public val CHROMATOGRAPHY_NCL: CicpValue = CicpValue(12, "Chromatography_NCL")
    public val CHROMATOGRAPHY_CL: CicpValue = CicpValue(13, "Chromatography_CL")
    public val ICTCP: CicpValue = CicpValue(14, "ICTCP")

    /** All catalogued matrices. */
    public val ALL: List<CicpValue> =
        listOf(
            GBR,
            BT709,
            UNSPECIFIED,
            FCC,
            BT470BG,
            SMPTE170M,
            SMPTE240M,
            YCGCO,
            BT2020_NCL,
            BT2020_CL,
            SMPTE2085,
            CHROMATOGRAPHY_NCL,
            CHROMATOGRAPHY_CL,
            ICTCP,
        )

    /** Lookup by code, null when uncatalogued. */
    public fun byCode(code: Int): CicpValue? = ALL.firstOrNull { it.code == code }
}

/** Complete color description of a stream. */
public data class ColorDescription(
    public val primaries: CicpValue,
    public val transfer: CicpValue,
    public val matrix: CicpValue,
    public val fullRange: Boolean,
) {
    /** True when any component is unspecified. */
    public val hasUnspecified: Boolean
        get() = primaries.isUnspecified || transfer.isUnspecified || matrix.isUnspecified

    /** True for HDR (PQ or HLG transfer). */
    public val isHdr: Boolean get() = CicpTransfer.isHdr(transfer)

    /** Compact identity string for CAS fingerprints, e.g. `1-13-1-full`. */
    public val identity: String
        get() = primaries.code.toString() + "-" + transfer.code + "-" + matrix.code + if (fullRange) "-full" else "-limited"

    /**
     * ffmpeg color arguments as data. Names are ffmpeg's; unspecified
     * components are omitted rather than written as guesses.
     */
    public fun ffmpegArguments(): List<String> {
        val args = mutableListOf<String>()
        ffmpegPrimariesName(primaries.code)?.let {
            args.add("-color_primaries")
            args.add(it)
        }
        ffmpegTransferName(transfer.code)?.let {
            args.add("-color_trc")
            args.add(it)
        }
        ffmpegMatrixName(matrix.code)?.let {
            args.add("-colorspace")
            args.add(it)
        }
        args.add("-color_range")
        args.add(if (fullRange) "pc" else "tv")
        return args
    }

    public companion object {
        /** sRGB/BT.709 full-range: the default for generated graphics. */
        public val SRGB_FULL: ColorDescription =
            ColorDescription(
                CicpPrimaries.BT709,
                CicpTransfer.IEC61966_2_1_SRGB,
                CicpMatrix.BT709,
                fullRange = true,
            )

        /** BT.709 limited range: broadcast-style delivery. */
        public val BT709_LIMITED: ColorDescription =
            ColorDescription(
                CicpPrimaries.BT709,
                CicpTransfer.BT709,
                CicpMatrix.BT709,
                fullRange = false,
            )

        /** BT.2020 PQ limited: HDR10-style delivery. */
        public val BT2020_PQ: ColorDescription =
            ColorDescription(
                CicpPrimaries.BT2020,
                CicpTransfer.SMPTE2084_PQ,
                CicpMatrix.BT2020_NCL,
                fullRange = false,
            )

        /** BT.2020 HLG limited. */
        public val BT2020_HLG: ColorDescription =
            ColorDescription(
                CicpPrimaries.BT2020,
                CicpTransfer.ARIB_STD_B67_HLG,
                CicpMatrix.BT2020_NCL,
                fullRange = false,
            )
    }
}

private fun ffmpegPrimariesName(code: Int): String? =
    when (code) {
        1 -> "bt709"
        4 -> "bt470m"
        5 -> "bt470bg"
        6 -> "smpte170m"
        7 -> "smpte240m"
        8 -> "film"
        9 -> "bt2020"
        10 -> "smpte428"
        11 -> "smpte431"
        12 -> "smpte432"
        22 -> "jedec-p22"
        else -> null
    }

private fun ffmpegTransferName(code: Int): String? =
    when (code) {
        1 -> "bt709"
        4 -> "gamma22"
        5 -> "gamma28"
        6 -> "smpte170m"
        7 -> "smpte240m"
        8 -> "linear"
        9 -> "log100"
        10 -> "log316"
        11 -> "iec61966-2-4"
        12 -> "bt1361e"
        13 -> "iec61966-2-1"
        14 -> "bt2020-10"
        15 -> "bt2020-12"
        16 -> "smpte2084"
        17 -> "smpte428"
        18 -> "arib-std-b67"
        else -> null
    }

private fun ffmpegMatrixName(code: Int): String? =
    when (code) {
        0 -> "gbr"
        1 -> "bt709"
        4 -> "fcc"
        5 -> "bt470bg"
        6 -> "smpte170m"
        7 -> "smpte240m"
        8 -> "ycgco"
        9 -> "bt2020nc"
        10 -> "bt2020c"
        11 -> "smpte2085"
        12 -> "chroma-derived-nc"
        13 -> "chroma-derived-c"
        14 -> "ictcp"
        else -> null
    }
