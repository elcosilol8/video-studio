package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class EmailTemplatesTest {
    @Test fun resetEmail() {
        val email =
            EmailTemplates.passwordReset(
                "ana@example.com",
                "Ana",
                "https://app.example/reset?token=abc",
                locale = "es",
            )
        assertTrue(email.subject.contains("contraseña"))
        assertTrue(email.textBody.contains("https://app.example/reset?token=abc"))
        assertTrue(email.htmlBody.contains("Restablecer contraseña"))
        assertTrue(EmailTemplates.validate(email).isEmpty())
        val en =
            EmailTemplates.passwordReset(
                "ana@example.com",
                "Ana",
                "https://app.example/reset",
                locale = "en",
            )
        assertTrue(en.subject.contains("Reset"))
    }

    @Test fun escapingAndValidation() {
        val email =
            EmailTemplates.invite(
                "b@example.com",
                "<script>alert(1)</script>",
                "Estudio",
                "editor",
                "https://app.example/accept",
            )
        assertFalse(email.htmlBody.contains("<script>alert"))
        assertTrue(email.htmlBody.contains("&lt;script&gt;"))
        assertTrue(EmailTemplates.isSafeUrl("https://app.example"))
        assertFalse(EmailTemplates.isSafeUrl("javascript:alert(1)"))
        val bad = email.copy(subject = "Hola\nBcc: x@y.z")
        assertTrue(EmailTemplates.validate(bad).any { it.contains("injection") })
    }

    @Test fun allTemplatesValid() {
        val emails =
            listOf(
                EmailTemplates.welcome("a@b.co", "Ana", "https://app.example"),
                EmailTemplates.renderDone("a@b.co", "Reel", "https://app.example/v/1", 45_000),
                EmailTemplates.renderFailed("a@b.co", "Reel", "https://app.example/e/1"),
                EmailTemplates.quotaWarning(
                    "a@b.co",
                    "minutos de render",
                    90,
                    "https://app.example/billing",
                ),
                EmailTemplates.invite(
                    "a@b.co",
                    "Ana",
                    "Estudio",
                    "viewer",
                    "https://app.example/accept",
                    locale = "en",
                ),
            )
        for (email in emails) {
            assertTrue(
                EmailTemplates.validate(email).isEmpty(),
                "${email.subject}: ${EmailTemplates.validate(email)}",
            )
            assertTrue(email.textBody.isNotBlank())
        }
    }

    @Test fun outboxRetries() {
        val outbox = EmailQueue.Outbox()
        val email = EmailTemplates.welcome("a@b.co", "Ana", "https://app.example")
        assertTrue(outbox.enqueue(email, "welcome-1", 0))
        assertFalse(outbox.enqueue(email, "welcome-1", 0)) // idempotent
        assertEquals(1, outbox.due(0).size)
        assertTrue(outbox.markFailed("welcome-1", 0))
        assertEquals(0, outbox.due(0).size)
        assertEquals(1, outbox.due(61_000).size)
        outbox.markSent("welcome-1")
        assertEquals(0, outbox.size())
        assertNull(EmailQueue.nextRetryMs(4, 0))
        assertEquals(60_000, EmailQueue.nextRetryMs(0, 0))
    }
}
