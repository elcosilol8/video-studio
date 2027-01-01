package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TuiActivationTest {
    private fun snapshotWith(
        actions: List<TuiAction>,
        jobs: List<TuiJob>,
    ): TuiSnapshot = tuiFixtureSnapshot().copy(actions = actions, jobs = jobs)

    @Test
    fun `activating without a selected action only reports it`() {
        val empty = snapshotWith(actions = emptyList(), jobs = emptyList())
        val noActions = activateAction(TuiUiState(section = TuiSection.Actions), empty)
        assertEquals(TuiEffect.None, noActions.effect)
        assertEquals("No action selected", noActions.state.status)

        val outOfRange =
            activateAction(
                TuiUiState(section = TuiSection.Actions, selected = 9),
                tuiFixtureSnapshot(),
            )
        assertEquals(TuiEffect.None, outOfRange.effect)
        assertEquals("No action selected", outOfRange.state.status)
    }

    @Test
    fun `disabled action reports its detail and requests no effect`() {
        val result =
            activateAction(
                TuiUiState(section = TuiSection.Actions, selected = 2),
                tuiFixtureSnapshot(),
            )

        assertEquals(TuiEffect.None, result.effect)
        assertEquals(
            "Open job is unavailable: no jobs recorded",
            result.state.status,
        )
    }

    @Test
    fun `job actions pick the first non terminal job case insensitively`() {
        val snapshot =
            snapshotWith(
                actions =
                    listOf(
                        TuiAction("open-job", "Open job", true, "job-3"),
                        TuiAction("cancel-job", "Cancel job", true, "job-3"),
                    ),
                jobs =
                    listOf(
                        TuiJob("job-1", "DONE", "local"),
                        TuiJob("job-2", "Failed", "local"),
                        TuiJob("job-3", "queued", "colab"),
                        TuiJob("job-4", "running", "colab"),
                    ),
            )
        val state = TuiUiState(section = TuiSection.Actions)

        val open = activateAction(state, snapshot)
        assertEquals(TuiEffect.Activate("open-job", "job-3"), open.effect)
        assertEquals("Running Open job…", open.state.status)

        val cancel = activateAction(state.copy(selected = 1), snapshot)
        assertEquals(TuiEffect.Activate("cancel-job", "job-3"), cancel.effect)
        assertEquals("Running Cancel job…", cancel.state.status)
    }

    @Test
    fun `job actions fall back to the first job when every job is terminal`() {
        val snapshot =
            snapshotWith(
                actions = listOf(TuiAction("open-job", "Open job", true, "job-1")),
                jobs =
                    listOf(
                        TuiJob("job-1", "cancelled", "local"),
                        TuiJob("job-2", "canceled", "local"),
                    ),
            )

        val result = activateAction(TuiUiState(section = TuiSection.Actions), snapshot)

        assertEquals(TuiEffect.Activate("open-job", "job-1"), result.effect)
    }

    @Test
    fun `job action without jobs and plain actions carry no job id`() {
        val noJobs =
            snapshotWith(
                actions = listOf(TuiAction("cancel-job", "Cancel job", true, "none")),
                jobs = emptyList(),
            )
        val cancel = activateAction(TuiUiState(section = TuiSection.Actions), noJobs)
        assertEquals(TuiEffect.Activate("cancel-job", null), cancel.effect)

        val board =
            activateAction(
                TuiUiState(section = TuiSection.Actions, selected = 0),
                tuiFixtureSnapshot(),
            )
        assertEquals(TuiEffect.Activate("board", null), board.effect)
        assertEquals("Running View board…", board.state.status)
    }

    @Test
    fun `activating a job row opens that job or reports the empty list`() {
        val opened =
            activateJob(
                TuiUiState(section = TuiSection.Jobs, selected = 1),
                tuiFixtureSnapshot(),
            )
        assertEquals(TuiEffect.Activate("open-job", "job-2"), opened.effect)
        assertEquals("Opening job job-2…", opened.state.status)

        val empty =
            activateJob(
                TuiUiState(section = TuiSection.Jobs),
                tuiFixtureSnapshot().copy(jobs = emptyList()),
            )
        assertEquals(TuiEffect.None, empty.effect)
        assertEquals("No job selected", empty.state.status)
        assertNull(empty.state.detail)
    }
}
