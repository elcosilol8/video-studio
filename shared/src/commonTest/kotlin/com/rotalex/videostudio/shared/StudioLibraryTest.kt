package com.rotalex.videostudio.shared

import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.StudioProject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StudioLibraryTest {
    @Test
    fun filtersMatchNameAccountAndId() {
        val projects =
            listOf(
                StudioProject("uno", "Amanecer", "estoico"),
                StudioProject("dos", "Riqueza", "mental"),
            )
        assertEquals(listOf("uno"), filterProjects(projects, "estoico").map { it.id })
        assertEquals(2, filterProjects(projects, " ").size)

        val accounts =
            listOf(
                Account("estoico", "Estoico Diario", "#111111", "dark", voiceId = "helio"),
            )
        assertEquals(1, filterAccounts(accounts, "diario").size)
        assertEquals(0, filterAccounts(accounts, "riqueza").size)
    }

    @Test
    fun accountIdValidationRejectsSpacesAndUppercase() {
        assertNull(accountIdError("estoico_diario-1"))
        assertNotNull(accountIdError(""))
        assertNotNull(accountIdError("Estoico Diario"))
    }
}
