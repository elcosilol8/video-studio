package com.rotalex.videostudio.desktop

import com.rotalex.videostudio.shared.StudioConnection
import java.util.prefs.Preferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
