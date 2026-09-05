package com.destroyedteam.nemessixpaste.sync

import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

interface NearbyDeviceManager {

    val nearbyDeviceScope: CoroutineScope

    val nearbySyncInfos: StateFlow<List<SyncInfo>>

    val searching: StateFlow<Boolean>

    fun addDevice(syncInfo: SyncInfo)

    fun removeDevice(appInstanceId: String)

    fun startSearching()

    fun stopSearching()
}
