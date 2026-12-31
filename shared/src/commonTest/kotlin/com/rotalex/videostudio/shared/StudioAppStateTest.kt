package com.rotalex.videostudio.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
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
        runTest {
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
                    scope = backgroundScope,
                )
            assertTrue(state.phase.showsPlaceholder)
            assertEquals(StudioSampleData.projects, state.projects)

            state.refresh()
            advanceUntilIdle()

            assertIs<StudioConnectionPhase.Connected>(state.phase)
            assertEquals(listOf("real"), state.projects.map { it.id })
            assertTrue(state.jobs.isEmpty())
        }

    @Test
    fun `unauthorized probe keeps the full placeholder`() =
        runTest {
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
                    scope = backgroundScope,
                )

            state.refresh()
            advanceUntilIdle()

            assertIs<StudioConnectionPhase.Unauthorized>(state.phase)
            assertEquals(StudioSampleData.projects, state.projects)
            assertEquals(StudioSampleData.jobs, state.jobs)
        }

    @Test
    fun `save and connect persists through the host and reprobes`() =
        runTest {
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
                    scope = backgroundScope,
                )

            state.saveAndConnect(
                StudioConnection("https://studio.example.com/", "tok"),
            )
            advanceUntilIdle()

            assertEquals("https://studio.example.com", saved?.serverUrl)
            assertIs<StudioConnectionPhase.Connected>(state.phase)
        }

    @Test
    fun `opening a sample project lands in the editor section`() =
        runTest {
            val state =
                StudioAppState(
                    config =
                        StudioAppConfig(
                            clientFactory = {
                                clientReturning(HttpStatusCode.OK, "[]")
                            },
                            loadOnStart = false,
                        ),
                    scope = backgroundScope,
                )

            state.openProject(StudioSampleData.editorProject)

            assertEquals(StudioSection.Editor, state.section)
            assertEquals(
                StudioSampleData.editorProject.id,
                state.openedProject?.id,
            )
        }
}
