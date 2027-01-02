package com.rotalex.videostudio.tui

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TuiProjectsTest {
    private fun key(
        state: TuiUiState,
        key: String,
        snapshot: TuiSnapshot = tuiFixtureSnapshot(),
        localMode: Boolean = false,
    ): TuiKeyResult =
        handleTuiKey(
            state = state,
            snapshot = snapshot,
            connected = true,
            event = TuiKeyEvent(key),
            localMode = localMode,
        )

    private fun type(
        state: TuiUiState,
        text: String,
    ): TuiUiState = text.fold(state) { current, char -> key(current, char.toString()).state }

    @Test
    fun `n opens the create form only in Projects and prefills the first account`() {
        val elsewhere = key(TuiUiState(section = TuiSection.Jobs), "n")
        assertEquals(TuiEffect.None, elsewhere.effect)
        assertNull(elsewhere.state.creatingProject)

        val opened = key(TuiUiState(section = TuiSection.Projects), "n")
        assertEquals(TuiProjectField.Name, opened.state.creatingProject)
        assertEquals("", opened.state.projectNameDraft)
        assertEquals("a1", opened.state.projectAccountDraft)
    }

    @Test
    fun `n in local mode refuses instead of pretending to create offline`() {
        val result =
            key(TuiUiState(section = TuiSection.Projects), "n", localMode = true)

        assertEquals(TuiEffect.None, result.effect)
        assertNull(result.state.creatingProject)
        assertTrue(result.state.status!!.contains("--local"), result.state.status)
    }

    @Test
    fun `form typing validation and submit produce the create effect`() {
        var state = key(TuiUiState(section = TuiSection.Projects), "n").state

        val blankName = key(state, "Enter")
        assertEquals(TuiProjectField.Name, blankName.state.creatingProject)
        assertEquals("Project name is required", blankName.state.status)

        state = type(state, "Fresh Reel")
        state = key(state, "Backspace").state
        assertEquals("Fresh Ree", state.projectNameDraft)
        state = type(state, "l")
        state = key(state, "Enter").state
        assertEquals(TuiProjectField.Account, state.creatingProject)
        assertEquals("a1", state.projectAccountDraft)

        state = key(state, "Tab").state
        assertEquals(TuiProjectField.Name, state.creatingProject)
        state = key(state, "Tab").state

        val submitted = key(state, "Enter")
        assertNull(submitted.state.creatingProject)
        assertEquals(
            TuiEffect.CreateProject(name = "Fresh Reel", account = "a1"),
            submitted.effect,
        )
    }

    @Test
    fun `form requires an account and escape cancels without an effect`() {
        var state =
            TuiUiState(
                section = TuiSection.Projects,
                creatingProject = TuiProjectField.Account,
                projectNameDraft = "Fresh",
                projectAccountDraft = "  ",
            )
        val blankAccount = key(state, "Enter")
        assertEquals(TuiEffect.None, blankAccount.effect)
        assertEquals("Account is required", blankAccount.state.status)

        state = type(state.copy(projectAccountDraft = ""), "a2")
        val cancelled = key(state, "Escape")
        assertEquals(TuiEffect.None, cancelled.effect)
        assertNull(cancelled.state.creatingProject)
        assertEquals("Create project cancelled", cancelled.state.status)
    }

    @Test
    fun `enter on a project shows its detail and empty projects hint at n`() {
        val detail = key(TuiUiState(section = TuiSection.Projects, selected = 1), "Enter")
        assertEquals("launch · Launch · account a2 · 0 cues", detail.state.detail)

        val empty =
            key(
                TuiUiState(section = TuiSection.Projects),
                "Enter",
                snapshot = tuiFixtureSnapshot().copy(projects = emptyList()),
            )
        assertEquals("No project selected — n creates one", empty.state.status)
    }

    @Test
    fun `project lines distinguish local empty and populated states`() {
        val snapshot = tuiFixtureSnapshot()
        val state = TuiUiState(section = TuiSection.Projects, selected = 1)

        val connected =
            tuiInteractiveLines(snapshot, state, tuiFixtureConnection(connected = true))
        assertTrue(
            connected.contains("> launch  Launch  account=a2  cues=0"),
            connected.toString(),
        )
        assertFalse(connected.any { it.contains("secret-token") }, connected.toString())

        val local = tuiInteractiveLines(snapshot, state, connection = null)
        assertTrue(
            local.any { it.contains("restart without --local") },
            local.toString(),
        )

        val empty =
            tuiInteractiveLines(
                snapshot.copy(projects = emptyList()),
                TuiUiState(section = TuiSection.Projects),
                tuiFixtureConnection(connected = true),
            )
        assertTrue(
            empty.contains("  (no projects yet — press n to create one)"),
            empty.toString(),
        )

        val form =
            tuiInteractiveLines(
                snapshot,
                TuiUiState(
                    section = TuiSection.Projects,
                    creatingProject = TuiProjectField.Account,
                    projectNameDraft = "Fresh",
                    projectAccountDraft = "a1",
                ),
                tuiFixtureConnection(connected = true),
            )
        assertTrue(form.contains("Create project"), form.toString())
        assertTrue(form.contains("  Name:    Fresh"), form.toString())
        assertTrue(form.contains("> Account: a1"), form.toString())
    }

    @Test
    fun `create effect success refreshes projects and selects the new row`() {
        val hostState =
            TuiHostState(
                snapshot = tuiFixtureSnapshot(),
                connection = tuiFixtureConnection(connected = true),
                state = TuiUiState(section = TuiSection.Projects),
            )
        val created = TuiProject("fresh", "Fresh", "a1")

        val after =
            applyTuiEffect(
                host = hostState,
                effect = TuiEffect.CreateProject("Fresh", "a1"),
                callbacks =
                    TuiHostCallbacks(
                        onRefresh = { tuiFixtureSnapshot().copy(projects = emptyList()) },
                        onActivate = { _, _ -> error("unused") },
                        onReconnect = { _, _ -> error("unused") },
                        onListProjects = { tuiFixtureSnapshot().projects + created },
                        onCreateProject = { _, name, account ->
                            assertEquals("Fresh" to "a1", name to account)
                            TuiProjectCreateOutcome(
                                result =
                                    TuiActionResult(
                                        actionId = "create-project",
                                        ok = true,
                                        message = "Project created: fresh · Fresh",
                                        detail = "account a1",
                                    ),
                                projectId = "fresh",
                            )
                        },
                    ),
            )

        assertEquals("Project created: fresh · Fresh", after.state.status)
        assertEquals(2, after.state.selected)
        assertEquals(created, after.snapshot.projects[after.state.selected])
    }

    @Test
    fun `create effect failure reopens the form with drafts and server message`() {
        val hostState =
            TuiHostState(
                snapshot = tuiFixtureSnapshot(),
                connection = tuiFixtureConnection(connected = true),
                state = TuiUiState(section = TuiSection.Projects),
            )

        val after =
            applyTuiEffect(
                host = hostState,
                effect = TuiEffect.CreateProject("Fresh", "ghost"),
                callbacks =
                    TuiHostCallbacks(
                        onRefresh = { error("must not refresh on failure") },
                        onActivate = { _, _ -> error("unused") },
                        onReconnect = { _, _ -> error("unused") },
                        onListProjects = { error("must not list on failure") },
                        onCreateProject = { _, _, _ ->
                            TuiProjectCreateOutcome(
                                result =
                                    TuiActionResult(
                                        actionId = "create-project",
                                        ok = false,
                                        message = "Could not create project: account not found",
                                    ),
                            )
                        },
                    ),
            )

        assertEquals(TuiProjectField.Name, after.state.creatingProject)
        assertEquals("Fresh", after.state.projectNameDraft)
        assertEquals("ghost", after.state.projectAccountDraft)
        assertTrue(after.state.status!!.contains("account not found"))
    }

    @Test
    fun `refresh clamps a stale cursor and surfaces project list failures`() {
        val hostState =
            TuiHostState(
                snapshot = tuiFixtureSnapshot(),
                connection = tuiFixtureConnection(connected = true),
                state = TuiUiState(section = TuiSection.Projects, selected = 9),
            )

        val after =
            applyTuiEffect(
                host = hostState,
                effect = TuiEffect.Refresh,
                callbacks =
                    TuiHostCallbacks(
                        onRefresh = { tuiFixtureSnapshot() },
                        onActivate = { _, _ -> error("unused") },
                        onReconnect = { _, _ -> tuiFixtureConnection(connected = true) },
                        onListProjects = { throw IllegalStateException("list exploded") },
                        onCreateProject = { _, _, _ -> error("unused") },
                    ),
            )

        assertEquals(1, after.state.selected)
        assertTrue(after.state.status!!.contains("projects: list exploded"))
        assertEquals(tuiFixtureSnapshot().projects, after.snapshot.projects)
    }

    @Test
    fun `api client lists and creates projects with the token header only`() {
        val requests = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/projects") { exchange ->
            val token = exchange.requestHeaders.getFirst("X-Studio-Token")
            val body = exchange.requestBody.readBytes().decodeToString()
            requests += "${exchange.requestMethod} token=$token body=$body"
            val payload =
                if (exchange.requestMethod == "POST") {
                    """{"id":"fresh","name":"Fresh","account":"a1","cues":[]}"""
                } else {
                    """[{"id":"demo","name":"Demo","account":"a1","cues":[{},{}]}]"""
                }
            val bytes = payload.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            val status = if (exchange.requestMethod == "POST") 201 else 200
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val connection =
                TuiConnection(
                    serverUrl = "http://127.0.0.1:${server.address.port}",
                    token = "secret-token",
                    connected = true,
                    message = "Connected",
                )

            assertEquals(
                listOf(TuiProject("demo", "Demo", "a1", cueCount = 2)),
                fetchTuiProjects(connection),
            )
            val outcome = createTuiProject(connection, "Fresh", "a1")
            assertTrue(outcome.result.ok, outcome.result.message)
            assertEquals("fresh", outcome.projectId)
            assertFalse(outcome.result.message.contains("secret-token"))
            assertTrue(requests[0].startsWith("GET token=secret-token"), requests.toString())
            assertTrue(requests[1].startsWith("POST token=secret-token"), requests.toString())
            assertTrue(requests[1].contains(""""name":"Fresh""""), requests.toString())
            assertTrue(requests[1].contains(""""account":"a1""""), requests.toString())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `api client reports rejection and server errors without leaking the token`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/projects") { exchange ->
            val payload =
                if (exchange.requestMethod == "POST") {
                    """{"error":"account not found: ghost"}"""
                } else {
                    """{"error":"unauthorized"}"""
                }
            val bytes = payload.toByteArray()
            exchange.sendResponseHeaders(
                if (exchange.requestMethod == "POST") 400 else 401,
                bytes.size.toLong(),
            )
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val connection =
                TuiConnection(
                    serverUrl = "http://127.0.0.1:${server.address.port}",
                    token = "secret-token",
                    connected = true,
                    message = "Connected",
                )

            val listError =
                runCatching { fetchTuiProjects(connection) }.exceptionOrNull()
            assertTrue(listError!!.message!!.contains("Token rejected"))
            assertFalse(listError.message!!.contains("secret-token"))

            val outcome = createTuiProject(connection, "Fresh", "ghost")
            assertFalse(outcome.result.ok)
            assertEquals(
                "Could not create project: account not found: ghost",
                outcome.result.message,
            )
            assertNull(outcome.projectId)
        } finally {
            server.stop(0)
        }
    }
}
