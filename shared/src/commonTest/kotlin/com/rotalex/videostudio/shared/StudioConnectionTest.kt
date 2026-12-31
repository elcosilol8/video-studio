package com.rotalex.videostudio.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class StudioConnectionTest {
    @Test
    fun `local server is the default and normalization trims`() {
        assertEquals("http://127.0.0.1:8080", StudioConnection.DEFAULT_SERVER_URL)
        val normalized = StudioConnection(" http://192.168.1.10:8080/ ", " tok ").normalized()
        assertEquals("http://192.168.1.10:8080", normalized.serverUrl)
        assertEquals("tok", normalized.token)
    }

    @Test
    fun `public https server validates and blank token becomes null`() {
        val valid =
            assertIs<StudioConnectionValidation.Valid>(
                validateStudioConnection("https://studio.example.com/", "  "),
            )
        assertEquals("https://studio.example.com", valid.connection.serverUrl)
        assertEquals(null, valid.connection.token)
    }

    @Test
    fun `missing scheme and spaces are rejected`() {
        assertIs<StudioConnectionValidation.Invalid>(
            validateStudioConnection("127.0.0.1:8080", null),
        )
        assertIs<StudioConnectionValidation.Invalid>(
            validateStudioConnection("http://127.0.0.1:8080 /api", null),
        )
        assertIs<StudioConnectionValidation.Invalid>(
            validateStudioConnection("", null),
        )
    }
}
