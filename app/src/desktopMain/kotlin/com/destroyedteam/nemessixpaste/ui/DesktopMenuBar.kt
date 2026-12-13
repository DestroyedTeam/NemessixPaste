package com.destroyedteam.nemessixpaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.management.openManagement
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal fun dispatchMacCommandWFromMenu(
    mainWindowVisible: Boolean,
    mainWindowFocused: Boolean,
    mainWindowHasBlockingModal: Boolean,
    searchWindowVisible: Boolean,
    searchWindowFocused: Boolean,
    onHideMainWindow: () -> Unit,
    onDismissSearchWindow: () -> Unit,
): Boolean =
    when {
        searchWindowVisible && searchWindowFocused -> {
            onDismissSearchWindow()
            true
        }
        mainWindowVisible && mainWindowFocused && !mainWindowHasBlockingModal -> {
            onHideMainWindow()
            true
        }
        else -> false
    }

@Composable
fun FrameWindowScope.DesktopMenuBar(hasBlockingMainModal: Boolean = false) {
    val appUpdateService = koinInject<AppUpdateService>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val navigateManage = koinInject<NavigationManager>()

    val applicationExit = LocalExitApplication.current
    val latestHasBlockingMainModal by rememberUpdatedState(hasBlockingMainModal)

    val scope = rememberCoroutineScope()

    MenuBar {
        Menu(copywriter.getText("sync")) {
            Item(copywriter.getText("devices")) {
                scope.launch {
                    navigateManage.openManagement(Devices, appWindowManager, WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("pairing_code")) {
                scope.launch {
                    navigateManage.openManagement(PairingCode, appWindowManager, WindowTrigger.MENU)
                }
            }
        }
        Menu(copywriter.getText("action")) {
            Item(copywriter.getText("settings")) {
                scope.launch {
                    navigateManage.openManagement(Settings, appWindowManager, WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("extension")) {
                scope.launch {
                    navigateManage.openManagement(Extension, appWindowManager, WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("import")) {
                scope.launch {
                    navigateManage.openManagement(Import, appWindowManager, WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("export")) {
                scope.launch {
                    navigateManage.openManagement(Export, appWindowManager, WindowTrigger.MENU)
                }
            }
            Separator()
            Item(
                text = copywriter.getText("hide_window"),
                shortcut = KeyShortcut(Key.W, meta = true),
            ) {
                dispatchMacCommandWFromMenu(
                    mainWindowVisible = appWindowManager.getCurrentMainWindowInfo().show,
                    mainWindowFocused = appWindowManager.mainComposeWindow?.isFocused == true,
                    mainWindowHasBlockingModal = latestHasBlockingMainModal,
                    searchWindowVisible = appWindowManager.getCurrentSearchWindowInfo().show,
                    searchWindowFocused = appWindowManager.searchComposeWindow?.isFocused == true,
                    onHideMainWindow = appWindowManager::hideMainWindow,
                    onDismissSearchWindow = { scope.launch { appWindowManager.dismissSearchWindow() } },
                )
            }
        }
        Menu(copywriter.getText("help")) {
            Item(copywriter.getText("shortcut_keys")) {
                scope.launch {
                    navigateManage.openManagement(ShortcutKeys, appWindowManager, WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("about")) {
                scope.launch {
                    navigateManage.openManagement(About, appWindowManager, WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("check_for_updates")) {
                appUpdateService.tryTriggerUpdate()
            }
            Separator()
            Item(copywriter.getText("quit")) {
                applicationExit(ExitMode.EXIT)
            }
        }
    }
}
