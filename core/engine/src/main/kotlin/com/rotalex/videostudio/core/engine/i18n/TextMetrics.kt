package com.rotalex.videostudio.core.engine.i18n

/**
 * Text measurement for subtitles and captions: grapheme-ish counting,
 * East-Asian display width, script detection and bidi safety.
 *
 * Counting UTF-16 units is wrong for reading-speed checks (an emoji or a
 * decomposed accent is one visible character), and counting code points
 * is still wrong for ZWJ sequences and combining marks. This file
 * implements the practical subset of UAX #29 grapheme clustering that
 * caption text needs, deterministically and without ICU.
 */

/** Unicode script buckets relevant to caption layout decisions. */
enum class ScriptKind {
    LATIN,
    CYRILLIC,
    GREEK,
    ARABIC,
    HEBREW,
    DEVANAGARI,
    BENGALI,
    TAMIL,
    TELUGU,
    THAI,
    HANGUL,
    HIRAGANA,
    KATAKANA,
    HAN,
    ARMENIAN,
    GEORGIAN,
    ETHIOPIC,
    COMMON,
    UNKNOWN,
    ;

    /** True for scripts written right to left. */
    val isRtl: Boolean get() = this == ARABIC || this == HEBREW

    /** True for scripts that do not separate words with spaces. */
    val isSpaceless: Boolean
        get() = this == HAN || this == HIRAGANA || this == KATAKANA || this == THAI

    /** True for scripts whose glyphs are typically double width. */
    val isWide: Boolean
        get() = this == HAN || this == HIRAGANA || this == KATAKANA || this == HANGUL
}

object TextMetrics {
    /** Zero-width joiner, the glue of emoji sequences. */
    const val ZWJ: Char = '‍'

    /** Unicode bidi isolates: first-strong, left-to-right, right-to-left. */
    const val FSI: Char = '⁨'
    const val LRI: Char = '⁦'
    const val RLI: Char = '⁧'
    const val PDI: Char = '⁩'

    /** Left-to-right and right-to-left marks. */
    const val LRM: Char = '‎'
    const val RLM: Char = '‏'

    private fun isCombining(cp: Int): Boolean =
        cp in 0x0300..0x036F ||
            // combining diacritical marks
            cp in 0x0483..0x0489 ||
            cp in 0x0591..0x05BD ||
            cp == 0x05BF ||
            cp in 0x05C1..0x05C2 ||
            cp in 0x05C4..0x05C7 ||
            cp in 0x0610..0x061A ||
            cp in 0x064B..0x065F ||
            cp == 0x0670 ||
            cp in 0x06D6..0x06DC ||
            cp in 0x06DF..0x06E4 ||
            cp in 0x06E7..0x06E8 ||
            cp in 0x06EA..0x06ED ||
            cp in 0x0711..0x0711 ||
            cp in 0x0730..0x074A ||
            cp in 0x07A6..0x07B0 ||
            cp in 0x0816..0x0819 ||
            cp in 0x081B..0x0823 ||
            cp in 0x0859..0x085B ||
            cp in 0x08E3..0x0902 ||
            cp == 0x093A ||
            cp == 0x093C ||
            cp in 0x0941..0x0948 ||
            cp in 0x094D..0x094D ||
            cp in 0x0951..0x0957 ||
            cp in 0x0962..0x0963 ||
            cp in 0x0981..0x0981 ||
            cp == 0x09BC ||
            cp in 0x09C1..0x09C4 ||
            cp == 0x09CD ||
            cp in 0x09E2..0x09E3 ||
            cp in 0x0A01..0x0A02 ||
            cp == 0x0A3C ||
            cp in 0x0A41..0x0A42 ||
            cp in 0x0A47..0x0A48 ||
            cp in 0x0A4B..0x0A4D ||
            cp in 0x0A51..0x0A51 ||
            cp in 0x0A70..0x0A71 ||
            cp == 0x0A75 ||
            cp in 0x0A81..0x0A82 ||
            cp == 0x0ABC ||
            cp in 0x0AC1..0x0AC5 ||
            cp in 0x0AC7..0x0AC8 ||
            cp == 0x0ACD ||
            cp in 0x0AE2..0x0AE3 ||
            cp in 0x0B01..0x0B01 ||
            cp == 0x0B3C ||
            cp in 0x0B3F..0x0B3F ||
            cp in 0x0B41..0x0B44 ||
            cp == 0x0B4D ||
            cp in 0x0B56..0x0B56 ||
            cp in 0x0B62..0x0B63 ||
            cp == 0x0B82 ||
            cp == 0x0BC0 ||
            cp == 0x0BCD ||
            cp in 0x0C3E..0x0C40 ||
            cp in 0x0C46..0x0C48 ||
            cp in 0x0C4A..0x0C4D ||
            cp in 0x0C55..0x0C56 ||
            cp in 0x0C62..0x0C63 ||
            cp in 0x0C81..0x0C81 ||
            cp == 0x0CBC ||
            cp == 0x0CBF ||
            cp == 0x0CC6 ||
            cp in 0x0CCC..0x0CCD ||
            cp in 0x0CE2..0x0CE3 ||
            cp in 0x0D01..0x0D01 ||
            cp in 0x0D41..0x0D44 ||
            cp == 0x0D4D ||
            cp in 0x0D62..0x0D63 ||
            cp in 0x0DCA..0x0DCA ||
            cp in 0x0DD2..0x0DD4 ||
            cp == 0x0DD6 ||
            cp in 0x0E31..0x0E31 ||
            cp in 0x0E34..0x0E3A ||
            cp in 0x0E47..0x0E4E ||
            cp in 0x0EB1..0x0EB1 ||
            cp in 0x0EB4..0x0EB9 ||
            cp in 0x0EBB..0x0EBC ||
            cp in 0x0EC8..0x0ECD ||
            cp in 0x0F18..0x0F19 ||
            cp == 0x0F35 ||
            cp == 0x0F37 ||
            cp == 0x0F39 ||
            cp in 0x0F71..0x0F7E ||
            cp in 0x0F80..0x0F84 ||
            cp in 0x0F86..0x0F87 ||
            cp in 0x0F8D..0x0F97 ||
            cp in 0x0F99..0x0FBC ||
            cp == 0x0FC6 ||
            cp in 0x102D..0x1030 ||
            cp in 0x1032..0x1037 ||
            cp in 0x1039..0x103A ||
            cp in 0x103D..0x103E ||
            cp in 0x1058..0x1059 ||
            cp in 0x105E..0x1060 ||
            cp in 0x1071..0x1074 ||
            cp == 0x1082 ||
            cp in 0x1085..0x1086 ||
            cp == 0x108D ||
            cp == 0x109D ||
            cp in 0x1160..0x11FF ||
            // Hangul jamo medial vowels / final jamo
            cp in 0x135D..0x135F ||
            cp in 0x1712..0x1714 ||
            cp in 0x1732..0x1734 ||
            cp in 0x1752..0x1753 ||
            cp in 0x1772..0x1773 ||
            cp in 0x17B4..0x17B5 ||
            cp in 0x17B7..0x17BD ||
            cp == 0x17C6 ||
            cp in 0x17C9..0x17D3 ||
            cp == 0x17DD ||
            cp in 0x180B..0x180E ||
            cp in 0x18A9..0x18A9 ||
            cp in 0x1920..0x1922 ||
            cp in 0x1927..0x1928 ||
            cp == 0x1932 ||
            cp in 0x1939..0x193B ||
            cp in 0x1A17..0x1A18 ||
            cp in 0x1A1B..0x1A1B ||
            cp in 0x1A56..0x1A56 ||
            cp in 0x1A58..0x1A5E ||
            cp == 0x1A60 ||
            cp == 0x1A62 ||
            cp in 0x1A65..0x1A6C ||
            cp in 0x1A73..0x1A7C ||
            cp == 0x1A7F ||
            cp in 0x1AB0..0x1ABE ||
            cp in 0x1B00..0x1B03 ||
            cp == 0x1B34 ||
            cp in 0x1B36..0x1B3A ||
            cp == 0x1B3C ||
            cp == 0x1B42 ||
            cp in 0x1B6B..0x1B73 ||
            cp in 0x1B80..0x1B81 ||
            cp in 0x1BA2..0x1BA5 ||
            cp in 0x1BA8..0x1BA9 ||
            cp == 0x1BAB ||
            cp in 0x1BE6..0x1BE6 ||
            cp in 0x1BE8..0x1BE9 ||
            cp == 0x1BED ||
            cp in 0x1BEF..0x1BF1 ||
            cp in 0x1C2C..0x1C33 ||
            cp in 0x1C36..0x1C37 ||
            cp in 0x1CD0..0x1CD2 ||
            cp in 0x1CD4..0x1CE0 ||
            cp in 0x1CE2..0x1CE8 ||
            cp in 0x1CED..0x1CED ||
            cp in 0x1CF4..0x1CF4 ||
            cp in 0x1CF8..0x1CF9 ||
            cp in 0x1DC0..0x1DF5 ||
            cp in 0x1DFC..0x1DFF ||
            cp in 0x20D0..0x20F0 ||
            // combining marks for symbols
            cp in 0x2CEF..0x2CF1 ||
            cp in 0x2D7F..0x2D7F ||
            cp in 0x2DE0..0x2DFF ||
            cp in 0x302A..0x302D ||
            cp in 0x3099..0x309A ||
            cp in 0xA66F..0xA672 ||
            cp in 0xA674..0xA67D ||
            cp == 0xA69E ||
            cp == 0xA69F ||
            cp in 0xA6F0..0xA6F1 ||
            cp in 0xA802..0xA802 ||
            cp == 0xA806 ||
            cp == 0xA80B ||
            cp in 0xA825..0xA826 ||
            cp in 0xA8C4..0xA8C4 ||
            cp in 0xA8E0..0xA8F1 ||
            cp in 0xA926..0xA92D ||
            cp == 0xA947 ||
            cp in 0xA951..0xA953 ||
            cp in 0xA980..0xA982 ||
            cp in 0xA9B3..0xA9B3 ||
            cp in 0xA9B6..0xA9B9 ||
            cp == 0xA9BC ||
            cp == 0xA9E5 ||
            cp in 0xAA29..0xAA2E ||
            cp in 0xAA31..0xAA32 ||
            cp == 0xAA35 ||
            cp == 0xAA36 ||
            cp == 0xAA43 ||
            cp == 0xAA4C ||
            cp in 0xAA7C..0xAA7C ||
            cp in 0xAAB0..0xAAB0 ||
            cp in 0xAAB2..0xAAB4 ||
            cp == 0xAAB7 ||
            cp == 0xAAB8 ||
            cp in 0xAABE..0xAABF ||
            cp == 0xAAC1 ||
            cp in 0xAAEC..0xAAED ||
            cp == 0xAAF6 ||
            cp in 0xABE5..0xABE5 ||
            cp in 0xABE8..0xABE8 ||
            cp == 0xABED ||
            cp in 0xFB1E..0xFB1E ||
            cp in 0xFE00..0xFE0F ||
            // variation selectors
            cp in 0xFE20..0xFE2F ||
            cp in 0x101FD..0x101FD ||
            cp in 0x102E0..0x102E0 ||
            cp in 0x10376..0x1037A ||
            cp in 0x10A01..0x10A03 ||
            cp in 0x10A05..0x10A06 ||
            cp == 0x10A0C ||
            cp in 0x10A0F..0x10A0F ||
            cp in 0x10A38..0x10A3A ||
            cp == 0x10A3F ||
            cp in 0x10AE5..0x10AE6 ||
            cp in 0x11001..0x11001 ||
            cp in 0x11038..0x11046 ||
            cp in 0x11070..0x11070 ||
            cp in 0x11073..0x11074 ||
            cp in 0x1107F..0x11081 ||
            cp in 0x110B3..0x110B6 ||
            cp in 0x110B9..0x110BA ||
            cp in 0x11100..0x11102 ||
            cp in 0x11127..0x1112B ||
            cp in 0x1112D..0x11134 ||
            cp in 0x11173..0x11173 ||
            cp in 0x11180..0x11181 ||
            cp in 0x111B6..0x111BE ||
            cp in 0x111CA..0x111CC ||
            cp in 0x1122F..0x11231 ||
            cp == 0x11234 ||
            cp in 0x11236..0x11237 ||
            cp == 0x112DF ||
            cp in 0x112E3..0x112EA ||
            cp in 0x11300..0x11301 ||
            cp == 0x1133C ||
            cp in 0x11340..0x11340 ||
            cp in 0x11366..0x1136C ||
            cp in 0x11370..0x11374 ||
            cp in 0x11438..0x1143F ||
            cp in 0x11442..0x11444 ||
            cp == 0x11446 ||
            cp in 0x114B3..0x114B8 ||
            cp == 0x114BA ||
            cp == 0x114BF ||
            cp == 0x114C0 ||
            cp in 0x114C2..0x114C3 ||
            cp in 0x115B2..0x115B5 ||
            cp in 0x115BC..0x115BD ||
            cp == 0x115BF ||
            cp in 0x115C0..0x115C0 ||
            cp in 0x115DC..0x115DD ||
            cp in 0x11633..0x1163A ||
            cp == 0x1163D ||
            cp in 0x1163F..0x11640 ||
            cp == 0x116AB ||
            cp in 0x116AD..0x116AD ||
            cp in 0x116B0..0x116B5 ||
            cp == 0x116B7 ||
            cp in 0x1171D..0x1171F ||
            cp in 0x11722..0x11725 ||
            cp in 0x11727..0x1172B ||
            cp in 0x11A01..0x11A0A ||
            cp in 0x11A33..0x11A38 ||
            cp == 0x11A3B ||
            cp == 0x11A3E ||
            cp in 0x11A47..0x11A47 ||
            cp in 0x11A51..0x11A56 ||
            cp in 0x11A59..0x11A5B ||
            cp in 0x11A8A..0x11A96 ||
            cp == 0x11A98 ||
            cp in 0x11A99..0x11A99 ||
            cp in 0x11C30..0x11C36 ||
            cp in 0x11C38..0x11C3D ||
            cp == 0x11C3F ||
            cp in 0x11C92..0x11CA7 ||
            cp in 0x11CAA..0x11CB0 ||
            cp in 0x11CB2..0x11CB3 ||
            cp in 0x11CB5..0x11CB6 ||
            cp in 0x16AF0..0x16AF4 ||
            cp in 0x16B30..0x16B36 ||
            cp in 0x16F8F..0x16F92 ||
            cp in 0x1BC9D..0x1BC9E ||
            cp in 0x1D167..0x1D169 ||
            cp in 0x1D173..0x1D182 ||
            cp in 0x1D185..0x1D18B ||
            cp in 0x1D1AA..0x1D1AD ||
            cp in 0x1D242..0x1D244 ||
            cp in 0x1DA00..0x1DA36 ||
            cp in 0x1DA3B..0x1DA6C ||
            cp == 0x1DA75 ||
            cp == 0x1DA84 ||
            cp in 0x1DA9B..0x1DA9F ||
            cp in 0x1DAA1..0x1DAAF ||
            cp in 0x1E8D0..0x1E8D6 ||
            cp in 0xE0100..0xE01EF // variation selectors supplement

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private fun isEmojiModifier(cp: Int): Boolean = cp in 0x1F3FB..0x1F3FF

    /**
     * Splits [text] into grapheme clusters (practical UAX #29 subset):
     * base + combining marks, ZWJ sequences, regional-indicator flag
     * pairs, emoji skin-tone modifiers and CRLF as one cluster.
     */
    fun graphemes(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val result = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val start = i
            var cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == '\r'.code && i < text.length && text[i] == '\n') {
                i++
                result += text.substring(start, i)
                continue
            }
            if (isRegionalIndicator(cp) && i < text.length) {
                val next = text.codePointAt(i)
                if (isRegionalIndicator(next)) i += Character.charCount(next)
            }
            while (i < text.length) {
                cp = text.codePointAt(i)
                when {
                    isCombining(cp) || isEmojiModifier(cp) -> i += Character.charCount(cp)
                    cp == ZWJ.code -> {
                        i += 1
                        if (i < text.length) {
                            val joined = text.codePointAt(i)
                            i += Character.charCount(joined)
                        }
                    }
                    else -> break
                }
            }
            result += text.substring(start, i)
        }
        return result
    }

    /** Number of visible characters (grapheme clusters) in [text]. */
    fun graphemeCount(text: String): Int = graphemes(text).size

    /** Number of Unicode code points in [text]. */
    fun codePointCount(text: String): Int = text.codePointCount(0, text.length)

    /**
     * Display width in terminal-style cells: wide CJK and most emoji count
     * 2, combining marks and zero-width characters count 0, the rest 1.
     * Used to compare line lengths across scripts on equal footing.
     */
    fun displayWidth(text: String): Int {
        var width = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            width += codePointWidth(cp)
        }
        return width
    }

    /** Width of one code point; see [displayWidth]. */
    fun codePointWidth(cp: Int): Int =
        when {
            cp == 0 -> 0
            cp < 32 || cp in 0x7F..0x9F -> 0
            isCombining(cp) -> 0
            cp == 0x200B || cp == 0x200C || cp == 0x200D || cp == 0xFEFF -> 0
            cp in 0x1100..0x115F ||
                // Hangul jamo
                cp in 0x2E80..0x303E ||
                // CJK radicals, ideographic description
                cp in 0x3041..0x33FF ||
                // hiragana, katakana, CJK compat
                cp in 0x3400..0x4DBF ||
                // CJK ext A
                cp in 0x4E00..0x9FFF ||
                // CJK unified
                cp in 0xA000..0xA4CF ||
                // Yi
                cp in 0xAC00..0xD7A3 ||
                // Hangul syllables
                cp in 0xF900..0xFAFF ||
                // CJK compat ideographs
                cp in 0xFE10..0xFE19 ||
                cp in 0xFE30..0xFE6F ||
                cp in 0xFF00..0xFF60 ||
                // fullwidth forms
                cp in 0xFFE0..0xFFE6 ||
                cp in 0x16FE0..0x16FE4 ||
                cp in 0x17000..0x187F7 ||
                cp in 0x18800..0x18CD5 ||
                cp in 0x1B000..0x1B152 ||
                cp in 0x1B164..0x1B167 ||
                cp in 0x1B170..0x1B2FB ||
                cp in 0x1F004..0x1F004 ||
                cp == 0x1F0CF ||
                cp == 0x1F18E ||
                cp in 0x1F191..0x1F19A ||
                cp in 0x1F200..0x1F202 ||
                cp in 0x1F210..0x1F23B ||
                cp in 0x1F240..0x1F248 ||
                cp in 0x1F250..0x1F251 ||
                cp in 0x1F260..0x1F265 ||
                cp in 0x1F300..0x1F320 ||
                cp in 0x1F32D..0x1F335 ||
                cp in 0x1F337..0x1F37C ||
                cp in 0x1F37E..0x1F393 ||
                cp in 0x1F3A0..0x1F3CA ||
                cp in 0x1F3CF..0x1F3D3 ||
                cp in 0x1F3E0..0x1F3F0 ||
                cp in 0x1F3F4..0x1F3F4 ||
                cp in 0x1F3F8..0x1F43E ||
                cp in 0x1F440..0x1F440 ||
                cp in 0x1F442..0x1F4FC ||
                cp in 0x1F4FF..0x1F53D ||
                cp in 0x1F54B..0x1F54E ||
                cp in 0x1F550..0x1F567 ||
                cp in 0x1F57A..0x1F57A ||
                cp in 0x1F595..0x1F596 ||
                cp == 0x1F5A4 ||
                cp in 0x1F5FB..0x1F64F ||
                cp in 0x1F680..0x1F6C5 ||
                cp == 0x1F6CC ||
                cp in 0x1F6D0..0x1F6D2 ||
                cp in 0x1F6D5..0x1F6D7 ||
                cp in 0x1F6DC..0x1F6DF ||
                cp in 0x1F6EB..0x1F6EC ||
                cp in 0x1F6F4..0x1F6FC ||
                cp == 0x1F7E0 ||
                cp in 0x1F7EB..0x1F7F0 ||
                cp in 0x1F90C..0x1F93A ||
                cp in 0x1F93C..0x1F945 ||
                cp in 0x1F947..0x1F9FF ||
                cp in 0x1FA70..0x1FA74 ||
                cp in 0x1FA78..0x1FA7C ||
                cp in 0x1FA80..0x1FA86 ||
                cp in 0x1FA90..0x1FAAC ||
                cp in 0x1FAB0..0x1FABA ||
                cp in 0x1FAC0..0x1FAC5 ||
                cp in 0x1FAD0..0x1FAD9 ||
                cp in 0x1FAE0..0x1FAE7 ||
                cp in 0x1FAF0..0x1FAF6 ||
                cp in 0x20000..0x2FFFD ||
                cp in 0x30000..0x3FFFD -> 2
            else -> 1
        }

    /** Script of one code point, [ScriptKind.COMMON] for digits/punct. */
    fun scriptOf(cp: Int): ScriptKind =
        when (cp) {
            in 0x0041..0x005A, in 0x0061..0x007A, in 0x00C0..0x024F,
            in 0x1E00..0x1EFF, in 0x2C60..0x2C7F, in 0xA720..0xA7FF,
            in 0xAB30..0xAB6F, in 0xFF21..0xFF3A, in 0xFF41..0xFF5A,
            -> ScriptKind.LATIN
            in 0x0400..0x04FF, in 0x0500..0x052F, in 0x2DE0..0x2DFF,
            in 0xA640..0xA69F, in 0x1C80..0x1C8F,
            -> ScriptKind.CYRILLIC
            in 0x0370..0x03FF, in 0x1F00..0x1FFF -> ScriptKind.GREEK
            in 0x0600..0x06FF, in 0x0750..0x077F, in 0x08A0..0x08FF,
            in 0xFB50..0xFDFF, in 0xFE70..0xFEFF,
            -> ScriptKind.ARABIC
            in 0x0590..0x05FF, in 0xFB1D..0xFB4F -> ScriptKind.HEBREW
            in 0x0900..0x097F, in 0xA8E0..0xA8FF -> ScriptKind.DEVANAGARI
            in 0x0980..0x09FF -> ScriptKind.BENGALI
            in 0x0B80..0x0BFF -> ScriptKind.TAMIL
            in 0x0C00..0x0C7F -> ScriptKind.TELUGU
            in 0x0E00..0x0E7F -> ScriptKind.THAI
            in 0xAC00..0xD7AF, in 0x1100..0x11FF, in 0x3130..0x318F,
            in 0xA960..0xA97F, in 0xD7B0..0xD7FF,
            -> ScriptKind.HANGUL
            in 0x3040..0x309F, in 0x1B001..0x1B11F -> ScriptKind.HIRAGANA
            in 0x30A0..0x30FF, in 0x31F0..0x31FF, in 0xFF66..0xFF9D -> ScriptKind.KATAKANA
            in 0x4E00..0x9FFF, in 0x3400..0x4DBF, in 0x20000..0x2A6DF,
            in 0x2A700..0x2EBEF, in 0xF900..0xFAFF, in 0x2F800..0x2FA1F,
            -> ScriptKind.HAN
            in 0x0530..0x058F, in 0xFB13..0xFB17 -> ScriptKind.ARMENIAN
            in 0x10A0..0x10FF, in 0x2D00..0x2D2F, in 0x1C90..0x1CBF -> ScriptKind.GEORGIAN
            in 0x1200..0x137F, in 0x1380..0x139F, in 0x2D80..0x2DDF,
            in 0xAB00..0xAB2F,
            -> ScriptKind.ETHIOPIC
            else -> if (Character.isLetter(cp)) ScriptKind.UNKNOWN else ScriptKind.COMMON
        }

    /** Dominant script of [text] by letter count, COMMON when no letters. */
    fun dominantScript(text: String): ScriptKind {
        val counts = mutableMapOf<ScriptKind, Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val script = scriptOf(cp)
            if (script != ScriptKind.COMMON) counts[script] = (counts[script] ?: 0) + 1
        }
        return counts.maxByOrNull { it.value }?.key ?: ScriptKind.COMMON
    }

    /** All scripts present in [text], most frequent first. */
    fun scriptsIn(text: String): List<ScriptKind> {
        val counts = mutableMapOf<ScriptKind, Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val script = scriptOf(cp)
            if (script != ScriptKind.COMMON) counts[script] = (counts[script] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key }
    }

    /**
     * Direction of the first strong character (UAX #9 P2/P3 simplified):
     * Arabic/Hebrew letters are strong RTL, other letters strong LTR,
     * digits and punctuation are weak and skipped.
     */
    fun firstStrongDirection(text: String): TextDirection? {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when (scriptOf(cp)) {
                ScriptKind.ARABIC, ScriptKind.HEBREW -> return TextDirection.RTL
                ScriptKind.COMMON, ScriptKind.UNKNOWN -> Unit
                else -> return TextDirection.LTR
            }
        }
        return null
    }

    /** True when [text] mixes strong LTR and strong RTL letters. */
    fun isMixedDirection(text: String): Boolean {
        var sawLtr = false
        var sawRtl = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when (scriptOf(cp)) {
                ScriptKind.ARABIC, ScriptKind.HEBREW -> sawRtl = true
                ScriptKind.COMMON, ScriptKind.UNKNOWN -> Unit
                else -> sawLtr = true
            }
            if (sawLtr && sawRtl) return true
        }
        return false
    }

    /**
     * Wraps [insert] in bidi isolates when embedding it in a paragraph of
     * direction [paragraph], so a Latin product name inside Arabic
     * subtitles (or the reverse) cannot reorder surrounding punctuation.
     * Same-direction inserts are returned unchanged.
     */
    fun isolate(
        insert: String,
        paragraph: TextDirection,
    ): String {
        val insertDirection = firstStrongDirection(insert) ?: return insert
        if (insertDirection == paragraph) return insert
        val opener = if (insertDirection == TextDirection.RTL) RLI else LRI
        return "$opener$insert$PDI"
    }

    /** Wraps [insert] in a first-strong isolate unconditionally. */
    fun isolateFirstStrong(insert: String): String = "$FSI$insert$PDI"

    /** Removes bidi control characters (for plain-text export / TTS). */
    fun stripBidiControls(text: String): String =
        text.filterNot {
            it == FSI ||
                it == LRI ||
                it == RLI ||
                it == PDI ||
                it == LRM ||
                it == RLM ||
                it == '‪' ||
                it == '‫' ||
                it == '‬' ||
                it == '‭' ||
                it == '‮'
        }

    private val MIRROR_PAIRS: Map<Char, Char> =
        mapOf(
            '(' to ')',
            ')' to '(',
            '[' to ']',
            ']' to '[',
            '{' to '}',
            '}' to '{',
            '<' to '>',
            '>' to '<',
            '«' to '»',
            '»' to '«',
            '‹' to '›',
            '›' to '‹',
            '〈' to '〉',
            '〉' to '〈',
            '⟨' to '⟩',
            '⟩' to '⟨',
            '⟪' to '⟫',
            '⟫' to '⟪',
            '⟬' to '⟭',
            '⟭' to '⟬',
            '⟮' to '⟯',
            '⟯' to '⟮',
            '⟦' to '⟧',
            '⟧' to '⟦',
            '⦃' to '⦄',
            '⦄' to '⦃',
            '⦅' to '⦆',
            '⦆' to '⦅',
            '⦇' to '⦈',
            '⦈' to '⦇',
            '⦉' to '⦊',
            '⦊' to '⦉',
            '⦋' to '⦌',
            '⦌' to '⦋',
            '⦍' to '⦎',
            '⦎' to '⦍',
            '⦏' to '⦐',
            '⦐' to '⦏',
            '⦑' to '⦒',
            '⦒' to '⦑',
            '⦓' to '⦔',
            '⦔' to '⦓',
            '⦕' to '⦖',
            '⦖' to '⦕',
            '⦗' to '⦘',
            '⦘' to '⦗',
            '❨' to '❩',
            '❩' to '❨',
            '❪' to '❫',
            '❫' to '❪',
            '❬' to '❭',
            '❭' to '❬',
            '❮' to '❯',
            '❯' to '❮',
            '❰' to '❱',
            '❱' to '❰',
            '❲' to '❳',
            '❳' to '❲',
            '❴' to '❵',
            '❵' to '❴',
            '⸂' to '⸃',
            '⸃' to '⸂',
            '⸄' to '⸅',
            '⸅' to '⸄',
            '⸉' to '⸊',
            '⸊' to '⸉',
            '⸌' to '⸍',
            '⸍' to '⸌',
            '⸜' to '⸝',
            '⸝' to '⸜',
            '⸠' to '⸡',
            '⸡' to '⸠',
            '⸢' to '⸣',
            '⸣' to '⸢',
            '⸤' to '⸥',
            '⸥' to '⸤',
            '⸦' to '⸧',
            '⸧' to '⸦',
            '⸨' to '⸩',
            '⸩' to '⸨',
        )

    /** Mirrored form of a bracket character, itself when not mirrored. */
    fun mirrored(char: Char): Char = MIRROR_PAIRS[char] ?: char

    /** Applies bracket mirroring to every bracket in [text] (RTL runs). */
    fun mirrorBrackets(text: String): String = text.map { MIRROR_PAIRS[it] ?: it }.joinToString("")

    /**
     * Truncates to at most [maxGraphemes] visible characters, appending
     * [ellipsis] (which counts toward the limit) when truncated. Never
     * splits a grapheme cluster.
     */
    fun truncate(
        text: String,
        maxGraphemes: Int,
        ellipsis: String = "…",
    ): String {
        require(maxGraphemes >= 0) { "maxGraphemes must be >= 0" }
        val clusters = graphemes(text)
        if (clusters.size <= maxGraphemes) return text
        if (maxGraphemes == 0) return ""
        val keep = (maxGraphemes - graphemeCount(ellipsis)).coerceAtLeast(0)
        return clusters.take(keep).joinToString("") + ellipsis
    }

    /**
     * Truncates at a word boundary near [maxGraphemes] when possible, for
     * cover titles and chapter names. Falls back to [truncate].
     */
    fun truncateWords(
        text: String,
        maxGraphemes: Int,
        ellipsis: String = "…",
    ): String {
        if (graphemeCount(text) <= maxGraphemes) return text
        val hard = truncate(text, maxGraphemes, ellipsis)
        val withoutEllipsis = hard.removeSuffix(ellipsis)
        val lastSpace = withoutEllipsis.lastIndexOf(' ')
        return if (lastSpace >= withoutEllipsis.length / 3 && lastSpace > 0) {
            withoutEllipsis.substring(0, lastSpace).trimEnd() + ellipsis
        } else {
            hard
        }
    }

    /** Words of [text]: letter/digit runs, apostrophes kept inside words. */
    fun words(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = text[i]
            val isWordChar =
                Character.isLetterOrDigit(cp) ||
                    (
                        (ch == '\'' || ch == '’' || ch == '-') &&
                            current.isNotEmpty() &&
                            i + 1 < text.length &&
                            Character.isLetter(text.codePointAt(i + 1))
                    )
            if (isWordChar) {
                current.appendCodePoint(cp)
            } else if (current.isNotEmpty()) {
                result += current.toString()
                current.clear()
            }
            i += Character.charCount(cp)
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }

    /** Word count; for spaceless scripts this counts grapheme runs. */
    fun wordCount(text: String): Int {
        val script = dominantScript(text)
        return if (script.isSpaceless) {
            graphemes(text).count { it.isNotBlank() }
        } else {
            words(text).size
        }
    }

    /** Normalizes whitespace runs to single spaces and trims. */
    fun collapseWhitespace(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    /** True when [text] contains no letters or digits (pure punctuation). */
    fun isPunctuationOnly(text: String): Boolean = text.none { it.isLetterOrDigit() }
}
