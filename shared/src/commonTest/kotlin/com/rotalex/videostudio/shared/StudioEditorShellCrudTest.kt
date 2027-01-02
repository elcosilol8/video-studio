package com.rotalex.videostudio.shared

import com.rotalex.videostudio.core.domain.AccountStatus
import com.rotalex.videostudio.core.domain.StudioProject
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mutation outcomes in the shared shell: a rejected create,
 * update or delete keeps its message after the library reload,
 * an unauthorized answer drops to the disconnected placeholder
 * state, and a manual refresh is what clears the error.
 */
class StudioEditorShellCrudTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private fun TestScope.holder(
        mutationStatus: HttpStatusCode,
        listStatus: HttpStatusCode = HttpStatusCode.OK,
    ): EditorShellState {
        val engine =
            MockEngine.create {
                addHandler { request ->
                    val path = request.url.encodedPath
                    when {
                        request.method == HttpMethod.Get &&
                            (path == "/api/accounts" || path == "/api/projects") ->
                            respond("[]", listStatus, jsonHeaders)

                        else ->
                            respond("""{"error":"rejected"}""", mutationStatus, jsonHeaders)
                    }
                }
            }
        val client =
            StudioApiClient(
                baseUrl = "http://studio.test",
                tokenProvider = { "s3cret" },
                client = HttpClient(engine),
            )
        return EditorShellState(client, StudioEditorShellConfig(), this)
    }

    private fun accountForm(): AccountForm =
        AccountForm(
            id = "demo",
            label = "Demo",
            seed = "#112233",
            variant = "dark",
            voiceId = "helio",
            status = AccountStatus.ACTIVE,
        )

    @Test
    fun `duplicate account conflict survives the library reload`() =
        runTest {
            val holder = holder(HttpStatusCode.Conflict)

            holder.createAccount(accountForm())
            advanceUntilIdle()

            assertEquals("Ya existe un registro con ese identificador.", holder.errorText)
            assertNull(holder.noticeText)
            assertEquals(true, holder.connected)
            assertFalse(holder.loading)

            holder.refresh()
            advanceUntilIdle()

            assertNull(holder.errorText)
            assertEquals(true, holder.connected)
        }

    @Test
    fun `unauthorized mutation drops to the disconnected state`() =
        runTest {
            val holder =
                holder(
                    mutationStatus = HttpStatusCode.Unauthorized,
                    listStatus = HttpStatusCode.Unauthorized,
                )

            holder.createAccount(accountForm())
            advanceUntilIdle()

            assertEquals(false, holder.connected)
            assertEquals("Token rechazado. Revisá el token en Ajustes.", holder.errorText)
            assertNull(holder.noticeText)
        }

    @Test
    fun `unauthorized mutation with a working reload keeps the message in the banner`() =
        runTest {
            val holder = holder(HttpStatusCode.Unauthorized)

            holder.createAccount(accountForm())
            advanceUntilIdle()

            assertEquals(true, holder.connected)
            assertEquals("Token rechazado. Revisá el token en Ajustes.", holder.errorText)
        }

    @Test
    fun `bad request is reported as rejected data, not as a connection problem`() =
        runTest {
            val holder = holder(HttpStatusCode.BadRequest)

            holder.createProject("Demo", "demo")
            advanceUntilIdle()

            val message = holder.errorText.orEmpty()
            assertTrue(message.contains("rechazó los datos"), message)
            assertFalse(message.contains("conexión"), message)
            assertEquals(true, holder.connected)
        }

    @Test
    fun `deleting a project that is already gone is not a success notice`() =
        runTest {
            val holder = holder(HttpStatusCode.NotFound)

            holder.deleteProject(StudioProject(id = "demo", name = "Demo", account = "demo"))
            advanceUntilIdle()

            assertEquals("El proyecto ya no existe en el servidor.", holder.errorText)
            assertNull(holder.noticeText)
            assertEquals(true, holder.connected)
        }

    @Test
    fun `opening a project that is already gone says so and reloads`() =
        runTest {
            val holder = holder(HttpStatusCode.NotFound)

            holder.loadProject(
                StudioProject(id = "demo", name = "Demo", account = "demo"),
                this,
            )
            advanceUntilIdle()

            assertEquals("El proyecto ya no existe en el servidor.", holder.errorText)
            assertEquals(true, holder.connected)
            assertNull(holder.state.project)
        }
}
