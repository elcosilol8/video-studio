package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.core.formatIsoUtc
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles

/**
 * Platform adapter port. Production adapters speak each platform's API over
 * Ktor (see the adapters package and docs/numero-95.md); this file defines the
 * contract they implement, the payload mapping table, the error taxonomy every
 * failure is classified into, and a scripted fake for tests and dry runs.
 *
 * No adapter ever receives credentials from this layer: authentication is the
 * connector's job, and jobs carry only account ids and handles.
 */

enum class ErrorCategory {
    AUTH,
    QUOTA,
    MEDIA,
    VALIDATION,
    POLICY,
    NETWORK,
    SERVER,
    UNKNOWN,
}

data class PublishError(
    val code: String,
    val category: ErrorCategory,
    val retryable: Boolean,
    val httpStatusHint: Int,
    val operatorAction: String,
)

object PublishErrors {
    val catalog: List<PublishError> =
        listOf(
            PublishError(
                code = "auth.expired",
                category = ErrorCategory.AUTH,
                retryable = false,
                httpStatusHint = 401,
                operatorAction = "reconnect the account; the token expired",
            ),
            PublishError(
                code = "auth.revoked",
                category = ErrorCategory.AUTH,
                retryable = false,
                httpStatusHint = 401,
                operatorAction = "reconnect the account; access was revoked",
            ),
            PublishError(
                code = "auth.insufficient_scope",
                category = ErrorCategory.AUTH,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "reconnect granting the publish scope",
            ),
            PublishError(
                code = "auth.account_locked",
                category = ErrorCategory.AUTH,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "resolve the account lock on the platform",
            ),
            PublishError(
                code = "quota.daily_exceeded",
                category = ErrorCategory.QUOTA,
                retryable = false,
                httpStatusHint = 429,
                operatorAction = "wait for the daily quota reset or raise the cap",
            ),
            PublishError(
                code = "quota.rate_limited",
                category = ErrorCategory.QUOTA,
                retryable = true,
                httpStatusHint = 429,
                operatorAction = "back off and retry after the rate window",
            ),
            PublishError(
                code = "quota.upload_limit",
                category = ErrorCategory.QUOTA,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "account upload limit reached for this period",
            ),
            PublishError(
                code = "media.unsupported_codec",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "re-encode with a supported codec",
            ),
            PublishError(
                code = "media.too_large",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 413,
                operatorAction = "compress or split the file",
            ),
            PublishError(
                code = "media.too_long",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "trim the video to the platform maximum",
            ),
            PublishError(
                code = "media.too_short",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "pad or merge; below the platform minimum",
            ),
            PublishError(
                code = "media.aspect_rejected",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "re-render in an accepted aspect ratio",
            ),
            PublishError(
                code = "media.corrupt",
                category = ErrorCategory.MEDIA,
                retryable = true,
                httpStatusHint = 400,
                operatorAction = "re-upload; the transfer may have corrupted bytes",
            ),
            PublishError(
                code = "media.processing_failed",
                category = ErrorCategory.MEDIA,
                retryable = true,
                httpStatusHint = 500,
                operatorAction = "platform processing failed; retry the upload",
            ),
            PublishError(
                code = "caption.too_long",
                category = ErrorCategory.VALIDATION,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "shorten the caption to the platform limit",
            ),
            PublishError(
                code = "caption.hashtags_exceeded",
                category = ErrorCategory.VALIDATION,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "remove hashtags above the platform limit",
            ),
            PublishError(
                code = "caption.banned_content",
                category = ErrorCategory.POLICY,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "caption violates platform policy; rewrite it",
            ),
            PublishError(
                code = "policy.copyright_claim",
                category = ErrorCategory.POLICY,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "resolve the copyright claim before republishing",
            ),
            PublishError(
                code = "policy.age_restricted",
                category = ErrorCategory.POLICY,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "content is age-restricted on this surface",
            ),
            PublishError(
                code = "policy.region_blocked",
                category = ErrorCategory.POLICY,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "content is blocked in the target region",
            ),
            PublishError(
                code = "policy.duplicate_post",
                category = ErrorCategory.POLICY,
                retryable = false,
                httpStatusHint = 409,
                operatorAction = "an identical post already exists",
            ),
            PublishError(
                code = "policy.spam_flagged",
                category = ErrorCategory.POLICY,
                retryable = false,
                httpStatusHint = 403,
                operatorAction = "platform flagged the post as spam; slow the cadence",
            ),
            PublishError(
                code = "network.timeout",
                category = ErrorCategory.NETWORK,
                retryable = true,
                httpStatusHint = 0,
                operatorAction = "retry; the request timed out",
            ),
            PublishError(
                code = "network.connection_reset",
                category = ErrorCategory.NETWORK,
                retryable = true,
                httpStatusHint = 0,
                operatorAction = "retry; the connection was reset",
            ),
            PublishError(
                code = "network.dns_failure",
                category = ErrorCategory.NETWORK,
                retryable = true,
                httpStatusHint = 0,
                operatorAction = "retry; DNS resolution failed",
            ),
            PublishError(
                code = "server.internal_error",
                category = ErrorCategory.SERVER,
                retryable = true,
                httpStatusHint = 500,
                operatorAction = "platform internal error; retry with backoff",
            ),
            PublishError(
                code = "server.bad_gateway",
                category = ErrorCategory.SERVER,
                retryable = true,
                httpStatusHint = 502,
                operatorAction = "platform gateway error; retry with backoff",
            ),
            PublishError(
                code = "server.unavailable",
                category = ErrorCategory.SERVER,
                retryable = true,
                httpStatusHint = 503,
                operatorAction = "platform unavailable; retry with backoff",
            ),
            PublishError(
                code = "server.maintenance",
                category = ErrorCategory.SERVER,
                retryable = true,
                httpStatusHint = 503,
                operatorAction = "platform maintenance window; retry later",
            ),
            PublishError(
                code = "schedule.too_soon",
                category = ErrorCategory.VALIDATION,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "schedule further ahead than the platform lead time",
            ),
            PublishError(
                code = "schedule.too_far",
                category = ErrorCategory.VALIDATION,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "schedule within the platform horizon",
            ),
            PublishError(
                code = "schedule.in_past",
                category = ErrorCategory.VALIDATION,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "the scheduled instant is in the past",
            ),
            PublishError(
                code = "cover.unsupported",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 400,
                operatorAction = "custom covers are not supported here",
            ),
            PublishError(
                code = "cover.too_large",
                category = ErrorCategory.MEDIA,
                retryable = false,
                httpStatusHint = 413,
                operatorAction = "shrink the cover image",
            ),
            PublishError(
                code = "unknown",
                category = ErrorCategory.UNKNOWN,
                retryable = true,
                httpStatusHint = 0,
                operatorAction = "unclassified failure; inspect the raw response",
            ),
        )

    private val byCode: Map<String, PublishError> = catalog.associateBy { it.code }

    fun of(code: String): PublishError = byCode[code] ?: byCode.getValue("unknown")

    fun isRetryable(code: String): Boolean = of(code).retryable

    fun retryableCodes(): List<String> = catalog.filter { it.retryable }.map { it.code }

    fun byCategory(category: ErrorCategory): List<PublishError> = catalog.filter { it.category == category }

    /**
     * Classifies a raw platform failure (HTTP status + message) into the
     * taxonomy. Message keywords win over status because platforms return
     * misleading statuses (a copyright block as 400, a quota as 403).
     */
    fun classify(
        httpStatus: Int,
        message: String,
    ): PublishError {
        val lower = message.lowercase()
        val byKeyword =
            when {
                "copyright" in lower -> "policy.copyright_claim"
                "duplicate" in lower -> "policy.duplicate_post"
                "spam" in lower -> "policy.spam_flagged"
                "age" in lower && "restrict" in lower -> "policy.age_restricted"
                "token" in lower && ("expired" in lower || "invalid" in lower) -> "auth.expired"
                "revoked" in lower -> "auth.revoked"
                "permission" in lower || "scope" in lower -> "auth.insufficient_scope"
                "quota" in lower -> "quota.daily_exceeded"
                "rate" in lower && "limit" in lower -> "quota.rate_limited"
                "codec" in lower -> "media.unsupported_codec"
                "too large" in lower || "file size" in lower -> "media.too_large"
                "too long" in lower || "duration" in lower -> "media.too_long"
                "aspect" in lower -> "media.aspect_rejected"
                "caption" in lower && "long" in lower -> "caption.too_long"
                "hashtag" in lower -> "caption.hashtags_exceeded"
                "timeout" in lower || "timed out" in lower -> "network.timeout"
                "maintenance" in lower -> "server.maintenance"
                else -> null
            }
        if (byKeyword != null) return of(byKeyword)
        return when (httpStatus) {
            400 -> of("caption.too_long").copy(code = "validation.bad_request")
            401 -> of("auth.expired")
            403 -> of("auth.insufficient_scope")
            409 -> of("policy.duplicate_post")
            413 -> of("media.too_large")
            429 -> of("quota.rate_limited")
            500 -> of("server.internal_error")
            502 -> of("server.bad_gateway")
            503 -> of("server.unavailable")
            0 -> of("network.timeout")
            else -> of("unknown")
        }
    }
}

/** How a job's fields map onto one platform's publish payload. */
data class PlatformPayloadMapping(
    val platform: Platform,
    val captionField: String,
    val titleField: String?,
    val scheduleField: String?,
    val staticFields: Map<String, String>,
)

object PayloadMappings {
    val all: List<PlatformPayloadMapping> =
        listOf(
            PlatformPayloadMapping(
                platform = Platform.INSTAGRAM_REELS,
                captionField = "caption",
                titleField = null,
                scheduleField = "scheduled_publish_time",
                staticFields = mapOf("media_type" to "REELS", "share_to_feed" to "true"),
            ),
            PlatformPayloadMapping(
                platform = Platform.TIKTOK,
                captionField = "title",
                titleField = null,
                scheduleField = "schedule_time",
                staticFields =
                    mapOf(
                        "privacy_level" to "PUBLIC_TO_EVERYONE",
                        "disable_duet" to "false",
                        "disable_stitch" to "false",
                        "disable_comment" to "false",
                    ),
            ),
            PlatformPayloadMapping(
                platform = Platform.YOUTUBE_SHORTS,
                captionField = "description",
                titleField = "title",
                scheduleField = "publish_at",
                staticFields = mapOf("category_id" to "27", "privacy_status" to "public", "self_declared_made_for_kids" to "false"),
            ),
            PlatformPayloadMapping(
                platform = Platform.YOUTUBE_VIDEO,
                captionField = "description",
                titleField = "title",
                scheduleField = "publish_at",
                staticFields =
                    mapOf(
                        "category_id" to "27",
                        "privacy_status" to "public",
                        "self_declared_made_for_kids" to "false",
                        "embeddable" to "true",
                    ),
            ),
            PlatformPayloadMapping(
                platform = Platform.THREADS,
                captionField = "text",
                titleField = null,
                scheduleField = null,
                staticFields = mapOf("media_type" to "VIDEO"),
            ),
            PlatformPayloadMapping(
                platform = Platform.X_VIDEO,
                captionField = "text",
                titleField = null,
                scheduleField = "scheduled_at",
                staticFields = mapOf("media_category" to "tweet_video"),
            ),
            PlatformPayloadMapping(
                platform = Platform.FACEBOOK_REELS,
                captionField = "description",
                titleField = null,
                scheduleField = "scheduled_publish_time",
                staticFields = mapOf("published" to "false"),
            ),
            PlatformPayloadMapping(
                platform = Platform.LINKEDIN_VIDEO,
                captionField = "commentary",
                titleField = "title",
                scheduleField = "scheduled_at",
                staticFields = mapOf("visibility" to "PUBLIC", "distribution" to "MAIN_FEED"),
            ),
            PlatformPayloadMapping(
                platform = Platform.PINTEREST_VIDEO,
                captionField = "description",
                titleField = "title",
                scheduleField = "publish_at",
                staticFields = mapOf("media_type" to "video"),
            ),
            PlatformPayloadMapping(
                platform = Platform.WHATSAPP_STATUS,
                captionField = "caption",
                titleField = null,
                scheduleField = null,
                staticFields = mapOf(),
            ),
        )

    private val byPlatform = all.associateBy { it.platform }

    fun of(platform: Platform): PlatformPayloadMapping = byPlatform.getValue(platform)
}

/** A ready-to-send publish request: ordered fields, no credentials. */
data class PublishRequest(
    val jobId: String,
    val platform: Platform,
    val idempotencyKey: String,
    val fields: List<Pair<String, String>>,
    val mediaAssetId: String,
    val coverAssetId: String?,
) {
    fun field(name: String): String? = fields.firstOrNull { it.first == name }?.second

    /** Stable rendering for dry-run output and golden tests. */
    fun render(): String =
        buildString {
            appendLine("platform=${platform.id} job=$jobId key=$idempotencyKey")
            appendLine("media=$mediaAssetId cover=${coverAssetId ?: "-"}")
            for ((name, value) in fields) appendLine("$name=$value")
        }.trimEnd()
}

object PayloadBuilder {
    /**
     * Builds the request for a job. Scheduling fields are only emitted when
     * the platform supports native scheduling and the instant is in the
     * future; otherwise the factory publishes at the instant itself and the
     * payload is a publish-now request.
     */
    fun build(
        job: PublishJob,
        mediaAssetId: String,
        nowEpochSecond: Long,
    ): PublishRequest {
        val mapping = PayloadMappings.of(job.target.platform)
        val profile = PlatformProfiles.of(job.target.platform)
        val fields = mutableListOf<Pair<String, String>>()
        val titleField = mapping.titleField
        val title = job.caption.title
        if (titleField != null && title != null) {
            fields += titleField to title
        }
        fields += mapping.captionField to job.caption.text
        if (mapping.scheduleField != null &&
            profile.canScheduleNatively &&
            job.scheduledEpochSecond > nowEpochSecond
        ) {
            fields += mapping.scheduleField to formatIsoUtc(job.scheduledEpochSecond)
        }
        for ((name, value) in mapping.staticFields) fields += name to value
        if (profile.supportsAiContentLabel) fields += "ai_content_label" to "declared"
        val firstComment = job.caption.firstComment
        if (firstComment != null && profile.supportsFirstComment) {
            fields += "first_comment" to firstComment
        }
        return PublishRequest(
            jobId = job.id,
            platform = job.target.platform,
            idempotencyKey = job.idempotencyKey,
            fields = fields,
            mediaAssetId = mediaAssetId,
            coverAssetId = if (profile.supportsCustomCover) job.coverAssetId else null,
        )
    }
}

sealed interface PublishOutcome {
    data class Published(
        val remotePostId: String,
        val remoteUrl: String?,
        val publishedEpochSecond: Long,
    ) : PublishOutcome

    data class ScheduledRemote(
        val remotePostId: String,
        val scheduledEpochSecond: Long,
    ) : PublishOutcome

    data class Failed(
        val error: PublishError,
        val rawMessage: String,
    ) : PublishOutcome
}

/**
 * The adapter port. Implementations must be idempotent on
 * [PublishRequest.idempotencyKey]: resending the same key returns the
 * original outcome instead of creating a second post.
 */
interface PlatformPublisher {
    val platform: Platform

    fun publish(
        request: PublishRequest,
        nowEpochSecond: Long,
    ): PublishOutcome

    fun fetchSnapshot(remotePostId: String): RemotePostSnapshot?

    fun delete(remotePostId: String): Boolean

    fun editCaption(
        remotePostId: String,
        newCaption: String,
    ): Boolean
}

/**
 * Scripted fake: outcomes are queued per job id, snapshots are registered by
 * the test, and every call is recorded. Used by the whole test suite and by
 * dry-run mode, so no test ever touches a real platform.
 */
class FakePlatformPublisher(
    override val platform: Platform,
) : PlatformPublisher {
    private val scriptedOutcomes = mutableMapOf<String, ArrayDeque<PublishOutcome>>()
    private val snapshots = mutableMapOf<String, RemotePostSnapshot>()
    private val seenIdempotencyKeys = mutableMapOf<String, PublishOutcome>()

    val publishCalls = mutableListOf<PublishRequest>()
    val deleteCalls = mutableListOf<String>()
    val editCaptionCalls = mutableListOf<Pair<String, String>>()

    fun script(
        jobId: String,
        vararg outcomes: PublishOutcome,
    ) {
        scriptedOutcomes.getOrPut(jobId) { ArrayDeque() }.addAll(outcomes)
    }

    fun registerSnapshot(snapshot: RemotePostSnapshot) {
        snapshots[snapshot.remotePostId] = snapshot
    }

    override fun publish(
        request: PublishRequest,
        nowEpochSecond: Long,
    ): PublishOutcome {
        publishCalls += request
        seenIdempotencyKeys[request.idempotencyKey]?.let { return it }
        val queue = scriptedOutcomes[request.jobId]
        val outcome =
            if (queue.isNullOrEmpty()) {
                PublishOutcome.Published(
                    remotePostId = "fake-${request.jobId}",
                    remoteUrl = "https://example.invalid/${platform.id}/${request.jobId}",
                    publishedEpochSecond = nowEpochSecond,
                )
            } else {
                queue.removeFirst()
            }
        if (outcome is PublishOutcome.Published || outcome is PublishOutcome.ScheduledRemote) {
            seenIdempotencyKeys[request.idempotencyKey] = outcome
        }
        return outcome
    }

    override fun fetchSnapshot(remotePostId: String): RemotePostSnapshot? = snapshots[remotePostId]

    override fun delete(remotePostId: String): Boolean {
        deleteCalls += remotePostId
        return snapshots.remove(remotePostId) != null
    }

    override fun editCaption(
        remotePostId: String,
        newCaption: String,
    ): Boolean {
        editCaptionCalls += remotePostId to newCaption
        val existing = snapshots[remotePostId] ?: return false
        snapshots[remotePostId] = existing.copy(captionText = newCaption)
        return true
    }
}

/**
 * Drives one job through an attempt: builds the payload, calls the adapter,
 * and folds the outcome back into the job state machine with retry policy
 * applied. Pure orchestration; all effects live behind [PlatformPublisher].
 */
object PublishExecutor {
    fun attempt(
        job: PublishJob,
        publisher: PlatformPublisher,
        mediaAssetId: String,
        nowEpochSecond: Long,
        retryPolicy: RetryPolicy = RetryPolicy(),
        actorId: String = "system:publisher",
    ): PublishJob {
        require(publisher.platform == job.target.platform) {
            "publisher for ${publisher.platform} cannot run job for ${job.target.platform}"
        }
        val uploading =
            job
                .transition(JobState.UPLOADING, nowEpochSecond, actorId, "attempt ${job.attempts + 1}")
                .copy(attempts = job.attempts + 1)
        val request = PayloadBuilder.build(job, mediaAssetId, nowEpochSecond)
        return when (val outcome = publisher.publish(request, nowEpochSecond)) {
            is PublishOutcome.Published ->
                uploading
                    .copy(
                        remotePostId = outcome.remotePostId,
                        remoteUrl = outcome.remoteUrl,
                        nextAttemptEpochSecond = null,
                        lastErrorCode = null,
                    ).transition(JobState.PUBLISHED, nowEpochSecond, actorId, outcome.remotePostId)
            is PublishOutcome.ScheduledRemote ->
                uploading
                    .copy(
                        remotePostId = outcome.remotePostId,
                        nextAttemptEpochSecond = null,
                        lastErrorCode = null,
                    ).transition(JobState.PROCESSING, nowEpochSecond, actorId, "scheduled remotely")
            is PublishOutcome.Failed -> {
                val retryable = retryPolicy.shouldRetry(uploading.attempts, outcome.error.retryable)
                if (retryable) {
                    uploading
                        .copy(
                            lastErrorCode = outcome.error.code,
                            nextAttemptEpochSecond =
                                retryPolicy.nextAttemptEpoch(
                                    job.id,
                                    uploading.attempts,
                                    nowEpochSecond,
                                ),
                        ).transition(
                            JobState.FAILED_RETRYABLE,
                            nowEpochSecond,
                            actorId,
                            "${outcome.error.code}: ${outcome.rawMessage}",
                        )
                } else {
                    uploading
                        .copy(
                            lastErrorCode = outcome.error.code,
                            nextAttemptEpochSecond = null,
                        ).transition(
                            JobState.FAILED_FINAL,
                            nowEpochSecond,
                            actorId,
                            "${outcome.error.code}: ${outcome.rawMessage}",
                        )
                }
            }
        }
    }

    /**
     * Verifies a published job against the platform snapshot. A clean report
     * verifies the job; fixable findings keep it in VERIFYING with the report
     * attached to the transition reason; unfixable findings also verify (the
     * post exists) but are recorded loudly.
     */
    fun verify(
        job: PublishJob,
        publisher: PlatformPublisher,
        nowEpochSecond: Long,
        actorId: String = "system:verifier",
    ): Pair<PublishJob, VerificationReport> {
        require(job.state == JobState.PUBLISHED) { "only published jobs verify, job ${job.id} is ${job.state}" }
        val remoteId =
            job.remotePostId
                ?: throw IllegalStateException("published job ${job.id} has no remote id")
        val verifying = job.transition(JobState.VERIFYING, nowEpochSecond, actorId)
        val snapshot = publisher.fetchSnapshot(remoteId)
        if (snapshot == null) {
            val report =
                VerificationReport(
                    job.id,
                    listOf(VerificationFinding("verify.snapshot.missing", "post not readable yet", fixable = true)),
                )
            return verifying
                .transition(
                    JobState.FAILED_RETRYABLE,
                    nowEpochSecond,
                    actorId,
                    "snapshot missing",
                ).copy(nextAttemptEpochSecond = nowEpochSecond + 300) to report
        }
        val report = PostPublishVerifier.verify(job, snapshot)
        val next =
            if (report.fixableFindings.isEmpty()) {
                verifying.transition(
                    JobState.VERIFIED,
                    nowEpochSecond,
                    actorId,
                    if (report.isClean) "clean" else report.findings.joinToString { it.code },
                )
            } else {
                // Stay in VERIFYING: a caption edit (own approval) is pending.
                verifying.copy(
                    history =
                        verifying.history +
                            StateTransition(
                                JobState.VERIFYING,
                                JobState.VERIFYING,
                                nowEpochSecond,
                                actorId,
                                "fixable: " + report.fixableFindings.joinToString { it.code },
                            ),
                )
            }
        return next to report
    }
}
