package com.rotalex.videostudio.studio.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StudioTokenStoreTest {
    @Test
    fun `token is generated once and reused across restarts`() {
        val dir = Files.createTempDirectory("token-store")
        val file = dir.resolve("config/studio-token")
        val first = StudioTokenStore(file).resolve(null)
        val second = StudioTokenStore(file).resolve(null)
        assertEquals(StudioTokenSource.GENERATED, first.source)
        assertEquals(StudioTokenSource.STORED, second.source)
        assertEquals(first.token, second.token)
        assertEquals(64, first.token.length)
    }

    @Test
    fun `explicit token wins and is not stored`() {
        val dir = Files.createTempDirectory("token-store")
        val file = dir.resolve("studio-token")
        val resolved = StudioTokenStore(file).resolve("  my-token  ")
        assertEquals("my-token", resolved.token)
        assertEquals(StudioTokenSource.EXPLICIT, resolved.source)
        assertTrue(Files.notExists(file))
    }

    @Test
    fun `rotate replaces the stored token`() {
        val dir = Files.createTempDirectory("token-store")
        val file = dir.resolve("studio-token")
        val first = StudioTokenStore(file).resolve(null)
        val rotated = StudioTokenStore(file).resolve(null, rotate = true)
        assertEquals(StudioTokenSource.ROTATED, rotated.source)
        assertNotEquals(first.token, rotated.token)
        assertEquals(rotated.token, StudioTokenStore(file).resolve(null).token)
    }
}
