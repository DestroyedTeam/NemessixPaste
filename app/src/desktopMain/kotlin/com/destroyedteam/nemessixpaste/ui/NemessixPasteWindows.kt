package com.destroyedteam.nemessixpaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunch
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import com.destroyedteam.nemessixpaste.app.generated.resources.application_icon
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.management.ManagementSettings
import com.destroyedteam.nemessixpaste.ui.management.openManagement
import com.destroyedteam.nemessixpaste.ui.settings.PermissionGuideHudWindow
import com.destroyedteam.nemessixpaste.ui.tray.TrayView
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

/** Frozen B first-install intent; opening management must not open pairing admission. */
internal fun firstLaunchManagementRoute(): Route = ManagementSettings("general")

internal fun handleFirstLaunch(
    firstLaunch: Boolean,
    firstLaunchCompleted: Boolean,
    showMainWindow: () -> Unit,
    markFirstLaunchCompleted: () -> Unit,
) {
    if (firstLaunch && !firstLaunchCompleted) {
        showMainWindow()
        markFirstLaunchCompleted()
    }
}

internal fun shouldShowAccessibilityRecoveryOnStartup(
    isMacos: Boolean,
    firstLaunch: Boolean,
    accessibilityPermissions: Boolean,
    inputMonitoringPermissions: Boolean = true,
): Boolean = isMacos && !firstLaunch && (!accessibilityPermissions || !inputMonitoringPermissions)

@Composable
fun ApplicationScope.NemessixPasteWindows(
    exiting: Boolean,
    launchMinimized: Boolean = false,
) {
    val platform = koinInject<Platform>()
    val isMacos = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isLinux = remember { platform.isLinux() }

    val windowIcon: Painter? =
        if (isMacos || isWindows || isLinux) {
            painterResource(Res.drawable.application_icon)
        } else {
            null
        }

    if (!exiting && windowIcon != null) {
        TrayView()
    }

    val appLaunch = koinInject<DesktopAppLaunch>()
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val screens = koinInject<DesktopScreenProvider>()

    LaunchedEffect(Unit) {
        if (launchMinimized) return@LaunchedEffect
        handleFirstLaunch(
            firstLaunch = appLaunchState.firstLaunch,
            firstLaunchCompleted = appLaunch.firstLaunchCompleted.value,
            showMainWindow = {
                screens.openManagement(firstLaunchManagementRoute(), appWindowManager, WindowTrigger.SYSTEM)
            },
            markFirstLaunchCompleted = {
                appLaunch.setFirstLaunchCompleted(true)
            },
        )
        // A renamed macOS bundle does not inherit the original app's Accessibility
        // grant. Open the main window, where the permission dialog lives, rather
        // than exposing a search shelf whose global shortcut cannot yet work.
        if (
            shouldShowAccessibilityRecoveryOnStartup(
                isMacos = isMacos,
                firstLaunch = appLaunchState.firstLaunch,
                accessibilityPermissions = appLaunchState.accessibilityPermissions,
                inputMonitoringPermissions = appLaunchState.inputMonitoringPermissions,
            )
        ) {
            appWindowManager.saveCurrentActiveAppInfo()
            screens.openManagement(
                ManagementSettings("clipboard", "settings.recovery.accessibility"),
                appWindowManager,
                WindowTrigger.SYSTEM,
            )
        } else if (!appLaunchState.firstLaunch) {
            screens.reopenManagement { appWindowManager.showMainWindow(WindowTrigger.SYSTEM) }
        }
    }

    MainWindow(windowIcon)

    SearchWindow(windowIcon)

    // Keep BubbleWindow mounted alongside MainWindow/SearchWindow and toggle visibility via
    // Window(visible = ...) so stepping across non-bubble cards (e.g. single images) never
    // destroys and recreates the native AWT/NSWindow/HWND handle.
    BubbleWindow(windowIcon)

    if (isMacos) {
        val permissionGuideHudInfo by appWindowManager.permissionGuideHudInfo.collectAsState()
        if (permissionGuideHudInfo.show) {
            PermissionGuideHudWindow(windowIcon)
        }
    }
}
