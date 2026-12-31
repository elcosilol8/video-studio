package com.rotalex.videostudio.core.engine.text

/**
 * Simplified bidirectional algorithm (number 69, advanced text).
 *
 * A deterministic subset of Unicode UAX #9 covering what caption text
 * actually contains: one paragraph, implicit embedding levels, weak and
 * neutral resolution, bracket-pair neutral resolution (BD16-lite), number
 * handling for European/Arabic digits, and visual reordering (rule L2).
 * Explicit embedding/override controls (RLE/LRE/RLO/LRO/PDF) and isolates
 * are classified but treated as neutrals instead of opening a new level;
 * that limitation is deliberate and documented in docs/numero-69.md.
 *
 * Levels are computed per code point; [BidiResult.visualOrder] maps visual
 * positions back to logical code point indices so shaping and karaoke can
 * stay in logical order while rendering walks visual order.
 */

/** Bidi_Class values used by the simplified algorithm. */
public enum class BidiClass {
    L,
    R,
    AL,
    EN,
    ES,
    ET,
    AN,
    CS,
    B,
    S,
    WS,
    ON,
    NSM,
    BN,
    LRE,
    RLE,
    LRO,
    RLO,
    PDF,
    LRI,
    RLI,
    FSI,
    PDI,
}

/** Paragraph base direction. */
public enum class BaseDirection { LTR, RTL, AUTO }

/** Result of resolving one paragraph. */
public data class BidiResult(
    public val codePoints: IntArray,
    public val classes: List<BidiClass>,
    public val levels: IntArray,
    public val paragraphLevel: Int,
    /** Logical indices in visual (display) order. */
    public val visualOrder: IntArray,
) {
    /** True when the paragraph base direction is right-to-left. */
    public val isRtlParagraph: Boolean get() = paragraphLevel % 2 == 1

    /** Highest embedding level present, or the paragraph level if empty. */
    public val maxLevel: Int get() = levels.maxOrNull() ?: paragraphLevel

    /** Code points reordered into visual order (mirroring not applied). */
    public fun visualCodePoints(): IntArray = IntArray(visualOrder.size) { codePoints[visualOrder[it]] }

    /** Visual-order string with bracket mirroring applied. */
    public fun visualString(): String {
        val sb = StringBuilder()
        for (logical in visualOrder) {
            val cp = codePoints[logical]
            val shown =
                if (levels[logical] % 2 == 1) Bidi.mirrorOf(cp) else cp
            sb.appendCodePoint(shown)
        }
        return sb.toString()
    }

    /** Runs of equal level in visual order: (level, logical indices). */
    public fun visualRuns(): List<Pair<Int, List<Int>>> {
        if (visualOrder.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Int, MutableList<Int>>>()
        for (logical in visualOrder) {
            val level = levels[logical]
            val last = out.lastOrNull()
            if (last != null && last.first == level) {
                last.second += logical
            } else {
                out += level to mutableListOf(logical)
            }
        }
        return out.map { it.first to it.second.toList() }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BidiResult) return false
        return paragraphLevel == other.paragraphLevel &&
            codePoints.contentEquals(other.codePoints) &&
            classes == other.classes &&
            levels.contentEquals(other.levels) &&
            visualOrder.contentEquals(other.visualOrder)
    }

    override fun hashCode(): Int {
        var h = paragraphLevel
        h = 31 * h + codePoints.contentHashCode()
        h = 31 * h + classes.hashCode()
        h = 31 * h + levels.contentHashCode()
        h = 31 * h + visualOrder.contentHashCode()
        return h
    }
}

private fun cpRanges(vararg pairs: Int): List<IntRange> = (pairs.indices step 2).map { pairs[it]..pairs[it + 1] }

private fun List<IntRange>.has(cp: Int): Boolean {
    var lo = 0
    var hi = size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val r = this[mid]
        when {
            cp < r.first -> hi = mid - 1
            cp > r.last -> lo = mid + 1
            else -> return true
        }
    }
    return false
}

// Strong RTL: Hebrew letters, most Arabic letters are AL (below).
private val R_RANGES =
    cpRanges(
        0x0590,
        0x05FF,
        0x07C0,
        0x07FF,
        0xFB1D,
        0xFB4F,
        0x10800,
        0x10FFF,
        0x1E800,
        0x1EFFF,
    )

// Arabic letters (AL): Arabic, Arabic Supplement/Extended, presentation forms.
private val AL_RANGES =
    cpRanges(
        0x0600,
        0x06FF,
        0x0750,
        0x077F,
        0x08A0,
        0x08FF,
        0xFB50,
        0xFDFF,
        0xFE70,
        0xFEFF,
        0x10E60,
        0x10E7F,
        0x1EC70,
        0x1ECBF,
        0x1EE00,
        0x1EEFF,
    )

// Arabic-Indic digits are AN; extended Arabic-Indic (Persian/Urdu) too.
private val AN_RANGES = cpRanges(0x0660, 0x0669, 0x06F0, 0x06F9, 0x08E0, 0x08E9)

// Non-spacing marks (NSM) for the scripts captions use.
private val NSM_RANGES =
    cpRanges(
        0x0300,
        0x036F,
        0x0483,
        0x0489,
        0x0591,
        0x05BD,
        0x05BF,
        0x05BF,
        0x05C1,
        0x05C2,
        0x05C4,
        0x05C7,
        0x0610,
        0x061A,
        0x064B,
        0x065F,
        0x0670,
        0x0670,
        0x06D6,
        0x06DC,
        0x06DF,
        0x06E4,
        0x06E7,
        0x06E8,
        0x06EA,
        0x06ED,
        0x0711,
        0x0711,
        0x0730,
        0x074A,
        0x07A6,
        0x07B0,
        0x0816,
        0x0819,
        0x081B,
        0x0823,
        0x0825,
        0x0827,
        0x0829,
        0x082D,
        0x0859,
        0x085B,
        0x08E3,
        0x0902,
        0x093A,
        0x093A,
        0x093C,
        0x093C,
        0x0941,
        0x0948,
        0x094D,
        0x094D,
        0x0951,
        0x0957,
        0x0962,
        0x0963,
        0x0981,
        0x0981,
        0x09BC,
        0x09BC,
        0x09C1,
        0x09C4,
        0x09CD,
        0x09CD,
        0x09E2,
        0x09E3,
        0x0A01,
        0x0A02,
        0x0A3C,
        0x0A3C,
        0x0A41,
        0x0A42,
        0x0A47,
        0x0A48,
        0x0A4B,
        0x0A4D,
        0x0A51,
        0x0A51,
        0x0A70,
        0x0A71,
        0x0A75,
        0x0A75,
        0x0A81,
        0x0A82,
        0x0ABC,
        0x0ABC,
        0x0AC1,
        0x0AC5,
        0x0AC7,
        0x0AC8,
        0x0ACD,
        0x0ACD,
        0x0AE2,
        0x0AE3,
        0x0B01,
        0x0B01,
        0x0B3C,
        0x0B3C,
        0x0B3F,
        0x0B3F,
        0x0B41,
        0x0B44,
        0x0B4D,
        0x0B4D,
        0x0B56,
        0x0B56,
        0x0B62,
        0x0B63,
        0x0B82,
        0x0B82,
        0x0BC0,
        0x0BC0,
        0x0BCD,
        0x0BCD,
        0x0C3E,
        0x0C40,
        0x0C46,
        0x0C48,
        0x0C4A,
        0x0C4D,
        0x0C55,
        0x0C56,
        0x0C62,
        0x0C63,
        0x0C81,
        0x0C81,
        0x0CBC,
        0x0CBC,
        0x0CBF,
        0x0CBF,
        0x0CC6,
        0x0CC6,
        0x0CCC,
        0x0CCD,
        0x0CE2,
        0x0CE3,
        0x0D01,
        0x0D01,
        0x0D41,
        0x0D44,
        0x0D4D,
        0x0D4D,
        0x0D62,
        0x0D63,
        0x0DCA,
        0x0DCA,
        0x0DD2,
        0x0DD4,
        0x0DD6,
        0x0DD6,
        0x0E31,
        0x0E31,
        0x0E34,
        0x0E3A,
        0x0E47,
        0x0E4E,
        0x0EB1,
        0x0EB1,
        0x0EB4,
        0x0EB9,
        0x0EBB,
        0x0EBC,
        0x0EC8,
        0x0ECD,
        0x0F18,
        0x0F19,
        0x0F35,
        0x0F35,
        0x0F37,
        0x0F37,
        0x0F39,
        0x0F39,
        0x0F71,
        0x0F7E,
        0x0F80,
        0x0F84,
        0x0F86,
        0x0F87,
        0x0F8D,
        0x0F97,
        0x0F99,
        0x0FBC,
        0x0FC6,
        0x0FC6,
        0x102D,
        0x1030,
        0x1032,
        0x1037,
        0x1039,
        0x103A,
        0x103D,
        0x103E,
        0x1058,
        0x1059,
        0x105E,
        0x1060,
        0x1071,
        0x1074,
        0x1082,
        0x1082,
        0x1085,
        0x1086,
        0x108D,
        0x108D,
        0x109D,
        0x109D,
        0x135D,
        0x135F,
        0x1712,
        0x1714,
        0x1732,
        0x1734,
        0x1752,
        0x1753,
        0x1772,
        0x1773,
        0x17B4,
        0x17B5,
        0x17B7,
        0x17BD,
        0x17C6,
        0x17C6,
        0x17C9,
        0x17D3,
        0x17DD,
        0x17DD,
        0x180B,
        0x180D,
        0x18A9,
        0x18A9,
        0x1920,
        0x1922,
        0x1927,
        0x1928,
        0x1932,
        0x1932,
        0x1939,
        0x193B,
        0x1A17,
        0x1A18,
        0x1A1B,
        0x1A1B,
        0x1A56,
        0x1A56,
        0x1A58,
        0x1A5E,
        0x1A60,
        0x1A60,
        0x1A62,
        0x1A62,
        0x1A65,
        0x1A6C,
        0x1A73,
        0x1A7C,
        0x1A7F,
        0x1A7F,
        0x1AB0,
        0x1ABE,
        0x1B00,
        0x1B03,
        0x1B34,
        0x1B34,
        0x1B36,
        0x1B3A,
        0x1B3C,
        0x1B3C,
        0x1B42,
        0x1B42,
        0x1B6B,
        0x1B73,
        0x1B80,
        0x1B81,
        0x1BA2,
        0x1BA5,
        0x1BA8,
        0x1BA9,
        0x1BAB,
        0x1BAD,
        0x1BE6,
        0x1BE6,
        0x1BE8,
        0x1BE9,
        0x1BED,
        0x1BED,
        0x1BEF,
        0x1BF1,
        0x1C2C,
        0x1C33,
        0x1C36,
        0x1C37,
        0x1CD0,
        0x1CD2,
        0x1CD4,
        0x1CE0,
        0x1CE2,
        0x1CE8,
        0x1CED,
        0x1CED,
        0x1CF4,
        0x1CF4,
        0x1CF8,
        0x1CF9,
        0x1DC0,
        0x1DF5,
        0x1DFC,
        0x1DFF,
        0x20D0,
        0x20F0,
        0x2CEF,
        0x2CF1,
        0x2D7F,
        0x2D7F,
        0x2DE0,
        0x2DFF,
        0x302A,
        0x302D,
        0x3099,
        0x309A,
        0xA66F,
        0xA672,
        0xA674,
        0xA67D,
        0xA69E,
        0xA69F,
        0xA6F0,
        0xA6F1,
        0xA802,
        0xA802,
        0xA806,
        0xA806,
        0xA80B,
        0xA80B,
        0xA825,
        0xA826,
        0xA8C4,
        0xA8C4,
        0xA8E0,
        0xA8F1,
        0xA926,
        0xA92D,
        0xA947,
        0xA951,
        0xA980,
        0xA982,
        0xA9B3,
        0xA9B3,
        0xA9B6,
        0xA9B9,
        0xA9BC,
        0xA9BC,
        0xA9E5,
        0xA9E5,
        0xAA29,
        0xAA2E,
        0xAA31,
        0xAA32,
        0xAA35,
        0xAA36,
        0xAA43,
        0xAA43,
        0xAA4C,
        0xAA4C,
        0xAA7C,
        0xAA7C,
        0xAAB0,
        0xAAB0,
        0xAAB2,
        0xAAB4,
        0xAAB7,
        0xAAB8,
        0xAABE,
        0xAABF,
        0xAAC1,
        0xAAC1,
        0xAAEC,
        0xAAED,
        0xAAF6,
        0xAAF6,
        0xABE5,
        0xABE5,
        0xABE8,
        0xABE8,
        0xABED,
        0xABED,
        0xFB1E,
        0xFB1E,
        0xFE00,
        0xFE0F,
        0xFE20,
        0xFE2F,
        0x1F3FB,
        0x1F3FF,
        0xE0100,
        0xE01EF,
    )

private val MIRROR_PAIRS: Map<Int, Int> =
    buildMap {
        val pairs =
            listOf(
                '(' to ')',
                '[' to ']',
                '{' to '}',
                '<' to '>',
                '«' to '»',
                '‹' to '›',
                '⟨' to '⟩',
                '⟪' to '⟫',
                '⟦' to '⟧',
                '⟮' to '⟯',
                '⟬' to '⟭',
                '〈' to '〉',
                '❨' to '❩',
                '❪' to '❫',
                '❬' to '❭',
                '❮' to '❯',
                '❰' to '❱',
                '﹙' to '﹚',
                '﹛' to '﹜',
                '﹝' to '﹞',
                '（' to '）',
                '［' to '］',
                '｛' to '｝',
                '｟' to '｠',
                '⦅' to '⦆',
                '⦇' to '⦈',
                '⦉' to '⦊',
                '⦋' to '⦌',
                '⦍' to '⦎',
                '⦏' to '⦐',
                '⦑' to '⦒',
                '⦓' to '⦔',
                '⦕' to '⦖',
                '⦗' to '⦘',
                '⧘' to '⧙',
                '⧚' to '⧛',
                '⧼' to '⧽',
                '⸢' to '⸣',
                '⸤' to '⸥',
                '⸦' to '⸧',
                '⸨' to '⸩',
            )
        for ((open, close) in pairs) {
            put(open.code, close.code)
            put(close.code, open.code)
        }
    }

private val OPEN_BRACKETS: Set<Int> =
    setOf(
        '(',
        '[',
        '{',
        '<',
        '«',
        '‹',
        '⟨',
        '⟪',
        '⟦',
        '⟮',
        '⟬',
        '〈',
        '❨',
        '❪',
        '❬',
        '❮',
        '❰',
        '﹙',
        '﹛',
        '﹝',
        '（',
        '［',
        '｛',
        '｟',
        '⦅',
        '⦇',
        '⦉',
        '⦋',
        '⦍',
        '⦏',
        '⦑',
        '⦓',
        '⦕',
        '⦗',
        '⧘',
        '⧚',
        '⧼',
        '⸢',
        '⸤',
        '⸦',
        '⸨',
    ).map { it.code }.toSet()

/** Simplified UAX #9 resolver. Stateless and deterministic. */
public object Bidi {
    /** Bidi_Class of one code point under the simplified tables. */
    public fun classOf(cp: Int): BidiClass =
        when {
            cp == 0x0A || cp == 0x0D || cp == 0x2029 -> BidiClass.B
            cp == 0x09 || cp == 0x0B || cp == 0x1F || cp == 0x2028 -> BidiClass.S
            cp == 0x20 ||
                cp == 0xA0 ||
                cp in 0x2000..0x200A ||
                cp == 0x202F ||
                cp == 0x205F ||
                cp == 0x3000 -> BidiClass.WS
            cp in 0x30..0x39 || cp in 0xFF10..0xFF19 -> BidiClass.EN
            cp == '+'.code || cp == '-'.code || cp == 0x2212 -> BidiClass.ES
            cp == '#'.code ||
                cp == '$'.code ||
                cp == '%'.code ||
                cp == 0x00A2 ||
                cp == 0x00A3 ||
                cp == 0x00A4 ||
                cp == 0x00A5 ||
                cp == 0x00B0 ||
                cp == 0x2030 ||
                cp == 0x2031 ||
                cp == 0x20A0 ||
                cp in 0x20A1..0x20BF -> BidiClass.ET
            cp == ','.code ||
                cp == '.'.code ||
                cp == '/'.code ||
                cp == ':'.code ||
                cp == 0x00A0 &&
                false ||
                cp == 0x060C ||
                cp == 0x060D ||
                cp == 0x066B ||
                cp == 0x066C ||
                cp == 0xFE50 ||
                cp == 0xFE54 ||
                cp == 0xFF0C ||
                cp == 0xFF0E ||
                cp == 0xFF1A -> BidiClass.CS
            cp == 0x202A -> BidiClass.LRE
            cp == 0x202B -> BidiClass.RLE
            cp == 0x202D -> BidiClass.LRO
            cp == 0x202E -> BidiClass.RLO
            cp == 0x202C -> BidiClass.PDF
            cp == 0x2066 -> BidiClass.LRI
            cp == 0x2067 -> BidiClass.RLI
            cp == 0x2068 -> BidiClass.FSI
            cp == 0x2069 -> BidiClass.PDI
            cp == 0x200C ||
                cp == 0x200D ||
                cp == 0x00AD ||
                cp == 0x061C ||
                cp in 0x2060..0x2064 ||
                cp in 0x206A..0x206F ||
                cp == 0xFEFF -> BidiClass.BN
            AN_RANGES.has(cp) -> BidiClass.AN
            NSM_RANGES.has(cp) -> BidiClass.NSM
            AL_RANGES.has(cp) -> BidiClass.AL
            R_RANGES.has(cp) -> BidiClass.R
            Character.isLetter(cp) || Character.isDigit(cp) -> BidiClass.L
            else -> BidiClass.ON
        }

    /** Mirrored counterpart of [cp] at an odd level, or [cp] itself. */
    public fun mirrorOf(cp: Int): Int = MIRROR_PAIRS[cp] ?: cp

    /** True when [cp] is an opening bracket for pair resolution. */
    public fun isOpenBracket(cp: Int): Boolean = cp in OPEN_BRACKETS

    /** True when [cp] is a closing bracket for pair resolution. */
    public fun isCloseBracket(cp: Int): Boolean = cp in MIRROR_PAIRS && cp !in OPEN_BRACKETS

    /**
     * Paragraph level from rules P2/P3: first strong character decides,
     * unless [base] forces a direction. Defaults to LTR when no strong
     * character exists.
     */
    public fun paragraphLevel(
        text: String,
        base: BaseDirection,
    ): Int {
        when (base) {
            BaseDirection.LTR -> return 0
            BaseDirection.RTL -> return 1
            BaseDirection.AUTO -> Unit
        }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when (classOf(cp)) {
                BidiClass.L -> return 0
                BidiClass.R, BidiClass.AL -> return 1
                else -> Unit
            }
            i += Character.charCount(cp)
        }
        return 0
    }

    /** Resolves levels and visual order for one paragraph of [text]. */
    public fun resolve(
        text: String,
        base: BaseDirection = BaseDirection.AUTO,
    ): BidiResult {
        val cps = codePointsOf(text)
        return resolveCodePoints(cps, paragraphLevel(text, base))
    }

    /** Resolves pre-split [codePoints] at an explicit [paragraphLevel]. */
    public fun resolveCodePoints(
        codePoints: IntArray,
        paragraphLevel: Int,
    ): BidiResult {
        require(paragraphLevel in 0..1) { "paragraphLevel must be 0 or 1" }
        val n = codePoints.size
        val original = List(n) { classOf(codePoints[it]) }
        if (n == 0) {
            return BidiResult(
                codePoints,
                original,
                IntArray(0),
                paragraphLevel,
                IntArray(0),
            )
        }
        val types = original.toMutableList()
        val sos: BidiClass = if (paragraphLevel % 2 == 0) BidiClass.L else BidiClass.R
        val eos = sos

        resolveWeak(types, sos)
        resolveBrackets(codePoints, types, sos)
        resolveNeutrals(types, sos, eos)
        val levels = implicitLevels(types, paragraphLevel)
        resetTrailingWhitespace(original, levels, paragraphLevel)
        val visual = visualOrder(levels)
        return BidiResult(codePoints.copyOf(), original, levels, paragraphLevel, visual)
    }

    private fun codePointsOf(text: String): IntArray {
        val out = IntArray(text.codePointCount(0, text.length))
        var idx = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            out[idx++] = cp
            i += Character.charCount(cp)
        }
        return out
    }

    // W1-W7 weak resolution, in order, over the mutable type list.
    private fun resolveWeak(
        types: MutableList<BidiClass>,
        sos: BidiClass,
    ) {
        val n = types.size
        // W1: NSM takes the type of the previous character (sos at start).
        for (i in 0 until n) {
            if (types[i] == BidiClass.NSM) {
                types[i] = if (i == 0) sos else types[i - 1]
            }
        }
        // W2: EN with AL as last strong becomes AN.
        var lastStrong = sos
        for (i in 0 until n) {
            when (types[i]) {
                BidiClass.L, BidiClass.R, BidiClass.AL -> lastStrong = types[i]
                BidiClass.EN ->
                    if (lastStrong == BidiClass.AL) types[i] = BidiClass.AN
                else -> Unit
            }
        }
        // W3: all AL become R.
        for (i in 0 until n) {
            if (types[i] == BidiClass.AL) types[i] = BidiClass.R
        }
        // W4: single ES/CS between numbers of the same kind joins them.
        for (i in 1 until n - 1) {
            val t = types[i]
            if (t == BidiClass.ES &&
                types[i - 1] == BidiClass.EN &&
                types[i + 1] == BidiClass.EN
            ) {
                types[i] = BidiClass.EN
            }
            if (t == BidiClass.CS &&
                types[i - 1] == types[i + 1] &&
                (types[i - 1] == BidiClass.EN || types[i - 1] == BidiClass.AN)
            ) {
                types[i] = types[i - 1]
            }
        }
        // W5: a run of ET adjacent to EN becomes EN.
        var i = 0
        while (i < n) {
            if (types[i] == BidiClass.ET) {
                var j = i
                while (j < n && types[j] == BidiClass.ET) j++
                val before = if (i > 0) types[i - 1] else null
                val after = if (j < n) types[j] else null
                if (before == BidiClass.EN || after == BidiClass.EN) {
                    for (k in i until j) types[k] = BidiClass.EN
                }
                i = j
            } else {
                i++
            }
        }
        // W6: remaining ES/ET/CS become ON.
        for (k in 0 until n) {
            if (types[k] == BidiClass.ES ||
                types[k] == BidiClass.ET ||
                types[k] == BidiClass.CS
            ) {
                types[k] = BidiClass.ON
            }
        }
        // W7: EN with L as last strong becomes L.
        lastStrong = sos
        for (k in 0 until n) {
            when (types[k]) {
                BidiClass.L, BidiClass.R -> lastStrong = types[k]
                BidiClass.EN ->
                    if (lastStrong == BidiClass.L) types[k] = BidiClass.L
                else -> Unit
            }
        }
    }

    private fun isNeutral(t: BidiClass): Boolean =
        t == BidiClass.ON ||
            t == BidiClass.WS ||
            t == BidiClass.B ||
            t == BidiClass.S ||
            t == BidiClass.BN ||
            t == BidiClass.LRE ||
            t == BidiClass.RLE ||
            t == BidiClass.LRO ||
            t == BidiClass.RLO ||
            t == BidiClass.PDF ||
            t == BidiClass.LRI ||
            t == BidiClass.RLI ||
            t == BidiClass.FSI ||
            t == BidiClass.PDI

    private fun strongDirection(t: BidiClass): BidiClass? =
        when (t) {
            BidiClass.L -> BidiClass.L
            BidiClass.R, BidiClass.EN, BidiClass.AN -> BidiClass.R
            else -> null
        }

    // BD16-lite + N0: bracket pairs enclosing strong text take the
    // direction of that text when it matches the embedding direction,
    // otherwise the opposite when the preceding strong context matches.
    private fun resolveBrackets(
        cps: IntArray,
        types: MutableList<BidiClass>,
        sos: BidiClass,
    ) {
        val pairs = bracketPairs(cps, types)
        val embedding = sos
        for ((open, close) in pairs.sortedBy { it.first }) {
            var enclosed: BidiClass? = null
            var enclosedOpposite = false
            for (k in open + 1 until close) {
                val d = strongDirection(types[k]) ?: continue
                if (d == embedding) {
                    enclosed = d
                    break
                }
                enclosedOpposite = true
            }
            val resolved: BidiClass? =
                when {
                    enclosed != null -> enclosed
                    enclosedOpposite -> {
                        var preceding: BidiClass? = null
                        var k = open - 1
                        while (k >= 0) {
                            val d = strongDirection(types[k])
                            if (d != null) {
                                preceding = d
                                break
                            }
                            k--
                        }
                        val opposite =
                            if (embedding == BidiClass.L) BidiClass.R else BidiClass.L
                        if (preceding == opposite) opposite else embedding
                    }
                    else -> null
                }
            if (resolved != null) {
                types[open] = resolved
                types[close] = resolved
                // NSM-like neutrals directly after the brackets follow.
                var k = open + 1
                while (k < close && isNeutral(types[k])) types[k++] = resolved
                k = close - 1
                while (k > open && isNeutral(types[k])) types[k--] = resolved
            }
        }
    }

    /** Matching bracket pairs (open, close) by stack scan, BD16-lite. */
    public fun bracketPairs(
        codePoints: IntArray,
        types: List<BidiClass>? = null,
    ): List<Pair<Int, Int>> {
        val stack = ArrayList<Int>()
        val pairs = ArrayList<Pair<Int, Int>>()
        for (i in codePoints.indices) {
            val cp = codePoints[i]
            if (types != null && types[i] != BidiClass.ON) continue
            when {
                isOpenBracket(cp) -> {
                    if (stack.size < 63) stack += i
                }
                isCloseBracket(cp) -> {
                    val expectedOpen = mirrorOf(cp)
                    var matchPos = -1
                    for (s in stack.indices.reversed()) {
                        if (codePoints[stack[s]] == expectedOpen) {
                            matchPos = s
                            break
                        }
                    }
                    if (matchPos >= 0) {
                        pairs += stack[matchPos] to i
                        while (stack.size > matchPos) {
                            stack.removeAt(stack.size - 1)
                        }
                    }
                }
            }
        }
        return pairs
    }

    // N1/N2: neutral runs between same-direction strongs take that
    // direction; otherwise the embedding direction.
    private fun resolveNeutrals(
        types: MutableList<BidiClass>,
        sos: BidiClass,
        eos: BidiClass,
    ) {
        val n = types.size
        var i = 0
        while (i < n) {
            if (!isNeutral(types[i])) {
                i++
                continue
            }
            var j = i
            while (j < n && isNeutral(types[j])) j++
            val before =
                if (i == 0) sos else strongDirection(types[i - 1]) ?: sos
            val after =
                if (j == n) eos else strongDirection(types[j]) ?: eos
            val resolved = if (before == after) before else sos
            for (k in i until j) types[k] = resolved
            i = j
        }
    }

    // I1/I2 implicit levels from the paragraph level.
    private fun implicitLevels(
        types: List<BidiClass>,
        paragraphLevel: Int,
    ): IntArray {
        val levels = IntArray(types.size)
        for (i in types.indices) {
            levels[i] =
                if (paragraphLevel % 2 == 0) {
                    when (types[i]) {
                        BidiClass.R -> paragraphLevel + 1
                        BidiClass.AN, BidiClass.EN -> paragraphLevel + 2
                        else -> paragraphLevel
                    }
                } else {
                    when (types[i]) {
                        BidiClass.L, BidiClass.EN, BidiClass.AN ->
                            paragraphLevel + 1
                        else -> paragraphLevel
                    }
                }
        }
        return levels
    }

    // L1: segment/paragraph separators and trailing whitespace reset to
    // the paragraph level.
    private fun resetTrailingWhitespace(
        original: List<BidiClass>,
        levels: IntArray,
        paragraphLevel: Int,
    ) {
        var i = levels.size - 1
        while (i >= 0) {
            val t = original[i]
            if (t == BidiClass.WS || t == BidiClass.B || t == BidiClass.S) {
                levels[i] = paragraphLevel
                i--
            } else {
                break
            }
        }
        for (k in original.indices) {
            if (original[k] == BidiClass.B || original[k] == BidiClass.S) {
                levels[k] = paragraphLevel
            }
        }
    }

    /** Rule L2: reverse contiguous runs from the highest level down. */
    public fun visualOrder(levels: IntArray): IntArray {
        val order = IntArray(levels.size) { it }
        if (levels.isEmpty()) return order
        val maxLevel = levels.max()
        val minOdd = levels.filter { it % 2 == 1 }.minOrNull() ?: return order
        var level = maxLevel
        while (level >= minOdd) {
            var i = 0
            while (i < order.size) {
                if (levels[order[i]] >= level) {
                    var j = i
                    while (j < order.size && levels[order[j]] >= level) j++
                    reverseRange(order, i, j)
                    i = j
                } else {
                    i++
                }
            }
            level--
        }
        return order
    }

    private fun reverseRange(
        a: IntArray,
        from: Int,
        until: Int,
    ) {
        var i = from
        var j = until - 1
        while (i < j) {
            val tmp = a[i]
            a[i] = a[j]
            a[j] = tmp
            i++
            j--
        }
    }

    /** Splits [text] into directional runs in logical order. */
    public fun logicalRuns(
        text: String,
        base: BaseDirection = BaseDirection.AUTO,
    ): List<DirectionalRun> {
        val result = resolve(text, base)
        if (result.levels.isEmpty()) return emptyList()
        val runs = ArrayList<DirectionalRun>()
        var start = 0
        for (i in 1..result.levels.size) {
            if (i == result.levels.size ||
                result.levels[i] != result.levels[start]
            ) {
                runs +=
                    DirectionalRun(
                        level = result.levels[start],
                        startCodePoint = start,
                        endCodePointExclusive = i,
                        text =
                            buildString {
                                for (k in start until i) {
                                    appendCodePoint(result.codePoints[k])
                                }
                            },
                    )
                start = i
            }
        }
        return runs
    }

    /** True when [text] contains any strong RTL character. */
    public fun containsRtl(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val c = classOf(cp)
            if (c == BidiClass.R || c == BidiClass.AL) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /** True when [text] mixes strong LTR and strong RTL characters. */
    public fun isMixedDirection(text: String): Boolean {
        var ltr = false
        var rtl = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when (classOf(cp)) {
                BidiClass.L -> ltr = true
                BidiClass.R, BidiClass.AL -> rtl = true
                else -> Unit
            }
            i += Character.charCount(cp)
        }
        return ltr && rtl
    }
}

/** A maximal run of equal embedding level in logical order. */
public data class DirectionalRun(
    public val level: Int,
    public val startCodePoint: Int,
    public val endCodePointExclusive: Int,
    public val text: String,
) {
    /** True when this run is displayed right-to-left. */
    public val isRtl: Boolean get() = level % 2 == 1

    /** Number of code points in the run. */
    public val length: Int get() = endCodePointExclusive - startCodePoint
}
