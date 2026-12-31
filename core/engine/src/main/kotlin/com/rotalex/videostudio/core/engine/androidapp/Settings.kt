package com.rotalex.videostudio.core.engine.androidapp

/**
 * App settings model: typed preferences, validation, schema migration and
 * the settings-screen structure. Persistence is DataStore (typed, with a
 * serializer) behind [SettingsRepository]; this file is the schema and the
 * migration logic, both testable without Android.
 */
public enum class ThemeMode { SYSTEM, LIGHT, DARK }

public enum class AppLanguage { SYSTEM, ENGLISH, SPANISH, PORTUGUESE }

public enum class DefaultResolution(
    val heightPx: Int,
) {
    P480(480),
    P720(720),
    P1080(1080),
    P1440(1440),
    P2160(2160),
}

public data class AppSettings(
    public val schemaVersion: Int = CURRENT_SCHEMA,
    public val theme: ThemeMode = ThemeMode.SYSTEM,
    public val language: AppLanguage = AppLanguage.SYSTEM,
    public val dynamicColor: Boolean = true,
    public val defaultResolution: DefaultResolution = DefaultResolution.P1080,
    public val defaultFps: Int = 30,
    public val renderTarget: RenderTarget = RenderTarget.LOCAL_DEVICE,
    public val renderPolicy: RenderPolicy = RenderPolicy(),
    public val networkPreferences: NetworkPreferences = NetworkPreferences(),
    public val notificationPreferences: NotificationPreferences = NotificationPreferences(),
    public val autosaveEnabled: Boolean = true,
    public val autosaveDebounceMs: Long = EditorReducer.AUTOSAVE_DEBOUNCE_MS,
    public val snapEnabledDefault: Boolean = true,
    public val hapticsEnabled: Boolean = true,
    public val analyticsEnabled: Boolean = false,
    public val crashReportsEnabled: Boolean = true,
    public val cacheLimitBytes: Long = 1 * Bytes.GB,
    public val keepScreenOnWhileRendering: Boolean = false,
    public val onboardingDone: Boolean = false,
    public val lastSeenVersion: String? = null,
) {
    public fun validated(): AppSettings =
        copy(
            defaultFps = defaultFps.coerceIn(1, 120),
            autosaveDebounceMs = autosaveDebounceMs.coerceIn(500, 30_000),
            cacheLimitBytes = cacheLimitBytes.coerceIn(100 * Bytes.MB, 10 * Bytes.GB),
        )

    public companion object {
        public const val CURRENT_SCHEMA: Int = 4
    }
}

/**
 * Settings are stored as a flat string map (DataStore Preferences shape).
 * Encoding is explicit per field so migrations are reviewable diffs, not
 * serializer magic.
 */
public object SettingsCodec {
    public fun encode(settings: AppSettings): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["schemaVersion"] = settings.schemaVersion.toString()
        map["theme"] = settings.theme.name
        map["language"] = settings.language.name
        map["dynamicColor"] = settings.dynamicColor.toString()
        map["defaultResolution"] = settings.defaultResolution.name
        map["defaultFps"] = settings.defaultFps.toString()
        map["renderTarget"] = settings.renderTarget.name
        map["render.requireCharging"] = settings.renderPolicy.requireCharging.toString()
        map["render.minBatteryPercent"] = settings.renderPolicy.minBatteryPercent.toString()
        map["render.pauseOnThermalSevere"] =
            settings.renderPolicy.pauseOnThermalSevere.toString()
        map["render.allowOnMeteredUpload"] =
            settings.renderPolicy.allowOnMeteredUpload.toString()
        map["net.syncOnMetered"] = settings.networkPreferences.syncOnMetered.toString()
        map["net.uploadOnMetered"] = settings.networkPreferences.uploadOnMetered.toString()
        map["net.downloadAssetsOnMetered"] =
            settings.networkPreferences.downloadAssetsOnMetered.toString()
        map["net.renderUploadOnMetered"] =
            settings.networkPreferences.renderUploadOnMetered.toString()
        map["net.allowRoaming"] = settings.networkPreferences.allowRoaming.toString()
        map["net.dataSaverRespected"] =
            settings.networkPreferences.dataSaverRespected.toString()
        map["notif.renderDone"] =
            settings.notificationPreferences.renderDoneEnabled.toString()
        map["notif.collaboration"] =
            settings.notificationPreferences.collaborationEnabled.toString()
        map["notif.publishing"] =
            settings.notificationPreferences.publishingEnabled.toString()
        map["notif.groupRenders"] =
            settings.notificationPreferences.groupRenderNotifications.toString()
        settings.notificationPreferences.quietHours?.let { quiet ->
            map["notif.quietStart"] = quiet.startMinuteOfDay.toString()
            map["notif.quietEnd"] = quiet.endMinuteOfDay.toString()
        }
        map["notif.channels"] =
            settings.notificationPreferences.enabledChannels
                .joinToString(",") { it.name }
        map["autosaveEnabled"] = settings.autosaveEnabled.toString()
        map["autosaveDebounceMs"] = settings.autosaveDebounceMs.toString()
        map["snapEnabledDefault"] = settings.snapEnabledDefault.toString()
        map["hapticsEnabled"] = settings.hapticsEnabled.toString()
        map["analyticsEnabled"] = settings.analyticsEnabled.toString()
        map["crashReportsEnabled"] = settings.crashReportsEnabled.toString()
        map["cacheLimitBytes"] = settings.cacheLimitBytes.toString()
        map["keepScreenOnWhileRendering"] = settings.keepScreenOnWhileRendering.toString()
        map["onboardingDone"] = settings.onboardingDone.toString()
        settings.lastSeenVersion?.let { map["lastSeenVersion"] = it }
        return map
    }

    /** Decodes any historical schema, migrating forward. Never throws. */
    public fun decode(raw: Map<String, String>): AppSettings {
        val migrated = migrate(raw)
        val defaults = AppSettings()

        fun bool(
            key: String,
            fallback: Boolean,
        ): Boolean = migrated[key]?.toBooleanStrictOrNull() ?: fallback

        fun int(
            key: String,
            fallback: Int,
        ): Int = migrated[key]?.toIntOrNull() ?: fallback

        fun long(
            key: String,
            fallback: Long,
        ): Long = migrated[key]?.toLongOrNull() ?: fallback

        fun <T : Enum<T>> enumValue(
            key: String,
            fallback: T,
            entries: List<T>,
        ): T = entries.firstOrNull { it.name == migrated[key] } ?: fallback

        val quietStart = migrated["notif.quietStart"]?.toIntOrNull()
        val quietEnd = migrated["notif.quietEnd"]?.toIntOrNull()
        val quietHours =
            if (quietStart != null &&
                quietEnd != null &&
                quietStart in 0..1439 &&
                quietEnd in 0..1439
            ) {
                QuietHours(quietStart, quietEnd)
            } else {
                null
            }
        val channels =
            migrated["notif.channels"]
                ?.split(',')
                ?.mapNotNull { name ->
                    runCatching { NotificationChannelId.valueOf(name.trim()) }.getOrNull()
                }?.toSet()
                ?: defaults.notificationPreferences.enabledChannels

        return AppSettings(
            schemaVersion = AppSettings.CURRENT_SCHEMA,
            theme = enumValue("theme", defaults.theme, ThemeMode.entries),
            language = enumValue("language", defaults.language, AppLanguage.entries),
            dynamicColor = bool("dynamicColor", defaults.dynamicColor),
            defaultResolution = enumValue("defaultResolution", defaults.defaultResolution, DefaultResolution.entries),
            defaultFps = int("defaultFps", defaults.defaultFps),
            renderTarget = enumValue("renderTarget", defaults.renderTarget, RenderTarget.entries),
            renderPolicy =
                RenderPolicy(
                    requireCharging =
                        bool(
                            "render.requireCharging",
                            defaults.renderPolicy.requireCharging,
                        ),
                    minBatteryPercent =
                        int(
                            "render.minBatteryPercent",
                            defaults.renderPolicy.minBatteryPercent,
                        ).coerceIn(0, 100),
                    pauseOnThermalSevere =
                        bool(
                            "render.pauseOnThermalSevere",
                            defaults.renderPolicy.pauseOnThermalSevere,
                        ),
                    allowOnMeteredUpload =
                        bool(
                            "render.allowOnMeteredUpload",
                            defaults.renderPolicy.allowOnMeteredUpload,
                        ),
                ),
            networkPreferences =
                NetworkPreferences(
                    syncOnMetered = bool("net.syncOnMetered", true),
                    uploadOnMetered = bool("net.uploadOnMetered", false),
                    downloadAssetsOnMetered = bool("net.downloadAssetsOnMetered", false),
                    renderUploadOnMetered = bool("net.renderUploadOnMetered", false),
                    allowRoaming = bool("net.allowRoaming", false),
                    dataSaverRespected = bool("net.dataSaverRespected", true),
                ),
            notificationPreferences =
                NotificationPreferences(
                    enabledChannels = channels,
                    quietHours = quietHours,
                    renderDoneEnabled = bool("notif.renderDone", true),
                    collaborationEnabled = bool("notif.collaboration", true),
                    publishingEnabled = bool("notif.publishing", true),
                    groupRenderNotifications = bool("notif.groupRenders", true),
                ),
            autosaveEnabled = bool("autosaveEnabled", defaults.autosaveEnabled),
            autosaveDebounceMs = long("autosaveDebounceMs", defaults.autosaveDebounceMs),
            snapEnabledDefault = bool("snapEnabledDefault", defaults.snapEnabledDefault),
            hapticsEnabled = bool("hapticsEnabled", defaults.hapticsEnabled),
            analyticsEnabled = bool("analyticsEnabled", defaults.analyticsEnabled),
            crashReportsEnabled = bool("crashReportsEnabled", defaults.crashReportsEnabled),
            cacheLimitBytes = long("cacheLimitBytes", defaults.cacheLimitBytes),
            keepScreenOnWhileRendering =
                bool(
                    "keepScreenOnWhileRendering",
                    defaults.keepScreenOnWhileRendering,
                ),
            onboardingDone = bool("onboardingDone", defaults.onboardingDone),
            lastSeenVersion = migrated["lastSeenVersion"],
        ).validated()
    }

    /**
     * Schema history:
     *  v1: theme as "dark_mode" boolean, resolution as height int.
     *  v2: added network preferences; "wifi_only" inverted to metered flags.
     *  v3: notification channels + quiet hours.
     *  v4: render policy split out (charging/battery floor).
     */
    public fun migrate(raw: Map<String, String>): Map<String, String> {
        var map = raw.toMutableMap()
        var version = map["schemaVersion"]?.toIntOrNull() ?: 1
        if (version < 2) {
            map["theme"] =
                when (map["dark_mode"]) {
                    "true" -> ThemeMode.DARK.name
                    "false" -> ThemeMode.LIGHT.name
                    else -> ThemeMode.SYSTEM.name
                }
            map.remove("dark_mode")
            val height = map["resolution_height"]?.toIntOrNull()
            map["defaultResolution"] = DefaultResolution.entries
                .firstOrNull { it.heightPx == height }
                ?.name
                ?: DefaultResolution.P1080.name
            map.remove("resolution_height")
            version = 2
        }
        if (version < 3) {
            val wifiOnly = map["wifi_only"]?.toBooleanStrictOrNull() ?: false
            map["net.syncOnMetered"] = (!wifiOnly).toString()
            map["net.uploadOnMetered"] = "false"
            map["net.downloadAssetsOnMetered"] = "false"
            map.remove("wifi_only")
            version = 3
        }
        if (version < 4) {
            // v3 had a single "render_on_battery" toggle.
            val onBattery = map["render_on_battery"]?.toBooleanStrictOrNull() ?: true
            map["render.requireCharging"] = (!onBattery).toString()
            map["render.minBatteryPercent"] = "20"
            map.remove("render_on_battery")
            version = 4
        }
        map["schemaVersion"] = version.toString()
        return map
    }
}

/** Settings screen structure as data: sections, rows, dependencies. */
public data class SettingRow(
    public val id: String,
    public val title: String,
    public val summary: String,
    public val kind: SettingKind,
    public val enabled: Boolean = true,
    public val section: SettingsSectionId,
)

public enum class SettingKind { TOGGLE, CHOICE, SLIDER, NAVIGATE, ACTION, INFO }

public fun settingsRows(
    settings: AppSettings,
    plan: PlanTier,
    permission: NotificationPermission,
): List<SettingRow> {
    val rows = ArrayList<SettingRow>()
    rows +=
        SettingRow(
            "theme",
            "Theme",
            settings.theme.name.lowercase(),
            SettingKind.CHOICE,
            section = SettingsSectionId.GENERAL,
        )
    rows +=
        SettingRow(
            "language",
            "Language",
            settings.language.name.lowercase(),
            SettingKind.CHOICE,
            section = SettingsSectionId.GENERAL,
        )
    rows +=
        SettingRow(
            "dynamicColor",
            "Dynamic color",
            "Use wallpaper colors",
            SettingKind.TOGGLE,
            section = SettingsSectionId.GENERAL,
        )
    rows +=
        SettingRow(
            "defaultResolution",
            "Default export resolution",
            "${settings.defaultResolution.heightPx}p" +
                if (settings.defaultResolution.heightPx > plan.maxResolutionHeight) {
                    " (needs upgrade)"
                } else {
                    ""
                },
            SettingKind.CHOICE,
            section = SettingsSectionId.RENDER,
        )
    rows +=
        SettingRow(
            "renderTarget",
            "Render on",
            if (settings.renderTarget == RenderTarget.LOCAL_DEVICE) "This device" else "Cloud",
            SettingKind.CHOICE,
            section = SettingsSectionId.RENDER,
        )
    rows +=
        SettingRow(
            "requireCharging",
            "Only render while charging",
            "",
            SettingKind.TOGGLE,
            section = SettingsSectionId.RENDER,
        )
    rows +=
        SettingRow(
            "minBattery",
            "Minimum battery to render",
            "${settings.renderPolicy.minBatteryPercent}%",
            SettingKind.SLIDER,
            enabled = !settings.renderPolicy.requireCharging,
            section = SettingsSectionId.RENDER,
        )
    rows +=
        SettingRow(
            "cacheLimit",
            "Cache limit",
            Bytes.format(settings.cacheLimitBytes),
            SettingKind.SLIDER,
            section = SettingsSectionId.STORAGE,
        )
    rows +=
        SettingRow(
            "clearCache",
            "Clear cache",
            "",
            SettingKind.ACTION,
            section = SettingsSectionId.STORAGE,
        )
    rows +=
        SettingRow(
            "notifications",
            "Notifications",
            when (permission) {
                NotificationPermission.GRANTED, NotificationPermission.NOT_REQUIRED -> "On"
                NotificationPermission.NOT_ASKED -> "Not asked yet"
                else -> "Off in system settings"
            },
            SettingKind.NAVIGATE,
            section = SettingsSectionId.NOTIFICATIONS,
        )
    rows +=
        SettingRow(
            "quietHours",
            "Quiet hours",
            settings.notificationPreferences.quietHours?.let {
                "${it.startMinuteOfDay / 60}:00 – ${it.endMinuteOfDay / 60}:00"
            } ?: "Off",
            SettingKind.NAVIGATE,
            section = SettingsSectionId.NOTIFICATIONS,
        )
    rows +=
        SettingRow(
            "syncOnMetered",
            "Sync on mobile data",
            "",
            SettingKind.TOGGLE,
            section = SettingsSectionId.OFFLINE,
        )
    rows +=
        SettingRow(
            "uploadOnMetered",
            "Upload on mobile data",
            "",
            SettingKind.TOGGLE,
            section = SettingsSectionId.OFFLINE,
        )
    rows +=
        SettingRow(
            "analytics",
            "Share usage analytics",
            "Off by default",
            SettingKind.TOGGLE,
            section = SettingsSectionId.GENERAL,
        )
    rows +=
        SettingRow(
            "about",
            "About",
            settings.lastSeenVersion ?: "",
            SettingKind.INFO,
            section = SettingsSectionId.ABOUT,
        )
    return rows
}
