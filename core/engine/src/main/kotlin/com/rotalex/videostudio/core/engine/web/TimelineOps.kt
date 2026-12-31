package com.rotalex.videostudio.core.engine.web

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Timeline editing operations (#91). Every op is pure: document in, result out.
 *  Rejected ops return the original document plus a reason the UI can announce,
 *  never a half-applied edit. Locked tracks/clips are never mutated. */
data class EditResult(
    val document: TimelineDocument,
    val applied: Boolean,
    val reason: String? = null,
    val affectedClipIds: List<String> = emptyList(),
) {
    companion object {
        fun ok(
            doc: TimelineDocument,
            affected: List<String> = emptyList(),
        ) = EditResult(doc, true, affectedClipIds = affected)

        fun reject(
            doc: TimelineDocument,
            reason: String,
        ) = EditResult(doc, false, reason)
    }
}

enum class TrimMode { NORMAL, RIPPLE, ROLL, SLIP, SLIDE }

object TimelineOps {
    private fun replace(
        doc: TimelineDocument,
        clip: Clip,
    ): TimelineDocument = doc.copy(clips = doc.clips.map { if (it.id == clip.id) clip else it })

    private fun editable(
        doc: TimelineDocument,
        clip: Clip,
    ): String? =
        when {
            clip.locked -> "clip is locked"
            doc.track(clip.trackId)?.locked == true -> "track is locked"
            else -> null
        }

    private fun collision(
        doc: TimelineDocument,
        candidate: Clip,
        ignoreIds: Set<String>,
    ): Clip? =
        doc.clips.firstOrNull {
            it.id !in ignoreIds &&
                it.trackId == candidate.trackId &&
                it.overlaps(candidate)
        }

    fun addClip(
        doc: TimelineDocument,
        clip: Clip,
        overwrite: Boolean = false,
    ): EditResult {
        if (doc.clip(clip.id) != null) return EditResult.reject(doc, "clip id already exists")
        val track = doc.track(clip.trackId) ?: return EditResult.reject(doc, "unknown track")
        if (track.locked) return EditResult.reject(doc, "track is locked")
        if (clip.startFrame < 0 || clip.durationFrames <= 0) {
            return EditResult.reject(doc, "invalid clip range")
        }
        val hit = collision(doc, clip, emptySet())
        if (hit != null && !overwrite) return EditResult.reject(doc, "overlaps ${hit.name}")
        var clips = doc.clips
        if (hit != null) clips = clips.filter { !it.overlaps(clip) || it.trackId != clip.trackId }
        return EditResult.ok(doc.copy(clips = clips + clip), listOf(clip.id))
    }

    fun removeClips(
        doc: TimelineDocument,
        ids: Set<String>,
        ripple: Boolean = false,
    ): EditResult {
        val targets = doc.clips.filter { it.id in ids }
        if (targets.isEmpty()) return EditResult.reject(doc, "nothing to remove")
        targets.firstOrNull { editable(doc, it) != null }?.let {
            return EditResult.reject(doc, editable(doc, it)!!)
        }
        var clips = doc.clips.filter { it.id !in ids }
        if (ripple) {
            // Close each removed gap per track, rightmost first so shifts compose.
            for (target in targets.sortedByDescending { it.startFrame }) {
                clips =
                    clips.map { clip ->
                        if (clip.trackId == target.trackId && clip.startFrame >= target.endFrame) {
                            clip.copy(startFrame = clip.startFrame - target.durationFrames)
                        } else {
                            clip
                        }
                    }
            }
        }
        return EditResult.ok(doc.copy(clips = clips), targets.map { it.id })
    }

    fun moveClip(
        doc: TimelineDocument,
        clipId: String,
        newStartFrame: Long,
        newTrackId: String? = null,
        snapThreshold: Long = 0,
        playheadFrame: Long? = null,
    ): EditResult {
        val clip = doc.clip(clipId) ?: return EditResult.reject(doc, "unknown clip")
        editable(doc, clip)?.let { return EditResult.reject(doc, it) }
        val group =
            if (clip.groupId != null) {
                doc.clips.filter { it.groupId == clip.groupId }
            } else {
                listOf(clip)
            }
        val delta = newStartFrame - clip.startFrame
        val trackDelta =
            newTrackId?.let { target ->
                val from = doc.tracks.indexOfFirst { it.id == clip.trackId }
                val to = doc.tracks.indexOfFirst { it.id == target }
                if (to < 0) return EditResult.reject(doc, "unknown track")
                if (doc.tracks[to].kind != doc.tracks[from].kind) {
                    return EditResult.reject(doc, "cannot move ${doc.tracks[from].kind} clip to ${doc.tracks[to].kind} track")
                }
                to - from
            } ?: 0
        var snappedDelta = delta
        if (snapThreshold > 0) {
            val candidates = doc.snapCandidates(group.map { it.id }.toSet(), playheadFrame)
            val snappedStart = FrameMath.snap(clip.startFrame + delta, candidates, snapThreshold)
            val snappedEnd = FrameMath.snap(clip.endFrame + delta, candidates, snapThreshold)
            snappedDelta =
                when {
                    snappedStart != clip.startFrame + delta -> snappedStart - clip.startFrame
                    snappedEnd != clip.endFrame + delta -> snappedEnd - clip.endFrame
                    else -> delta
                }
        }
        val moved =
            group.map { member ->
                val memberTrackIdx = doc.tracks.indexOfFirst { it.id == member.trackId } + trackDelta
                if (memberTrackIdx !in doc.tracks.indices) {
                    return EditResult.reject(doc, "move would leave the track stack")
                }
                member.copy(
                    startFrame = member.startFrame + snappedDelta,
                    trackId = doc.tracks[memberTrackIdx].id,
                )
            }
        if (moved.any { it.startFrame < 0 }) return EditResult.reject(doc, "before timeline start")
        val groupIds = group.map { it.id }.toSet()
        for (candidate in moved) {
            if (doc.track(candidate.trackId)?.locked == true) {
                return EditResult.reject(doc, "target track is locked")
            }
            collision(doc, candidate, groupIds)?.let {
                return EditResult.reject(doc, "overlaps ${it.name}")
            }
        }
        var result = doc
        moved.forEach { result = replace(result, it) }
        return EditResult.ok(result, moved.map { it.id })
    }

    fun trimClip(
        doc: TimelineDocument,
        clipId: String,
        edge: Edge,
        newFrame: Long,
        mode: TrimMode = TrimMode.NORMAL,
    ): EditResult {
        val clip = doc.clip(clipId) ?: return EditResult.reject(doc, "unknown clip")
        editable(doc, clip)?.let { return EditResult.reject(doc, it) }
        return when (mode) {
            TrimMode.NORMAL -> trimNormal(doc, clip, edge, newFrame)
            TrimMode.RIPPLE -> trimRipple(doc, clip, edge, newFrame)
            TrimMode.ROLL -> trimRoll(doc, clip, edge, newFrame)
            TrimMode.SLIP -> slip(doc, clip, newFrame - clip.startFrame)
            TrimMode.SLIDE -> slide(doc, clip, newFrame - clip.startFrame)
        }
    }

    enum class Edge { START, END }

    private fun trimNormal(
        doc: TimelineDocument,
        clip: Clip,
        edge: Edge,
        newFrame: Long,
    ): EditResult {
        val trimmed =
            when (edge) {
                Edge.START -> {
                    val delta = newFrame - clip.startFrame
                    val sourceDelta = (delta * clip.speed).roundToLong()
                    if (clip.durationFrames - delta < 1) return EditResult.reject(doc, "clip too short")
                    if (clip.sourceInFrame + sourceDelta < 0) {
                        return EditResult.reject(doc, "no source media before in point")
                    }
                    clip.copy(
                        startFrame = newFrame,
                        durationFrames = clip.durationFrames - delta,
                        sourceInFrame = clip.sourceInFrame + sourceDelta,
                        properties = clip.properties.map { it.shifted(-delta) },
                        fadeInFrames = min(clip.fadeInFrames, clip.durationFrames - delta),
                    )
                }
                Edge.END -> {
                    val duration = newFrame - clip.startFrame
                    if (duration < 1) return EditResult.reject(doc, "clip too short")
                    val candidate = clip.copy(durationFrames = duration)
                    if (candidate.sourceDurationFrames > 0 &&
                        candidate.sourceOutFrame > candidate.sourceDurationFrames
                    ) {
                        return EditResult.reject(doc, "no source media after out point")
                    }
                    candidate.copy(fadeOutFrames = min(clip.fadeOutFrames, duration))
                }
            }
        if (trimmed.startFrame < 0) return EditResult.reject(doc, "before timeline start")
        collision(doc, trimmed, setOf(clip.id))?.let {
            return EditResult.reject(doc, "overlaps ${it.name}")
        }
        return EditResult.ok(replace(doc, trimmed), listOf(clip.id))
    }

    private fun trimRipple(
        doc: TimelineDocument,
        clip: Clip,
        edge: Edge,
        newFrame: Long,
    ): EditResult {
        val base =
            trimNormal(
                doc.copy(
                    clips =
                        doc.clips.filter {
                            !(it.trackId == clip.trackId && it.startFrame >= clip.endFrame)
                        },
                ),
                clip,
                edge,
                newFrame,
            )
        if (!base.applied) return EditResult.reject(doc, base.reason ?: "ripple rejected")
        val trimmed = base.document.clip(clip.id)!!
        val delta =
            trimmed.durationFrames - clip.durationFrames +
                (trimmed.startFrame - clip.startFrame)
        val shift =
            when (edge) {
                Edge.END -> trimmed.endFrame - clip.endFrame
                Edge.START -> trimmed.startFrame - clip.startFrame
            }
        val clips =
            doc.clips.map { other ->
                when {
                    other.id == clip.id -> trimmed
                    other.trackId == clip.trackId && other.startFrame >= clip.endFrame ->
                        other.copy(startFrame = other.startFrame + shift)
                    else -> other
                }
            }
        if (clips.any { it.startFrame < 0 }) return EditResult.reject(doc, "ripple before start")
        val result = doc.copy(clips = clips)
        if (result.overlaps().isNotEmpty()) return EditResult.reject(doc, "ripple would overlap")
        return EditResult.ok(result, clips.filter { it.trackId == clip.trackId }.map { it.id })
    }

    private fun trimRoll(
        doc: TimelineDocument,
        clip: Clip,
        edge: Edge,
        newFrame: Long,
    ): EditResult {
        val neighbor =
            when (edge) {
                Edge.END -> doc.clipsOn(clip.trackId).firstOrNull { it.startFrame == clip.endFrame }
                Edge.START -> doc.clipsOn(clip.trackId).lastOrNull { it.endFrame == clip.startFrame }
            } ?: return EditResult.reject(doc, "no adjacent clip to roll with")
        editable(doc, neighbor)?.let { return EditResult.reject(doc, "neighbor: $it") }
        val (first, second) = if (edge == Edge.END) clip to neighbor else neighbor to clip
        val boundary = newFrame
        if (boundary - first.startFrame < 1 || second.endFrame - boundary < 1) {
            return EditResult.reject(doc, "roll would erase a clip")
        }
        val newFirst = first.copy(durationFrames = boundary - first.startFrame)
        val delta = boundary - second.startFrame
        val newSecond =
            second.copy(
                startFrame = boundary,
                durationFrames = second.durationFrames - delta,
                sourceInFrame = second.sourceInFrame + (delta * second.speed).roundToLong(),
            )
        if (newSecond.sourceInFrame < 0) return EditResult.reject(doc, "no source media")
        if (newFirst.sourceDurationFrames > 0 &&
            newFirst.sourceOutFrame > newFirst.sourceDurationFrames
        ) {
            return EditResult.reject(doc, "no source media")
        }
        var result = replace(doc, newFirst)
        result = replace(result, newSecond)
        return EditResult.ok(result, listOf(first.id, second.id))
    }

    private fun slip(
        doc: TimelineDocument,
        clip: Clip,
        deltaFrames: Long,
    ): EditResult {
        val sourceDelta = (deltaFrames * clip.speed).roundToLong()
        val slipped = clip.copy(sourceInFrame = clip.sourceInFrame + sourceDelta)
        if (slipped.sourceInFrame < 0) return EditResult.reject(doc, "no source media before")
        if (slipped.sourceDurationFrames > 0 &&
            slipped.sourceOutFrame > slipped.sourceDurationFrames
        ) {
            return EditResult.reject(doc, "no source media after")
        }
        return EditResult.ok(replace(doc, slipped), listOf(clip.id))
    }

    private fun slide(
        doc: TimelineDocument,
        clip: Clip,
        deltaFrames: Long,
    ): EditResult {
        val prev = doc.clipsOn(clip.trackId).lastOrNull { it.endFrame <= clip.startFrame }
        val next = doc.clipsOn(clip.trackId).firstOrNull { it.startFrame >= clip.endFrame }
        var result = doc
        val moved = clip.copy(startFrame = clip.startFrame + deltaFrames)
        if (moved.startFrame < 0) return EditResult.reject(doc, "before timeline start")
        if (prev != null && prev.endFrame == clip.startFrame) {
            val newPrev = prev.copy(durationFrames = prev.durationFrames + deltaFrames)
            if (newPrev.durationFrames < 1) return EditResult.reject(doc, "slide would erase previous")
            result = replace(result, newPrev)
        }
        if (next != null && next.startFrame == clip.endFrame) {
            val newNext =
                next.copy(
                    startFrame = next.startFrame + deltaFrames,
                    durationFrames = next.durationFrames - deltaFrames,
                    sourceInFrame = next.sourceInFrame + (deltaFrames * next.speed).roundToLong(),
                )
            if (newNext.durationFrames < 1 || newNext.sourceInFrame < 0) {
                return EditResult.reject(doc, "slide would erase next")
            }
            result = replace(result, newNext)
        }
        result = replace(result, moved)
        if (result.overlaps().isNotEmpty()) return EditResult.reject(doc, "slide would overlap")
        return EditResult.ok(result, listOfNotNull(prev?.id, clip.id, next?.id))
    }

    fun splitClip(
        doc: TimelineDocument,
        clipId: String,
        atFrame: Long,
        newClipId: String,
    ): EditResult {
        val clip = doc.clip(clipId) ?: return EditResult.reject(doc, "unknown clip")
        editable(doc, clip)?.let { return EditResult.reject(doc, it) }
        if (atFrame <= clip.startFrame || atFrame >= clip.endFrame) {
            return EditResult.reject(doc, "split point outside clip")
        }
        if (doc.clip(newClipId) != null) return EditResult.reject(doc, "clip id already exists")
        val leftDuration = atFrame - clip.startFrame
        val left = clip.copy(durationFrames = leftDuration, fadeOutFrames = 0)
        val right =
            clip.copy(
                id = newClipId,
                startFrame = atFrame,
                durationFrames = clip.durationFrames - leftDuration,
                sourceInFrame = clip.sourceInFrame + (leftDuration * clip.speed).roundToLong(),
                fadeInFrames = 0,
                properties = clip.properties.map { it.shifted(-leftDuration) },
            )
        val clips = doc.clips.map { if (it.id == clipId) left else it } + right
        return EditResult.ok(doc.copy(clips = clips), listOf(clipId, newClipId))
    }

    fun splitAtPlayhead(
        doc: TimelineDocument,
        playhead: Long,
        idFor: (Clip) -> String,
        onlySelected: Set<String>? = null,
    ): EditResult {
        var result = doc
        val affected = mutableListOf<String>()
        val targets =
            doc.clips.filter {
                playhead > it.startFrame &&
                    playhead < it.endFrame &&
                    (onlySelected == null || it.id in onlySelected)
            }
        if (targets.isEmpty()) return EditResult.reject(doc, "no clip under playhead")
        for (target in targets) {
            val split = splitClip(result, target.id, playhead, idFor(target))
            if (!split.applied) return EditResult.reject(doc, split.reason ?: "split rejected")
            result = split.document
            affected += split.affectedClipIds
        }
        return EditResult.ok(result, affected)
    }

    fun duplicateClips(
        doc: TimelineDocument,
        ids: Set<String>,
        offsetFrames: Long,
        idFor: (Clip) -> String,
    ): EditResult {
        val sources = doc.clips.filter { it.id in ids }
        if (sources.isEmpty()) return EditResult.reject(doc, "nothing to duplicate")
        val copies =
            sources.map {
                it.copy(
                    id = idFor(it),
                    startFrame = it.startFrame + offsetFrames,
                    groupId = null,
                )
            }
        if (copies.any { it.startFrame < 0 }) return EditResult.reject(doc, "before timeline start")
        var result = doc
        for (copy in copies) {
            val added = addClip(result, copy)
            if (!added.applied) return EditResult.reject(doc, added.reason ?: "duplicate rejected")
            result = added.document
        }
        return EditResult.ok(result, copies.map { it.id })
    }

    fun setSpeed(
        doc: TimelineDocument,
        clipId: String,
        speed: Double,
        ripple: Boolean = false,
    ): EditResult {
        val clip = doc.clip(clipId) ?: return EditResult.reject(doc, "unknown clip")
        editable(doc, clip)?.let { return EditResult.reject(doc, it) }
        if (speed !in 0.1..16.0) return EditResult.reject(doc, "speed must be 0.1..16")
        val sourceFrames = (clip.durationFrames * clip.speed).roundToLong()
        val newDuration = max(1, (sourceFrames / speed).roundToLong())
        val updated = clip.copy(speed = speed, durationFrames = newDuration)
        var result = replace(doc, updated)
        if (ripple) {
            val shift = newDuration - clip.durationFrames
            result =
                result.copy(
                    clips =
                        result.clips.map { other ->
                            if (other.trackId == clip.trackId && other.startFrame >= clip.endFrame) {
                                other.copy(startFrame = other.startFrame + shift)
                            } else {
                                other
                            }
                        },
                )
        }
        if (result.overlaps().isNotEmpty()) return EditResult.reject(doc, "speed change would overlap")
        return EditResult.ok(result, listOf(clipId))
    }

    fun setProperty(
        doc: TimelineDocument,
        clipId: String,
        property: AnimatedProperty,
    ): EditResult {
        val clip = doc.clip(clipId) ?: return EditResult.reject(doc, "unknown clip")
        editable(doc, clip)?.let { return EditResult.reject(doc, it) }
        val props = clip.properties.filter { it.name != property.name } + property
        return EditResult.ok(replace(doc, clip.copy(properties = props)), listOf(clipId))
    }

    fun groupClips(
        doc: TimelineDocument,
        ids: Set<String>,
        groupId: String,
    ): EditResult {
        if (ids.size < 2) return EditResult.reject(doc, "group needs at least two clips")
        val clips = doc.clips.map { if (it.id in ids) it.copy(groupId = groupId) else it }
        return EditResult.ok(doc.copy(clips = clips), ids.toList())
    }

    fun ungroup(
        doc: TimelineDocument,
        groupId: String,
    ): EditResult {
        val members = doc.clips.filter { it.groupId == groupId }
        if (members.isEmpty()) return EditResult.reject(doc, "unknown group")
        return EditResult.ok(
            doc.copy(
                clips =
                    doc.clips.map {
                        if (it.groupId == groupId) it.copy(groupId = null) else it
                    },
            ),
            members.map { it.id },
        )
    }

    fun addTrack(
        doc: TimelineDocument,
        track: Track,
        index: Int? = null,
    ): EditResult {
        if (doc.track(track.id) != null) return EditResult.reject(doc, "track id already exists")
        if (doc.tracks.size >= 64) return EditResult.reject(doc, "track limit reached")
        val tracks = doc.tracks.toMutableList()
        tracks.add((index ?: tracks.size).coerceIn(0, tracks.size), track)
        return EditResult.ok(doc.copy(tracks = tracks))
    }

    fun removeTrack(
        doc: TimelineDocument,
        trackId: String,
        moveClipsTo: String? = null,
    ): EditResult {
        val track = doc.track(trackId) ?: return EditResult.reject(doc, "unknown track")
        if (track.locked) return EditResult.reject(doc, "track is locked")
        val clips = doc.clips.filter { it.trackId == trackId }
        if (clips.isNotEmpty() && moveClipsTo == null) {
            return EditResult.reject(doc, "track has clips; choose where they go")
        }
        if (moveClipsTo != null) {
            val target = doc.track(moveClipsTo) ?: return EditResult.reject(doc, "unknown target track")
            if (target.kind != track.kind) return EditResult.reject(doc, "track kind mismatch")
        }
        val newClips =
            doc.clips.mapNotNull { clip ->
                when {
                    clip.trackId != trackId -> clip
                    moveClipsTo != null -> clip.copy(trackId = moveClipsTo)
                    else -> null
                }
            }
        val result = doc.copy(tracks = doc.tracks.filter { it.id != trackId }, clips = newClips)
        if (result.overlaps().isNotEmpty()) return EditResult.reject(doc, "moving clips would overlap")
        return EditResult.ok(result, clips.map { it.id })
    }

    fun reorderTrack(
        doc: TimelineDocument,
        trackId: String,
        newIndex: Int,
    ): EditResult {
        val track = doc.track(trackId) ?: return EditResult.reject(doc, "unknown track")
        val tracks = doc.tracks.filter { it.id != trackId }.toMutableList()
        tracks.add(newIndex.coerceIn(0, tracks.size), track)
        return EditResult.ok(doc.copy(tracks = tracks))
    }

    fun closeGaps(
        doc: TimelineDocument,
        trackId: String,
    ): EditResult {
        var cursor = 0L
        val affected = mutableListOf<String>()
        val clips =
            doc.clips
                .map { clip ->
                    if (clip.trackId != trackId) clip else clip
                }.toMutableList()
        for (clip in doc.clipsOn(trackId)) {
            if (clip.startFrame != cursor) {
                val idx = clips.indexOfFirst { it.id == clip.id }
                clips[idx] = clip.copy(startFrame = cursor)
                affected += clip.id
            }
            cursor += clip.durationFrames
        }
        return EditResult.ok(doc.copy(clips = clips), affected)
    }

    fun insertGap(
        doc: TimelineDocument,
        atFrame: Long,
        durationFrames: Long,
        trackIds: Set<String>? = null,
    ): EditResult {
        if (durationFrames <= 0) return EditResult.reject(doc, "gap must be positive")
        val clips =
            doc.clips.map { clip ->
                if ((trackIds == null || clip.trackId in trackIds) && clip.startFrame >= atFrame) {
                    clip.copy(startFrame = clip.startFrame + durationFrames)
                } else {
                    clip
                }
            }
        val markers =
            doc.markers.map {
                if (it.frame >= atFrame) it.copy(frame = it.frame + durationFrames) else it
            }
        return EditResult.ok(
            doc.copy(clips = clips, markers = markers),
            clips.filter { it.startFrame >= atFrame }.map { it.id },
        )
    }

    fun liftRange(
        doc: TimelineDocument,
        fromFrame: Long,
        toFrame: Long,
        ripple: Boolean = false,
        idFor: (Clip) -> String,
    ): EditResult {
        if (fromFrame >= toFrame) return EditResult.reject(doc, "empty range")
        var result = doc
        // Split at both boundaries, then remove the middle pieces.
        for (boundary in listOf(fromFrame, toFrame)) {
            val crossing =
                result.clips.filter {
                    boundary > it.startFrame && boundary < it.endFrame
                }
            for (clip in crossing) {
                val split = splitClip(result, clip.id, boundary, idFor(clip))
                if (split.applied) result = split.document
            }
        }
        val inside =
            result.clips
                .filter {
                    it.startFrame >= fromFrame && it.endFrame <= toFrame
                }.map { it.id }
                .toSet()
        if (inside.isEmpty()) return EditResult.reject(doc, "nothing in range")
        return removeClips(result, inside, ripple)
    }
}
