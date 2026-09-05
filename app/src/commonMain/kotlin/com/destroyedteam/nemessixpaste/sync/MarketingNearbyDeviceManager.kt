package com.destroyedteam.nemessixpaste.sync

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.dto.sync.EndpointInfo
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.Platform.Companion.LINUX
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MarketingNearbyDeviceManager : NearbyDeviceManager {

    override val nearbyDeviceScope: CoroutineScope = namedScope(ioDispatcher, "MarketingNearbyDeviceManager")

    override val searching: MutableStateFlow<Boolean> = MutableStateFlow(false)

    override val nearbySyncInfos: StateFlow<List<SyncInfo>> =
        MutableStateFlow(
            listOf(
                SyncInfo(
                    appInfo =
                        AppInfo(
                            appInstanceId = "2",
                            appVersion = "1.1.1",
                            appRevision = "Unknown",
                            userName = "user",
                        ),
                    endpointInfo =
                        EndpointInfo(
                            deviceId = "3",
                            deviceName = "device3",
                            platform =
                                Platform(
                                    name = LINUX,
                                    arch = "arm",
                                    bitMode = 64,
                                    version = "Ubuntu 22.04 LTS",
                                ),
                            hostInfoList = listOf(),
                            port = 0,
                        ),
                ),
            ),
        )

    override fun addDevice(syncInfo: SyncInfo) {
    }

    override fun removeDevice(appInstanceId: String) {
    }

    override fun startSearching() {
        searching.value = true
    }

    override fun stopSearching() {
        searching.value = false
    }
}
