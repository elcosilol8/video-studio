package com.rotalex.videostudio.core.engine.factory

/**
 * Public template discovery: ranking, featuring and moderation over the
 * templates accounts chose to publish. Ranking is deterministic given the
 * catalog snapshot and "now".
 */
object TemplateMarketplace {
    data class RankedTemplate(
        val template: CatalogTemplate,
        val score: Double,
        val reasons: List<String>,
    )

    fun rank(
        templates: List<CatalogTemplate>,
        nowEpochSec: Long,
        category: TemplateCategory? = null,
    ): List<RankedTemplate> =
        templates
            .filter {
                it.visibility == TemplateVisibility.PUBLIC &&
                    it.status == TemplateStatus.PUBLISHED
            }.filter { category == null || it.category == category }
            .map { template -> score(template, nowEpochSec) }
            .sortedByDescending { it.score }

    private fun score(
        template: CatalogTemplate,
        nowEpochSec: Long,
    ): RankedTemplate {
        val reasons = mutableListOf<String>()
        var score = 0.0
        val rating = template.averageRating()
        if (rating != null) {
            // Bayesian smoothing toward 3.5 with 10 pseudo-ratings.
            val smoothed =
                (template.ratingSum + 35.0) /
                    (template.ratingCount + 10.0)
            score += smoothed * 10
            reasons += "rating %.1f (%d votes)".format(rating, template.ratingCount)
        }
        val popularity = kotlin.math.log10(1.0 + template.useCount) * 8
        score += popularity
        if (template.useCount > 0) reasons += "${template.useCount} uses"
        score += kotlin.math.log10(1.0 + template.forkCount) * 4
        val ageDays =
            maxOf(
                0L,
                (nowEpochSec - template.createdAtEpochSec) / 86_400L,
            )
        val freshness = 10.0 / (1.0 + ageDays / 30.0)
        score += freshness
        if (ageDays <= 14) reasons += "new"
        return RankedTemplate(template, score, reasons)
    }

    fun featured(
        templates: List<CatalogTemplate>,
        nowEpochSec: Long,
        limit: Int = 6,
    ): List<RankedTemplate> {
        val ranked = rank(templates, nowEpochSec)
        val byCategory = ranked.groupBy { it.template.category }
        val featured = mutableListOf<RankedTemplate>()
        // One per category first, then fill by score: diversity over clones.
        for ((_, group) in byCategory.entries.sortedByDescending {
            it.value.first().score
        }) {
            if (featured.size >= limit) break
            featured += group.first()
        }
        for (candidate in ranked) {
            if (featured.size >= limit) break
            if (candidate !in featured) featured += candidate
        }
        return featured.sortedByDescending { it.score }
    }

    fun trending(
        templates: List<CatalogTemplate>,
        usesLast7Days: Map<String, Int>,
        nowEpochSec: Long,
        limit: Int = 10,
    ): List<RankedTemplate> =
        rank(templates, nowEpochSec)
            .map { ranked ->
                val recent = usesLast7Days[ranked.template.id] ?: 0
                ranked.copy(
                    score = ranked.score + recent * 2.0,
                    reasons = ranked.reasons + "$recent uses this week",
                )
            }.sortedByDescending { it.score }
            .take(limit)

    enum class ModerationFlag {
        MISSING_DESCRIPTION,
        NO_THUMBNAIL,
        LOW_RATING,
        STALE,
        SUSPICIOUS_NAME,
        NO_TAGS,
    }

    fun moderationFlags(
        template: CatalogTemplate,
        nowEpochSec: Long,
    ): Set<ModerationFlag> {
        val flags = mutableSetOf<ModerationFlag>()
        if (template.description.isBlank()) flags += ModerationFlag.MISSING_DESCRIPTION
        if (template.thumbnailAssetId == null) flags += ModerationFlag.NO_THUMBNAIL
        if (template.tags.isEmpty()) flags += ModerationFlag.NO_TAGS
        val rating = template.averageRating()
        if (rating != null && rating < 2.5 && template.ratingCount >= 5) {
            flags += ModerationFlag.LOW_RATING
        }
        if (nowEpochSec - template.updatedAtEpochSec > 365 * 86_400L) {
            flags += ModerationFlag.STALE
        }
        if (template.name == template.name.uppercase() &&
            template.name.length > 10
        ) {
            flags += ModerationFlag.SUSPICIOUS_NAME
        }
        return flags
    }

    fun publishableProblems(template: CatalogTemplate): List<String> {
        val problems = mutableListOf<String>()
        if (template.currentVersionId == null) problems += "no version published"
        if (template.description.length < 20) {
            problems += "description too short for public listing"
        }
        if (template.tags.size < 2) problems += "at least two tags required"
        if (template.status == TemplateStatus.ARCHIVED) {
            problems += "archived templates cannot be listed"
        }
        return problems
    }
}

/** Account health / churn-risk scoring from usage signals. */
object AccountHealth {
    enum class HealthBand { HEALTHY, WATCH, AT_RISK, CRITICAL }

    data class Signals(
        val daysSinceLastVideo: Long,
        val videosLast30Days: Int,
        val videosPrevious30Days: Int,
        val activeMembers: Int,
        val totalMembers: Int,
        val quotaFractionUsed: Double,
        val paymentFailures: Int,
        val supportTicketsOpen: Int,
    )

    data class HealthScore(
        val score: Int,
        val band: HealthBand,
        val factors: List<String>,
    )

    fun score(signals: Signals): HealthScore {
        var score = 100
        val factors = mutableListOf<String>()
        when {
            signals.daysSinceLastVideo > 60 -> {
                score -= 35
                factors += "no video in ${signals.daysSinceLastVideo}d"
            }
            signals.daysSinceLastVideo > 30 -> {
                score -= 20
                factors += "no video in ${signals.daysSinceLastVideo}d"
            }
            signals.daysSinceLastVideo > 14 -> {
                score -= 10
                factors += "slowing production"
            }
        }
        if (signals.videosPrevious30Days > 0) {
            val change =
                (
                    signals.videosLast30Days -
                        signals.videosPrevious30Days
                ).toDouble() /
                    signals.videosPrevious30Days
            when {
                change <= -0.5 -> {
                    score -= 25
                    factors += "production halved month over month"
                }
                change <= -0.25 -> {
                    score -= 12
                    factors += "production down 25%+"
                }
                change >= 0.5 -> {
                    score += 5
                    factors += "production growing"
                }
            }
        }
        if (signals.totalMembers > 1 && signals.activeMembers <= 1) {
            score -= 15
            factors += "only one active member"
        }
        when {
            signals.quotaFractionUsed >= 0.95 -> {
                score -= 10
                factors += "quota nearly exhausted (upgrade or churn)"
            }
            signals.quotaFractionUsed in 0.7..0.95 -> {
                score += 5
                factors += "healthy quota usage"
            }
            signals.quotaFractionUsed < 0.05 -> {
                score -= 10
                factors += "barely using the plan"
            }
        }
        if (signals.paymentFailures > 0) {
            score -= 15 * signals.paymentFailures
            factors += "${signals.paymentFailures} payment failures"
        }
        if (signals.supportTicketsOpen >= 3) {
            score -= 10
            factors += "many open support tickets"
        }
        val clamped = score.coerceIn(0, 100)
        val band =
            when {
                clamped >= 75 -> HealthBand.HEALTHY
                clamped >= 55 -> HealthBand.WATCH
                clamped >= 35 -> HealthBand.AT_RISK
                else -> HealthBand.CRITICAL
            }
        return HealthScore(clamped, band, factors)
    }
}
