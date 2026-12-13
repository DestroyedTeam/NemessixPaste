package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.dto.pull.PullFileRequest
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.net.plugin.ServerDecryptionPluginFactory
import com.destroyedteam.nemessixpaste.net.plugin.ServerEncryptPluginFactory
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpRequest
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpResponse
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeRequest
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeResponse
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.net.routing.SyncV4PasteReceiveOutcome
import com.destroyedteam.nemessixpaste.net.routing.bindAuthenticatedRemoteIdentity
import com.destroyedteam.nemessixpaste.net.routing.pairingV3Routing
import com.destroyedteam.nemessixpaste.net.routing.pasteRouting
import com.destroyedteam.nemessixpaste.net.routing.pullRouting
import com.destroyedteam.nemessixpaste.net.routing.pushRouting
import com.destroyedteam.nemessixpaste.net.routing.syncRouting
import com.destroyedteam.nemessixpaste.net.routing.syncV4Routing
import com.destroyedteam.nemessixpaste.net.routing.wsRouting
import com.destroyedteam.nemessixpaste.net.ws.WS_MAX_FRAME_SIZE
import com.destroyedteam.nemessixpaste.net.ws.WsMessageHandler
import com.destroyedteam.nemessixpaste.net.ws.WsSessionManager
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4CatchupPage
import com.destroyedteam.nemessixpaste.net.ws.WsV4PendingPullRequests
import com.destroyedteam.nemessixpaste.net.ws.wsV4Routing
import com.destroyedteam.nemessixpaste.pairing.v3.PairingProtocolV3Service
import com.destroyedteam.nemessixpaste.pairing.v3.PairingVersionCoordinator
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.PendingKeyExchangeStore
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.utils.failResponse
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.io.readByteArray
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

open class DefaultServerModule(
    private val appControl: AppControl,
    private val appInfo: AppInfo,
    private val appTokenApi: AppTokenApi,
    private val cacheManager: CacheManager,
    private val configManager: CommonConfigManager,
    private val exceptionHandler: ExceptionHandler,
    private val nearbyDeviceManager: NearbyDeviceManager,
    private val networkInterfaceService: NetworkInterfaceService,
    private val pairingProtocolV3Service: PairingProtocolV3Service,
    private val pairingVersionCoordinator: PairingVersionCoordinator,
    private val pendingKeyExchangeStore: PendingKeyExchangeStore,
    private val pasteboardService: PasteboardService,
    private val pasteDao: PasteDao,
    private val pastePullService: PastePullService,
    private val pasteReleaseService: PasteReleaseService,
    private val pushSessionManager: PushSessionManager,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureStore: SecureStore,
    private val syncApi: SyncApi,
    private val syncInfoFactory: SyncInfoFactory,
    private val syncRoutingApi: SyncRoutingApi,
    private val serverEncryptPluginFactory: ServerEncryptPluginFactory,
    private val serverDecryptionPluginFactory: ServerDecryptionPluginFactory,
    private val userDataPathProvider: UserDataPathProvider,
    private val wsMessageHandler: WsMessageHandler,
    private val wsSessionManager: WsSessionManager,
    private val syncV4CryptoGateway: SyncV4CryptoGateway? = null,
    private val syncGroupService: SyncGroupService? = null,
    private val l1SessionRegistry: L1SessionRegistry? = null,
    private val pairingV4Coordinator: DefaultPairingV4Coordinator? = null,
    private val syncEventDedupGate: SyncEventDedupGate? = null,
    private val peerChannelArbiterService: PeerChannelArbiterService? = null,
    private val wsV4ActiveConnections: WsV4ActiveConnections? = null,
    private val gossipEndpointProvider: GossipEndpointProvider? = null,
    private val causalEchoGuard: CausalEchoGuard? = null,
    private val localV4EndpointsProvider: (suspend () -> List<String>)? = null,
    private val syncV4PastePipeline: SyncV4PastePipeline? = null,
    private val onLegacyUpgradeRequest: (
        suspend (sourceIp: String, request: LegacyUpgradeHttpRequest) -> LegacyUpgradeHttpResponse
    )? = null,
    private val onPairingMergeExchange: (
        suspend (sourceIp: String, request: PairingMergeExchangeRequest) -> PairingMergeExchangeResponse
    )? = null,
    private val wsV4PendingPullRequests: WsV4PendingPullRequests? = null,
) : ServerModule {

    private val logger = KotlinLogging.logger {}
    private val codecs = getCodecsUtils()
    private val jsonUtils = getJsonUtils()

    override fun installModules(): Application.() -> Unit =
        {
            install(ContentNegotiation) {
                json(getJsonUtils().JSON)
            }
            install(StatusPages) {
                exception(Exception::class) { call, cause ->
                    logger.error(cause) { "Unhandled exception" }
                    failResponse(call, StandardErrorCode.UNKNOWN_ERROR.toErrorCode())
                }
                exceptionHandler.handler()()
            }
            install(io.ktor.server.websocket.WebSockets) {
                pingPeriodMillis = 30_000
                timeoutMillis = 15_000
                maxFrameSize = WS_MAX_FRAME_SIZE
            }
            install(serverEncryptPluginFactory.createPlugin())
            install(serverDecryptionPluginFactory.createPlugin())
            intercept(ApplicationCallPipeline.Setup) {
                logger.debug {
                    "Received request: ${call.request.httpMethod.value} ${call.request.uri} ${call.request.contentType()}"
                }
            }
            val pasteRoutingScope =
                namedScope(
                    ioDispatcher,
                    "DefaultServerModule.pasteRoutingScope",
                    SupervisorJob(coroutineContext[Job]),
                )
            routing {
                syncRouting(
                    appInfo,
                    appTokenApi,
                    configManager,
                    exceptionHandler,
                    nearbyDeviceManager,
                    networkInterfaceService,
                    pendingKeyExchangeStore,
                    secureKeyPairSerializer,
                    secureStore,
                    syncApi,
                    syncInfoFactory,
                    syncRoutingApi,
                    ::trustSyncInfo,
                    ::releasePendingKeyExchange,
                    pairingVersionCoordinator,
                    pairingProtocolV3Service::hasActiveSession,
                    { !pairingProtocolV3Service.acceptanceWindow.isLocked() },
                )
                pairingV3Routing(
                    pairingProtocolV3Service,
                    pairingVersionCoordinator,
                    ::releasePendingKeyExchange,
                    ::trustSyncInfo,
                )
                val legacyMigratedCheck: (suspend (String) -> Boolean)? =
                    syncGroupService?.let { svc -> { id -> svc.isLegacyMigratedToV4(id) } }
                val legacyBridgeCheck: (suspend (String) -> Boolean)? =
                    syncGroupService?.let { svc -> { id -> svc.isLegacyBridgePeer(id) } }

                pasteRouting(
                    appControl,
                    appInfo,
                    pasteboardService,
                    pasteReleaseService,
                    pastePullService,
                    pasteRoutingScope,
                    pushSessionManager,
                    syncRoutingApi,
                    isLegacyMigratedToV4 = legacyMigratedCheck,
                )
                pullRouting(
                    appInfo,
                    cacheManager,
                    pasteDao,
                    syncRoutingApi,
                    userDataPathProvider,
                    isLegacyMigratedToV4 = legacyMigratedCheck,
                    isLegacyBridgePeer = legacyBridgeCheck,
                )
                pushRouting(
                    appInfo,
                    pushSessionManager,
                    syncRoutingApi,
                    userDataPathProvider,
                )
                wsRouting(
                    appInfo,
                    secureStore,
                    wsSessionManager,
                    wsMessageHandler,
                    isLegacyMigratedToV4 = legacyMigratedCheck,
                )

                val v4Crypto = syncV4CryptoGateway
                val v4Group = syncGroupService
                val v4Sessions = l1SessionRegistry
                val v4Pairing = pairingV4Coordinator
                val v4Dedup = syncEventDedupGate
                if (v4Crypto != null && v4Group != null && v4Sessions != null && v4Pairing != null && v4Dedup != null) {
                    syncV4Routing(
                        crypto = v4Crypto,
                        syncGroupService = v4Group,
                        sessionRegistry = v4Sessions,
                        pairingCoordinator = v4Pairing,
                        dedupGate = v4Dedup,
                        channelArbiter = peerChannelArbiterService,
                        onReceivePasteEnvelope = { peerDeviceId, envelope ->
                            syncV4PastePipeline?.receiveAndPersistV4Envelope(peerDeviceId, envelope)
                                ?: handleIncomingSyncV4Envelope(v4Crypto, v4Group, peerDeviceId, envelope)
                        },
                        onPullPasteBatch = { peerDeviceId, createTime, limit ->
                            val clamped = limit.coerceIn(1L, 50L)
                            val pipeline = syncV4PastePipeline
                            if (pipeline != null) {
                                val memberJoinedAtMs = pipeline.resolveMemberJoinedAtMsForPeer(peerDeviceId)
                                if (memberJoinedAtMs <= 0L) {
                                    "[]".encodeToByteArray()
                                } else {
                                    val effectiveAfter = maxOf(createTime ?: 0L, memberJoinedAtMs - 1L)
                                    val list =
                                        pasteDao
                                            .getRecentPasteDataAfterCreateTime(effectiveAfter, clamped)
                                            .filter { it.createTime >= memberJoinedAtMs }
                                    jsonUtils.JSON.encodeToString(list).encodeToByteArray()
                                }
                            } else {
                                val list =
                                    if (createTime != null) {
                                        pasteDao.getRecentPasteDataAfterCreateTime(createTime, clamped)
                                    } else {
                                        pasteDao.getRecentPasteDataByAppInstanceId(clamped)
                                    }
                                jsonUtils.JSON.encodeToString(list).encodeToByteArray()
                            }
                        },
                        onPullFile = { peerDeviceId, requestJson, chunkIndex ->
                            readV4PullFileChunk(peerDeviceId, requestJson, chunkIndex)
                        },
                        onPullIcon = { _, source, originDeviceId ->
                            readV4PullIcon(source, originDeviceId)
                        },
                        onLegacyUpgradeRequest = onLegacyUpgradeRequest,
                        onPairingMergeExchange = onPairingMergeExchange,
                        onEnvelopeAcceptedForRelay = { sourcePeerDeviceId, envelope ->
                            syncV4PastePipeline?.relayAcceptedEnvelopeIfEnabled(sourcePeerDeviceId, envelope)
                        },
                    )
                    wsV4Routing(
                        crypto = v4Crypto,
                        syncGroupService = v4Group,
                        sessionRegistry = v4Sessions,
                        dedupGate = v4Dedup,
                        channelArbiter = peerChannelArbiterService,
                        gossipEndpointProvider = gossipEndpointProvider,
                        activeConnections = wsV4ActiveConnections ?: WsV4ActiveConnections(),
                        localEndpointsProvider = localV4EndpointsProvider ?: { emptyList() },
                        onReceivePasteEnvelope = { peerDeviceId, envelope ->
                            syncV4PastePipeline?.receiveAndPersistV4Envelope(peerDeviceId, envelope)
                                ?: handleIncomingSyncV4Envelope(v4Crypto, v4Group, peerDeviceId, envelope)
                        },
                        pendingPullRequests = wsV4PendingPullRequests,
                        onBuildCatchupRequest = {
                            syncV4PastePipeline?.buildCatchupRequestPayload()
                        },
                        onBuildCatchupPage = { peerDeviceId, request ->
                            syncV4PastePipeline?.buildCatchupPageForPeer(peerDeviceId, request)
                                ?: WsV4CatchupPage(emptyList())
                        },
                        onEnvelopeAcceptedForRelay = { sourcePeerDeviceId, envelope ->
                            syncV4PastePipeline?.relayAcceptedEnvelopeIfEnabled(sourcePeerDeviceId, envelope)
                        },
                        onPullFile = { peerDeviceId, requestJson, chunkIndex ->
                            readV4PullFileChunk(peerDeviceId, requestJson, chunkIndex)
                        },
                        onPullIcon = { _, source, originDeviceId ->
                            readV4PullIcon(source, originDeviceId)
                        },
                    )
                }
            }
        }

    private suspend fun handleIncomingSyncV4Envelope(
        crypto: SyncV4CryptoGateway,
        groupService: SyncGroupService,
        peerDeviceId: String,
        envelope: SyncEventEnvelope,
    ): SyncV4PasteReceiveOutcome {
        if (!appControl.isReceiveEnabled()) {
            return SyncV4PasteReceiveOutcome(transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE)
        }
        val plaintextBytes: ByteArray =
            if (!envelope.wrappedCekNonceB64.isNullOrBlank() && !envelope.wrappedCekCiphertextB64.isNullOrBlank()) {
                val gskB64 =
                    groupService.resolveGskForEnvelope(envelope.keyEpoch, envelope.keyEventId)
                        ?: error("Missing GSK for epoch=${envelope.keyEpoch}, keyEventId=${envelope.keyEventId}")
                val nonceBytes = codecs.base64Decode(envelope.wrappedCekNonceB64)
                val wrappedCekBytes = codecs.base64Decode(envelope.wrappedCekCiphertextB64)
                val cekResp =
                    crypto
                        .unwrapCek(
                            buildJsonObject {
                                put("gskB64", gskB64)
                                put("groupId", envelope.groupId)
                                put("keyEpoch", envelope.keyEpoch)
                                put("keyEventId", envelope.keyEventId)
                                put("originDeviceId", envelope.originDeviceId)
                                put("eventId", envelope.eventId)
                                put(
                                    "wrappedCek",
                                    buildJsonObject {
                                        put("nonce", buildJsonArray { nonceBytes.forEach { add(it.toInt() and 0xFF) } })
                                        put(
                                            "ciphertext",
                                            buildJsonArray { wrappedCekBytes.forEach { add(it.toInt() and 0xFF) } },
                                        )
                                    },
                                )
                            }.toString(),
                        ).getOrThrow()
                val cekB64 = cekResp["cekB64"]!!.jsonPrimitive.content
                val eventIdBytesB64 = codecs.base64Encode(UuidV7.parseBytes(envelope.eventId))
                val opened =
                    crypto
                        .openManifestChunk(
                            buildJsonObject {
                                put("cekB64", cekB64)
                                put("groupId", envelope.groupId)
                                put("eventId", envelope.eventId)
                                put("eventIdBytesB64", eventIdBytesB64)
                                put("fileIdx", 0)
                                put("chunkIdx", 0)
                                put("expectedChunkSha256", envelope.contentHash)
                                put("ciphertextB64", envelope.payloadCiphertext)
                            }.toString(),
                        ).getOrThrow()
                codecs.base64Decode(opened["plaintextB64"]!!.jsonPrimitive.content)
            } else {
                runCatching { codecs.base64Decode(envelope.payloadCiphertext) }
                    .getOrElse { envelope.payloadCiphertext.encodeToByteArray() }
            }

        val pasteData =
            jsonUtils.JSON
                .decodeFromString<PasteData>(plaintextBytes.decodeToString())
                .bindAuthenticatedRemoteIdentity(peerDeviceId)
        causalEchoGuard?.recordRemoteClipboardWrite(
            remoteEventId = envelope.eventId,
            pasteType = envelope.pasteType,
            contentSha256 = envelope.contentHash,
            canonicalImageSha256 = envelope.canonicalImageSha256,
        )
        pasteboardService.tryWriteRemotePasteboard(pasteData).getOrThrow()
        pastePullService.updateMaxCreateTime(peerDeviceId, pasteData.createTime)
        appControl.completeReceiveOperation()
        return SyncV4PasteReceiveOutcome(
            pasteDataId = pasteData.id.takeIf { it > 0L },
            transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
        )
    }

    internal suspend fun readV4PullFileChunk(
        peerDeviceId: String,
        requestJson: String,
        headerChunkIndex: Int,
    ): ByteArray? =
        readV4PullFileChunk(
            cacheManager = cacheManager,
            pasteDao = pasteDao,
            syncGroupDao = syncV4PastePipeline?.syncGroupDao,
            syncV4PastePipeline = syncV4PastePipeline,
            peerDeviceId = peerDeviceId,
            requestJson = requestJson,
            headerChunkIndex = headerChunkIndex,
        )

    internal suspend fun readV4PullIcon(
        source: String,
        originDeviceId: String? = null,
    ): ByteArray? =
        readV4PullIcon(
            appInfo = appInfo,
            userDataPathProvider = userDataPathProvider,
            source = source,
            originDeviceId = originDeviceId,
        )

    /**
     * The single release path for a peer's pending v2 key exchange. Every
     * stored exchange owns exactly one token-refresh count and one pending
     * verifier; whoever removes the entry must release both, so all routes
     * (confirm success/expiry, client cancel, v3 takeover) funnel through here.
     */
    private fun releasePendingKeyExchange(appInstanceId: String) {
        if (pendingKeyExchangeStore.remove(appInstanceId)) {
            // releaseVerifier decrements only when the verifier is still
            // pending, so a UI reap that already released this peer (device
            // went offline) cannot be double-counted here.
            appTokenApi.releaseVerifier(appInstanceId)
        }
    }

    private fun trustSyncInfo(
        appInstanceId: String,
        host: String?,
        preRegisteredSyncInfo: SyncInfo?,
    ) {
        // The pre-registered SyncInfo comes from a client-supplied header; the trust
        // decision was made for the AUTHENTICATED appInstanceId, so a header carrying
        // a different identity must never register under it.
        val verifiedPreRegistered =
            preRegisteredSyncInfo?.takeIf { it.appInfo.appInstanceId == appInstanceId }
        if (preRegisteredSyncInfo != null && verifiedPreRegistered == null) {
            logger.warn {
                "trustSyncInfo: dropping pre-registered SyncInfo whose appInstanceId " +
                    "${preRegisteredSyncInfo.appInfo.appInstanceId} does not match authenticated $appInstanceId"
            }
        }
        val syncInfo =
            nearbyDeviceManager.nearbySyncInfos.value
                .firstOrNull {
                    it.appInfo.appInstanceId == appInstanceId
                }
                ?: verifiedPreRegistered
        if (syncInfo != null) {
            syncRoutingApi.trustSyncInfo(syncInfo, host)
        } else {
            logger.warn { "trustSyncInfo: $appInstanceId not found in nearby devices or preRegistered" }
        }
    }
}

internal suspend fun readV4PullFileChunk(
    cacheManager: CacheManager,
    requestJson: String,
    headerChunkIndex: Int,
): ByteArray? =
    readV4PullFileChunk(
        cacheManager = cacheManager,
        pasteDao = null,
        syncGroupDao = null,
        syncV4PastePipeline = null,
        peerDeviceId = "",
        requestJson = requestJson,
        headerChunkIndex = headerChunkIndex,
    )

internal suspend fun readV4PullFileChunk(
    cacheManager: CacheManager,
    pasteDao: PasteDao?,
    syncGroupDao: SyncGroupDao?,
    syncV4PastePipeline: SyncV4PastePipeline?,
    peerDeviceId: String,
    requestJson: String,
    headerChunkIndex: Int,
): ByteArray? {
    val jsonUtils = getJsonUtils()
    val fileUtils = getFileUtils()
    val memberJoinedAtMs =
        if (syncV4PastePipeline != null) {
            val joinedAt = syncV4PastePipeline.resolveMemberJoinedAtMsForPeer(peerDeviceId)
            if (joinedAt <= 0L) return null
            joinedAt
        } else {
            0L
        }
    val req =
        runCatching { jsonUtils.JSON.decodeFromString<PullFileRequest>(requestJson) }.getOrNull() ?: return null
    val reqOriginDeviceId = req.originDeviceId?.trim()?.takeIf { it.isNotBlank() }
    val reqEventId = req.eventId?.trim()?.takeIf { it.isNotBlank() }
    val reqOriginSeq = req.originSeq
    val hasExplicitV4Key = reqOriginDeviceId != null || reqEventId != null || reqOriginSeq != null
    val groupId = syncGroupDao?.getActiveSyncGroup()?.groupId
    val eventRecord =
        if (syncGroupDao != null) {
            when {
                groupId != null && reqOriginDeviceId != null && reqEventId != null ->
                    syncGroupDao.getPasteEventByKey(groupId, reqOriginDeviceId, reqEventId)
                        ?: reqOriginSeq?.let { seq ->
                            syncGroupDao.getPasteEventByOriginSeq(groupId, reqOriginDeviceId, seq)
                        }
                groupId != null && reqOriginDeviceId != null && reqOriginSeq != null ->
                    syncGroupDao.getPasteEventByOriginSeq(groupId, reqOriginDeviceId, reqOriginSeq)
                !hasExplicitV4Key ->
                    syncGroupDao.getPasteEventByPasteDataId(req.id)
                else -> null
            }
        } else {
            null
        }
    val resolvedPasteId =
        eventRecord?.pasteDataId
            ?: if (!hasExplicitV4Key) {
                req.id
            } else {
                return null
            }
    val pasteRow = pasteDao?.getNoDeletePasteData(resolvedPasteId)
    if (pasteRow != null && pasteRow.pasteState != PasteState.LOADED) {
        return null
    }
    if (syncV4PastePipeline != null) {
        val pasteTimestamp = eventRecord?.createdAt ?: pasteRow?.createTime ?: 0L
        if (pasteTimestamp < memberJoinedAtMs) {
            return null
        }
    }
    val filesIndex = cacheManager.getFilesIndex(resolvedPasteId) ?: return null
    val idx = req.chunkIndex.takeIf { it >= 0 } ?: headerChunkIndex
    val chunk = filesIndex.getChunk(idx) ?: return null
    return coroutineScope {
        val channel = ByteChannel(autoFlush = true)
        val reader = async(ioDispatcher) { channel.readRemaining().readByteArray() }
        try {
            fileUtils.readFilesChunk(chunk, channel)
            channel.close()
        } catch (e: Throwable) {
            channel.close(e)
            throw e
        }
        reader.await()
    }
}

internal suspend fun readV4PullIcon(
    appInfo: AppInfo,
    userDataPathProvider: UserDataPathProvider,
    source: String,
    originDeviceId: String? = null,
): ByteArray? {
    val fileUtils = getFileUtils()
    val candidateNamespaces =
        buildList {
            originDeviceId?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
            add(appInfo.appInstanceId)
        }.distinct()
    val iconPath =
        candidateNamespaces
            .asSequence()
            .mapNotNull { namespace ->
                runCatching { userDataPathProvider.resolveIconPath(namespace, source) }.getOrNull()
            }.firstOrNull { fileUtils.existFile(it) }
            ?: return null
    return coroutineScope {
        val channel = ByteChannel(autoFlush = true)
        val reader = async(ioDispatcher) { channel.readRemaining().readByteArray() }
        try {
            fileUtils.readFile(iconPath, channel)
            channel.close()
        } catch (e: Throwable) {
            channel.close(e)
            throw e
        }
        reader.await()
    }
}
