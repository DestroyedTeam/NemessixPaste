package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.db.sync.HostInfo

interface PasteBonjourService {

    fun refreshAll()

    fun refreshTarget(
        appInstanceId: String,
        hostInfoList: List<HostInfo>,
    )

    fun close()
}
