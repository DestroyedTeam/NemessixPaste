package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo

class SyncInfoFactory(
    private val appInfo: AppInfo,
    private val endpointInfoFactory: EndpointInfoFactory,
) {

    suspend fun createSyncInfo(hostInfoList: List<HostInfo>): SyncInfo =
        SyncInfo(
            appInfo = appInfo,
            endpointInfo = endpointInfoFactory.createEndpointInfo(hostInfoList),
        )
}
