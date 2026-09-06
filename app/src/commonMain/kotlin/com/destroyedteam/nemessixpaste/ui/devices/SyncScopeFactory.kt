package com.destroyedteam.nemessixpaste.ui.devices

import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo

interface SyncScopeFactory {

    fun createSyncScope(syncInfo: SyncInfo): SyncScope
}
