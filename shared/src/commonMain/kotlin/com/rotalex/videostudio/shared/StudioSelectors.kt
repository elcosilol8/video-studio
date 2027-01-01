package com.rotalex.videostudio.shared

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * The one single-select pattern of the studio: a horizontally
 * scrolling row of Material filter chips, exactly one selected
 * (check icon on the selected chip). Every current and future
 * selector (account, status, platform, project) uses this
 * instead of stacking chips vertically or inventing a dropdown.
 */
@Suppress("LongParameterList")
@Composable
internal fun <T> SingleSelectChipRow(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    testTag: ((T) -> String)? = null,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option) },
                label = { Text(label(option), maxLines = 1) },
                leadingIcon =
                    if (isSelected) {
                        {
                            Icon(
                                StudioIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                modifier =
                    if (testTag != null) {
                        Modifier.testTag(testTag(option))
                    } else {
                        Modifier
                    },
            )
        }
    }
}
