package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.PairingCode
import com.destroyedteam.nemessixpaste.ui.management.openManagement
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class DesktopAppTokenService(
    private val appWindowManager: DesktopAppWindowManager,
    private val navigation: Lazy<NavigationManager>,
    private val pairingV4Coordinator: Lazy<PairingV4Coordinator?> =
        lazy { GlobalContext.getOrNull()?.getOrNull<PairingV4Coordinator>() },
) : AppTokenService() {

    override fun preShowToken() {
        mainCoroutineDispatcher.launch {
            navigation.value.openManagement(PairingCode, appWindowManager, WindowTrigger.SYSTEM)
        }
    }

    override fun preShowPairingCode() {
        mainCoroutineDispatcher.launch {
            runCatching {
                pairingV4Coordinator.value?.let { coordinator ->
                    val current = coordinator.state.value
                    when {
                        current.inBackgroundGrace -> coordinator.resumeForeground()
                        !current.windowOpen && !current.windowLocked -> coordinator.openWorkbench()
                    }
                }
            }
            navigation.value.openManagement(PairingCode, appWindowManager, WindowTrigger.SYSTEM)
        }
    }
}
