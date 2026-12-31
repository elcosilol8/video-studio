package com.rotalex.videostudio.core.engine.web

/** App-shell navigation, dashboard and settings state models (#91). The web
 *  shell (whatever framework wins) renders these; routing/deep-links, list
 *  state and settings forms are decided here and unit-tested. */
sealed interface AppRoute {
    data object Dashboard : AppRoute

    data object Projects : AppRoute

    data class Project(
        val projectId: String,
    ) : AppRoute

    data class Editor(
        val videoId: String,
    ) : AppRoute

    data object Calendar : AppRoute

    data object Assets : AppRoute

    data object Templates : AppRoute

    data class Settings(
        val section: String = "profile",
    ) : AppRoute

    data object Members : AppRoute

    data object Billing : AppRoute

    data object Trash : AppRoute

    data class Share(
        val token: String,
    ) : AppRoute

    fun path(): String =
        when (this) {
            Dashboard -> "/"
            Projects -> "/projects"
            is Project -> "/projects/$projectId"
            is Editor -> "/editor/$videoId"
            Calendar -> "/calendar"
            Assets -> "/assets"
            Templates -> "/templates"
            is Settings -> "/settings/$section"
            Members -> "/members"
            Billing -> "/billing"
            Trash -> "/trash"
            is Share -> "/s/$token"
        }

    val requiresAuth: Boolean get() = this !is Share

    companion object {
        fun parse(path: String): AppRoute? {
            val clean = path.substringBefore('?').trimEnd('/').ifEmpty { "/" }
            val parts = clean.split('/').filter { it.isNotEmpty() }
            return when {
                parts.isEmpty() -> Dashboard
                parts == listOf("projects") -> Projects
                parts.size == 2 && parts[0] == "projects" -> Project(parts[1])
                parts.size == 2 && parts[0] == "editor" -> Editor(parts[1])
                parts == listOf("calendar") -> Calendar
                parts == listOf("assets") -> Assets
                parts == listOf("templates") -> Templates
                parts == listOf("settings") -> Settings()
                parts.size == 2 && parts[0] == "settings" -> Settings(parts[1])
                parts == listOf("members") -> Members
                parts == listOf("billing") -> Billing
                parts == listOf("trash") -> Trash
                parts.size == 2 && parts[0] == "s" -> Share(parts[1])
                else -> null
            }
        }
    }
}

data class NavState(
    val route: AppRoute = AppRoute.Dashboard,
    val accountId: String? = null,
    val sidebarCollapsed: Boolean = false,
    val history: List<AppRoute> = emptyList(),
    val future: List<AppRoute> = emptyList(),
) {
    fun navigate(to: AppRoute): NavState =
        if (to == route) {
            this
        } else {
            copy(
                route = to,
                history = (history + route).takeLast(50),
                future = emptyList(),
            )
        }

    fun back(): NavState {
        val previous = history.lastOrNull() ?: return this
        return copy(
            route = previous,
            history = history.dropLast(1),
            future = listOf(route) + future,
        )
    }

    fun forward(): NavState {
        val next = future.firstOrNull() ?: return this
        return copy(
            route = next,
            future = future.drop(1),
            history = history + route,
        )
    }

    fun switchAccount(accountId: String): NavState =
        copy(
            accountId = accountId,
            route = AppRoute.Dashboard,
            history = emptyList(),
            future = emptyList(),
        )

    fun breadcrumbs(): List<Pair<String, AppRoute>> =
        when (val r = route) {
            is AppRoute.Project ->
                listOf(
                    "Proyectos" to AppRoute.Projects,
                    r.projectId to r,
                )
            is AppRoute.Editor ->
                listOf(
                    "Proyectos" to AppRoute.Projects,
                    "Editor" to r,
                )
            is AppRoute.Settings ->
                listOf(
                    "Configuración" to AppRoute.Settings(),
                    r.section to r,
                )
            else -> listOf(r.path() to r)
        }
}

data class ListState<T>(
    val items: List<T> = emptyList(),
    val query: String = "",
    val sortKey: String = "updatedAt",
    val ascending: Boolean = false,
    val viewMode: String = "grid",
    val selectedIds: Set<String> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
    val nextCursor: String? = null,
) {
    fun toggleSelect(id: String): ListState<T> =
        copy(
            selectedIds =
                if (id in selectedIds) selectedIds - id else selectedIds + id,
        )

    fun selectAll(ids: List<String>): ListState<T> = copy(selectedIds = ids.toSet())

    fun clearSelection(): ListState<T> = copy(selectedIds = emptySet())

    fun toggleSort(key: String): ListState<T> =
        if (key == sortKey) {
            copy(ascending = !ascending)
        } else {
            copy(sortKey = key, ascending = true)
        }

    val hasMore: Boolean get() = nextCursor != null
    val isEmpty: Boolean get() = items.isEmpty() && !loading && error == null
}

object DashboardModel {
    data class Summary(
        val projectCount: Int,
        val videoCount: Int,
        val rendersThisMonth: Int,
        val storageBytes: Long,
        val storageLimitBytes: Long,
        val pendingRenders: Int,
        val scheduledPosts: Int,
    ) {
        val storageFraction: Double get() =
            if (storageLimitBytes == 0L) {
                0.0
            } else {
                storageBytes.toDouble() / storageLimitBytes
            }
        val storageWarning: Boolean get() = storageFraction >= 0.85

        fun toJson() =
            jsonObj {
                "projectCount" to projectCount
                "videoCount" to videoCount
                "rendersThisMonth" to rendersThisMonth
                "storageBytes" to storageBytes
                "storageLimitBytes" to storageLimitBytes
                "storageFraction" to storageFraction
                "pendingRenders" to pendingRenders
                "scheduledPosts" to scheduledPosts
            }
    }

    fun greeting(
        hourLocal: Int,
        locale: String = "es",
    ): String {
        val es = locale.startsWith("es")
        return when (hourLocal) {
            in 5..11 -> if (es) "Buen día" else "Good morning"
            in 12..19 -> if (es) "Buenas tardes" else "Good afternoon"
            else -> if (es) "Buenas noches" else "Good evening"
        }
    }

    fun recentActivity(
        audit: List<AuditEntryDto>,
        limit: Int = 10,
    ): List<String> =
        audit.sortedByDescending { it.atMs }.take(limit).map { entry ->
            "${entry.action} ${entry.targetType}:${entry.targetId}"
        }
}

data class UserSettings(
    val locale: String = "es",
    val theme: String = "system",
    val density: String = "comfortable",
    val defaultFps: Int = 30,
    val defaultWidth: Int = 1080,
    val defaultHeight: Int = 1920,
    val autosaveSeconds: Int = 5,
    val snapEnabled: Boolean = true,
    val snapThresholdPx: Int = 8,
    val proxyPreview: Boolean = true,
    val emailNotifications: Boolean = true,
    val renderDoneNotifications: Boolean = true,
    val weeklyDigest: Boolean = false,
) {
    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (locale !in setOf("es", "en")) issues += "locale must be es or en"
        if (theme !in setOf("light", "dark", "system")) issues += "unknown theme"
        if (density !in setOf("comfortable", "compact")) issues += "unknown density"
        if (defaultFps !in setOf(24, 25, 30, 50, 60)) issues += "unsupported fps"
        if (defaultWidth !in 240..7680 || defaultHeight !in 240..7680) {
            issues += "canvas size out of range"
        }
        if (autosaveSeconds !in 2..120) issues += "autosave interval out of range"
        if (snapThresholdPx !in 1..32) issues += "snap threshold out of range"
        return issues
    }

    fun toJson() =
        jsonObj {
            "locale" to locale
            "theme" to theme
            "density" to density
            "defaultFps" to defaultFps
            "defaultWidth" to defaultWidth
            "defaultHeight" to defaultHeight
            "autosaveSeconds" to autosaveSeconds
            "snapEnabled" to snapEnabled
            "snapThresholdPx" to snapThresholdPx
            "proxyPreview" to proxyPreview
            "emailNotifications" to emailNotifications
            "renderDoneNotifications" to renderDoneNotifications
            "weeklyDigest" to weeklyDigest
        }

    companion object {
        fun fromJson(obj: JsonObject): UserSettings {
            val base = UserSettings()
            return base.copy(
                locale = obj.string("locale") ?: base.locale,
                theme = obj.string("theme") ?: base.theme,
                density = obj.string("density") ?: base.density,
                defaultFps = obj.long("defaultFps")?.toInt() ?: base.defaultFps,
                defaultWidth = obj.long("defaultWidth")?.toInt() ?: base.defaultWidth,
                defaultHeight = obj.long("defaultHeight")?.toInt() ?: base.defaultHeight,
                autosaveSeconds = obj.long("autosaveSeconds")?.toInt() ?: base.autosaveSeconds,
                snapEnabled = obj.bool("snapEnabled") ?: base.snapEnabled,
                snapThresholdPx = obj.long("snapThresholdPx")?.toInt() ?: base.snapThresholdPx,
                proxyPreview = obj.bool("proxyPreview") ?: base.proxyPreview,
                emailNotifications = obj.bool("emailNotifications") ?: base.emailNotifications,
                renderDoneNotifications =
                    obj.bool("renderDoneNotifications")
                        ?: base.renderDoneNotifications,
                weeklyDigest = obj.bool("weeklyDigest") ?: base.weeklyDigest,
            )
        }
    }
}

object UploadClient {
    data class Plan(
        val chunkSizeBytes: Int,
        val chunkCount: Int,
        val totalBytes: Long,
    ) {
        fun chunkRange(index: Int): LongRange {
            val start = index.toLong() * chunkSizeBytes
            val end = minOf(totalBytes, start + chunkSizeBytes) - 1
            return start..end
        }
    }

    fun plan(
        totalBytes: Long,
        chunkSizeBytes: Int = 4 * 1024 * 1024,
    ): Plan {
        require(totalBytes > 0 && chunkSizeBytes > 0)
        val count = ((totalBytes + chunkSizeBytes - 1) / chunkSizeBytes).toInt()
        return Plan(chunkSizeBytes, count, totalBytes)
    }

    data class Progress(
        val uploadedBytes: Long,
        val totalBytes: Long,
        val startedAtMs: Long,
        val nowMs: Long,
    ) {
        val fraction: Double get() =
            if (totalBytes == 0L) 1.0 else uploadedBytes.toDouble() / totalBytes
        val bytesPerSecond: Double get() {
            val elapsed = (nowMs - startedAtMs) / 1000.0
            return if (elapsed <= 0) 0.0 else uploadedBytes / elapsed
        }
        val etaMs: Long? get() {
            val rate = bytesPerSecond
            if (rate <= 0) return null
            return ((totalBytes - uploadedBytes) / rate * 1000).toLong()
        }
    }

    fun missingChunks(
        plan: Plan,
        received: Set<Int>,
    ): List<Int> = (0 until plan.chunkCount).filter { it !in received }

    fun acceptFile(
        name: String,
        sizeBytes: Long,
        maxBytes: Long,
    ): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        val known =
            setOf(
                "mp4",
                "mov",
                "webm",
                "mkv",
                "mp3",
                "wav",
                "m4a",
                "ogg",
                "png",
                "jpg",
                "jpeg",
                "webp",
                "gif",
                "svg",
                "ttf",
                "otf",
                "woff2",
                "srt",
                "vtt",
                "json",
            )
        if (ext !in known) return "unsupported file type .$ext"
        if (sizeBytes > maxBytes) return "file exceeds ${maxBytes / (1024 * 1024)} MB limit"
        if (sizeBytes == 0L) return "empty file"
        return null
    }
}
