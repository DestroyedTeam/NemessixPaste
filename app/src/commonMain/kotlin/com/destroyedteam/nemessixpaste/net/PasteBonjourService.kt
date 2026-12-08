package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.syncv4.discovery.LocalPairingV4Beacon

interface PasteBonjourService {

    fun refreshAll()

    fun refreshTarget(
        appInstanceId: String,
        hostInfoList: List<HostInfo>,
    )

    /**
     * Advertise or clear the Pairing v4 random session tag (`p4=<8hex>`) in mDNS TXT records.
     * Passing `null` immediately removes `p4=` from the advertised TXT record.
     */
    fun setPairingV4Beacon(beacon: LocalPairingV4Beacon?) {}

    fun close()
}
