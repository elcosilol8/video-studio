package com.rotalex.videostudio.core.engine.web

/** Transactional email templates (#90): the mailer seam renders these.
 *  Plain-text + HTML pairs, es/en, with escaping and link rules. No SMTP
 *  here: sending is the adapter's job, content is decided and tested here. */
data class EmailMessage(
    val to: String,
    val subject: String,
    val textBody: String,
    val htmlBody: String,
    val headers: Map<String, String> = emptyMap(),
)

object EmailTemplates {
    fun escapeHtml(raw: String): String =
        raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

    private fun html(
        title: String,
        paragraphs: List<String>,
        ctaLabel: String?,
        ctaUrl: String?,
        footer: String,
    ): String {
        val body = paragraphs.joinToString("") { "<p>${escapeHtml(it)}</p>" }
        val cta =
            if (ctaLabel != null && ctaUrl != null) {
                "<p><a href=\"${escapeHtml(ctaUrl)}\" " +
                    "style=\"background:#FFC300;color:#0A1128;padding:12px 20px;" +
                    "border-radius:8px;text-decoration:none;font-weight:bold\">" +
                    "${escapeHtml(ctaLabel)}</a></p>"
            } else {
                ""
            }
        return "<!DOCTYPE html><html><body style=\"font-family:sans-serif;" +
            "background:#0A1128;color:#FFFFFF;padding:24px\">" +
            "<h1 style=\"font-size:20px\">${escapeHtml(title)}</h1>$body$cta" +
            "<p style=\"color:#9AA7C7;font-size:12px\">${escapeHtml(footer)}</p>" +
            "</body></html>"
    }

    private fun message(
        to: String,
        subject: String,
        title: String,
        paragraphs: List<String>,
        ctaLabel: String?,
        ctaUrl: String?,
        footer: String,
    ): EmailMessage {
        val text =
            buildString {
                appendLine(title)
                appendLine()
                paragraphs.forEach {
                    appendLine(it)
                    appendLine()
                }
                if (ctaLabel != null && ctaUrl != null) {
                    appendLine("$ctaLabel: $ctaUrl")
                    appendLine()
                }
                appendLine(footer)
            }
        return EmailMessage(
            to,
            subject,
            text,
            html(title, paragraphs, ctaLabel, ctaUrl, footer),
            mapOf("X-Mailer" to "video-studio"),
        )
    }

    fun passwordReset(
        to: String,
        displayName: String,
        resetUrl: String,
        expiresMinutes: Int = 60,
        locale: String = "es",
    ): EmailMessage {
        val es = locale.startsWith("es")
        return if (es) {
            message(
                to,
                "Restablecé tu contraseña",
                "Hola, $displayName",
                listOf(
                    "Pediste restablecer tu contraseña.",
                    "El enlace vence en $expiresMinutes minutos y se puede usar una sola vez.",
                    "Si no fuiste vos, ignorá este correo: tu contraseña no cambia.",
                ),
                "Restablecer contraseña",
                resetUrl,
                "video-studio — fábrica de videos",
            )
        } else {
            message(
                to,
                "Reset your password",
                "Hi, $displayName",
                listOf(
                    "You asked to reset your password.",
                    "The link expires in $expiresMinutes minutes and can be used once.",
                    "If this was not you, ignore this email: your password stays the same.",
                ),
                "Reset password",
                resetUrl,
                "video-studio — video factory",
            )
        }
    }

    fun invite(
        to: String,
        inviterName: String,
        accountName: String,
        role: String,
        acceptUrl: String,
        expiresDays: Int = 7,
        locale: String = "es",
    ): EmailMessage {
        val es = locale.startsWith("es")
        return if (es) {
            message(
                to,
                "$inviterName te invitó a $accountName",
                "Te invitaron a colaborar",
                listOf(
                    "$inviterName te invitó a la cuenta $accountName como $role.",
                    "La invitación vence en $expiresDays días.",
                ),
                "Aceptar invitación",
                acceptUrl,
                "video-studio — fábrica de videos",
            )
        } else {
            message(
                to,
                "$inviterName invited you to $accountName",
                "You were invited to collaborate",
                listOf(
                    "$inviterName invited you to the $accountName account as $role.",
                    "The invitation expires in $expiresDays days.",
                ),
                "Accept invitation",
                acceptUrl,
                "video-studio — video factory",
            )
        }
    }

    fun renderDone(
        to: String,
        videoTitle: String,
        watchUrl: String,
        durationMs: Long,
        locale: String = "es",
    ): EmailMessage {
        val es = locale.startsWith("es")
        val duration = RelativeTime.duration(durationMs)
        return if (es) {
            message(
                to,
                "Tu video está listo: $videoTitle",
                "Render terminado",
                listOf("«$videoTitle» ($duration) terminó de renderizar y ya se puede descargar."),
                "Ver video",
                watchUrl,
                "video-studio — fábrica de videos",
            )
        } else {
            message(
                to,
                "Your video is ready: $videoTitle",
                "Render finished",
                listOf("\"$videoTitle\" ($duration) finished rendering and is ready to download."),
                "Watch video",
                watchUrl,
                "video-studio — video factory",
            )
        }
    }

    fun renderFailed(
        to: String,
        videoTitle: String,
        editorUrl: String,
        locale: String = "es",
    ): EmailMessage {
        val es = locale.startsWith("es")
        return if (es) {
            message(
                to,
                "El render de «$videoTitle» falló",
                "Algo salió mal",
                listOf(
                    "El render de «$videoTitle» falló. No se consumieron minutos de tu plan.",
                    "Abrí el editor para revisar y reintentar.",
                ),
                "Abrir editor",
                editorUrl,
                "video-studio — fábrica de videos",
            )
        } else {
            message(
                to,
                "Render of \"$videoTitle\" failed",
                "Something went wrong",
                listOf(
                    "The render of \"$videoTitle\" failed. No plan minutes were consumed.",
                    "Open the editor to review and retry.",
                ),
                "Open editor",
                editorUrl,
                "video-studio — video factory",
            )
        }
    }

    fun welcome(
        to: String,
        displayName: String,
        appUrl: String,
        locale: String = "es",
    ): EmailMessage {
        val es = locale.startsWith("es")
        return if (es) {
            message(
                to,
                "Bienvenido/a a video-studio",
                "Hola, $displayName",
                listOf(
                    "Tu cuenta está lista. Creá un proyecto, armá el primer video con un preset y renderizalo.",
                    "Todo es determinista: el mismo proyecto siempre produce el mismo video.",
                ),
                "Crear mi primer proyecto",
                appUrl,
                "video-studio — fábrica de videos",
            )
        } else {
            message(
                to,
                "Welcome to video-studio",
                "Hi, $displayName",
                listOf(
                    "Your account is ready. Create a project, build your first video from a preset and render it.",
                    "Everything is deterministic: the same project always produces the same video.",
                ),
                "Create my first project",
                appUrl,
                "video-studio — video factory",
            )
        }
    }

    fun quotaWarning(
        to: String,
        resource: String,
        usedPercent: Int,
        billingUrl: String,
        locale: String = "es",
    ): EmailMessage {
        val es = locale.startsWith("es")
        return if (es) {
            message(
                to,
                "Usaste el $usedPercent% de $resource",
                "Aviso de cuota",
                listOf(
                    "Tu cuenta usó el $usedPercent% de $resource de este mes.",
                    "Si llegás al límite, los renders nuevos esperan hasta el mes siguiente o hasta mejorar el plan.",
                ),
                "Ver planes",
                billingUrl,
                "video-studio — fábrica de videos",
            )
        } else {
            message(
                to,
                "You used $usedPercent% of $resource",
                "Quota warning",
                listOf(
                    "Your account used $usedPercent% of this month's $resource.",
                    "At the limit, new renders wait until next month or an upgrade.",
                ),
                "See plans",
                billingUrl,
                "video-studio — video factory",
            )
        }
    }

    /** Link safety for template URLs: only https (or localhost in dev). */
    fun isSafeUrl(url: String): Boolean = url.startsWith("https://") || url.startsWith("http://localhost")

    fun validate(message: EmailMessage): List<String> {
        val issues = mutableListOf<String>()
        if (!message.to.contains("@")) issues += "invalid recipient"
        if (message.subject.isBlank() || message.subject.length > 120) {
            issues += "subject length"
        }
        if (message.subject.contains("\n") || message.subject.contains("\r")) {
            issues += "subject header injection"
        }
        if (message.textBody.isBlank()) issues += "empty text body"
        if (!message.htmlBody.contains("<html")) issues += "html body missing"
        return issues
    }
}

object EmailQueue {
    data class Queued(
        val message: EmailMessage,
        val attempts: Int = 0,
        val nextAttemptMs: Long = 0,
        val idempotencyKey: String,
    )

    /** Retry schedule for the mailer worker: 1m, 5m, 30m, 2h, then dead. */
    fun nextRetryMs(
        attempts: Int,
        nowMs: Long,
    ): Long? =
        when (attempts) {
            0 -> nowMs + 60_000
            1 -> nowMs + 5 * 60_000
            2 -> nowMs + 30 * 60_000
            3 -> nowMs + 2 * 3600_000
            else -> null
        }

    class Outbox(
        val capacity: Int = 10_000,
    ) {
        private val queue = ArrayDeque<Queued>()
        private val seenKeys = mutableSetOf<String>()

        @Synchronized fun enqueue(
            message: EmailMessage,
            key: String,
            nowMs: Long,
        ): Boolean {
            if (key in seenKeys || queue.size >= capacity) return false
            seenKeys += key
            queue.addLast(Queued(message, 0, nowMs, key))
            return true
        }

        @Synchronized fun due(
            nowMs: Long,
            limit: Int = 50,
        ): List<Queued> = queue.filter { it.nextAttemptMs <= nowMs }.take(limit)

        @Synchronized fun markSent(key: String) {
            queue.removeAll { it.idempotencyKey == key }
        }

        @Synchronized fun markFailed(
            key: String,
            nowMs: Long,
        ): Boolean {
            val index = queue.indexOfFirst { it.idempotencyKey == key }
            if (index < 0) return false
            val item = queue[index]
            val next = nextRetryMs(item.attempts, nowMs)
            if (next == null) {
                queue.removeAt(index)
                return false
            }
            queue[index] =
                item.copy(
                    attempts = item.attempts + 1,
                    nextAttemptMs = next,
                )
            return true
        }

        @Synchronized fun size(): Int = queue.size
    }
}
