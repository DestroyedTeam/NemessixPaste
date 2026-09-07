package com.destroyedteam.nemessixpaste.ui.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.window.ApplicationScope
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.app.WindowsUpdateChannel
import com.destroyedteam.nemessixpaste.app.WindowsZipUpdater
import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import com.destroyedteam.nemessixpaste.app.generated.resources.nemessixpaste_tray
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalExitApplication
import com.destroyedteam.nemessixpaste.ui.base.MenuHelper
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import dev.nucleusframework.composenativetray.menu.api.TrayMenuBuilder
import dev.nucleusframework.composenativetray.tray.api.Tray
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

@Composable
fun ApplicationScope.TrayView() {
    val platform = koinInject<Platform>()
    val isMacos = remember { platform.isMacos() }

    if (isMacos) {
        // AppKit owns the macOS status item so its template image, stable
        // identity and accessibility metadata remain visible to menu-bar
        // managers such as Bartender. Windows and Linux continue to use
        // ComposeNativeTray below.
        MacTrayView.Tray()
        return
    }

    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val menuHelper = koinInject<MenuHelper>()
    val appUpdateService = koinInject<AppUpdateService>()
    val windowsZipUpdater = koinInject<WindowsZipUpdater>()

    val applicationExit = LocalExitApplication.current

    val isLinux = remember { platform.isLinux() }

    // Windows portable-zip only: an actionable "update to vX.Y.Z" entry.
    val isPortableZip =
        remember { windowsZipUpdater.channel == WindowsUpdateChannel.PORTABLE_ZIP }
    val hasNewVersion by remember { appUpdateService.existNewVersion() }
        .collectAsState(initial = false)
    val lastVersion by appUpdateService.lastVersion.collectAsState()

    val menuContent: TrayMenuBuilder.() -> Unit = {
        if (isPortableZip && hasNewVersion) {
            Item(
                label = copywriter.getText("update_to") + " v${lastVersion ?: ""}",
            ) {
                menuHelper.triggerPortableUpdate()
            }

            Divider()
        }

        if (isLinux) {
            Item(label = copywriter.getText("open_search_window")) {
                mainCoroutineDispatcher.launch {
                    appWindowManager.saveCurrentActiveAppInfo()
                    appWindowManager.showSearchWindow(WindowTrigger.MENU)
                }
            }

            Divider()
        }

        menuHelper.menuItems.forEach { item ->
            Item(label = item.title(copywriter)) {
                item.action()
            }
        }

        Divider()

        Item(label = copywriter.getText("quit")) {
            applicationExit(ExitMode.EXIT)
        }
    }

    Tray(
        // Tray artwork is independent of the launcher and window icons.
        icon = painterResource(Res.drawable.nemessixpaste_tray),
        tooltip = AppName,
        primaryAction = {
            mainCoroutineDispatcher.launch {
                appWindowManager.saveCurrentActiveAppInfo()
                appWindowManager.showSearchWindow(WindowTrigger.TRAY_ICON)
            }
        },
        menuContent = menuContent,
    )
}
