package com.destroyedteam.nemessixpaste.ui.devices

import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo

interface DeviceScopeFactory {

    fun createDeviceScope(syncRuntimeInfo: SyncRuntimeInfo): DeviceScope
}
