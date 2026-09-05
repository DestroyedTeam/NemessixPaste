package com.destroyedteam.nemessixpaste.ui.devices

import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo

class DesktopDeviceScopeFactory : DeviceScopeFactory {
    override fun createDeviceScope(syncRuntimeInfo: SyncRuntimeInfo): DeviceScope = DesktopDeviceScope(syncRuntimeInfo)
}
