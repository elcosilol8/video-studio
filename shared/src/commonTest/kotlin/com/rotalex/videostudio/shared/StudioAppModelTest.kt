package com.rotalex.videostudio.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StudioAppModelTest {
    @Test
    fun `window classes follow the adaptive breakpoints`() {
        assertEquals(StudioWindowClass.Compact, studioWindowClass(360))
        assertEquals(StudioWindowClass.Compact, studioWindowClass(599))
        assertEquals(StudioWindowClass.Medium, studioWindowClass(600))
        assertEquals(StudioWindowClass.Medium, studioWindowClass(1099))
        assertEquals(StudioWindowClass.Expanded, studioWindowClass(1100))
        assertEquals(StudioWindowClass.Expanded, studioWindowClass(1920))
    }

    @Test
    fun `every non-connected phase shows placeholder and disables server actions`() {
        val phases =
            listOf(
                StudioConnectionPhase.Checking,
                StudioConnectionPhase.Offline("connection refused"),
                StudioConnectionPhase.Unauthorized,
            )
        phases.forEach { phase ->
            assertTrue(phase.showsPlaceholder, phase.toString())
            assertFalse(phase.serverActionsEnabled, phase.toString())
            assertNotNull(phase.disabledReason(), phase.toString())
        }
        assertFalse(StudioConnectionPhase.Connected.showsPlaceholder)
        assertTrue(StudioConnectionPhase.Connected.serverActionsEnabled)
        assertNull(StudioConnectionPhase.Connected.disabledReason())
    }

    @Test
    fun `offline reason is visible in the disabled explanation`() {
        val reason = StudioConnectionPhase.Offline("connection refused").disabledReason()
        assertNotNull(reason)
        assertTrue(reason.contains("connection refused"))
        assertTrue(reason.contains("Ajustes"))
    }

    @Test
    fun `401 maps to unauthorized and other failures to offline`() {
        assertIs<StudioConnectionPhase.Unauthorized>(
            connectionPhaseForFailure(StudioApiException(401, "unauthorized")),
        )
        val offline =
            assertIs<StudioConnectionPhase.Offline>(
                connectionPhaseForFailure(StudioApiException(500, "boom")),
            )
        assertTrue(offline.reason.contains("500"))
        assertIs<StudioConnectionPhase.Offline>(
            connectionPhaseForFailure(IllegalStateException("no route")),
        )
    }

    @Test
    fun `sample data covers every section and is marked as example`() {
        assertTrue(StudioSampleData.projects.size >= 3)
        assertTrue(StudioSampleData.projects.all { it.name.startsWith("Ejemplo") })
        assertTrue(StudioSampleData.editorProject.cues.isNotEmpty())
        assertEquals(
            setOf(
                StudioJobDto.STATUS_RUNNING,
                StudioJobDto.STATUS_QUEUED,
                StudioJobDto.STATUS_DONE,
                StudioJobDto.STATUS_FAILED,
            ),
            StudioSampleData.jobs.map { it.status }.toSet(),
        )
        assertTrue(StudioSampleData.BANNER.contains("datos de ejemplo"))
    }

    @Test
    fun `all sections are navigable destinations with labels`() {
        assertEquals(
            listOf("Proyectos", "Editor", "Jobs", "Ajustes", "Acerca de"),
            StudioSection.entries.map { it.label },
        )
    }

    @Test
    fun `theme mode resolves against the system flag`() {
        assertTrue(StudioThemeMode.System.isDark(systemDark = true))
        assertFalse(StudioThemeMode.System.isDark(systemDark = false))
        assertFalse(StudioThemeMode.Light.isDark(systemDark = true))
        assertTrue(StudioThemeMode.Dark.isDark(systemDark = false))
    }

    @Test
    fun `job status labels cover the wire statuses`() {
        assertEquals("En cola", jobStatusLabel(StudioJobDto.STATUS_QUEUED))
        assertEquals("Renderizando", jobStatusLabel(StudioJobDto.STATUS_RUNNING))
        assertEquals("Listo", jobStatusLabel(StudioJobDto.STATUS_DONE))
        assertEquals("Fallido", jobStatusLabel(StudioJobDto.STATUS_FAILED))
        assertEquals("Cancelado", jobStatusLabel(StudioJobDto.STATUS_CANCELLED))
    }
}
