package com.destroyedteam.nemessixpaste.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.ui.DeviceDetail
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import org.koin.compose.koinInject

class DesktopDeviceScope(
    override var syncRuntimeInfo: SyncRuntimeInfo,
) : DeviceScope {

    @Composable
    override fun TrustDeviceView() {
        TrustDeviceDialog()
    }

    @Composable
    override fun DeviceConnectView() {
        val navigationManager = koinInject<NavigationManager>()

        var refreshing by remember { mutableStateOf(false) }

        DeviceRowContent(
            onClick = {
                navigationManager.navigate(DeviceDetail(syncRuntimeInfo.appInstanceId))
            },
            style = myDeviceStyle,
            trailingContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(tiny),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SyncStateTag(refreshing)
                    DeviceActionButton(refreshing) {
                        refreshing = it
                    }
                    MyDeviceMenuButton()
                }
            },
        )
    }
}
