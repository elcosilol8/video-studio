package com.rotalex.videostudio.cli

import kotlin.test.Test
import kotlin.test.assertEquals

class ServeHostTest {
    @Test
    fun `default is loopback, public is LAN, tunnel stays loopback`() {
        assertEquals("127.0.0.1", resolveServeHost(public = false, tunnel = false))
        assertEquals("0.0.0.0", resolveServeHost(public = true, tunnel = false))
        assertEquals("127.0.0.1", resolveServeHost(public = true, tunnel = true))
        assertEquals("127.0.0.1", resolveServeHost(public = false, tunnel = true))
    }
}
