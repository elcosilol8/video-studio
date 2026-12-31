package com.rotalex.videostudio.core.engine.publish.compliance

import com.rotalex.videostudio.core.engine.publish.captions.CaptionTemplates
import com.rotalex.videostudio.core.engine.publish.core.graphemeCount
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles

/**
 * Compliance and accessibility for publishing: sponsorship/AI disclosure,
 * third-party credits with licence obligations, subtitle track validation,
 * alt text, and audience restrictions. These are gates, not decorations: a
 * post that fails them does not enter the approval queue.
 */

enum class DisclosureKind {
    SPONSORED,
    GIFTED,
    AFFILIATE,
    AI_GENERATED,
    AI_ASSISTED,
}

data class DisclosureRequirement(
    val kind: DisclosureKind,
    val captionWordingRequired: Boolean,
    val platformLabelAvailable: Boolean,
    val templateKey: String,
)

object DisclosurePolicy {
    /**
     * What each disclosure needs on a platform: caption wording always for
     * commercial relationships; AI content may use the platform label where
     * one exists, with caption wording as the fallback.
     */
    fun requirement(
        kind: DisclosureKind,
        platform: Platform,
    ): DisclosureRequirement {
        val profile = PlatformProfiles.of(platform)
        return when (kind) {
            DisclosureKind.SPONSORED ->
                DisclosureRequirement(
                    kind,
                    captionWordingRequired = true,
                    platformLabelAvailable = profile.supportsPaidPartnershipLabel,
                    templateKey = "disclosure.sponsored",
                )
            DisclosureKind.GIFTED ->
                DisclosureRequirement(
                    kind,
                    true,
                    profile.supportsPaidPartnershipLabel,
                    "disclosure.gifted",
                )
            DisclosureKind.AFFILIATE ->
                DisclosureRequirement(
                    kind,
                    true,
                    false,
                    "disclosure.affiliate",
                )
            DisclosureKind.AI_GENERATED ->
                DisclosureRequirement(
                    kind,
                    captionWordingRequired = !profile.supportsAiContentLabel,
                    platformLabelAvailable = profile.supportsAiContentLabel,
                    templateKey = "disclosure.ai",
                )
            DisclosureKind.AI_ASSISTED ->
                DisclosureRequirement(
                    kind,
                    captionWordingRequired = !profile.supportsAiContentLabel,
                    platformLabelAvailable = profile.supportsAiContentLabel,
                    templateKey = "disclosure.aiAssisted",
                )
        }
    }

    fun wording(
        kind: DisclosureKind,
        language: String,
    ): String = CaptionTemplates.render(requirement(kind, Platform.INSTAGRAM_REELS).templateKey, language)

    /** Appends required disclosure wording to a caption when missing. */
    fun ensureWording(
        caption: String,
        kinds: Set<DisclosureKind>,
        platform: Platform,
        language: String,
    ): String {
        var result = caption
        for (kind in kinds.sortedBy { it.ordinal }) {
            val requirement = requirement(kind, platform)
            if (!requirement.captionWordingRequired) continue
            val text = CaptionTemplates.render(requirement.templateKey, language)
            if (text.isNotBlank() && !result.contains(text, ignoreCase = true)) {
                result = if (result.isBlank()) text else "$result\n\n$text"
            }
        }
        return result
    }
}

enum class LicenceKind {
    CC0,
    CC_BY,
    CC_BY_SA,
    CC_BY_NC,
    CC_BY_ND,
    CC_BY_NC_SA,
    ROYALTY_FREE,
    OWN_WORK,
    UNKNOWN,
}

data class AssetCredit(
    val assetId: String,
    val kind: String,
    val title: String,
    val creator: String,
    val licence: LicenceKind,
    val sourceUrl: String? = null,
    val modified: Boolean = false,
) {
    val requiresAttribution: Boolean
        get() =
            licence in
                setOf(
                    LicenceKind.CC_BY,
                    LicenceKind.CC_BY_SA,
                    LicenceKind.CC_BY_NC,
                    LicenceKind.CC_BY_ND,
                    LicenceKind.CC_BY_NC_SA,
                )

    val forbidsCommercialUse: Boolean
        get() =
            licence in
                setOf(
                    LicenceKind.CC_BY_NC,
                    LicenceKind.CC_BY_NC_SA,
                )

    val forbidsDerivatives: Boolean get() = licence == LicenceKind.CC_BY_ND

    fun attributionLine(language: String): String {
        val templateKey = if (kind == "music") "credit.music" else "credit.footage"
        return CaptionTemplates.render(
            templateKey,
            language,
            mapOf(
                "title" to title,
                "artist" to creator,
                "source" to creator,
                "license" to licence.name.replace('_', ' '),
            ),
        )
    }
}

data class CreditIssue(
    val assetId: String,
    val code: String,
    val message: String,
    val blocker: Boolean,
)

object CreditChecker {
    /**
     * Licence gate: unknown licences block, non-commercial assets block
     * monetised posts, no-derivatives assets block edited use, and every
     * attribution-required asset must appear in the credits text.
     */
    fun check(
        credits: List<AssetCredit>,
        monetised: Boolean,
        creditsText: String,
    ): List<CreditIssue> {
        val issues = mutableListOf<CreditIssue>()
        for (credit in credits) {
            when {
                credit.licence == LicenceKind.UNKNOWN ->
                    issues +=
                        CreditIssue(
                            credit.assetId,
                            "credit.licence.unknown",
                            "licence of '${credit.title}' is unknown; do not publish",
                            blocker = true,
                        )
                monetised && credit.forbidsCommercialUse ->
                    issues +=
                        CreditIssue(
                            credit.assetId,
                            "credit.licence.noncommercial",
                            "'${credit.title}' forbids commercial use but the post is monetised",
                            blocker = true,
                        )
                credit.modified && credit.forbidsDerivatives ->
                    issues +=
                        CreditIssue(
                            credit.assetId,
                            "credit.licence.no_derivatives",
                            "'${credit.title}' forbids derivatives but the asset was modified",
                            blocker = true,
                        )
            }
            if (credit.requiresAttribution &&
                !creditsText.contains(credit.creator, ignoreCase = true)
            ) {
                issues +=
                    CreditIssue(
                        credit.assetId,
                        "credit.attribution.missing",
                        "attribution for '${credit.title}' (${credit.creator}) is missing",
                        blocker = true,
                    )
            }
        }
        return issues
    }

    /** Builds the credits block appended to descriptions. */
    fun creditsBlock(
        credits: List<AssetCredit>,
        language: String,
    ): String =
        credits
            .filter { it.requiresAttribution }
            .sortedWith(compareBy<AssetCredit> { it.kind }.thenBy { it.title })
            .joinToString("\n") { it.attributionLine(language) }
}

/** One subtitle cue. Times are seconds from the video start. */
data class SubtitleCue(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
) {
    val durationSeconds: Double get() = endSeconds - startSeconds
    val charactersPerSecond: Double
        get() =
            if (durationSeconds <= 0) {
                Double.POSITIVE_INFINITY
            } else {
                graphemeCount(text) / durationSeconds
            }
}

data class SubtitleTrack(
    val language: String,
    val cues: List<SubtitleCue>,
    val format: SubtitleFormat,
)

enum class SubtitleFormat { SRT, VTT }

data class SubtitleIssue(
    val cueIndex: Int,
    val code: String,
    val message: String,
)

object SubtitleCodec {
    /** Parses SRT or WebVTT content; malformed cues are skipped, not fatal. */
    fun parse(
        content: String,
        language: String,
    ): SubtitleTrack {
        val format =
            if (content.trimStart().startsWith("WEBVTT")) {
                SubtitleFormat.VTT
            } else {
                SubtitleFormat.SRT
            }
        val cues = mutableListOf<SubtitleCue>()
        val blocks = content.replace("\r\n", "\n").split(Regex("\n\\s*\n"))
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val timingIndex = lines.indexOfFirst { "-->" in it }
            if (timingIndex < 0) continue
            val timing = lines[timingIndex].split("-->")
            if (timing.size != 2) continue
            val start = parseTimestamp(timing[0].trim()) ?: continue
            val end = parseTimestamp(timing[1].trim().split(' ').first()) ?: continue
            val text =
                lines
                    .drop(timingIndex + 1)
                    .joinToString(" ")
                    .replace(Regex("<[^>]+>"), "")
                    .trim()
            if (text.isEmpty()) continue
            cues += SubtitleCue(start, end, text)
        }
        return SubtitleTrack(language, cues.sortedBy { it.startSeconds }, format)
    }

    fun parseTimestamp(text: String): Double? {
        val normalised = text.replace(',', '.')
        val parts = normalised.split(':')
        return when (parts.size) {
            3 -> {
                val hours = parts[0].toDoubleOrNull() ?: return null
                val minutes = parts[1].toDoubleOrNull() ?: return null
                val seconds = parts[2].toDoubleOrNull() ?: return null
                hours * 3600 + minutes * 60 + seconds
            }
            2 -> {
                val minutes = parts[0].toDoubleOrNull() ?: return null
                val seconds = parts[1].toDoubleOrNull() ?: return null
                minutes * 60 + seconds
            }
            else -> null
        }
    }

    fun formatTimestamp(
        seconds: Double,
        format: SubtitleFormat,
    ): String {
        val totalMillis = (seconds * 1000).toLong()
        val hours = totalMillis / 3_600_000
        val minutes = (totalMillis % 3_600_000) / 60_000
        val secs = (totalMillis % 60_000) / 1000
        val millis = totalMillis % 1000
        val separator = if (format == SubtitleFormat.SRT) "," else "."
        return hours.toString().padStart(2, '0') + ":" +
            minutes.toString().padStart(2, '0') + ":" +
            secs.toString().padStart(2, '0') + separator +
            millis.toString().padStart(3, '0')
    }

    fun render(
        track: SubtitleTrack,
        format: SubtitleFormat = track.format,
    ): String {
        val builder = StringBuilder()
        if (format == SubtitleFormat.VTT) builder.appendLine("WEBVTT").appendLine()
        for ((index, cue) in track.cues.withIndex()) {
            if (format == SubtitleFormat.SRT) builder.appendLine(index + 1)
            builder.appendLine(
                "${formatTimestamp(cue.startSeconds, format)} --> " +
                    formatTimestamp(cue.endSeconds, format),
            )
            builder.appendLine(cue.text)
            builder.appendLine()
        }
        return builder.toString().trimEnd() + "\n"
    }

    fun convert(
        track: SubtitleTrack,
        to: SubtitleFormat,
    ): SubtitleTrack = track.copy(format = to)
}

object SubtitleValidator {
    const val MAX_CHARACTERS_PER_SECOND: Double = 21.0
    const val MIN_CUE_SECONDS: Double = 0.8
    const val MAX_CUE_SECONDS: Double = 7.0
    const val MAX_LINE_GRAPHEMES: Int = 42

    /**
     * Readability gate: cues must not overlap, must stay on screen long
     * enough to read, and must not demand superhuman reading speed.
     */
    fun validate(
        track: SubtitleTrack,
        videoDurationSeconds: Double,
    ): List<SubtitleIssue> {
        val issues = mutableListOf<SubtitleIssue>()
        val cues = track.cues.sortedBy { it.startSeconds }
        for ((index, cue) in cues.withIndex()) {
            if (cue.endSeconds <= cue.startSeconds) {
                issues += SubtitleIssue(index, "subtitle.timing.inverted", "cue ends before it starts")
            }
            if (cue.durationSeconds < MIN_CUE_SECONDS) {
                issues +=
                    SubtitleIssue(
                        index,
                        "subtitle.timing.short",
                        "cue shows for ${cue.durationSeconds}s (minimum $MIN_CUE_SECONDS)",
                    )
            }
            if (cue.durationSeconds > MAX_CUE_SECONDS) {
                issues +=
                    SubtitleIssue(
                        index,
                        "subtitle.timing.long",
                        "cue shows for ${cue.durationSeconds}s (maximum $MAX_CUE_SECONDS)",
                    )
            }
            if (cue.charactersPerSecond > MAX_CHARACTERS_PER_SECOND) {
                issues +=
                    SubtitleIssue(
                        index,
                        "subtitle.reading_speed",
                        "cue needs ${cue.charactersPerSecond} chars/s (maximum $MAX_CHARACTERS_PER_SECOND)",
                    )
            }
            if (cue.endSeconds > videoDurationSeconds + 0.5) {
                issues +=
                    SubtitleIssue(
                        index,
                        "subtitle.beyond_video",
                        "cue ends after the video (${cue.endSeconds}s > ${videoDurationSeconds}s)",
                    )
            }
            val longestLine = cue.text.lines().maxOfOrNull { graphemeCount(it) } ?: 0
            if (longestLine > MAX_LINE_GRAPHEMES) {
                issues +=
                    SubtitleIssue(
                        index,
                        "subtitle.line.long",
                        "line has $longestLine graphemes (maximum $MAX_LINE_GRAPHEMES)",
                    )
            }
            if (index > 0 && cue.startSeconds < cues[index - 1].endSeconds) {
                issues += SubtitleIssue(index, "subtitle.overlap", "cue overlaps the previous cue")
            }
        }
        if (cues.isEmpty()) {
            issues += SubtitleIssue(-1, "subtitle.empty", "track has no cues")
        }
        return issues
    }

    /** Coverage: share of the video timeline covered by some cue. */
    fun coverage(
        track: SubtitleTrack,
        videoDurationSeconds: Double,
    ): Double {
        if (videoDurationSeconds <= 0) return 0.0
        val covered = track.cues.sumOf { maxOf(it.durationSeconds, 0.0) }
        return (covered / videoDurationSeconds).coerceIn(0.0, 1.0)
    }
}

object AltTextBuilder {
    const val MAX_GRAPHEMES: Int = 1000

    /**
     * Builds alt text from structured facts. Alt text describes the video for
     * screen readers; it is not a second caption and never carries hashtags.
     */
    fun build(
        language: String,
        subject: String,
        action: String,
        onScreenText: String = "",
        durationSeconds: Double = 0.0,
    ): String {
        val prefix = CaptionTemplates.render("alt.prefix", language)
        val parts = mutableListOf<String>()
        if (prefix.isNotBlank()) parts += prefix
        parts += subject.trim().trimEnd('.') + "."
        if (action.isNotBlank()) parts += action.trim().trimEnd('.') + "."
        if (onScreenText.isNotBlank()) {
            parts +=
                when (language) {
                    "en" -> "On-screen text: \"$onScreenText\"."
                    "pt" -> "Texto na tela: \"$onScreenText\"."
                    else -> "Texto en pantalla: \"$onScreenText\"."
                }
        }
        if (durationSeconds > 0) {
            val seconds = durationSeconds.toInt()
            parts +=
                when (language) {
                    "en" -> "Duration: $seconds seconds."
                    "pt" -> "Duração: $seconds segundos."
                    else -> "Duración: $seconds segundos."
                }
        }
        val joined = parts.joinToString(" ")
        return if (graphemeCount(joined) <= MAX_GRAPHEMES) {
            joined
        } else {
            joined.take(MAX_GRAPHEMES).trimEnd() + "…"
        }
    }

    fun validate(altText: String): List<String> {
        val problems = mutableListOf<String>()
        if (altText.isBlank()) problems += "alt text is empty"
        if (graphemeCount(altText) > MAX_GRAPHEMES) problems += "alt text exceeds $MAX_GRAPHEMES graphemes"
        if (altText.contains('#')) problems += "alt text contains hashtags"
        if (altText.contains("http")) problems += "alt text contains a link"
        return problems
    }
}

enum class AudienceRestriction {
    NONE,
    AGE_18_PLUS,
    AGE_21_PLUS,
    REGION_LIMITED,
}

data class RestrictionCheck(
    val restriction: AudienceRestriction,
    val allowedRegions: Set<String> = emptySet(),
    val blockedRegions: Set<String> = emptySet(),
) {
    /** ISO country codes, uppercase. Empty allowed set means all allowed. */
    fun regionAllowed(countryCode: String): Boolean {
        val code = countryCode.uppercase()
        if (code in blockedRegions.map { it.uppercase() }) return false
        if (allowedRegions.isEmpty()) return true
        return code in allowedRegions.map { it.uppercase() }
    }
}

object BrandSafety {
    /**
     * Screens text against an account's own blocklist plus a small set of
     * universal red flags. Returns matched terms; the caller decides policy.
     */
    fun screen(
        text: String,
        blocklist: List<String>,
    ): List<String> {
        val lower = text.lowercase()
        return blocklist.filter { term ->
            term.isNotBlank() && lower.contains(term.lowercase())
        }
    }

    private val universalRedFlags =
        listOf(
            "guaranteed income",
            "ingresos garantizados",
            "get rich quick",
            "hacete rico",
            "miracle cure",
            "cura milagrosa",
        )

    fun universalFlags(text: String): List<String> = screen(text, universalRedFlags)
}
