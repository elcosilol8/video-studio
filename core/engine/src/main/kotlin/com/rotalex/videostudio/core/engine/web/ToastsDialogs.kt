package com.rotalex.videostudio.core.engine.web

/** Toasts, dialogs and banners state (#91): queueing, expiry, focus trap
 *  order and destructive-confirm rules, all as pure state. */
enum class ToastKind { INFO, SUCCESS, WARNING, ERROR }

data class Toast(
    val id: String,
    val kind: ToastKind,
    val message: String,
    val actionLabel: String? = null,
    val actionId: String? = null,
    val createdAtMs: Long,
    val ttlMs: Long = 5000,
) {
    fun expired(nowMs: Long): Boolean =
        kind != ToastKind.ERROR &&
            nowMs - createdAtMs >= ttlMs

    val ariaRole: String get() = if (kind == ToastKind.ERROR) "alert" else "status"
}

data class ToastQueue(
    val toasts: List<Toast> = emptyList(),
    val maxVisible: Int = 3,
) {
    fun push(toast: Toast): ToastQueue {
        // Same message+kind collapses instead of stacking duplicates.
        val deduped =
            toasts.filterNot {
                it.message == toast.message && it.kind == toast.kind
            }
        return copy(toasts = (deduped + toast).takeLast(maxVisible * 2))
    }

    fun dismiss(id: String): ToastQueue = copy(toasts = toasts.filter { it.id != id })

    fun prune(nowMs: Long): ToastQueue = copy(toasts = toasts.filterNot { it.expired(nowMs) })

    fun visible(nowMs: Long): List<Toast> = prune(nowMs).toasts.takeLast(maxVisible)
}

data class DialogState(
    val id: String,
    val title: String,
    val body: String = "",
    val confirmLabel: String = "Confirmar",
    val cancelLabel: String = "Cancelar",
    val destructive: Boolean = false,
    val requireTypedConfirmation: String? = null,
    val typedText: String = "",
    val busy: Boolean = false,
) {
    val confirmEnabled: Boolean get() =
        !busy &&
            (requireTypedConfirmation == null || typedText == requireTypedConfirmation)

    fun type(text: String): DialogState = copy(typedText = text)

    fun setBusy(busy: Boolean): DialogState = copy(busy = busy)

    companion object {
        fun deleteProject(projectName: String): DialogState =
            DialogState(
                id = "delete-project",
                title = "Eliminar proyecto",
                body = "El proyecto va a la papelera por 30 días.",
                confirmLabel = "Eliminar",
                destructive = true,
                requireTypedConfirmation = projectName,
            )

        fun deleteAccount(): DialogState =
            DialogState(
                id = "delete-account",
                title = "Eliminar cuenta",
                body = "Se borran proyectos, videos y assets. No se puede deshacer.",
                confirmLabel = "Eliminar cuenta",
                destructive = true,
                requireTypedConfirmation = "ELIMINAR",
            )

        fun unsavedChanges(): DialogState =
            DialogState(
                id = "unsaved",
                title = "Cambios sin guardar",
                body = "¿Salir sin guardar?",
                confirmLabel = "Salir sin guardar",
                cancelLabel = "Seguir editando",
            )
    }
}

data class DialogStack(
    val dialogs: List<DialogState> = emptyList(),
) {
    val top: DialogState? get() = dialogs.lastOrNull()

    fun open(dialog: DialogState): DialogStack =
        if (dialogs.any { it.id == dialog.id }) {
            this
        } else {
            copy(dialogs = dialogs + dialog)
        }

    fun close(id: String): DialogStack = copy(dialogs = dialogs.filter { it.id != id })

    fun closeTop(): DialogStack = copy(dialogs = dialogs.dropLast(1))

    fun updateTop(transform: (DialogState) -> DialogState): DialogStack {
        val current = top ?: return this
        return copy(dialogs = dialogs.dropLast(1) + transform(current))
    }

    /** Escape closes only when the top dialog is not busy. */
    fun escape(): DialogStack = if (top?.busy == true) this else closeTop()
}

object FocusTrap {
    /** Next focusable index with wrap-around; -1 when nothing focusable. */
    fun next(
        current: Int,
        count: Int,
        backwards: Boolean,
    ): Int {
        if (count <= 0) return -1
        if (current !in 0 until count) return if (backwards) count - 1 else 0
        return if (backwards) {
            (current - 1 + count) % count
        } else {
            (current + 1) % count
        }
    }
}

data class Banner(
    val id: String,
    val kind: ToastKind,
    val message: String,
    val dismissible: Boolean = true,
    val actionLabel: String? = null,
    val actionId: String? = null,
)

object Banners {
    fun forSummary(
        summary: DashboardModel.Summary,
        locale: String = "es",
    ): List<Banner> {
        val es = locale.startsWith("es")
        val banners = mutableListOf<Banner>()
        if (summary.storageFraction >= 1.0) {
            banners +=
                Banner(
                    "storage-full",
                    ToastKind.ERROR,
                    if (es) {
                        "Almacenamiento lleno: borrá assets o mejorá el plan"
                    } else {
                        "Storage full: delete assets or upgrade"
                    },
                    dismissible = false,
                    actionLabel = if (es) "Ver planes" else "See plans",
                    actionId = "billing",
                )
        } else if (summary.storageWarning) {
            banners +=
                Banner(
                    "storage-warning",
                    ToastKind.WARNING,
                    if (es) {
                        "Usaste el ${(summary.storageFraction * 100).toInt()}% del almacenamiento"
                    } else {
                        "You used ${(summary.storageFraction * 100).toInt()}% of storage"
                    },
                    actionLabel = if (es) "Gestionar" else "Manage",
                    actionId = "assets",
                )
        }
        if (summary.pendingRenders > 0) {
            banners +=
                Banner(
                    "renders-pending",
                    ToastKind.INFO,
                    if (es) {
                        "${summary.pendingRenders} render(s) en curso"
                    } else {
                        "${summary.pendingRenders} render(s) running"
                    },
                    actionId = "renders",
                )
        }
        return banners
    }
}

object RelativeTime {
    fun format(
        atMs: Long,
        nowMs: Long,
        locale: String = "es",
    ): String {
        val es = locale.startsWith("es")
        val diffSeconds = (nowMs - atMs) / 1000
        return when {
            diffSeconds < 5 -> if (es) "ahora" else "now"
            diffSeconds < 60 -> if (es) "hace $diffSeconds s" else "${diffSeconds}s ago"
            diffSeconds < 3600 -> {
                val m = diffSeconds / 60
                if (es) "hace $m min" else "${m}m ago"
            }
            diffSeconds < 86_400 -> {
                val h = diffSeconds / 3600
                if (es) "hace $h h" else "${h}h ago"
            }
            diffSeconds < 30 * 86_400 -> {
                val d = diffSeconds / 86_400
                if (es) "hace $d d" else "${d}d ago"
            }
            else -> {
                val months = diffSeconds / (30 * 86_400)
                if (es) "hace $months mes(es)" else "${months}mo ago"
            }
        }
    }

    fun duration(ms: Long): String {
        val totalSeconds = ms / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) {
            "%d:%02d:%02d".format(h, m, s)
        } else {
            "%d:%02d".format(m, s)
        }
    }

    fun bytes(
        bytes: Long,
        locale: String = "es",
    ): String {
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        val formatted =
            if (unit == 0) {
                value.toLong().toString()
            } else {
                "%.1f".format(value)
            }
        return "$formatted ${units[unit]}"
    }
}
