package com.destroyedteam.nemessixpaste.syncv4.runtime

import com.destroyedteam.nemessixpaste.net.NetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.routing.SyncV4PasteReceiveOutcome
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4ClientConnector
import com.destroyedteam.nemessixpaste.net.ws.WsV4EndpointAnnouncePayload
import com.destroyedteam.nemessixpaste.net.ws.WsV4FrameType
import com.destroyedteam.nemessixpaste.net.ws.WsV4RosterDigestPayload
import com.destroyedteam.nemessixpaste.net.ws.WsV4RosterEventsPayload
import com.destroyedteam.nemessixpaste.net.ws.sendEncryptedWsV4Frame
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelSendAck
import com.destroyedteam.nemessixpaste.syncv4.contracts.EndpointDiscoverySource
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.discovery.MdnsPairingV4BeaconRegistry
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionEntry
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionLookup
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerCandidateEndpoint
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.milliseconds

/** Owns the managed Sync v4 discovery, channel, WS, and roster-gossip lifecycle. */
class SyncV4RuntimeService(
    private val crypto: SyncV4CryptoGateway,
    private val syncGroupService: SyncGroupService,
    private val sessionRegistry: L1SessionRegistry,
    private val httpClient: SyncV4HttpClient,
    private val wsConnector: WsV4ClientConnector,
    private val activeConnections: WsV4ActiveConnections,
    private val channelArbiter: PeerChannelArbiterService,
    private val dedupGate: SyncEventDedupGate,
    private val mdnsBeaconRegistry: MdnsPairingV4BeaconRegistry? = null,
    private val gossipEndpointProvider: GossipEndpointProvider? = null,
    private val networkStateMonitor: NetworkStateMonitor? = null,
    private val localEndpointsProvider: suspend () -> List<String> = { emptyList() },
    private val onReceivePasteEnvelope: suspend (
        peerDeviceId: String,
        envelope: SyncEventEnvelope,
    ) -> SyncV4PasteReceiveOutcome =
        { _, _ -> SyncV4PasteReceiveOutcome() },
    private val gossipIntervalMs: Long = 30_000L,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val sessionMutex = Mutex()
    private val peerConnectMutexGuard = Mutex()
    private val peerConnectMutexes = HashMap<String, Mutex>()
    private val managedSessions = mutableMapOf<String, Job>()
    private var scope: CoroutineScope? = null

    fun start() {
        if (scope != null) return
        val runtimeScope = CoroutineScope(SupervisorJob() + ioDispatcher)
        scope = runtimeScope
        networkStateMonitor?.start()
        runtimeScope.launch {
            syncGroupService.ensureInitialized()
        }
        mdnsBeaconRegistry?.let { provider ->
            runtimeScope.launch { provider.discoveredEndpoints.collect { handleDiscovery(it) } }
        }
        gossipEndpointProvider?.let { provider ->
            runtimeScope.launch { provider.discoveredEndpoints.collect { handleDiscovery(it) } }
        }
        networkStateMonitor?.let { monitor ->
            runtimeScope.launch {
                monitor.networkChanges.collect {
                    channelArbiter.onOsNetworkChanged()
                    val local = localDeviceId()
                    syncGroupService
                        .getActiveMembers()
                        .asSequence()
                        .map { it.deviceId }
                        .filter { it != local }
                        .forEach { peerId ->
                            launch { channelArbiter.attemptFailbackPromotion(peerId, runtimeScope) }
                        }
                }
            }
        }
        runtimeScope.launch {
            channelArbiter.activeChannels.collect { channels ->
                channels.values.forEach { syncGroupService.updateActiveChannel(it) }
            }
        }
        runtimeScope.launch { rosterGossipLoop() }
    }

    fun stop() {
        val previous = scope ?: return
        scope = null
        previous.cancel()
        networkStateMonitor?.stop()
        runBlocking {
            sessionMutex.withLock {
                managedSessions.values.forEach { it.cancel() }
                managedSessions.clear()
            }
            activeConnections.closeAll()
            sessionRegistry.closeAll()
        }
    }

    fun close() = stop()

    suspend fun onPeerPaired(
        peerDeviceId: String,
        endpoints: List<String>,
    ) {
        endpoints.distinct().forEach { endpoint ->
            upsertCandidate(peerDeviceId, endpoint, EndpointDiscoverySource.MANUAL)
            gossipEndpointProvider?.recordAnnouncedEndpoints(peerDeviceId, listOf(endpoint))
        }
        ensurePeerConnected(peerDeviceId)
        broadcastRosterGossipNow()
    }

    suspend fun broadcastRosterGossipNow() {
        val local = syncGroupService.getLocalIdentity()
        val group = syncGroupService.getActiveGroup()
        val heads = decodeHeads(group.headHashesJson)
        val events = syncGroupService.getAllRosterEventsJson()
        val endpoints = localEndpointsProvider()
        val activeMembers = syncGroupService.getActiveMembers()
        val knownPeerEndpoints = buildKnownMemberEndpointsSnapshot(activeMembers, local.deviceId)
        val transport = httpClient.asRosterSyncTransport { resolveActivePeerChannel(it) }
        activeMembers
            .asSequence()
            .map { it.deviceId }
            .filter { it != local.deviceId }
            .forEach { peerId ->
                val liveConn = activeConnections.getPrimaryConnection(peerId)
                val liveSession = liveConn?.let { activeSessionForConnection(it) }
                if (liveConn != null && liveSession != null) {
                    sendEncryptedWsV4Frame(
                        crypto = crypto,
                        sessionRegistry = sessionRegistry,
                        conn = liveConn,
                        sessionHandle = liveSession.handle,
                        frameType = WsV4FrameType.ROSTER_DIGEST,
                        plaintext =
                            json
                                .encodeToString(
                                    WsV4RosterDigestPayload(group.groupId, group.activeKeyEpoch, heads),
                                ).encodeToByteArray(),
                    )
                    sendEncryptedWsV4Frame(
                        crypto = crypto,
                        sessionRegistry = sessionRegistry,
                        conn = liveConn,
                        sessionHandle = liveSession.handle,
                        frameType = WsV4FrameType.ROSTER_EVENTS,
                        plaintext =
                            json
                                .encodeToString(
                                    WsV4RosterEventsPayload(group.groupId, events),
                                ).encodeToByteArray(),
                    )
                    if (endpoints.isNotEmpty()) {
                        sendEncryptedWsV4Frame(
                            crypto = crypto,
                            sessionRegistry = sessionRegistry,
                            conn = liveConn,
                            sessionHandle = liveSession.handle,
                            frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                            plaintext =
                                json
                                    .encodeToString(
                                        WsV4EndpointAnnouncePayload(local.deviceId, endpoints),
                                    ).encodeToByteArray(),
                        )
                    }
                    knownPeerEndpoints.forEach { (otherDeviceId, otherEndpoints) ->
                        if (otherDeviceId != peerId && otherEndpoints.isNotEmpty()) {
                            sendEncryptedWsV4Frame(
                                crypto = crypto,
                                sessionRegistry = sessionRegistry,
                                conn = liveConn,
                                sessionHandle = liveSession.handle,
                                frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                                plaintext =
                                    json
                                        .encodeToString(
                                            WsV4EndpointAnnouncePayload(otherDeviceId, otherEndpoints),
                                        ).encodeToByteArray(),
                            )
                        }
                    }
                    runCatching { syncGroupService.endorseMemberIfNeeded(peerId) }
                    return@forEach
                }
                if (resolveActivePeerChannel(peerId) != null) {
                    transport.sendRosterDigest(peerId, group.groupId, heads)
                    transport.sendRosterEvents(peerId, group.groupId, events)
                }
            }
    }

    suspend fun promotePeerChannel(
        peerDeviceId: String,
        newEndpoint: String,
        newGen: Long,
        oldGen: Long,
    ): Result<Unit> {
        val runtimeScope = scope ?: return Result.failure(IllegalStateException("Sync v4 runtime is stopped"))
        upsertCandidate(peerDeviceId, newEndpoint, EndpointDiscoverySource.MANUAL)
        val ready = CompletableDeferred<com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionEntry>()
        startManagedSession(peerDeviceId, newEndpoint, newGen, ready)
        val entry =
            withTimeoutOrNull(10_000L.milliseconds) { ready.await() }
                ?: return Result.failure(IllegalStateException("Timed out opening promoted WS v4 channel"))
        val conn =
            activeConnections.getConnection(peerDeviceId, entry.sessionIdB64, newGen)
                ?: return Result.failure(IllegalStateException("Promoted WS v4 connection was not registered"))
        val promoted = wsConnector.sendChannelPromote(conn, entry.handle, newGen, oldGen, newEndpoint)
        if (promoted.isFailure) return promoted
        channelArbiter.acceptOwnerPromotion(
            peerDeviceId = peerDeviceId,
            endpoint = newEndpoint,
            localTier = classifyEndpointLocally(newEndpoint),
            newGen = newGen,
        )
        runtimeScope.launch {
            delay(2_000L.milliseconds)
            activeConnections.closePeerGeneration(peerDeviceId, oldGen)
            sessionRegistry.evictPeerGeneration(peerDeviceId, oldGen)
        }
        return Result.success(Unit)
    }

    suspend fun sendPasteEnvelopeToPeer(
        peerDeviceId: String,
        envelope: SyncEventEnvelope,
    ): Result<ChannelSendAck> {
        val payload = json.encodeToString(envelope).encodeToByteArray()
        val liveConn = activeConnections.getPrimaryConnection(peerDeviceId)
        val liveSession = liveConn?.let { activeSessionForConnection(it) }
        if (liveConn != null && liveSession != null) {
            val wsSend =
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = liveConn,
                    sessionHandle = liveSession.handle,
                    frameType = WsV4FrameType.PASTE_ENVELOPE,
                    plaintext = payload,
                ).map { ChannelSendAck(accepted = true) }
            if (wsSend.isSuccess) return wsSend
        }

        suspend fun sendOverHttp(channel: Pair<String, Long>): Result<ChannelSendAck> =
            httpClient.sendEnvelope(peerDeviceId, channel.first, channel.second, payload.decodeToString())

        val channel =
            resolveActivePeerChannel(peerDeviceId)
                ?: return Result.failure(IllegalStateException("No active channel for peer $peerDeviceId"))
        val first = sendOverHttp(channel)
        if (first.isSuccess) return first
        val replacement =
            channelArbiter.handlePrimaryFailure(peerDeviceId)
                ?: return first
        return sendOverHttp(replacement.endpoint to replacement.channelGeneration)
    }

    suspend fun resolveActivePeerChannel(peerDeviceId: String): Pair<String, Long>? {
        channelArbiter.activeChannels.value[peerDeviceId]?.let { return it.endpoint to it.channelGeneration }
        return peerConnectMutex(peerDeviceId).withLock {
            channelArbiter.activeChannels.value[peerDeviceId]?.let {
                return@withLock it.endpoint to it.channelGeneration
            }
            channelArbiter.connectBestChannel(peerDeviceId)?.let { it.endpoint to it.channelGeneration }
        }
    }

    private suspend fun peerConnectMutex(peerDeviceId: String): Mutex =
        peerConnectMutexGuard.withLock {
            peerConnectMutexes.getOrPut(peerDeviceId) { Mutex() }
        }

    private suspend fun handleDiscovery(
        discovered: com.destroyedteam.nemessixpaste.syncv4.contracts.DiscoveredPeerEndpoint,
    ) {
        if (discovered.removed) {
            channelArbiter.removeCandidate(discovered.deviceId, discovered.endpoint)
            return
        }
        upsertCandidate(discovered.deviceId, discovered.endpoint, discovered.source)
        ensurePeerConnected(discovered.deviceId)
    }

    private suspend fun upsertCandidate(
        peerDeviceId: String,
        endpoint: String,
        source: EndpointDiscoverySource,
    ) {
        channelArbiter.upsertCandidate(
            PeerCandidateEndpoint(
                deviceId = peerDeviceId,
                endpoint = endpoint,
                localTier = classifyEndpointLocally(endpoint),
                source = source,
                lastSeenAtMs = nowMs(),
            ),
        )
    }

    private suspend fun ensurePeerConnected(peerDeviceId: String) {
        if (peerDeviceId == localDeviceId()) return
        val channel =
            peerConnectMutex(peerDeviceId).withLock {
                channelArbiter.activeChannels.value[peerDeviceId]
                    ?: channelArbiter.connectBestChannel(peerDeviceId)
            } ?: return
        startManagedSession(peerDeviceId, channel.endpoint, channel.channelGeneration)
    }

    private suspend fun startManagedSession(
        peerDeviceId: String,
        endpoint: String,
        generation: Long,
        ready: CompletableDeferred<com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionEntry>? = null,
    ) {
        val runtimeScope = scope ?: return
        val key = "$peerDeviceId:$generation"
        sessionMutex.withLock {
            if (managedSessions[key]?.isActive == true) return
            val job =
                runtimeScope.launch {
                    try {
                        wsConnector.runManagedSession(
                            endpoint = endpoint,
                            channelGeneration = generation,
                            activeConnections = activeConnections,
                            dedupGate = dedupGate,
                            channelArbiter = channelArbiter,
                            gossipEndpointProvider = gossipEndpointProvider,
                            localEndpointsProvider = localEndpointsProvider,
                            onReceivePasteEnvelope = onReceivePasteEnvelope,
                            onPeerEndpointsDiscovered = { deviceId, endpoints ->
                                endpoints.forEach { upsertCandidate(deviceId, it, EndpointDiscoverySource.GOSSIP) }
                            },
                            onHandshakeComplete = { entry -> ready?.complete(entry) },
                        )
                    } finally {
                        ready?.completeExceptionally(IllegalStateException("WS v4 session ended before handshake"))
                        sessionMutex.withLock { managedSessions.remove(key) }
                    }
                }
            managedSessions[key] = job
        }
    }

    private suspend fun rosterGossipLoop() {
        while (currentCoroutineContext().isActive) {
            delay(gossipIntervalMs.milliseconds)
            val local = localDeviceId()
            syncGroupService
                .getActiveMembers()
                .asSequence()
                .map { it.deviceId }
                .filter { it != local }
                .forEach { peerId ->
                    ensurePeerConnected(peerId)
                    runCatching { syncRosterWithPeer(peerId) }
                }
        }
    }

    private suspend fun syncRosterWithPeer(peerDeviceId: String) {
        val group = syncGroupService.getActiveGroup()
        val heads = decodeHeads(group.headHashesJson)
        val transport = httpClient.asRosterSyncTransport { resolveActivePeerChannel(it) }
        transport.sendRosterDigest(peerDeviceId, group.groupId, heads)
        transport.sendRosterEvents(peerDeviceId, group.groupId, syncGroupService.getAllRosterEventsJson())
    }

    private suspend fun localDeviceId(): String = syncGroupService.getLocalIdentity().deviceId

    private suspend fun activeSessionForConnection(conn: WsV4ActiveConnections.LiveWsV4Connection): L1SessionEntry? =
        (sessionRegistry.lookupForRequest(conn.sessionIdB64) as? L1SessionLookup.Active)?.entry

    private fun buildKnownMemberEndpointsSnapshot(
        activeMembers: List<com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord>,
        localDeviceId: String,
    ): Map<String, List<String>> {
        val activeIds = activeMembers.mapTo(HashSet()) { it.deviceId }
        val gossipMap = gossipEndpointProvider?.snapshotEndpoints().orEmpty()
        val activeChannels = channelArbiter.activeChannels.value
        val result = LinkedHashMap<String, List<String>>()
        activeIds.forEach { memberId ->
            if (memberId == localDeviceId) return@forEach
            val combined =
                buildList {
                    activeChannels[memberId]?.endpoint?.takeIf { it.isNotBlank() }?.let { add(it) }
                    gossipMap[memberId].orEmpty().forEach { ep -> if (ep.isNotBlank()) add(ep) }
                }.distinct()
            if (combined.isNotEmpty()) {
                result[memberId] = combined
            }
        }
        return result
    }

    private fun decodeHeads(raw: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

    private fun classifyEndpointLocally(endpoint: String): LocalRouteTier {
        val authority = endpoint.substringAfter("://", endpoint).substringBefore('/').substringBefore('?')
        val host =
            if (authority.startsWith('[')) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBeforeLast(':')
            }
        return if (host == "localhost" || host == "127.0.0.1" || host == "::1") {
            LocalRouteTier.TIER_1A
        } else {
            LocalRouteTier.TIER_1B
        }
    }
}
