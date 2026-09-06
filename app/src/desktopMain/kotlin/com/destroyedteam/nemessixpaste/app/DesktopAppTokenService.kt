package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.PairingCode
import com.destroyedteam.nemessixpaste.ui.management.openManagement
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import kotlinx.coroutines.launch

class DesktopAppTokenService(
    private val appWindowManager: DesktopAppWindowManager,
    private val navigation: Lazy<NavigationManager>,
) : AppTokenService() {

    override fun preShowToken() {
        mainCoroutineDispatcher.launch {
            navigation.value.openManagement(PairingCode, appWindowManager, WindowTrigger.SYSTEM)
        }
    }

    override fun preShowPairingCode() {
        mainCoroutineDispatcher.launch {
            navigation.value.openManagement(PairingCode, appWindowManager, WindowTrigger.SYSTEM)
        }
    }
}
