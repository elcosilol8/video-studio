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
    fun `injected apiBase and token win over a stored connection`() {
        val resolved =
            assertIs<StudioConnectionResolution.Configured>(
                resolveStudioConnection(
                    injectedApiBase = "https://tunnel.example.com/",
                    injectedToken = "injected",
                    stored = StudioConnection("http://192.168.1.10:8080", "stored"),
                ),
            )
        assertEquals(
            StudioConnection("https://tunnel.example.com", "injected"),
            resolved.connection,
        )
    }

    @Test
    fun `stored token is reused only for the same injected server`() {
        val resolved =
            assertIs<StudioConnectionResolution.Configured>(
                resolveStudioConnection(
                    injectedApiBase = "http://192.168.1.10:8080",
                    injectedToken = null,
                    stored = StudioConnection(" http://192.168.1.10:8080/ ", "stored"),
                ),
            )
        assertEquals(
            StudioConnection("http://192.168.1.10:8080", "stored"),
            resolved.connection,
        )
    }

    @Test
    fun `stored token is never sent to a different injected server`() {
        val resolved =
            assertIs<StudioConnectionResolution.NeedsConnection>(
                resolveStudioConnection(
                    injectedApiBase = "https://tunnel.example.com",
                    injectedToken = null,
                    stored = StudioConnection("http://192.168.1.10:8080", "stored"),
                ),
            )
        assertEquals(
            StudioConnection("https://tunnel.example.com", null),
            resolved.prefill,
        )
    }

    @Test
    fun `blank injected token does not unlock the stored token`() {
        val resolved =
            assertIs<StudioConnectionResolution.NeedsConnection>(
                resolveStudioConnection(
                    injectedApiBase = "https://tunnel.example.com",
                    injectedToken = "  ",
                    stored = StudioConnection("http://192.168.1.10:8080", "stored"),
                ),
            )
        assertEquals(null, resolved.prefill.token)
    }

    @Test
    fun `without injection the stored connection is used as stored`() {
        val stored = StudioConnection("http://192.168.1.10:8080/", "stored")
        val resolved =
            assertIs<StudioConnectionResolution.Configured>(
                resolveStudioConnection(
                    injectedApiBase = null,
                    injectedToken = null,
                    stored = stored,
                ),
            )
        assertEquals(stored.normalized(), resolved.connection)
    }

    @Test
    fun `injected token without apiBase is not sent to the stored server`() {
        val stored = StudioConnection("http://192.168.1.10:8080", "stored")
        val resolved =
            assertIs<StudioConnectionResolution.Configured>(
                resolveStudioConnection(
                    injectedApiBase = null,
                    injectedToken = "injected",
                    stored = stored,
                ),
            )
        assertEquals(stored, resolved.connection)
    }

    @Test
    fun `nothing injected and nothing stored needs the connection form`() {
        val resolved =
            assertIs<StudioConnectionResolution.NeedsConnection>(
                resolveStudioConnection(
                    injectedApiBase = null,
                    injectedToken = "injected",
                    stored = null,
                ),
            )
        assertEquals(StudioConnection(), resolved.prefill)
    }

    @Test
    fun `blank stored server counts as nothing stored`() {
        assertIs<StudioConnectionResolution.NeedsConnection>(
            resolveStudioConnection(
                injectedApiBase = " ",
                injectedToken = null,
                stored = StudioConnection("  ", "stored"),
            ),
        )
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
