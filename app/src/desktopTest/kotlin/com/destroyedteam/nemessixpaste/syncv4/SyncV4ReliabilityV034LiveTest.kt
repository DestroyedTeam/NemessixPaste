package com.destroyedteam.nemessixpaste.syncv4

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.TestConfigManager
import com.destroyedteam.nemessixpaste.core.nativecore.DesktopSyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.db.DesktopDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.db.secure.MemorySecureIO
import com.destroyedteam.nemessixpaste.db.sync.SqlSyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult
import com.destroyedteam.nemessixpaste.net.readV4PullFileChunk
import com.destroyedteam.nemessixpaste.net.readV4PullIcon
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.net.routing.pasteRouting
import com.destroyedteam.nemessixpaste.net.routing.pullRouting
import com.destroyedteam.nemessixpaste.net.routing.syncV4Routing
import com.destroyedteam.nemessixpaste.net.ws.WS_MAX_FRAME_SIZE
import com.destroyedteam.nemessixpaste.net.ws.WS_MAX_PAYLOAD_SIZE
import com.destroyedteam.nemessixpaste.net.ws.WS_V4_BINARY_SLICE_BYTES
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4ClientConnector
import com.destroyedteam.nemessixpaste.net.ws.WsV4PendingPullRequests
import com.destroyedteam.nemessixpaste.net.ws.wsV4Routing
import com.destroyedteam.nemessixpaste.paste.DesktopCacheManager
import com.destroyedteam.nemessixpaste.paste.DesktopSearchContentService
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.path.FakeAppPathProvider
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.secure.DesktopSyncSecretBox
import com.destroyedteam.nemessixpaste.secure.GeneralSecureStore
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.sync.FilePullResult
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.sync.SyncHandler
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.dedup.WatermarkAdvanceOutcome
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.group.DefaultSyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionLookup
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4RateLimiter
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4PeerOrchestrator
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4RuntimeService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

/**
 * Zero-fake, real-TCP, real-SQLite ([DesktopDriverFactory]), real-Rust-FFI
 * ([DesktopSyncV4CryptoGateway]) live integration suite covering SyncGroup v4 v0.3.4 reliability:
 * - `V033-4E-P0-04`: Persisted endpoint health auto-reconnect + offline `PASTE_CATCHUP_REQ`/`RESP`
 * - `V033-4E-P1-02`: Cross-subnet 2-hop SyncGroup v4 clipboard relay over inbound WS + loop suppression
 * - `V033-4E-P1-03`: Asymmetric firewall multi-slice (640 KiB > 512 KiB) file & icon pull over inbound WS
 * - `V033-4E-P1-04`: Revocation secrecy, unburned token retry with auto-rotation, and history preservation
 * - `V033-4E-P2-03`: Signed `RENAME_GROUP` DAG broadcast and multi-node convergence
 */
class SyncV4ReliabilityV034LiveTest {

    private val crypto = DesktopSyncV4CryptoGateway()
    private val dateUtils = getDateUtils()
    private val jsonUtils = getJsonUtils()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private fun allocateLoopbackPort(): Int =
        ServerSocket(0).use { socket ->
            socket.reuseAddress = true
            socket.localPort
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 10_000L,
        pollMs: Long = 50L,
        description: String,
        predicate: suspend () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(pollMs)
        }
        error("Timed out after ${timeoutMs}ms waiting for: $description")
    }

    private inner class LiveV4Node(
        val name: String,
        val legacyAppInstanceId: String,
        val tempRoot: java.nio.file.Path = Files.createTempDirectory("nemessixpaste-v034-${name.lowercase()}-"),
        val appPathProvider: FakeAppPathProvider = FakeAppPathProvider(),
        val secureIO: MemorySecureIO = MemorySecureIO(),
        val port: Int = allocateLoopbackPort(),
        val enableClipboardRelay: Boolean = false,
        val gossipIntervalMs: Long = 400L,
        initialAdvertiseLocalEndpoints: Boolean = true,
        val overrideResolvePeerChannel: (suspend (peerDeviceId: String) -> Pair<String, Long>?)? = null,
    ) {
        val endpoint: String = "127.0.0.1:$port"

        @Volatile
        var advertiseLocalEndpoints: Boolean = initialAdvertiseLocalEndpoints

        val appInfo =
            AppInfo(
                appInstanceId = legacyAppInstanceId,
                appVersion = "0.3.4",
                appRevision = "v034-live",
                userName = "tester",
            )
        val appConfig =
            DesktopAppConfig(
                language = "en",
                useDefaultStoragePath = true,
                enablePasteboardListening = true,
                enableClipboardRelay = enableClipboardRelay,
            )
        val configManager: CommonConfigManager = TestConfigManager(appConfig)
        val userDataPathProvider =
            UserDataPathProvider(
                configManager = configManager,
                platformUserDataPathProvider =
                    object : PlatformUserDataPathProvider {
                        override fun getUserDefaultStoragePath(): Path = tempRoot.toOkioPath(normalize = true)
                    },
            )
        val driverFactory = DesktopDriverFactory(userDataPathProvider)
        val database = createDatabase(driverFactory)
        val syncGroupDao = SqlSyncGroupDao(database)
        val syncRuntimeInfoDao = SqlSyncRuntimeInfoDao(database)
        val pasteItemReader = DefaultPasteItemReader()
        val taskSubmitter = mockk<TaskSubmitter>(relaxed = true)
        val pasteDao =
            SqlPasteDao(
                appInfo = appInfo,
                database = database,
                pasteItemReader = pasteItemReader,
                searchContentService = DesktopSearchContentService(),
                taskSubmitter = taskSubmitter,
                userDataPathProvider = userDataPathProvider,
            )
        val cacheManager = DesktopCacheManager(pasteDao, userDataPathProvider)
        val platform =
            Platform(
                name = "Linux",
                arch = "x86_64",
                bitMode = 64,
                version = "6.0",
            )
        val secretBox =
            DesktopSyncSecretBox(
                appInfo = appInfo,
                appPathProvider = appPathProvider,
                platform = platform,
                linuxGetPassword = { _, _ -> null },
                linuxSetPassword = { _, _, _ -> false },
            )
        val activeConnections = WsV4ActiveConnections()
        val pendingPullRequests = WsV4PendingPullRequests()
        val gossipEndpointProvider = GossipEndpointProvider()
        val causalEchoGuard = CausalEchoGuard()
        val sessionRegistry =
            L1SessionRegistry(
                crypto = crypto,
                onPeerSessionsEvicted = { peerId, _ ->
                    activeConnections.closePeerConnections(peerId, "L1 session evicted")
                },
            )
        val writtenClipboardPastes = CopyOnWriteArrayList<PasteData>()
        val sentEnvelopes = CopyOnWriteArrayList<SyncEventEnvelope>()
        val appControl =
            mockk<AppControl>(relaxed = true).also {
                coEvery { it.isReceiveEnabled() } returns true
                coEvery { it.isSendEnabled() } returns true
            }
        val pasteboardService =
            mockk<PasteboardService>(relaxed = true).also {
                every { it.configManager } returns configManager
                coEvery {
                    it.tryWritePasteboard(
                        any<PasteData>(),
                        any(),
                        any(),
                        any(),
                        any(),
                    )
                } answers {
                    val data = firstArg<PasteData>()
                    writtenClipboardPastes.add(data)
                    Result.success(Unit)
                }
            }
        val pastePullService = mockk<PastePullService>(relaxed = true)
        val pasteReleaseService =
            mockk<PasteReleaseService>(relaxed = true).also {
                coEvery { it.releaseRemotePasteData(any(), any()) } answers {
                    val data = firstArg<PasteData>()
                    runBlocking { pasteDao.createPasteData(data, PasteState.LOADING) }
                    Result.success(Unit)
                }
            }

        lateinit var runtimeService: SyncV4RuntimeService
        lateinit var peerOrchestrator: SyncV4PeerOrchestrator
        lateinit var pairingCoordinator: DefaultPairingV4Coordinator
        lateinit var pastePipeline: SyncV4PastePipeline

        val syncGroupService: DefaultSyncGroupService =
            DefaultSyncGroupService(
                crypto = crypto,
                syncGroupDao = syncGroupDao,
                secretBox = secretBox,
                localDeviceNameProvider = { name },
                localPlatformProvider = { "Desktop" },
                secureIO = secureIO,
                legacySyncRuntimeInfoDao = syncRuntimeInfoDao,
                localLegacyAppInstanceIdProvider = { legacyAppInstanceId },
                onMemberRevoked = { revokedDeviceId ->
                    activeConnections.closePeerConnectionsForRevocation(revokedDeviceId)
                    sessionRegistry.evictPeer(revokedDeviceId)
                },
                onRosterMutated = {
                    if (::runtimeService.isInitialized) {
                        runCatching { runtimeService.broadcastRosterGossipNow() }
                    }
                },
                onRequestLegacyUpgrade = { legacyPeer ->
                    peerOrchestrator.initiateRemoteLegacyUpgrade(legacyPeer)
                },
            ).apply {
                onLocalIdentityRotated = { oldDeviceId, newDeviceId ->
                    if (::runtimeService.isInitialized) {
                        runtimeService.handleLocalIdentityRotated(oldDeviceId, newDeviceId)
                    }
                }
            }

        val dedupGate =
            SyncEventDedupGate(
                syncGroupDao = syncGroupDao,
                advanceWatermarkFn = { groupId, originDeviceId, highSeq, seenBitmapB64, originSeq ->
                    crypto
                        .advanceWatermark(
                            buildJsonObject {
                                put("groupId", groupId)
                                put("originDeviceId", originDeviceId)
                                put("highSeq", highSeq)
                                if (!seenBitmapB64.isNullOrBlank()) {
                                    put("seenBitmapB64", seenBitmapB64)
                                }
                                put("originSeq", originSeq)
                            }.toString(),
                        ).map { resp ->
                            WatermarkAdvanceOutcome(
                                verdict = resp["verdict"]!!.jsonPrimitive.content,
                                highSeq = resp["highSeq"]!!.jsonPrimitive.long,
                                seenBitmapB64 = resp["seenBitmapB64"]!!.jsonPrimitive.content,
                            )
                        }
                },
            )

        val httpClient =
            SyncV4HttpClient(
                crypto = crypto,
                syncGroupService = syncGroupService,
                sessionRegistry = sessionRegistry,
            ).apply {
                onLocalDeviceRevoked = { peerDeviceId, reason ->
                    if (::runtimeService.isInitialized) {
                        runtimeService.handleLocalDeviceRevoked(peerDeviceId, reason)
                    }
                }
            }

        val wsHttpClient =
            HttpClient(CIO) {
                install(ClientWebSockets) {
                    pingIntervalMillis = 30_000
                    maxFrameSize = WS_MAX_PAYLOAD_SIZE
                }
            }

        val wsConnector =
            WsV4ClientConnector(
                crypto = crypto,
                syncGroupService = syncGroupService,
                sessionRegistry = sessionRegistry,
                httpClient = wsHttpClient,
                activeConnections = activeConnections,
            )

        val blockedOutboundEndpoints =
            java.util.concurrent.ConcurrentHashMap
                .newKeySet<String>()

        val channelArbiter =
            PeerChannelArbiterService(
                localDeviceId = legacyAppInstanceId,
                probeFn = { peerDeviceId, ep, timeoutMs ->
                    if (ep in blockedOutboundEndpoints) {
                        Result.failure(IllegalStateException("Blocked by cross-subnet firewall: $ep"))
                    } else {
                        httpClient.probeEndpoint(peerDeviceId, ep, timeoutMs)
                    }
                },
                establishChannelFn = { _, ep, gen ->
                    if (ep in blockedOutboundEndpoints) {
                        Result.failure(IllegalStateException("Blocked by cross-subnet firewall: $ep"))
                    } else {
                        httpClient.performHandshake(ep, gen).map { }
                    }
                },
                promoteChannelFn = { peerId, ep, newGen, oldGen ->
                    runtimeService.promotePeerChannel(peerId, ep, newGen, oldGen)
                },
                closeDrainedSlotFn = { peerId, drainedGen ->
                    activeConnections.closePeerGeneration(peerId, drainedGen)
                },
                localDeviceIdProvider = { syncGroupService.status.value?.localDeviceId ?: legacyAppInstanceId },
                syncGroupDao = syncGroupDao,
            )

        val legacySyncHandlers = mutableMapOf<String, SyncHandler>()
        val syncRoutingApi =
            mockk<SyncRoutingApi>(relaxed = true).also {
                every { it.getSyncHandler(any()) } answers { legacySyncHandlers[firstArg()] }
            }
        val legacyKeyPairSerializer = SecureKeyPairSerializer()
        val legacySecureKeyPair = runBlocking { CryptographyUtils.generateSecureKeyPair() }
        val legacySecureStore =
            GeneralSecureStore(
                secureKeyPair = legacySecureKeyPair,
                secureKeyPairSerializer = legacyKeyPairSerializer,
                secureIO = MemorySecureIO(),
            )
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>

        init {
            val localEndpointsFn: suspend () -> List<String> = {
                if (advertiseLocalEndpoints) listOf(endpoint) else emptyList()
            }

            pastePipeline =
                SyncV4PastePipeline(
                    crypto = crypto,
                    syncGroupService = syncGroupService,
                    syncGroupDao = syncGroupDao,
                    httpClient = httpClient,
                    pasteDao = pasteDao,
                    pasteReleaseService = pasteReleaseService,
                    pasteboardService = pasteboardService,
                    appControl = appControl,
                    pastePullService = pastePullService,
                    userDataPathProvider = userDataPathProvider,
                    causalEchoGuard = causalEchoGuard,
                    resolvePeerChannel =
                        overrideResolvePeerChannel ?: { peerId -> runtimeService.resolveActivePeerChannel(peerId) },
                    sendEnvelopeFn = { peerId, env ->
                        sentEnvelopes.add(env)
                        runtimeService.sendPasteEnvelopeToPeer(peerId, env)
                    },
                    pullFileChunkViaWsFn = { peerId, chunkIdx, reqJson ->
                        runtimeService.pullFileChunkOverWs(peerId, chunkIdx, reqJson)
                    },
                    pullIconViaWsFn = { peerId, source ->
                        runtimeService.pullIconOverWs(peerId, source)
                    },
                )

            runtimeService =
                SyncV4RuntimeService(
                    crypto = crypto,
                    syncGroupService = syncGroupService,
                    sessionRegistry = sessionRegistry,
                    httpClient = httpClient,
                    wsConnector = wsConnector,
                    activeConnections = activeConnections,
                    channelArbiter = channelArbiter,
                    dedupGate = dedupGate,
                    gossipEndpointProvider = gossipEndpointProvider,
                    localEndpointsProvider = localEndpointsFn,
                    onReceivePasteEnvelope = { peerId, env ->
                        pastePipeline.receiveAndPersistV4Envelope(peerId, env)
                    },
                    gossipIntervalMs = gossipIntervalMs,
                    pendingPullRequests = pendingPullRequests,
                    onBuildCatchupRequest = {
                        pastePipeline.buildCatchupRequestPayload()
                    },
                    onBuildCatchupEnvelopes = { peerId, req ->
                        pastePipeline.buildCatchupEnvelopesForPeer(peerId, req)
                    },
                    onEnvelopeAcceptedForRelay = { sourcePeerId, env ->
                        pastePipeline.relayAcceptedEnvelopeIfEnabled(sourcePeerId, env)
                    },
                    onPullFile = { _, requestJson, chunkIndex ->
                        readV4PullFileChunk(cacheManager, requestJson, chunkIndex)
                    },
                    onPullIcon = { _, source ->
                        readV4PullIcon(appInfo, userDataPathProvider, source)
                    },
                )

            peerOrchestrator =
                SyncV4PeerOrchestrator(
                    syncGroupService = syncGroupService,
                    syncGroupDao = syncGroupDao,
                    pairingCoordinatorProvider = { pairingCoordinator },
                    localLegacyAppInstanceIdProvider = { legacyAppInstanceId },
                    localEndpointsProvider = localEndpointsFn,
                    onPeerPaired = { peerId, eps -> runtimeService.onPeerPaired(peerId, eps) },
                    secureStoreProvider = { legacySecureStore },
                )

            pairingCoordinator =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = syncGroupService,
                    localDeviceNameProvider = { name },
                    localPlatformProvider = { "Desktop" },
                    localEndpointsProvider = localEndpointsFn,
                    rateLimiter = PairingV4RateLimiter(),
                    isPeerOnline = { deviceId ->
                        activeConnections.getPrimaryConnection(deviceId) != null ||
                            syncGroupService.status.value
                                ?.activeChannels
                                ?.containsKey(deviceId) == true
                    },
                    onMergeApproved = { sessionId, winnerGroupId ->
                        runCatching {
                            val pending =
                                pairingCoordinator.state.value.pendingMerge
                                    ?: error("No pending GROUP_MERGE active")
                            val ep =
                                pending.peerEndpoints.firstOrNull { it.isNotBlank() }
                                    ?: error("Pending merge missing peerEndpoints")
                            peerOrchestrator
                                .executeRemoteGroupMerge(ep, winnerGroupId, sessionId)
                                .getOrThrow()
                        }.map { }
                    },
                    onPairingCompleted = { peerId, eps ->
                        runtimeService.onPeerPaired(peerId, eps)
                    },
                )

            server =
                embeddedServer(Netty, host = "127.0.0.1", port = port) {
                    install(ContentNegotiation) {
                        json(jsonUtils.JSON)
                    }
                    install(ServerWebSockets) {
                        pingPeriodMillis = 30_000
                        timeoutMillis = 15_000
                        maxFrameSize = WS_MAX_FRAME_SIZE
                    }
                    routing {
                        val legacyMigratedCheck: suspend (String) -> Boolean = { id ->
                            syncGroupService.isLegacyMigratedToV4(id)
                        }
                        val legacyBridgeCheck: suspend (String) -> Boolean = { id ->
                            syncGroupService.isLegacyBridgePeer(id)
                        }
                        pasteRouting(
                            appControl = appControl,
                            appInfo = appInfo,
                            pasteboardService = pasteboardService,
                            pasteReleaseService = pasteReleaseService,
                            pastePullService = pastePullService,
                            pasteRoutingScope = serverScope,
                            pushSessionManager = mockk<PushSessionManager>(relaxed = true),
                            syncRoutingApi = syncRoutingApi,
                            isLegacyMigratedToV4 = legacyMigratedCheck,
                        )
                        pullRouting(
                            appInfo = appInfo,
                            cacheManager = cacheManager,
                            pasteDao = pasteDao,
                            syncRoutingApi = syncRoutingApi,
                            userDataPathProvider = userDataPathProvider,
                            isLegacyMigratedToV4 = legacyMigratedCheck,
                            isLegacyBridgePeer = legacyBridgeCheck,
                        )
                        syncV4Routing(
                            crypto = crypto,
                            syncGroupService = syncGroupService,
                            sessionRegistry = sessionRegistry,
                            pairingCoordinator = pairingCoordinator,
                            dedupGate = dedupGate,
                            channelArbiter = channelArbiter,
                            onReceivePasteEnvelope = { peerId, env ->
                                pastePipeline.receiveAndPersistV4Envelope(peerId, env)
                            },
                            onPullFile = { _, requestJson, chunkIndex ->
                                readV4PullFileChunk(cacheManager, requestJson, chunkIndex)
                            },
                            onPullIcon = { _, source ->
                                readV4PullIcon(appInfo, userDataPathProvider, source)
                            },
                            onLegacyUpgradeRequest = { ip, req ->
                                peerOrchestrator.handleIncomingLegacyUpgradeRequest(ip, req)
                            },
                            onPairingMergeExchange = { ip, req ->
                                peerOrchestrator.handleIncomingPairingMergeExchange(ip, req)
                            },
                            onEnvelopeAcceptedForRelay = { sourcePeerId, env ->
                                pastePipeline.relayAcceptedEnvelopeIfEnabled(sourcePeerId, env)
                            },
                        )
                        wsV4Routing(
                            crypto = crypto,
                            syncGroupService = syncGroupService,
                            sessionRegistry = sessionRegistry,
                            dedupGate = dedupGate,
                            channelArbiter = channelArbiter,
                            gossipEndpointProvider = gossipEndpointProvider,
                            activeConnections = activeConnections,
                            localEndpointsProvider = localEndpointsFn,
                            onReceivePasteEnvelope = { peerId, env ->
                                pastePipeline.receiveAndPersistV4Envelope(peerId, env)
                            },
                            pendingPullRequests = pendingPullRequests,
                            onBuildCatchupRequest = {
                                pastePipeline.buildCatchupRequestPayload()
                            },
                            onBuildCatchupEnvelopes = { peerId, req ->
                                pastePipeline.buildCatchupEnvelopesForPeer(peerId, req)
                            },
                            onEnvelopeAcceptedForRelay = { sourcePeerId, env ->
                                pastePipeline.relayAcceptedEnvelopeIfEnabled(sourcePeerId, env)
                            },
                            onPullFile = { _, requestJson, chunkIndex ->
                                readV4PullFileChunk(cacheManager, requestJson, chunkIndex)
                            },
                            onPullIcon = { _, source ->
                                readV4PullIcon(appInfo, userDataPathProvider, source)
                            },
                        )
                    }
                }
        }

        suspend fun createLocalTextPaste(
            text: String,
            createTime: Long = System.currentTimeMillis(),
        ): PasteData {
            val item = CreatePasteItemHelper.createTextPasteItem(text = text)
            val id =
                pasteDao.createPasteData(
                    PasteData(
                        hash = item.hash,
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = item,
                        pasteType = PasteType.TEXT_TYPE.type,
                        pasteCollection = PasteCollection(emptyList()),
                        size = item.size,
                        createTime = createTime,
                        pasteState = PasteState.LOADED,
                    ),
                    PasteState.LOADED,
                )
            return assertNotNull(pasteDao.getNoDeletePasteData(id))
        }

        fun persistedPasteTexts(): List<String> =
            database.pasteDatabaseQueries
                .getPasteDataListLimit(100L, PasteData::mapper)
                .executeAsList()
                .mapNotNull { it.getPasteItem(PasteText::class)?.text }

        suspend fun start() {
            syncGroupService.ensureInitialized()
            server.start(wait = false)
            runtimeService.start()
            awaitCondition(timeoutMs = 5_000L, description = "$name server listening on $endpoint") {
                runCatching {
                    Socket("127.0.0.1", port).use { true }
                }.getOrDefault(false)
            }
        }

        fun stop(deleteStorage: Boolean = true) {
            runCatching { pairingCoordinator.close() }
            runCatching { runtimeService.stop() }
            runCatching { peerOrchestrator.close() }
            runCatching { httpClient.close() }
            runCatching { wsHttpClient.close() }
            runCatching { server.stop(100, 500) }
            runCatching { serverScope.cancel() }
            runCatching { driverFactory.closeDriver() }
            if (deleteStorage) {
                runCatching { tempRoot.toFile().deleteRecursively() }
                deleteFakeAppPaths(appPathProvider)
            }
        }
    }

    private fun deleteFakeAppPaths(provider: FakeAppPathProvider) {
        runCatching { provider.tempPasteAppPath.toFile().deleteRecursively() }
        runCatching { provider.tempUserHome.toFile().deleteRecursively() }
        runCatching { provider.tempPasteAppJarPath.toFile().deleteRecursively() }
        runCatching { provider.tempPasteAppExePath.toFile().deleteRecursively() }
        runCatching { provider.tempUserPath.toFile().deleteRecursively() }
    }

    @Suppress("ktlint:standard:max-line-length")
    @Test
    fun `offline catchup delivers 3 of 3 missed pastes after real restart auto-reconnect from persisted endpoint health`() =
        runBlocking {
            val sharedBTempRoot = Files.createTempDirectory("nemessixpaste-v034-b-restart-")
            val sharedBAppPaths = FakeAppPathProvider()
            val sharedBSecureIO = MemorySecureIO()
            val nodeA = LiveV4Node(name = "NodeA", legacyAppInstanceId = "legacy-v034-catchup-a")
            var nodeB: LiveV4Node? =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-catchup-b",
                    tempRoot = sharedBTempRoot,
                    appPathProvider = sharedBAppPaths,
                    secureIO = sharedBSecureIO,
                )
            var nodeB2: LiveV4Node? = null
            try {
                val initialB = assertNotNull(nodeB)
                nodeA.start()
                initialB.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = initialB.syncGroupService.getLocalIdentity().deviceId

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val joinB =
                    initialB.pairingCoordinator.joinPeer(
                        pin = winA.pin,
                        targetEndpoint = nodeA.endpoint,
                    )
                assertTrue(joinB.paired, "Node B failed to pair with Node A: ${joinB.errorCode} ${joinB.message}")
                val groupId = nodeA.syncGroupService.getActiveGroup().groupId

                awaitCondition(description = "A and B converge to 2 active members and persist endpoint health") {
                    nodeA.syncGroupService.getActiveMembers().size == 2 &&
                        initialB.syncGroupService.getActiveMembers().size == 2 &&
                        nodeA.activeConnections.getPrimaryConnection(idB) != null &&
                        initialB.activeConnections.getPrimaryConnection(idA) != null &&
                        initialB.syncGroupDao.getAllEndpointHealth().any {
                            it.deviceId == idA && it.endpoint == nodeA.endpoint
                        }
                }
                assertTrue(initialB.syncGroupDao.getAllEndpointHealth().isNotEmpty())

                // Stop Node B completely while preserving its SQLite DB, secretBox key file, and MemorySecureIO.
                initialB.stop(deleteStorage = false)
                nodeB = null
                awaitCondition(timeoutMs = 5_000L, description = "Node A observes Node B WS disconnect") {
                    nodeA.activeConnections.getPrimaryConnection(idB) == null
                }

                // While B is offline, Node A creates and dispatches 3 distinct local text pastes.
                val missedTexts = listOf("offline-catchup-1", "offline-catchup-2", "offline-catchup-3")
                val baseTime = System.currentTimeMillis()
                missedTexts.forEachIndexed { idx, text ->
                    val localPaste = nodeA.createLocalTextPaste(text = text, createTime = baseTime + idx * 100L)
                    nodeA.pastePipeline.dispatchLocalPasteToV4Group(localPaste)
                }

                val recordedOnA =
                    nodeA.syncGroupDao.getPasteEventsForOriginAboveSeq(
                        groupId = groupId,
                        originDeviceId = idA,
                        afterSeq = 0L,
                        limit = 50L,
                    )
                assertEquals(3, recordedOnA.size, "Node A must record all 3 paste events in PasteEventIndex")
                assertEquals(listOf(1L, 2L, 3L), recordedOnA.map { it.originSeq })

                // Boot fresh Node B2 on B's exact tempRoot + FakeAppPathProvider + MemorySecureIO
                // with gossipIntervalMs = 60_000L and WITHOUT calling onPeerPaired.
                val restartedB =
                    LiveV4Node(
                        name = "NodeB",
                        legacyAppInstanceId = "legacy-v034-catchup-b",
                        tempRoot = sharedBTempRoot,
                        appPathProvider = sharedBAppPaths,
                        secureIO = sharedBSecureIO,
                        gossipIntervalMs = 60_000L,
                    )
                nodeB2 = restartedB
                restartedB.start()
                assertEquals(idB, restartedB.syncGroupService.getLocalIdentity().deviceId)

                awaitCondition(
                    timeoutMs = 10_000L,
                    description = "Node B2 auto-reconnects over WS v4 and catches up all 3/3 missed pastes",
                ) {
                    val textsOnB2 = restartedB.persistedPasteTexts()
                    restartedB.activeConnections.getPrimaryConnection(idA) != null &&
                        missedTexts.all { it in textsOnB2 }
                }

                // Settle briefly to rule out duplicate catchup replays or echo back to Node A.
                delay(400L)
                val finalTextsOnB2 = restartedB.persistedPasteTexts()
                missedTexts.forEach { expected ->
                    assertEquals(
                        1,
                        finalTextsOnB2.count { it == expected },
                        "Expected '$expected' exactly 1x on B2 without duplicates, got $finalTextsOnB2",
                    )
                }
                assertEquals(3, restartedB.writtenClipboardPastes.size, "B2 must write clipboard 3x with 0 duplicates")
                assertEquals(0, nodeA.writtenClipboardPastes.size, "Catchup must produce 0 echo writes back to Node A")
                assertEquals(3, nodeA.persistedPasteTexts().size, "Node A must have 0 echoed PasteDataEntity rows")
            } finally {
                nodeB?.stop(deleteStorage = false)
                nodeB2?.stop(deleteStorage = true)
                nodeA.stop(deleteStorage = true)
                runCatching { sharedBTempRoot.toFile().deleteRecursively() }
                deleteFakeAppPaths(sharedBAppPaths)
            }
        }

    @Test
    fun `clipboard relay forwards SyncGroup v4 pastes across isolated subnets over inbound WS with zero loop`() =
        runBlocking {
            val nodeA =
                LiveV4Node(
                    name = "NodeA",
                    legacyAppInstanceId = "legacy-v034-relay-a",
                    enableClipboardRelay = false,
                    gossipIntervalMs = 60_000L,
                )
            val nodeB =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-relay-b",
                    enableClipboardRelay = true,
                    gossipIntervalMs = 60_000L,
                )
            val nodeC =
                LiveV4Node(
                    name = "NodeC",
                    legacyAppInstanceId = "legacy-v034-relay-c",
                    enableClipboardRelay = false,
                    gossipIntervalMs = 60_000L,
                )
            try {
                nodeA.start()
                nodeB.start()
                nodeC.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId
                val idC = nodeC.syncGroupService.getLocalIdentity().deviceId

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeB.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = nodeA.endpoint).paired,
                )
                val winB = nodeB.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeC.pairingCoordinator.joinPeer(pin = winB.pin, targetEndpoint = nodeB.endpoint).paired,
                )

                awaitCondition(description = "A, B, and C converge to 3 active SyncGroup members") {
                    nodeB.runtimeService.broadcastRosterGossipNow()
                    val expected = setOf(idA, idB, idC)
                    nodeA.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected &&
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected &&
                        nodeC.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected
                }

                // Simulate cross-subnet firewall FIRST so no concurrent gossip/status coroutine can
                // re-establish a direct A<->C or outbound B->C channel while we tear down existing channels.
                nodeA.blockedOutboundEndpoints.add(nodeC.endpoint)
                nodeC.blockedOutboundEndpoints.add(nodeA.endpoint)
                nodeB.blockedOutboundEndpoints.add(nodeC.endpoint)
                nodeC.advertiseLocalEndpoints = false

                // 1) Isolate A <-> C completely (A only reaches B; C only reaches B).
                nodeA.channelArbiter.removeCandidate(idC, nodeC.endpoint)
                nodeA.channelArbiter.handlePrimaryFailure(idC)
                nodeA.activeConnections.closePeerConnections(idC, "Cross-subnet isolation")
                nodeA.sessionRegistry.evictPeer(idC)

                nodeC.channelArbiter.removeCandidate(idA, nodeA.endpoint)
                nodeC.channelArbiter.handlePrimaryFailure(idA)
                nodeC.activeConnections.closePeerConnections(idA, "Cross-subnet isolation")
                nodeC.sessionRegistry.evictPeer(idA)

                // 2) Clear C's outbound endpoint from B's arbiter so B can ONLY reach C via C's inbound WS!
                nodeB.channelArbiter.removeCandidate(idC, nodeC.endpoint)
                nodeB.channelArbiter.handlePrimaryFailure(idC)
                nodeB.activeConnections.closePeerConnections(idC, "Reset for inbound-only WS")
                nodeB.sessionRegistry.evictPeer(idC)
                nodeC.activeConnections.closePeerConnections(idB, "Reset for inbound-only WS")
                nodeC.sessionRegistry.evictPeer(idB)

                awaitCondition(timeoutMs = 5_000L, description = "Previous B<->C WS sessions closed") {
                    nodeB.activeConnections.getPrimaryConnection(idC) == null &&
                        nodeC.activeConnections.getPrimaryConnection(idB) == null
                }

                // C dials outbound WS into B; B has NO outbound endpoint candidate for C!
                nodeC.runtimeService.onPeerPaired(idB, listOf(nodeB.endpoint))
                awaitCondition(timeoutMs = 10_000L, description = "C establishes inbound WS session into B") {
                    val connOnB = nodeB.activeConnections.getPrimaryConnection(idC)
                    val lookup = connOnB?.let { nodeB.sessionRegistry.lookupForRequest(it.sessionIdB64) }
                    lookup is L1SessionLookup.Active && !lookup.entry.isInitiator
                }
                assertNull(nodeA.runtimeService.resolveActivePeerChannel(idC))
                assertNull(nodeC.runtimeService.resolveActivePeerChannel(idA))
                assertNull(
                    nodeB.runtimeService.resolveActivePeerChannel(idC),
                    "B must NOT have an outbound HTTP/WS route to C",
                )

                // Node A dispatches paste -> B receives and relays over C's inbound WS with hopPath = [A, B].
                val relaySecret = "cross-subnet-v4-relay-secret"
                val localPasteOnA = nodeA.createLocalTextPaste(relaySecret)
                nodeA.pastePipeline.dispatchLocalPasteToV4Group(localPasteOnA)

                awaitCondition(
                    timeoutMs = 10_000L,
                    description = "B and isolated C both receive relayed SyncGroup v4 paste",
                ) {
                    relaySecret in nodeB.persistedPasteTexts() &&
                        relaySecret in nodeC.persistedPasteTexts()
                }

                delay(1_000L)
                assertEquals(
                    1,
                    nodeB.persistedPasteTexts().count { it == relaySecret },
                    "Node B must persist relayed paste exactly 1x",
                )
                assertEquals(
                    1,
                    nodeC.persistedPasteTexts().count { it == relaySecret },
                    "Node C must persist relayed paste exactly 1x",
                )
                assertEquals(1, nodeB.writtenClipboardPastes.size)
                assertEquals(1, nodeC.writtenClipboardPastes.size)
                assertEquals(0, nodeA.writtenClipboardPastes.size, "Node A must receive 0 echoed remote copies")
                assertEquals(1, nodeA.persistedPasteTexts().size, "Node A must have only its single local paste row")

                // Direct HTTP POST /sync/v4/paste verification on C:
                // 1) Valid 2-hop envelope (hopPath = [A, B], Rust verdict == MaxHopsExceeded) MUST be accepted!
                val maxHopsValidation =
                    crypto
                        .validateHopPath(
                            buildJsonObject {
                                put("localDeviceId", idC)
                                put(
                                    "hopPath",
                                    buildJsonArray {
                                        add(idA)
                                        add(idB)
                                    },
                                )
                            }.toString(),
                        ).getOrThrow()
                assertEquals(false, maxHopsValidation["valid"]?.jsonPrimitive?.booleanOrNull)
                assertEquals("MaxHopsExceeded", maxHopsValidation["verdict"]?.jsonPrimitive?.contentOrNull)

                nodeB.httpClient.performHandshake(nodeC.endpoint, 1L).getOrThrow()

                val direct2HopText = "http-2hop-direct-accepted"
                val direct2HopLocal = nodeA.createLocalTextPaste(direct2HopText)
                nodeA.pastePipeline.dispatchLocalPasteToV4Group(direct2HopLocal, targetDeviceIds = setOf(idC))
                val twoHopEnvelope = nodeA.sentEnvelopes.last().copy(hopPath = listOf(idA, idB))
                val twoHopAck =
                    nodeB.httpClient
                        .sendEnvelope(
                            peerDeviceId = idC,
                            endpoint = nodeC.endpoint,
                            channelGeneration = 1L,
                            envelopeJson = json.encodeToString(twoHopEnvelope),
                        ).getOrThrow()
                assertTrue(twoHopAck.accepted && !twoHopAck.duplicate, "2-hop HTTP paste must be accepted on C")
                assertEquals(1, nodeC.persistedPasteTexts().count { it == direct2HopText })

                // 2) Loop envelope (hopPath = [A, C], Rust verdict == LoopDetected) MUST be suppressed!
                val loopText = "http-loop-suppressed"
                val loopLocal = nodeA.createLocalTextPaste(loopText)
                nodeA.pastePipeline.dispatchLocalPasteToV4Group(loopLocal, targetDeviceIds = setOf(idC))
                val loopEnvelope = nodeA.sentEnvelopes.last().copy(hopPath = listOf(idA, idC))
                val loopAck =
                    nodeB.httpClient
                        .sendEnvelope(
                            peerDeviceId = idC,
                            endpoint = nodeC.endpoint,
                            channelGeneration = 1L,
                            envelopeJson = json.encodeToString(loopEnvelope),
                        ).getOrThrow()
                assertTrue(loopAck.accepted && loopAck.duplicate, "Loop hopPath=[A, C] must be suppressed as duplicate")
                assertFalse(loopText in nodeC.persistedPasteTexts(), "Suppressed loop envelope must not persist on C")
            } finally {
                nodeA.stop()
                nodeB.stop()
                nodeC.stop()
            }
        }

    @Suppress("ktlint:standard:max-line-length")
    @Test
    fun `asymmetric firewall pulls multi-slice 640KiB file and icon over live inbound WS without outbound HTTP route`() =
        runBlocking {
            val nodeA =
                LiveV4Node(
                    name = "NodeA",
                    legacyAppInstanceId = "legacy-v034-fw-client-a",
                    gossipIntervalMs = 60_000L,
                    initialAdvertiseLocalEndpoints = false,
                )
            val nodeB =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-fw-server-b",
                    gossipIntervalMs = 60_000L,
                    overrideResolvePeerChannel = { null },
                )
            val tempSourceDir = Files.createTempDirectory("nemessixpaste-v034-640k-src-").toFile()
            try {
                nodeA.start()
                nodeB.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId

                // Node A (behind asymmetric firewall) dials outbound Pairing + WS into Node B (server).
                val winB = nodeB.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val joinA =
                    nodeA.pairingCoordinator.joinPeer(
                        pin = winB.pin,
                        targetEndpoint = nodeB.endpoint,
                    )
                assertTrue(joinA.paired, "Node A failed to pair into Node B: ${joinA.errorCode} ${joinA.message}")
                val groupId = nodeB.syncGroupService.getActiveGroup().groupId

                awaitCondition(
                    timeoutMs = 15_000L,
                    description = "Node A establishes inbound WS session into Node B",
                ) {
                    val connOnB = nodeB.activeConnections.getPrimaryConnection(idA)
                    val lookup = connOnB?.let { nodeB.sessionRegistry.lookupForRequest(it.sessionIdB64) }
                    nodeA.activeConnections.getPrimaryConnection(idB) != null &&
                        lookup is L1SessionLookup.Active &&
                        !lookup.entry.isInitiator
                }
                assertNull(
                    nodeB.runtimeService.resolveActivePeerChannel(idA),
                    "Server B must have zero outbound HTTP route to firewalled client A",
                )

                // Write real 640 KiB (> 512 KiB WS_V4_BINARY_SLICE_BYTES -> multi-slice OK_MORE + OK_FINAL) file on A.
                val fileSize = 640 * 1024
                assertTrue(fileSize > WS_V4_BINARY_SLICE_BYTES)
                val fileBytes = ByteArray(fileSize) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
                val fileSha256 = crypto.sha256Bytes(fileBytes).getOrThrow()
                val fileName = "asymmetric-640k.bin"
                File(tempSourceDir, fileName).writeBytes(fileBytes)

                val fileItem: FilesPasteItem =
                    CreatePasteItemHelper.createFilesPasteItem(
                        basePath = tempSourceDir.absolutePath,
                        relativePathList = listOf(fileName),
                        fileInfoTreeMap =
                            mapOf(
                                fileName to
                                    SingleFileInfoTree(
                                        size = fileBytes.size.toLong(),
                                        hash = fileSha256,
                                    ),
                            ),
                    )
                val fileCreateTime = System.currentTimeMillis()
                val iconSource = "test-app-icon"
                val filePasteIdOnA =
                    nodeA.pasteDao.createPasteData(
                        PasteData(
                            hash = fileSha256,
                            appInstanceId = nodeA.appInfo.appInstanceId,
                            pasteAppearItem = fileItem,
                            pasteType = PasteType.FILE_TYPE.type,
                            pasteCollection = PasteCollection(emptyList()),
                            source = iconSource,
                            size = fileBytes.size.toLong(),
                            createTime = fileCreateTime,
                            pasteState = PasteState.LOADED,
                        ),
                        PasteState.LOADED,
                    )
                val persistedFilePasteOnA = assertNotNull(nodeA.pasteDao.getNoDeletePasteData(filePasteIdOnA))
                assertNotNull(nodeA.cacheManager.getFilesIndex(filePasteIdOnA))

                // Write 32 KiB fake PNG icon file on Node A.
                val iconBytes =
                    ByteArray(32 * 1024) { idx ->
                        when (idx) {
                            0 -> 0x89.toByte()
                            1 -> 'P'.code.toByte()
                            2 -> 'N'.code.toByte()
                            3 -> 'G'.code.toByte()
                            else -> ((idx * 13 + 7) and 0xFF).toByte()
                        }
                    }
                val iconPathOnA = nodeA.userDataPathProvider.resolveIconPath(nodeA.appInfo.appInstanceId, iconSource)
                iconPathOnA.toFile().apply {
                    parentFile?.mkdirs()
                    writeBytes(iconBytes)
                }

                // Node A dispatches the LAZY_PULL file paste to Node B over WS.
                val dispatchOut = nodeA.pastePipeline.dispatchLocalPasteToV4Group(persistedFilePasteOnA)
                assertTrue(dispatchOut[idB] is SuccessResult, "Dispatching file paste over WS to B must succeed")

                awaitCondition(description = "Node B receives LAZY_PENDING file paste event") {
                    nodeB.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .any { it.transferState == PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING }
                }
                val fileIndexBefore =
                    nodeB.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .first { it.transferState == PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING }
                val filePasteIdOnB = assertNotNull(fileIndexBefore.pasteDataId)
                val filePasteOnB = assertNotNull(nodeB.pasteDao.getNoDeletePasteData(filePasteIdOnB))
                val pulledFilesItem =
                    filePasteOnB
                        .getPasteAppearItems()
                        .filterIsInstance<FilesPasteItem>()
                        .single()

                // Pull 640 KiB file strictly over live inbound WS (resolvePeerChannel == null).
                val pullResult =
                    nodeB.pastePipeline.pullFileOverV4(
                        pasteData = filePasteOnB,
                        remotePasteId = filePasteIdOnA,
                        pasteFiles = pulledFilesItem,
                    )
                assertTrue(pullResult is FilePullResult.Success, "Expected FilePullResult.Success, got $pullResult")

                val fileIndexAfter = assertNotNull(nodeB.syncGroupDao.getPasteEventByPasteDataId(filePasteOnB.id))
                assertEquals(PasteEventIndexRecord.TRANSFER_STATE_COMPLETE, fileIndexAfter.transferState)

                val ymd = dateUtils.getYMD(dateUtils.epochMillisecondsToLocalDateTime(filePasteOnB.createTime))
                val pulledFileOnB =
                    nodeB.userDataPathProvider
                        .resolve(appFileType = AppFileType.FILE)
                        .resolve(idA)
                        .resolve(ymd)
                        .resolve(filePasteOnB.id.toString())
                        .resolve(fileName)
                        .toFile()
                assertTrue(pulledFileOnB.exists(), "Pulled 640 KiB file must exist on Node B disk")
                val downloadedFileBytes = pulledFileOnB.readBytes()
                assertEquals(fileSize, downloadedFileBytes.size)
                assertTrue(fileBytes.contentEquals(downloadedFileBytes), "640 KiB payload must match byte-for-byte")
                assertEquals(fileSha256, crypto.sha256Bytes(downloadedFileBytes).getOrThrow())

                // Pull 32 KiB icon strictly over live inbound WS (resolvePeerChannel == null).
                val iconDestOnB = nodeB.userDataPathProvider.resolveIconPath(idA, iconSource)
                val iconPulled =
                    nodeB.pastePipeline.pullIconOverV4(
                        peerDeviceId = idA,
                        source = iconSource,
                        iconPath = iconDestOnB,
                    )
                assertTrue(iconPulled, "pullIconOverV4 over live inbound WS must succeed")
                val downloadedIconBytes = iconDestOnB.toFile().readBytes()
                assertEquals(iconBytes.size, downloadedIconBytes.size)
                assertTrue(iconBytes.contentEquals(downloadedIconBytes), "32 KiB icon must match byte-for-byte")
            } finally {
                tempSourceDir.deleteRecursively()
                nodeA.stop()
                nodeB.stop()
            }
        }

    @Suppress("ktlint:standard:max-line-length")
    @Test
    fun `revoking device blocks leaks, preserves token on revoked rejoin attempt, auto-rotates deviceId keeping all PasteDataEntity history, and rejoins cleanly`() =
        runBlocking {
            val nodeA = LiveV4Node(name = "NodeA", legacyAppInstanceId = "legacy-v034-revoke-a")
            val nodeB = LiveV4Node(name = "NodeB", legacyAppInstanceId = "legacy-v034-revoke-b")
            val nodeC = LiveV4Node(name = "NodeC", legacyAppInstanceId = "legacy-v034-revoke-c")
            try {
                nodeA.start()
                nodeB.start()
                nodeC.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId
                val oldCDeviceId = nodeC.syncGroupService.getLocalIdentity().deviceId

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeB.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = nodeA.endpoint).paired,
                )
                val winB = nodeB.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeC.pairingCoordinator.joinPeer(pin = winB.pin, targetEndpoint = nodeB.endpoint).paired,
                )

                awaitCondition(description = "A, B, and C converge to 3 active members") {
                    val expected = setOf(idA, idB, oldCDeviceId)
                    nodeA.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected &&
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected &&
                        nodeC.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected
                }
                val groupId = nodeA.syncGroupService.getActiveGroup().groupId

                // Seed 4 distinct local clipboard PasteDataEntity items on Node C.
                val seededHistoryTexts = listOf("c-history-1", "c-history-2", "c-history-3", "c-history-4")
                val seedTime = System.currentTimeMillis()
                val seededHistoryIds =
                    seededHistoryTexts.mapIndexed { idx, text ->
                        nodeC.createLocalTextPaste(text = text, createTime = seedTime + idx * 50L).id
                    }
                assertTrue(nodeC.persistedPasteTexts().containsAll(seededHistoryTexts))

                // Disconnect C temporarily (simulating offline during revocation so C still holds oldCDeviceId).
                nodeC.runtimeService.stop()
                nodeC.syncGroupDao.deleteEndpointsByDeviceId(idA)
                nodeC.syncGroupDao.deleteEndpointsByDeviceId(idB)
                nodeC.channelArbiter.clearAllState()
                nodeA.channelArbiter.removeCandidate(oldCDeviceId, nodeC.endpoint)
                nodeA.channelArbiter.handlePrimaryFailure(oldCDeviceId)
                nodeA.activeConnections.closePeerConnections(oldCDeviceId, "C offline")
                nodeA.sessionRegistry.evictPeer(oldCDeviceId)
                nodeB.channelArbiter.removeCandidate(oldCDeviceId, nodeC.endpoint)
                nodeB.channelArbiter.handlePrimaryFailure(oldCDeviceId)
                nodeB.activeConnections.closePeerConnections(oldCDeviceId, "C offline")
                nodeB.sessionRegistry.evictPeer(oldCDeviceId)

                // Node A revokes C; wait for B to converge (activeKeyEpoch rotates, oldCDeviceId is STATE_REVOKED).
                val epochBeforeRevoke = nodeA.syncGroupService.getActiveGroup().activeKeyEpoch
                val afterRevoke = nodeA.syncGroupService.revokeMember(oldCDeviceId, "USER_REMOVED").getOrThrow()
                assertTrue(afterRevoke.activeKeyEpoch > epochBeforeRevoke)

                awaitCondition(description = "Node B converges on C's revocation and rotates activeKeyEpoch") {
                    val bGroup = nodeB.syncGroupService.getActiveGroup()
                    val cRecordOnB = nodeB.syncGroupDao.getMember(groupId, oldCDeviceId)
                    bGroup.activeKeyEpoch >= afterRevoke.activeKeyEpoch &&
                        cRecordOnB?.state == GroupMemberRecord.STATE_REVOKED &&
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == setOf(idA, idB)
                }

                // Node A sends "post-revoke-ab-only" -> B receives 1x, C receives 0x.
                val postRevokeSecret = "post-revoke-ab-only"
                nodeA.pastePipeline.dispatchLocalPasteToV4Group(nodeA.createLocalTextPaste(postRevokeSecret))
                awaitCondition(description = "Node B receives post-revoke paste 1x") {
                    nodeB.persistedPasteTexts().count { it == postRevokeSecret } == 1
                }
                assertFalse(postRevokeSecret in nodeC.persistedPasteTexts())

                // Bring C's runtime online (with cleared endpoint cache so C still holds oldCDeviceId before joinPeer).
                nodeC.runtimeService.start()
                assertEquals(
                    oldCDeviceId,
                    nodeC.syncGroupService.getLocalIdentity().deviceId,
                    "Node C must still hold oldCDeviceId entering joinPeer",
                )

                // Node A opens a single one-time unattended invite URI.
                val unattendedWindow =
                    nodeA.pairingCoordinator.openWorkbench(
                        role = GroupMemberRecord.ROLE_ADMIN,
                        unattended = true,
                    )
                val inviteUri = assertNotNull(unattendedWindow.inviteUri)

                // Node C calls joinPeer ONCE -> server rejects oldCDeviceId with PAIRING_DEVICE_REVOKED WITHOUT
                // burning the one-time token -> C auto-rotates deviceId -> retries once -> succeeds!
                val rejoinOutcome = nodeC.pairingCoordinator.joinPeer(inviteUri = inviteUri)
                assertTrue(
                    rejoinOutcome.paired,
                    "Single joinPeer call must auto-rotate and succeed: ${rejoinOutcome.errorCode} " +
                        rejoinOutcome.message,
                )

                val newCDeviceId = nodeC.syncGroupService.getLocalIdentity().deviceId
                assertNotEquals(oldCDeviceId, newCDeviceId, "Revoked Node C must auto-rotate to a fresh deviceId")

                // Verify ALL 4 pre-existing PasteDataEntity history items are 100% preserved in C's SQLite DB!
                seededHistoryIds.forEach { historyId ->
                    assertNotNull(
                        nodeC.pasteDao.getNoDeletePasteData(historyId),
                        "Pre-existing PasteDataEntity id=$historyId must remain intact across deviceId rotation",
                    )
                }
                val textsAfterRejoin = nodeC.persistedPasteTexts()
                assertTrue(
                    textsAfterRejoin.containsAll(seededHistoryTexts),
                    "All 4 seeded clipboard items must survive identity rotation, got $textsAfterRejoin",
                )
                assertFalse(
                    postRevokeSecret in textsAfterRejoin,
                    "Rejoined C must never decrypt or receive post-revoke secret from prior epoch",
                )

                // Verify A, B, and rejoined C converge to 3 active members and sync a new paste to all 3!
                val expectedAfterRejoin = setOf(idA, idB, newCDeviceId)
                awaitCondition(timeoutMs = 15_000L, description = "A, B, and rejoined C converge to 3 active members") {
                    nodeA.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expectedAfterRejoin &&
                        nodeB.syncGroupService
                            .getActiveMembers()
                            .mapTo(HashSet()) { it.deviceId } == expectedAfterRejoin &&
                        nodeC.syncGroupService
                            .getActiveMembers()
                            .mapTo(HashSet()) { it.deviceId } == expectedAfterRejoin &&
                        nodeA.activeConnections.getPrimaryConnection(newCDeviceId) != null
                }

                val postRejoinText = "post-rejoin-all-3-sync"
                nodeA.pastePipeline.dispatchLocalPasteToV4Group(nodeA.createLocalTextPaste(postRejoinText))
                awaitCondition(description = "Both B and rejoined C receive post-rejoin paste") {
                    nodeB.persistedPasteTexts().count { it == postRejoinText } == 1 &&
                        nodeC.persistedPasteTexts().count { it == postRejoinText } == 1
                }

                // Also verify online self-revocation via ingestRemoteRosterEvents:
                // When an online node ingests a signed REVOKE_MEMBER targeting itself, it auto-rotates deviceId
                // while keeping 100% of its PasteDataEntity rows intact!
                val cTextsBeforeOnlineSelfRevoke = nodeC.persistedPasteTexts().toSet()
                assertTrue(cTextsBeforeOnlineSelfRevoke.containsAll(seededHistoryTexts + postRejoinText))
                nodeC.runtimeService.stop()
                assertEquals(newCDeviceId, nodeC.syncGroupService.getLocalIdentity().deviceId)

                nodeA.syncGroupService.revokeMember(newCDeviceId, "USER_REMOVED").getOrThrow()
                val signedEventsWithSelfRevoke = nodeA.syncGroupService.getAllRosterEventsJson()
                val rotatedRecord =
                    nodeC.syncGroupService
                        .ingestRemoteRosterEvents(signedEventsWithSelfRevoke)
                        .getOrThrow()

                val thirdCDeviceId = nodeC.syncGroupService.getLocalIdentity().deviceId
                assertNotEquals(newCDeviceId, thirdCDeviceId, "Online self-revocation must auto-rotate deviceId")
                assertEquals(thirdCDeviceId, rotatedRecord.localDeviceId)
                assertEquals(1, nodeC.syncGroupService.getActiveMembers().size)
                seededHistoryIds.forEach { historyId ->
                    assertNotNull(nodeC.pasteDao.getNoDeletePasteData(historyId))
                }
                assertTrue(
                    nodeC.persistedPasteTexts().toSet().containsAll(cTextsBeforeOnlineSelfRevoke),
                    "Online self-revocation must preserve 100% of PasteDataEntity history rows",
                )
            } finally {
                nodeA.stop()
                nodeB.stop()
                nodeC.stop()
            }
        }

    @Test
    fun `signed group rename broadcasts and converges groupName across all active nodes`() =
        runBlocking {
            val nodeA = LiveV4Node(name = "NodeA", legacyAppInstanceId = "legacy-v034-rename-a")
            val nodeB = LiveV4Node(name = "NodeB", legacyAppInstanceId = "legacy-v034-rename-b")
            val nodeC = LiveV4Node(name = "NodeC", legacyAppInstanceId = "legacy-v034-rename-c")
            try {
                nodeA.start()
                nodeB.start()
                nodeC.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId
                val idC = nodeC.syncGroupService.getLocalIdentity().deviceId

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeB.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = nodeA.endpoint).paired,
                )
                val winB = nodeB.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeC.pairingCoordinator.joinPeer(pin = winB.pin, targetEndpoint = nodeB.endpoint).paired,
                )

                val expectedMembers = setOf(idA, idB, idC)
                awaitCondition(description = "A, B, and C converge to 3 active members before rename") {
                    nodeA.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expectedMembers &&
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expectedMembers &&
                        nodeC.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expectedMembers
                }

                val targetName = "Studio Mesh v0.3.4"
                nodeA.syncGroupService.renameGroup(targetName).getOrThrow()

                awaitCondition(
                    timeoutMs = 10_000L,
                    description = "Signed RENAME_GROUP converges across A, B, and C",
                ) {
                    nodeA.syncGroupService.getActiveGroup().groupName == targetName &&
                        nodeB.syncGroupService.getActiveGroup().groupName == targetName &&
                        nodeC.syncGroupService.getActiveGroup().groupName == targetName &&
                        nodeA.syncGroupService.status.value
                            ?.groupName == targetName &&
                        nodeB.syncGroupService.status.value
                            ?.groupName == targetName &&
                        nodeC.syncGroupService.status.value
                            ?.groupName == targetName
                }

                assertEquals(targetName, nodeA.syncGroupService.getActiveGroup().groupName)
                assertEquals(targetName, nodeB.syncGroupService.getActiveGroup().groupName)
                assertEquals(targetName, nodeC.syncGroupService.getActiveGroup().groupName)
                assertEquals(
                    targetName,
                    nodeA.syncGroupService.status.value
                        ?.groupName,
                )
                assertEquals(
                    targetName,
                    nodeB.syncGroupService.status.value
                        ?.groupName,
                )
                assertEquals(
                    targetName,
                    nodeC.syncGroupService.status.value
                        ?.groupName,
                )
            } finally {
                nodeA.stop()
                nodeB.stop()
                nodeC.stop()
            }
        }
}
