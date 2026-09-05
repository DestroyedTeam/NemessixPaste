package com.destroyedteam.nemessixpaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun FrameWindowScope.DesktopMenuBar() {
    val appUpdateService = koinInject<AppUpdateService>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val navigateManage = koinInject<NavigationManager>()

    val applicationExit = LocalExitApplication.current

    val scope = rememberCoroutineScope()

    MenuBar {
        Menu(copywriter.getText("sync")) {
            Item(copywriter.getText("devices")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(Devices)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("pairing_code")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(PairingCode)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
        }
        Menu(copywriter.getText("action")) {
            Item(copywriter.getText("settings")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(Settings)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("extension")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(Extension)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("import")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(Import)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("export")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(Export)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
        }
        Menu(copywriter.getText("help")) {
            Item(copywriter.getText("shortcut_keys")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(ShortcutKeys)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
                }
            }
            Item(copywriter.getText("about")) {
                scope.launch {
                    navigateManage.navigateAndClearStack(About)
                    appWindowManager.showMainWindow(WindowTrigger.MENU)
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
