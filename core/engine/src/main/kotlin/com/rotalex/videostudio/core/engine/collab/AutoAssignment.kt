package com.rotalex.videostudio.core.engine.collab

/**
 * Auto-assignment rules for new threads/change requests: expertise by tag,
 * round-robin fairness, load caps and availability. Rules evaluate in
 * order; the first rule that yields an eligible assignee wins, with a
 * recorded reason for auditability.
 */

data class AssignerProfile(
    val userId: UserId,
    val expertiseTags: Set<String> = emptySet(),
    val maxOpenAssigned: Int = 10,
    val available: Boolean = true,
)

sealed interface AssignmentRule {
    val name: String

    /** Tag expertise: assignee whose expertise intersects thread tags. */
    data class ByExpertise(
        override val name: String = "expertise",
    ) : AssignmentRule

    /** Least loaded eligible assignee. */
    data class LeastLoaded(
        override val name: String = "least-loaded",
    ) : AssignmentRule

    /** Round robin over a fixed roster, state kept by the engine. */
    data class RoundRobin(
        val roster: List<UserId>,
        override val name: String = "round-robin",
    ) : AssignmentRule

    /** Fixed assignee for a kind, e.g. blockers always to the lead editor. */
    data class FixedForKind(
        val kind: CommentKind,
        val assignee: UserId,
    ) : AssignmentRule {
        override val name: String = "fixed-$kind"
    }

    /** Author of the anchored clip/element, when known. */
    data class AnchorOwner(
        val ownersByAnchorId: Map<String, UserId>,
    ) : AssignmentRule {
        override val name: String = "anchor-owner"
    }
}

data class AssignmentDecision(
    val assignee: UserId?,
    val ruleName: String?,
    val reason: String,
)

class AutoAssigner(
    private val rules: List<AssignmentRule>,
) {
    private val roundRobinCounters = mutableMapOf<String, Int>()

    fun assign(
        thread: CommentThread,
        profiles: List<AssignerProfile>,
        openCounts: Map<UserId, Int>,
    ): AssignmentDecision {
        val profileById = profiles.associateBy { it.userId }

        fun eligible(userId: UserId): Boolean {
            val profile = profileById[userId] ?: return false
            return profile.available &&
                (openCounts[userId] ?: 0) < profile.maxOpenAssigned &&
                userId != thread.createdBy
        }
        for (rule in rules) {
            val candidate: Pair<UserId, String>? =
                when (rule) {
                    is AssignmentRule.ByExpertise ->
                        profiles
                            .filter { eligible(it.userId) }
                            .map { it to it.expertiseTags.intersect(thread.tags).size }
                            .filter { it.second > 0 }
                            .sortedWith(
                                compareByDescending<Pair<AssignerProfile, Int>> { it.second }
                                    .thenBy { openCounts[it.first.userId] ?: 0 }
                                    .thenBy { it.first.userId.value },
                            ).firstOrNull()
                            ?.let { it.first.userId to "expertise ${it.second} tag(s)" }
                    is AssignmentRule.LeastLoaded ->
                        profiles
                            .filter { eligible(it.userId) }
                            .sortedWith(
                                compareBy<AssignerProfile> { openCounts[it.userId] ?: 0 }
                                    .thenBy { it.userId.value },
                            ).firstOrNull()
                            ?.let { it.userId to "least loaded (${openCounts[it.userId] ?: 0} open)" }
                    is AssignmentRule.RoundRobin -> {
                        if (rule.roster.isEmpty()) {
                            null
                        } else {
                            val start = roundRobinCounters[rule.name] ?: 0
                            var found: Pair<UserId, String>? = null
                            for (offset in rule.roster.indices) {
                                val user = rule.roster[(start + offset) % rule.roster.size]
                                if (eligible(user)) {
                                    roundRobinCounters[rule.name] = start + offset + 1
                                    found = user to "round-robin turn"
                                    break
                                }
                            }
                            found
                        }
                    }
                    is AssignmentRule.FixedForKind ->
                        if (thread.kind == rule.kind && eligible(rule.assignee)) {
                            rule.assignee to "fixed assignee for ${rule.kind}"
                        } else {
                            null
                        }
                    is AssignmentRule.AnchorOwner -> {
                        val anchorId =
                            when (val anchor = thread.anchor) {
                                is Anchor.ClipAnchor -> anchor.clipId
                                is Anchor.ElementAnchor -> anchor.elementId
                                is Anchor.TrackAnchor -> anchor.trackId
                                is Anchor.SceneAnchor -> anchor.sceneId
                                else -> null
                            }
                        val owner = anchorId?.let { rule.ownersByAnchorId[it] }
                        if (owner != null && eligible(owner)) {
                            owner to "owns anchored $anchorId"
                        } else {
                            null
                        }
                    }
                }
            if (candidate != null) {
                return AssignmentDecision(candidate.first, rule.name, candidate.second)
            }
        }
        return AssignmentDecision(null, null, "no rule produced an eligible assignee")
    }

    /** Assigns a batch sequentially, updating load as it goes. */
    fun assignBatch(
        threads: List<CommentThread>,
        profiles: List<AssignerProfile>,
        initialOpenCounts: Map<UserId, Int>,
    ): List<Pair<ThreadId, AssignmentDecision>> {
        val counts = initialOpenCounts.toMutableMap()
        return threads.map { thread ->
            val decision = assign(thread, profiles, counts)
            decision.assignee?.let { counts[it] = (counts[it] ?: 0) + 1 }
            thread.id to decision
        }
    }

    companion object {
        fun defaultRules(): List<AssignmentRule> =
            listOf(
                AssignmentRule.ByExpertise(),
                AssignmentRule.LeastLoaded(),
            )

        /** Open counts per assignee from a thread list. */
        fun openCounts(threads: List<CommentThread>): Map<UserId, Int> =
            threads
                .filter { it.status.isActive }
                .mapNotNull { it.assigneeId }
                .groupingBy { it }
                .eachCount()
    }
}
