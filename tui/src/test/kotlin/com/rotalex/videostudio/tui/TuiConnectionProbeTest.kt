package com.rotalex.videostudio.tui

import com.sun.net.httpserver.HttpServer
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TuiConnectionProbeTest {
    /** Local stub of the studio API recording every probed path and token. */
    private class StubServer(
        var healthStatus: Int = 200,
        var projectsStatus: Int = 200,
    ) {
        val requests = mutableListOf<Pair<String, String?>>()
        private val server: HttpServer =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        val baseUrl: String
            get() = "http://127.0.0.1:${server.address.port}"

        fun start(): StubServer {
            server.createContext("/api/health") { exchange ->
                requests += exchange.requestURI.path to
                    exchange.requestHeaders.getFirst("X-Studio-Token")
                val body = "{}".toByteArray()
                exchange.sendResponseHeaders(healthStatus, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.createContext("/api/projects") { exchange ->
                requests += exchange.requestURI.path to
                    exchange.requestHeaders.getFirst("X-Studio-Token")
                val body = "[]".toByteArray()
                exchange.sendResponseHeaders(projectsStatus, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()
            return this
        }

        fun stop() {
            server.stop(0)
        }
    }

    @Test
    fun `health failure is reported and projects is never probed`() {
        val stub = StubServer(healthStatus = 503).start()
        try {
            val result = probeTuiConnection(stub.baseUrl, "tok")

            assertFalse(result.connected)
            assertEquals("Server answered HTTP 503 on /api/health", result.message)
            assertEquals(stub.baseUrl, result.serverUrl)
            assertEquals("tok", result.token)
            assertEquals(listOf<Pair<String, String?>>("/api/health" to "tok"), stub.requests)
        } finally {
            stub.stop()
        }
    }

    @Test
    fun `projects forbidden means token rejected and other statuses are named`() {
        val stub = StubServer(projectsStatus = 403).start()
        try {
            val forbidden = probeTuiConnection(stub.baseUrl, "tok")
            assertFalse(forbidden.connected)
            assertTrue(forbidden.message.contains("Token rejected"), forbidden.message)

            stub.projectsStatus = 500
            val broken = probeTuiConnection(stub.baseUrl, "tok")
            assertFalse(broken.connected)
            assertEquals("Server answered HTTP 500 on /api/projects", broken.message)

            stub.projectsStatus = 404
            val missing = probeTuiConnection(stub.baseUrl, null)
            assertFalse(missing.connected)
            assertEquals("Server answered HTTP 404 on /api/projects", missing.message)
        } finally {
            stub.stop()
        }
    }

    @Test
    fun `url and token are trimmed and a blank token sends no header`() {
        val stub = StubServer().start()
        try {
            val padded = probeTuiConnection("  ${stub.baseUrl}/  ", "  tok  ")
            assertTrue(padded.connected, padded.message)
            assertEquals("Connected", padded.message)
            assertEquals(stub.baseUrl, padded.serverUrl)
            assertEquals(
                listOf<Pair<String, String?>>(
                    "/api/health" to "tok",
                    "/api/projects" to "tok",
                ),
                stub.requests,
            )

            stub.requests.clear()
            val blank = probeTuiConnection(stub.baseUrl, "   ")
            assertTrue(blank.connected, blank.message)
            assertEquals(
                listOf<Pair<String, String?>>(
                    "/api/health" to null,
                    "/api/projects" to null,
                ),
                stub.requests,
            )
        } finally {
            stub.stop()
        }
    }

    @Test
    fun `any 2xx from both endpoints counts as connected`() {
        val stub = StubServer(healthStatus = 204, projectsStatus = 201).start()
        try {
            val result = probeTuiConnection(stub.baseUrl, null)

            assertTrue(result.connected, result.message)
            assertEquals(2, stub.requests.size)
        } finally {
            stub.stop()
        }
    }

    @Test
    fun `projects dropping after a healthy answer reads as unreachable`() {
        val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker =
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = acceptOrNull(socket) ?: break
                    client.use { accepted ->
                        val reader =
                            BufferedReader(InputStreamReader(accepted.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        var header = reader.readLine()
                        while (!header.isNullOrEmpty()) {
                            header = reader.readLine()
                        }
                        if (requestLine.contains("/api/health")) {
                            accepted.getOutputStream().write(
                                (
                                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n" +
                                        "Connection: close\r\n\r\n{}"
                                ).toByteArray(),
                            )
                            accepted.getOutputStream().flush()
                        }
                    }
                }
            }
        try {
            val result =
                probeTuiConnection(
                    "http://127.0.0.1:${socket.localPort}",
                    "tok",
                    timeoutMs = 1_000,
                )

            assertFalse(result.connected)
            assertTrue(result.message.contains("unreachable"), result.message)
        } finally {
            socket.close()
            worker.join(2_000)
        }
    }

    @Test
    fun `non http schemes and empty addresses are rejected before probing`() {
        for (address in listOf("", "   ", "ftp://127.0.0.1:21", "127.0.0.1:8080")) {
            val result = probeTuiConnection(address, null)

            assertFalse(result.connected, address)
            assertTrue(
                result.message.contains("must start with http:// or https://"),
                result.message,
            )
        }
    }
}

private fun acceptOrNull(server: ServerSocket): Socket? =
    try {
        server.accept()
    } catch (_: IOException) {
        null
    }
