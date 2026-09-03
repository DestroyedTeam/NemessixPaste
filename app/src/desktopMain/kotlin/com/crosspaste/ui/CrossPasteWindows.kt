package com.crosspaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import com.crosspaste.app.DesktopAppLaunch
import com.crosspaste.app.DesktopAppLaunchState
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.app.WindowTrigger
import com.crosspaste.app.generated.resources.Res
import com.crosspaste.app.generated.resources.crosspaste
import com.crosspaste.app.generated.resources.crosspaste_mac
import com.crosspaste.platform.Platform
import com.crosspaste.ui.tray.TrayView
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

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
): Boolean = isMacos && !firstLaunch && !accessibilityPermissions

@Composable
fun ApplicationScope.CrossPasteWindows(exiting: Boolean) {
    val platform = koinInject<Platform>()
    val isMacos = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isLinux = remember { platform.isLinux() }

    val windowIcon: Painter? =
        if (isMacos) {
            painterResource(Res.drawable.crosspaste_mac)
        } else if (isWindows || isLinux) {
            painterResource(Res.drawable.crosspaste)
        } else {
            null
        }

    if (!exiting && windowIcon != null) {
        TrayView(windowIcon)
    }

    val appLaunch = koinInject<DesktopAppLaunch>()
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()

    LaunchedEffect(Unit) {
        handleFirstLaunch(
            firstLaunch = appLaunchState.firstLaunch,
            firstLaunchCompleted = appLaunch.firstLaunchCompleted.value,
            showMainWindow = {
                appWindowManager.showMainWindow(WindowTrigger.SYSTEM)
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
            )
        ) {
            appWindowManager.saveCurrentActiveAppInfo()
            appWindowManager.showMainWindow(WindowTrigger.SYSTEM)
        }
    }

    MainWindow(windowIcon)

    SearchWindow(windowIcon)

    val bubbleWindowInfo by appWindowManager.bubbleWindowInfo.collectAsState()
    if (bubbleWindowInfo.show) {
        BubbleWindow(windowIcon)
    }
}
