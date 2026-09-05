package com.destroyedteam.nemessixpaste.ui.devices

import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo

class DesktopSyncScopeFactory : SyncScopeFactory {
    override fun createSyncScope(syncInfo: SyncInfo): SyncScope = DesktopSyncScope(syncInfo)
}
