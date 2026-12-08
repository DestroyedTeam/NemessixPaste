package com.destroyedteam.nemessixpaste.db.syncgroup

data class PeerEndpointHealthRecord(
    val deviceId: String,
    val endpoint: String,
    val localRouteHintTier: Int,
    val source: String,
    val ewmaRttMs: Double? = null,
    val consecutiveFailures: Int = 0,
    val quarantineUntil: Long = 0L,
    val lastSeenAt: Long,
) {
    companion object {
        const val SOURCE_MDNS: String = "MDNS"
        const val SOURCE_GOSSIP: String = "GOSSIP"
        const val SOURCE_MANUAL: String = "MANUAL"
        const val SOURCE_COORD: String = "COORD"

        fun mapper(
            deviceId: String,
            endpoint: String,
            localRouteHintTier: Long,
            source: String,
            ewmaRttMs: Double?,
            consecutiveFailures: Long,
            quarantineUntil: Long,
            lastSeenAt: Long,
        ): PeerEndpointHealthRecord =
            PeerEndpointHealthRecord(
                deviceId = deviceId,
                endpoint = endpoint,
                localRouteHintTier = localRouteHintTier.toInt(),
                source = source,
                ewmaRttMs = ewmaRttMs,
                consecutiveFailures = consecutiveFailures.toInt(),
                quarantineUntil = quarantineUntil,
                lastSeenAt = lastSeenAt,
            )
    }
}
