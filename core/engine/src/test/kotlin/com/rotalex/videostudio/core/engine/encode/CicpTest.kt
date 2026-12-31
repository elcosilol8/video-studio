package com.rotalex.videostudio.core.engine.encode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CicpTest {
    @Test fun CicpPrimaries_RESERVED() {
        assertEquals(0, CicpPrimaries.RESERVED.code)
        assertEquals(CicpPrimaries.RESERVED, CicpPrimaries.byCode(0))
        assertEquals(false, CicpPrimaries.RESERVED.isUnspecified)
    }

    @Test fun CicpPrimaries_BT709() {
        assertEquals(1, CicpPrimaries.BT709.code)
        assertEquals(CicpPrimaries.BT709, CicpPrimaries.byCode(1))
        assertEquals(false, CicpPrimaries.BT709.isUnspecified)
    }

    @Test fun CicpPrimaries_UNSPECIFIED() {
        assertEquals(2, CicpPrimaries.UNSPECIFIED.code)
        assertEquals(CicpPrimaries.UNSPECIFIED, CicpPrimaries.byCode(2))
        assertEquals(true, CicpPrimaries.UNSPECIFIED.isUnspecified)
    }

    @Test fun CicpPrimaries_BT470M() {
        assertEquals(4, CicpPrimaries.BT470M.code)
        assertEquals(CicpPrimaries.BT470M, CicpPrimaries.byCode(4))
        assertEquals(false, CicpPrimaries.BT470M.isUnspecified)
    }

    @Test fun CicpPrimaries_BT470BG() {
        assertEquals(5, CicpPrimaries.BT470BG.code)
        assertEquals(CicpPrimaries.BT470BG, CicpPrimaries.byCode(5))
        assertEquals(false, CicpPrimaries.BT470BG.isUnspecified)
    }

    @Test fun CicpPrimaries_SMPTE170M() {
        assertEquals(6, CicpPrimaries.SMPTE170M.code)
        assertEquals(CicpPrimaries.SMPTE170M, CicpPrimaries.byCode(6))
        assertEquals(false, CicpPrimaries.SMPTE170M.isUnspecified)
    }

    @Test fun CicpPrimaries_SMPTE240M() {
        assertEquals(7, CicpPrimaries.SMPTE240M.code)
        assertEquals(CicpPrimaries.SMPTE240M, CicpPrimaries.byCode(7))
        assertEquals(false, CicpPrimaries.SMPTE240M.isUnspecified)
    }

    @Test fun CicpPrimaries_FILM() {
        assertEquals(8, CicpPrimaries.FILM.code)
        assertEquals(CicpPrimaries.FILM, CicpPrimaries.byCode(8))
        assertEquals(false, CicpPrimaries.FILM.isUnspecified)
    }

    @Test fun CicpPrimaries_BT2020() {
        assertEquals(9, CicpPrimaries.BT2020.code)
        assertEquals(CicpPrimaries.BT2020, CicpPrimaries.byCode(9))
        assertEquals(false, CicpPrimaries.BT2020.isUnspecified)
    }

    @Test fun CicpPrimaries_SMPTE428() {
        assertEquals(10, CicpPrimaries.SMPTE428.code)
        assertEquals(CicpPrimaries.SMPTE428, CicpPrimaries.byCode(10))
        assertEquals(false, CicpPrimaries.SMPTE428.isUnspecified)
    }

    @Test fun CicpPrimaries_SMPTE431() {
        assertEquals(11, CicpPrimaries.SMPTE431.code)
        assertEquals(CicpPrimaries.SMPTE431, CicpPrimaries.byCode(11))
        assertEquals(false, CicpPrimaries.SMPTE431.isUnspecified)
    }

    @Test fun CicpPrimaries_SMPTE432() {
        assertEquals(12, CicpPrimaries.SMPTE432.code)
        assertEquals(CicpPrimaries.SMPTE432, CicpPrimaries.byCode(12))
        assertEquals(false, CicpPrimaries.SMPTE432.isUnspecified)
    }

    @Test fun CicpPrimaries_EBU3213() {
        assertEquals(22, CicpPrimaries.EBU3213.code)
        assertEquals(CicpPrimaries.EBU3213, CicpPrimaries.byCode(22))
        assertEquals(false, CicpPrimaries.EBU3213.isUnspecified)
    }

    @Test fun CicpTransfer_RESERVED() {
        assertEquals(0, CicpTransfer.RESERVED.code)
        assertEquals(CicpTransfer.RESERVED, CicpTransfer.byCode(0))
        assertEquals(false, CicpTransfer.RESERVED.isUnspecified)
    }

    @Test fun CicpTransfer_BT709() {
        assertEquals(1, CicpTransfer.BT709.code)
        assertEquals(CicpTransfer.BT709, CicpTransfer.byCode(1))
        assertEquals(false, CicpTransfer.BT709.isUnspecified)
    }

    @Test fun CicpTransfer_UNSPECIFIED() {
        assertEquals(2, CicpTransfer.UNSPECIFIED.code)
        assertEquals(CicpTransfer.UNSPECIFIED, CicpTransfer.byCode(2))
        assertEquals(true, CicpTransfer.UNSPECIFIED.isUnspecified)
    }

    @Test fun CicpTransfer_GAMMA22() {
        assertEquals(4, CicpTransfer.GAMMA22.code)
        assertEquals(CicpTransfer.GAMMA22, CicpTransfer.byCode(4))
        assertEquals(false, CicpTransfer.GAMMA22.isUnspecified)
    }

    @Test fun CicpTransfer_GAMMA28() {
        assertEquals(5, CicpTransfer.GAMMA28.code)
        assertEquals(CicpTransfer.GAMMA28, CicpTransfer.byCode(5))
        assertEquals(false, CicpTransfer.GAMMA28.isUnspecified)
    }

    @Test fun CicpTransfer_SMPTE170M() {
        assertEquals(6, CicpTransfer.SMPTE170M.code)
        assertEquals(CicpTransfer.SMPTE170M, CicpTransfer.byCode(6))
        assertEquals(false, CicpTransfer.SMPTE170M.isUnspecified)
    }

    @Test fun CicpTransfer_SMPTE240M() {
        assertEquals(7, CicpTransfer.SMPTE240M.code)
        assertEquals(CicpTransfer.SMPTE240M, CicpTransfer.byCode(7))
        assertEquals(false, CicpTransfer.SMPTE240M.isUnspecified)
    }

    @Test fun CicpTransfer_LINEAR() {
        assertEquals(8, CicpTransfer.LINEAR.code)
        assertEquals(CicpTransfer.LINEAR, CicpTransfer.byCode(8))
        assertEquals(false, CicpTransfer.LINEAR.isUnspecified)
    }

    @Test fun CicpTransfer_LOG100() {
        assertEquals(9, CicpTransfer.LOG100.code)
        assertEquals(CicpTransfer.LOG100, CicpTransfer.byCode(9))
        assertEquals(false, CicpTransfer.LOG100.isUnspecified)
    }

    @Test fun CicpTransfer_LOG316() {
        assertEquals(10, CicpTransfer.LOG316.code)
        assertEquals(CicpTransfer.LOG316, CicpTransfer.byCode(10))
        assertEquals(false, CicpTransfer.LOG316.isUnspecified)
    }

    @Test fun CicpTransfer_IEC61966_2_4() {
        assertEquals(11, CicpTransfer.IEC61966_2_4.code)
        assertEquals(CicpTransfer.IEC61966_2_4, CicpTransfer.byCode(11))
        assertEquals(false, CicpTransfer.IEC61966_2_4.isUnspecified)
    }

    @Test fun CicpTransfer_BT1361() {
        assertEquals(12, CicpTransfer.BT1361.code)
        assertEquals(CicpTransfer.BT1361, CicpTransfer.byCode(12))
        assertEquals(false, CicpTransfer.BT1361.isUnspecified)
    }

    @Test fun CicpTransfer_IEC61966_2_1_SRGB() {
        assertEquals(13, CicpTransfer.IEC61966_2_1_SRGB.code)
        assertEquals(CicpTransfer.IEC61966_2_1_SRGB, CicpTransfer.byCode(13))
        assertEquals(false, CicpTransfer.IEC61966_2_1_SRGB.isUnspecified)
    }

    @Test fun CicpTransfer_BT2020_10BIT() {
        assertEquals(14, CicpTransfer.BT2020_10BIT.code)
        assertEquals(CicpTransfer.BT2020_10BIT, CicpTransfer.byCode(14))
        assertEquals(false, CicpTransfer.BT2020_10BIT.isUnspecified)
    }

    @Test fun CicpTransfer_BT2020_12BIT() {
        assertEquals(15, CicpTransfer.BT2020_12BIT.code)
        assertEquals(CicpTransfer.BT2020_12BIT, CicpTransfer.byCode(15))
        assertEquals(false, CicpTransfer.BT2020_12BIT.isUnspecified)
    }

    @Test fun CicpTransfer_SMPTE2084_PQ() {
        assertEquals(16, CicpTransfer.SMPTE2084_PQ.code)
        assertEquals(CicpTransfer.SMPTE2084_PQ, CicpTransfer.byCode(16))
        assertEquals(false, CicpTransfer.SMPTE2084_PQ.isUnspecified)
    }

    @Test fun CicpTransfer_SMPTE428() {
        assertEquals(17, CicpTransfer.SMPTE428.code)
        assertEquals(CicpTransfer.SMPTE428, CicpTransfer.byCode(17))
        assertEquals(false, CicpTransfer.SMPTE428.isUnspecified)
    }

    @Test fun CicpTransfer_ARIB_STD_B67_HLG() {
        assertEquals(18, CicpTransfer.ARIB_STD_B67_HLG.code)
        assertEquals(CicpTransfer.ARIB_STD_B67_HLG, CicpTransfer.byCode(18))
        assertEquals(false, CicpTransfer.ARIB_STD_B67_HLG.isUnspecified)
    }

    @Test fun CicpMatrix_GBR() {
        assertEquals(0, CicpMatrix.GBR.code)
        assertEquals(CicpMatrix.GBR, CicpMatrix.byCode(0))
        assertEquals(false, CicpMatrix.GBR.isUnspecified)
    }

    @Test fun CicpMatrix_BT709() {
        assertEquals(1, CicpMatrix.BT709.code)
        assertEquals(CicpMatrix.BT709, CicpMatrix.byCode(1))
        assertEquals(false, CicpMatrix.BT709.isUnspecified)
    }

    @Test fun CicpMatrix_UNSPECIFIED() {
        assertEquals(2, CicpMatrix.UNSPECIFIED.code)
        assertEquals(CicpMatrix.UNSPECIFIED, CicpMatrix.byCode(2))
        assertEquals(true, CicpMatrix.UNSPECIFIED.isUnspecified)
    }

    @Test fun CicpMatrix_FCC() {
        assertEquals(4, CicpMatrix.FCC.code)
        assertEquals(CicpMatrix.FCC, CicpMatrix.byCode(4))
        assertEquals(false, CicpMatrix.FCC.isUnspecified)
    }

    @Test fun CicpMatrix_BT470BG() {
        assertEquals(5, CicpMatrix.BT470BG.code)
        assertEquals(CicpMatrix.BT470BG, CicpMatrix.byCode(5))
        assertEquals(false, CicpMatrix.BT470BG.isUnspecified)
    }

    @Test fun CicpMatrix_SMPTE170M() {
        assertEquals(6, CicpMatrix.SMPTE170M.code)
        assertEquals(CicpMatrix.SMPTE170M, CicpMatrix.byCode(6))
        assertEquals(false, CicpMatrix.SMPTE170M.isUnspecified)
    }

    @Test fun CicpMatrix_SMPTE240M() {
        assertEquals(7, CicpMatrix.SMPTE240M.code)
        assertEquals(CicpMatrix.SMPTE240M, CicpMatrix.byCode(7))
        assertEquals(false, CicpMatrix.SMPTE240M.isUnspecified)
    }

    @Test fun CicpMatrix_YCGCO() {
        assertEquals(8, CicpMatrix.YCGCO.code)
        assertEquals(CicpMatrix.YCGCO, CicpMatrix.byCode(8))
        assertEquals(false, CicpMatrix.YCGCO.isUnspecified)
    }

    @Test fun CicpMatrix_BT2020_NCL() {
        assertEquals(9, CicpMatrix.BT2020_NCL.code)
        assertEquals(CicpMatrix.BT2020_NCL, CicpMatrix.byCode(9))
        assertEquals(false, CicpMatrix.BT2020_NCL.isUnspecified)
    }

    @Test fun CicpMatrix_BT2020_CL() {
        assertEquals(10, CicpMatrix.BT2020_CL.code)
        assertEquals(CicpMatrix.BT2020_CL, CicpMatrix.byCode(10))
        assertEquals(false, CicpMatrix.BT2020_CL.isUnspecified)
    }

    @Test fun CicpMatrix_SMPTE2085() {
        assertEquals(11, CicpMatrix.SMPTE2085.code)
        assertEquals(CicpMatrix.SMPTE2085, CicpMatrix.byCode(11))
        assertEquals(false, CicpMatrix.SMPTE2085.isUnspecified)
    }

    @Test fun CicpMatrix_CHROMATOGRAPHY_NCL() {
        assertEquals(12, CicpMatrix.CHROMATOGRAPHY_NCL.code)
        assertEquals(CicpMatrix.CHROMATOGRAPHY_NCL, CicpMatrix.byCode(12))
        assertEquals(false, CicpMatrix.CHROMATOGRAPHY_NCL.isUnspecified)
    }

    @Test fun CicpMatrix_CHROMATOGRAPHY_CL() {
        assertEquals(13, CicpMatrix.CHROMATOGRAPHY_CL.code)
        assertEquals(CicpMatrix.CHROMATOGRAPHY_CL, CicpMatrix.byCode(13))
        assertEquals(false, CicpMatrix.CHROMATOGRAPHY_CL.isUnspecified)
    }

    @Test fun CicpMatrix_ICTCP() {
        assertEquals(14, CicpMatrix.ICTCP.code)
        assertEquals(CicpMatrix.ICTCP, CicpMatrix.byCode(14))
        assertEquals(false, CicpMatrix.ICTCP.isUnspecified)
    }

    @Test fun srgbIdentityAndArguments() {
        assertEquals("1-13-1-full", ColorDescription.SRGB_FULL.identity)
        val args = ColorDescription.SRGB_FULL.ffmpegArguments()
        assertTrue(args.contains("bt709"))
        assertTrue(args.contains("iec61966-2-1"))
        assertTrue(args.contains("pc"))
        assertFalse(ColorDescription.SRGB_FULL.hasUnspecified)
        assertFalse(ColorDescription.SRGB_FULL.isHdr)
    }

    @Test fun hdrDescriptions() {
        assertTrue(ColorDescription.BT2020_PQ.isHdr)
        assertTrue(ColorDescription.BT2020_HLG.isHdr)
        assertTrue(ColorDescription.BT2020_PQ.ffmpegArguments().contains("smpte2084"))
    }

    @Test fun unspecifiedFlaggedAndOmitted() {
        val color = ColorDescription(CicpPrimaries.UNSPECIFIED, CicpTransfer.UNSPECIFIED, CicpMatrix.UNSPECIFIED, false)
        assertTrue(color.hasUnspecified)
        assertFalse(color.ffmpegArguments().contains("-color_primaries"))
    }
}
