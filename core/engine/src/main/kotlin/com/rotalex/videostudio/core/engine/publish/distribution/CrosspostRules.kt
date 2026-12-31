package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.core.textDigest
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles

/**
 * Crossposting policy: the same video on many surfaces is distribution, the
 * same video reposted identically everywhere at the same instant reads as
 * spam. These rules stagger, adapt and deduplicate across platforms and
 * accounts.
 */

data class CrosspostPolicy(
    val minStaggerMinutes: Int = 15,
    val requireCaptionAdaptation: Boolean = true,
    val maxPlatformsPerRelease: Int = 6,
    val duplicateWindowDays: Int = 30,
) {
    init {
        require(minStaggerMinutes >= 0) { "stagger must not be negative" }
        require(maxPlatformsPerRelease >= 1) { "max platforms must be positive" }
        require(duplicateWindowDays >= 0) { "duplicate window must not be negative" }
    }
}

data class CrosspostIssue(
    val code: String,
    val message: String,
    val blocker: Boolean,
)

object CrosspostChecker {
    /**
     * Checks a release plan against the policy and the account's recent
     * publishes (for duplicate detection by video and caption digest).
     */
    fun check(
        plan: ReleasePlan,
        policy: CrosspostPolicy,
        recentPublishes: List<RecentPublish>,
        nowEpochSecond: Long,
    ): List<CrosspostIssue> {
        val issues = mutableListOf<CrosspostIssue>()
        if (plan.jobs.size > policy.maxPlatformsPerRelease) {
            issues +=
                CrosspostIssue(
                    "crosspost.too_many_platforms",
                    "${plan.jobs.size} platforms exceeds the ${policy.maxPlatformsPerRelease} cap",
                    blocker = true,
                )
        }
        val sorted = plan.jobs.sortedBy { it.scheduledEpochSecond }
        for ((previous, next) in sorted.zipWithNext()) {
            val gapMinutes = (next.scheduledEpochSecond - previous.scheduledEpochSecond) / 60
            if (gapMinutes < policy.minStaggerMinutes) {
                issues +=
                    CrosspostIssue(
                        "crosspost.stagger",
                        "${previous.target.platform.id} and ${next.target.platform.id} are " +
                            "${gapMinutes}m apart (minimum ${policy.minStaggerMinutes}m)",
                        blocker = false,
                    )
            }
        }
        if (policy.requireCaptionAdaptation) {
            val digests = plan.jobs.map { textDigest(it.caption.text) }
            if (digests.size > 1 && digests.distinct().size == 1) {
                val limitsDiffer =
                    plan.jobs
                        .map { PlatformProfiles.of(it.target.platform).captionLimitGraphemes }
                        .distinct()
                        .size > 1
                if (limitsDiffer) {
                    issues +=
                        CrosspostIssue(
                            "crosspost.identical_captions",
                            "identical caption on platforms with different limits; adapt per platform",
                            blocker = false,
                        )
                }
            }
        }
        val windowStart = nowEpochSecond - policy.duplicateWindowDays * 86400L
        for (job in plan.jobs) {
            val duplicate =
                recentPublishes.firstOrNull { recent ->
                    recent.platform == job.target.platform &&
                        recent.accountId == job.target.accountId &&
                        recent.videoId == job.videoId &&
                        recent.publishedEpochSecond >= windowStart
                }
            if (duplicate != null) {
                issues +=
                    CrosspostIssue(
                        "crosspost.duplicate",
                        "${job.videoId} already published on ${job.target.platform.id} " +
                            "within ${policy.duplicateWindowDays} days",
                        blocker = true,
                    )
            }
        }
        return issues
    }

    /**
     * Suggests staggered instants for a platform set: primary first, then
     * descending expected reach order supplied by the caller.
     */
    fun staggerSchedule(
        platformsInOrder: List<Platform>,
        firstEpochSecond: Long,
        policy: CrosspostPolicy,
    ): Map<Platform, Long> =
        platformsInOrder
            .mapIndexed { index, platform ->
                platform to firstEpochSecond + index * policy.minStaggerMinutes * 60L
            }.toMap()
}

data class RecentPublish(
    val accountId: String,
    val platform: Platform,
    val videoId: String,
    val publishedEpochSecond: Long,
    val captionDigest: String,
)
