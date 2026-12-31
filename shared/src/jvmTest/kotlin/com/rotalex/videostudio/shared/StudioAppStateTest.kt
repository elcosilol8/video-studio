package com.rotalex.videostudio.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StudioAppStateTest {
    private fun clientReturning(
        status: HttpStatusCode,
        body: String,
    ): StudioApiClient =
        StudioApiClient(
            baseUrl = "http://127.0.0.1:8080",
            client =
                HttpClient(
                    MockEngine { request ->
                        val payload =
                            if (request.url.encodedPath.endsWith("/api/jobs")) {
                                "[]"
                            } else {
                                body
                            }
                        respond(
                            content = payload,
                            status = status,
                            headers =
                                headersOf(
                                    HttpHeaders.ContentType,
                                    "application/json",
                                ),
                        )
                    },
                ),
        )

    @Test
    fun `placeholder shows until the probe succeeds then real data replaces it`() =
        runBlocking {
            val real =
                """[{"id":"real","name":"Real","account":"estoico_diario","cues":[]}]"""
            val state =
                StudioAppState(
                    config =
                        StudioAppConfig(
                            clientFactory = {
                                clientReturning(HttpStatusCode.OK, real)
                            },
                        ),
                    scope = CoroutineScope(SupervisorJob()),
                )
            assertTrue(state.phase.showsPlaceholder)
            assertEquals(StudioSampleData.projects, state.projects)

            state.refresh()
            awaitPhase(state)

            assertIs<StudioConnectionPhase.Connected>(state.phase)
            assertEquals(listOf("real"), state.projects.map { it.id })
            assertTrue(state.jobs.isEmpty())
        }

    @Test
    fun `unauthorized probe keeps the full placeholder`() =
        runBlocking {
            val state =
                StudioAppState(
                    config =
                        StudioAppConfig(
                            clientFactory = {
                                clientReturning(
                                    HttpStatusCode.Unauthorized,
                                    "unauthorized",
                                )
                            },
                        ),
                    scope = CoroutineScope(SupervisorJob()),
                )

            state.refresh()
            awaitPhase(state)

            assertIs<StudioConnectionPhase.Unauthorized>(state.phase)
            assertEquals(StudioSampleData.projects, state.projects)
            assertEquals(StudioSampleData.jobs, state.jobs)
        }

    @Test
    fun `save and connect persists through the host and reprobes`() =
        runBlocking {
            var saved: StudioConnection? = null
            val state =
                StudioAppState(
                    config =
                        StudioAppConfig(
                            clientFactory = {
                                clientReturning(HttpStatusCode.OK, "[]")
                            },
                            onSaveConnection = { saved = it },
                        ),
                    scope = CoroutineScope(SupervisorJob()),
                )

            state.saveAndConnect(
                StudioConnection("https://studio.example.com/", "tok"),
            )
            awaitPhase(state)

            assertEquals("https://studio.example.com", saved?.serverUrl)
            assertIs<StudioConnectionPhase.Connected>(state.phase)
        }

    @Test
    fun `opening a sample project lands in the editor section`() =
        runBlocking {
            val state =
                StudioAppState(
                    config =
                        StudioAppConfig(
                            clientFactory = {
                                clientReturning(HttpStatusCode.OK, "[]")
                            },
                            loadOnStart = false,
                        ),
                    scope = CoroutineScope(SupervisorJob()),
                )

            state.openProject(StudioSampleData.editorProject)

            assertEquals(StudioSection.Editor, state.section)
            assertEquals(
                StudioSampleData.editorProject.id,
                state.openedProject?.id,
            )
        }
}

private suspend fun awaitPhase(state: StudioAppState) {
    var waited = 0
    while (state.phase is StudioConnectionPhase.Checking && waited < 200) {
        delay(25)
        waited++
    }
}
