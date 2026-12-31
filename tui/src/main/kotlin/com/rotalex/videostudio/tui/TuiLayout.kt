package com.rotalex.videostudio.tui

private const val WIDE_MIN_COLUMNS = 120
private const val WIDE_MIN_ROWS = 28
private const val MEDIUM_MIN_COLUMNS = 84
private const val MEDIUM_MIN_ROWS = 22
private const val ELLIPSIS = "…"

/**
 * How the five panels are arranged for one terminal size.
 *
 * [Wide] and [Medium] show every panel in a two-column grid; [Compact]
 * shows the focused panel full-width under the tab bar so a small
 * terminal (or a split pane) stays readable instead of squeezing five
 * boxes into noise.
 */
enum class TuiLayoutMode {
    Wide,
    Medium,
    Compact,
}

/** Picks the layout mode for a terminal of [columns] by [rows] cells. */
fun tuiLayoutMode(
    columns: Int,
    rows: Int,
): TuiLayoutMode =
    when {
        columns >= WIDE_MIN_COLUMNS && rows >= WIDE_MIN_ROWS -> TuiLayoutMode.Wide
        columns >= MEDIUM_MIN_COLUMNS && rows >= MEDIUM_MIN_ROWS -> TuiLayoutMode.Medium
        else -> TuiLayoutMode.Compact
    }

/**
 * The visible row window of one panel: at most [capacity] rows, always
 * containing [selected], scrolling only as far as the selection forces.
 */
fun visibleWindow(
    rowCount: Int,
    selected: Int,
    capacity: Int,
): IntRange {
    if (rowCount <= 0 || capacity <= 0) return IntRange.EMPTY
    val size = minOf(rowCount, capacity)
    val clampedSelected = selected.coerceIn(0, rowCount - 1)
    val start = (clampedSelected - size + 1).coerceIn(0, rowCount - size)
    return start until start + size
}

/** Truncates [text] to at most [width] cells, ending with an ellipsis. */
fun truncateToWidth(
    text: String,
    width: Int,
): String =
    when {
        width <= 0 -> ""
        text.length <= width -> text
        width == 1 -> ELLIPSIS
        else -> text.take(width - 1) + ELLIPSIS
    }

/** Pads or truncates [text] to exactly [width] cells. */
fun padToWidth(
    text: String,
    width: Int,
): String {
    val truncated = truncateToWidth(text, width)
    return truncated + " ".repeat((width - truncated.length).coerceAtLeast(0))
}

/** The `3-7/12` scroll label for [window] over [rowCount] rows, or empty. */
fun windowLabel(
    window: IntRange,
    rowCount: Int,
): String =
    if (rowCount > 0 && !window.isEmpty() && window.count() < rowCount) {
        " ${window.first + 1}-${window.last + 1}/$rowCount"
    } else {
        ""
    }

/**
 * One panel border line of exactly [width] cells.
 *
 * The top border carries the panel title, its tab number and the
 * [rangeLabel] scroll range so scrolling is never silent. [focused]
 * panels get a heavy border, the rest a light one.
 */
fun panelBorderLine(
    panel: TuiPanel,
    width: Int,
    focused: Boolean,
    top: Boolean,
    rangeLabel: String = "",
): String {
    val corners =
        when {
            top && focused -> "┏" to "┓"
            top -> "╭" to "╮"
            focused -> "┗" to "┛"
            else -> "╰" to "╯"
        }
    val fill = if (focused) "━" else "─"
    val label = if (top) " ${panel.ordinal + 1} ${panel.title}$rangeLabel " else ""
    val inner = width - 2
    val body =
        if (label.length >= inner) {
            truncateToWidth(label, inner)
        } else {
            label + fill.repeat(inner - label.length)
        }
    return corners.first + body + corners.second
}
