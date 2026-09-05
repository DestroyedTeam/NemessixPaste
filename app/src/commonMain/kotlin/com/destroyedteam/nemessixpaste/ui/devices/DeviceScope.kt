package com.destroyedteam.nemessixpaste.ui.devices

import androidx.compose.runtime.Composable
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.platform.Platform

interface DeviceScope : PlatformScope {

    var syncRuntimeInfo: SyncRuntimeInfo

    override val platform: Platform
        get() = syncRuntimeInfo.platform

    override fun getDeviceDisplayName(): String = syncRuntimeInfo.getDeviceDisplayName()

    @Composable
    fun DeviceConnectView()

    @Composable
    fun TrustDeviceView()
}
