package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationsTest {
    private fun decide(
        spec: NotificationSpec,
        permission: NotificationPermission = NotificationPermission.GRANTED,
        prefs: NotificationPreferences = NotificationPreferences(),
        minuteOfDay: Int = 12 * 60,
        foreground: Boolean = false,
        dedup: Map<String, Long> = emptyMap(),
        nowMs: Long = Fixtures.NOW,
    ): NotificationDecision =
        decideNotification(
            spec,
            permission,
            prefs,
            minuteOfDay,
            foreground,
            dedup,
            nowMs,
        )

    @Test
    fun `permission denied keeps notification in inbox only`() {
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        val decision = decide(spec, permission = NotificationPermission.DENIED_PERMANENT)
        assertTrue(decision is NotificationDecision.InboxOnly)
        val granted = decide(spec)
        assertTrue(granted is NotificationDecision.Post)
    }

    @Test
    fun `disabled channel and kind are inbox only`() {
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        val prefs = NotificationPreferences(renderDoneEnabled = false)
        assertTrue(decide(spec, prefs = prefs) is NotificationDecision.InboxOnly)
        val noChannel =
            NotificationPreferences(
                enabledChannels =
                    NotificationChannelId.entries.toSet() -
                        NotificationChannelId.RENDER_DONE,
            )
        assertTrue(decide(spec, prefs = noChannel) is NotificationDecision.InboxOnly)
    }

    @Test
    fun `dedup window suppresses repeats`() {
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        val dedup = mapOf("render-done:job-1" to Fixtures.NOW - 10_000)
        assertTrue(decide(spec, dedup = dedup) is NotificationDecision.Suppressed)
        val old = mapOf("render-done:job-1" to Fixtures.NOW - 120_000)
        assertTrue(decide(spec, dedup = old) is NotificationDecision.Post)
    }

    @Test
    fun `quiet hours downgrade to silent except urgent`() {
        val prefs = NotificationPreferences(quietHours = QuietHours.of(22, 7))
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        val atNight = decide(spec, prefs = prefs, minuteOfDay = 23 * 60)
        assertTrue(atNight is NotificationDecision.PostSilently)
        val atNoon = decide(spec, prefs = prefs, minuteOfDay = 12 * 60)
        assertTrue(atNoon is NotificationDecision.Post)
        val urgent = spec.copy(importance = Importance.HIGH)
        assertTrue(
            decide(urgent, prefs = prefs, minuteOfDay = 23 * 60)
                is NotificationDecision.Post,
        )
    }

    @Test
    fun `quiet hours wrap past midnight`() {
        val quiet = QuietHours.of(22, 7)
        assertTrue(quiet.contains(23 * 60))
        assertTrue(quiet.contains(3 * 60))
        assertFalse(quiet.contains(12 * 60))
        assertFalse(quiet.contains(7 * 60))
        val daytime = QuietHours.of(9, 17)
        assertTrue(daytime.contains(12 * 60))
        assertFalse(daytime.contains(18 * 60))
    }

    @Test
    fun `foreground suppresses render done shade notification`() {
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        assertTrue(decide(spec, foreground = true) is NotificationDecision.InboxOnly)
    }

    @Test
    fun `notification ids are stable per entity`() {
        assertEquals(
            NotificationIds.forRender(Fixtures.jobId),
            NotificationIds.forRender(Fixtures.jobId),
        )
        assertTrue(
            NotificationIds.forRender(Fixtures.jobId) !=
                NotificationIds.forRender(Fixtures.jobId2),
        )
    }

    @Test
    fun `reducer posts to shade and inbox, progress skips inbox`() {
        var state = NotificationState(permission = NotificationPermission.GRANTED)
        val spec = NotificationFactory.renderCompleted(Fixtures.job(), Fixtures.NOW)
        var reduction =
            NotificationReducer.reduce(
                state,
                NotificationIntent.Post(spec, 12 * 60, false, Fixtures.NOW, Fixtures.accountId),
            )
        state = reduction.state
        assertEquals(1, state.unreadCount)
        assertTrue(reduction.effects.any { it is NotificationEffect.PostToShade })

        val progress =
            NotificationFactory.renderProgress(
                RenderSummary(1, 0, Progress(0.5), "Rendering"),
                Fixtures.NOW,
            )
        reduction =
            NotificationReducer.reduce(
                state,
                NotificationIntent.Post(progress, 12 * 60, false, Fixtures.NOW),
            )
        state = reduction.state
        assertEquals(1, state.inbox.size) // progress did not add an inbox item

        state = NotificationReducer.reduce(state, NotificationIntent.MarkAllRead).state
        assertEquals(0, state.unreadCount)
        state = NotificationReducer.reduce(state, NotificationIntent.ClearRead).state
        assertTrue(state.inbox.isEmpty())
    }

    @Test
    fun `permission prompt policy is contextual and capped`() {
        var policy = PermissionPromptPolicy()
        assertFalse(policy.shouldAsk(NotificationPermission.NOT_ASKED, Fixtures.NOW))
        policy = policy.copy(firstRenderQueued = true)
        assertTrue(policy.shouldAsk(NotificationPermission.NOT_ASKED, Fixtures.NOW))
        policy = policy.onAsked(Fixtures.NOW)
        assertFalse(
            policy.shouldAsk(
                NotificationPermission.DENIED_CAN_ASK,
                Fixtures.NOW + 86_400_000,
            ),
        )
        assertTrue(
            policy.shouldAsk(
                NotificationPermission.DENIED_CAN_ASK,
                Fixtures.NOW + 8L * 86_400_000,
            ),
        )
        assertFalse(policy.shouldAsk(NotificationPermission.GRANTED, Fixtures.NOW))
    }
}

class EditorSessionTest {
    private fun session(): EditorSessionState =
        EditorSessionState(
            projectId = Fixtures.projectId,
            videoId = Fixtures.videoId,
            durationMs = 60_000,
            preview = PreviewState(durationMs = 60_000),
        )

    @Test
    fun `selection single additive and retain`() {
        var selection = TimelineSelection().select("clip-1", additive = false)
        assertEquals(setOf("clip-1"), selection.clipIds)
        selection = selection.select("clip-2", additive = true)
        assertTrue(selection.isMulti)
        assertEquals("clip-2", selection.primaryClipId)
        selection = selection.select("clip-2", additive = true) // toggle off
        assertEquals(setOf("clip-1"), selection.clipIds)
        selection = selection.retainExisting(setOf("clip-9"))
        assertTrue(selection.isEmpty)
    }

    @Test
    fun `undo stack push undo redo and redo invalidation`() {
        val stack = UndoStack(capacity = 3)

        fun entry(label: String) = UndoEntry(label, Fixtures.NOW, 1, "inv", "fwd")
        stack.push(entry("a"))
        stack.push(entry("b"))
        assertEquals("b", stack.undoLabel)
        assertEquals("b", stack.undo()?.label)
        assertTrue(stack.canRedo)
        assertEquals("b", stack.redo()?.label)
        stack.undo()
        stack.push(entry("c")) // new edit clears redo
        assertFalse(stack.canRedo)
        repeat(5) { stack.push(entry("x$it")) }
        assertEquals(3, stack.depth)
    }

    @Test
    fun `preview playback advance loop and end`() {
        var preview =
            PreviewState(
                playback = PlaybackState.PLAYING,
                positionMs = 59_000,
                durationMs = 60_000,
            )
        preview = preview.advance(2_000)
        assertEquals(PlaybackState.ENDED, preview.playback)
        assertEquals(60_000, preview.positionMs)
        preview = preview.togglePlay()
        assertEquals(PlaybackState.PLAYING, preview.playback)
        assertEquals(0, preview.positionMs)

        val looping =
            PreviewState(
                playback = PlaybackState.PLAYING,
                positionMs = 59_000,
                durationMs = 60_000,
                loop = true,
            ).advance(2_000)
        assertEquals(1_000, looping.positionMs)

        val paused = PreviewState(playback = PlaybackState.PAUSED, durationMs = 60_000)
        assertEquals(0, paused.advance(5_000).positionMs)
    }

    @Test
    fun `autosave debounce and dirty tracking`() {
        val reducer = EditorReducer(autosaveEnabled = true)
        var reduction =
            reducer.reduce(
                session(),
                EditorIntent.DocumentChanged(newVersion = 1, durationMs = 60_000, atMs = Fixtures.NOW),
            )
        assertTrue(reduction.state.isDirty)
        val scheduled =
            reduction.effects
                .filterIsInstance<EditorEffect.ScheduleAutosave>()
                .first()
        assertEquals(Fixtures.NOW + EditorReducer.AUTOSAVE_DEBOUNCE_MS, scheduled.atMs)

        var state = reducer.reduce(reduction.state, EditorIntent.SaveStarted).state
        // Edit lands while saving.
        state =
            reducer
                .reduce(
                    state,
                    EditorIntent.DocumentChanged(2, 61_000, Fixtures.NOW + 1_000),
                ).state
        reduction = reducer.reduce(state, EditorIntent.SaveSucceeded(savedVersion = 1))
        assertTrue(reduction.state.isDirty) // version 2 not saved yet
        assertTrue(
            reduction.effects.any { it is EditorEffect.ScheduleAutosave },
        )
        state = reducer.reduce(reduction.state, EditorIntent.SaveSucceeded(2)).state
        assertFalse(state.isDirty)
    }

    @Test
    fun `playhead clamps and zoom clamps`() {
        val reducer = EditorReducer()
        var state =
            reducer
                .reduce(
                    session(),
                    EditorIntent.PlayheadMoved(999_999),
                ).state
        assertEquals(60_000, state.playheadMs)
        state = reducer.reduce(state, EditorIntent.SetZoom(10_000f)).state
        assertEquals(EditorReducer.MAX_ZOOM, state.zoomPxPerSecond)
    }

    @Test
    fun `panel toggle returns to timeline`() {
        val reducer = EditorReducer()
        var state =
            reducer
                .reduce(
                    session(),
                    EditorIntent.OpenPanel(EditorPanel.TEXT),
                ).state
        assertEquals(EditorPanel.TEXT, state.panel)
        state = reducer.reduce(state, EditorIntent.OpenPanel(EditorPanel.TEXT)).state
        assertEquals(EditorPanel.TIMELINE, state.panel)
    }

    @Test
    fun `snap position honours threshold and toggle`() {
        val points =
            listOf(
                SnapPoint(10_000, SnapKind.CLIP_START),
                SnapPoint(20_000, SnapKind.MARKER),
            )
        assertEquals(10_000, snapPosition(10_200, points, thresholdMs = 500, enabled = true))
        assertEquals(12_000, snapPosition(12_000, points, thresholdMs = 500, enabled = true))
        assertEquals(10_200, snapPosition(10_200, points, thresholdMs = 500, enabled = false))
    }

    @Test
    fun `timecode format and parse`() {
        assertEquals("01:05:15", Timecode.format(65_500, fps = 30))
        assertEquals("1:05", Timecode.formatShort(65_000))
        assertEquals(65_000, Timecode.parse("1:05"))
        assertEquals(3_725_000, Timecode.parse("1:02:05"))
        assertEquals(null, Timecode.parse("abc"))
        assertEquals(null, Timecode.parse("1:2:3:4"))
    }

    @Test
    fun `preview quality adapts to conditions`() {
        val good = DeviceConditions(batteryPercent = 90, charging = true)
        assertEquals(
            PreviewQuality.FULL,
            previewQualityFor(good, NetworkQuality.EXCELLENT, PreviewQuality.AUTO),
        )
        assertEquals(
            PreviewQuality.LOW,
            previewQualityFor(
                good.copy(thermal = ThermalState.SEVERE),
                NetworkQuality.EXCELLENT,
                PreviewQuality.AUTO,
            ),
        )
        assertEquals(
            PreviewQuality.HIGH,
            previewQualityFor(good, NetworkQuality.POOR, PreviewQuality.HIGH),
        )
    }
}
