package com.rotalex.videostudio.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServeHostTest {
    @Test
    fun `default is loopback, public is LAN, tunnel stays loopback`() {
        assertEquals("127.0.0.1", resolveServeHost(public = false, tunnel = false))
        assertEquals("0.0.0.0", resolveServeHost(public = true, tunnel = false))
        assertEquals("127.0.0.1", resolveServeHost(public = true, tunnel = true))
        assertEquals("127.0.0.1", resolveServeHost(public = false, tunnel = true))
    }

    @Test
    fun `startup access line names who can enter`() {
        assertEquals(
            "access: only this machine",
            serveAccessLine(lan = false, tunnel = false),
        )
        assertEquals(
            "access: devices on your Wi-Fi network (token required)",
            serveAccessLine(lan = true, tunnel = false),
        )
        assertEquals(
            "access: anyone with the tunnel link (token required)",
            serveAccessLine(lan = true, tunnel = true),
        )
    }

    @Test
    fun `lan address picks the first private ipv4`() {
        assertEquals(
            "192.168.1.10",
            pickLanAddress(listOf("203.0.113.5", "192.168.1.10", "10.0.0.2")),
        )
        assertEquals("172.20.0.5", pickLanAddress(listOf("172.20.0.5")))
        assertNull(pickLanAddress(listOf("172.40.0.5", "203.0.113.5")))
        assertNull(pickLanAddress(emptyList()))
    }
}
