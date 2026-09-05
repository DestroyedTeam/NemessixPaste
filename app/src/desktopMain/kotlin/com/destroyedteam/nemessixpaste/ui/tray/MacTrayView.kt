package com.destroyedteam.nemessixpaste.ui.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.macos.api.LeftClickCallback
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.platform.macos.api.MenuCallback
import com.destroyedteam.nemessixpaste.ui.LocalExitApplication
import com.destroyedteam.nemessixpaste.ui.base.MenuHelper
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.concurrent.ConcurrentHashMap

/**
 * AppKit-backed macOS status item.
 *
 * ComposeNativeTray remains the cross-platform implementation for Windows and
 * Linux, but an actual [NSStatusItem] is important on macOS: AppKit provides
 * native template-image rendering and a stable identity that menu-bar managers
 * and Accessibility can inspect.
 */
object MacTrayView {

    private val logger = KotlinLogging.logger {}

    @Composable
    fun Tray() {
        val applicationExit = LocalExitApplication.current
        val appWindowManager = koinInject<DesktopAppWindowManager>()
        val configManager = koinInject<CommonConfigManager>()
        val copywriter = koinInject<GlobalCopywriter>()
        val menuHelper = koinInject<MenuHelper>()

        var trayManager by remember { mutableStateOf<MacNativeTrayManager?>(null) }

        LaunchedEffect(Unit) {
            trayManager =
                MacNativeTrayManager(
                    appWindowManager = appWindowManager,
                    configManager = configManager,
                    copywriter = copywriter,
                    menuHelper = menuHelper,
                    applicationExit = applicationExit,
                )
        }

        DisposableEffect(trayManager) {
            val manager = trayManager
            onDispose {
                try {
                    manager?.cleanup()
                } catch (e: Exception) {
                    logger.error(e) { "Failed to clean up native macOS tray" }
                }
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private class MacNativeTrayManager(
    private val appWindowManager: DesktopAppWindowManager,
    configManager: CommonConfigManager,
    private val copywriter: GlobalCopywriter,
    private val menuHelper: MenuHelper,
    private val applicationExit: (ExitMode) -> Unit,
) {

    private val lib = MacosApi.INSTANCE
    private val menuScope: CoroutineScope = namedScope(ioDispatcher, "MacTrayView.NativeTrayManager")
    private val menuCallbacks = ConcurrentHashMap<Int, () -> Unit>()

    private val menuCallback =
        MenuCallback { itemId ->
            val action = menuCallbacks[itemId]
            if (action != null) {
                mainCoroutineDispatcher.launch {
                    action()
                }
            }
        }

    private val leftClickCallback =
        LeftClickCallback {
            mainCoroutineDispatcher.launch {
                appWindowManager.hideMainWindow()
                if (appWindowManager.getCurrentSearchWindowInfo().show) {
                    // A second status-item click explicitly dismisses the recall shelf.
                    // Preserve passive focus-loss semantics by restoring only here.
                    appWindowManager.dismissSearchWindow()
                } else {
                    appWindowManager.saveCurrentActiveAppInfo()
                    appWindowManager.showSearchWindow(WindowTrigger.TRAY_ICON)
                }
            }
        }

    init {
        val classLoader = Thread.currentThread().contextClassLoader
        val iconBytes =
            checkNotNull(
                classLoader.getResourceAsStream(TRAY_ICON_RESOURCE),
            ) { "Missing native macOS tray icon: $TRAY_ICON_RESOURCE" }
                .use { it.readBytes() }

        lib.traySetCallback(menuCallback)
        check(
            lib.trayInit(
                iconData = iconBytes,
                iconDataLength = iconBytes.size,
                tooltip = AppName,
                statusItemIdentifier = STATUS_ITEM_IDENTIFIER,
                leftClickCallback = leftClickCallback,
            ) != 0,
        ) { "Failed to initialize native macOS tray" }

        menuScope.launch {
            var initialized = false
            configManager.config
                .map { it.language }
                .distinctUntilChanged()
                .collect {
                    if (initialized) {
                        updateMenu()
                    } else {
                        createMenu()
                        initialized = true
                    }
                }
        }
    }

    private fun createMenu() {
        menuHelper.menuItems.forEachIndexed { itemId, item ->
            addMenuItem(itemId, item.title(copywriter)) {
                item.action()
            }
        }

        lib.trayAddSeparator()
        addMenuItem(quitMenuItemId, quitTitle()) {
            applicationExit(ExitMode.EXIT)
        }
    }

    private fun updateMenu() {
        menuHelper.menuItems.forEachIndexed { itemId, item ->
            lib.trayUpdateMenuItem(itemId, item.title(copywriter), 1)
        }
        lib.trayUpdateMenuItem(quitMenuItemId, quitTitle(), 1)
    }

    private fun addMenuItem(
        itemId: Int,
        title: String,
        onClick: () -> Unit,
    ) {
        menuCallbacks[itemId] = onClick
        lib.trayAddMenuItem(itemId, title, 1)
    }

    private fun quitTitle(): String = copywriter.getText("quit")

    private val quitMenuItemId: Int
        get() = menuHelper.menuItems.size

    fun cleanup() {
        menuScope.cancel()
        lib.trayCleanup()
        menuCallbacks.clear()
    }

    private companion object {
        const val TRAY_ICON_RESOURCE = "nemessixpaste-mac-tray.png"
        const val STATUS_ITEM_IDENTIFIER = "com.destroyedteam.nemessixpaste.statusItem"
    }
}
