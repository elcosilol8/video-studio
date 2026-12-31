package com.rotalex.videostudio.core.engine.factory

/**
 * Periodic access review: who can do what in an account, flagging stale,
 * over-privileged and risky grants. Output feeds the admin UI and audit.
 */
object AccessReview {
    data class MemberAccess(
        val userId: String,
        val role: Role,
        val permissionCount: Int,
        val criticalPermissions: List<Permission>,
        val inactiveDays: Long,
        val flags: List<String>,
    )

    data class ReviewReport(
        val accountId: String,
        val generatedAtEpochSec: Long,
        val members: List<MemberAccess>,
        val accountFlags: List<String>,
    ) {
        fun flaggedMembers(): List<MemberAccess> = members.filter { it.flags.isNotEmpty() }

        fun describe(): String =
            buildString {
                appendLine(
                    "Access review for $accountId at " +
                        FactoryTime.formatEpochSec(generatedAtEpochSec),
                )
                for (flag in accountFlags) appendLine("! $flag")
                for (member in members) {
                    appendLine(
                        "- ${member.userId} ${member.role} " +
                            "(${member.permissionCount} permissions, " +
                            "inactive ${member.inactiveDays}d)",
                    )
                    for (flag in member.flags) appendLine("    ! $flag")
                }
            }
    }

    fun review(
        account: Account,
        memberships: List<Membership>,
        customRolesById: Map<String, CustomRole>,
        apiKeys: List<ApiKey>,
        nowEpochSec: Long,
        inactiveThresholdDays: Long = 90,
    ): ReviewReport {
        val accountFlags = mutableListOf<String>()
        val owners = memberships.filter { it.isActive && it.role == Role.OWNER }
        if (owners.size == 1) {
            accountFlags += "single owner: consider adding a second owner"
        }
        if (owners.size > 3) {
            accountFlags += "${owners.size} owners is unusually many"
        }
        val staleKeys = apiKeys.filter { it.isStale(nowEpochSec) }
        if (staleKeys.isNotEmpty()) {
            accountFlags += "${staleKeys.size} stale API keys unused for 90+ days"
        }
        val expiringKeys = ApiKeyService.expiringSoon(apiKeys, nowEpochSec, 14)
        if (expiringKeys.isNotEmpty()) {
            accountFlags += "${expiringKeys.size} API keys expire within 14 days"
        }
        if (!account.settings.aiAccessEnabled) {
            accountFlags += "AI access disabled at account level"
        }

        val members =
            memberships
                .filter { it.isActive }
                .map { membership ->
                    val customRole = membership.customRoleId?.let { customRolesById[it] }
                    val actor =
                        ActorContext(
                            userId = membership.userId,
                            accountId = account.id,
                            membership = membership,
                            customRole = customRole,
                            isAiAgent = membership.role == Role.AI_AGENT,
                        )
                    val permissions = Authorization.effectivePermissions(actor, nowEpochSec)
                    val critical = permissions.filter { it.risk == RiskLevel.CRITICAL }
                    val flags = mutableListOf<String>()
                    val inactiveDays = membership.inactiveDays(nowEpochSec)
                    if (inactiveDays >= inactiveThresholdDays &&
                        membership.role.power >= Role.EDITOR.power
                    ) {
                        flags += "privileged member inactive for ${inactiveDays}d"
                    }
                    if (membership.role == Role.AI_AGENT &&
                        Permission.VIDEO_PUBLISH in permissions
                    ) {
                        flags += "AI agent can publish directly"
                    }
                    if (membership.role == Role.GUEST && critical.isNotEmpty()) {
                        flags += "guest holds critical permissions"
                    }
                    val expiringGrants =
                        membership.extraGrants.filter {
                            it.isActive(nowEpochSec) &&
                                (it.expiresAtEpochSec ?: Long.MAX_VALUE) - nowEpochSec < 7 * 86_400L
                        }
                    if (expiringGrants.isNotEmpty()) {
                        flags += "${expiringGrants.size} grants expire within 7 days"
                    }
                    MemberAccess(
                        userId = membership.userId,
                        role = membership.role,
                        permissionCount = permissions.size,
                        criticalPermissions = critical.sortedBy { it.name },
                        inactiveDays = inactiveDays,
                        flags = flags,
                    )
                }.sortedByDescending { it.role.power }

        return ReviewReport(account.id, nowEpochSec, members, accountFlags)
    }

    /** Permission matrix as Markdown, one row per permission. */
    fun permissionMatrixMarkdown(): String =
        buildString {
            val roles =
                listOf(
                    Role.GUEST,
                    Role.VIEWER,
                    Role.REVIEWER,
                    Role.CREATOR,
                    Role.EDITOR,
                    Role.BILLING,
                    Role.AI_AGENT,
                    Role.ADMIN,
                    Role.OWNER,
                )
            appendLine("| Permission | Risk | " + roles.joinToString(" | ") { it.name } + " |")
            appendLine("|---|---|" + roles.joinToString("") { ":-:|" })
            for (permission in Permission.entries.sortedBy { it.key() }) {
                val cells =
                    roles.joinToString(" | ") {
                        if (permission.grantedTo(it)) "✓" else "·"
                    }
                appendLine("| ${permission.key()} | ${permission.risk} | $cells |")
            }
        }
}

/** What-if quota simulation: would a planned workload fit the plan? */
object QuotaSimulation {
    data class PlannedWorkload(
        val videosPerMonth: Int,
        val avgRenderMinutesPerVideo: Double,
        val avgStorageMbPerVideo: Double,
        val exportsPerMonth: Int,
        val seats: Int,
        val projects: Int,
    )

    data class SimulationResult(
        val plan: PlanDefinition,
        val fits: Boolean,
        val dimensionFractions: Map<QuotaDimension, Double>,
        val blockers: List<String>,
        val recommendedPlan: PlanDefinition?,
    )

    fun simulate(
        workload: PlannedWorkload,
        planTier: PlanTier,
    ): SimulationResult {
        val plan = PlanCatalog.definition(planTier)
        val renderMinutes = workload.videosPerMonth * workload.avgRenderMinutesPerVideo
        val storageBytes =
            (workload.videosPerMonth * workload.avgStorageMbPerVideo * 1_048_576).toLong()
        val checks =
            listOf(
                Triple(QuotaDimension.SEATS, workload.seats.toLong(), plan.includedSeats.toLong()),
                Triple(QuotaDimension.PROJECTS, workload.projects.toLong(), plan.maxProjects.toLong()),
                Triple(
                    QuotaDimension.VIDEOS_PER_MONTH,
                    workload.videosPerMonth.toLong(),
                    plan.maxVideosPerMonth.toLong(),
                ),
                Triple(
                    QuotaDimension.RENDER_MINUTES_PER_MONTH,
                    renderMinutes.toLong(),
                    plan.maxRenderMinutesPerMonth.toLong(),
                ),
                Triple(QuotaDimension.STORAGE_BYTES, storageBytes, plan.maxStorageBytes),
                Triple(
                    QuotaDimension.EXPORTS_PER_MONTH,
                    workload.exportsPerMonth.toLong(),
                    plan.maxExportsPerMonth.toLong(),
                ),
            )
        val fractions = mutableMapOf<QuotaDimension, Double>()
        val blockers = mutableListOf<String>()
        for ((dimension, needed, limit) in checks) {
            fractions[dimension] = plan.usageFraction(limit, needed)
            if (!plan.allows(limit, needed)) {
                blockers += "${dimension.displayName}: needs " +
                    "${dimension.format(needed)}, plan allows ${dimension.format(limit)}"
            }
        }
        val recommended =
            if (blockers.isEmpty()) {
                plan
            } else {
                PlanCatalog.cheapestFor(
                    seats = workload.seats,
                    projects = workload.projects,
                    videosPerMonth = workload.videosPerMonth,
                    renderMinutesPerMonth = renderMinutes.toInt(),
                    storageBytes = storageBytes,
                )
            }
        return SimulationResult(
            plan = plan,
            fits = blockers.isEmpty(),
            dimensionFractions = fractions,
            blockers = blockers,
            recommendedPlan = recommended,
        )
    }
}
