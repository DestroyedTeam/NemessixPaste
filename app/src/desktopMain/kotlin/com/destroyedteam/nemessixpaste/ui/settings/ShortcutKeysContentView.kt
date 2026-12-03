package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.HIDE_WINDOW
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE_LOCAL_LAST
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE_PLAIN_TEXT
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE_PRIMARY_TYPE
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE_REMOTE_LAST
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.SHOW_MAIN
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.SHOW_SEARCH
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.TOGGLE_ENCRYPT
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.TOGGLE_PASTEBOARD_MONITORING
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.listener.KeyboardKey
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandGlobalListener
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandKeyboardPaste
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandSession
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandShortcutState
import com.destroyedteam.nemessixpaste.ui.base.KeyboardView
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun ShortcutKeysContentView(
    modifier: Modifier = Modifier,
    showPermissionPrompt: Boolean = true,
) {
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val platform = koinInject<Platform>()

    var showGrantAccessibilityDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (
            showPermissionPrompt &&
            platform.isMacos() &&
            (!appLaunchState.accessibilityPermissions || !appLaunchState.inputMonitoringPermissions)
        ) {
            showGrantAccessibilityDialog = true
        }
    }

    if (showGrantAccessibilityDialog) {
        GrantAccessibilityDialog {
            showGrantAccessibilityDialog = false
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        if (WaylandSession.enabled) {
            item {
                WaylandPastePermissionRow()
            }
        }
        item {
            SectionHeader("paste_action")
        }

        item {
            SettingSectionCard {
                ShortcutKeyRow(PASTE_PLAIN_TEXT)
                SettingsDivider()
                ShortcutKeyRow(PASTE_PRIMARY_TYPE)
                SettingsDivider()
                ShortcutKeyRow(PASTE_LOCAL_LAST)
                SettingsDivider()
                ShortcutKeyRow(PASTE_REMOTE_LAST)
            }
        }

        item {
            SectionHeader("toggle_window", topPadding = medium)
        }

        item {
            SettingSectionCard {
                ShortcutKeyRow(SHOW_MAIN)
                SettingsDivider()
                ShortcutKeyRow(SHOW_SEARCH)
                SettingsDivider()
                ShortcutKeyRow(HIDE_WINDOW)
            }
        }

        item {
            SectionHeader("quick_action", topPadding = medium)
        }

        item {
            SettingSectionCard {
                ShortcutKeyRow(TOGGLE_PASTEBOARD_MONITORING)
                SettingsDivider()
                ShortcutKeyRow(TOGGLE_ENCRYPT)
            }
        }
    }
}

@Composable
private fun WaylandPastePermissionRow() {
    val service = koinInject<WaylandKeyboardPaste>()
    val state by service.status.collectAsState()
    val copywriter = koinInject<GlobalCopywriter>()
    val scope = rememberCoroutineScope()
    SettingSectionCard {
        SettingListItem(
            title = "wayland_paste_control",
            subtitle = "wayland_paste_control_desc",
            icon = null,
            trailingContent = {
                Text(
                    copywriter.getText(
                        when (state) {
                            "ready" -> "settings_permission_granted"
                            "pending" -> "management_loading"
                            else -> "accessibility_permission_btn"
                        },
                    ),
                )
            },
            onClick =
                if (state == "pending") {
                    null
                } else {
                    { scope.launch { service.authorize() } }
                },
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ShortcutKeyRow(name: String) {
    val copywriter = koinInject<GlobalCopywriter>()
    val shortcutKeys = koinInject<ShortcutKeys>()
    val shortcutKeysCore by shortcutKeys.shortcutKeysCore.collectAsState()
    val portalStatus by WaylandShortcutState.status.collectAsState()
    val listener = if (WaylandSession.enabled) koinInject<GlobalListener>() as? WaylandGlobalListener else null

    var showSetShortcutKeysDialog by remember { mutableStateOf(false) }

    if (showSetShortcutKeysDialog) {
        SetShortcutKeysDialog(name) {
            showSetShortcutKeysDialog = false
        }
    }

    SettingListItem(
        title = name,
        subtitle =
            if (listener != null && name != HIDE_WINDOW && shortcutKeysCore.keys[name]?.isNotEmpty() == true) {
                when (portalStatus.phase) {
                    "ready", "conflict" -> "wayland_shortcut_settings"
                    "pending" -> "management_loading"
                    else -> "retry"
                }
            } else {
                null
            },
        icon = null,
        trailingContent = {
            if (WaylandSession.enabled && name != HIDE_WINDOW && shortcutKeysCore.keys[name]?.isNotEmpty() == true) {
                // Show what the compositor actually granted, not an unregistered preference.
                Text(
                    text =
                        if (name in portalStatus.conflicts) {
                            copywriter.getText("shortcut_conflict")
                        } else {
                            portalStatus.bindings[name]?.takeIf { it.isNotBlank() } ?: copywriter.getText(
                                if (portalStatus.phase == "pending") "management_loading" else "unavailable",
                            )
                        },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelMedium,
                )
            } else {
                shortcutKeysCore.keys[name]?.let { keys ->
                    ShortcutKeyItemView(keys)
                } ?: run {
                    Text(
                        text = copywriter.getText("unassigned"),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        },
        onClick = {
            if (listener != null && name != HIDE_WINDOW && shortcutKeysCore.keys[name]?.isNotEmpty() == true) {
                if (portalStatus.phase in
                    setOf("ready", "pending", "conflict")
                ) {
                    listener.configure()
                } else {
                    listener.retry()
                }
            } else {
                showSetShortcutKeysDialog = true
            }
        },
    )
}

@Composable
fun ShortcutKeyItemView(keys: List<KeyboardKey>) {
    Row(
        modifier = Modifier.wrapContentSize(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        keys.forEachIndexed { index, info ->
            KeyboardView(key = info.name)
            if (index != keys.size - 1) {
                Spacer(modifier = Modifier.width(tiny))
            }
        }
    }
}
