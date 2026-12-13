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
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.JRootPane
import javax.swing.KeyStroke
import kotlin.math.roundToInt

private const val MAC_MAIN_WINDOW_CLOSE_ACTION_KEY = "nemessixpaste.mac.hideMainWindow"

internal fun handleMainWindowCloseShortcut(
    isMac: Boolean,
    event: KeyEvent,
    hideMainWindow: () -> Unit,
    hasBlockingModal: Boolean = false,
): Boolean {
    if (!isMac || hasBlockingModal || event.type != KeyEventType.KeyDown || event.key != Key.W) return false
    if (!event.isMetaPressed || event.isShiftPressed || event.isAltPressed || event.isCtrlPressed) return false
    hideMainWindow()
    return true
}

internal fun installMacMainWindowCloseKeyBinding(
    rootPane: JRootPane,
    shouldHandle: () -> Boolean,
    onHideMainWindow: () -> Unit,
): () -> Unit {
    val keyStroke = KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_W, InputEvent.META_DOWN_MASK)
    val inputMap = rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
    val actionMap = rootPane.actionMap
    val previousBinding = inputMap.get(keyStroke)
    val previousAction = actionMap.get(MAC_MAIN_WINDOW_CLOSE_ACTION_KEY)
    val action =
        object : AbstractAction() {
            override fun accept(sender: Any?): Boolean = isEnabled && shouldHandle()

            override fun actionPerformed(event: ActionEvent?) {
                if (shouldHandle()) {
                    onHideMainWindow()
                }
            }
        }
    inputMap.put(keyStroke, MAC_MAIN_WINDOW_CLOSE_ACTION_KEY)
    actionMap.put(MAC_MAIN_WINDOW_CLOSE_ACTION_KEY, action)
    return {
        if (inputMap.get(keyStroke) == MAC_MAIN_WINDOW_CLOSE_ACTION_KEY) {
            if (previousBinding != null) {
                inputMap.put(keyStroke, previousBinding)
            } else {
                inputMap.remove(keyStroke)
            }
        }
        if (actionMap.get(MAC_MAIN_WINDOW_CLOSE_ACTION_KEY) === action) {
            if (previousAction != null) {
                actionMap.put(MAC_MAIN_WINDOW_CLOSE_ACTION_KEY, previousAction)
            } else {
                actionMap.remove(MAC_MAIN_WINDOW_CLOSE_ACTION_KEY)
            }
        }
    }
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
    val showPermissionDialog =
        info.show &&
            isMac &&
            config.showGrantAccessibility &&
            (!launch.accessibilityPermissions || !launch.inputMonitoringPermissions) &&
            !permissionDismissed
    val showInstallCliDialog =
        if (!showPermissionDialog && info.show && isMac && config.showInstallCliPrompt) {
            val cli = koinInject<CliSymlinkService>()
            val state by cli.state.collectAsState()
            state == CliSymlinkState.NOT_INSTALLED
        } else {
            false
        }
    val hasBlockingMainModal = showPermissionDialog || showInstallCliDialog
    val latestHasBlockingMainModal = rememberUpdatedState(hasBlockingMainModal)
    // Initial geometry is allocated once by DesktopAppSize. Routes, hotkeys and reopening
    // must never resize/recenter an existing window or undo its maximized placement.
    Window(
        onCloseRequest = windows::hideMainWindow,
        onPreviewKeyEvent = {
            handleMainWindowCloseShortcut(
                isMac = isMac,
                event = it,
                hideMainWindow = windows::hideMainWindow,
                hasBlockingModal = latestHasBlockingMainModal.value,
            )
        },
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
            val disposeMacCloseKeyBinding =
                if (isMac) {
                    window.rootPane.apply {
                        putClientProperty("apple.awt.fullWindowContent", true)
                        putClientProperty("apple.awt.transparentTitleBar", true)
                        putClientProperty("apple.awt.windowTitleVisible", false)
                    }
                    installMacMainWindowCloseKeyBinding(
                        rootPane = window.rootPane,
                        shouldHandle = { window.isFocused && !latestHasBlockingMainModal.value },
                        onHideMainWindow = windows::hideMainWindow,
                    )
                } else {
                    if (isWindows) {
                        applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
                    }
                    null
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
                disposeMacCloseKeyBinding?.invoke()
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
                        DesktopMenuBar(hasBlockingMainModal = hasBlockingMainModal)
                    } else {
                        WindowDraggableArea { title() }
                    }
                    NemessixPasteMainWindowContent()
                    if (showPermissionDialog) {
                        GrantAccessibilityDialog {
                            permissionDismissed = true
                            configs.updateConfig("showGrantAccessibility", false)
                        }
                    } else if (showInstallCliDialog) {
                        InstallCliDialog { configs.updateConfig("showInstallCliPrompt", false) }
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
