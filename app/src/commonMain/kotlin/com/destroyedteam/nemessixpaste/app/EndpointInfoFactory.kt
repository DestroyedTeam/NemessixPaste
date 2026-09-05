package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.dto.sync.EndpointInfo
import com.destroyedteam.nemessixpaste.net.Server
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import kotlinx.coroutines.flow.first

class EndpointInfoFactory(
    private val deviceUtils: DeviceUtils,
    private val pasteServer: Lazy<Server>,
    private val platform: Platform,
) {
    private val deviceName: String by lazy { deviceUtils.getDeviceName() }

    private val deviceId: String by lazy { deviceUtils.getDeviceId() }

    suspend fun createEndpointInfo(hostInfoList: List<HostInfo>): EndpointInfo {
        val port = pasteServer.value.portFlow.first { it > 0 }
        return EndpointInfo(
            deviceId = deviceId,
            deviceName = deviceName,
            platform = platform,
            hostInfoList = hostInfoList,
            port = port,
        )
    }
}
