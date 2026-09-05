package com.destroyedteam.nemessixpaste.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.ui.devices.DeviceScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.NetworkWarningDialogHost
import com.destroyedteam.nemessixpaste.ui.management.ManagementWorkspace
import org.koin.compose.koinInject

@Composable
fun NemessixPasteMainWindowContent() {
    val screens = koinInject<DesktopScreenProvider>()
    val sync = koinInject<SyncManager>()
    val scopes = koinInject<DeviceScopeFactory>()
    val unverified by sync.unverifiedSyncRuntimeInfo.collectAsState()
    val visible = LocalMainWindowInfoState.current.show
    Box(Modifier.fillMaxSize()) {
        ManagementWorkspace { screens.screen() }
        // One host covers every route. Legacy/V3 verification keeps the existing explicit
        // invocation and real protocol; it is never duplicated inside a device row.
        if (visible) {
            unverified?.let { runtime -> remember(runtime) { scopes.createDeviceScope(runtime) }.TrustDeviceView() }
            NotificationHost()
            screens.TokenView()
            screens.DragTargetView()
            NetworkWarningDialogHost()
            UpdateDialogHost()
        }
    }
}
