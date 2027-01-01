package com.rotalex.videostudio.androidapp

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.test.assertTrue

class ProbeStudioServerTest {
    private fun withServer(
        expectedToken: String,
        block: (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/health") { exchange ->
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.createContext("/api/projects") { exchange ->
            val presented = exchange.requestHeaders.getFirst("X-Studio-Token")
            exchange.sendResponseHeaders(if (presented == expectedToken) 200 else 401, -1)
            exchange.close()
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `probe succeeds when the server accepts the token`() {
        withServer(expectedToken = "s3cret") { baseUrl ->
            val result = probeStudioServer(baseUrl, "s3cret")
            assertTrue(result.contains("Conexión correcta"), result)
        }
    }

    @Test
    fun `probe reports unauthorized for a wrong token`() {
        withServer(expectedToken = "s3cret") { baseUrl ->
            val result = probeStudioServer(baseUrl, "wrong")
            assertTrue(result.contains("Token rechazado"), result)
        }
    }

    @Test
    fun `probe explains unreachable servers`() {
        val result = probeStudioServer("http://127.0.0.1:1", "s3cret")
        assertTrue(result.contains("No se pudo conectar"), result)
    }
}
