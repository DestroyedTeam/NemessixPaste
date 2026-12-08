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

    /**
     * RFC-004 §3.2.1: Incremental single-IP removal on mDNS `serviceRemoved`.
     * Removes only [hostAddress] from the peer's candidate list and drops the peer
     * only if no candidate addresses remain.
     */
    fun removeDeviceAddress(
        appInstanceId: String,
        hostAddress: String,
    ) {
        removeDevice(appInstanceId)
    }

    fun startSearching()

    fun stopSearching()
}
