package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.captions.AdaptedCaption
import com.rotalex.videostudio.core.engine.publish.core.SeededRandom
import com.rotalex.videostudio.core.engine.publish.core.idempotencyKey
import com.rotalex.videostudio.core.engine.publish.core.textDigest
import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Distribution pipeline: one video fanning out to many platform accounts as
 * independent jobs with an explicit state machine, human approval gates,
 * deterministic retry backoff, rate limiting and post-publish verification.
 *
 * Approval is a first-class state, not a flag: nothing reaches a platform
 * without passing the gate the account configured, and every transition is
 * recorded so "who approved this, when, with what caption" is always
 * answerable from the audit trail.
 */

enum class JobState {
    DRAFT,
    PENDING_APPROVAL,
    APPROVED,
    SCHEDULED,
    UPLOADING,
    PROCESSING,
    PUBLISHED,
    VERIFYING,
    VERIFIED,
    FAILED_RETRYABLE,
    FAILED_FINAL,
    CANCELLED,
    REJECTED,
}

enum class ApprovalMode {
    /** Every post needs an explicit human approval (default, safest). */
    PER_POST,

    /** Approving a batch approves its posts; still recorded per post. */
    PER_BATCH,

    /** Auto-approve when all gates pass; humans review after the fact. */
    AUTO_IF_GATES_PASS,
}

data class ApprovalRecord(
    val approverId: String,
    val decidedAtEpochSecond: Long,
    val approved: Boolean,
    val note: String = "",
    val batchId: String? = null,
)

data class StateTransition(
    val from: JobState,
    val to: JobState,
    val atEpochSecond: Long,
    val actorId: String,
    val reason: String = "",
)

data class PublishTarget(
    val accountId: String,
    val platform: Platform,
    val platformAccountHandle: String,
)

data class PublishJob(
    val id: String,
    val videoId: String,
    val target: PublishTarget,
    val caption: AdaptedCaption,
    val scheduledEpochSecond: Long,
    val state: JobState = JobState.DRAFT,
    val approvalMode: ApprovalMode = ApprovalMode.PER_POST,
    val approval: ApprovalRecord? = null,
    val attempts: Int = 0,
    val nextAttemptEpochSecond: Long? = null,
    val remotePostId: String? = null,
    val remoteUrl: String? = null,
    val coverAssetId: String? = null,
    val history: List<StateTransition> = emptyList(),
    val lastErrorCode: String? = null,
) {
    val idempotencyKey: String
        get() =
            idempotencyKey(
                accountId = target.accountId,
                platformId = target.platform.id,
                videoId = videoId,
                scheduledEpochSecond = scheduledEpochSecond,
                captionDigest = textDigest(caption.text),
            )

    val isTerminal: Boolean
        get() =
            state in
                setOf(
                    JobState.VERIFIED,
                    JobState.FAILED_FINAL,
                    JobState.CANCELLED,
                    JobState.REJECTED,
                )

    val isAwaitingHuman: Boolean get() = state == JobState.PENDING_APPROVAL

    /** Legal transitions; anything else is a programming error, caught early. */
    fun canTransitionTo(next: JobState): Boolean = next in LEGAL_TRANSITIONS.getValue(state)

    fun transition(
        next: JobState,
        atEpochSecond: Long,
        actorId: String,
        reason: String = "",
    ): PublishJob {
        require(canTransitionTo(next)) { "illegal transition $state -> $next for job $id" }
        return copy(
            state = next,
            history = history + StateTransition(state, next, atEpochSecond, actorId, reason),
        )
    }

    companion object {
        val LEGAL_TRANSITIONS: Map<JobState, Set<JobState>> =
            mapOf(
                JobState.DRAFT to
                    setOf(
                        JobState.PENDING_APPROVAL,
                        JobState.APPROVED,
                        JobState.CANCELLED,
                    ),
                JobState.PENDING_APPROVAL to
                    setOf(
                        JobState.APPROVED,
                        JobState.REJECTED,
                        JobState.CANCELLED,
                        JobState.DRAFT,
                    ),
                JobState.APPROVED to
                    setOf(
                        JobState.SCHEDULED,
                        JobState.UPLOADING,
                        JobState.CANCELLED,
                        JobState.DRAFT,
                    ),
                JobState.SCHEDULED to
                    setOf(
                        JobState.UPLOADING,
                        JobState.CANCELLED,
                        JobState.DRAFT,
                    ),
                JobState.UPLOADING to
                    setOf(
                        JobState.PROCESSING,
                        JobState.PUBLISHED,
                        JobState.FAILED_RETRYABLE,
                        JobState.FAILED_FINAL,
                    ),
                JobState.PROCESSING to
                    setOf(
                        JobState.PUBLISHED,
                        JobState.FAILED_RETRYABLE,
                        JobState.FAILED_FINAL,
                    ),
                JobState.PUBLISHED to setOf(JobState.VERIFYING, JobState.VERIFIED),
                JobState.VERIFYING to
                    setOf(
                        JobState.VERIFIED,
                        JobState.FAILED_RETRYABLE,
                        JobState.FAILED_FINAL,
                    ),
                JobState.FAILED_RETRYABLE to
                    setOf(
                        JobState.SCHEDULED,
                        JobState.UPLOADING,
                        JobState.CANCELLED,
                        JobState.FAILED_FINAL,
                    ),
                JobState.FAILED_FINAL to setOf(JobState.DRAFT),
                JobState.VERIFIED to emptySet(),
                JobState.CANCELLED to setOf(JobState.DRAFT),
                JobState.REJECTED to setOf(JobState.DRAFT),
            )
    }
}

/** Gates that must pass before approval can even be requested. */
data class GateResult(
    val gate: String,
    val passed: Boolean,
    val detail: String = "",
)

data class GateReport(
    val results: List<GateResult>,
) {
    val allPassed: Boolean get() = results.all { it.passed }
    val failures: List<GateResult> get() = results.filter { !it.passed }
}

object ApprovalGate {
    /**
     * Moves a draft toward publication according to its approval mode. With
     * [ApprovalMode.AUTO_IF_GATES_PASS] a clean gate report approves
     * immediately (recorded as actor "system:auto"); any failure parks the
     * job in PENDING_APPROVAL with the failures as the reason.
     */
    fun submit(
        job: PublishJob,
        gates: GateReport,
        atEpochSecond: Long,
        actorId: String,
    ): PublishJob {
        require(job.state == JobState.DRAFT) { "only drafts can be submitted, job ${job.id} is ${job.state}" }
        return when (job.approvalMode) {
            ApprovalMode.PER_POST, ApprovalMode.PER_BATCH ->
                job.transition(JobState.PENDING_APPROVAL, atEpochSecond, actorId, "awaiting approval")
            ApprovalMode.AUTO_IF_GATES_PASS ->
                if (gates.allPassed) {
                    job
                        .copy(
                            approval = ApprovalRecord("system:auto", atEpochSecond, approved = true, note = "gates passed"),
                        ).transition(JobState.APPROVED, atEpochSecond, "system:auto", "auto-approved: gates passed")
                } else {
                    job.transition(
                        JobState.PENDING_APPROVAL,
                        atEpochSecond,
                        actorId,
                        "gates failed: " + gates.failures.joinToString { it.gate },
                    )
                }
        }
    }

    fun approve(
        job: PublishJob,
        approverId: String,
        atEpochSecond: Long,
        note: String = "",
        batchId: String? = null,
    ): PublishJob {
        require(job.state == JobState.PENDING_APPROVAL) {
            "only pending jobs can be approved, job ${job.id} is ${job.state}"
        }
        if (job.approvalMode == ApprovalMode.PER_BATCH) {
            require(batchId != null) { "per-batch approval needs a batch id" }
        }
        return job
            .copy(
                approval = ApprovalRecord(approverId, atEpochSecond, approved = true, note = note, batchId = batchId),
            ).transition(JobState.APPROVED, atEpochSecond, approverId, note.ifBlank { "approved" })
    }

    fun reject(
        job: PublishJob,
        approverId: String,
        atEpochSecond: Long,
        reason: String,
    ): PublishJob {
        require(job.state == JobState.PENDING_APPROVAL) {
            "only pending jobs can be rejected, job ${job.id} is ${job.state}"
        }
        require(reason.isNotBlank()) { "a rejection needs a reason the creator can act on" }
        return job
            .copy(
                approval = ApprovalRecord(approverId, atEpochSecond, approved = false, note = reason),
            ).transition(JobState.REJECTED, atEpochSecond, approverId, reason)
    }

    /** Approves a whole batch atomically: all pending or none change. */
    fun approveBatch(
        jobs: List<PublishJob>,
        approverId: String,
        atEpochSecond: Long,
        batchId: String,
    ): List<PublishJob> {
        val pending = jobs.filter { it.state == JobState.PENDING_APPROVAL }
        require(pending.size == jobs.size) {
            "batch contains non-pending jobs: " +
                jobs.filter { it.state != JobState.PENDING_APPROVAL }.map { it.id }
        }
        return jobs.map { approve(it, approverId, atEpochSecond, batchId = batchId) }
    }
}

/**
 * Deterministic exponential backoff with seeded jitter. The same job and
 * attempt always produce the same delay, so retry schedules are replayable
 * and testable; different jobs spread out instead of thundering.
 */
data class RetryPolicy(
    val maxAttempts: Int = 5,
    val baseDelaySeconds: Long = 60,
    val multiplier: Double = 2.0,
    val maxDelaySeconds: Long = 6 * 3600,
    val jitterRatio: Double = 0.25,
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be positive" }
        require(baseDelaySeconds > 0) { "baseDelaySeconds must be positive" }
        require(multiplier >= 1.0) { "multiplier must be at least 1" }
        require(maxDelaySeconds >= baseDelaySeconds) { "maxDelay below baseDelay" }
        require(jitterRatio in 0.0..1.0) { "jitterRatio out of range" }
    }

    fun delaySeconds(
        jobId: String,
        attempt: Int,
    ): Long {
        require(attempt >= 1) { "attempt numbering starts at 1" }
        val exponential = baseDelaySeconds * Math.pow(multiplier, (attempt - 1).toDouble())
        val capped = minOf(exponential, maxDelaySeconds.toDouble())
        val random = SeededRandom.fromParts(jobId, attempt.toString())
        val jitter = (random.nextDouble() * 2 - 1) * jitterRatio * capped
        return maxOf(1L, (capped + jitter).toLong())
    }

    fun nextAttemptEpoch(
        jobId: String,
        attempt: Int,
        failedAtEpochSecond: Long,
    ): Long = failedAtEpochSecond + delaySeconds(jobId, attempt)

    fun shouldRetry(
        attemptsSoFar: Int,
        retryable: Boolean,
    ): Boolean = retryable && attemptsSoFar < maxAttempts
}

/**
 * Token bucket rate limiter with explicit time. Refill is continuous;
 * [tryAcquire] is the only mutator and time never moves backwards.
 */
class TokenBucket(
    val capacity: Double,
    val refillPerSecond: Double,
    initialTokens: Double = capacity,
    startEpochSecond: Long = 0,
) {
    private var tokens: Double = initialTokens
    private var lastRefillEpochSecond: Long = startEpochSecond

    init {
        require(capacity > 0) { "capacity must be positive" }
        require(refillPerSecond > 0) { "refillPerSecond must be positive" }
        require(initialTokens in 0.0..capacity) { "initialTokens out of range" }
    }

    private fun refill(nowEpochSecond: Long) {
        if (nowEpochSecond <= lastRefillEpochSecond) return
        val elapsed = nowEpochSecond - lastRefillEpochSecond
        tokens = minOf(capacity, tokens + elapsed * refillPerSecond)
        lastRefillEpochSecond = nowEpochSecond
    }

    fun availableTokens(nowEpochSecond: Long): Double {
        refill(nowEpochSecond)
        return tokens
    }

    fun tryAcquire(
        nowEpochSecond: Long,
        cost: Double = 1.0,
    ): Boolean {
        require(cost > 0) { "cost must be positive" }
        refill(nowEpochSecond)
        if (tokens < cost) return false
        tokens -= cost
        return true
    }

    /** Seconds until [cost] tokens are available; 0 when already available. */
    fun secondsUntilAvailable(
        nowEpochSecond: Long,
        cost: Double = 1.0,
    ): Long {
        refill(nowEpochSecond)
        if (tokens >= cost) return 0
        return kotlin.math.ceil((cost - tokens) / refillPerSecond).toLong()
    }
}

/** Per-platform daily quota (API or editorial), reset at civil midnight. */
data class DailyQuota(
    val platform: Platform,
    val maxPerDay: Int,
    val usedToday: Int = 0,
    val dayKey: String = "",
) {
    init {
        require(maxPerDay >= 0) { "maxPerDay must not be negative" }
        require(usedToday >= 0) { "usedToday must not be negative" }
    }

    val remaining: Int get() = maxOf(0, maxPerDay - usedToday)
    val exhausted: Boolean get() = remaining == 0

    fun consume(dayKey: String): DailyQuota? {
        val rolled = if (dayKey != this.dayKey) copy(usedToday = 0, dayKey = dayKey) else this
        if (rolled.exhausted) return null
        return rolled.copy(usedToday = rolled.usedToday + 1)
    }
}

enum class FanoutPolicy {
    /** Every target must succeed; failure anywhere fails the release. */
    ALL_OR_NOTHING,

    /** Targets succeed independently; partial success is reported, not hidden. */
    BEST_EFFORT,

    /** Publish to the primary first; mirrors only after it verifies. */
    PRIMARY_FIRST,
}

data class ReleasePlan(
    val releaseId: String,
    val videoId: String,
    val jobs: List<PublishJob>,
    val policy: FanoutPolicy,
    val primaryPlatform: Platform? = null,
) {
    init {
        require(jobs.isNotEmpty()) { "a release needs at least one job" }
        require(jobs.all { it.videoId == videoId }) { "all jobs must be for the release video" }
        if (policy == FanoutPolicy.PRIMARY_FIRST) {
            require(primaryPlatform != null) { "primary-first needs a primary platform" }
            require(jobs.any { it.target.platform == primaryPlatform }) {
                "primary platform has no job in this release"
            }
        }
    }

    /** Jobs that may start now given the policy and current states. */
    fun startableJobs(nowEpochSecond: Long): List<PublishJob> {
        val due =
            jobs.filter {
                (
                    it.state == JobState.APPROVED ||
                        it.state == JobState.SCHEDULED ||
                        it.state == JobState.FAILED_RETRYABLE
                ) &&
                    it.scheduledEpochSecond <= nowEpochSecond &&
                    (it.nextAttemptEpochSecond == null || it.nextAttemptEpochSecond <= nowEpochSecond)
            }
        return when (policy) {
            FanoutPolicy.ALL_OR_NOTHING, FanoutPolicy.BEST_EFFORT -> due
            FanoutPolicy.PRIMARY_FIRST -> {
                val primary = jobs.first { it.target.platform == primaryPlatform }
                if (primary.state == JobState.VERIFIED) {
                    due
                } else {
                    due.filter { it.target.platform == primaryPlatform }
                }
            }
        }
    }

    val isComplete: Boolean get() = jobs.all { it.isTerminal }

    val succeeded: List<PublishJob>
        get() = jobs.filter { it.state == JobState.VERIFIED || it.state == JobState.PUBLISHED }

    val failed: List<PublishJob>
        get() = jobs.filter { it.state == JobState.FAILED_FINAL || it.state == JobState.REJECTED }

    /** Human summary that never hides partial failure. */
    fun summary(): String {
        val total = jobs.size
        return when {
            succeeded.size == total -> "published on all $total platform(s)"
            failed.size == total -> "failed on all $total platform(s)"
            isComplete ->
                "partial: ${succeeded.size}/$total published, " +
                    "${failed.size} failed (${failed.joinToString { it.target.platform.id }})"
            else ->
                "in progress: ${succeeded.size}/$total published, " +
                    "${jobs.count { !it.isTerminal }} pending"
        }
    }
}

object FanoutPlanner {
    /**
     * Builds one job per target from adapted captions. Duplicate targets
     * (same account + platform) collapse to the first, because two jobs for
     * one surface is how double-posts happen.
     */
    fun plan(
        releaseId: String,
        videoId: String,
        targets: List<PublishTarget>,
        captions: Map<Platform, AdaptedCaption>,
        scheduledEpochSecond: Long,
        approvalMode: ApprovalMode = ApprovalMode.PER_POST,
        policy: FanoutPolicy = FanoutPolicy.BEST_EFFORT,
        primaryPlatform: Platform? = null,
        coverAssetId: String? = null,
        staggerSeconds: Long = 0,
    ): ReleasePlan {
        require(targets.isNotEmpty()) { "at least one target is required" }
        val seen = mutableSetOf<Pair<String, Platform>>()
        val jobs = mutableListOf<PublishJob>()
        for (target in targets) {
            if (!seen.add(target.accountId to target.platform)) continue
            val caption =
                captions[target.platform]
                    ?: throw IllegalArgumentException("no adapted caption for ${target.platform}")
            jobs +=
                PublishJob(
                    id = "$releaseId-${target.platform.id}",
                    videoId = videoId,
                    target = target,
                    caption = caption,
                    scheduledEpochSecond = scheduledEpochSecond + jobs.size * staggerSeconds,
                    approvalMode = approvalMode,
                    coverAssetId = coverAssetId,
                )
        }
        return ReleasePlan(releaseId, videoId, jobs, policy, primaryPlatform)
    }

    /** Deduplicates a job list by idempotency key, keeping the earliest. */
    fun deduplicate(jobs: List<PublishJob>): List<PublishJob> {
        val seen = mutableSetOf<String>()
        return jobs
            .sortedBy { it.scheduledEpochSecond }
            .filter { seen.add(it.idempotencyKey) }
    }
}

/** What the platform actually shows after publishing, read back for checks. */
data class RemotePostSnapshot(
    val remotePostId: String,
    val captionText: String?,
    val coverPresent: Boolean,
    val visibility: String,
    val publishedEpochSecond: Long?,
)

data class VerificationFinding(
    val code: String,
    val message: String,
    val fixable: Boolean,
)

data class VerificationReport(
    val jobId: String,
    val findings: List<VerificationFinding>,
) {
    val isClean: Boolean get() = findings.isEmpty()
    val fixableFindings: List<VerificationFinding> get() = findings.filter { it.fixable }
}

/**
 * Post-publish verification. Scheduled posts on some surfaces arrive without
 * their caption; the cover chosen at scheduling time cannot be changed later.
 * Both facts are checked here so the fix (caption edit, with its own approval)
 * is triggered immediately instead of discovered days later.
 */
object PostPublishVerifier {
    fun verify(
        job: PublishJob,
        snapshot: RemotePostSnapshot,
    ): VerificationReport {
        val findings = mutableListOf<VerificationFinding>()
        val remoteCaption = snapshot.captionText
        when {
            remoteCaption == null || remoteCaption.isBlank() ->
                findings +=
                    VerificationFinding(
                        code = "verify.caption.missing",
                        message = "published post has no caption",
                        fixable = true,
                    )
            normalise(remoteCaption) != normalise(job.caption.text) ->
                findings +=
                    VerificationFinding(
                        code = "verify.caption.mismatch",
                        message = "published caption differs from the approved caption",
                        fixable = true,
                    )
        }
        if (job.coverAssetId != null && !snapshot.coverPresent) {
            findings +=
                VerificationFinding(
                    code = "verify.cover.missing",
                    message = "custom cover is not present on the published post",
                    fixable = false,
                )
        }
        if (snapshot.visibility.equals("private", ignoreCase = true)) {
            findings +=
                VerificationFinding(
                    code = "verify.visibility.private",
                    message = "post is private; expected public",
                    fixable = true,
                )
        }
        val publishedAt = snapshot.publishedEpochSecond
        if (publishedAt != null && kotlin.math.abs(publishedAt - job.scheduledEpochSecond) > 3600) {
            findings +=
                VerificationFinding(
                    code = "verify.timing.drift",
                    message = "published ${publishedAt - job.scheduledEpochSecond}s from the scheduled instant",
                    fixable = false,
                )
        }
        return VerificationReport(job.id, findings)
    }

    /** Whitespace-insensitive comparison: platforms reflow captions. */
    fun normalise(text: String): String = text.trim().replace(Regex("\\s+"), " ")
}

/** Append-only audit trail for every publish decision. */
data class AuditEntry(
    val sequence: Long,
    val atEpochSecond: Long,
    val actorId: String,
    val action: String,
    val jobId: String?,
    val detail: String,
)

class AuditLog {
    private val entries = mutableListOf<AuditEntry>()
    private var nextSequence = 1L

    fun record(
        atEpochSecond: Long,
        actorId: String,
        action: String,
        jobId: String? = null,
        detail: String = "",
    ): AuditEntry {
        val entry = AuditEntry(nextSequence++, atEpochSecond, actorId, action, jobId, detail)
        entries += entry
        return entry
    }

    fun recordTransition(
        job: PublishJob,
        transition: StateTransition,
    ): AuditEntry =
        record(
            atEpochSecond = transition.atEpochSecond,
            actorId = transition.actorId,
            action = "job.${transition.from.name.lowercase()}->${transition.to.name.lowercase()}",
            jobId = job.id,
            detail = transition.reason,
        )

    fun all(): List<AuditEntry> = entries.toList()

    fun forJob(jobId: String): List<AuditEntry> = entries.filter { it.jobId == jobId }

    fun byActor(actorId: String): List<AuditEntry> = entries.filter { it.actorId == actorId }

    fun inWindow(
        startEpochSecond: Long,
        endEpochSecond: Long,
    ): List<AuditEntry> = entries.filter { it.atEpochSecond in startEpochSecond until endEpochSecond }

    /** One line per entry, stable format for diffing and grepping. */
    fun render(): String =
        entries.joinToString("\n") { entry ->
            "#${entry.sequence} ${entry.atEpochSecond} ${entry.actorId} ${entry.action}" +
                (entry.jobId?.let { " job=$it" } ?: "") +
                if (entry.detail.isNotBlank()) " ${entry.detail}" else ""
        }
}
