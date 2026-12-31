package com.rotalex.videostudio.core.engine.publish.captions

import com.rotalex.videostudio.core.engine.publish.core.foldDiacritics
import com.rotalex.videostudio.core.engine.publish.core.graphemeCount
import com.rotalex.videostudio.core.engine.publish.core.slugify
import com.rotalex.videostudio.core.engine.publish.core.takeGraphemes
import com.rotalex.videostudio.core.engine.publish.platforms.LinkPolicy
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfile
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles

/**
 * Captions per platform: parsing, normalisation, adaptation, templating and
 * linting. One master caption enters; each platform receives the version that
 * fits its limits and conventions (hashtags moved to the first comment where
 * supported, links rewritten where they are not clickable, text truncated at a
 * sentence or word boundary, never mid-grapheme).
 */

data class ParsedCaption(
    val text: String,
    val hashtags: List<String>,
    val mentions: List<String>,
    val links: List<String>,
    val lines: List<String>,
) {
    val bodyWithoutHashtags: String
        get() = text.replace(Regex("""#[\p{L}\p{N}_]+"""), "").replace(Regex("[ \t]+"), " ").trim()

    val firstLine: String get() = lines.firstOrNull().orEmpty()
    val wordCount: Int get() = text.split(Regex("\\s+")).count { it.isNotBlank() }
}

object CaptionParser {
    private val hashtagRegex = Regex("""#[\p{L}\p{N}_]+""")
    private val mentionRegex = Regex("""@[\w.]+""")
    private val linkRegex = Regex("""https?://[^\s)]+|www\.[^\s)]+""")

    fun parse(text: String): ParsedCaption =
        ParsedCaption(
            text = text,
            hashtags = hashtagRegex.findAll(text).map { it.value }.toList(),
            mentions = mentionRegex.findAll(text).map { it.value }.toList(),
            links = linkRegex.findAll(text).map { it.value.trimEnd('.', ',', ';') }.toList(),
            lines = text.lines(),
        )

    /** Hashtags normalised for comparison: folded, lowercased, no leading #. */
    fun normalisedHashtags(text: String): List<String> = parse(text).hashtags.map { foldDiacritics(it.drop(1)).lowercase() }

    fun stripLinks(text: String): String = linkRegex.replace(text, "").replace(Regex("[ \t]+"), " ").trim()

    fun stripHashtags(text: String): String = parse(text).bodyWithoutHashtags

    fun stripMentions(text: String): String = mentionRegex.replace(text, "").replace(Regex("[ \t]+"), " ").trim()
}

/** A hashtag with the evidence used to rank it for a given account/topic. */
data class HashtagCandidate(
    val tag: String,
    val topicRelevance: Double,
    val accountHistoryScore: Double,
    val competitionScore: Double,
    val banned: Boolean = false,
) {
    init {
        require(topicRelevance in 0.0..1.0) { "topicRelevance out of range" }
        require(accountHistoryScore in 0.0..1.0) { "accountHistoryScore out of range" }
        require(competitionScore in 0.0..1.0) { "competitionScore out of range" }
    }

    val normalised: String get() = foldDiacritics(tag.removePrefix("#")).lowercase()

    /**
     * Ranking score: relevance dominates, proven account history helps, and
     * hyper-competitive tags are penalised because a small account drowns in
     * them. Weights are explicit so the decision loop can tune them.
     */
    fun score(weights: HashtagWeights = HashtagWeights()): Double =
        weights.relevance * topicRelevance +
            weights.history * accountHistoryScore -
            weights.competition * competitionScore
}

data class HashtagWeights(
    val relevance: Double = 0.55,
    val history: Double = 0.30,
    val competition: Double = 0.25,
)

object HashtagSelector {
    /**
     * Picks up to the platform's recommended count: banned and duplicate tags
     * are dropped, ordering is score-descending with a stable alphabetical
     * tiebreak so the same input always yields the same caption.
     */
    fun select(
        candidates: List<HashtagCandidate>,
        profile: PlatformProfile,
        weights: HashtagWeights = HashtagWeights(),
    ): List<String> {
        if (!profile.acceptsHashtags) return emptyList()
        val limit = minOf(profile.hashtagLimit, maxOf(profile.hashtagRecommendedMax, 1))
        return candidates
            .filter { !it.banned }
            .groupBy { it.normalised }
            .values
            .map { group -> group.maxBy { it.score(weights) } }
            .sortedWith(compareByDescending<HashtagCandidate> { it.score(weights) }.thenBy { it.normalised })
            .take(limit)
            .map { "#" + it.tag.removePrefix("#") }
    }

    /** Turns free text into a valid hashtag: folded, camelCase preserved if given. */
    fun fromPhrase(phrase: String): String? {
        val cleaned = foldDiacritics(phrase).filter { it.isLetterOrDigit() || it == ' ' }
        val words = cleaned.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        val joined =
            words.joinToString("") { word ->
                word.replaceFirstChar { it.uppercaseChar() }
            }
        if (joined.all { it.isDigit() }) return null
        return "#$joined"
    }

    fun isValid(tag: String): Boolean =
        tag.startsWith("#") &&
            tag.length > 1 &&
            tag.drop(1).all { it.isLetterOrDigit() || it == '_' } &&
            tag.drop(1).any { it.isLetter() }
}

/** Master caption material before per-platform adaptation. */
data class CaptionDraft(
    val hook: String,
    val body: String = "",
    val callToAction: String = "",
    val hashtags: List<String> = emptyList(),
    val mentions: List<String> = emptyList(),
    val link: String? = null,
    val disclosure: String = "",
    val language: String = "es",
    val title: String = "",
) {
    /** Assembles the master text: hook, body, CTA, disclosure, hashtags. */
    fun assemble(
        includeHashtags: Boolean = true,
        includeLink: Boolean = true,
    ): String {
        val sections = mutableListOf<String>()
        if (hook.isNotBlank()) sections += hook.trim()
        if (body.isNotBlank()) sections += body.trim()
        if (callToAction.isNotBlank()) sections += callToAction.trim()
        if (includeLink && !link.isNullOrBlank()) sections += link.trim()
        if (disclosure.isNotBlank()) sections += disclosure.trim()
        if (mentions.isNotEmpty()) sections += mentions.joinToString(" ")
        if (includeHashtags && hashtags.isNotEmpty()) sections += hashtags.joinToString(" ")
        return sections.joinToString("\n\n")
    }
}

data class AdaptedCaption(
    val platform: Platform,
    val text: String,
    val firstComment: String?,
    val title: String?,
    val droppedHashtags: List<String>,
    val truncated: Boolean,
    val linkRewritten: Boolean,
) {
    val graphemes: Int get() = graphemeCount(text)
}

/**
 * Per-platform adaptation. Rules, in order: title platforms get the title;
 * hashtags move to the first comment when the platform supports it and the
 * caption is long; non-clickable links become a bio reference; finally the
 * text is truncated at the best boundary that fits.
 */
object CaptionAdapter {
    fun adapt(
        draft: CaptionDraft,
        profile: PlatformProfile,
    ): AdaptedCaption {
        val parsedTags = draft.hashtags.filter { HashtagSelector.isValid(it) }
        val keptTags = parsedTags.take(profile.hashtagLimit.coerceAtLeast(0))
        val dropped = parsedTags.drop(keptTags.size)
        val moveTagsToComment =
            profile.supportsFirstComment &&
                keptTags.isNotEmpty() &&
                graphemeCount(draft.assemble()) > profile.captionLimitGraphemes / 2
        var linkRewritten = false
        val effectiveDraft =
            when (profile.linkPolicy) {
                LinkPolicy.CLICKABLE, LinkPolicy.DESCRIPTION -> draft
                LinkPolicy.BIO_ONLY -> {
                    linkRewritten = draft.link != null
                    draft.copy(link = null, callToAction = appendBioReference(draft))
                }
                LinkPolicy.NONE -> {
                    linkRewritten = draft.link != null
                    draft.copy(link = null)
                }
            }
        val assembled =
            effectiveDraft
                .copy(hashtags = keptTags)
                .assemble(includeHashtags = !moveTagsToComment)
        val (text, truncated) = truncateToFit(assembled, profile.captionLimitGraphemes)
        val title =
            if (profile.hasTitleField) {
                val rawTitle = draft.title.ifBlank { draft.hook }
                truncateToFit(rawTitle.trim(), profile.titleLimitGraphemes).first
            } else {
                null
            }
        return AdaptedCaption(
            platform = profile.platform,
            text = text,
            firstComment = if (moveTagsToComment) keptTags.joinToString(" ") else null,
            title = title,
            droppedHashtags = dropped,
            truncated = truncated,
            linkRewritten = linkRewritten,
        )
    }

    fun adaptAll(
        draft: CaptionDraft,
        platforms: List<Platform>,
    ): List<AdaptedCaption> = platforms.map { adapt(draft, PlatformProfiles.of(it)) }

    private fun appendBioReference(draft: CaptionDraft): String {
        if (draft.link == null) return draft.callToAction
        val reference = CaptionTemplates.render("cta.linkBio", draft.language)
        return listOf(draft.callToAction, reference).filter { it.isNotBlank() }.joinToString(" ")
    }

    /**
     * Truncates to [limit] graphemes preferring, in order: a paragraph break,
     * a sentence end, a line break, a word boundary, and only then a hard cut.
     * An ellipsis marks the cut when it fits.
     */
    fun truncateToFit(
        text: String,
        limit: Int,
    ): Pair<String, Boolean> {
        require(limit > 0) { "limit must be positive" }
        if (graphemeCount(text) <= limit) return text to false
        val budget = (limit - 1).coerceAtLeast(1) // room for the ellipsis
        val hardCut = takeGraphemes(text, budget)
        val boundaries = listOf("\n\n", ". ", "! ", "? ", "\n", " ")
        for (boundary in boundaries) {
            val index = hardCut.lastIndexOf(boundary)
            if (index >= budget * 3 / 5) {
                val kept = hardCut.substring(0, index + boundary.trimEnd().length).trimEnd()
                if (kept.isNotEmpty()) return "$kept…" to true
            }
        }
        return hardCut.trimEnd() + "…" to true
    }
}

data class CaptionTemplate(
    val key: String,
    val texts: Map<String, String>,
) {
    fun render(
        language: String,
        values: Map<String, String> = emptyMap(),
    ): String {
        val template = texts[language] ?: texts["es"] ?: texts.values.firstOrNull().orEmpty()
        var result = template
        for ((name, value) in values) result = result.replace("{$name}", value)
        return result
    }

    fun placeholders(): Set<String> =
        Regex("""\{([a-zA-Z_][a-zA-Z0-9_]*)\}""")
            .findAll(texts.values.firstOrNull().orEmpty())
            .map { it.groupValues[1] }
            .toSet()
}

object CaptionTemplates {
    val all: List<CaptionTemplate> =
        listOf(
            CaptionTemplate(
                key = "cta.save",
                texts =
                    mapOf(
                        "es" to "Guardalo para cuando lo necesites.",
                        "en" to "Save this for when you need it.",
                        "pt" to "Salve para quando precisar.",
                    ),
            ),
            CaptionTemplate(
                key = "cta.share",
                texts =
                    mapOf(
                        "es" to "Compartilo con alguien a quien le sirva.",
                        "en" to "Share it with someone who needs it.",
                        "pt" to "Compartilhe com quem precisa.",
                    ),
            ),
            CaptionTemplate(
                key = "cta.comment",
                texts =
                    mapOf(
                        "es" to "Contame en los comentarios qué te pasó a vos.",
                        "en" to "Tell me in the comments how it went for you.",
                        "pt" to "Conta nos comentários como foi para você.",
                    ),
            ),
            CaptionTemplate(
                key = "cta.follow",
                texts =
                    mapOf(
                        "es" to "Seguime para la parte dos.",
                        "en" to "Follow for part two.",
                        "pt" to "Siga para a parte dois.",
                    ),
            ),
            CaptionTemplate(
                key = "cta.linkBio",
                texts =
                    mapOf(
                        "es" to "El enlace está en la bio.",
                        "en" to "Link in bio.",
                        "pt" to "Link na bio.",
                    ),
            ),
            CaptionTemplate(
                key = "cta.tryToday",
                texts =
                    mapOf(
                        "es" to "Probalo hoy, no mañana.",
                        "en" to "Try it today, not tomorrow.",
                        "pt" to "Teste hoje, não amanhã.",
                    ),
            ),
            CaptionTemplate(
                key = "cta.watchEnd",
                texts =
                    mapOf(
                        "es" to "Miralo hasta el final, ahí está la clave.",
                        "en" to "Watch to the end, that is where the key is.",
                        "pt" to "Assista até o fim, é lá que está a chave.",
                    ),
            ),
            CaptionTemplate(
                key = "disclosure.sponsored",
                texts =
                    mapOf(
                        "es" to "Contenido patrocinado.",
                        "en" to "Sponsored content.",
                        "pt" to "Conteúdo patrocinado.",
                    ),
            ),
            CaptionTemplate(
                key = "disclosure.gifted",
                texts =
                    mapOf(
                        "es" to "Producto recibido como regalo.",
                        "en" to "Product received as a gift.",
                        "pt" to "Produto recebido como presente.",
                    ),
            ),
            CaptionTemplate(
                key = "disclosure.affiliate",
                texts =
                    mapOf(
                        "es" to "Enlace de afiliado: puedo ganar una comisión.",
                        "en" to "Affiliate link: I may earn a commission.",
                        "pt" to "Link de afiliado: posso ganhar uma comissão.",
                    ),
            ),
            CaptionTemplate(
                key = "disclosure.ai",
                texts =
                    mapOf(
                        "es" to "Contenido generado con IA.",
                        "en" to "AI-generated content.",
                        "pt" to "Conteúdo gerado com IA.",
                    ),
            ),
            CaptionTemplate(
                key = "disclosure.aiAssisted",
                texts =
                    mapOf(
                        "es" to "Creado con asistencia de IA.",
                        "en" to "Created with AI assistance.",
                        "pt" to "Criado com assistência de IA.",
                    ),
            ),
            CaptionTemplate(
                key = "hook.question",
                texts =
                    mapOf(
                        "es" to "¿Por qué {topic} no te funciona?",
                        "en" to "Why is {topic} not working for you?",
                        "pt" to "Por que {topic} não funciona para você?",
                    ),
            ),
            CaptionTemplate(
                key = "hook.mistake",
                texts =
                    mapOf(
                        "es" to "El error que arruina {topic}.",
                        "en" to "The mistake that ruins {topic}.",
                        "pt" to "O erro que arruína {topic}.",
                    ),
            ),
            CaptionTemplate(
                key = "hook.number",
                texts =
                    mapOf(
                        "es" to "{count} formas de {topic} sin esfuerzo.",
                        "en" to "{count} ways to {topic} without the effort.",
                        "pt" to "{count} formas de {topic} sem esforço.",
                    ),
            ),
            CaptionTemplate(
                key = "hook.stop",
                texts =
                    mapOf(
                        "es" to "Dejá de {topic} así.",
                        "en" to "Stop {topic} like that.",
                        "pt" to "Pare de {topic} assim.",
                    ),
            ),
            CaptionTemplate(
                key = "hook.secret",
                texts =
                    mapOf(
                        "es" to "Lo que nadie te cuenta de {topic}.",
                        "en" to "What nobody tells you about {topic}.",
                        "pt" to "O que ninguém te conta sobre {topic}.",
                    ),
            ),
            CaptionTemplate(
                key = "closing.microAction",
                texts =
                    mapOf(
                        "es" to "Acción de hoy: {action}.",
                        "en" to "Today's micro-action: {action}.",
                        "pt" to "Ação de hoje: {action}.",
                    ),
            ),
            CaptionTemplate(
                key = "closing.tomorrow",
                texts =
                    mapOf(
                        "es" to "Mañana seguimos con {topic}.",
                        "en" to "Tomorrow we continue with {topic}.",
                        "pt" to "Amanhã continuamos com {topic}.",
                    ),
            ),
            CaptionTemplate(
                key = "credit.music",
                texts =
                    mapOf(
                        "es" to "Música: {title} de {artist} ({license}).",
                        "en" to "Music: {title} by {artist} ({license}).",
                        "pt" to "Música: {title} de {artist} ({license}).",
                    ),
            ),
            CaptionTemplate(
                key = "credit.footage",
                texts =
                    mapOf(
                        "es" to "Video: {source} ({license}).",
                        "en" to "Footage: {source} ({license}).",
                        "pt" to "Vídeo: {source} ({license}).",
                    ),
            ),
            CaptionTemplate(
                key = "alt.prefix",
                texts =
                    mapOf(
                        "es" to "Descripción del video:",
                        "en" to "Video description:",
                        "pt" to "Descrição do vídeo:",
                    ),
            ),
            CaptionTemplate(
                key = "series.part",
                texts =
                    mapOf(
                        "es" to "Parte {part} de {total}.",
                        "en" to "Part {part} of {total}.",
                        "pt" to "Parte {part} de {total}.",
                    ),
            ),
        )

    private val byKey: Map<String, CaptionTemplate> = all.associateBy { it.key }

    fun render(
        key: String,
        language: String,
        values: Map<String, String> = emptyMap(),
    ): String = byKey[key]?.render(language, values) ?: ""

    fun keys(): Set<String> = byKey.keys

    fun languages(): Set<String> = all.flatMap { it.texts.keys }.toSet()

    /** Keys missing a translation for [language]; used by localisation QA. */
    fun missingTranslations(language: String): List<String> = all.filter { language !in it.texts }.map { it.key }
}

enum class LintSeverity { BLOCKER, WARNING, INFO }

data class LintContext(
    val accountHandle: String = "",
    val sponsored: Boolean = false,
    val aiGenerated: Boolean = false,
    val requireCallToAction: Boolean = false,
    val bannedPhrases: List<String> = emptyList(),
    val competitorHandles: List<String> = emptyList(),
)

data class CaptionLintRule(
    val code: String,
    val severity: LintSeverity,
    val description: String,
    val check: (String, PlatformProfile, ParsedCaption, LintContext) -> Boolean,
)

data class LintFinding(
    val code: String,
    val severity: LintSeverity,
    val description: String,
)

data class CaptionLintReport(
    val platform: Platform,
    val findings: List<LintFinding>,
) {
    val blockers: List<LintFinding> get() = findings.filter { it.severity == LintSeverity.BLOCKER }
    val warnings: List<LintFinding> get() = findings.filter { it.severity == LintSeverity.WARNING }
    val isPublishable: Boolean get() = blockers.isEmpty()
}

object CaptionLinter {
    private val shortenerHosts = listOf("bit.ly", "t.co", "tinyurl.com", "goo.gl", "ow.ly", "buff.ly")

    val rules: List<CaptionLintRule> =
        listOf(
            CaptionLintRule(
                code = "caption.empty",
                severity = LintSeverity.BLOCKER,
                description = "caption is empty",
                check = { caption, profile, parsed, context -> caption.isBlank() },
            ),
            CaptionLintRule(
                code = "caption.tooLong",
                severity = LintSeverity.BLOCKER,
                description = "caption exceeds the platform limit",
                check = { caption, profile, parsed, context -> graphemeCount(caption) > profile.captionLimitGraphemes },
            ),
            CaptionLintRule(
                code = "caption.nearLimit",
                severity = LintSeverity.WARNING,
                description = "caption uses over 95% of the limit",
                check = { caption, profile, parsed, context -> graphemeCount(caption) > profile.captionLimitGraphemes * 95 / 100 },
            ),
            CaptionLintRule(
                code = "caption.hashtagsOverLimit",
                severity = LintSeverity.BLOCKER,
                description = "more hashtags than the platform allows",
                check = { caption, profile, parsed, context -> parsed.hashtags.size > profile.hashtagLimit && profile.hashtagLimit > 0 },
            ),
            CaptionLintRule(
                code = "caption.hashtagsOverRecommended",
                severity = LintSeverity.WARNING,
                description = "more hashtags than recommended for this platform",
                check = { caption, profile, parsed, context ->
                    parsed.hashtags.size > profile.hashtagRecommendedMax &&
                        profile.hashtagRecommendedMax > 0
                },
            ),
            CaptionLintRule(
                code = "caption.hashtagsUnsupported",
                severity = LintSeverity.BLOCKER,
                description = "platform does not support hashtags",
                check = { caption, profile, parsed, context -> parsed.hashtags.isNotEmpty() && profile.hashtagLimit == 0 },
            ),
            CaptionLintRule(
                code = "caption.mentionsOverLimit",
                severity = LintSeverity.BLOCKER,
                description = "more mentions than the platform allows",
                check = { caption, profile, parsed, context -> parsed.mentions.size > profile.mentionLimit },
            ),
            CaptionLintRule(
                code = "caption.linkNotClickable",
                severity = LintSeverity.WARNING,
                description = "link will not be clickable on this platform",
                check = { caption, profile, parsed, context -> parsed.links.isNotEmpty() && profile.linkPolicy == LinkPolicy.BIO_ONLY },
            ),
            CaptionLintRule(
                code = "caption.linkUnsupported",
                severity = LintSeverity.BLOCKER,
                description = "platform has no link surface",
                check = { caption, profile, parsed, context -> parsed.links.isNotEmpty() && profile.linkPolicy == LinkPolicy.NONE },
            ),
            CaptionLintRule(
                code = "caption.allCaps",
                severity = LintSeverity.WARNING,
                description = "caption is mostly uppercase (reads as shouting)",
                check = { caption, profile, parsed, context -> uppercaseRatio(caption) > 0.7 && caption.count { it.isLetter() } >= 12 },
            ),
            CaptionLintRule(
                code = "caption.excessiveExclamation",
                severity = LintSeverity.WARNING,
                description = "three or more exclamation marks",
                check = { caption, profile, parsed, context -> caption.count { it == '!' || it == '¡' } >= 3 },
            ),
            CaptionLintRule(
                code = "caption.excessiveQuestion",
                severity = LintSeverity.WARNING,
                description = "three or more question marks",
                check = { caption, profile, parsed, context -> caption.count { it == '?' || it == '¿' } >= 3 },
            ),
            CaptionLintRule(
                code = "caption.repeatedPunctuation",
                severity = LintSeverity.WARNING,
                description = "repeated punctuation such as !!! or ...",
                check = { caption, profile, parsed, context -> Regex("""([!?.,])\1{2,}""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.doubleSpaces",
                severity = LintSeverity.INFO,
                description = "double spaces",
                check = { caption, profile, parsed, context -> caption.contains("  ") },
            ),
            CaptionLintRule(
                code = "caption.trailingWhitespace",
                severity = LintSeverity.INFO,
                description = "leading or trailing whitespace",
                check = { caption, profile, parsed, context -> caption != caption.trim() },
            ),
            CaptionLintRule(
                code = "caption.noHookLine",
                severity = LintSeverity.WARNING,
                description = "first line is longer than 90 graphemes; the hook is buried",
                check = { caption, profile, parsed, context -> graphemeCount(caption.lineSequence().firstOrNull().orEmpty()) > 90 },
            ),
            CaptionLintRule(
                code = "caption.wallOfText",
                severity = LintSeverity.WARNING,
                description = "long caption without line breaks",
                check = { caption, profile, parsed, context -> graphemeCount(caption) > 280 && !caption.contains('\n') },
            ),
            CaptionLintRule(
                code = "caption.tooManyLines",
                severity = LintSeverity.WARNING,
                description = "more than 12 lines",
                check = { caption, profile, parsed, context -> caption.count { it == '\n' } >= 12 },
            ),
            CaptionLintRule(
                code = "caption.emojiOverload",
                severity = LintSeverity.WARNING,
                description = "more than 8 emoji",
                check = { caption, profile, parsed, context -> countEmoji(caption) > 8 },
            ),
            CaptionLintRule(
                code = "caption.emojiOnly",
                severity = LintSeverity.WARNING,
                description = "caption is only emoji",
                check = { caption, profile, parsed, context -> caption.isNotBlank() && caption.none { it.isLetterOrDigit() } },
            ),
            CaptionLintRule(
                code = "caption.duplicateHashtags",
                severity = LintSeverity.WARNING,
                description = "duplicate hashtags",
                check = { caption, profile, parsed, context ->
                    parsed.hashtags.size !=
                        parsed.hashtags
                            .map { it.lowercase() }
                            .distinct()
                            .size
                },
            ),
            CaptionLintRule(
                code = "caption.hashtagTooLong",
                severity = LintSeverity.WARNING,
                description = "a hashtag is longer than 30 graphemes",
                check = { caption, profile, parsed, context -> parsed.hashtags.any { graphemeCount(it) > 30 } },
            ),
            CaptionLintRule(
                code = "caption.hashtagNumericOnly",
                severity = LintSeverity.INFO,
                description = "a hashtag is only digits",
                check = { caption, profile, parsed, context -> parsed.hashtags.any { tag -> tag.drop(1).all { it.isDigit() } } },
            ),
            CaptionLintRule(
                code = "caption.mentionSelf",
                severity = LintSeverity.INFO,
                description = "caption mentions the account itself",
                check = {
                    caption,
                    profile,
                    parsed,
                    context,
                    ->
                    parsed.mentions.any { it.equals(context.accountHandle, ignoreCase = true) }
                },
            ),
            CaptionLintRule(
                code = "caption.urlShortener",
                severity = LintSeverity.WARNING,
                description = "shortened URL hides the destination",
                check = { caption, profile, parsed, context -> parsed.links.any { link -> shortenerHosts.any { link.contains(it) } } },
            ),
            CaptionLintRule(
                code = "caption.trackingParams",
                severity = LintSeverity.INFO,
                description = "link carries tracking parameters",
                check = { caption, profile, parsed, context -> parsed.links.any { it.contains("utm_") || it.contains("fbclid") } },
            ),
            CaptionLintRule(
                code = "caption.phoneNumber",
                severity = LintSeverity.WARNING,
                description = "caption contains something that looks like a phone number",
                check = { caption, profile, parsed, context -> Regex("""\+?\d[\d -]{7,}\d""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.emailAddress",
                severity = LintSeverity.WARNING,
                description = "caption contains an email address",
                check = { caption, profile, parsed, context -> Regex("""[\w.+-]+@[\w-]+\.[\w.]{2,}""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.missingCta",
                severity = LintSeverity.INFO,
                description = "no call to action detected",
                check = { caption, profile, parsed, context -> context.requireCallToAction && !hasCallToAction(caption) },
            ),
            CaptionLintRule(
                code = "caption.missingDisclosure",
                severity = LintSeverity.BLOCKER,
                description = "sponsored content without disclosure wording",
                check = { caption, profile, parsed, context -> context.sponsored && !hasDisclosureWording(caption) },
            ),
            CaptionLintRule(
                code = "caption.missingAiDisclosure",
                severity = LintSeverity.WARNING,
                description = "AI-generated content without disclosure wording or label",
                check = {
                    caption,
                    profile,
                    parsed,
                    context,
                    ->
                    context.aiGenerated && !profile.supportsAiContentLabel && !hasAiWording(caption)
                },
            ),
            CaptionLintRule(
                code = "caption.bannedPhrase",
                severity = LintSeverity.BLOCKER,
                description = "caption contains a phrase banned for this account",
                check = { caption, profile, parsed, context -> context.bannedPhrases.any { caption.contains(it, ignoreCase = true) } },
            ),
            CaptionLintRule(
                code = "caption.competitorMention",
                severity = LintSeverity.WARNING,
                description = "caption mentions a competitor handle",
                check = {
                    caption,
                    profile,
                    parsed,
                    context,
                    ->
                    parsed.mentions.any { mention -> context.competitorHandles.any { it.equals(mention, ignoreCase = true) } }
                },
            ),
            CaptionLintRule(
                code = "caption.unresolvedPlaceholder",
                severity = LintSeverity.BLOCKER,
                description = "caption still contains a template placeholder",
                check = { caption, profile, parsed, context -> Regex("""\{[a-zA-Z_][a-zA-Z0-9_]*\}""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.brokenHashtag",
                severity = LintSeverity.WARNING,
                description = "a # is not followed by a valid hashtag",
                check = { caption, profile, parsed, context -> Regex("""#(?![\p{L}\p{N}_])""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.brokenMention",
                severity = LintSeverity.WARNING,
                description = "an @ is not followed by a valid handle",
                check = { caption, profile, parsed, context -> Regex("""@(?![\w.])""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.repeatedWord",
                severity = LintSeverity.INFO,
                description = "the same word repeats back to back",
                check = { caption, profile, parsed, context -> hasRepeatedWord(caption) },
            ),
            CaptionLintRule(
                code = "caption.loremIpsum",
                severity = LintSeverity.BLOCKER,
                description = "placeholder lorem ipsum text",
                check = { caption, profile, parsed, context -> caption.contains("lorem ipsum", ignoreCase = true) },
            ),
            CaptionLintRule(
                code = "caption.todoMarker",
                severity = LintSeverity.BLOCKER,
                description = "TODO/FIXME marker left in the caption",
                check = { caption, profile, parsed, context -> Regex("""\b(TODO|FIXME|XXX)\b""").containsMatchIn(caption) },
            ),
            CaptionLintRule(
                code = "caption.firstLineHashtag",
                severity = LintSeverity.INFO,
                description = "caption starts with a hashtag instead of a hook",
                check = { caption, profile, parsed, context -> caption.trimStart().startsWith("#") },
            ),
        )

    fun lint(
        caption: String,
        profile: PlatformProfile,
        context: LintContext = LintContext(),
        disabledCodes: Set<String> = emptySet(),
    ): CaptionLintReport {
        val parsed = CaptionParser.parse(caption)
        val findings =
            rules
                .filter { it.code !in disabledCodes }
                .filter { rule -> runCatching { rule.check(caption, profile, parsed, context) }.getOrDefault(false) }
                .map { LintFinding(it.code, it.severity, it.description) }
        return CaptionLintReport(profile.platform, findings)
    }

    fun lintAll(
        captions: Map<Platform, String>,
        context: LintContext = LintContext(),
    ): List<CaptionLintReport> = captions.map { (platform, caption) -> lint(caption, PlatformProfiles.of(platform), context) }

    internal fun uppercaseRatio(text: String): Double {
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return 0.0
        return letters.count { it.isUpperCase() }.toDouble() / letters.length
    }

    internal fun countEmoji(text: String): Int {
        var count = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            if (codePoint in 0x1F300..0x1FAFF || codePoint in 0x2600..0x27BF) count++
        }
        return count
    }

    private val ctaPhrases =
        listOf(
            "guardalo",
            "guárdalo",
            "compartilo",
            "compártelo",
            "seguime",
            "sígueme",
            "comentá",
            "comenta",
            "probalo",
            "pruébalo",
            "save this",
            "share",
            "follow",
            "comment",
            "link in bio",
            "enlace en la bio",
            "link na bio",
            "salve",
            "compartilhe",
        )

    internal fun hasCallToAction(caption: String): Boolean = ctaPhrases.any { caption.contains(it, ignoreCase = true) }

    private val disclosurePhrases =
        listOf(
            "patrocinado",
            "sponsored",
            "publicidad",
            "advertisement",
            "#ad",
            "colaboración paga",
            "paid partnership",
            "afiliado",
            "affiliate",
            "regalo",
            "gifted",
        )

    internal fun hasDisclosureWording(caption: String): Boolean = disclosurePhrases.any { caption.contains(it, ignoreCase = true) }

    private val aiPhrases =
        listOf(
            "generado con ia",
            "ai-generated",
            "ai generated",
            "creado con ia",
            "asistencia de ia",
            "ai-assisted",
            "gerado com ia",
        )

    internal fun hasAiWording(caption: String): Boolean = aiPhrases.any { caption.contains(it, ignoreCase = true) }

    internal fun hasRepeatedWord(caption: String): Boolean {
        val words = caption.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        return words.zipWithNext().any { (a, b) -> a == b && a.length > 2 }
    }
}

/** A/B caption variants with deterministic assignment support. */
data class CaptionVariant(
    val id: String,
    val draft: CaptionDraft,
    val weight: Double = 1.0,
) {
    init {
        require(id.isNotBlank()) { "variant id must not be blank" }
        require(weight > 0.0) { "variant weight must be positive" }
    }
}

object CaptionVariants {
    /** Expands hook/CTA combinations into variants, capped to avoid explosion. */
    fun expand(
        base: CaptionDraft,
        hooks: List<String>,
        callToActions: List<String>,
        maxVariants: Int = 12,
    ): List<CaptionVariant> {
        require(maxVariants > 0) { "maxVariants must be positive" }
        val variants = mutableListOf<CaptionVariant>()
        for ((hookIndex, hook) in hooks.withIndex()) {
            for ((ctaIndex, cta) in callToActions.withIndex()) {
                if (variants.size >= maxVariants) return variants
                variants +=
                    CaptionVariant(
                        id = "h${hookIndex + 1}c${ctaIndex + 1}",
                        draft = base.copy(hook = hook, callToAction = cta),
                    )
            }
        }
        return variants
    }

    fun slugFor(draft: CaptionDraft): String = slugify(draft.hook.ifBlank { draft.title }, 48)
}
