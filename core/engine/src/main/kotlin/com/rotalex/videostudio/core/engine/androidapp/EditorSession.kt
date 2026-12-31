package com.rotalex.videostudio.core.engine.androidapp

/**
 * Editor session model: timeline cursor, selection, panels, undo/redo,
 * autosave debounce and preview playback state. The timeline document
 * itself belongs to the engine packages; this is the editing *session*
 * around it — everything the Android editor screen needs to be testable
 * without Compose.
 */
public enum class EditorPanel {
    NONE,
    TIMELINE,
    PRESETS,
    TEXT,
    AUDIO,
    STICKERS,
    EFFECTS,
    EXPORT,
    LAYERS,
}

public enum class ToolMode { SELECT, TRIM, SPLIT, DRAW, TEXT_EDIT }

public data class TimelineSelection(
    public val clipIds: Set<String> = emptySet(),
    public val primaryClipId: String? = null,
) {
    public val isEmpty: Boolean get() = clipIds.isEmpty()
    public val count: Int get() = clipIds.size
    public val isMulti: Boolean get() = clipIds.size > 1

    public fun select(
        clipId: String,
        additive: Boolean,
    ): TimelineSelection =
        if (additive) {
            if (clipId in clipIds) {
                val remaining = clipIds - clipId
                TimelineSelection(remaining, remaining.lastOrNull())
            } else {
                TimelineSelection(clipIds + clipId, clipId)
            }
        } else {
            TimelineSelection(setOf(clipId), clipId)
        }

    public fun clear(): TimelineSelection = TimelineSelection()

    public fun retainExisting(existingIds: Set<String>): TimelineSelection {
        val kept = clipIds intersect existingIds
        return TimelineSelection(
            kept,
            primaryClipId?.takeIf { it in kept } ?: kept.lastOrNull(),
        )
    }
}

/** One undoable step: inverse-patch description, not a full snapshot. */
public data class UndoEntry(
    public val label: String,
    public val atMs: EpochMs,
    public val documentVersion: Long,
    /** Serialised inverse patch produced by the document layer. */
    public val inversePatch: String,
    public val forwardPatch: String,
)

public class UndoStack(
    private val capacity: Int = 100,
) {
    private val undoEntries = ArrayDeque<UndoEntry>()
    private val redoEntries = ArrayDeque<UndoEntry>()

    public val canUndo: Boolean get() = undoEntries.isNotEmpty()
    public val canRedo: Boolean get() = redoEntries.isNotEmpty()
    public val undoLabel: String? get() = undoEntries.lastOrNull()?.label
    public val redoLabel: String? get() = redoEntries.lastOrNull()?.label
    public val depth: Int get() = undoEntries.size

    public fun push(entry: UndoEntry) {
        undoEntries.addLast(entry)
        while (undoEntries.size > capacity) undoEntries.removeFirst()
        redoEntries.clear()
    }

    public fun undo(): UndoEntry? {
        val entry = undoEntries.removeLastOrNull() ?: return null
        redoEntries.addLast(entry)
        return entry
    }

    public fun redo(): UndoEntry? {
        val entry = redoEntries.removeLastOrNull() ?: return null
        undoEntries.addLast(entry)
        return entry
    }

    public fun clear() {
        undoEntries.clear()
        redoEntries.clear()
    }
}

public enum class PlaybackState { STOPPED, PLAYING, PAUSED, BUFFERING, ENDED }

public data class PreviewState(
    public val playback: PlaybackState = PlaybackState.STOPPED,
    public val positionMs: Long = 0,
    public val durationMs: Long = 0,
    public val speed: Float = 1.0f,
    public val muted: Boolean = false,
    public val loop: Boolean = false,
    public val quality: PreviewQuality = PreviewQuality.AUTO,
) {
    public val progress: Progress
        get() =
            if (durationMs <= 0) {
                Progress.ZERO
            } else {
                Progress(positionMs.toDouble() / durationMs)
            }

    public fun seekTo(positionMs: Long): PreviewState = copy(positionMs = positionMs.coerceIn(0, maxOf(durationMs, 0)))

    public fun advance(deltaMs: Long): PreviewState {
        if (playback != PlaybackState.PLAYING) return this
        val next = positionMs + (deltaMs * speed).toLong()
        return when {
            durationMs <= 0 -> copy(positionMs = next)
            next >= durationMs && loop -> copy(positionMs = next % durationMs)
            next >= durationMs -> copy(positionMs = durationMs, playback = PlaybackState.ENDED)
            else -> copy(positionMs = next)
        }
    }

    public fun togglePlay(): PreviewState =
        copy(
            playback =
                when (playback) {
                    PlaybackState.PLAYING -> PlaybackState.PAUSED
                    PlaybackState.ENDED -> PlaybackState.PLAYING
                    else -> PlaybackState.PLAYING
                },
            positionMs = if (playback == PlaybackState.ENDED) 0 else positionMs,
        )
}

public enum class PreviewQuality { AUTO, LOW, MEDIUM, HIGH, FULL }

/** Picks preview resolution from device/network conditions. */
public fun previewQualityFor(
    conditions: DeviceConditions,
    quality: NetworkQuality,
    userPreference: PreviewQuality,
): PreviewQuality {
    if (userPreference != PreviewQuality.AUTO) return userPreference
    if (conditions.thermal.requiresPause) return PreviewQuality.LOW
    if (conditions.batteryLow) return PreviewQuality.LOW
    return when (quality) {
        NetworkQuality.OFFLINE, NetworkQuality.POOR -> PreviewQuality.LOW
        NetworkQuality.FAIR -> PreviewQuality.MEDIUM
        NetworkQuality.GOOD -> PreviewQuality.HIGH
        NetworkQuality.EXCELLENT -> PreviewQuality.FULL
    }
}

public data class EditorSessionState(
    public val projectId: ProjectId,
    public val videoId: VideoId,
    public val documentVersion: Long = 0,
    public val savedVersion: Long = 0,
    public val playheadMs: Long = 0,
    public val durationMs: Long = 0,
    public val selection: TimelineSelection = TimelineSelection(),
    public val panel: EditorPanel = EditorPanel.TIMELINE,
    public val tool: ToolMode = ToolMode.SELECT,
    public val preview: PreviewState = PreviewState(),
    public val zoomPxPerSecond: Float = 60f,
    public val snapEnabled: Boolean = true,
    public val lastEditAtMs: EpochMs? = null,
    public val saveInFlight: Boolean = false,
    public val lastSaveError: AppError? = null,
) {
    public val isDirty: Boolean get() = documentVersion != savedVersion
    public val canUndo: Boolean get() = documentVersion > 0

    public fun clampedPlayhead(): Long = playheadMs.coerceIn(0, maxOf(durationMs, 0))
}

public sealed interface EditorIntent {
    public data class DocumentChanged(
        public val newVersion: Long,
        public val durationMs: Long,
        public val atMs: EpochMs,
    ) : EditorIntent

    public data class PlayheadMoved(
        public val positionMs: Long,
    ) : EditorIntent

    public data class SelectClip(
        public val clipId: String,
        public val additive: Boolean = false,
    ) : EditorIntent

    public data object ClearSelection : EditorIntent

    public data class OpenPanel(
        public val panel: EditorPanel,
    ) : EditorIntent

    public data class SetTool(
        public val tool: ToolMode,
    ) : EditorIntent

    public data class SetZoom(
        public val pxPerSecond: Float,
    ) : EditorIntent

    public data class SetSnap(
        public val enabled: Boolean,
    ) : EditorIntent

    public data object TogglePlay : EditorIntent

    public data class PreviewTick(
        public val deltaMs: Long,
    ) : EditorIntent

    public data class SetSpeed(
        public val speed: Float,
    ) : EditorIntent

    public data object SaveStarted : EditorIntent

    public data class SaveSucceeded(
        public val savedVersion: Long,
    ) : EditorIntent

    public data class SaveFailed(
        public val error: AppError,
    ) : EditorIntent

    public data class ClipsChanged(
        public val existingClipIds: Set<String>,
    ) : EditorIntent
}

public sealed interface EditorEffect {
    public data class ScheduleAutosave(
        public val atMs: EpochMs,
    ) : EditorEffect

    public data class PersistSession(
        public val state: EditorSessionState,
    ) : EditorEffect

    public data class ShowError(
        public val error: AppError,
    ) : EditorEffect
}

/**
 * Editor reducer with autosave policy: debounce edits by [AUTOSAVE_DEBOUNCE_MS],
 * never run two saves concurrently, and keep the dirty flag honest when
 * edits land while a save is in flight.
 */
public class EditorReducer(
    private val autosaveEnabled: Boolean = true,
    private val autosaveDebounceMs: Long = AUTOSAVE_DEBOUNCE_MS,
) : Reducer<EditorSessionState, EditorIntent, EditorEffect> {
    override fun reduce(
        state: EditorSessionState,
        intent: EditorIntent,
    ): Reduction<EditorSessionState, EditorEffect> =
        when (intent) {
            is EditorIntent.DocumentChanged -> {
                val next =
                    state.copy(
                        documentVersion = intent.newVersion,
                        durationMs = intent.durationMs,
                        lastEditAtMs = intent.atMs,
                        preview = state.preview.copy(durationMs = intent.durationMs),
                    )
                val effects =
                    if (autosaveEnabled && !next.saveInFlight) {
                        listOf(EditorEffect.ScheduleAutosave(intent.atMs + autosaveDebounceMs))
                    } else {
                        emptyList()
                    }
                Reduction(next, effects)
            }

            is EditorIntent.PlayheadMoved ->
                Reduction(
                    state.copy(
                        playheadMs = intent.positionMs.coerceIn(0, maxOf(state.durationMs, 0)),
                        preview = state.preview.seekTo(intent.positionMs),
                    ),
                )

            is EditorIntent.SelectClip ->
                Reduction(
                    state.copy(selection = state.selection.select(intent.clipId, intent.additive)),
                )

            EditorIntent.ClearSelection ->
                Reduction(
                    state.copy(selection = state.selection.clear()),
                )

            is EditorIntent.OpenPanel ->
                Reduction(
                    state.copy(
                        panel =
                            if (state.panel == intent.panel && intent.panel != EditorPanel.TIMELINE) {
                                EditorPanel.TIMELINE
                            } else {
                                intent.panel
                            },
                    ),
                )

            is EditorIntent.SetTool -> Reduction(state.copy(tool = intent.tool))

            is EditorIntent.SetZoom ->
                Reduction(
                    state.copy(zoomPxPerSecond = intent.pxPerSecond.coerceIn(MIN_ZOOM, MAX_ZOOM)),
                )

            is EditorIntent.SetSnap -> Reduction(state.copy(snapEnabled = intent.enabled))

            EditorIntent.TogglePlay -> {
                val preview = state.preview.togglePlay()
                Reduction(state.copy(preview = preview, playheadMs = preview.positionMs))
            }

            is EditorIntent.PreviewTick -> {
                val preview = state.preview.advance(intent.deltaMs)
                Reduction(state.copy(preview = preview, playheadMs = preview.positionMs))
            }

            is EditorIntent.SetSpeed ->
                Reduction(
                    state.copy(
                        preview =
                            state.preview.copy(
                                speed = intent.speed.coerceIn(0.25f, 2.0f),
                            ),
                    ),
                )

            EditorIntent.SaveStarted ->
                Reduction(
                    state.copy(saveInFlight = true, lastSaveError = null),
                )

            is EditorIntent.SaveSucceeded -> {
                val next =
                    state.copy(
                        saveInFlight = false,
                        savedVersion = maxOf(state.savedVersion, intent.savedVersion),
                    )
                // Edits during the save mean another autosave is due.
                val effects =
                    if (autosaveEnabled && next.isDirty && next.lastEditAtMs != null) {
                        listOf(
                            EditorEffect.ScheduleAutosave(
                                next.lastEditAtMs + autosaveDebounceMs,
                            ),
                        )
                    } else {
                        emptyList()
                    }
                Reduction(next, effects)
            }

            is EditorIntent.SaveFailed ->
                Reduction(
                    state.copy(saveInFlight = false, lastSaveError = intent.error),
                    listOf(EditorEffect.ShowError(intent.error)),
                )

            is EditorIntent.ClipsChanged ->
                Reduction(
                    state.copy(selection = state.selection.retainExisting(intent.existingClipIds)),
                )
        }

    public companion object {
        public const val AUTOSAVE_DEBOUNCE_MS: Long = 2_000
        public const val MIN_ZOOM: Float = 8f
        public const val MAX_ZOOM: Float = 400f
    }
}

/** Snap points for the playhead/clip edges: markers, clip boundaries, beats. */
public data class SnapPoint(
    public val atMs: Long,
    public val kind: SnapKind,
)

public enum class SnapKind { CLIP_START, CLIP_END, MARKER, BEAT, PLAYHEAD, ZERO }

public fun snapPosition(
    positionMs: Long,
    snapPoints: List<SnapPoint>,
    thresholdMs: Long,
    enabled: Boolean,
): Long {
    if (!enabled || snapPoints.isEmpty()) return positionMs
    val nearest =
        snapPoints.minByOrNull { kotlin.math.abs(it.atMs - positionMs) }
            ?: return positionMs
    return if (kotlin.math.abs(nearest.atMs - positionMs) <= thresholdMs) {
        nearest.atMs
    } else {
        positionMs
    }
}

/** Frame-accurate timecode formatting for the editor ruler. */
public object Timecode {
    public fun format(
        positionMs: Long,
        fps: Int = 30,
    ): String {
        require(fps > 0) { "fps must be positive" }
        val totalSeconds = positionMs / 1_000
        val frames = (positionMs % 1_000) * fps / 1_000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d:%02d".format(hours, minutes, seconds, frames)
        } else {
            "%02d:%02d:%02d".format(minutes, seconds, frames)
        }
    }

    public fun formatShort(positionMs: Long): String {
        val totalSeconds = positionMs / 1_000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return "%d:%02d".format(minutes, seconds)
    }

    /** Parses `mm:ss`, `hh:mm:ss` or plain seconds; null when malformed. */
    public fun parse(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(':')
        if (parts.size > 3) return null
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        if (numbers.any { it < 0 }) return null
        val seconds =
            when (numbers.size) {
                1 -> numbers[0]
                2 -> numbers[0] * 60 + numbers[1]
                else -> numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
            }
        return seconds * 1_000
    }
}

/**
 * Keyboard shortcuts for tablets/foldables with keyboards, as data so the
 * help sheet and the handler share one source of truth.
 */
public data class Shortcut(
    public val keys: String,
    public val action: String,
    public val panel: EditorPanel? = null,
)

public val EDITOR_SHORTCUTS: List<Shortcut> =
    listOf(
        Shortcut("Space", "Play / pause"),
        Shortcut("Ctrl+Z", "Undo"),
        Shortcut("Ctrl+Shift+Z", "Redo"),
        Shortcut("Ctrl+S", "Save"),
        Shortcut("S", "Split at playhead"),
        Shortcut("Delete", "Delete selection"),
        Shortcut("← / →", "Move playhead 1 frame"),
        Shortcut("Shift+← / →", "Move playhead 1 second"),
        Shortcut("Home / End", "Go to start / end"),
        Shortcut("Ctrl++ / Ctrl+-", "Zoom timeline"),
        Shortcut("M", "Add marker"),
        Shortcut("Ctrl+E", "Export", EditorPanel.EXPORT),
    )
