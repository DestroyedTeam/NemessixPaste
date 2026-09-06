package com.destroyedteam.nemessixpaste.ui.devices

import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo

interface SyncScope : PlatformScope {

    val syncInfo: SyncInfo
}
