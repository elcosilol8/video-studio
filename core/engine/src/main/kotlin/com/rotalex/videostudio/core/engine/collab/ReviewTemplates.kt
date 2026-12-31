package com.rotalex.videostudio.core.engine.collab

/**
 * Reusable review templates: checklist presets per video kind, round
 * blueprints and SLA policies. Templates instantiate concrete rounds/gates;
 * they never mutate existing review state.
 */

enum class VideoKind { REEL, SHORT, LONGFORM, AD, TUTORIAL, MUSIC_VIDEO, CORPORATE, TRAILER }

data class ChecklistTemplate(
    val id: String,
    val title: String,
    val items: List<String>,
    val appliesTo: Set<VideoKind>,
) {
    init {
        require(id.isNotBlank() && title.isNotBlank()) { "template id/title required" }
        require(items.isNotEmpty()) { "template needs items" }
        require(items.distinct().size == items.size) { "duplicate checklist items" }
    }

    fun instantiate(prefix: String): List<CrChecklistItem> =
        items.mapIndexed { index, text -> CrChecklistItem("$prefix-${index + 1}", text) }

    fun markdown(): String = items.joinToString("\n") { "- [ ] $it" }
}

object ChecklistTemplates {
    val audio =
        ChecklistTemplate(
            "audio",
            "Audio pass",
            listOf(
                "Loudness within -14 LUFS ±1",
                "No clipping or distortion",
                "Music ducks under voice",
                "No abrupt audio cuts",
                "Silence gaps intentional",
                "Stereo balance checked on phone speaker",
            ),
            VideoKind.entries.toSet(),
        )
    val captions =
        ChecklistTemplate(
            "captions",
            "Captions pass",
            listOf(
                "Captions match spoken words",
                "Caption timing within 2 frames",
                "Safe zones respected",
                "Contrast ratio at least 4.5:1",
                "No caption covers faces or product",
            ),
            setOf(VideoKind.REEL, VideoKind.SHORT, VideoKind.AD, VideoKind.TUTORIAL),
        )
    val brand =
        ChecklistTemplate(
            "brand",
            "Brand pass",
            listOf(
                "Logo correct variant and clear space",
                "Brand colours exact",
                "Typography matches brand kit",
                "Legal line present and legible",
                "No competitor logos visible",
            ),
            setOf(VideoKind.AD, VideoKind.CORPORATE, VideoKind.TRAILER),
        )
    val hook =
        ChecklistTemplate(
            "hook",
            "Hook pass",
            listOf(
                "Frame 0 is complete and readable",
                "Hook lands in first 2 seconds",
                "Open loop present",
                "Payoff delivered before the end",
                "Loop point connects to frame 0",
            ),
            setOf(VideoKind.REEL, VideoKind.SHORT),
        )
    val technical =
        ChecklistTemplate(
            "technical",
            "Technical pass",
            listOf(
                "Resolution and fps as specified",
                "No frozen or duplicated frames",
                "Colour space correct for delivery",
                "File size within platform limit",
                "First and last frames clean",
            ),
            VideoKind.entries.toSet(),
        )

    val all: List<ChecklistTemplate> = listOf(audio, captions, brand, hook, technical)

    fun forKind(kind: VideoKind): List<ChecklistTemplate> = all.filter { kind in it.appliesTo }

    fun byId(id: String): ChecklistTemplate? = all.firstOrNull { it.id == id }

    /** Combined checklist for a video kind, ids namespaced per template. */
    fun combinedChecklist(kind: VideoKind): List<CrChecklistItem> = forKind(kind).flatMap { it.instantiate(it.id) }
}

data class RoundBlueprint(
    val id: String,
    val title: String,
    val instructions: String,
    val deadlineHours: Long,
    val gateKind: GateKind,
    val checklistTemplateIds: List<String>,
    val requiresClient: Boolean = false,
) {
    init {
        require(deadlineHours > 0) { "deadline must be positive" }
        require(checklistTemplateIds.all { ChecklistTemplates.byId(it) != null }) {
            "unknown checklist template"
        }
    }

    fun deadlineFrom(nowMicros: Long): Long = nowMicros + TimeUnits.hours(deadlineHours)

    fun checklist(): List<CrChecklistItem> = checklistTemplateIds.flatMap { ChecklistTemplates.byId(it)!!.instantiate(it) }
}

object RoundBlueprints {
    val internalCut =
        RoundBlueprint(
            "internal-cut",
            "Internal cut review",
            "Focus on structure and pacing. Note blockers only.",
            deadlineHours = 24,
            gateKind = GateKind.MAJORITY,
            checklistTemplateIds = listOf("technical"),
        )
    val clientReview =
        RoundBlueprint(
            "client-review",
            "Client review",
            "Client approves content and brand. Editor confirms feasibility.",
            deadlineHours = 72,
            gateKind = GateKind.ALL_REQUIRED,
            checklistTemplateIds = listOf("brand", "captions"),
            requiresClient = true,
        )
    val finalQa =
        RoundBlueprint(
            "final-qa",
            "Final QA",
            "Full checklist. Any blocker stops delivery.",
            deadlineHours = 12,
            gateKind = GateKind.ALL_REQUIRED,
            checklistTemplateIds = listOf("audio", "captions", "brand", "technical"),
        )
    val reelReview =
        RoundBlueprint(
            "reel-review",
            "Reel review",
            "Hook, captions and loop. Watch muted and with sound.",
            deadlineHours = 8,
            gateKind = GateKind.ANY_ONE,
            checklistTemplateIds = listOf("hook", "captions", "audio"),
        )
    val all = listOf(internalCut, clientReview, finalQa, reelReview)

    fun byId(id: String): RoundBlueprint? = all.firstOrNull { it.id == id }

    fun suggestedFor(kind: VideoKind): RoundBlueprint =
        when (kind) {
            VideoKind.REEL, VideoKind.SHORT -> reelReview
            VideoKind.AD, VideoKind.CORPORATE -> clientReview
            else -> internalCut
        }
}

/** SLA policy overriding per-severity defaults for a workspace. */
data class SlaPolicy(
    val name: String,
    val slaMicrosBySeverity: Map<Severity, Long>,
    val businessHoursOnly: Boolean = false,
) {
    init {
        require(name.isNotBlank()) { "policy name required" }
        require(slaMicrosBySeverity.values.all { it > 0 }) { "SLAs must be positive" }
    }

    fun slaFor(severity: Severity): Long = slaMicrosBySeverity[severity] ?: severity.slaMicros

    fun dueAt(
        createdAtMicros: Long,
        severity: Severity,
    ): Long = createdAtMicros + slaFor(severity)

    fun isBreached(
        cr: ChangeRequest,
        nowMicros: Long,
    ): Boolean = cr.status.isOpen && nowMicros > dueAt(cr.createdAtMicros, cr.severity)

    fun breaches(
        crs: List<ChangeRequest>,
        nowMicros: Long,
    ): List<ChangeRequest> =
        crs
            .filter { isBreached(it, nowMicros) }
            .sortedByDescending { it.severity.rank }

    companion object {
        val standard = SlaPolicy("standard", emptyMap())
        val strict =
            SlaPolicy(
                "strict",
                mapOf(
                    Severity.BLOCKER to TimeUnits.hours(2),
                    Severity.MAJOR to TimeUnits.hours(12),
                    Severity.MINOR to TimeUnits.days(2),
                    Severity.NIT to TimeUnits.days(5),
                ),
            )
        val relaxed =
            SlaPolicy(
                "relaxed",
                mapOf(
                    Severity.BLOCKER to TimeUnits.days(1),
                    Severity.MAJOR to TimeUnits.days(5),
                    Severity.MINOR to TimeUnits.days(14),
                    Severity.NIT to TimeUnits.days(30),
                ),
            )
    }
}
