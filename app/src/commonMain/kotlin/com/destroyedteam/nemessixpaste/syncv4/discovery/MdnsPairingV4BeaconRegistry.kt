package com.destroyedteam.nemessixpaste.syncv4.discovery

import com.destroyedteam.nemessixpaste.syncv4.contracts.DiscoveredPeerEndpoint
import com.destroyedteam.nemessixpaste.syncv4.contracts.DiscoveryProvider
import com.destroyedteam.nemessixpaste.syncv4.contracts.EndpointDiscoverySource
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4BeaconSource
import com.destroyedteam.nemessixpaste.utils.DateUtils
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Local Pairing v4 mDNS beacon state passed into `PasteBonjourService.setPairingV4Beacon(...)`.
 * Contains ONLY a random session tag (`p4Tag = sessionId[0..4].hex`) — NEVER any PIN hash.
 */
data class LocalPairingV4Beacon(
    val p4Tag: String,
    val deviceName: String,
    val deviceId: String,
    val signPubFingerprint: String,
)

/**
 * Tracks discovered Pairing v4 peers (advertised via mDNS TXT `p4=<8hex>`) and also feeds
 * pure `IP:Port` endpoints into the frozen `DiscoveryProvider` contract (`MdnsDiscoveryProvider`).
 */
class MdnsPairingV4BeaconRegistry(
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    private val refreshTrigger: () -> Unit = {},
) : PairingV4BeaconSource,
    DiscoveryProvider {

    override val providerId: String = "mdns-v4"

    private val _activeBeacons = MutableStateFlow<List<PairingV4Beacon>>(emptyList())
    override val activeBeacons: StateFlow<List<PairingV4Beacon>> = _activeBeacons.asStateFlow()

    private val _discoveredEndpoints =
        MutableSharedFlow<DiscoveredPeerEndpoint>(
            extraBufferCapacity = 128,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    override val discoveredEndpoints: Flow<DiscoveredPeerEndpoint> = _discoveredEndpoints.asSharedFlow()

    fun upsertBeacon(
        p4Tag: String,
        deviceName: String,
        deviceId: String,
        signPubFingerprint: String,
        endpoint: String,
        port: Int,
        localDeviceId: String? = null,
    ) {
        if (localDeviceId != null && deviceId == localDeviceId) return
        val now = nowMs()
        _activeBeacons.update { current ->
            val existing = current.firstOrNull { it.deviceId == deviceId && it.p4Tag == p4Tag }
            val mergedEndpoints =
                ((existing?.endpoints ?: emptyList()) + endpoint)
                    .distinct()
                    .sorted()
            val updated =
                PairingV4Beacon(
                    p4Tag = p4Tag,
                    deviceName = deviceName,
                    deviceId = deviceId,
                    signPubFingerprint = signPubFingerprint,
                    endpoints = mergedEndpoints,
                    port = port,
                    observedAtMs = now,
                )
            (current.filterNot { it.deviceId == deviceId } + updated)
                .sortedBy { it.deviceName.lowercase() }
        }
        _discoveredEndpoints.tryEmit(
            DiscoveredPeerEndpoint(
                deviceId = deviceId,
                endpoint = endpoint,
                source = EndpointDiscoverySource.MDNS,
                discoveredAtMs = now,
                removed = false,
            ),
        )
    }

    fun emitPeerEndpoint(
        deviceId: String,
        endpoint: String,
        removed: Boolean = false,
    ) {
        _discoveredEndpoints.tryEmit(
            DiscoveredPeerEndpoint(
                deviceId = deviceId,
                endpoint = endpoint,
                source = EndpointDiscoverySource.MDNS,
                discoveredAtMs = nowMs(),
                removed = removed,
            ),
        )
    }

    fun removeEndpoint(
        deviceId: String,
        hostAddress: String,
    ) {
        val now = nowMs()
        var removedEndpoint: String? = null
        _activeBeacons.update { current ->
            current.mapNotNull { beacon ->
                if (beacon.deviceId != deviceId) {
                    beacon
                } else {
                    val remaining =
                        beacon.endpoints.filterNot { ep ->
                            val matches = ep.substringBeforeLast(":") == hostAddress || ep == hostAddress
                            if (matches) removedEndpoint = ep
                            matches
                        }
                    if (remaining.isEmpty()) null else beacon.copy(endpoints = remaining)
                }
            }
        }
        removedEndpoint?.let { ep ->
            _discoveredEndpoints.tryEmit(
                DiscoveredPeerEndpoint(
                    deviceId = deviceId,
                    endpoint = ep,
                    source = EndpointDiscoverySource.MDNS,
                    discoveredAtMs = now,
                    removed = true,
                ),
            )
        }
    }

    fun clearBeaconByDeviceId(deviceId: String) {
        _activeBeacons.update { current -> current.filterNot { it.deviceId == deviceId } }
    }

    fun pruneExpired(maxAgeMs: Long = 240_000L) {
        val cutoff = nowMs() - maxAgeMs
        _activeBeacons.update { current -> current.filter { it.observedAtMs >= cutoff } }
    }

    override suspend fun refresh() {
        refreshTrigger()
    }
}

/**
 * Frozen `DiscoveryProvider` implementation for authenticated L1 `ENDPOINT_ANNOUNCE` gossip
 * (RFC-004 §3.2.1 & §5.3). Receives pure `IP:Port` endpoints — never peer-reported tiers.
 */
class GossipEndpointProvider(
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) : DiscoveryProvider {
    override val providerId: String = "gossip-endpoint-announce"

    private val _discoveredEndpoints =
        MutableSharedFlow<DiscoveredPeerEndpoint>(
            extraBufferCapacity = 128,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    override val discoveredEndpoints: Flow<DiscoveredPeerEndpoint> = _discoveredEndpoints.asSharedFlow()

    private val knownEndpoints = MutableStateFlow<Map<String, List<String>>>(emptyMap())

    fun snapshotEndpoints(): Map<String, List<String>> = knownEndpoints.value

    fun recordAnnouncedEndpoints(
        deviceId: String,
        endpoints: List<String>,
    ) {
        val now = nowMs()
        val normalized =
            endpoints
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        if (normalized.isEmpty()) return
        knownEndpoints.update { current ->
            val merged = (current[deviceId].orEmpty() + normalized).distinct()
            current + (deviceId to merged)
        }
        normalized.forEach { ep ->
            _discoveredEndpoints.tryEmit(
                DiscoveredPeerEndpoint(
                    deviceId = deviceId,
                    endpoint = ep,
                    source = EndpointDiscoverySource.GOSSIP,
                    discoveredAtMs = now,
                    removed = false,
                ),
            )
        }
    }

    override suspend fun refresh() {
        // Gossip endpoints are pushed on L1 WS connect and network change events.
    }
}
