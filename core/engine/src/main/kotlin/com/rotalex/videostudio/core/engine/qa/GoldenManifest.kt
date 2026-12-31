package com.rotalex.videostudio.core.engine.qa

/**
 * Golden manifest: the on-disk contract for approved reference frames.
 *
 * Format is line-oriented text (diff-friendly in git, no JSON parser needed):
 * ```
 * # video-studio golden manifest v1
 * suite: hazlo-ahora-reels
 * entry id=day01-frame0 file=goldens/day01-frame0.png w=1080 h=1920 \
 *       sha256=<hex> phash=<hex16> approved-by=jessica approved-at=1735689600000 \
 *       tolerance=raster-jitter tags=cover,neon
 * ```
 * Approval is a state machine, not a boolean: a golden is PROPOSED by a
 * render, APPROVED by a human, and becomes STALE when the preset/engine
 * version that produced it moves on. Promotion of a new render over an
 * approved golden always records who/what/when in an audit trail.
 */

public enum class GoldenState { PROPOSED, APPROVED, STALE, RETIRED }

public data class GoldenEntry(
    val id: String,
    val file: String,
    val width: Int,
    val height: Int,
    val sha256: String,
    val perceptualHash: Long = 0L,
    val state: GoldenState = GoldenState.PROPOSED,
    val approvedBy: String = "",
    val approvedAtEpochMs: Long = 0L,
    val engineVersion: String = "",
    val presetId: String = "",
    val toleranceName: String = "exact",
    val tags: Set<String> = emptySet(),
) {
    init {
        require(id.isNotBlank() && !id.contains(' ') && !id.contains('=')) { "bad golden id: '$id'" }
        require(width > 0 && height > 0) { "golden size must be positive" }
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            "sha256 must be 64 lowercase hex chars"
        }
    }

    public fun tolerance(): GoldenTolerance =
        when (toleranceName) {
            "exact" -> GoldenTolerance.EXACT
            "raster-jitter" -> GoldenTolerance.RASTER_JITTER
            "perceptual" -> GoldenTolerance.PERCEPTUAL
            else -> GoldenTolerance.EXACT
        }

    public fun isStaleFor(currentEngineVersion: String): Boolean =
        state == GoldenState.STALE ||
            (
                state == GoldenState.APPROVED &&
                    engineVersion.isNotEmpty() &&
                    engineVersion != currentEngineVersion
            )
}

public data class GoldenAuditEvent(
    val entryId: String,
    val action: String,
    val actor: String,
    val atEpochMs: Long,
    val previousSha256: String = "",
    val newSha256: String = "",
    val note: String = "",
)

public class GoldenManifest(
    public val suiteName: String,
) {
    private val entries = LinkedHashMap<String, GoldenEntry>()
    private val audit = mutableListOf<GoldenAuditEvent>()

    public fun entries(): List<GoldenEntry> = entries.values.sortedBy { it.id }

    public fun entry(id: String): GoldenEntry? = entries[id]

    public fun auditTrail(): List<GoldenAuditEvent> = audit.toList()

    public val size: Int get() = entries.size

    public fun propose(
        entry: GoldenEntry,
        actor: String,
        atEpochMs: Long,
    ) {
        require(entry.state == GoldenState.PROPOSED) { "new entries enter as PROPOSED" }
        val previous = entries.put(entry.id, entry)
        audit +=
            GoldenAuditEvent(
                entry.id,
                if (previous == null) "propose" else "repropose",
                actor,
                atEpochMs,
                previous?.sha256 ?: "",
                entry.sha256,
            )
    }

    public fun approve(
        id: String,
        actor: String,
        atEpochMs: Long,
        note: String = "",
    ): GoldenEntry {
        val current = requireNotNull(entries[id]) { "unknown golden '$id'" }
        require(current.state == GoldenState.PROPOSED || current.state == GoldenState.STALE) {
            "cannot approve golden '$id' from state ${current.state}"
        }
        val approved =
            current.copy(
                state = GoldenState.APPROVED,
                approvedBy = actor,
                approvedAtEpochMs = atEpochMs,
            )
        entries[id] = approved
        audit += GoldenAuditEvent(id, "approve", actor, atEpochMs, current.sha256, current.sha256, note)
        return approved
    }

    /**
     * Promotes a fresh render over an existing golden. Refuses silent
     * promotion when the perceptual distance is large unless [force] is set:
     * a big visual jump approved by accident is exactly what goldens prevent.
     */
    public fun promote(
        id: String,
        newSha256: String,
        newPerceptualHash: Long,
        actor: String,
        atEpochMs: Long,
        maxPhashDistance: Int = 12,
        force: Boolean = false,
        note: String = "",
    ): GoldenEntry {
        val current = requireNotNull(entries[id]) { "unknown golden '$id'" }
        val distance = PerceptualHash.hammingDistance(current.perceptualHash, newPerceptualHash)
        require(force || distance <= maxPhashDistance) {
            "promotion of '$id' blocked: perceptual distance $distance > $maxPhashDistance " +
                "(pass force=true after human review)"
        }
        val promoted =
            current.copy(
                sha256 = newSha256,
                perceptualHash = newPerceptualHash,
                state = GoldenState.APPROVED,
                approvedBy = actor,
                approvedAtEpochMs = atEpochMs,
            )
        entries[id] = promoted
        audit += GoldenAuditEvent(id, "promote", actor, atEpochMs, current.sha256, newSha256, note)
        return promoted
    }

    public fun markStale(
        id: String,
        actor: String,
        atEpochMs: Long,
        reason: String,
    ) {
        val current = requireNotNull(entries[id]) { "unknown golden '$id'" }
        entries[id] = current.copy(state = GoldenState.STALE)
        audit += GoldenAuditEvent(id, "stale", actor, atEpochMs, current.sha256, current.sha256, reason)
    }

    public fun retire(
        id: String,
        actor: String,
        atEpochMs: Long,
        reason: String,
    ) {
        val current = requireNotNull(entries[id]) { "unknown golden '$id'" }
        entries[id] = current.copy(state = GoldenState.RETIRED)
        audit += GoldenAuditEvent(id, "retire", actor, atEpochMs, current.sha256, current.sha256, reason)
    }

    /** Entries needing human attention for [currentEngineVersion]. */
    public fun attentionList(currentEngineVersion: String): List<GoldenEntry> =
        entries().filter {
            it.state == GoldenState.PROPOSED || it.isStaleFor(currentEngineVersion)
        }

    public fun byTag(tag: String): List<GoldenEntry> = entries().filter { tag in it.tags }

    public fun byPreset(presetId: String): List<GoldenEntry> = entries().filter { it.presetId == presetId }

    /** Duplicate-content detection: same bytes under two ids is corpus rot. */
    public fun duplicateContent(): Map<String, List<String>> =
        entries.values
            .groupBy { it.sha256 }
            .filterValues { it.size > 1 }
            .mapValues { (_, v) -> v.map { it.id }.sorted() }

    public fun serialize(): String {
        val sb = StringBuilder()
        sb.appendLine("# video-studio golden manifest v1")
        sb.appendLine("suite: $suiteName")
        for (e in entries()) {
            sb.append("entry id=").append(e.id)
            sb.append(" file=").append(e.file)
            sb.append(" w=").append(e.width)
            sb.append(" h=").append(e.height)
            sb.append(" sha256=").append(e.sha256)
            sb.append(" phash=").append(ContentHash.hex64(e.perceptualHash))
            sb.append(" state=").append(e.state.name.lowercase())
            if (e.approvedBy.isNotEmpty()) sb.append(" approved-by=").append(e.approvedBy)
            if (e.approvedAtEpochMs != 0L) sb.append(" approved-at=").append(e.approvedAtEpochMs)
            if (e.engineVersion.isNotEmpty()) sb.append(" engine=").append(e.engineVersion)
            if (e.presetId.isNotEmpty()) sb.append(" preset=").append(e.presetId)
            sb.append(" tolerance=").append(e.toleranceName)
            if (e.tags.isNotEmpty()) sb.append(" tags=").append(e.tags.sorted().joinToString(","))
            sb.appendLine()
        }
        for (event in audit) {
            sb.append("audit entry=").append(event.entryId)
            sb.append(" action=").append(event.action)
            sb.append(" actor=").append(event.actor)
            sb.append(" at=").append(event.atEpochMs)
            if (event.previousSha256.isNotEmpty()) sb.append(" prev=").append(event.previousSha256)
            if (event.newSha256.isNotEmpty()) sb.append(" new=").append(event.newSha256)
            if (event.note.isNotEmpty()) {
                sb.append(" note=").append(event.note.replace(' ', '_'))
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    public companion object {
        /** Parses [serialize] output; unknown keys are ignored for forward compat. */
        public fun parse(text: String): GoldenManifest {
            var suite = "unnamed"
            val parsedEntries = mutableListOf<GoldenEntry>()
            val parsedAudit = mutableListOf<GoldenAuditEvent>()
            for ((index, rawLine) in text.lines().withIndex()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                when {
                    line.startsWith("suite:") -> suite = line.removePrefix("suite:").trim()
                    line.startsWith("entry ") -> parsedEntries += parseEntry(line, index + 1)
                    line.startsWith("audit ") -> parsedAudit += parseAudit(line, index + 1)
                    else -> throw IllegalArgumentException("manifest line ${index + 1}: unknown directive")
                }
            }
            val manifest = GoldenManifest(suite)
            for (entry in parsedEntries) {
                require(manifest.entries.put(entry.id, entry) == null) {
                    "duplicate golden id '${entry.id}' in manifest"
                }
            }
            manifest.audit += parsedAudit
            return manifest
        }

        private fun fields(line: String): Map<String, String> =
            line
                .split(' ')
                .drop(1)
                .mapNotNull { token ->
                    val eq = token.indexOf('=')
                    if (eq <= 0) null else token.substring(0, eq) to token.substring(eq + 1)
                }.toMap()

        private fun parseEntry(
            line: String,
            lineNo: Int,
        ): GoldenEntry {
            val f = fields(line)

            fun required(key: String): String = f[key] ?: throw IllegalArgumentException("manifest line $lineNo: missing '$key'")
            return GoldenEntry(
                id = required("id"),
                file = required("file"),
                width =
                    required("w").toIntOrNull()
                        ?: throw IllegalArgumentException("manifest line $lineNo: bad w"),
                height =
                    required("h").toIntOrNull()
                        ?: throw IllegalArgumentException("manifest line $lineNo: bad h"),
                sha256 = required("sha256"),
                perceptualHash = f["phash"]?.let { java.lang.Long.parseUnsignedLong(it, 16) } ?: 0L,
                state =
                    f["state"]?.let {
                        GoldenState.entries.firstOrNull { s -> s.name.equals(it, ignoreCase = true) }
                            ?: throw IllegalArgumentException("manifest line $lineNo: bad state '$it'")
                    } ?: GoldenState.PROPOSED,
                approvedBy = f["approved-by"] ?: "",
                approvedAtEpochMs = f["approved-at"]?.toLongOrNull() ?: 0L,
                engineVersion = f["engine"] ?: "",
                presetId = f["preset"] ?: "",
                toleranceName = f["tolerance"] ?: "exact",
                tags = f["tags"]?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet(),
            )
        }

        private fun parseAudit(
            line: String,
            lineNo: Int,
        ): GoldenAuditEvent {
            val f = fields(line)

            fun required(key: String): String = f[key] ?: throw IllegalArgumentException("manifest line $lineNo: missing '$key'")
            return GoldenAuditEvent(
                entryId = required("entry"),
                action = required("action"),
                actor = required("actor"),
                atEpochMs =
                    required("at").toLongOrNull()
                        ?: throw IllegalArgumentException("manifest line $lineNo: bad at"),
                previousSha256 = f["prev"] ?: "",
                newSha256 = f["new"] ?: "",
                note = (f["note"] ?: "").replace('_', ' '),
            )
        }
    }
}

/** Diff between two manifests (what a PR changes in the golden corpus). */
public data class ManifestDiff(
    val added: List<String>,
    val removed: List<String>,
    val contentChanged: List<String>,
    val stateChanged: List<String>,
    val unchanged: Int,
) {
    public val isEmpty: Boolean
        get() = added.isEmpty() && removed.isEmpty() && contentChanged.isEmpty() && stateChanged.isEmpty()

    public fun render(): String =
        buildString {
            appendLine("added: ${added.joinToString(", ").ifEmpty { "-" }}")
            appendLine("removed: ${removed.joinToString(", ").ifEmpty { "-" }}")
            appendLine("content-changed: ${contentChanged.joinToString(", ").ifEmpty { "-" }}")
            appendLine("state-changed: ${stateChanged.joinToString(", ").ifEmpty { "-" }}")
            append("unchanged: $unchanged")
        }
}

public fun diffManifests(
    before: GoldenManifest,
    after: GoldenManifest,
): ManifestDiff {
    val beforeById = before.entries().associateBy { it.id }
    val afterById = after.entries().associateBy { it.id }
    val added = (afterById.keys - beforeById.keys).sorted()
    val removed = (beforeById.keys - afterById.keys).sorted()
    val common = beforeById.keys intersect afterById.keys
    val contentChanged = common.filter { beforeById[it]!!.sha256 != afterById[it]!!.sha256 }.sorted()
    val stateChanged =
        common
            .filter {
                beforeById[it]!!.state != afterById[it]!!.state && it !in contentChanged
            }.sorted()
    return ManifestDiff(
        added,
        removed,
        contentChanged,
        stateChanged,
        unchanged = common.size - contentChanged.size - stateChanged.size,
    )
}

/**
 * Verifies a rendered frame against its manifest entry: identity hash first
 * (cheap, exact), then perceptual distance, then pixel metrics when the
 * caller supplies the golden pixels.
 */
public object GoldenVerifier {
    public fun verifyBytes(
        entry: GoldenEntry,
        renderedBytes: ByteArray,
    ): CheckResult {
        val actualSha = ContentHash.sha256Hex(renderedBytes)
        return if (actualSha == entry.sha256) {
            CheckResult.pass("golden:${entry.id}", "golden ${entry.id} byte identity")
        } else {
            CheckResult.fail(
                "golden:${entry.id}",
                "golden ${entry.id} byte identity",
                "sha256 mismatch: expected ${entry.sha256.take(12)}…, got ${actualSha.take(12)}…",
                Severity.HIGH,
                evidence = mapOf("expectedSha256" to entry.sha256, "actualSha256" to actualSha),
            )
        }
    }

    public fun verifyFrame(
        entry: GoldenEntry,
        golden: ArgbFrame,
        actual: ArgbFrame,
    ): CheckResult {
        if (actual.width != entry.width || actual.height != entry.height) {
            return CheckResult.fail(
                "golden:${entry.id}",
                "golden ${entry.id}",
                "render size ${actual.width}x${actual.height} != manifest ${entry.width}x${entry.height}",
                Severity.HIGH,
            )
        }
        if (entry.state != GoldenState.APPROVED) {
            return CheckResult(
                "golden:${entry.id}",
                "golden ${entry.id}",
                QaVerdict.WARN,
                Severity.MEDIUM,
                "golden is ${entry.state}, not APPROVED; comparison is advisory",
            )
        }
        val diff = GoldenCompare.compare(golden, actual, entry.tolerance())
        return diff.toCheckResult("golden:${entry.id}", "golden ${entry.id}")
    }
}
