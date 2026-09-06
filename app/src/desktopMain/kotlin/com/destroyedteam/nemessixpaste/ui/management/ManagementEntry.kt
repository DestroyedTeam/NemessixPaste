package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.ui.DesktopScreenProvider
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.Route

/** Named entry points apply their route before revealing the one management window. */
fun NavigationManager.openManagement(
    route: Route,
    windows: DesktopAppWindowManager,
    trigger: WindowTrigger,
) {
    check(this is DesktopScreenProvider) { "Desktop management requires the desktop route owner" }
    openManagement(route) { windows.showMainWindow(trigger) }
}

internal fun managementPaneVisible(
    shown: Boolean,
    minimized: Boolean,
    unobscured: Boolean,
): Boolean = shown && !minimized && unobscured
