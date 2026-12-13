package com.destroyedteam.nemessixpaste.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.app.DesktopAppSize
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.cli.CliSymlinkService
import com.destroyedteam.nemessixpaste.cli.CliSymlinkState
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.applyWindowsDwmWindowChrome
import com.destroyedteam.nemessixpaste.ui.DesktopContext.MainWindowContext
import com.destroyedteam.nemessixpaste.ui.base.RecallBrandMark
import com.destroyedteam.nemessixpaste.ui.management.*
import com.destroyedteam.nemessixpaste.ui.settings.GrantAccessibilityDialog
import com.destroyedteam.nemessixpaste.ui.settings.InstallCliDialog
import org.koin.compose.koinInject
import java.awt.Desktop
import java.awt.Dimension
import java.awt.desktop.AppReopenedListener
import kotlin.math.roundToInt

internal fun handleMainWindowCloseShortcut(
    isMac: Boolean,
    event: KeyEvent,
    hideMainWindow: () -> Unit,
): Boolean {
    if (!isMac || event.type != KeyEventType.KeyDown || event.key != Key.W) return false
    if (!event.isMetaPressed || event.isShiftPressed || event.isAltPressed || event.isCtrlPressed) return false
    hideMainWindow()
    return true
}

/** A single resizable management window, independent of route and reveal count. */
@Composable
fun MainWindow(windowIcon: Painter?) {
    val launch = koinInject<DesktopAppLaunchState>()
    val appSize = koinInject<DesktopAppSize>()
    val windows = koinInject<DesktopAppWindowManager>()
    val screens = koinInject<DesktopScreenProvider>()
    val configs = koinInject<DesktopConfigManager>()
    val text = koinInject<GlobalCopywriter>()
    val platform = koinInject<Platform>()
    val info by windows.mainWindowInfo.collectAsState()
    val alwaysOnTop by windows.alwaysOnTopMainWindow.collectAsState()
    val config by configs.config.collectAsState()
    val isMac = platform.isMacos()
    val isWindows = platform.isWindows()
    val isCurrentThemeDark = LocalThemeState.current.isCurrentThemeDark
    val target =
        when {
            isMac -> "macos"
            isWindows -> "windows"
            else -> "linux-generic"
        }
    var permissionDismissed by remember { mutableStateOf(false) }
    // Initial geometry is allocated once by DesktopAppSize. Routes, hotkeys and reopening
    // must never resize/recenter an existing window or undo its maximized placement.
    Window(
        onCloseRequest = windows::hideMainWindow,
        onPreviewKeyEvent = { handleMainWindowCloseShortcut(isMac, it, windows::hideMainWindow) },
        visible = info.show,
        state = info.state,
        title = windows.mainWindowTitle,
        icon = windowIcon,
        alwaysOnTop = alwaysOnTop,
        resizable = true,
        undecorated = !isMac,
    ) {
        if (isWindows) {
            LaunchedEffect(window, isCurrentThemeDark, info.show) {
                applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
            }
        }

        DisposableEffect(window) {
            windows.mainComposeWindow = window
            windows.managementReopenHandler =
                { trigger -> screens.reopenManagement { windows.showMainWindow(trigger) } }
            if (isMac) {
                window.rootPane.apply {
                    putClientProperty("apple.awt.fullWindowContent", true)
                    putClientProperty("apple.awt.transparentTitleBar", true)
                    putClientProperty("apple.awt.windowTitleVisible", false)
                }
            } else if (isWindows) {
                applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
            }
            val clamped = appSize.getClampedSettingsWindowSize()
            window.minimumSize =
                Dimension(
                    minOf(DesktopAppSize.SETTINGS_MIN_WINDOW_SIZE.width, clamped.width).value.roundToInt(),
                    minOf(DesktopAppSize.SETTINGS_MIN_WINDOW_SIZE.height, clamped.height).value.roundToInt(),
                )
            val desktop = if (isMac && Desktop.isDesktopSupported()) Desktop.getDesktop() else null
            val reopened =
                AppReopenedListener { screens.reopenManagement { windows.showMainWindow(WindowTrigger.SYSTEM) } }
            val observesReopen = desktop?.isSupported(Desktop.Action.APP_EVENT_REOPENED) == true
            if (observesReopen) desktop?.addAppEventListener(reopened)
            onDispose {
                if (observesReopen) desktop?.removeAppEventListener(reopened)
                windows.managementReopenHandler = null
                windows.mainComposeWindow = null
            }
        }
        MainWindowContext(info) {
            ManagementTheme(target) {
                val palette = LocalManagementPalette.current
                Column(Modifier.fillMaxSize().background(palette.window).testTag("management.window")) {
                    val title: @Composable () -> Unit = {
                        ManagementWindowTitlebar(
                            isMac = isMac,
                            title = windows.mainWindowTitle,
                            palette = palette,
                            minimizeLabel = text.getText("management_minimize"),
                            maximizeLabel = text.getText("management_maximize"),
                            hideLabel = text.getText("hide_window"),
                            onMinimize = { info.state.isMinimized = true },
                            onToggleZoom = {
                                info.state.placement =
                                    if (info.state.placement == WindowPlacement.Maximized) {
                                        WindowPlacement.Floating
                                    } else {
                                        WindowPlacement.Maximized
                                    }
                            },
                            onHide = windows::hideMainWindow,
                        )
                    }
                    if (isMac) {
                        title()
                        DesktopMenuBar()
                    } else {
                        WindowDraggableArea { title() }
                    }
                    NemessixPasteMainWindowContent()
                    val permission =
                        info.show &&
                            isMac &&
                            config.showGrantAccessibility &&
                            (!launch.accessibilityPermissions || !launch.inputMonitoringPermissions) &&
                            !permissionDismissed
                    if (permission) {
                        GrantAccessibilityDialog {
                            permissionDismissed = true
                            configs.updateConfig("showGrantAccessibility", false)
                        }
                    } else if (info.show && isMac && config.showInstallCliPrompt) {
                        val cli = koinInject<CliSymlinkService>()
                        val state by cli.state.collectAsState()
                        if (state ==
                            CliSymlinkState.NOT_INSTALLED
                        ) {
                            InstallCliDialog { configs.updateConfig("showInstallCliPrompt", false) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ManagementWindowTitlebar(
    isMac: Boolean,
    title: String,
    palette: ManagementPalette,
    minimizeLabel: String,
    maximizeLabel: String,
    hideLabel: String,
    onMinimize: () -> Unit,
    onToggleZoom: () -> Unit,
    onHide: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (isMac) 52.dp else 46.dp)
            .testTag("management.titlebar"),
    ) {
        if (isMac) {
            Text(
                title,
                Modifier.align(Alignment.Center),
                color = palette.text,
                fontSize = 13.sp,
            )
        } else {
            Row(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RecallBrandMark(Modifier.size(20.dp))
                Text(
                    title,
                    color = palette.text,
                    fontSize = 13.sp,
                )
            }
        }
        if (!isMac) {
            Row(Modifier.align(Alignment.CenterEnd).fillMaxHeight()) {
                ManagementWindowButton(
                    "minimize-management",
                    "minimize",
                    minimizeLabel,
                    onMinimize,
                )
                ManagementWindowButton(
                    "zoom-management",
                    "maximize",
                    maximizeLabel,
                    onToggleZoom,
                )
                ManagementWindowButton(
                    "hide-management",
                    "close",
                    hideLabel,
                    onHide,
                )
            }
        }
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = palette.border)
    }
}

@Composable
private fun ManagementWindowButton(
    id: String,
    icon: String,
    label: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .width(44.dp)
            .fillMaxHeight()
            .testTag("window.$id")
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ManagementIcon(icon, Modifier.size(16.dp), LocalManagementPalette.current.text)
    }
}
