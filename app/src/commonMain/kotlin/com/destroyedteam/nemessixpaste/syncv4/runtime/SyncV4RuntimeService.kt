package com.destroyedteam.nemessixpaste.syncv4.runtime

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.net.NetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.routing.SyncV4PasteReceiveOutcome
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4CatchupPage
import com.destroyedteam.nemessixpaste.net.ws.WsV4ClientConnector
import com.destroyedteam.nemessixpaste.net.ws.WsV4EndpointAnnouncePayload
import com.destroyedteam.nemessixpaste.net.ws.WsV4FileChunkReqPayload
import com.destroyedteam.nemessixpaste.net.ws.WsV4FrameType
import com.destroyedteam.nemessixpaste.net.ws.WsV4IconReqPayload
import com.destroyedteam.nemessixpaste.net.ws.WsV4PasteCatchupReqPayload
import com.destroyedteam.nemessixpaste.net.ws.WsV4PendingPullRequests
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
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerCandidateEndpoint
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.withContext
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
    private val pendingPullRequests: WsV4PendingPullRequests? = null,
    private val onBuildCatchupRequest: (suspend () -> WsV4PasteCatchupReqPayload?)? = null,
    private val onBuildCatchupEnvelopes: (
        suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> List<SyncEventEnvelope>
    )? = null,
    private val onBuildCatchupPage: (
        suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> WsV4CatchupPage
    )? = null,
    private val onEnvelopeAcceptedForRelay: (
        suspend (sourcePeerDeviceId: String, envelope: SyncEventEnvelope) -> Unit
    )? = null,
    private val onPullFile: (suspend (peerDeviceId: String, requestJson: String, chunkIndex: Int) -> ByteArray?)? =
        null,
    private val onPullIcon: (
        suspend (peerDeviceId: String, source: String, originDeviceId: String?) -> ByteArray?
    )? = null,
    private val onLocalIdentityReady: (() -> Unit)? = null,
) {
    private data class PeerReconnectState(
        var consecutiveQuickExits: Int = 0,
        var reconnectJob: Job? = null,
    )

    private val logger = KotlinLogging.logger {}
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val sessionMutex = Mutex()
    private val reconnectMutex = Mutex()
    private val peerConnectMutexGuard = Mutex()
    private val peerConnectMutexes = HashMap<String, Mutex>()
    private val gossipedEndpointsMutex = Mutex()
    private val gossipedEndpointsByPeer = HashMap<String, MutableSet<String>>()
    private val managedSessions = mutableMapOf<String, Job>()
    private val peerReconnectStates = HashMap<String, PeerReconnectState>()
    private var scope: CoroutineScope? = null

    fun start() {
        if (scope != null) return
        val runtimeScope = CoroutineScope(SupervisorJob() + ioDispatcher)
        scope = runtimeScope
        networkStateMonitor?.start()
        runtimeScope.launch {
            syncGroupService.ensureInitialized()
            runCatching { onLocalIdentityReady?.invoke() }
            runCatching { channelArbiter.loadPersistedEndpoints() }
            val local = runCatching { localDeviceId() }.getOrNull()
            val activeMembers =
                runCatching { syncGroupService.getActiveMembers() }
                    .getOrDefault(emptyList())
                    .filter { member ->
                        member.state == GroupMemberRecord.STATE_ACTIVE &&
                            member.deviceId != local
                    }
            activeMembers.forEach { member ->
                launch {
                    runCatching { ensurePeerConnected(member.deviceId) }
                    runCatching { syncRosterWithPeer(member.deviceId) }
                }
            }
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
        runtimeScope.launch {
            var previousActiveIds = emptySet<String>()
            syncGroupService.status.collect { snapshot ->
                val localId = snapshot?.localDeviceId ?: return@collect
                val currentActiveIds =
                    snapshot.members
                        .asSequence()
                        .filter { it.state == GroupMemberRecord.STATE_ACTIVE && it.deviceId != localId }
                        .map { it.deviceId }
                        .toSet()
                val newlyActive = currentActiveIds - previousActiveIds
                previousActiveIds = currentActiveIds
                newlyActive.forEach { peerId ->
                    launch { runCatching { ensurePeerConnected(peerId) } }
                }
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
            cancelAllReconnectJobs(clearState = true)
            sessionMutex.withLock {
                managedSessions.values.forEach { it.cancel() }
                managedSessions.clear()
            }
            gossipedEndpointsMutex.withLock { gossipedEndpointsByPeer.clear() }
            activeConnections.closeAll()
            sessionRegistry.closeAll()
        }
    }

    fun close() = stop()

    suspend fun onPeerPaired(
        peerDeviceId: String,
        endpoints: List<String>,
    ) {
        resetPeerReconnectBackoff(peerDeviceId)
        endpoints.distinct().forEach { endpoint ->
            upsertCandidate(peerDeviceId, endpoint, EndpointDiscoverySource.MANUAL)
            gossipEndpointProvider?.recordAnnouncedEndpoints(peerDeviceId, listOf(endpoint))
        }
        ensurePeerConnected(peerDeviceId)
        if (channelArbiter.activeChannels.value[peerDeviceId] == null && endpoints.isNotEmpty()) {
            delay(250.milliseconds)
            endpoints.distinct().forEach { endpoint ->
                upsertCandidate(peerDeviceId, endpoint, EndpointDiscoverySource.MDNS)
                upsertCandidate(peerDeviceId, endpoint, EndpointDiscoverySource.MANUAL)
            }
            ensurePeerConnected(peerDeviceId)
        }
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

    suspend fun handleLocalIdentityRotated(
        oldDeviceId: String,
        newDeviceId: String,
    ) {
        logger.info {
            "SyncGroup v4 local identity rotated ($oldDeviceId -> $newDeviceId); resetting live sessions and channels"
        }
        withContext(NonCancellable) {
            cancelAllReconnectJobs(clearState = true)
            sessionMutex.withLock {
                managedSessions.values.forEach { it.cancel() }
                managedSessions.clear()
            }
            gossipedEndpointsMutex.withLock { gossipedEndpointsByPeer.clear() }
            runCatching { activeConnections.closeAll("Local identity rotated") }
            runCatching { sessionRegistry.closeAll() }
            runCatching { channelArbiter.clearAllState() }
            runCatching { onLocalIdentityReady?.invoke() }
        }
    }

    suspend fun pullFileChunkOverWs(
        peerDeviceId: String,
        chunkIndex: Int,
        requestJson: String,
    ): Result<ByteArray?> {
        val pending =
            pendingPullRequests
                ?: return Result.failure(IllegalStateException("WS v4 pending pull requests unavailable"))
        val liveConn =
            activeConnections.getPrimaryConnection(peerDeviceId)
                ?: return Result.failure(IllegalStateException("No live WS v4 connection for peer $peerDeviceId"))
        val liveSession =
            activeSessionForConnection(liveConn)
                ?: return Result.failure(IllegalStateException("No active L1 session for peer $peerDeviceId"))
        val requestId = UuidV7.generate(nowMs())
        val deferred =
            pending.register(
                requestId = requestId,
                peerDeviceId = peerDeviceId,
                connectionId = liveConn.sessionIdB64,
                maxBytes = MAX_WS_FILE_CHUNK_BYTES,
            )
        return try {
            val sendResult =
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = liveConn,
                    sessionHandle = liveSession.handle,
                    frameType = WsV4FrameType.FILE_CHUNK_REQ,
                    plaintext =
                        json
                            .encodeToString(
                                WsV4FileChunkReqPayload(
                                    requestId = requestId,
                                    chunkIndex = chunkIndex,
                                    pullRequestJson = requestJson,
                                ),
                            ).encodeToByteArray(),
                )
            if (sendResult.isFailure) {
                return Result.failure(
                    sendResult.exceptionOrNull() ?: IllegalStateException("Failed sending WS v4 FILE_CHUNK_REQ"),
                )
            }
            withTimeoutOrNull(WS_PULL_TIMEOUT_MS.milliseconds) {
                Result.success(deferred.await())
            } ?: Result.failure(IllegalStateException("Timed out waiting for WS v4 file chunk from $peerDeviceId"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        } finally {
            pending.cancel(requestId)
        }
    }

    suspend fun pullIconOverWs(
        peerDeviceId: String,
        source: String,
        originDeviceId: String? = null,
    ): Result<ByteArray?> {
        val pending =
            pendingPullRequests
                ?: return Result.failure(IllegalStateException("WS v4 pending pull requests unavailable"))
        val liveConn =
            activeConnections.getPrimaryConnection(peerDeviceId)
                ?: return Result.failure(IllegalStateException("No live WS v4 connection for peer $peerDeviceId"))
        val liveSession =
            activeSessionForConnection(liveConn)
                ?: return Result.failure(IllegalStateException("No active L1 session for peer $peerDeviceId"))
        val requestId = UuidV7.generate(nowMs())
        val deferred =
            pending.register(
                requestId = requestId,
                peerDeviceId = peerDeviceId,
                connectionId = liveConn.sessionIdB64,
                maxBytes = MAX_WS_ICON_BYTES,
            )
        return try {
            val sendResult =
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = liveConn,
                    sessionHandle = liveSession.handle,
                    frameType = WsV4FrameType.ICON_REQ,
                    plaintext =
                        json
                            .encodeToString(
                                WsV4IconReqPayload(
                                    requestId = requestId,
                                    source = source,
                                    originDeviceId = originDeviceId,
                                ),
                            ).encodeToByteArray(),
                )
            if (sendResult.isFailure) {
                return Result.failure(
                    sendResult.exceptionOrNull() ?: IllegalStateException("Failed sending WS v4 ICON_REQ"),
                )
            }
            withTimeoutOrNull(WS_PULL_TIMEOUT_MS.milliseconds) {
                Result.success(deferred.await())
            } ?: Result.failure(IllegalStateException("Timed out waiting for WS v4 icon from $peerDeviceId"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        } finally {
            pending.cancel(requestId)
        }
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
            gossipedEndpointsMutex.withLock {
                gossipedEndpointsByPeer[discovered.deviceId]?.remove(discovered.endpoint)
            }
            channelArbiter.removeCandidate(discovered.deviceId, discovered.endpoint)
            return
        }
        upsertCandidate(discovered.deviceId, discovered.endpoint, discovered.source)
        val isNewEndpoint =
            gossipedEndpointsMutex.withLock {
                gossipedEndpointsByPeer.getOrPut(discovered.deviceId) { LinkedHashSet() }.add(discovered.endpoint)
            }
        if (isNewEndpoint) {
            resetPeerReconnectBackoff(discovered.deviceId)
            scope?.launch {
                runCatching { gossipSinglePeerEndpoint(discovered.deviceId, discovered.endpoint) }
            }
        }
        ensurePeerConnected(discovered.deviceId)
    }

    private suspend fun gossipSinglePeerEndpoint(
        subjectDeviceId: String,
        endpoint: String,
    ) {
        val localId = runCatching { localDeviceId() }.getOrNull() ?: return
        if (subjectDeviceId == localId || endpoint.isBlank()) return
        val activeMembers =
            runCatching { syncGroupService.getActiveMembers() }
                .getOrDefault(emptyList())
                .filter { it.state == GroupMemberRecord.STATE_ACTIVE }
        if (activeMembers.none { it.deviceId == subjectDeviceId }) return
        val payload =
            json
                .encodeToString(WsV4EndpointAnnouncePayload(subjectDeviceId, listOf(endpoint)))
                .encodeToByteArray()
        activeMembers.forEach { member ->
            val targetPeerId = member.deviceId
            if (targetPeerId == localId || targetPeerId == subjectDeviceId) return@forEach
            val liveConn = activeConnections.getPrimaryConnection(targetPeerId) ?: return@forEach
            val liveSession = activeSessionForConnection(liveConn) ?: return@forEach
            sendEncryptedWsV4Frame(
                crypto = crypto,
                sessionRegistry = sessionRegistry,
                conn = liveConn,
                sessionHandle = liveSession.handle,
                frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                plaintext = payload,
            )
        }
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
        // Do not probe (and risk 10s quarantine on probeEndpoint rejection) before the peer
        // is actually present as STATE_ACTIVE in our local compiled roster; candidate endpoints
        // remain saved in channelArbiter and will dial immediately once ROSTER_EVENTS arrives.
        val isActiveMember =
            runCatching { syncGroupService.getActiveMembers() }
                .getOrDefault(emptyList())
                .any { it.deviceId == peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE }
        if (!isActiveMember) return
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
        cancelPeerReconnectJob(peerDeviceId)
        val key = "$peerDeviceId:$generation"
        sessionMutex.withLock {
            if (managedSessions[key]?.isActive == true) return
            val job =
                runtimeScope.launch {
                    val sessionStartedAtMs = nowMs()
                    var handshakeCompletedAtMs = 0L
                    var sessionResult: Result<Unit> = Result.success(Unit)
                    try {
                        sessionResult =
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
                                    if (endpoints.isNotEmpty() && deviceId != localDeviceId()) {
                                        runtimeScope.launch { runCatching { ensurePeerConnected(deviceId) } }
                                    }
                                },
                                onHandshakeComplete = { entry ->
                                    handshakeCompletedAtMs = nowMs()
                                    ready?.complete(entry)
                                },
                                pendingPullRequests = pendingPullRequests,
                                onBuildCatchupRequest = onBuildCatchupRequest,
                                onBuildCatchupEnvelopes = onBuildCatchupEnvelopes,
                                onBuildCatchupPage = onBuildCatchupPage,
                                onEnvelopeAcceptedForRelay = onEnvelopeAcceptedForRelay,
                                onPullFile = onPullFile,
                                onPullIcon = onPullIcon,
                            )
                    } finally {
                        withContext(NonCancellable) {
                            ready?.completeExceptionally(IllegalStateException("WS v4 session ended before handshake"))
                            sessionMutex.withLock { managedSessions.remove(key) }
                        }
                    }
                    if (activeConnections.getPrimaryConnection(peerDeviceId) == null) {
                        pendingPullRequests?.failPeer(peerDeviceId, "WS v4 session closed")
                    }
                    val endedAtMs = nowMs()
                    val activeDurationMs =
                        if (handshakeCompletedAtMs > 0L) {
                            (endedAtMs - handshakeCompletedAtMs).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                    val sessionHealthy =
                        handshakeCompletedAtMs > 0L &&
                            activeDurationMs >= HEALTHY_SESSION_MIN_DURATION_MS &&
                            (endedAtMs - sessionStartedAtMs) >= HEALTHY_SESSION_MIN_DURATION_MS
                    if (sessionHealthy) {
                        resetPeerReconnectBackoff(peerDeviceId)
                    }
                    val stillCurrentGeneration =
                        channelArbiter.activeChannels.value[peerDeviceId]?.channelGeneration == generation
                    if (currentCoroutineContext().isActive && stillCurrentGeneration) {
                        val failover =
                            if (sessionResult.isFailure) {
                                runCatching { channelArbiter.handlePrimaryFailure(peerDeviceId) }.getOrNull()
                            } else {
                                null
                            }
                        if (failover != null) {
                            startManagedSession(peerDeviceId, failover.endpoint, failover.channelGeneration)
                        } else {
                            val delayMs = computeNextReconnectDelayMs(peerDeviceId, sessionHealthy)
                            schedulePeerReconnect(
                                runtimeScope = runtimeScope,
                                peerDeviceId = peerDeviceId,
                                generation = generation,
                                delayMs = delayMs,
                            )
                        }
                    }
                }
            managedSessions[key] = job
        }
    }

    private suspend fun resetPeerReconnectBackoff(peerDeviceId: String) {
        reconnectMutex.withLock {
            val state = peerReconnectStates[peerDeviceId] ?: return@withLock
            state.consecutiveQuickExits = 0
            state.reconnectJob?.cancel()
            state.reconnectJob = null
        }
    }

    private suspend fun cancelPeerReconnectJob(peerDeviceId: String) {
        reconnectMutex.withLock {
            val state = peerReconnectStates[peerDeviceId] ?: return@withLock
            state.reconnectJob?.cancel()
            state.reconnectJob = null
        }
    }

    private suspend fun cancelAllReconnectJobs(clearState: Boolean = true) {
        reconnectMutex.withLock {
            peerReconnectStates.values.forEach { it.reconnectJob?.cancel() }
            if (clearState) {
                peerReconnectStates.clear()
            } else {
                peerReconnectStates.values.forEach { it.reconnectJob = null }
            }
        }
    }

    private suspend fun computeNextReconnectDelayMs(
        peerDeviceId: String,
        sessionHealthy: Boolean,
    ): Long =
        reconnectMutex.withLock {
            val state = peerReconnectStates.getOrPut(peerDeviceId) { PeerReconnectState() }
            if (sessionHealthy) {
                state.consecutiveQuickExits = 0
                RECONNECT_BACKOFF_DELAYS_MS.first()
            } else {
                state.consecutiveQuickExits += 1
                val idx = (state.consecutiveQuickExits - 1).coerceIn(0, RECONNECT_BACKOFF_DELAYS_MS.lastIndex)
                RECONNECT_BACKOFF_DELAYS_MS[idx]
            }
        }

    private suspend fun schedulePeerReconnect(
        runtimeScope: CoroutineScope,
        peerDeviceId: String,
        generation: Long,
        delayMs: Long,
    ) {
        reconnectMutex.withLock {
            val state = peerReconnectStates.getOrPut(peerDeviceId) { PeerReconnectState() }
            state.reconnectJob?.cancel()
            state.reconnectJob =
                runtimeScope.launch {
                    delay(delayMs.milliseconds)
                    val stillActive =
                        runCatching { syncGroupService.getActiveMembers() }
                            .getOrDefault(emptyList())
                            .any {
                                it.deviceId == peerDeviceId &&
                                    it.state == GroupMemberRecord.STATE_ACTIVE
                            }
                    val currentChannel = channelArbiter.activeChannels.value[peerDeviceId]
                    val currentGenStillMatches =
                        currentChannel == null || currentChannel.channelGeneration == generation
                    if (stillActive &&
                        currentGenStillMatches &&
                        activeConnections.getPrimaryConnection(peerDeviceId) == null
                    ) {
                        runCatching { ensurePeerConnected(peerDeviceId) }
                    }
                }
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
        activeMembers: List<GroupMemberRecord>,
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

    companion object {
        private const val HEALTHY_SESSION_MIN_DURATION_MS: Long = 15_000L
        private val RECONNECT_BACKOFF_DELAYS_MS: LongArray =
            longArrayOf(1_500L, 3_000L, 6_000L, 15_000L, 30_000L)
        private const val WS_PULL_TIMEOUT_MS: Long = 30_000L
        private const val MAX_WS_FILE_CHUNK_BYTES: Int = 2 * 1024 * 1024
        private const val MAX_WS_ICON_BYTES: Int = 2 * 1024 * 1024
    }
}
