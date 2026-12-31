package com.rotalex.videostudio.core.engine.character2

/**
 * Viseme set: the visible mouth shapes lip-sync blends between. The set
 * follows the common 15-shape scheme (Preston Blair / Oculus-ish merged):
 * enough to read speech on a stylised character without per-phoneme art.
 */
public enum class Viseme(
    public val code: String,
) {
    REST("rest"), // silence / neutral
    BMP("bmp"), // b, p, m — lips closed
    FV("fv"), // f, v — teeth on lip
    TH("th"), // th — tongue between teeth
    TDN("tdn"), // t, d, n, l
    KG("kg"), // k, g, ng
    SZ("sz"), // s, z
    SHCH("shch"), // sh, ch, j, zh
    R("r"), // r
    AA("aa"), // a as in father
    AE("ae"), // a as in cat
    EH("eh"), // e as in bed
    EE("ee"), // ee as in see
    IH("ih"), // i as in sit
    OH("oh"), // o as in go
    OO("oo"), // oo as in too
    UW("uw"), // w / uw glide
    ;

    /** Jaw opening 0..1 typical for this shape (drives jaw bone assist). */
    public val jawOpen: Double
        get() =
            when (this) {
                REST -> 0.05
                BMP -> 0.0
                FV -> 0.1
                TH -> 0.25
                TDN -> 0.3
                KG -> 0.45
                SZ -> 0.2
                SHCH -> 0.35
                R -> 0.4
                AA -> 1.0
                AE -> 0.8
                EH -> 0.6
                EE -> 0.35
                IH -> 0.4
                OH -> 0.7
                OO -> 0.5
                UW -> 0.45
            }

    /** Lip rounding 0..1 (0 = spread, 1 = fully rounded/protruded). */
    public val lipRound: Double
        get() =
            when (this) {
                OH -> 0.85
                OO -> 1.0
                UW -> 0.9
                SHCH -> 0.55
                R -> 0.5
                KG -> 0.2
                AA -> 0.1
                else -> 0.0
            }

    /** Lip width 0..1 relative to rest (EE spreads widest). */
    public val lipWidth: Double
        get() =
            when (this) {
                EE -> 1.0
                IH -> 0.85
                AE -> 0.8
                SZ -> 0.75
                EH -> 0.7
                AA -> 0.6
                OO -> 0.35
                UW -> 0.4
                OH -> 0.45
                else -> 0.55
            }

    public companion object {
        public fun fromCode(code: String): Viseme? = entries.firstOrNull { it.code == code.lowercase() }
    }
}

/**
 * Phoneme -> viseme mapping for ARPAbet (CMUdict) and IPA input.
 * Stress digits on ARPAbet vowels (AH0, AH1, AH2) are stripped; schwa
 * maps to a reduced EH so unstressed syllables do not over-articulate.
 */
public object PhonemeMap {
    private val arpabet: Map<String, Viseme> =
        mapOf(
            "B" to Viseme.BMP,
            "P" to Viseme.BMP,
            "M" to Viseme.BMP,
            "F" to Viseme.FV,
            "V" to Viseme.FV,
            "TH" to Viseme.TH,
            "DH" to Viseme.TH,
            "T" to Viseme.TDN,
            "D" to Viseme.TDN,
            "N" to Viseme.TDN,
            "L" to Viseme.TDN,
            "K" to Viseme.KG,
            "G" to Viseme.KG,
            "NG" to Viseme.KG,
            "S" to Viseme.SZ,
            "Z" to Viseme.SZ,
            "SH" to Viseme.SHCH,
            "ZH" to Viseme.SHCH,
            "CH" to Viseme.SHCH,
            "JH" to Viseme.SHCH,
            "R" to Viseme.R,
            "ER" to Viseme.R,
            "AA" to Viseme.AA,
            "AO" to Viseme.OH,
            "AE" to Viseme.AE,
            "AH" to Viseme.EH,
            "EH" to Viseme.EH,
            "EY" to Viseme.EH,
            "IY" to Viseme.EE,
            "IH" to Viseme.IH,
            "OW" to Viseme.OH,
            "OY" to Viseme.OH,
            "UH" to Viseme.OO,
            "UW" to Viseme.OO,
            "W" to Viseme.UW,
            "Y" to Viseme.EE,
            "HH" to Viseme.EH,
            "AW" to Viseme.AA,
            "AY" to Viseme.AA,
            "SIL" to Viseme.REST,
            "SP" to Viseme.REST,
            "PAU" to Viseme.REST,
        )

    private val ipa: Map<String, Viseme> =
        mapOf(
            "b" to Viseme.BMP,
            "p" to Viseme.BMP,
            "m" to Viseme.BMP,
            "f" to Viseme.FV,
            "v" to Viseme.FV,
            "θ" to Viseme.TH,
            "ð" to Viseme.TH,
            "t" to Viseme.TDN,
            "d" to Viseme.TDN,
            "n" to Viseme.TDN,
            "l" to Viseme.TDN,
            "k" to Viseme.KG,
            "g" to Viseme.KG,
            "ɡ" to Viseme.KG,
            "ŋ" to Viseme.KG,
            "s" to Viseme.SZ,
            "z" to Viseme.SZ,
            "ʃ" to Viseme.SHCH,
            "ʒ" to Viseme.SHCH,
            "tʃ" to Viseme.SHCH,
            "dʒ" to Viseme.SHCH,
            "ɹ" to Viseme.R,
            "r" to Viseme.R,
            "ɾ" to Viseme.TDN,
            "a" to Viseme.AA,
            "ɑ" to Viseme.AA,
            "ɒ" to Viseme.OH,
            "æ" to Viseme.AE,
            "ə" to Viseme.EH,
            "ʌ" to Viseme.EH,
            "e" to Viseme.EH,
            "ɛ" to Viseme.EH,
            "i" to Viseme.EE,
            "ɪ" to Viseme.IH,
            "j" to Viseme.EE,
            "o" to Viseme.OH,
            "ɔ" to Viseme.OH,
            "u" to Viseme.OO,
            "ʊ" to Viseme.OO,
            "w" to Viseme.UW,
            "h" to Viseme.EH,
            "x" to Viseme.KG,
            "ɲ" to Viseme.TDN,
            "ʎ" to Viseme.TDN,
            "β" to Viseme.BMP,
            "ɸ" to Viseme.FV,
        )

    /** Viseme for an ARPAbet phoneme, or null when unknown. */
    public fun fromArpabet(phoneme: String): Viseme? {
        val cleaned = phoneme.trim().uppercase().trimEnd { it.isDigit() }
        return arpabet[cleaned]
    }

    /** Viseme for an IPA symbol, or null when unknown. */
    public fun fromIpa(symbol: String): Viseme? = ipa[symbol.trim()]

    /** True for vowels (they carry jaw opening and longer targets). */
    public fun isVowelArpabet(phoneme: String): Boolean {
        val cleaned = phoneme.trim().uppercase().trimEnd { it.isDigit() }
        return cleaned in
            setOf(
                "AA",
                "AE",
                "AH",
                "AO",
                "AW",
                "AY",
                "EH",
                "ER",
                "EY",
                "IH",
                "IY",
                "OW",
                "OY",
                "UH",
                "UW",
            )
    }

    /** All ARPAbet phonemes this map covers. */
    public fun knownArpabet(): Set<String> = arpabet.keys
}

/**
 * Spanish grapheme-to-viseme fallback for text without a phoneme
 * dictionary: a rule-based syllable scanner good enough for stylised
 * characters (the project's primary language). Digraphs ch/ll/rr and
 * silent h are handled; stress is ignored.
 */
public object SpanishGraphemeMap {
    /** Converts [text] to a viseme sequence (one per sound, REST for spaces). */
    public fun toVisemes(text: String): List<Viseme> {
        val result = ArrayList<Viseme>()
        val lower = text.lowercase()
        var i = 0
        while (i < lower.length) {
            val c = lower[i]
            val next = lower.getOrNull(i + 1)
            when {
                c == ' ' || c == '\n' || c == '\t' -> {
                    result.add(Viseme.REST)
                    i++
                }
                c == 'c' && next == 'h' -> {
                    result.add(Viseme.SHCH)
                    i += 2
                }
                c == 'l' && next == 'l' -> {
                    result.add(Viseme.TDN)
                    i += 2
                }
                c == 'r' && next == 'r' -> {
                    result.add(Viseme.R)
                    i += 2
                }
                c == 'q' && next == 'u' -> {
                    result.add(Viseme.KG)
                    i += 2
                }
                c == 'g' && (next == 'e' || next == 'i' || next == 'é' || next == 'í') -> {
                    result.add(Viseme.KG)
                    i++
                }
                c == 'c' && (next == 'e' || next == 'i' || next == 'é' || next == 'í') -> {
                    result.add(Viseme.SZ)
                    i++
                }
                c == 'h' -> i++ // silent
                else -> {
                    visemeForLetter(c)?.let { result.add(it) }
                    i++
                }
            }
        }
        return result
    }

    private fun visemeForLetter(c: Char): Viseme? =
        when (c) {
            'a', 'á' -> Viseme.AA
            'e', 'é' -> Viseme.EH
            'i', 'í' -> Viseme.EE
            'o', 'ó' -> Viseme.OH
            'u', 'ú', 'ü' -> Viseme.OO
            'b', 'p', 'm', 'v' -> Viseme.BMP
            'f' -> Viseme.FV
            't', 'd', 'n', 'l', 'ñ' -> Viseme.TDN
            'k', 'g', 'c', 'q' -> Viseme.KG
            's', 'z', 'x' -> Viseme.SZ
            'y' -> Viseme.EE
            'j' -> Viseme.KG
            'r' -> Viseme.R
            'w' -> Viseme.UW
            else -> null
        }

    /** Rough syllable count (vowel groups), for timing estimates. */
    public fun estimateSyllables(text: String): Int {
        var count = 0
        var inVowel = false
        for (c in text.lowercase()) {
            val isVowel = c in "aeiouáéíóúü"
            if (isVowel && !inVowel) count++
            inVowel = isVowel
        }
        return maxOf(1, count)
    }
}

/**
 * Weighted blend of visemes at one instant. Weights sum to ~1; the mouth
 * renderer interpolates shape parameters (or morph targets) by weight.
 */
public class VisemeWeights(
    weights: Map<Viseme, Double>,
) {
    public val weights: Map<Viseme, Double> = weights.filterValues { it > 1e-6 }

    init {
        require(this.weights.values.all { it.isFinite() && it >= 0.0 }) {
            "viseme weights must be finite and non-negative"
        }
    }

    public fun weight(viseme: Viseme): Double = weights[viseme] ?: 0.0

    public fun total(): Double = weights.values.sum()

    public fun dominant(): Viseme = weights.maxByOrNull { it.value }?.key ?: Viseme.REST

    /** Normalised copy (weights sum to 1; empty becomes REST). */
    public fun normalized(): VisemeWeights {
        val sum = total()
        if (sum <= 0.0) return REST_WEIGHTS
        return VisemeWeights(weights.mapValues { it.value / sum })
    }

    public fun lerp(
        other: VisemeWeights,
        t: Double,
    ): VisemeWeights {
        val keys = weights.keys + other.weights.keys
        return VisemeWeights(
            keys.associateWith { viseme ->
                weight(viseme) + (other.weight(viseme) - weight(viseme)) * t
            },
        )
    }

    /** Blended jaw opening from the viseme table. */
    public fun jawOpen(): Double = normalized().weights.entries.sumOf { (viseme, w) -> viseme.jawOpen * w }

    public fun lipRound(): Double = normalized().weights.entries.sumOf { (viseme, w) -> viseme.lipRound * w }

    public fun lipWidth(): Double = normalized().weights.entries.sumOf { (viseme, w) -> viseme.lipWidth * w }

    override fun equals(other: Any?): Boolean = other is VisemeWeights && weights == other.weights

    override fun hashCode(): Int = weights.hashCode()

    override fun toString(): String =
        weights.entries
            .sortedByDescending { it.value }
            .joinToString(prefix = "VisemeWeights[", postfix = "]") {
                "${it.key.code}=%.2f".format(it.value)
            }

    public companion object {
        public val REST_WEIGHTS: VisemeWeights = VisemeWeights(mapOf(Viseme.REST to 1.0))

        public fun of(
            viseme: Viseme,
            weight: Double = 1.0,
        ): VisemeWeights = VisemeWeights(mapOf(viseme to weight))
    }
}

/** Mouth shape parameters derived from a viseme blend, for renderers. */
public data class MouthShape(
    public val jawOpen: Double,
    public val lipRound: Double,
    public val lipWidth: Double,
    public val teethVisible: Double,
    public val tongueVisible: Double,
    public val lipPress: Double,
) {
    public fun lerp(
        other: MouthShape,
        t: Double,
    ): MouthShape =
        MouthShape(
            jawOpen + (other.jawOpen - jawOpen) * t,
            lipRound + (other.lipRound - lipRound) * t,
            lipWidth + (other.lipWidth - lipWidth) * t,
            teethVisible + (other.teethVisible - teethVisible) * t,
            tongueVisible + (other.tongueVisible - tongueVisible) * t,
            lipPress + (other.lipPress - lipPress) * t,
        )

    public companion object {
        public val REST: MouthShape = MouthShape(0.05, 0.0, 0.55, 0.0, 0.0, 0.0)

        /** Derives shape parameters from a viseme blend. */
        public fun fromWeights(weights: VisemeWeights): MouthShape {
            val normalized = weights.normalized()

            fun blend(selector: (Viseme) -> Double): Double = normalized.weights.entries.sumOf { (viseme, w) -> selector(viseme) * w }
            return MouthShape(
                jawOpen = blend { it.jawOpen },
                lipRound = blend { it.lipRound },
                lipWidth = blend { it.lipWidth },
                teethVisible =
                    blend {
                        when (it) {
                            Viseme.FV, Viseme.SZ, Viseme.EE -> 0.9
                            Viseme.TH, Viseme.SHCH -> 0.6
                            else -> 0.2
                        }
                    },
                tongueVisible =
                    blend {
                        when (it) {
                            Viseme.TH -> 0.9
                            Viseme.TDN, Viseme.AE -> 0.4
                            else -> 0.0
                        }
                    },
                lipPress = blend { if (it == Viseme.BMP) 1.0 else 0.0 },
            )
        }
    }
}
