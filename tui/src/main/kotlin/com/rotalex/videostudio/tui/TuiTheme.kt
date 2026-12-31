package com.rotalex.videostudio.tui

import com.jakewharton.mosaic.ui.Color

/** The terminal color of one panel row kind. */
fun rowColor(kind: TuiRowKind): Color =
    when (kind) {
        TuiRowKind.Normal, TuiRowKind.Header -> Color.Unspecified
        TuiRowKind.Ok -> Color.Green
        TuiRowKind.Warning -> Color.Yellow
        TuiRowKind.Error -> Color.Red
        TuiRowKind.Disabled, TuiRowKind.Muted -> Color.Unspecified
    }
