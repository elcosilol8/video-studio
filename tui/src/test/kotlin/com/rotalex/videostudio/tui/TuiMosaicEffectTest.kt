package com.rotalex.videostudio.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TuiMosaicEffectTest {
    /** Counting host callbacks so tests prove which effects touch the outside. */
    private class Host(
        var refreshed: TuiSnapshot = tuiFixtureSnapshot().copy(workspaceRoot = "/new"),
        var outcome: TuiActionResult =
            TuiActionResult(actionId = "board", ok = true, message = "Board shown"),
        var probed: TuiConnection = tuiFixtureConnection(connected = true),
    ) {
        var refreshCalls = 0
        var activateCalls = mutableListOf<Pair<String, String?>>()
        var reconnectCalls = mutableListOf<Pair<String, String?>>()
        var listedProjects: List<TuiProject> = tuiFixtureSnapshot().projects
        var listCalls = 0
        var createCalls = mutableListOf<Pair<String, String>>()
        var createOutcome: TuiProjectCreateOutcome =
            TuiProjectCreateOutcome(
                result =
                    TuiActionResult(
                        actionId = "create-project",
                        ok = true,
                        message = "Project created: fresh · Fresh",
                    ),
                projectId = "fresh",
            )

        fun apply(
            host: TuiHostState,
            effect: TuiEffect,
        ): TuiHostState =
            applyTuiEffect(
                host = host,
                effect = effect,
                callbacks =
                    TuiHostCallbacks(
                        onRefresh = {
                            refreshCalls++
                            refreshed
                        },
                        onActivate = { actionId, jobId ->
                            activateCalls += actionId to jobId
                            outcome
                        },
                        onReconnect = { serverUrl, token ->
                            reconnectCalls += serverUrl to token
                            probed
                        },
                        onListProjects = {
                            listCalls++
                            listedProjects
                        },
                        onCreateProject = { _, name, account ->
                            createCalls += name to account
                            createOutcome
                        },
                    ),
            )
    }

    private fun hostState(
        connection: TuiConnection? = tuiFixtureConnection(connected = true),
        state: TuiUiState = TuiUiState(),
    ): TuiHostState =
        TuiHostState(
            snapshot = tuiFixtureSnapshot(),
            connection = connection,
            state = state,
        )

    @Test
    fun `none effect returns the host untouched and calls nothing`() {
        val host = Host()
        val before = hostState()

        val after = host.apply(before, TuiEffect.None)

        assertSame(before, after)
        assertEquals(0, host.refreshCalls)
        assertTrue(host.activateCalls.isEmpty())
        assertTrue(host.reconnectCalls.isEmpty())
    }

    @Test
    fun `refresh in local mode reloads the snapshot without probing`() {
        val host = Host()
        val before = hostState(connection = null)

        val after = host.apply(before, TuiEffect.Refresh)

        assertEquals("/new", after.snapshot.workspaceRoot)
        assertNull(after.connection)
        assertEquals("Refreshed", after.state.status)
        assertEquals(1, host.refreshCalls)
        assertTrue(host.reconnectCalls.isEmpty())
    }

    @Test
    fun `refresh re-probes the current server and keeps a live connection`() {
        val host = Host()
        val before = hostState()

        val after = host.apply(before, TuiEffect.Refresh)

        assertEquals(
            listOf<Pair<String, String?>>("http://127.0.0.1:8080" to "secret-token"),
            host.reconnectCalls,
        )
        assertEquals(host.probed, after.connection)
        assertEquals("/new", after.snapshot.workspaceRoot)
        assertEquals("Refreshed", after.state.status)
    }

    @Test
    fun `refresh that loses the server surfaces the probe message`() {
        val host =
            Host(
                probed =
                    tuiFixtureConnection(connected = false).copy(
                        message = "Server unreachable. Start it with: video-studio serve",
                    ),
            )

        val after = host.apply(hostState(), TuiEffect.Refresh)

        assertEquals(host.probed, after.connection)
        assertEquals(
            "Server unreachable. Start it with: video-studio serve",
            after.state.status,
        )
        assertEquals("/new", after.snapshot.workspaceRoot)
    }

    @Test
    fun `activate runs the action refreshes and shows message and detail`() {
        val host =
            Host(
                outcome =
                    TuiActionResult(
                        actionId = "open-job",
                        ok = true,
                        message = "job-1  running  local",
                        detail = "frame 10",
                    ),
            )
        val before = hostState(state = TuiUiState(status = "Running Open selected job…"))

        val after = host.apply(before, TuiEffect.Activate("open-job", "job-1"))

        assertEquals(listOf<Pair<String, String?>>("open-job" to "job-1"), host.activateCalls)
        assertEquals(1, host.refreshCalls)
        assertEquals("/new", after.snapshot.workspaceRoot)
        assertEquals(before.connection, after.connection)
        assertEquals("job-1  running  local", after.state.status)
        assertEquals("frame 10", after.state.detail)
    }

    @Test
    fun `activate with a blank detail clears any previous detail`() {
        val host =
            Host(
                outcome =
                    TuiActionResult(
                        actionId = "board",
                        ok = false,
                        message = "board: boom",
                        detail = "   ",
                    ),
            )
        val before = hostState(state = TuiUiState(detail = "old detail"))

        val after = host.apply(before, TuiEffect.Activate("board"))

        assertEquals(listOf<Pair<String, String?>>("board" to null), host.activateCalls)
        assertEquals("board: boom", after.state.status)
        assertNull(after.state.detail)
    }

    @Test
    fun `reconnect success refreshes and adopts the probed coordinates`() {
        val probed =
            TuiConnection(
                serverUrl = "http://192.168.1.20:8080",
                token = "new-token",
                connected = true,
                message = "Connected",
            )
        val host = Host(probed = probed)
        val before =
            hostState(
                connection = tuiFixtureConnection(connected = false),
                state =
                    TuiUiState(
                        serverDraft = "http://192.168.1.20:8080",
                        tokenDraft = "new-token",
                        status = "Connecting…",
                    ),
            )

        val after =
            host.apply(
                before,
                TuiEffect.Reconnect("http://192.168.1.20:8080", "new-token"),
            )

        assertEquals(
            listOf<Pair<String, String?>>("http://192.168.1.20:8080" to "new-token"),
            host.reconnectCalls,
        )
        assertEquals(1, host.refreshCalls)
        assertEquals("/new", after.snapshot.workspaceRoot)
        assertEquals(probed, after.connection)
        assertEquals("Connected", after.state.status)
        assertEquals("http://192.168.1.20:8080", after.state.serverDraft)
        assertEquals("new-token", after.state.tokenDraft)
    }

    @Test
    fun `reconnect failure keeps the snapshot and does not refresh`() {
        val probed =
            TuiConnection(
                serverUrl = "http://127.0.0.1:9999",
                token = null,
                connected = false,
                message = "Token rejected. Press c and enter the token printed by serve.",
            )
        val host = Host(probed = probed)
        val before =
            hostState(
                connection = tuiFixtureConnection(connected = false),
                state = TuiUiState(serverDraft = "http://127.0.0.1:9999", tokenDraft = "x"),
            )

        val after =
            host.apply(before, TuiEffect.Reconnect("http://127.0.0.1:9999", null))

        assertEquals(0, host.refreshCalls)
        assertSame(before.snapshot, after.snapshot)
        assertEquals(probed, after.connection)
        assertTrue(after.state.status!!.contains("Token rejected"))
        assertEquals("http://127.0.0.1:9999", after.state.serverDraft)
        assertEquals("", after.state.tokenDraft)
    }

    @Test
    fun `confirmed cancel reaches the host with the selected job id`() {
        val host =
            Host(
                outcome =
                    TuiActionResult(
                        actionId = "cancel-job",
                        ok = true,
                        message = "job job-2: cancelled",
                    ),
            )
        val before =
            hostState(
                state =
                    TuiUiState(
                        section = TuiSection.Actions,
                        selectedJobId = "job-2",
                        status = "Cancelling job job-2…",
                    ),
            )

        val after = host.apply(before, TuiEffect.Activate("cancel-job", "job-2"))

        assertEquals(
            listOf<Pair<String, String?>>("cancel-job" to "job-2"),
            host.activateCalls,
        )
        assertEquals("job job-2: cancelled", after.state.status)
        assertEquals("job-2", after.state.selectedJobId)
        assertNull(after.state.pendingCancelJobId)
    }
}
