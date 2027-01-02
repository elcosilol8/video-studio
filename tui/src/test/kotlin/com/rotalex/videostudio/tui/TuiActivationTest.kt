package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TuiActivationTest {
    private fun snapshotWith(
        actions: List<TuiAction>,
        jobs: List<TuiJob>,
    ): TuiSnapshot = tuiFixtureSnapshot().copy(actions = actions, jobs = jobs)

    private fun jobActionsSnapshot(jobs: List<TuiJob>): TuiSnapshot =
        snapshotWith(
            actions =
                listOf(
                    TuiAction("open-job", "Open selected job", true, "job selected in Jobs"),
                    TuiAction(
                        "cancel-job",
                        "Cancel selected job",
                        true,
                        "job selected in Jobs · asks to confirm",
                    ),
                ),
            jobs = jobs,
        )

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
            "Open selected job is unavailable: no jobs recorded",
            result.state.status,
        )
    }

    @Test
    fun `cancel asks to confirm the selected job not the first active one`() {
        val snapshot =
            jobActionsSnapshot(
                jobs =
                    listOf(
                        TuiJob("job-1", "running", "local"),
                        TuiJob("job-2", "queued", "colab"),
                        TuiJob("job-3", "running", "colab"),
                    ),
            )
        val state =
            TuiUiState(
                section = TuiSection.Actions,
                selected = 1,
                selectedJobId = "job-2",
            )

        val asked = activateAction(state, snapshot)

        assertEquals(TuiEffect.None, asked.effect)
        assertEquals("job-2", asked.state.pendingCancelJobId)
        assertTrue(asked.state.status!!.contains("Cancel job job-2 (queued)?"))
        assertTrue(asked.state.status.contains("y confirm"))

        val confirmed = handleCancelConfirmation(asked.state, "y")
        assertEquals(TuiEffect.Activate("cancel-job", "job-2"), confirmed.effect)
        assertNull(confirmed.state.pendingCancelJobId)
        assertEquals("Cancelling job job-2…", confirmed.state.status)
    }

    @Test
    fun `open acts on the selected job and plain actions carry no job id`() {
        val snapshot =
            jobActionsSnapshot(
                jobs =
                    listOf(
                        TuiJob("job-1", "running", "local"),
                        TuiJob("job-2", "done", "colab"),
                    ),
            )
        val open =
            activateAction(
                TuiUiState(section = TuiSection.Actions, selectedJobId = "job-2"),
                snapshot,
            )
        assertEquals(TuiEffect.Activate("open-job", "job-2"), open.effect)
        assertEquals("Running Open selected job…", open.state.status)

        val board =
            activateAction(
                TuiUiState(section = TuiSection.Actions, selected = 0),
                tuiFixtureSnapshot(),
            )
        assertEquals(TuiEffect.Activate("board", null), board.effect)
        assertEquals("Running View board…", board.state.status)
    }

    @Test
    fun `job actions without a Jobs selection refuse instead of picking a job`() {
        val snapshot =
            jobActionsSnapshot(
                jobs = listOf(TuiJob("job-1", "running", "local")),
            )
        val state = TuiUiState(section = TuiSection.Actions)

        val cancel = activateAction(state.copy(selected = 1), snapshot)
        assertEquals(TuiEffect.None, cancel.effect)
        assertNull(cancel.state.pendingCancelJobId)
        assertTrue(cancel.state.status!!.contains("Select a job in Jobs first"))

        val open = activateAction(state, snapshot)
        assertEquals(TuiEffect.None, open.effect)
        assertTrue(open.state.status!!.contains("Select a job in Jobs first"))
    }

    @Test
    fun `cancel refuses a terminal or stale selection without retargeting`() {
        val snapshot =
            jobActionsSnapshot(
                jobs =
                    listOf(
                        TuiJob("job-1", "running", "local"),
                        TuiJob("job-2", "DONE", "colab"),
                    ),
            )
        val terminal =
            activateAction(
                TuiUiState(
                    section = TuiSection.Actions,
                    selected = 1,
                    selectedJobId = "job-2",
                ),
                snapshot,
            )
        assertEquals(TuiEffect.None, terminal.effect)
        assertNull(terminal.state.pendingCancelJobId)
        assertEquals(
            "Job job-2 is already DONE — nothing to cancel",
            terminal.state.status,
        )

        val stale =
            activateAction(
                TuiUiState(
                    section = TuiSection.Actions,
                    selected = 1,
                    selectedJobId = "gone",
                ),
                snapshot,
            )
        assertEquals(TuiEffect.None, stale.effect)
        assertNull(stale.state.pendingCancelJobId)
        assertTrue(stale.state.status!!.contains("gone is no longer listed"))
    }

    @Test
    fun `only y confirms a pending cancel and n or escape abort it`() {
        val pending =
            TuiUiState(
                section = TuiSection.Actions,
                selectedJobId = "job-2",
                pendingCancelJobId = "job-2",
            )

        for (key in listOf("n", "N", "Escape")) {
            val aborted = handleCancelConfirmation(pending, key)
            assertEquals(TuiEffect.None, aborted.effect, key)
            assertNull(aborted.state.pendingCancelJobId, key)
            assertEquals("Kept job job-2 — cancel aborted", aborted.state.status, key)
        }

        for (key in listOf("Enter", "q", "ArrowDown", "x", "5")) {
            val waiting = handleCancelConfirmation(pending, key)
            assertEquals(TuiEffect.None, waiting.effect, key)
            assertEquals("job-2", waiting.state.pendingCancelJobId, key)
            assertTrue(waiting.state.status!!.contains("y confirm"), key)
        }

        val confirmed = handleCancelConfirmation(pending, "Y")
        assertEquals(TuiEffect.Activate("cancel-job", "job-2"), confirmed.effect)

        val idle = handleCancelConfirmation(TuiUiState(), "y")
        assertEquals(TuiEffect.None, idle.effect)
        assertNull(idle.state.pendingCancelJobId)
    }

    @Test
    fun `requesting cancel from Jobs targets the cursor job`() {
        val snapshot = tuiFixtureSnapshot()
        val asked =
            requestJobCancel(
                TuiUiState(section = TuiSection.Jobs, selected = 0),
                snapshot,
            )
        assertEquals(TuiEffect.None, asked.effect)
        assertEquals("job-1", asked.state.pendingCancelJobId)
        assertEquals("job-1", asked.state.selectedJobId)

        val terminal =
            requestJobCancel(
                TuiUiState(section = TuiSection.Jobs, selected = 1),
                snapshot,
            )
        assertEquals(TuiEffect.None, terminal.effect)
        assertNull(terminal.state.pendingCancelJobId)
        assertTrue(terminal.state.status!!.contains("already done"))

        val empty =
            requestJobCancel(
                TuiUiState(section = TuiSection.Jobs),
                snapshot.copy(jobs = emptyList()),
            )
        assertEquals(TuiEffect.None, empty.effect)
        assertEquals("No job selected", empty.state.status)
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
        assertEquals("job-2", opened.state.selectedJobId)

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
