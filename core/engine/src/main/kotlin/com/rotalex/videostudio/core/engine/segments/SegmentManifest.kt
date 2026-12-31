package com.rotalex.videostudio.core.engine.segments

/**
 * Segment manifest (idea 54): the durable record that binds a plan to the
 * CAS objects that realize it. Text serialization is canonical (sorted,
 * fixed field order) so the manifest itself is content-addressable and
 * diffable in review. Parsing is strict: unknown fields are rejected.
 */

/** Lifecycle of one segment object referenced by a manifest. */
public enum class SegmentObjectState { PLANNED, ENCODING, READY, VERIFIED, FAILED, EVICTED }

/** One manifest row: planned range plus the CAS object that realizes it. */
public data class ManifestEntry(
    public val segmentIndex: Int,
    public val range: FrameRange,
    public val key: CasKey,
    public val state: SegmentObjectState,
    public val byteSize: Long,
    public val contentDigestHex: String,
    public val encodeMillis: Long = 0L,
) {
    init {
        require(segmentIndex >= 0) { "segmentIndex must not be negative" }
        require(byteSize >= 0L) { "byteSize must not be negative" }
        require(encodeMillis >= 0L) { "encodeMillis must not be negative" }
        require(contentDigestHex.isEmpty() || Sha256.isDigestHex(contentDigestHex)) { "bad content digest" }
        if (state == SegmentObjectState.READY || state == SegmentObjectState.VERIFIED) {
            require(byteSize > 0L) { "ready segment must have bytes" }
            require(contentDigestHex.isNotEmpty()) { "ready segment must carry a content digest" }
        }
    }

    /** True when this entry can be used by a stream-copy concat. */
    public val isUsable: Boolean
        get() = state == SegmentObjectState.READY || state == SegmentObjectState.VERIFIED
}

/** Complete manifest for one render of one timeline. */
public data class SegmentManifest(
    public val projectFingerprint: String,
    public val totalFrames: Long,
    public val frameRate: FrameRate,
    public val gopSize: Int,
    public val entries: List<ManifestEntry>,
    public val createdByEngine: String,
) {
    init {
        require(projectFingerprint.isNotBlank()) { "projectFingerprint required" }
        require(totalFrames >= 0L) { "totalFrames must not be negative" }
        require(gopSize > 0) { "gopSize must be positive" }
        require(createdByEngine.isNotBlank()) { "createdByEngine required" }
        var cursor = 0L
        for ((i, entry) in entries.withIndex()) {
            require(entry.segmentIndex == i) { "entries must be sequential" }
            require(entry.range.startFrame == cursor) { "entries must be contiguous" }
            cursor = entry.range.endFrameExclusive
        }
        require(cursor == totalFrames) { "manifest covers $cursor of $totalFrames frames" }
    }

    /** Merkle root committing to the ordered segment keys. */
    public val rootHex: String get() = CasKeys.manifestRoot(entries.map { it.key })

    /** CAS key of this manifest's canonical serialization. */
    public val manifestKey: CasKey
        get() = CasKeys.contentKey(CasObjectKind.MANIFEST, SegmentManifestCodec.serialize(this).encodeToByteArray())

    /** Sum of encoded segment bytes (ready entries only). */
    public val totalBytes: Long get() = entries.filter { it.isUsable }.sumOf { it.byteSize }

    /** Entries still missing a usable object. */
    public fun missingEntries(): List<ManifestEntry> = entries.filter { !it.isUsable }

    /** True when every segment is usable for concat. */
    public fun isComplete(): Boolean = entries.all { it.isUsable }

    /** Completion fraction in [0,1] weighted by frames, not segment count. */
    public fun frameCompletion(): Double {
        if (totalFrames == 0L) return 1.0
        val done = entries.filter { it.isUsable }.sumOf { it.range.frameCount }
        return done.toDouble() / totalFrames.toDouble()
    }

    /** Copy with one entry replaced; index must match the entry. */
    public fun withEntry(entry: ManifestEntry): SegmentManifest {
        require(entry.segmentIndex in entries.indices) { "entry index out of bounds" }
        val copy = entries.toMutableList()
        copy[entry.segmentIndex] = entry
        return copy(entries = copy)
    }

    /** Copy with one entry moved to [state], keeping size/digest unless cleared. */
    public fun withState(
        segmentIndex: Int,
        state: SegmentObjectState,
    ): SegmentManifest {
        val entry = entries[segmentIndex]
        val updated =
            if (state == SegmentObjectState.PLANNED || state == SegmentObjectState.EVICTED) {
                entry.copy(state = state, byteSize = 0L, contentDigestHex = "")
            } else {
                entry.copy(state = state)
            }
        return withEntry(updated)
    }
}

/** Difference between two manifests of (possibly) the same timeline. */
public data class ManifestDiff(
    public val reusedIndexes: List<Int>,
    public val changedIndexes: List<Int>,
    public val addedIndexes: List<Int>,
    public val removedIndexes: List<Int>,
) {
    /** Segments that must be (re)encoded to go from old to new. */
    public val encodeWorkIndexes: List<Int> get() = (changedIndexes + addedIndexes).sorted()

    /** Fraction of new-manifest segments reused verbatim. */
    public fun reuseFraction(newSegmentCount: Int): Double =
        if (newSegmentCount == 0) 1.0 else reusedIndexes.size.toDouble() / newSegmentCount.toDouble()
}

/** Manifest construction, diffing and canonical text codec. */
public object SegmentManifests {
    /** Builds a PLANNED manifest from a plan and per-segment key inputs. */
    public fun fromPlan(
        plan: SegmentPlan,
        projectFingerprint: String,
        engineVersion: String,
        keyFor: (PlannedSegment) -> CasKey,
    ): SegmentManifest {
        val entries =
            plan.segments.map { segment ->
                ManifestEntry(segment.index, segment.range, keyFor(segment), SegmentObjectState.PLANNED, 0L, "")
            }
        return SegmentManifest(projectFingerprint, plan.totalFrames, plan.frameRate, plan.config.gopSize, entries, engineVersion)
    }

    /**
     * Diffs by (range, key): a segment is reused only when both its frame
     * range and its content key survive, which is exactly the condition for
     * the old encoded bytes to be valid in the new timeline.
     */
    public fun diff(
        old: SegmentManifest,
        new: SegmentManifest,
    ): ManifestDiff {
        val oldByRange = old.entries.associateBy { it.range }
        val reused = mutableListOf<Int>()
        val changed = mutableListOf<Int>()
        val added = mutableListOf<Int>()
        val matchedOld = mutableSetOf<Int>()
        for (entry in new.entries) {
            val previous = oldByRange[entry.range]
            when {
                previous == null -> added.add(entry.segmentIndex)
                previous.key == entry.key && previous.isUsable -> {
                    reused.add(entry.segmentIndex)
                    matchedOld.add(previous.segmentIndex)
                }
                else -> {
                    changed.add(entry.segmentIndex)
                    matchedOld.add(previous.segmentIndex)
                }
            }
        }
        val removed = old.entries.map { it.segmentIndex }.filter { it !in matchedOld }
        return ManifestDiff(reused, changed, added, removed)
    }

    /** Applies reuse: copies size/digest/state from [old] into matching [new] entries. */
    public fun applyReuse(
        old: SegmentManifest,
        new: SegmentManifest,
    ): SegmentManifest {
        val diff = diff(old, new)
        val oldByRange = old.entries.associateBy { it.range }
        val entries =
            new.entries.map { entry ->
                if (entry.segmentIndex in diff.reusedIndexes) {
                    val previous = oldByRange.getValue(entry.range)
                    entry.copy(
                        state = previous.state,
                        byteSize = previous.byteSize,
                        contentDigestHex = previous.contentDigestHex,
                        encodeMillis = previous.encodeMillis,
                    )
                } else {
                    entry
                }
            }
        return new.copy(entries = entries)
    }
}

/**
 * Canonical line-based manifest format:
 * `videostudio-manifest/1`, header fields, one `segment` line per entry,
 * trailing `root` line. No timestamps: identical content, identical bytes.
 */
public object SegmentManifestCodec {
    /** Serializes [manifest] canonically. */
    public fun serialize(manifest: SegmentManifest): String {
        val sb = StringBuilder()
        sb.append("videostudio-manifest/1\n")
        sb.append("project=").append(manifest.projectFingerprint).append('\n')
        sb.append("engine=").append(manifest.createdByEngine).append('\n')
        sb.append("totalFrames=").append(manifest.totalFrames).append('\n')
        sb
            .append("frameRate=")
            .append(manifest.frameRate.numerator)
            .append('/')
            .append(manifest.frameRate.denominator)
            .append('\n')
        sb.append("gopSize=").append(manifest.gopSize).append('\n')
        sb.append("segments=").append(manifest.entries.size).append('\n')
        for (entry in manifest.entries) {
            sb
                .append("segment ")
                .append(entry.segmentIndex)
                .append(' ')
                .append(entry.range.startFrame)
                .append(' ')
                .append(entry.range.endFrameExclusive)
                .append(' ')
                .append(entry.key.text)
                .append(' ')
                .append(entry.state.name)
                .append(' ')
                .append(entry.byteSize)
                .append(' ')
                .append(entry.contentDigestHex.ifEmpty { "-" })
                .append(' ')
                .append(entry.encodeMillis)
                .append('\n')
        }
        sb.append("root=").append(manifest.rootHex).append('\n')
        return sb.toString()
    }

    /** Parses and validates; throws [IllegalArgumentException] on any defect. */
    public fun parse(text: String): SegmentManifest {
        val lines = text.split('\n').filter { it.isNotEmpty() }
        require(lines.isNotEmpty() && lines[0] == "videostudio-manifest/1") { "bad manifest header" }
        val header = mutableMapOf<String, String>()
        val segmentLines = mutableListOf<String>()
        var root: String? = null
        for (line in lines.drop(1)) {
            when {
                line.startsWith("segment ") -> segmentLines.add(line)
                line.startsWith("root=") -> {
                    require(root == null) { "duplicate root" }
                    root = line.removePrefix("root=")
                }
                else -> {
                    val eq = line.indexOf('=')
                    require(eq > 0) { "malformed header line: $line" }
                    val name = line.substring(0, eq)
                    require(name in setOf("project", "engine", "totalFrames", "frameRate", "gopSize", "segments")) {
                        "unknown header field: $name"
                    }
                    require(header.put(name, line.substring(eq + 1)) == null) { "duplicate header field: $name" }
                }
            }
        }

        fun required(name: String): String = header[name] ?: throw IllegalArgumentException("missing header field: $name")
        val rateParts = required("frameRate").split('/')
        require(rateParts.size == 2) { "bad frameRate" }
        val entries =
            segmentLines.map { line ->
                val parts = line.split(' ')
                require(parts.size == 9) { "malformed segment line: $line" }
                val key = CasKey.parse(parts[4]) ?: throw IllegalArgumentException("bad segment key: ${parts[4]}")
                ManifestEntry(
                    segmentIndex = parts[1].toIntOrNull() ?: throw IllegalArgumentException("bad index"),
                    range =
                        FrameRange(
                            parts[2].toLongOrNull() ?: throw IllegalArgumentException("bad start frame"),
                            parts[3].toLongOrNull() ?: throw IllegalArgumentException("bad end frame"),
                        ),
                    key = key,
                    state =
                        SegmentObjectState.entries.firstOrNull { it.name == parts[5] }
                            ?: throw IllegalArgumentException("bad state: ${parts[5]}"),
                    byteSize = parts[6].toLongOrNull() ?: throw IllegalArgumentException("bad byteSize"),
                    contentDigestHex = if (parts[7] == "-") "" else parts[7],
                    encodeMillis = parts[8].toLongOrNull() ?: throw IllegalArgumentException("bad encodeMillis"),
                )
            }
        require(entries.size == (required("segments").toIntOrNull() ?: -1)) { "segment count mismatch" }
        val manifest =
            SegmentManifest(
                projectFingerprint = required("project"),
                totalFrames = required("totalFrames").toLongOrNull() ?: throw IllegalArgumentException("bad totalFrames"),
                frameRate =
                    FrameRate(
                        rateParts[0].toIntOrNull() ?: throw IllegalArgumentException("bad fps numerator"),
                        rateParts[1].toIntOrNull() ?: throw IllegalArgumentException("bad fps denominator"),
                    ),
                gopSize = required("gopSize").toIntOrNull() ?: throw IllegalArgumentException("bad gopSize"),
                entries = entries,
                createdByEngine = required("engine"),
            )
        require(root != null) { "missing root line" }
        require(root == manifest.rootHex) { "manifest root mismatch: content was altered" }
        return manifest
    }
}
