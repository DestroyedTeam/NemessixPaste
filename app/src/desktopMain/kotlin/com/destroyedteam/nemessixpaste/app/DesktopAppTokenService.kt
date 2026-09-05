package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import kotlinx.coroutines.launch

class DesktopAppTokenService(
    private val appWindowManager: DesktopAppWindowManager,
) : AppTokenService() {

    override fun preShowToken() {
        mainCoroutineDispatcher.launch {
            appWindowManager.showMainWindow(WindowTrigger.SYSTEM)
        }
    }

    override fun preShowPairingCode() {
        mainCoroutineDispatcher.launch {
            appWindowManager.showMainWindow(WindowTrigger.SYSTEM)
        }
    }
}
