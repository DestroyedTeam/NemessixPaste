package com.destroyedteam.nemessixpaste.ui.devices

import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.platform.Platform

class DesktopSyncScope(
    override val syncInfo: SyncInfo,
) : SyncScope {

    override val platform: Platform
        get() = syncInfo.endpointInfo.platform

    override fun getDeviceDisplayName(): String = syncInfo.endpointInfo.deviceName
}
