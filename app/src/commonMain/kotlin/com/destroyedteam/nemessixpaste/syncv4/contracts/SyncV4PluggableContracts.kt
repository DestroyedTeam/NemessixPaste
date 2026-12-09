package com.destroyedteam.nemessixpaste.syncv4.contracts

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Frozen M1B/M2 pluggable discovery contract (RFC-004 v2.1 §5.3).
 *
 * Implementations MUST emit pure `IP:Port` (or relay URL) endpoints without any
 * peer-reported tier; local routing tier classification is always computed strictly
 * by local OS routing metadata + authenticated `/sync/v4/probe` RTT.
 */
interface DiscoveryProvider {
    val providerId: String

    val discoveredEndpoints: Flow<DiscoveredPeerEndpoint>

    suspend fun refresh()
}

data class DiscoveredPeerEndpoint(
    val deviceId: String,
    val endpoint: String,
    val source: EndpointDiscoverySource,
    val discoveredAtMs: Long,
    val removed: Boolean = false,
)

enum class EndpointDiscoverySource {
    MDNS,
    GOSSIP,
    MANUAL,
    COORD,
}

/**
 * Frozen M1B/M2 pluggable roster sync contract (RFC-004 v2.1 §5.3).
 *
 * M1B provides `PeerGossipRosterTransport` over L1 Noise_XX WS/HTTP;
 * M2 adds `CoordinatorSnapshotRosterTransport` without touching core DAG compilation.
 */
interface RosterSyncTransport {
    val transportId: String

    suspend fun sendRosterDigest(
        peerDeviceId: String,
        groupId: String,
        headHashes: List<String>,
    ): Result<Unit>

    suspend fun sendRosterEvents(
        peerDeviceId: String,
        groupId: String,
        eventsJson: List<String>,
    ): Result<Unit>

    suspend fun requestMissingEvents(
        peerDeviceId: String,
        groupId: String,
        knownEventIds: Set<String>,
    ): Result<List<String>>
}

/**
 * Frozen M1B/M2 pluggable encrypted channel transport contract (RFC-004 v2.1 §5.3).
 *
 * M1B provides `DirectNoiseHttpWsTransport` (Tier 1A/1B/2);
 * M2 adds `BlindWssRelayTransport` (Tier 3) sharing the exact same
 * `SyncEventEnvelope`, `OriginWatermark`, and `ContentManifest` verification pipeline.
 */
interface ChannelTransport {
    val transportId: String

    val supportedTiers: Set<Int>

    suspend fun probeEndpoint(
        peerDeviceId: String,
        endpoint: String,
        timeoutMs: Long,
    ): Result<ChannelProbeMeasurement>

    suspend fun sendEnvelope(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        envelopeJson: String,
    ): Result<ChannelSendAck>
}

data class ChannelProbeMeasurement(
    val deviceId: String,
    val endpoint: String,
    val rttMs: Double,
    val groupTag: String,
    val authenticated: Boolean,
)

data class ChannelSendAck(
    val accepted: Boolean,
    val duplicate: Boolean = false,
    val statusCode: Int = 200,
    val errorCode: String? = null,
)

/**
 * Pairing v4 mDNS beacon advertised ONLY while the Pairing v4 workbench or its 60s grace
 * window is open. Strictly carries a random session tag (`p4=<8hex>`) — NEVER a PIN hash.
 */
data class PairingV4Beacon(
    val p4Tag: String,
    val deviceName: String,
    val deviceId: String,
    val signPubFingerprint: String,
    val endpoints: List<String>,
    val port: Int,
    val observedAtMs: Long,
)

interface PairingV4BeaconSource {
    val activeBeacons: StateFlow<List<PairingV4Beacon>>
}
