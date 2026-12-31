package com.rotalex.videostudio.core.engine.androidapp

/**
 * Adaptive layout model: window size classes, foldable postures, navigation
 * chrome selection and pane layouts for phone/tablet/foldable/desktop-mode.
 * Mirrors Material 3 adaptive guidance (window size classes + list-detail /
 * supporting-pane patterns) as pure functions of the window metrics.
 */
public enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

public enum class HeightClass { COMPACT, MEDIUM, EXPANDED }

public data class WindowMetrics(
    public val widthDp: Int,
    public val heightDp: Int,
    public val density: Float = 1.0f,
) {
    init {
        require(widthDp > 0 && heightDp > 0) { "window size must be positive" }
    }

    public val widthClass: WidthClass
        get() =
            when {
                widthDp < 600 -> WidthClass.COMPACT
                widthDp < 840 -> WidthClass.MEDIUM
                else -> WidthClass.EXPANDED
            }

    public val heightClass: HeightClass
        get() =
            when {
                heightDp < 480 -> HeightClass.COMPACT
                heightDp < 900 -> HeightClass.MEDIUM
                else -> HeightClass.EXPANDED
            }

    public val isLandscape: Boolean get() = widthDp > heightDp
    public val aspectRatio: Float get() = widthDp.toFloat() / heightDp
}

public enum class FoldPosture {
    FLAT,
    HALF_OPENED_HORIZONTAL,
    HALF_OPENED_VERTICAL,
    UNKNOWN,
}

public data class FoldInfo(
    public val posture: FoldPosture = FoldPosture.FLAT,
    public val hingeWidthDp: Int = 0,
    public val isSeparating: Boolean = false,
) {
    public val isTabletop: Boolean get() = posture == FoldPosture.HALF_OPENED_HORIZONTAL
    public val isBook: Boolean get() = posture == FoldPosture.HALF_OPENED_VERTICAL
}

public enum class NavigationChrome { BOTTOM_BAR, NAVIGATION_RAIL, NAVIGATION_DRAWER }

public fun navigationChromeFor(metrics: WindowMetrics): NavigationChrome =
    when (metrics.widthClass) {
        WidthClass.COMPACT -> NavigationChrome.BOTTOM_BAR
        WidthClass.MEDIUM -> NavigationChrome.NAVIGATION_RAIL
        WidthClass.EXPANDED -> NavigationChrome.NAVIGATION_DRAWER
    }

public enum class PaneLayout {
    /** One pane at a time (phone portrait). */
    SINGLE,

    /** List + detail side by side. */
    LIST_DETAIL,

    /** Main content + supporting pane (editor + inspector). */
    SUPPORTING_PANE,

    /** Preview above, controls below (tabletop foldable). */
    TABLETOP,
}

public fun paneLayoutFor(
    metrics: WindowMetrics,
    fold: FoldInfo,
    destination: Destination,
): PaneLayout {
    if (fold.isTabletop) return PaneLayout.TABLETOP
    return when (destination) {
        is Destination.Editor, is Destination.PresetGallery ->
            if (metrics.widthClass == WidthClass.EXPANDED) {
                PaneLayout.SUPPORTING_PANE
            } else {
                PaneLayout.SINGLE
            }
        is Destination.ProjectList, is Destination.AssetLibrary,
        is Destination.RenderQueue, is Destination.ProjectDetail,
        ->
            if (metrics.widthClass == WidthClass.COMPACT) {
                PaneLayout.SINGLE
            } else {
                PaneLayout.LIST_DETAIL
            }
        else -> PaneLayout.SINGLE
    }
}

/** Grid columns for project/asset grids at each width. */
public fun gridColumnsFor(
    metrics: WindowMetrics,
    minCellDp: Int = 160,
): Int {
    require(minCellDp > 0) { "cell size must be positive" }
    val chromeDp =
        when (navigationChromeFor(metrics)) {
            NavigationChrome.BOTTOM_BAR -> 0
            NavigationChrome.NAVIGATION_RAIL -> 80
            NavigationChrome.NAVIGATION_DRAWER -> 280
        }
    val available = metrics.widthDp - chromeDp - 32 // screen padding
    return (available / minCellDp).coerceIn(2, 8)
}

/** Editor layout regions, sized for the current window. */
public data class EditorLayout(
    public val previewHeightFraction: Float,
    public val timelineHeightDp: Int,
    public val inspectorVisible: Boolean,
    public val inspectorWidthDp: Int,
    public val toolbarCompact: Boolean,
)

public fun editorLayoutFor(
    metrics: WindowMetrics,
    fold: FoldInfo,
): EditorLayout =
    when {
        fold.isTabletop ->
            EditorLayout(
                previewHeightFraction = 0.5f,
                timelineHeightDp = 160,
                inspectorVisible = false,
                inspectorWidthDp = 0,
                toolbarCompact = true,
            )
        metrics.widthClass == WidthClass.EXPANDED ->
            EditorLayout(
                previewHeightFraction = 0.62f,
                timelineHeightDp = 220,
                inspectorVisible = true,
                inspectorWidthDp = 320,
                toolbarCompact = false,
            )
        metrics.widthClass == WidthClass.MEDIUM ->
            EditorLayout(
                previewHeightFraction = 0.55f,
                timelineHeightDp = 190,
                inspectorVisible = false,
                inspectorWidthDp = 0,
                toolbarCompact = false,
            )
        metrics.isLandscape ->
            EditorLayout(
                previewHeightFraction = 0.7f,
                timelineHeightDp = 120,
                inspectorVisible = false,
                inspectorWidthDp = 0,
                toolbarCompact = true,
            )
        else ->
            EditorLayout(
                previewHeightFraction = 0.48f,
                timelineHeightDp = 180,
                inspectorVisible = false,
                inspectorWidthDp = 0,
                toolbarCompact = true,
            )
    }

/**
 * Accessibility model: font scale, touch targets, motion reduction and
 * content descriptions policy. Checked in tests so regressions are caught
 * before they reach a device.
 */
public data class AccessibilitySettings(
    public val fontScale: Float = 1.0f,
    public val reduceMotion: Boolean = false,
    public val highContrast: Boolean = false,
    public val screenReaderEnabled: Boolean = false,
    public val boldText: Boolean = false,
) {
    public val largeText: Boolean get() = fontScale >= 1.3f

    /** Minimum touch target: 48dp, growing with font scale. */
    public val minTouchTargetDp: Int
        get() = if (fontScale > 1.0f) (48 * fontScale).toInt().coerceAtMost(64) else 48

    /** Animation duration multiplier honouring reduce-motion. */
    public fun animationDurationMs(baseMs: Long): Long = if (reduceMotion) 0 else baseMs

    /** Whether decorative looping animations may run. */
    public val allowDecorativeAnimation: Boolean get() = !reduceMotion
}

/** Contrast ratio (WCAG 2.x) for a foreground/background pair. */
public fun contrastRatio(
    foregroundArgb: Long,
    backgroundArgb: Long,
): Double {
    fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val srgb = ((argb shr shift) and 0xFF) / 255.0
            return if (srgb <= 0.03928) {
                srgb / 12.92
            } else {
                Math.pow((srgb + 0.055) / 1.055, 2.4)
            }
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
    val l1 = luminance(foregroundArgb)
    val l2 = luminance(backgroundArgb)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

public fun meetsContrastAa(
    foregroundArgb: Long,
    backgroundArgb: Long,
    largeText: Boolean,
): Boolean = contrastRatio(foregroundArgb, backgroundArgb) >= if (largeText) 3.0 else 4.5

/** Safe-area insets model (status bar, nav bar, cutout, IME). */
public data class SafeInsets(
    public val topDp: Int = 0,
    public val bottomDp: Int = 0,
    public val leftDp: Int = 0,
    public val rightDp: Int = 0,
    public val imeBottomDp: Int = 0,
) {
    public val effectiveBottomDp: Int get() = maxOf(bottomDp, imeBottomDp)
    public val keyboardVisible: Boolean get() = imeBottomDp > 0

    public fun contentHeightDp(windowHeightDp: Int): Int = (windowHeightDp - topDp - effectiveBottomDp).coerceAtLeast(0)
}
