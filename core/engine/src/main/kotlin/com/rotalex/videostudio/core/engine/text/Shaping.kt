package com.rotalex.videostudio.core.engine.text

/**
 * Rule-based text shaping (number 69, advanced text).
 *
 * This is not a full OpenType shaper: it is the deterministic rule layer
 * that runs before a font backend, covering the substitutions captions
 * need and that can be decided without font tables:
 *
 *  - Arabic joining: each Arabic letter gets isolated/initial/medial/final
 *    form from its joining type and neighbours, mapped to Arabic
 *    Presentation Forms-B code points; lam-alef ligatures collapse.
 *  - Latin ligatures: fi, fl, ffi, ffl, ff, st (long-s), with opt-out.
 *  - Kerning: a built-in pair table for common Latin pairs, applied as
 *    advance adjustments in em units.
 *  - Advances come from a [GlyphMetrics] provider so the engine stays
 *    font-agnostic; [TableMetrics] ships a deterministic fallback table.
 *
 * Output glyphs keep a cluster index back into the grapheme segmentation,
 * so karaoke highlighting and caret mapping survive ligature collapse.
 */

/** Arabic joining type of a code point. */
public enum class JoiningType {
    NON_JOINING,
    JOIN_CAUSING,
    DUAL_JOINING,
    RIGHT_JOINING,
    LEFT_JOINING,
    TRANSPARENT,
}

/** Positional form chosen for a shaped glyph. */
public enum class GlyphForm { ISOLATED, INITIAL, MEDIAL, FINAL, NONE }

/** One shaped glyph. Advances/offsets are in em units (1.0 = font size). */
public data class ShapedGlyph(
    public val codePoint: Int,
    public val clusterIndex: Int,
    public val advanceEm: Double,
    public val xOffsetEm: Double = 0.0,
    public val yOffsetEm: Double = 0.0,
    public val form: GlyphForm = GlyphForm.NONE,
    /** Logical code points this glyph stands for (>1 for ligatures). */
    public val sourceCodePoints: Int = 1,
) {
    /** True when this glyph collapses several source code points. */
    public val isLigature: Boolean get() = sourceCodePoints > 1
}

/** A shaped run in logical order, with total advance. */
public data class ShapedRun(
    public val glyphs: List<ShapedGlyph>,
    public val rtl: Boolean,
) {
    /** Sum of glyph advances in em units. */
    public val advanceEm: Double get() = glyphs.sumOf { it.advanceEm }

    /** Glyphs in visual order (reversed for RTL runs). */
    public fun visualGlyphs(): List<ShapedGlyph> = if (rtl) glyphs.asReversed() else glyphs

    /** Cumulative x position (em) of each glyph's origin, logical order. */
    public fun originsEm(): DoubleArray {
        val out = DoubleArray(glyphs.size)
        var x = 0.0
        for (i in glyphs.indices) {
            out[i] = x + glyphs[i].xOffsetEm
            x += glyphs[i].advanceEm
        }
        return out
    }
}

/** Font metrics source: advances and kerning in em units. */
public interface GlyphMetrics {
    /** Advance width of [codePoint] in em units. */
    public fun advanceEm(codePoint: Int): Double

    /** Kern adjustment between [left] and [right], em units (<= 0 tightens). */
    public fun kernEm(
        left: Int,
        right: Int,
    ): Double = 0.0

    /** True when the font has a glyph for [codePoint]. */
    public fun hasGlyph(codePoint: Int): Boolean = true
}

/** Options controlling which shaping rules run. */
public data class ShapingOptions(
    public val latinLigatures: Boolean = true,
    public val arabicJoining: Boolean = true,
    public val lamAlefLigatures: Boolean = true,
    public val kerning: Boolean = true,
    public val keepZwj: Boolean = false,
) {
    public companion object {
        /** All rules on: the caption default. */
        public val DEFAULT: ShapingOptions = ShapingOptions()

        /** No substitutions; one glyph per code point. */
        public val PLAIN: ShapingOptions =
            ShapingOptions(
                latinLigatures = false,
                arabicJoining = false,
                lamAlefLigatures = false,
                kerning = false,
            )
    }
}

// Arabic dual-joining letters (join on both sides).
private val DUAL_JOINING =
    setOf(
        0x0626,
        0x0628,
        0x062A,
        0x062B,
        0x062C,
        0x062D,
        0x062E,
        0x0633,
        0x0634,
        0x0635,
        0x0636,
        0x0637,
        0x0638,
        0x0639,
        0x063A,
        0x0641,
        0x0642,
        0x0643,
        0x0644,
        0x0645,
        0x0646,
        0x0647,
        0x064A,
        0x066E,
        0x066F,
        0x0678,
        0x0679,
        0x067A,
        0x067B,
        0x067C,
        0x067D,
        0x067E,
        0x067F,
        0x0680,
        0x0681,
        0x0682,
        0x0683,
        0x0684,
        0x0685,
        0x0686,
        0x0687,
        0x0688,
        0x0689,
        0x068A,
        0x068B,
        0x068C,
        0x068D,
        0x068E,
        0x068F,
        0x0690,
        0x0691,
        0x0692,
        0x0693,
        0x0694,
        0x0695,
        0x0696,
        0x0697,
        0x0698,
        0x0699,
        0x069A,
        0x069B,
        0x069C,
        0x069D,
        0x069E,
        0x069F,
        0x06A0,
        0x06A1,
        0x06A2,
        0x06A3,
        0x06A4,
        0x06A5,
        0x06A6,
        0x06A7,
        0x06A8,
        0x06A9,
        0x06AA,
        0x06AB,
        0x06AC,
        0x06AD,
        0x06AE,
        0x06AF,
        0x06B0,
        0x06B1,
        0x06B2,
        0x06B3,
        0x06B4,
        0x06B5,
        0x06B6,
        0x06B7,
        0x06B8,
        0x06B9,
        0x06BA,
        0x06BB,
        0x06BC,
        0x06BD,
        0x06BE,
        0x06BF,
        0x06C0,
        0x06C1,
        0x06C2,
        0x06CC,
        0x06CE,
        0x06D0,
        0x06FA,
        0x06FB,
        0x06FC,
        0x06FF,
        0x0750,
        0x0751,
        0x0752,
        0x0753,
        0x0754,
        0x0755,
        0x0756,
        0x0757,
        0x0758,
        0x0759,
        0x075A,
        0x075B,
        0x075C,
        0x075D,
        0x075E,
        0x075F,
        0x0760,
        0x0761,
        0x0762,
        0x0763,
        0x0764,
        0x0765,
        0x0766,
        0x0767,
        0x0768,
        0x0769,
        0x076A,
        0x076B,
        0x076C,
        0x076D,
        0x076E,
        0x076F,
        0x0770,
        0x0771,
        0x0772,
        0x0773,
        0x0774,
        0x0775,
        0x0776,
        0x0777,
        0x0778,
        0x0779,
        0x077A,
        0x077B,
        0x077C,
        0x077D,
        0x077E,
        0x077F,
        0x08A0,
        0x08A1,
        0x08A2,
        0x08A3,
        0x08A4,
        0x08A5,
        0x08A6,
        0x08A7,
        0x08A8,
        0x08A9,
        0x08AA,
        0x08AB,
        0x08AC,
        0x08AD,
        0x08AE,
        0x08AF,
        0x08B0,
        0x08B1,
        0x08B2,
        0x08B3,
        0x08B4,
        0x08B5,
        0x08B6,
        0x08B7,
        0x08B8,
        0x08B9,
        0x08BA,
        0x08BB,
        0x08BC,
        0x08BD,
        0x08BE,
        0x08BF,
        0x08C0,
        0x08C1,
        0x08C2,
        0x08C3,
        0x08C4,
        0x08C5,
        0x08C6,
        0x08C7,
        0x08C8,
        0x08C9,
        0x08CA,
        0x08CB,
        0x08CC,
        0x08CD,
        0x08CE,
        0x08CF,
        0x08D0,
        0x08D1,
        0x08D2,
        0x08D3,
        0x08D4,
        0x08D5,
        0x08D6,
        0x08D7,
        0x08D8,
        0x08D9,
        0x08DA,
        0x08DB,
        0x08DC,
        0x08DD,
        0x08DE,
        0x08DF,
        0x08E0,
        0x08E1,
    )

// Arabic right-joining letters (join to the preceding letter only).
private val RIGHT_JOINING =
    setOf(
        0x0622,
        0x0623,
        0x0624,
        0x0625,
        0x0627,
        0x0629,
        0x062F,
        0x0630,
        0x0631,
        0x0632,
        0x0648,
        0x0649,
        0x0671,
        0x0672,
        0x0673,
        0x0675,
        0x0676,
        0x0677,
        0x0688,
        0x0689,
        0x068A,
        0x068B,
        0x068C,
        0x068D,
        0x068E,
        0x068F,
        0x0690,
        0x0691,
        0x0692,
        0x0693,
        0x0694,
        0x0695,
        0x0696,
        0x0697,
        0x0698,
        0x0699,
        0x06C3,
        0x06C4,
        0x06C5,
        0x06C6,
        0x06C7,
        0x06C8,
        0x06C9,
        0x06CA,
        0x06CB,
        0x06CD,
        0x06CF,
        0x06D2,
        0x06D3,
        0x06D5,
        0x06EE,
        0x06EF,
        0x06FD,
        0x06FE,
        0x0773,
        0x0774,
        0x0775,
        0x0776,
        0x0777,
        0x0778,
        0x0779,
        0x077A,
        0x077B,
        0x077C,
        0x077D,
        0x077E,
        0x077F,
        0x08A2,
        0x08A3,
        0x08A4,
        0x08A5,
        0x08A6,
        0x08A7,
        0x08A8,
        0x08A9,
    )

// Presentation Forms-B: base letter -> [isolated, final, initial, medial],
// -1 where the form does not exist.
private val ARABIC_FORMS: Map<Int, IntArray> =
    mapOf(
        0x0621 to intArrayOf(0xFE80, -1, -1, -1),
        0x0622 to intArrayOf(0xFE81, 0xFE82, -1, -1),
        0x0623 to intArrayOf(0xFE83, 0xFE84, -1, -1),
        0x0624 to intArrayOf(0xFE85, 0xFE86, -1, -1),
        0x0625 to intArrayOf(0xFE87, 0xFE88, -1, -1),
        0x0626 to intArrayOf(0xFE89, 0xFE8A, 0xFE8B, 0xFE8C),
        0x0627 to intArrayOf(0xFE8D, 0xFE8E, -1, -1),
        0x0628 to intArrayOf(0xFE8F, 0xFE90, 0xFE91, 0xFE92),
        0x0629 to intArrayOf(0xFE93, 0xFE94, -1, -1),
        0x062A to intArrayOf(0xFE95, 0xFE96, 0xFE97, 0xFE98),
        0x062B to intArrayOf(0xFE99, 0xFE9A, 0xFE9B, 0xFE9C),
        0x062C to intArrayOf(0xFE9D, 0xFE9E, 0xFE9F, 0xFEA0),
        0x062D to intArrayOf(0xFEA1, 0xFEA2, 0xFEA3, 0xFEA4),
        0x062E to intArrayOf(0xFEA5, 0xFEA6, 0xFEA7, 0xFEA8),
        0x062F to intArrayOf(0xFEA9, 0xFEAA, -1, -1),
        0x0630 to intArrayOf(0xFEAB, 0xFEAC, -1, -1),
        0x0631 to intArrayOf(0xFEAD, 0xFEAE, -1, -1),
        0x0632 to intArrayOf(0xFEAF, 0xFEB0, -1, -1),
        0x0633 to intArrayOf(0xFEB1, 0xFEB2, 0xFEB3, 0xFEB4),
        0x0634 to intArrayOf(0xFEB5, 0xFEB6, 0xFEB7, 0xFEB8),
        0x0635 to intArrayOf(0xFEB9, 0xFEBA, 0xFEBB, 0xFEBC),
        0x0636 to intArrayOf(0xFEBD, 0xFEBE, 0xFEBF, 0xFEC0),
        0x0637 to intArrayOf(0xFEC1, 0xFEC2, 0xFEC3, 0xFEC4),
        0x0638 to intArrayOf(0xFEC5, 0xFEC6, 0xFEC7, 0xFEC8),
        0x0639 to intArrayOf(0xFEC9, 0xFECA, 0xFECB, 0xFECC),
        0x063A to intArrayOf(0xFECD, 0xFECE, 0xFECF, 0xFED0),
        0x0641 to intArrayOf(0xFED1, 0xFED2, 0xFED3, 0xFED4),
        0x0642 to intArrayOf(0xFED5, 0xFED6, 0xFED7, 0xFED8),
        0x0643 to intArrayOf(0xFED9, 0xFEDA, 0xFEDB, 0xFEDC),
        0x0644 to intArrayOf(0xFEDD, 0xFEDE, 0xFEDF, 0xFEE0),
        0x0645 to intArrayOf(0xFEE1, 0xFEE2, 0xFEE3, 0xFEE4),
        0x0646 to intArrayOf(0xFEE5, 0xFEE6, 0xFEE7, 0xFEE8),
        0x0647 to intArrayOf(0xFEE9, 0xFEEA, 0xFEEB, 0xFEEC),
        0x0648 to intArrayOf(0xFEED, 0xFEEE, -1, -1),
        0x0649 to intArrayOf(0xFEEF, 0xFEF0, -1, -1),
        0x064A to intArrayOf(0xFEF1, 0xFEF2, 0xFEF3, 0xFEF4),
        0x0671 to intArrayOf(0xFB50, 0xFB51, -1, -1),
        0x0679 to intArrayOf(0xFB66, 0xFB67, 0xFB68, 0xFB69),
        0x067A to intArrayOf(0xFB5E, 0xFB5F, 0xFB60, 0xFB61),
        0x067B to intArrayOf(0xFB52, 0xFB53, 0xFB54, 0xFB55),
        0x067E to intArrayOf(0xFB56, 0xFB57, 0xFB58, 0xFB59),
        0x067F to intArrayOf(0xFB62, 0xFB63, 0xFB64, 0xFB65),
        0x0686 to intArrayOf(0xFB7A, 0xFB7B, 0xFB7C, 0xFB7D),
        0x0688 to intArrayOf(0xFB88, 0xFB89, -1, -1),
        0x0691 to intArrayOf(0xFB8C, 0xFB8D, -1, -1),
        0x0698 to intArrayOf(0xFB8A, 0xFB8B, -1, -1),
        0x06A9 to intArrayOf(0xFB8E, 0xFB8F, 0xFB90, 0xFB91),
        0x06AF to intArrayOf(0xFB92, 0xFB93, 0xFB94, 0xFB95),
        0x06BA to intArrayOf(0xFB9E, 0xFB9F, -1, -1),
        0x06BE to intArrayOf(0xFBAA, 0xFBAB, 0xFBAC, 0xFBAD),
        0x06C0 to intArrayOf(0xFBA4, 0xFBA5, -1, -1),
        0x06C1 to intArrayOf(0xFBA6, 0xFBA7, 0xFBA8, 0xFBA9),
        0x06CC to intArrayOf(0xFBFC, 0xFBFD, 0xFBFE, 0xFBFF),
        0x06D2 to intArrayOf(0xFBAE, 0xFBAF, -1, -1),
    )

// Lam-alef ligatures: alef variant -> [isolated, final].
private val LAM_ALEF: Map<Int, IntArray> =
    mapOf(
        0x0622 to intArrayOf(0xFEF5, 0xFEF6),
        0x0623 to intArrayOf(0xFEF7, 0xFEF8),
        0x0625 to intArrayOf(0xFEF9, 0xFEFA),
        0x0627 to intArrayOf(0xFEFB, 0xFEFC),
    )

private val LATIN_LIGATURES: List<Pair<String, Int>> =
    listOf(
        "ffi" to 0xFB03,
        "ffl" to 0xFB04,
        "fi" to 0xFB01,
        "fl" to 0xFB02,
        "ff" to 0xFB00,
        "ſt" to 0xFB05,
        "st" to 0xFB06,
    )

/** Deterministic rule-based shaper. Stateless. */
public object Shaper {
    /** Joining type of [cp] for Arabic joining decisions. */
    public fun joiningType(cp: Int): JoiningType =
        when {
            cp == 0x200D -> JoiningType.JOIN_CAUSING
            cp == 0x0640 -> JoiningType.JOIN_CAUSING // tatweel/kashida
            cp in DUAL_JOINING -> JoiningType.DUAL_JOINING
            cp in RIGHT_JOINING -> JoiningType.RIGHT_JOINING
            Bidi.classOf(cp) == BidiClass.NSM -> JoiningType.TRANSPARENT
            else -> JoiningType.NON_JOINING
        }

    private fun joinsToPrevious(cp: Int): Boolean =
        joiningType(cp) == JoiningType.DUAL_JOINING ||
            joiningType(cp) == JoiningType.RIGHT_JOINING ||
            joiningType(cp) == JoiningType.JOIN_CAUSING

    private fun joinsToNext(cp: Int): Boolean =
        joiningType(cp) == JoiningType.DUAL_JOINING ||
            joiningType(cp) == JoiningType.JOIN_CAUSING ||
            joiningType(cp) == JoiningType.LEFT_JOINING

    /**
     * Positional form for the Arabic letter at [index] in [codePoints],
     * skipping transparent marks when looking at neighbours.
     */
    public fun arabicForm(
        codePoints: IntArray,
        index: Int,
    ): GlyphForm {
        val cp = codePoints[index]
        if (cp !in ARABIC_FORMS) return GlyphForm.NONE
        var prev: Int? = null
        var k = index - 1
        while (k >= 0) {
            if (joiningType(codePoints[k]) != JoiningType.TRANSPARENT) {
                prev = codePoints[k]
                break
            }
            k--
        }
        var next: Int? = null
        k = index + 1
        while (k < codePoints.size) {
            if (joiningType(codePoints[k]) != JoiningType.TRANSPARENT) {
                next = codePoints[k]
                break
            }
            k++
        }
        val joinedPrev = prev != null && joinsToNext(prev) && joinsToPrevious(cp)
        val joinedNext = next != null && joinsToPrevious(next) && joinsToNext(cp)
        return when {
            joinedPrev && joinedNext -> GlyphForm.MEDIAL
            joinedPrev -> GlyphForm.FINAL
            joinedNext -> GlyphForm.INITIAL
            else -> GlyphForm.ISOLATED
        }
    }

    /** Presentation-form code point for [cp] in [form], or [cp] if none. */
    public fun presentationForm(
        cp: Int,
        form: GlyphForm,
    ): Int {
        val forms = ARABIC_FORMS[cp] ?: return cp
        val idx =
            when (form) {
                GlyphForm.ISOLATED -> 0
                GlyphForm.FINAL -> 1
                GlyphForm.INITIAL -> 2
                GlyphForm.MEDIAL -> 3
                GlyphForm.NONE -> return cp
            }
        val mapped = forms[idx]
        return if (mapped >= 0) mapped else forms[0]
    }

    /**
     * Shapes [text] (one directional run) into glyphs. Cluster indices
     * refer to [GraphemeSegmenter.segment] of the same text.
     */
    public fun shape(
        text: String,
        metrics: GlyphMetrics,
        rtl: Boolean = Bidi.containsRtl(text),
        options: ShapingOptions = ShapingOptions.DEFAULT,
    ): ShapedRun {
        val clusters = GraphemeSegmenter.segment(text)
        val clusterOfCp = ArrayList<Int>()
        val cps = ArrayList<Int>()
        clusters.forEachIndexed { ci, cluster ->
            var i = 0
            while (i < cluster.text.length) {
                val cp = cluster.text.codePointAt(i)
                cps += cp
                clusterOfCp += ci
                i += Character.charCount(cp)
            }
        }
        val cpArray = cps.toIntArray()
        val glyphs = ArrayList<ShapedGlyph>()
        var i = 0
        while (i < cpArray.size) {
            val cp = cpArray[i]
            if (cp == 0x200D && !options.keepZwj) {
                i++
                continue
            }
            // Lam-alef ligature (transparent marks between are absorbed).
            if (options.lamAlefLigatures && cp == 0x0644) {
                var j = i + 1
                while (j < cpArray.size &&
                    joiningType(cpArray[j]) == JoiningType.TRANSPARENT
                ) {
                    j++
                }
                if (j < cpArray.size && cpArray[j] in LAM_ALEF) {
                    val form = arabicForm(cpArray, i)
                    val joinedPrev =
                        form == GlyphForm.FINAL || form == GlyphForm.MEDIAL
                    val lig = LAM_ALEF.getValue(cpArray[j])[if (joinedPrev) 1 else 0]
                    glyphs +=
                        ShapedGlyph(
                            codePoint = lig,
                            clusterIndex = clusterOfCp[i],
                            advanceEm = metrics.advanceEm(lig),
                            form = if (joinedPrev) GlyphForm.FINAL else GlyphForm.ISOLATED,
                            sourceCodePoints = j - i + 1,
                        )
                    i = j + 1
                    continue
                }
            }
            // Latin ligatures, longest first, same cluster span allowed
            // only across adjacent plain letters.
            if (options.latinLigatures && cp < 0x250) {
                var matched = false
                for ((seq, lig) in LATIN_LIGATURES) {
                    val len = seq.length
                    if (i + len > cpArray.size) continue
                    var ok = true
                    for (k in 0 until len) {
                        if (cpArray[i + k] != seq[k].code) {
                            ok = false
                            break
                        }
                    }
                    if (ok) {
                        glyphs +=
                            ShapedGlyph(
                                codePoint = lig,
                                clusterIndex = clusterOfCp[i],
                                advanceEm = metrics.advanceEm(lig),
                                sourceCodePoints = len,
                            )
                        i += len
                        matched = true
                        break
                    }
                }
                if (matched) continue
            }
            // Arabic positional form.
            if (options.arabicJoining && cp in ARABIC_FORMS) {
                val form = arabicForm(cpArray, i)
                val shown = presentationForm(cp, form)
                glyphs +=
                    ShapedGlyph(
                        codePoint = shown,
                        clusterIndex = clusterOfCp[i],
                        advanceEm = metrics.advanceEm(shown),
                        form = form,
                    )
                i++
                continue
            }
            // Combining marks: zero advance, attached to previous glyph.
            val isMark =
                Bidi.classOf(cp) == BidiClass.NSM ||
                    GraphemeSegmenter.classOf(cp) == GcbClass.EXTEND
            glyphs +=
                ShapedGlyph(
                    codePoint = cp,
                    clusterIndex = clusterOfCp[i],
                    advanceEm = if (isMark) 0.0 else metrics.advanceEm(cp),
                )
            i++
        }
        val kerned = if (options.kerning) applyKerning(glyphs, metrics) else glyphs
        return ShapedRun(kerned, rtl)
    }

    private fun applyKerning(
        glyphs: List<ShapedGlyph>,
        metrics: GlyphMetrics,
    ): List<ShapedGlyph> {
        if (glyphs.size < 2) return glyphs
        val out = ArrayList<ShapedGlyph>(glyphs.size)
        for (i in glyphs.indices) {
            val g = glyphs[i]
            if (i + 1 < glyphs.size) {
                val kern = metrics.kernEm(g.codePoint, glyphs[i + 1].codePoint)
                out += if (kern != 0.0) g.copy(advanceEm = g.advanceEm + kern) else g
            } else {
                out += g
            }
        }
        return out
    }

    /** Shapes each directional run of a mixed-direction paragraph. */
    public fun shapeParagraph(
        text: String,
        metrics: GlyphMetrics,
        base: BaseDirection = BaseDirection.AUTO,
        options: ShapingOptions = ShapingOptions.DEFAULT,
    ): List<ShapedRun> =
        Bidi.logicalRuns(text, base).map { run ->
            shape(run.text, metrics, rtl = run.isRtl, options = options)
        }

    /** Total advance (em) of [text] shaped with [metrics]. */
    public fun measureEm(
        text: String,
        metrics: GlyphMetrics,
        options: ShapingOptions = ShapingOptions.DEFAULT,
    ): Double =
        shapeParagraph(text, metrics, options = options)
            .sumOf { it.advanceEm }
}

/**
 * Deterministic fallback metrics: plausible proportional advances per
 * script class plus a Latin kern table. Real fonts plug in through
 * [GlyphMetrics]; this table exists so layout is testable headlessly.
 */
public object TableMetrics : GlyphMetrics {
    private val KERN_PAIRS: Map<Pair<Int, Int>, Double> =
        buildMap {
            val pairs =
                listOf(
                    "AV" to -0.07,
                    "AW" to -0.05,
                    "AY" to -0.06,
                    "Av" to -0.05,
                    "Aw" to -0.04,
                    "Ay" to -0.05,
                    "FA" to -0.06,
                    "Fa" to -0.04,
                    "Fe" to -0.04,
                    "Fo" to -0.04,
                    "LT" to -0.07,
                    "LV" to -0.08,
                    "LW" to -0.06,
                    "LY" to -0.07,
                    "Ly" to -0.05,
                    "PA" to -0.05,
                    "Pa" to -0.03,
                    "Pe" to -0.03,
                    "Po" to -0.03,
                    "TA" to -0.07,
                    "Ta" to -0.05,
                    "Te" to -0.04,
                    "To" to -0.05,
                    "Tr" to -0.04,
                    "Tu" to -0.04,
                    "VA" to -0.07,
                    "Va" to -0.05,
                    "Ve" to -0.04,
                    "Vo" to -0.05,
                    "WA" to -0.05,
                    "Wa" to -0.04,
                    "We" to -0.03,
                    "Wo" to -0.04,
                    "YA" to -0.06,
                    "Ya" to -0.05,
                    "Ye" to -0.04,
                    "Yo" to -0.05,
                    "r." to -0.04,
                    "r," to -0.04,
                    "v." to -0.04,
                    "w." to -0.03,
                    "y." to -0.04,
                    "F." to -0.05,
                    "P." to -0.05,
                    "T." to -0.06,
                    "V." to -0.06,
                    "W." to -0.05,
                    "Y." to -0.06,
                    "A." to -0.04,
                    "A," to -0.04,
                    "L." to -0.05,
                    "L," to -0.05,
                    "O." to -0.03,
                    "o." to -0.03,
                    "e." to -0.02,
                    "a." to -0.02,
                )
            for ((pair, kern) in pairs) {
                put(pair[0].code to pair[1].code, kern)
            }
        }

    override fun advanceEm(codePoint: Int): Double =
        when {
            codePoint == 0x20 -> 0.25
            codePoint == 0x09 -> 1.0
            codePoint == 0xA0 -> 0.25
            codePoint in 0x30..0x39 -> 0.556 // tabular figures
            codePoint in 0x41..0x5A -> uppercaseAdvance(codePoint)
            codePoint in 0x61..0x7A -> lowercaseAdvance(codePoint)
            codePoint in 0xC0..0x24F -> 0.56
            codePoint in 0x370..0x3FF -> 0.58 // Greek
            codePoint in 0x400..0x4FF -> 0.58 // Cyrillic
            codePoint in 0x590..0x5FF -> 0.55 // Hebrew
            codePoint in 0x600..0x6FF ||
                codePoint in 0xFB50..0xFDFF ||
                codePoint in 0xFE70..0xFEFF -> 0.60 // Arabic + forms
            codePoint in 0x900..0x97F -> 0.62 // Devanagari
            codePoint in 0xE00..0xE7F -> 0.50 // Thai
            codePoint in 0x3040..0x30FF -> 1.0 // kana
            codePoint in 0x3400..0x9FFF -> 1.0 // CJK
            codePoint in 0xAC00..0xD7A3 -> 1.0 // Hangul syllables
            codePoint in 0xFB00..0xFB06 -> 0.62 // Latin ligatures
            codePoint in 0x1F300..0x1FAFF -> 1.0 // emoji
            codePoint in 0x2000..0x200A -> 0.25 // spaces
            codePoint == 0x2013 || codePoint == 0x2014 -> 0.60
            codePoint == 0x2026 -> 0.80
            codePoint == 0x2D -> 0.36
            codePoint < 0x20 -> 0.0
            else -> 0.55
        }

    private fun uppercaseAdvance(cp: Int): Double =
        when (cp.toChar()) {
            'I' -> 0.28
            'J' -> 0.40
            'M' -> 0.86
            'W' -> 0.94
            'E', 'F', 'L', 'S', 'Z' -> 0.58
            'B', 'D', 'P', 'R' -> 0.66
            'C', 'G', 'O', 'Q' -> 0.72
            'H', 'N', 'U' -> 0.72
            'A', 'K', 'V', 'X', 'Y' -> 0.66
            'T' -> 0.61
            else -> 0.66
        }

    private fun lowercaseAdvance(cp: Int): Double =
        when (cp.toChar()) {
            'i', 'j', 'l' -> 0.24
            'f', 't' -> 0.32
            'r' -> 0.36
            'm' -> 0.86
            'w' -> 0.78
            'c', 's', 'z' -> 0.46
            'a', 'e' -> 0.54
            'b', 'd', 'g', 'h', 'n', 'o', 'p', 'q', 'u' -> 0.58
            'k', 'v', 'x', 'y' -> 0.52
            else -> 0.54
        }

    override fun kernEm(
        left: Int,
        right: Int,
    ): Double = KERN_PAIRS[left to right] ?: 0.0

    override fun hasGlyph(codePoint: Int): Boolean = codePoint !in 0xE000..0xF8FF // private use: no fallback glyph
}
