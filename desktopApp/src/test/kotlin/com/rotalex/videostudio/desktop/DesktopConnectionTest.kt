package com.rotalex.videostudio.desktop

import com.rotalex.videostudio.shared.StudioConnection
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.prefs.Preferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopConnectionTest {
    @Test
    fun `stored settings round trip through preferences`() {
        val node = Preferences.userRoot().node("video-studio-test-${System.nanoTime()}")
        try {
            val store = DesktopConnectionStore(node)
            assertNull(store.load())
            store.save(StudioConnection("https://studio.example.com/", "tok"))
            assertEquals(
                StudioConnection("https://studio.example.com", "tok"),
                store.load(),
            )
            store.save(StudioConnection("http://127.0.0.1:8080", null))
            assertNull(store.load()?.token)
        } finally {
            node.removeNode()
        }
    }

    @Test
    fun `launch precedence is arg then env then stored then local default`() {
        val stored = StudioConnection("http://192.168.1.10:8080", "stored")
        assertEquals(
            "http://arg:1",
            resolveDesktopConnection("http://arg:1", null, "http://env:2", null, stored).serverUrl,
        )
        assertEquals(
            "http://env:2",
            resolveDesktopConnection(null, null, "http://env:2", null, stored).serverUrl,
        )
        assertEquals(
            stored,
            resolveDesktopConnection(null, null, null, null, stored),
        )
        assertEquals(
            StudioConnection.DEFAULT_SERVER_URL,
            resolveDesktopConnection(null, null, null, null, null).serverUrl,
        )
    }

    @Test
    fun `stored token is not inherited by a different launch server`() {
        val stored = StudioConnection("http://192.168.1.10:8080", "stored")
        assertNull(
            resolveDesktopConnection("http://arg:1", null, null, null, stored).token,
        )
        assertNull(
            resolveDesktopConnection(null, null, "http://env:2", null, stored).token,
        )
        assertEquals(
            "stored",
            resolveDesktopConnection(
                "http://192.168.1.10:8080/",
                null,
                null,
                null,
                stored,
            ).token,
        )
        assertEquals(
            "arg",
            resolveDesktopConnection("http://arg:1", "arg", null, null, stored).token,
        )
    }

    @Test
    fun `connection form starts only with nothing stored or launched`() {
        val stored = StudioConnection("http://192.168.1.10:8080", "stored")
        assertTrue(desktopNeedsConnection(null, null, null, null, null))
        assertTrue(desktopNeedsConnection(" ", null, null, " ", null))
        assertFalse(desktopNeedsConnection(null, null, null, null, stored))
        assertFalse(desktopNeedsConnection("http://arg:1", null, null, null, null))
        assertFalse(desktopNeedsConnection(null, "arg", null, null, null))
        assertFalse(desktopNeedsConnection(null, null, "http://env:2", null, null))
        assertFalse(desktopNeedsConnection(null, null, null, "env", null))
    }

    @Test
    fun `probe reports connected unauthorized and server errors`() {
        var projectsStatus = 200
        var healthStatus = 200
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/health") { exchange ->
            exchange.sendResponseHeaders(healthStatus, -1)
            exchange.close()
        }
        server.createContext("/api/projects") { exchange ->
            exchange.sendResponseHeaders(projectsStatus, -1)
            exchange.close()
        }
        server.start()
        try {
            val connection = StudioConnection("http://127.0.0.1:${server.address.port}", "tok")
            assertTrue(probeStudioServer(connection).startsWith("Conexión correcta"))
            projectsStatus = 401
            assertTrue(probeStudioServer(connection).startsWith("Token rechazado"))
            projectsStatus = 500
            assertTrue(probeStudioServer(connection).contains("500"))
            healthStatus = 404
            assertTrue(probeStudioServer(connection).contains("404"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `probe reports unreachable server with the serve hint`() {
        val message = probeStudioServer(StudioConnection("http://127.0.0.1:1", null))
        assertTrue(message.startsWith("No se pudo conectar"), message)
        assertTrue(message.contains("video-studio serve"), message)
    }
}
