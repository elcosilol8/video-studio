package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.LegacyKeyRejected
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Outcome

/**
 * Legacy fallback removal (residue fix).
 *
 * The strict engine originally fell back to v1 keys when a v2 lookup missed,
 * which reintroduced exactly the cross-account / cross-density collisions
 * v2 exists to prevent. The fallback is gone: this module is the gate that
 * proves it stays gone.
 *
 *  - [LegacyGate] rejects every legacy-shaped key with a typed error and
 *    counts attempts per shape, so a producer still emitting v1 keys is
 *    visible in metrics instead of silently served.
 *  - [LegacyScanner] audits a key inventory (e.g. a directory listing or a
 *    manifest export) and classifies every entry.
 *  - [CutoverChecklist] is the state machine an operator walks to declare
 *    the cutover complete; it cannot complete while legacy attempts are
 *    still being observed.
 */

enum class LegacyShape(
    val code: String,
) {
    V1_TRANSPORT("v1_transport"),
    BARE_DIGEST("bare_digest"),
    SLASH_PATH("slash_path"),
    UNKNOWN("unknown"),
}

fun classifyLegacy(raw: String): LegacyShape {
    val text = raw.trim()
    return when {
        text.startsWith("cas1:") || text.startsWith("cas0:") || text.startsWith("v1:") ->
            LegacyShape.V1_TRANSPORT
        text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } ->
            LegacyShape.BARE_DIGEST
        text.contains('/') && !text.contains('=') -> LegacyShape.SLASH_PATH
        else -> LegacyShape.UNKNOWN
    }
}

data class LegacyAttempt(
    val at: LogicalTime,
    val shape: LegacyShape,
    val keyPreview: String,
    val producer: String,
)

class LegacyGate(
    private val maxRecordedAttempts: Int = 1024,
) {
    init {
        require(maxRecordedAttempts > 0)
    }

    private val attempts = ArrayDeque<LegacyAttempt>()
    private val countsByShape = mutableMapOf<LegacyShape, Long>()
    private val countsByProducer = mutableMapOf<String, Long>()
    private var acceptedV2: Long = 0

    /**
     * The only entry point producers may use. V2 keys pass; legacy keys are
     * rejected and recorded. There is no flag to re-enable the fallback.
     */
    fun admit(
        rawKey: String,
        producer: String,
        now: LogicalTime,
    ): Outcome<CasKeyV2> {
        val parsed = CasKeyV2.parse(rawKey)
        if (parsed.isOk) {
            acceptedV2++
            return parsed
        }
        if (LegacyKeyDetector.looksLegacy(rawKey)) {
            record(rawKey, producer, now)
            return Outcome.err(LegacyKeyRejected(rawKey, LegacyKeyDetector.describe(rawKey)))
        }
        return parsed
    }

    private fun record(
        rawKey: String,
        producer: String,
        now: LogicalTime,
    ) {
        val shape = classifyLegacy(rawKey)
        countsByShape[shape] = (countsByShape[shape] ?: 0) + 1
        countsByProducer[producer] = (countsByProducer[producer] ?: 0) + 1
        attempts.addLast(LegacyAttempt(now, shape, rawKey.take(80), producer))
        while (attempts.size > maxRecordedAttempts) attempts.removeFirst()
    }

    fun totalLegacyAttempts(): Long = countsByShape.values.sum()

    fun acceptedV2Count(): Long = acceptedV2

    fun attemptsByShape(): Map<LegacyShape, Long> = countsByShape.toMap()

    fun attemptsByProducer(): Map<String, Long> = countsByProducer.toSortedMap()

    fun recentAttempts(): List<LegacyAttempt> = attempts.toList()

    fun lastAttemptAt(): LogicalTime? = attempts.lastOrNull()?.at

    /** Clean for at least [windowMillis] with zero legacy attempts inside it. */
    fun isCleanWindow(
        now: LogicalTime,
        windowMillis: Long,
    ): Boolean {
        val last = lastAttemptAt() ?: return true
        return now - last >= windowMillis
    }

    fun render(): String =
        buildString {
            appendLine("legacy gate: acceptedV2=$acceptedV2 rejected=${totalLegacyAttempts()}")
            for ((shape, count) in countsByShape.entries.sortedBy { it.key.code }) {
                appendLine("  shape=${shape.code} count=$count")
            }
            for ((producer, count) in attemptsByProducer()) {
                appendLine("  producer=$producer count=$count")
            }
        }
}

data class ScanFinding(
    val rawKey: String,
    val classification: Classification,
    val detail: String,
) {
    enum class Classification { V2_OK, LEGACY, MALFORMED }
}

data class ScanReport(
    val findings: List<ScanFinding>,
) {
    val v2Ok: Int get() = findings.count { it.classification == ScanFinding.Classification.V2_OK }
    val legacy: Int get() = findings.count { it.classification == ScanFinding.Classification.LEGACY }
    val malformed: Int get() = findings.count { it.classification == ScanFinding.Classification.MALFORMED }
    val isClean: Boolean get() = legacy == 0 && malformed == 0

    fun legacyByShape(): Map<LegacyShape, Int> =
        findings
            .filter { it.classification == ScanFinding.Classification.LEGACY }
            .groupingBy { classifyLegacy(it.rawKey) }
            .eachCount()

    fun render(maxFindings: Int = 50): String =
        buildString {
            appendLine("scan: total=${findings.size} v2=$v2Ok legacy=$legacy malformed=$malformed")
            findings
                .filter { it.classification != ScanFinding.Classification.V2_OK }
                .take(maxFindings)
                .forEach { appendLine("  ${it.classification} ${it.rawKey.take(80)} (${it.detail})") }
        }
}

object LegacyScanner {
    fun scan(rawKeys: List<String>): ScanReport {
        val findings =
            rawKeys.map { raw ->
                when {
                    LegacyKeyDetector.looksLegacy(raw) ->
                        ScanFinding(
                            raw,
                            ScanFinding.Classification.LEGACY,
                            LegacyKeyDetector.describe(raw),
                        )
                    CasKeyV2.parse(raw).isOk -> ScanFinding(raw, ScanFinding.Classification.V2_OK, "ok")
                    else ->
                        ScanFinding(
                            raw,
                            ScanFinding.Classification.MALFORMED,
                            CasKeyV2.parse(raw).errorOrNull()?.message ?: "unparseable",
                        )
                }
            }
        return ScanReport(findings)
    }

    /** Scan storage paths (as listed from disk) for pre-v2 layout leftovers. */
    fun scanStoragePaths(paths: List<String>): ScanReport {
        val findings =
            paths.map { path ->
                when {
                    path.startsWith("cas2/") -> ScanFinding(path, ScanFinding.Classification.V2_OK, "v2 layout")
                    path.startsWith("cas1/") || path.startsWith("cache/") || path.startsWith("chunks/") ->
                        ScanFinding(path, ScanFinding.Classification.LEGACY, "pre-v2 layout")
                    else -> ScanFinding(path, ScanFinding.Classification.MALFORMED, "unknown layout")
                }
            }
        return ScanReport(findings)
    }
}

enum class CutoverStep(
    val code: String,
    val description: String,
) {
    INVENTORY_SCANNED("inventory_scanned", "full key inventory scanned, legacy entries counted"),
    PRODUCERS_MIGRATED("producers_migrated", "every producer emits v2 keys (gate shows zero legacy)"),
    FALLBACK_REMOVED("fallback_removed", "legacy fallback code path deleted, not flag-disabled"),
    CLEAN_WINDOW("clean_window", "zero legacy attempts for the full clean window"),
    LEGACY_DATA_PURGED("legacy_data_purged", "pre-v2 storage layout purged or quarantined"),
    DECLARED("declared", "cutover declared complete"),
}

class CutoverChecklist(
    private val cleanWindowMillis: Long,
) {
    init {
        require(cleanWindowMillis >= 0)
    }

    private val done = mutableMapOf<CutoverStep, LogicalTime>()
    private val notes = mutableMapOf<CutoverStep, String>()

    fun complete(
        step: CutoverStep,
        at: LogicalTime,
        note: String = "",
    ): Outcome<Unit> {
        // Steps complete in order; skipping ahead is how fallbacks survive.
        val expected = CutoverStep.entries.firstOrNull { it !in done }
        if (expected != step) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.StateConflict(
                    "cutover",
                    "next=${expected?.code}",
                    "attempted=${step.code}",
                ),
            )
        }
        done[step] = at
        if (note.isNotBlank()) notes[step] = note
        return Outcome.ok(Unit)
    }

    /**
     * The clean-window step additionally requires the gate to prove silence;
     * an operator assertion alone is not enough.
     */
    fun completeCleanWindow(
        gate: LegacyGate,
        now: LogicalTime,
    ): Outcome<Unit> {
        if (!gate.isCleanWindow(now, cleanWindowMillis)) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.GateRejected(
                    "cutover",
                    "legacy attempts inside clean window",
                    mapOf("attempts" to gate.totalLegacyAttempts().toString()),
                ),
            )
        }
        return complete(CutoverStep.CLEAN_WINDOW, now, "gate silent for ${cleanWindowMillis}ms")
    }

    fun isComplete(): Boolean = done.size == CutoverStep.entries.size

    fun remaining(): List<CutoverStep> = CutoverStep.entries.filter { it !in done }

    fun completedAt(step: CutoverStep): LogicalTime? = done[step]

    fun render(): String =
        buildString {
            appendLine("legacy cutover checklist")
            for (step in CutoverStep.entries) {
                val at = done[step]
                val mark = if (at != null) "[x]" else "[ ]"
                appendLine(
                    "$mark ${step.code} — ${step.description}" +
                        (at?.let { " (at=${it.millis})" } ?: "") +
                        (notes[step]?.let { " note=$it" } ?: ""),
                )
            }
        }
}
