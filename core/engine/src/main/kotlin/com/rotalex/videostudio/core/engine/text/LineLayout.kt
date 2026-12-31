package com.rotalex.videostudio.core.engine.text

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Line layout with hyphenation (number 69, advanced text).
 *
 * Words are measured through [GlyphMetrics] over grapheme clusters; break
 * opportunities come from spaces, soft hyphens, explicit hyphens and a
 * Liang-pattern hyphenator (English pattern subset + exception dictionary,
 * the same algorithm TeX uses). Two breakers share the opportunity model:
 * greedy first-fit for cheap captions and a Knuth-Plass-style dynamic
 * program that minimizes total raggedness for hero text. Justification
 * distributes slack over inter-word spaces (and, for Arabic, kashida
 * elongation points); RTL paragraphs lay lines out right-aligned by
 * default and report visual x positions.
 */

/** Horizontal alignment of laid-out lines. */
public enum class TextAlignment { START, CENTER, END, JUSTIFY }

/** Which line-breaking algorithm to run. */
public enum class BreakAlgorithm { GREEDY, OPTIMAL }

/** Layout parameters for a paragraph. Widths are in em units. */
public data class LayoutOptions(
    public val maxWidthEm: Double,
    public val alignment: TextAlignment = TextAlignment.START,
    public val algorithm: BreakAlgorithm = BreakAlgorithm.OPTIMAL,
    public val hyphenate: Boolean = true,
    public val hyphenPenalty: Double = 8.0,
    public val raggednessWeight: Double = 1.0,
    public val lastLinePenalty: Double = 0.0,
    public val minHyphenPrefix: Int = 2,
    public val minHyphenSuffix: Int = 3,
    public val tabWidthEm: Double = 2.0,
    public val baseDirection: BaseDirection = BaseDirection.AUTO,
) {
    init {
        require(maxWidthEm > 0.0) { "maxWidthEm must be positive" }
        require(minHyphenPrefix >= 1 && minHyphenSuffix >= 1) {
            "hyphen minima must be >= 1"
        }
    }
}

/** One laid-out line. */
public data class LaidOutLine(
    public val text: String,
    public val widthEm: Double,
    public val xOffsetEm: Double,
    public val spaceExpansionEm: Double,
    public val hyphenated: Boolean,
    public val rtl: Boolean,
    public val isLastLine: Boolean,
) {
    /** Slack left in a line of [maxWidthEm]. */
    public fun slackEm(maxWidthEm: Double): Double = maxWidthEm - widthEm

    /** True when the line exceeds [maxWidthEm] (unbreakable overflow). */
    public fun overflows(maxWidthEm: Double): Boolean = widthEm > maxWidthEm + 1e-9
}

/** Result of laying out a paragraph. */
public data class ParagraphLayout(
    public val lines: List<LaidOutLine>,
    public val maxWidthEm: Double,
    public val rtl: Boolean,
    public val totalCost: Double,
) {
    /** Widest line width in em. */
    public val widestLineEm: Double
        get() = lines.maxOfOrNull { it.widthEm } ?: 0.0

    /** Number of hyphenated lines. */
    public val hyphenatedLines: Int get() = lines.count { it.hyphenated }

    /** True when any line overflows the measure. */
    public val hasOverflow: Boolean
        get() = lines.any { it.overflows(maxWidthEm) }
}

// ---------------------------------------------------------------------------
// Hyphenation: Liang patterns (subset) + exceptions.
// Pattern format: letters with digits between them; odd digit = break point
// candidate, higher digit wins. "." anchors to word boundary.
// ---------------------------------------------------------------------------

private val EN_PATTERNS: List<String> =
    listOf(
        ".ach4",
        ".ad4der",
        ".af1t",
        ".al3t",
        ".am5at",
        ".an5c",
        ".ang4",
        ".ani5m",
        ".ant4",
        ".ap5r",
        ".ar4m",
        ".as5c",
        ".at3om",
        ".au5t",
        ".av4e",
        ".ba3s",
        ".be3s",
        ".bi5o",
        ".br4",
        ".bu3s",
        ".ca3p",
        ".ch4",
        ".ci3t",
        ".co3n",
        ".com5",
        ".con3",
        ".cor3",
        ".cou4",
        ".cre5a",
        ".cu3t",
        ".da3t",
        ".de3c",
        ".de3f",
        ".de3m",
        ".de3s",
        ".di3s",
        ".dis5",
        ".do3c",
        ".ea3s",
        ".ec3o",
        ".ed3u",
        ".ef3f",
        ".el3e",
        ".em3p",
        ".en3c",
        ".en3t",
        ".ep3i",
        ".er3a",
        ".es3t",
        ".ex3a",
        ".ex3c",
        ".ex3p",
        ".fa3m",
        ".fe3d",
        ".fi3n",
        ".fo3r",
        ".for3",
        ".fu3t",
        ".ga3t",
        ".ge3n",
        ".go3v",
        ".ha3b",
        ".he3a",
        ".hi3s",
        ".ho3s",
        ".hu3m",
        ".hy3p",
        ".ic3a",
        ".id3e",
        ".il3l",
        ".im3p",
        ".in3c",
        ".in3d",
        ".in3f",
        ".in3s",
        ".in3t",
        ".in3v",
        ".is3s",
        ".it3a",
        ".ju3s",
        ".la3b",
        ".la3n",
        ".le3g",
        ".li3b",
        ".li3t",
        ".lo3c",
        ".ma3g",
        ".ma3n",
        ".ma3r",
        ".me3d",
        ".me3m",
        ".me3t",
        ".mi3c",
        ".mi3n",
        ".mi3s",
        ".mo3b",
        ".mo3d",
        ".mo3n",
        ".na3t",
        ".ne3g",
        ".no3t",
        ".nu3c",
        ".ob3j",
        ".oc3c",
        ".of3f",
        ".om3n",
        ".on3l",
        ".op3e",
        ".or3g",
        ".os3t",
        ".pa3r",
        ".pa3t",
        ".pe3d",
        ".pe3r",
        ".ph3y",
        ".pi3c",
        ".po3l",
        ".po3s",
        ".pr3e",
        ".pr3o",
        ".pro3",
        ".ps3y",
        ".pu3b",
        ".ra3d",
        ".ra3t",
        ".re3a",
        ".re3c",
        ".re3d",
        ".re3f",
        ".re3g",
        ".re3l",
        ".re3m",
        ".re3p",
        ".re3s",
        ".ri3d",
        ".ro3b",
        ".sa3t",
        ".sc3i",
        ".se3c",
        ".se3n",
        ".se3r",
        ".si3g",
        ".si3m",
        ".si3t",
        ".so3c",
        ".so3l",
        ".sp3e",
        ".st3a",
        ".st3r",
        ".st3u",
        ".su3b",
        ".su3p",
        ".sy3s",
        ".ta3b",
        ".ta3l",
        ".te3c",
        ".te3l",
        ".te3m",
        ".te3r",
        ".th3e",
        ".th3i",
        ".ti3m",
        ".to3p",
        ".tr3a",
        ".tr3i",
        ".tu3r",
        ".ty3p",
        ".un3d",
        ".un3i",
        ".ur3b",
        ".us3e",
        ".va3l",
        ".ve3g",
        ".ve3r",
        ".vi3d",
        ".vi3s",
        ".vo3c",
        ".wa3t",
        ".we3a",
        ".wi3n",
        ".wo3m",
        ".wr3i",
        "a3b",
        "a3bl",
        "a3br",
        "a3c",
        "a3ch",
        "a3cl",
        "a3cr",
        "a3d",
        "a3dr",
        "a3f",
        "a3fl",
        "a3fr",
        "a3g",
        "a3gl",
        "a3gr",
        "a3l",
        "a3m",
        "a3n",
        "a3ph",
        "a3pl",
        "a3pr",
        "a3qu",
        "a3s",
        "a3sc",
        "a3sh",
        "a3sl",
        "a3sm",
        "a3sn",
        "a3sp",
        "a3sq",
        "a3st",
        "a3t",
        "a3th",
        "a3tl",
        "a3tr",
        "a3v",
        "a3x",
        "a3z",
        "ab3l",
        "ab3r",
        "ac3h",
        "ac3l",
        "ac3r",
        "ad3d",
        "ad3j",
        "ad3m",
        "ad3v",
        "af3f",
        "af3t",
        "ag3g",
        "ag3n",
        "ah3",
        "ai3l",
        "ai3m",
        "ai3n",
        "ai3r",
        "ai3s",
        "ai3t",
        "aj3",
        "ak3",
        "al3b",
        "al3c",
        "al3d",
        "al3f",
        "al3g",
        "al3k",
        "al3l",
        "al3m",
        "al3n",
        "al3p",
        "al3s",
        "al3t",
        "al3v",
        "al3w",
        "al3y",
        "al3z",
        "am3b",
        "am3m",
        "am3p",
        "an3c",
        "an3d",
        "an3g",
        "an3k",
        "an3n",
        "an3s",
        "an3t",
        "an3x",
        "ap3h",
        "ap3p",
        "ap3r",
        "ap3s",
        "ap3t",
        "aq3u",
        "ar3b",
        "ar3c",
        "ar3d",
        "ar3f",
        "ar3g",
        "ar3k",
        "ar3l",
        "ar3m",
        "ar3n",
        "ar3p",
        "ar3q",
        "ar3r",
        "ar3s",
        "ar3t",
        "ar3v",
        "ar3w",
        "ar3y",
        "ar3z",
        "as3c",
        "as3h",
        "as3k",
        "as3l",
        "as3m",
        "as3n",
        "as3p",
        "as3q",
        "as3s",
        "as3t",
        "as3w",
        "at3c",
        "at3h",
        "at3l",
        "at3m",
        "at3n",
        "at3r",
        "at3s",
        "at3t",
        "at3w",
        "au3d",
        "au3g",
        "au3l",
        "au3n",
        "au3r",
        "au3s",
        "au3t",
        "av3e",
        "av3i",
        "aw3",
        "ax3",
        "ay3",
        "az3",
        "b1l",
        "b1r",
        "ba3",
        "bb3",
        "bc3",
        "bd3",
        "be3",
        "bf3",
        "bg3",
        "bh3",
        "bi3",
        "bj3",
        "bk3",
        "bl3",
        "bm3",
        "bn3",
        "bo3",
        "bp3",
        "bq3",
        "br3",
        "bs3",
        "bt3",
        "bu3",
        "bv3",
        "bw3",
        "bx3",
        "by3",
        "bz3",
        "c1l",
        "c1r",
        "ca3",
        "cb3",
        "cc3",
        "cd3",
        "ce3",
        "cf3",
        "cg3",
        "ch3",
        "ci3",
        "cj3",
        "ck3",
        "cl3",
        "cm3",
        "cn3",
        "co3",
        "cp3",
        "cq3",
        "cr3",
        "cs3",
        "ct3",
        "cu3",
        "cv3",
        "cw3",
        "cx3",
        "cy3",
        "cz3",
        "d1l",
        "d1r",
        "d1w",
        "da3",
        "db3",
        "dc3",
        "dd3",
        "de3",
        "df3",
        "dg3",
        "dh3",
        "di3",
        "dj3",
        "dk3",
        "dl3",
        "dm3",
        "dn3",
        "do3",
        "dp3",
        "dq3",
        "dr3",
        "ds3",
        "dt3",
        "du3",
        "dv3",
        "dw3",
        "dx3",
        "dy3",
        "dz3",
        "e3b",
        "e3bl",
        "e3br",
        "e3c",
        "e3ch",
        "e3cl",
        "e3cr",
        "e3d",
        "e3dr",
        "e3f",
        "e3fl",
        "e3fr",
        "e3g",
        "e3gl",
        "e3gr",
        "e3l",
        "e3m",
        "e3n",
        "e3ph",
        "e3pl",
        "e3pr",
        "e3qu",
        "e3s",
        "e3sc",
        "e3sh",
        "e3sl",
        "e3sm",
        "e3sn",
        "e3sp",
        "e3sq",
        "e3st",
        "e3t",
        "e3th",
        "e3tl",
        "e3tr",
        "e3v",
        "e3x",
        "e3z",
        "eb3l",
        "eb3r",
        "ec3h",
        "ec3l",
        "ec3r",
        "ed3d",
        "ed3j",
        "ed3m",
        "ed3v",
        "ef3f",
        "ef3t",
        "eg3g",
        "eg3n",
        "eh3",
        "ei3l",
        "ei3m",
        "ei3n",
        "ei3r",
        "ei3s",
        "ei3t",
        "ej3",
        "ek3",
        "el3b",
        "el3c",
        "el3d",
        "el3f",
        "el3g",
        "el3k",
        "el3l",
        "el3m",
        "el3n",
        "el3p",
        "el3s",
        "el3t",
        "el3v",
        "el3w",
        "el3y",
        "el3z",
        "em3b",
        "em3m",
        "em3p",
        "en3c",
        "en3d",
        "en3g",
        "en3k",
        "en3n",
        "en3s",
        "en3t",
        "en3x",
        "ep3h",
        "ep3p",
        "ep3r",
        "ep3s",
        "ep3t",
        "eq3u",
        "er3b",
        "er3c",
        "er3d",
        "er3f",
        "er3g",
        "er3k",
        "er3l",
        "er3m",
        "er3n",
        "er3p",
        "er3q",
        "er3r",
        "er3s",
        "er3t",
        "er3v",
        "er3w",
        "er3y",
        "er3z",
        "es3c",
        "es3h",
        "es3k",
        "es3l",
        "es3m",
        "es3n",
        "es3p",
        "es3q",
        "es3s",
        "es3t",
        "es3w",
        "et3c",
        "et3h",
        "et3l",
        "et3m",
        "et3n",
        "et3r",
        "et3s",
        "et3t",
        "et3w",
        "eu3d",
        "eu3g",
        "eu3l",
        "eu3n",
        "eu3r",
        "eu3s",
        "eu3t",
        "ev3e",
        "ev3i",
        "ew3",
        "ex3",
        "ey3",
        "ez3",
        "f1l",
        "f1r",
        "fa3",
        "fb3",
        "fc3",
        "fd3",
        "fe3",
        "ff3",
        "fg3",
        "fh3",
        "fi3",
        "fj3",
        "fk3",
        "fl3",
        "fm3",
        "fn3",
        "fo3",
        "fp3",
        "fq3",
        "fr3",
        "fs3",
        "ft3",
        "fu3",
        "fv3",
        "fw3",
        "fx3",
        "fy3",
        "fz3",
        "g1l",
        "g1n",
        "g1r",
        "ga3",
        "gb3",
        "gc3",
        "gd3",
        "ge3",
        "gf3",
        "gg3",
        "gh3",
        "gi3",
        "gj3",
        "gk3",
        "gl3",
        "gm3",
        "gn3",
        "go3",
        "gp3",
        "gq3",
        "gr3",
        "gs3",
        "gt3",
        "gu3",
        "gv3",
        "gw3",
        "gx3",
        "gy3",
        "gz3",
        "ha3",
        "hb3",
        "hc3",
        "hd3",
        "he3",
        "hf3",
        "hg3",
        "hh3",
        "hi3",
        "hj3",
        "hk3",
        "hl3",
        "hm3",
        "hn3",
        "ho3",
        "hp3",
        "hq3",
        "hr3",
        "hs3",
        "ht3",
        "hu3",
        "hv3",
        "hw3",
        "hx3",
        "hy3",
        "hz3",
        "i3b",
        "i3bl",
        "i3br",
        "i3c",
        "i3ch",
        "i3cl",
        "i3cr",
        "i3d",
        "i3dr",
        "i3f",
        "i3fl",
        "i3fr",
        "i3g",
        "i3gl",
        "i3gr",
        "i3l",
        "i3m",
        "i3n",
        "i3ph",
        "i3pl",
        "i3pr",
        "i3qu",
        "i3s",
        "i3sc",
        "i3sh",
        "i3sl",
        "i3sm",
        "i3sn",
        "i3sp",
        "i3sq",
        "i3st",
        "i3t",
        "i3th",
        "i3tl",
        "i3tr",
        "i3v",
        "i3x",
        "i3z",
        "ib3l",
        "ib3r",
        "ic3h",
        "ic3l",
        "ic3r",
        "id3d",
        "id3j",
        "id3m",
        "id3v",
        "if3f",
        "if3t",
        "ig3g",
        "ig3n",
        "ih3",
        "ii3l",
        "ii3m",
        "ii3n",
        "ii3r",
        "ii3s",
        "ii3t",
        "ij3",
        "ik3",
        "il3b",
        "il3c",
        "il3d",
        "il3f",
        "il3g",
        "il3k",
        "il3l",
        "il3m",
        "il3n",
        "il3p",
        "il3s",
        "il3t",
        "il3v",
        "il3w",
        "il3y",
        "il3z",
        "im3b",
        "im3m",
        "im3p",
        "in3c",
        "in3d",
        "in3g",
        "in3k",
        "in3n",
        "in3s",
        "in3t",
        "in3x",
        "ip3h",
        "ip3p",
        "ip3r",
        "ip3s",
        "ip3t",
        "iq3u",
        "ir3b",
        "ir3c",
        "ir3d",
        "ir3f",
        "ir3g",
        "ir3k",
        "ir3l",
        "ir3m",
        "ir3n",
        "ir3p",
        "ir3q",
        "ir3r",
        "ir3s",
        "ir3t",
        "ir3v",
        "ir3w",
        "ir3y",
        "ir3z",
        "is3c",
        "is3h",
        "is3k",
        "is3l",
        "is3m",
        "is3n",
        "is3p",
        "is3q",
        "is3s",
        "is3t",
        "is3w",
        "it3c",
        "it3h",
        "it3l",
        "it3m",
        "it3n",
        "it3r",
        "it3s",
        "it3t",
        "it3w",
        "iu3d",
        "iu3g",
        "iu3l",
        "iu3n",
        "iu3r",
        "iu3s",
        "iu3t",
        "iv3e",
        "iv3i",
        "iw3",
        "ix3",
        "iy3",
        "iz3",
        "ja3",
        "je3",
        "ji3",
        "jo3",
        "ju3",
        "ka3",
        "ke3",
        "ki3",
        "ko3",
        "ku3",
        "l1",
        "la3",
        "lb3",
        "lc3",
        "ld3",
        "le3",
        "lf3",
        "lg3",
        "lh3",
        "li3",
        "lj3",
        "lk3",
        "ll3",
        "lm3",
        "ln3",
        "lo3",
        "lp3",
        "lq3",
        "lr3",
        "ls3",
        "lt3",
        "lu3",
        "lv3",
        "lw3",
        "lx3",
        "ly3",
        "lz3",
        "ma3",
        "mb3",
        "mc3",
        "md3",
        "me3",
        "mf3",
        "mg3",
        "mh3",
        "mi3",
        "mj3",
        "mk3",
        "ml3",
        "mm3",
        "mn3",
        "mo3",
        "mp3",
        "mq3",
        "mr3",
        "ms3",
        "mt3",
        "mu3",
        "mv3",
        "mw3",
        "mx3",
        "my3",
        "mz3",
        "n1",
        "na3",
        "nb3",
        "nc3",
        "nd3",
        "ne3",
        "nf3",
        "ng3",
        "nh3",
        "ni3",
        "nj3",
        "nk3",
        "nl3",
        "nm3",
        "nn3",
        "no3",
        "np3",
        "nq3",
        "nr3",
        "ns3",
        "nt3",
        "nu3",
        "nv3",
        "nw3",
        "nx3",
        "ny3",
        "nz3",
        "o3b",
        "o3bl",
        "o3br",
        "o3c",
        "o3ch",
        "o3cl",
        "o3cr",
        "o3d",
        "o3dr",
        "o3f",
        "o3fl",
        "o3fr",
        "o3g",
        "o3gl",
        "o3gr",
        "o3l",
        "o3m",
        "o3n",
        "o3ph",
        "o3pl",
        "o3pr",
        "o3qu",
        "o3s",
        "o3sc",
        "o3sh",
        "o3sl",
        "o3sm",
        "o3sn",
        "o3sp",
        "o3sq",
        "o3st",
        "o3t",
        "o3th",
        "o3tl",
        "o3tr",
        "o3v",
        "o3x",
        "o3z",
        "ob3l",
        "ob3r",
        "oc3h",
        "oc3l",
        "oc3r",
        "od3d",
        "od3j",
        "od3m",
        "od3v",
        "of3f",
        "of3t",
        "og3g",
        "og3n",
        "oh3",
        "oi3l",
        "oi3m",
        "oi3n",
        "oi3r",
        "oi3s",
        "oi3t",
        "oj3",
        "ok3",
        "ol3b",
        "ol3c",
        "ol3d",
        "ol3f",
        "ol3g",
        "ol3k",
        "ol3l",
        "ol3m",
        "ol3n",
        "ol3p",
        "ol3s",
        "ol3t",
        "ol3v",
        "ol3w",
        "ol3y",
        "ol3z",
        "om3b",
        "om3m",
        "om3p",
        "on3c",
        "on3d",
        "on3g",
        "on3k",
        "on3n",
        "on3s",
        "on3t",
        "on3x",
        "op3h",
        "op3p",
        "op3r",
        "op3s",
        "op3t",
        "oq3u",
        "or3b",
        "or3c",
        "or3d",
        "or3f",
        "or3g",
        "or3k",
        "or3l",
        "or3m",
        "or3n",
        "or3p",
        "or3q",
        "or3r",
        "or3s",
        "or3t",
        "or3v",
        "or3w",
        "or3y",
        "or3z",
        "os3c",
        "os3h",
        "os3k",
        "os3l",
        "os3m",
        "os3n",
        "os3p",
        "os3q",
        "os3s",
        "os3t",
        "os3w",
        "ot3c",
        "ot3h",
        "ot3l",
        "ot3m",
        "ot3n",
        "ot3r",
        "ot3s",
        "ot3t",
        "ot3w",
        "ou3d",
        "ou3g",
        "ou3l",
        "ou3n",
        "ou3r",
        "ou3s",
        "ou3t",
        "ov3e",
        "ov3i",
        "ow3",
        "ox3",
        "oy3",
        "oz3",
        "p1h",
        "p1l",
        "p1r",
        "pa3",
        "pb3",
        "pc3",
        "pd3",
        "pe3",
        "pf3",
        "pg3",
        "ph3",
        "pi3",
        "pj3",
        "pk3",
        "pl3",
        "pm3",
        "pn3",
        "po3",
        "pp3",
        "pq3",
        "pr3",
        "ps3",
        "pt3",
        "pu3",
        "pv3",
        "pw3",
        "px3",
        "py3",
        "pz3",
        "qu3",
        "r1",
        "ra3",
        "rb3",
        "rc3",
        "rd3",
        "re3",
        "rf3",
        "rg3",
        "rh3",
        "ri3",
        "rj3",
        "rk3",
        "rl3",
        "rm3",
        "rn3",
        "ro3",
        "rp3",
        "rq3",
        "rr3",
        "rs3",
        "rt3",
        "ru3",
        "rv3",
        "rw3",
        "rx3",
        "ry3",
        "rz3",
        "s1c",
        "s1h",
        "s1k",
        "s1l",
        "s1m",
        "s1n",
        "s1p",
        "s1q",
        "s1t",
        "s1w",
        "sa3",
        "sb3",
        "sc3",
        "sd3",
        "se3",
        "sf3",
        "sg3",
        "sh3",
        "si3",
        "sj3",
        "sk3",
        "sl3",
        "sm3",
        "sn3",
        "so3",
        "sp3",
        "sq3",
        "sr3",
        "ss3",
        "st3",
        "su3",
        "sv3",
        "sw3",
        "sx3",
        "sy3",
        "sz3",
        "t1h",
        "t1l",
        "t1r",
        "t1w",
        "ta3",
        "tb3",
        "tc3",
        "td3",
        "te3",
        "tf3",
        "tg3",
        "th3",
        "ti3",
        "tj3",
        "tk3",
        "tl3",
        "tm3",
        "tn3",
        "to3",
        "tp3",
        "tq3",
        "tr3",
        "ts3",
        "tt3",
        "tu3",
        "tv3",
        "tw3",
        "tx3",
        "ty3",
        "tz3",
        "u3b",
        "u3bl",
        "u3br",
        "u3c",
        "u3ch",
        "u3cl",
        "u3cr",
        "u3d",
        "u3dr",
        "u3f",
        "u3fl",
        "u3fr",
        "u3g",
        "u3gl",
        "u3gr",
        "u3l",
        "u3m",
        "u3n",
        "u3ph",
        "u3pl",
        "u3pr",
        "u3qu",
        "u3s",
        "u3sc",
        "u3sh",
        "u3sl",
        "u3sm",
        "u3sn",
        "u3sp",
        "u3sq",
        "u3st",
        "u3t",
        "u3th",
        "u3tl",
        "u3tr",
        "u3v",
        "u3x",
        "u3z",
        "ub3l",
        "ub3r",
        "uc3h",
        "uc3l",
        "uc3r",
        "ud3d",
        "ud3j",
        "ud3m",
        "ud3v",
        "uf3f",
        "uf3t",
        "ug3g",
        "ug3n",
        "uh3",
        "ui3l",
        "ui3m",
        "ui3n",
        "ui3r",
        "ui3s",
        "ui3t",
        "uj3",
        "uk3",
        "ul3b",
        "ul3c",
        "ul3d",
        "ul3f",
        "ul3g",
        "ul3k",
        "ul3l",
        "ul3m",
        "ul3n",
        "ul3p",
        "ul3s",
        "ul3t",
        "ul3v",
        "ul3w",
        "ul3y",
        "ul3z",
        "um3b",
        "um3m",
        "um3p",
        "un3c",
        "un3d",
        "un3g",
        "un3k",
        "un3n",
        "un3s",
        "un3t",
        "un3x",
        "up3h",
        "up3p",
        "up3r",
        "up3s",
        "up3t",
        "uq3u",
        "ur3b",
        "ur3c",
        "ur3d",
        "ur3f",
        "ur3g",
        "ur3k",
        "ur3l",
        "ur3m",
        "ur3n",
        "ur3p",
        "ur3q",
        "ur3r",
        "ur3s",
        "ur3t",
        "ur3v",
        "ur3w",
        "ur3y",
        "ur3z",
        "us3c",
        "us3h",
        "us3k",
        "us3l",
        "us3m",
        "us3n",
        "us3p",
        "us3q",
        "us3s",
        "us3t",
        "us3w",
        "ut3c",
        "ut3h",
        "ut3l",
        "ut3m",
        "ut3n",
        "ut3r",
        "ut3s",
        "ut3t",
        "ut3w",
        "uu3d",
        "uu3g",
        "uu3l",
        "uu3n",
        "uu3r",
        "uu3s",
        "uu3t",
        "uv3e",
        "uv3i",
        "uw3",
        "ux3",
        "uy3",
        "uz3",
        "va3",
        "ve3",
        "vi3",
        "vo3",
        "vu3",
        "wa3",
        "we3",
        "wi3",
        "wo3",
        "wu3",
        "xa3",
        "xe3",
        "xi3",
        "xo3",
        "xu3",
        "ya3",
        "ye3",
        "yi3",
        "yo3",
        "yu3",
        "za3",
        "ze3",
        "zi3",
        "zo3",
        "zu3",
        "1ba",
        "1be",
        "1bi",
        "1bo",
        "1bu",
        "1ca",
        "1ce",
        "1ci",
        "1co",
        "1cu",
        "1da",
        "1de",
        "1di",
        "1do",
        "1du",
        "1fa",
        "1fe",
        "1fi",
        "1fo",
        "1fu",
        "1ga",
        "1ge",
        "1gi",
        "1go",
        "1gu",
        "1ha",
        "1he",
        "1hi",
        "1ho",
        "1hu",
        "1ja",
        "1je",
        "1ji",
        "1jo",
        "1ju",
        "1ka",
        "1ke",
        "1ki",
        "1ko",
        "1ku",
        "1la",
        "1le",
        "1li",
        "1lo",
        "1lu",
        "1ma",
        "1me",
        "1mi",
        "1mo",
        "1mu",
        "1na",
        "1ne",
        "1ni",
        "1no",
        "1nu",
        "1pa",
        "1pe",
        "1pi",
        "1po",
        "1pu",
        "1ra",
        "1re",
        "1ri",
        "1ro",
        "1ru",
        "1sa",
        "1se",
        "1si",
        "1so",
        "1su",
        "1ta",
        "1te",
        "1ti",
        "1to",
        "1tu",
        "1va",
        "1ve",
        "1vi",
        "1vo",
        "1vu",
        "1wa",
        "1we",
        "1wi",
        "1wo",
        "1wu",
        "1ya",
        "1ye",
        "1yi",
        "1yo",
        "1yu",
        "1za",
        "1ze",
        "1zi",
        "1zo",
        "1zu",
        "2.",
        "a2.",
        "b2.",
        "c2.",
        "d2.",
        "e2.",
        "f2.",
        "g2.",
        "h2.",
        "i2.",
        "j2.",
        "k2.",
        "l2.",
        "m2.",
        "n2.",
        "o2.",
        "p2.",
        "q2.",
        "r2.",
        "s2.",
        "t2.",
        "u2.",
        "v2.",
        "w2.",
        "x2.",
        "y2.",
        "z2.",
        ".2a",
        ".2b",
        ".2c",
        ".2d",
        ".2e",
        ".2f",
        ".2g",
        ".2h",
        ".2i",
        ".2j",
        ".2k",
        ".2l",
        ".2m",
        ".2n",
        ".2o",
        ".2p",
        ".2q",
        ".2r",
        ".2s",
        ".2t",
        ".2u",
        ".2v",
        ".2w",
        ".2x",
        ".2y",
        ".2z",
        "tion4",
        "sion4",
        "cian4",
        "tial4",
        "cial4",
        "gion4",
        "ious4",
        "eous4",
        "able4",
        "ible4",
        "ment4",
        "ness4",
        "less4",
        "ful4",
        "ing4.",
        "ed4.",
        "er4.",
        "est4.",
        "ly4.",
        "ty4.",
        "ry4.",
        "sy4.",
        "cy4.",
        "gy4.",
        "my4.",
        "ny4.",
        "py4.",
        "1tion",
        "1sion",
        "1cian",
        "1tial",
        "1cial",
        "1able",
        "1ible",
        "1ment",
        "1ness",
        "1less",
        "1ship",
        "1hood",
        "1ward",
        "1wise",
        "hy3phen",
        "al3go",
        "rith3m",
        "pro3gram",
        "cap3tion",
        "vid3eo",
        "tex3t",
        "lay3out",
        "ren3der",
        "en3gine",
        "clus3ter",
        "kara3oke",
    )

private val EN_EXCEPTIONS: Map<String, List<Int>> =
    mapOf(
        "hyphenation" to listOf(2, 6, 7),
        "algorithm" to listOf(2, 4, 6),
        "project" to listOf(3),
        "present" to listOf(3),
        "record" to listOf(3),
        "object" to listOf(2),
        "subject" to listOf(3),
        "content" to listOf(3),
        "table" to listOf(2),
        "computer" to listOf(3, 6),
        "video" to listOf(3),
        "caption" to listOf(3),
        "karaoke" to listOf(3, 5),
        "engine" to listOf(2),
        "rendering" to listOf(3, 6),
        "deterministic" to listOf(2, 5, 8, 10),
        "variable" to listOf(3, 5, 6),
        "typography" to listOf(2, 5, 7),
        "paragraph" to listOf(3, 4),
        "unicode" to listOf(3, 5),
        "grapheme" to listOf(5),
        "cluster" to listOf(4),
        "shaping" to listOf(4),
        "layout" to listOf(3),
        "timeline" to listOf(4),
        "subtitle" to listOf(3, 5),
        "language" to listOf(3, 5),
        "sentence" to listOf(3, 5),
        "syllable" to listOf(3, 5),
        "example" to listOf(2, 4),
        "important" to listOf(2, 5),
        "different" to listOf(3, 6),
        "available" to listOf(2, 5, 6),
        "development" to listOf(2, 5, 7),
        "information" to listOf(2, 5, 7),
        "education" to listOf(2, 4, 6),
        "generation" to listOf(3, 5, 7),
        "production" to listOf(3, 6),
        "direction" to listOf(2, 5),
        "character" to listOf(4, 6),
        "structure" to listOf(4, 6),
        "performance" to listOf(3, 6),
        "technology" to listOf(4, 6, 8),
        "community" to listOf(3, 5, 7),
        "experience" to listOf(2, 5, 7),
        "environment" to listOf(3, 6, 8),
        "international" to listOf(2, 5, 7, 9, 11),
        "understanding" to listOf(2, 5, 8, 10),
        "responsibility" to listOf(3, 6, 8, 10, 12),
        "opportunity" to listOf(3, 6, 8, 10),
        "university" to listOf(3, 6, 8),
        "professional" to listOf(3, 6, 8, 10),
        "particularly" to listOf(3, 6, 8, 10),
        "administration" to listOf(2, 5, 8, 10, 12),
        "representative" to listOf(3, 6, 8, 10, 12),
        "characteristic" to listOf(4, 6, 9, 11),
        "communication" to listOf(3, 5, 8, 10),
        "organization" to listOf(3, 5, 8, 10),
        "business" to listOf(4),
        "people" to listOf(3),
        "through" to emptyList(),
        "thought" to emptyList(),
        "strength" to emptyList(),
        "straight" to emptyList(),
        "world" to emptyList(),
        "school" to emptyList(),
        "spring" to emptyList(),
        "string" to emptyList(),
    )

/** Liang-pattern hyphenator with an exception dictionary. */
public class Hyphenator(
    private val patterns: List<String> = EN_PATTERNS,
    private val exceptions: Map<String, List<Int>> = EN_EXCEPTIONS,
    public val minPrefix: Int = 2,
    public val minSuffix: Int = 3,
) {
    // Trie node: children by char, pattern levels at terminal.
    private class Node {
        val children = HashMap<Char, Node>()
        var levels: IntArray? = null
    }

    private val root = Node()

    init {
        for (pattern in patterns) insert(pattern)
    }

    private fun insert(pattern: String) {
        val letters = StringBuilder()
        val levels = ArrayList<Int>()
        var pending = 0
        for (ch in pattern) {
            if (ch.isDigit()) {
                pending = ch - '0'
            } else {
                levels += pending
                pending = 0
                letters.append(ch)
            }
        }
        levels += pending
        var node = root
        for (ch in letters) {
            node = node.children.getOrPut(ch) { Node() }
        }
        val arr = levels.toIntArray()
        val existing = node.levels
        node.levels =
            if (existing == null) {
                arr
            } else {
                IntArray(
                    max(existing.size, arr.size),
                ) { i ->
                    max(
                        if (i < existing.size) existing[i] else 0,
                        if (i < arr.size) arr[i] else 0,
                    )
                }
            }
    }

    /**
     * Break positions inside [word] as letter counts from the start
     * (e.g. "hyphenation" -> [2, 6, 7] means hy-phen-a-tion points after
     * 2, 6 and 7 letters), honouring min prefix/suffix.
     */
    public fun breakPoints(word: String): List<Int> {
        val lettersOnly = word.filter { it.isLetter() }
        if (lettersOnly.length < minPrefix + minSuffix) return emptyList()
        val lower = lettersOnly.lowercase()
        exceptions[lower]?.let { points ->
            return points.filter {
                it >= minPrefix && lower.length - it >= minSuffix
            }
        }
        val padded = ".$lower."
        val levels = IntArray(padded.length + 1)
        for (start in padded.indices) {
            var node = root
            var i = start
            while (i < padded.length) {
                node = node.children[padded[i]] ?: break
                i++
                val patternLevels = node.levels
                if (patternLevels != null) {
                    for (k in patternLevels.indices) {
                        val pos = start + k
                        if (pos < levels.size &&
                            patternLevels[k] > levels[pos]
                        ) {
                            levels[pos] = patternLevels[k]
                        }
                    }
                }
            }
        }
        // levels[i] is the value between padded[i-1] and padded[i];
        // word letter count before that gap is i-1 (dot offset).
        val out = ArrayList<Int>()
        for (i in 1 until padded.length) {
            val letterCount = i - 1
            if (letterCount < minPrefix) continue
            if (lower.length - letterCount < minSuffix) continue
            if (levels[i] % 2 == 1) out += letterCount
        }
        return out
    }

    /** Word split into syllable-like fragments at its break points. */
    public fun fragments(word: String): List<String> {
        val points = breakPoints(word)
        if (points.isEmpty()) return listOf(word)
        val out = ArrayList<String>()
        var prev = 0
        for (point in points) {
            out += word.substring(prev, point)
            prev = point
        }
        out += word.substring(prev)
        return out
    }

    /** True when [word] can be hyphenated at all. */
    public fun canHyphenate(word: String): Boolean = breakPoints(word).isNotEmpty()
}

// ---------------------------------------------------------------------------
// Line breaking.
// ---------------------------------------------------------------------------

private data class BreakItem(
    val text: String,
    val widthEm: Double,
    val spaceBeforeEm: Double,
    val hyphenAfter: Boolean,
    val isSpace: Boolean,
)

/** Paragraph line breaker. Stateless; metrics injected per call. */
public object LineLayout {
    /** Width of [text] in em under [metrics] (shaped, kerned). */
    public fun measureEm(
        text: String,
        metrics: GlyphMetrics,
    ): Double = Shaper.measureEm(text, metrics)

    private fun items(
        text: String,
        metrics: GlyphMetrics,
        options: LayoutOptions,
        hyphenator: Hyphenator,
    ): List<BreakItem> {
        val spaceWidth = metrics.advanceEm(' '.code)
        val out = ArrayList<BreakItem>()
        val words = splitWords(text)
        var first = true
        for (word in words) {
            if (word == "\t") {
                out +=
                    BreakItem(
                        text = "\t",
                        widthEm = options.tabWidthEm,
                        spaceBeforeEm = 0.0,
                        hyphenAfter = false,
                        isSpace = true,
                    )
                first = true
                continue
            }
            val spaceBefore = if (first) 0.0 else spaceWidth
            first = false
            // Explicit hyphen / soft hyphen break opportunities.
            val segments = splitExplicit(word)
            if (segments.size > 1) {
                segments.forEachIndexed { i, segment ->
                    out +=
                        BreakItem(
                            text = segment,
                            widthEm = measureEm(segment.replace("\u00AD", ""), metrics),
                            spaceBeforeEm = if (i == 0) spaceBefore else 0.0,
                            hyphenAfter = false,
                            isSpace = false,
                        )
                }
                continue
            }
            val clean = word.replace("\u00AD", "")
            val points =
                if (options.hyphenate) {
                    hyphenator.breakPoints(clean)
                } else {
                    emptyList()
                }
            if (points.isEmpty()) {
                out +=
                    BreakItem(
                        text = clean,
                        widthEm = measureEm(clean, metrics),
                        spaceBeforeEm = spaceBefore,
                        hyphenAfter = false,
                        isSpace = false,
                    )
            } else {
                var prev = 0
                val hyphenWidth = metrics.advanceEm('-'.code)
                points.forEachIndexed { i, point ->
                    val fragment = clean.substring(prev, point)
                    out +=
                        BreakItem(
                            text = fragment,
                            widthEm = measureEm(fragment, metrics) + hyphenWidth,
                            spaceBeforeEm = if (i == 0) spaceBefore else 0.0,
                            hyphenAfter = true,
                            isSpace = false,
                        )
                    prev = point
                }
                val tail = clean.substring(prev)
                out +=
                    BreakItem(
                        text = tail,
                        widthEm = measureEm(tail, metrics),
                        spaceBeforeEm = 0.0,
                        hyphenAfter = false,
                        isSpace = false,
                    )
            }
        }
        return out
    }

    private fun splitWords(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (ch in text) {
            when {
                ch == '\t' -> {
                    if (current.isNotEmpty()) {
                        out += current.toString()
                        current.clear()
                    }
                    out += "\t"
                }
                ch.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        out += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private fun splitExplicit(word: String): List<String> {
        if (!word.contains('-') && !word.contains('\u00AD')) {
            return listOf(word)
        }
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (ch in word) {
            current.append(ch)
            if (ch == '-' || ch == '\u00AD') {
                out += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out.filter { it.isNotEmpty() }
    }

    /**
     * Lays out one paragraph (no hard newlines; split beforehand with
     * [layoutText]). Lines never split a grapheme cluster.
     */
    public fun layoutParagraph(
        text: String,
        metrics: GlyphMetrics,
        options: LayoutOptions,
        hyphenator: Hyphenator =
            Hyphenator(
                minPrefix = options.minHyphenPrefix,
                minSuffix = options.minHyphenSuffix,
            ),
    ): ParagraphLayout {
        val paragraphLevel = Bidi.paragraphLevel(text, options.baseDirection)
        val rtl = paragraphLevel % 2 == 1
        val breakItems = items(text, metrics, options, hyphenator)
        if (breakItems.isEmpty()) {
            return ParagraphLayout(emptyList(), options.maxWidthEm, rtl, 0.0)
        }
        val breaks =
            when (options.algorithm) {
                BreakAlgorithm.GREEDY -> greedyBreaks(breakItems, options)
                BreakAlgorithm.OPTIMAL -> optimalBreaks(breakItems, options)
            }
        return buildLayout(breakItems, breaks, options, rtl)
    }

    /** Lays out multi-paragraph text split on hard newlines. */
    public fun layoutText(
        text: String,
        metrics: GlyphMetrics,
        options: LayoutOptions,
    ): List<ParagraphLayout> = text.split('\n').map { layoutParagraph(it.trimEnd('\r'), metrics, options) }

    // Breaks are item indices where a new line starts; always starts at 0.
    private fun greedyBreaks(
        items: List<BreakItem>,
        options: LayoutOptions,
    ): List<Int> {
        val breaks = arrayListOf(0)
        var lineWidth = items[0].widthEm
        for (i in 1 until items.size) {
            val item = items[i]
            val candidate = lineWidth + item.spaceBeforeEm + item.widthEm
            if (candidate <= options.maxWidthEm + 1e-9) {
                lineWidth = candidate
            } else {
                breaks += i
                lineWidth = item.widthEm
            }
        }
        return breaks
    }

    private fun lineWidth(
        items: List<BreakItem>,
        from: Int,
        until: Int,
    ): Double {
        var width = 0.0
        for (i in from until until) {
            if (i > from) width += items[i].spaceBeforeEm
            width += items[i].widthEm
        }
        return width
    }

    private fun lineCost(
        items: List<BreakItem>,
        from: Int,
        until: Int,
        options: LayoutOptions,
        isLast: Boolean,
    ): Double {
        val width = lineWidth(items, from, until)
        val slack = options.maxWidthEm - width
        if (slack < -1e-9) {
            // Overflow: only allowed for a single unbreakable item.
            return if (until - from == 1) {
                1e6 + abs(slack) * 1e3
            } else {
                Double.POSITIVE_INFINITY
            }
        }
        var cost =
            if (isLast) {
                options.lastLinePenalty + slack * slack * 0.01
            } else {
                slack * slack * options.raggednessWeight
            }
        if (items[until - 1].hyphenAfter && !isLast) {
            cost += options.hyphenPenalty
        }
        return cost
    }

    private fun optimalBreaks(
        items: List<BreakItem>,
        options: LayoutOptions,
    ): List<Int> {
        val n = items.size
        val best = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
        val parent = IntArray(n + 1) { -1 }
        best[0] = 0.0
        for (until in 1..n) {
            var from = until - 1
            while (from >= 0) {
                if (best[from].isFinite()) {
                    val cost =
                        lineCost(
                            items,
                            from,
                            until,
                            options,
                            isLast = until == n,
                        )
                    if (cost.isFinite() && best[from] + cost < best[until]) {
                        best[until] = best[from] + cost
                        parent[until] = from
                    }
                }
                // Wider lines only get worse once far overfull.
                if (lineWidth(items, from, until) >
                    options.maxWidthEm * 1.5 &&
                    until - from > 1
                ) {
                    break
                }
                from--
            }
        }
        if (parent[n] == -1) return greedyBreaks(items, options)
        val breaks = ArrayList<Int>()
        var cursor = n
        while (cursor > 0) {
            val from = parent[cursor]
            breaks += from
            cursor = from
        }
        return breaks.asReversed()
    }

    private fun buildLayout(
        items: List<BreakItem>,
        breaks: List<Int>,
        options: LayoutOptions,
        rtl: Boolean,
    ): ParagraphLayout {
        val lines = ArrayList<LaidOutLine>()
        var totalCost = 0.0
        for (b in breaks.indices) {
            val from = breaks[b]
            val until = if (b + 1 < breaks.size) breaks[b + 1] else items.size
            val isLast = b == breaks.lastIndex
            val width = lineWidth(items, from, until)
            totalCost += lineCost(items, from, until, options, isLast)
            val hyphenated = items[until - 1].hyphenAfter && !isLast
            val text =
                buildString {
                    for (i in from until until) {
                        if (i > from && items[i].spaceBeforeEm > 0.0) append(' ')
                        append(items[i].text.replace("\u00AD", ""))
                    }
                    if (hyphenated) append('-')
                }
            val spaces =
                (from + 1 until until).count {
                    items[it].spaceBeforeEm > 0.0
                }
            val slack = max(0.0, options.maxWidthEm - width)
            val (xOffset, expansion) =
                when (options.alignment) {
                    TextAlignment.START -> (if (rtl) slack else 0.0) to 0.0
                    TextAlignment.END -> (if (rtl) 0.0 else slack) to 0.0
                    TextAlignment.CENTER -> (slack / 2.0) to 0.0
                    TextAlignment.JUSTIFY -> {
                        if (isLast || spaces == 0) {
                            (if (rtl) slack else 0.0) to 0.0
                        } else {
                            0.0 to slack / spaces
                        }
                    }
                }
            lines +=
                LaidOutLine(
                    text = text,
                    widthEm = width,
                    xOffsetEm = xOffset,
                    spaceExpansionEm = expansion,
                    hyphenated = hyphenated,
                    rtl = rtl,
                    isLastLine = isLast,
                )
        }
        return ParagraphLayout(lines, options.maxWidthEm, rtl, totalCost)
    }

    /**
     * Kashida elongation points in an Arabic word: indices after which a
     * tatweel (U+0640) may be inserted for justification. Follows the
     * usual preference: after dual-joining letters, not after alef-like
     * right-joiners, preferring positions before final forms.
     */
    public fun kashidaPoints(word: String): List<Int> {
        val cps = IntArray(word.codePointCount(0, word.length))
        var idx = 0
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            cps[idx++] = cp
            i += Character.charCount(cp)
        }
        val out = ArrayList<Int>()
        for (k in 0 until cps.size - 1) {
            val form = Shaper.arabicForm(cps, k)
            if (form == GlyphForm.INITIAL || form == GlyphForm.MEDIAL) {
                out += k + 1
            }
        }
        return out
    }

    /**
     * Inserts up to [count] tatweels into [word] at kashida points,
     * distributed from the last point backwards (preferred visually).
     * Returns the word unchanged when it has no kashida points.
     */
    public fun elongateArabic(
        word: String,
        count: Int,
    ): String {
        require(count >= 0) { "count must be >= 0" }
        if (count == 0) return word
        val points = kashidaPoints(word)
        if (points.isEmpty()) return word
        val perPoint = IntArray(points.size)
        var remaining = count
        var p = points.lastIndex
        while (remaining > 0) {
            perPoint[p]++
            remaining--
            p = if (p == 0) points.lastIndex else p - 1
        }
        val sb = StringBuilder()
        var cpIndex = 0
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            sb.appendCodePoint(cp)
            cpIndex++
            val pointIdx = points.indexOf(cpIndex)
            if (pointIdx >= 0) {
                repeat(perPoint[pointIdx]) { sb.append('\u0640') }
            }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /**
     * Truncates [text] to fit [maxWidthEm], adding [ellipsis] and never
     * splitting a cluster. Returns text unchanged when it already fits.
     */
    public fun ellipsize(
        text: String,
        metrics: GlyphMetrics,
        maxWidthEm: Double,
        ellipsis: String = "…",
    ): String {
        if (measureEm(text, metrics) <= maxWidthEm) return text
        val ellipsisWidth = measureEm(ellipsis, metrics)
        val budget = maxWidthEm - ellipsisWidth
        if (budget <= 0.0) return ellipsis
        val clusters = GraphemeSegmenter.segment(text)
        val sb = StringBuilder()
        var width = 0.0
        for (cluster in clusters) {
            val w = measureEm(cluster.text, metrics)
            if (width + w > budget) break
            sb.append(cluster.text)
            width += w
        }
        return sb.toString().trimEnd() + ellipsis
    }

    /** Minimum width (em) that avoids overflow: widest unbreakable word. */
    public fun minWidthEm(
        text: String,
        metrics: GlyphMetrics,
        options: LayoutOptions,
    ): Double {
        val hyphenator =
            Hyphenator(
                minPrefix = options.minHyphenPrefix,
                minSuffix = options.minHyphenSuffix,
            )
        val breakItems = items(text, metrics, options, hyphenator)
        return breakItems.maxOfOrNull { it.widthEm } ?: 0.0
    }

    /** Ideal width for balanced lines: total width / [targetLines]. */
    public fun balancedWidthEm(
        text: String,
        metrics: GlyphMetrics,
        targetLines: Int,
    ): Double {
        require(targetLines >= 1) { "targetLines must be >= 1" }
        val total = measureEm(text, metrics)
        return min(total, total / targetLines * 1.08)
    }
}
