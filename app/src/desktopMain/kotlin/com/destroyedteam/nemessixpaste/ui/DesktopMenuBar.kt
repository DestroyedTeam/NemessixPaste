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
import com.destroyedteam.nemessixpaste.ui.management.openManagement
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
