package com.rotalex.videostudio.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class StudioShellGateTest {
    @Test
    fun `connecting and disconnected replace the studio content`() {
        assertEquals(ShellGate.Connecting, shellGate(connected = null, loadOnStart = true))
        assertEquals(ShellGate.Disconnected, shellGate(connected = false, loadOnStart = true))
        assertEquals(ShellGate.Content, shellGate(connected = true, loadOnStart = true))
    }

    @Test
    fun `seeded previews without load show content`() {
        assertEquals(ShellGate.Content, shellGate(connected = null, loadOnStart = false))
        assertEquals(ShellGate.Content, shellGate(connected = false, loadOnStart = false))
    }
}
