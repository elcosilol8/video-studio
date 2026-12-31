package com.rotalex.videostudio.core.engine.androidapp

/**
 * Runtime-permission model: which permissions exist per API level, when to
 * ask, rationale copy, and graceful degradation when denied. The app is
 * designed to need as few as possible: Photo Picker instead of media
 * permissions, notifications contextual, no broad storage access.
 */
public enum class PermissionState {
    NOT_DETERMINED,
    GRANTED,
    DENIED_CAN_ASK,
    DENIED_PERMANENT,
    NOT_REQUIRED,
}

public data class PermissionInfo(
    public val permission: AppPermission,
    public val androidName: String,
    public val introducedInApi: Int,
    public val rationaleTitle: String,
    public val rationaleBody: String,
    public val degradation: String,
)

public val PERMISSION_CATALOG: Map<AppPermission, PermissionInfo> =
    mapOf(
        AppPermission.NOTIFICATIONS to
            PermissionInfo(
                permission = AppPermission.NOTIFICATIONS,
                androidName = "android.permission.POST_NOTIFICATIONS",
                introducedInApi = 33,
                rationaleTitle = "Know when renders finish",
                rationaleBody =
                    "We notify you when a render completes or needs attention. " +
                        "Nothing else.",
                degradation = "Render status stays visible in the app and inbox.",
            ),
        AppPermission.MEDIA_IMAGES to
            PermissionInfo(
                permission = AppPermission.MEDIA_IMAGES,
                androidName = "android.permission.READ_MEDIA_IMAGES",
                introducedInApi = 33,
                rationaleTitle = "Browse your photos",
                rationaleBody =
                    "Only needed for the in-app gallery; the system picker " +
                        "works without it.",
                degradation = "Use the system photo picker instead.",
            ),
        AppPermission.MEDIA_VIDEO to
            PermissionInfo(
                permission = AppPermission.MEDIA_VIDEO,
                androidName = "android.permission.READ_MEDIA_VIDEO",
                introducedInApi = 33,
                rationaleTitle = "Browse your videos",
                rationaleBody =
                    "Only needed for the in-app gallery; the system picker " +
                        "works without it.",
                degradation = "Use the system photo picker instead.",
            ),
        AppPermission.MEDIA_AUDIO to
            PermissionInfo(
                permission = AppPermission.MEDIA_AUDIO,
                androidName = "android.permission.READ_MEDIA_AUDIO",
                introducedInApi = 33,
                rationaleTitle = "Browse your audio",
                rationaleBody = "Find music and voice recordings on the device.",
                degradation = "Import audio files through the file picker.",
            ),
        AppPermission.CAMERA to
            PermissionInfo(
                permission = AppPermission.CAMERA,
                androidName = "android.permission.CAMERA",
                introducedInApi = 1,
                rationaleTitle = "Record video",
                rationaleBody = "Record clips directly into your project.",
                degradation = "Import existing videos instead.",
            ),
        AppPermission.MICROPHONE to
            PermissionInfo(
                permission = AppPermission.MICROPHONE,
                androidName = "android.permission.RECORD_AUDIO",
                introducedInApi = 1,
                rationaleTitle = "Record voice-over",
                rationaleBody = "Narrate your video without leaving the editor.",
                degradation = "Import a voice recording instead.",
            ),
        AppPermission.EXACT_ALARM to
            PermissionInfo(
                permission = AppPermission.EXACT_ALARM,
                androidName = "android.permission.SCHEDULE_EXACT_ALARM",
                introducedInApi = 31,
                rationaleTitle = "Publish on schedule",
                rationaleBody = "Scheduled posts go out at the exact time you chose.",
                degradation = "Posts may publish a few minutes late.",
            ),
    )

public data class PermissionTracker(
    public val states: Map<AppPermission, PermissionState> = emptyMap(),
    public val askCounts: Map<AppPermission, Int> = emptyMap(),
    public val apiLevel: Int = 34,
) {
    public fun stateOf(permission: AppPermission): PermissionState {
        val info = PERMISSION_CATALOG[permission]
        if (info != null && apiLevel < info.introducedInApi) {
            return PermissionState.NOT_REQUIRED
        }
        return states[permission] ?: PermissionState.NOT_DETERMINED
    }

    public fun isGranted(permission: AppPermission): Boolean =
        stateOf(permission) == PermissionState.GRANTED ||
            stateOf(permission) == PermissionState.NOT_REQUIRED

    public fun onResult(
        permission: AppPermission,
        granted: Boolean,
        shouldShowRationale: Boolean,
    ): PermissionTracker {
        val state =
            when {
                granted -> PermissionState.GRANTED
                shouldShowRationale -> PermissionState.DENIED_CAN_ASK
                else -> PermissionState.DENIED_PERMANENT
            }
        return copy(
            states = states + (permission to state),
            askCounts = askCounts + (permission to ((askCounts[permission] ?: 0) + 1)),
        )
    }

    /**
     * Ask flow: first time straight to the system dialog (after priming),
     * after one denial show rationale first, after permanent denial send
     * the user to system settings instead of asking again.
     */
    public fun askStrategy(permission: AppPermission): AskStrategy =
        when (stateOf(permission)) {
            PermissionState.GRANTED, PermissionState.NOT_REQUIRED -> AskStrategy.ALREADY_GRANTED
            PermissionState.NOT_DETERMINED -> AskStrategy.PRIME_THEN_ASK
            PermissionState.DENIED_CAN_ASK -> AskStrategy.SHOW_RATIONALE_THEN_ASK
            PermissionState.DENIED_PERMANENT -> AskStrategy.OPEN_SYSTEM_SETTINGS
        }
}

public enum class AskStrategy {
    ALREADY_GRANTED,
    PRIME_THEN_ASK,
    SHOW_RATIONALE_THEN_ASK,
    OPEN_SYSTEM_SETTINGS,
}

/**
 * Feature availability given permissions: every feature degrades to a
 * working alternative instead of a dead end.
 */
public enum class GatedFeature {
    RENDER_NOTIFICATIONS,
    IN_APP_GALLERY,
    RECORD_VIDEO,
    VOICE_OVER,
    EXACT_SCHEDULING,
}

public data class FeatureAvailability(
    public val available: Boolean,
    public val missingPermission: AppPermission?,
    public val alternative: String?,
)

public fun featureAvailability(
    feature: GatedFeature,
    tracker: PermissionTracker,
): FeatureAvailability {
    val permission =
        when (feature) {
            GatedFeature.RENDER_NOTIFICATIONS -> AppPermission.NOTIFICATIONS
            GatedFeature.IN_APP_GALLERY -> AppPermission.MEDIA_VIDEO
            GatedFeature.RECORD_VIDEO -> AppPermission.CAMERA
            GatedFeature.VOICE_OVER -> AppPermission.MICROPHONE
            GatedFeature.EXACT_SCHEDULING -> AppPermission.EXACT_ALARM
        }
    return if (tracker.isGranted(permission)) {
        FeatureAvailability(true, null, null)
    } else {
        FeatureAvailability(
            available = false,
            missingPermission = permission,
            alternative = PERMISSION_CATALOG[permission]?.degradation,
        )
    }
}

/** Recent searches and search history for the library/projects search. */
public class RecentSearches(
    private val capacity: Int = 10,
) {
    private val terms = ArrayDeque<String>()

    public fun record(term: String) {
        val cleaned = term.trim()
        if (cleaned.length < 2) return
        terms.removeAll { it.equals(cleaned, ignoreCase = true) }
        terms.addFirst(cleaned)
        while (terms.size > capacity) terms.removeLast()
    }

    public fun all(): List<String> = terms.toList()

    public fun suggestions(prefix: String): List<String> {
        val needle = prefix.trim().lowercase()
        if (needle.isEmpty()) return all()
        return terms.filter { it.lowercase().startsWith(needle) }
    }

    public fun clear() = terms.clear()

    public val size: Int get() = terms.size
}
