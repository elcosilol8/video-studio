package com.rotalex.videostudio.shared

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private const val DRAWER_WIDTH_DP: Int = 264

internal fun StudioSection.glyph(): String =
    when (this) {
        StudioSection.Projects -> "▦"
        StudioSection.Editor -> "▶"
        StudioSection.Jobs -> "☰"
        StudioSection.Settings -> "⚙"
        StudioSection.About -> "ⓘ"
    }

/**
 * The redesigned, adaptive app shell shared by Android, desktop
 * and web. Navigation chrome follows the window class (bottom
 * bar on compact, rail on medium, permanent drawer on expanded)
 * and every section is always reachable: with no server the
 * shell renders the complete placeholder UI — sample projects,
 * jobs and editor, each badged as example data, server actions
 * disabled with a visible reason and a connect CTA — and real
 * data replaces the sample wholesale once connected.
 */
@Composable
fun StudioAppShell(
    config: StudioAppConfig,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val state = remember(config) { StudioAppState(config, scope) }
    LaunchedEffect(state) {
        if (config.loadOnStart) state.refresh()
    }
    val dark = state.themeMode.isDark(isSystemInDarkTheme())
    val scheme =
        if (dark) {
            config.darkScheme ?: StudioDarkColorScheme
        } else {
            config.lightScheme ?: StudioLightColorScheme
        }
    StudioTheme(colorScheme = scheme) {
        Surface(modifier = modifier.fillMaxSize()) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                ShellChrome(state, studioWindowClass(maxWidth.value.toInt()))
            }
        }
    }
}

@Composable
private fun ShellChrome(
    state: StudioAppState,
    windowClass: StudioWindowClass,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        ShellTopBar(state)
        state.notice?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Row(modifier = Modifier.weight(1f)) {
            when (windowClass) {
                StudioWindowClass.Expanded -> {
                    ShellDrawer(state)
                    VerticalDivider()
                }

                StudioWindowClass.Medium -> {
                    ShellRail(state)
                    VerticalDivider()
                }

                StudioWindowClass.Compact -> {
                    Unit
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                ShellSection(state)
            }
        }
        if (windowClass == StudioWindowClass.Compact) {
            ShellBottomBar(state)
        }
    }
}

@Composable
private fun ShellSection(state: StudioAppState) {
    when (state.section) {
        StudioSection.Projects -> ProjectsSection(state)
        StudioSection.Editor -> EditorSection(state)
        StudioSection.Jobs -> JobsSection(state)
        StudioSection.Settings -> SettingsSection(state)
        StudioSection.About -> AboutSection(state)
    }
}

@Composable
private fun ShellTopBar(state: StudioAppState) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    state.section.label,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("app-title").semantics { heading() },
                )
                Text(
                    state.phase.statusLabel() + " · " + state.connection.serverUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .testTag("connection-status")
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = "Estado de conexión: " + state.phase.statusLabel()
                            },
                )
            }
            if (state.phase.serverActionsEnabled) {
                OutlinedButton(onClick = { state.refresh() }) { Text("Actualizar") }
            } else if (state.section != StudioSection.Settings) {
                Button(
                    onClick = { state.section = StudioSection.Settings },
                    modifier = Modifier.testTag("connect-cta"),
                ) { Text("Conectar") }
            }
        }
    }
}

@Composable
private fun ShellBottomBar(state: StudioAppState) {
    NavigationBar(modifier = Modifier.testTag("bottom-nav")) {
        StudioSection.entries.forEach { target ->
            NavigationBarItem(
                selected = state.section == target,
                onClick = { state.section = target },
                icon = { Text(target.glyph()) },
                label = { Text(target.label, maxLines = 1) },
                modifier =
                    Modifier
                        .testTag("nav-" + target.name)
                        .semantics { contentDescription = target.description },
            )
        }
    }
}

@Composable
private fun ShellRail(state: StudioAppState) {
    NavigationRail(modifier = Modifier.testTag("nav-rail")) {
        Spacer(modifier = Modifier.height(12.dp))
        StudioSection.entries.forEach { target ->
            NavigationRailItem(
                selected = state.section == target,
                onClick = { state.section = target },
                icon = { Text(target.glyph()) },
                label = { Text(target.label, maxLines = 1) },
                modifier =
                    Modifier
                        .testTag("nav-" + target.name)
                        .semantics { contentDescription = target.description },
            )
        }
    }
}

@Composable
private fun ShellDrawer(state: StudioAppState) {
    Column(
        modifier =
            Modifier
                .width(DRAWER_WIDTH_DP.dp)
                .fillMaxHeight()
                .padding(16.dp)
                .testTag("nav-drawer"),
    ) {
        Text("Video Studio", style = MaterialTheme.typography.headlineSmall)
        Text(
            state.phase.statusLabel(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        StudioSection.entries.forEach { target ->
            DrawerItem(state, target)
            Spacer(modifier = Modifier.height(8.dp))
        }
        Spacer(modifier = Modifier.weight(1f))
        HorizontalDivider()
        Text(
            state.connection.serverUrl,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun DrawerItem(
    state: StudioAppState,
    target: StudioSection,
) {
    val label = target.glyph() + "  " + target.label
    val itemModifier =
        Modifier
            .fillMaxWidth()
            .testTag("nav-" + target.name)
            .semantics { contentDescription = target.description }
    if (state.section == target) {
        Button(onClick = { state.section = target }, modifier = itemModifier) {
            Text(label, modifier = Modifier.fillMaxWidth())
        }
    } else {
        OutlinedButton(onClick = { state.section = target }, modifier = itemModifier) {
            Text(label, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** Banner shown atop placeholder sections, with connect CTA. */
@Composable
internal fun PlaceholderBanner(state: StudioAppState) {
    if (!state.phase.showsPlaceholder) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().testTag("placeholder-banner"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(12.dp),
        ) {
            Text(
                StudioSampleData.BANNER,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { state.section = StudioSection.Settings },
                modifier = Modifier.padding(start = 12.dp).testTag("banner-connect"),
            ) { Text("Conectar") }
        }
    }
}

/** "Ejemplo" badge marking sample items in placeholder mode. */
@Composable
internal fun SampleBadge() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            StudioSampleData.BADGE,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier =
                Modifier
                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    .semantics { contentDescription = "Dato de ejemplo, no es real" },
        )
    }
}
