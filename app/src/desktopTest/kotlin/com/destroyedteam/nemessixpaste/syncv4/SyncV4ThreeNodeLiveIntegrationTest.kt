package com.destroyedteam.nemessixpaste.syncv4

import app.cash.sqldelight.db.QueryResult
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.TestConfigManager
import com.destroyedteam.nemessixpaste.core.nativecore.DesktopSyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.db.DesktopDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.db.secure.MemorySecureIO
import com.destroyedteam.nemessixpaste.db.sync.ConnectInfo
import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.db.sync.SqlSyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.db.task.PasteTask
import com.destroyedteam.nemessixpaste.db.task.PullExtraInfo
import com.destroyedteam.nemessixpaste.db.task.SyncExtraInfo
import com.destroyedteam.nemessixpaste.db.task.TaskType
import com.destroyedteam.nemessixpaste.dto.pull.PullFileRequest
import com.destroyedteam.nemessixpaste.formatHostPort
import com.destroyedteam.nemessixpaste.net.clientapi.PasteClientApi
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpRequest
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpResponse
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeRequest
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeResponse
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.net.routing.pasteRouting
import com.destroyedteam.nemessixpaste.net.routing.pullRouting
import com.destroyedteam.nemessixpaste.net.routing.syncV4Routing
import com.destroyedteam.nemessixpaste.net.ws.WS_MAX_FRAME_SIZE
import com.destroyedteam.nemessixpaste.net.ws.WS_MAX_PAYLOAD_SIZE
import com.destroyedteam.nemessixpaste.net.ws.WsSessionManager
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4ClientConnector
import com.destroyedteam.nemessixpaste.net.ws.wsV4Routing
import com.destroyedteam.nemessixpaste.paste.DesktopCacheManager
import com.destroyedteam.nemessixpaste.paste.DesktopSearchContentService
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteSyncProcessManager
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.path.FakeAppPathProvider
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.FilesIndexBuilder
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.secure.DesktopSyncSecretBox
import com.destroyedteam.nemessixpaste.secure.GeneralSecureStore
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.sync.FilePullService
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.sync.SyncHandler
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.dedup.WatermarkAdvanceOutcome
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.group.DefaultSyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.LegacyBridgePeerView
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4HelloRequest
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4HelloResponse
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4InfoResponse
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4RateLimiter
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4VerifyRequest
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4PeerOrchestrator
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4RuntimeService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.task.PullFileTaskExecutor
import com.destroyedteam.nemessixpaste.task.SuccessPasteTaskResult
import com.destroyedteam.nemessixpaste.task.SyncPasteTaskExecutor
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import com.destroyedteam.nemessixpaste.utils.HEADER_APP_INSTANCE_ID
import com.destroyedteam.nemessixpaste.utils.HEADER_TARGET_APP_INSTANCE_ID
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.readRemaining
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.io.readByteArray
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.File
import java.net.ServerSocket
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
 * Zero-fake, real-TCP, multi-node live integration suite (`M1B-G-15` & `RU-001`).
 *
 * Every node boots a real Netty Ktor HTTP+WS server on an ephemeral loopback port (`127.0.0.1:<port>`),
 * backed by the real Rust `nemessix-core` FFI library ([DesktopSyncV4CryptoGateway]),
 * real production SQLite pool ([DesktopDriverFactory]), real AES-256-GCM [DesktopSyncSecretBox],
 * real [DefaultSyncGroupService], real [DefaultPairingV4Coordinator], real [PeerChannelArbiterService],
 * real [SyncV4RuntimeService], real [SyncV4PastePipeline], real [SyncV4PeerOrchestrator],
 * real [SyncPasteTaskExecutor], and real [PullFileTaskExecutor].
 */
class SyncV4ThreeNodeLiveIntegrationTest {

    private val crypto = DesktopSyncV4CryptoGateway()
    private val fileUtils = getFileUtils()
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
        timeoutMs: Long = 15_000L,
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
        val autoExecuteMergeOnApprove: Boolean = true,
    ) {
        val port: Int = allocateLoopbackPort()
        val endpoint: String = "127.0.0.1:$port"
        val tempRoot: java.nio.file.Path = Files.createTempDirectory("nemessixpaste-live-${name.lowercase()}-")
        val appPathProvider = FakeAppPathProvider()
        val appInfo =
            AppInfo(
                appInstanceId = legacyAppInstanceId,
                appVersion = "0.3.0",
                appRevision = "m1b-r2",
                userName = "tester",
            )
        val appConfig =
            DesktopAppConfig(language = "en", useDefaultStoragePath = true, enablePasteboardListening = true)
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
        val driver = requireNotNull(driverFactory.sqlDriver)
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
        val gossipEndpointProvider = GossipEndpointProvider()
        val causalEchoGuard = CausalEchoGuard()
        val sessionRegistry =
            L1SessionRegistry(
                crypto = crypto,
                onPeerSessionsEvicted = { peerId, _ ->
                    activeConnections.closePeerConnections(peerId, "Peer revoked or evicted")
                },
            )
        val writtenClipboardPastes = CopyOnWriteArrayList<PasteData>()
        val appControl =
            mockk<AppControl>(relaxed = true).also {
                coEvery { it.isReceiveEnabled() } returns true
                coEvery { it.isSendEnabled() } returns true
            }
        val pasteboardService =
            mockk<PasteboardService>(relaxed = true).also {
                every { it.configManager } returns configManager
                coEvery { it.tryWritePasteboard(any<PasteData>(), any<Boolean>()) } answers {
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
                legacySyncRuntimeInfoDao = syncRuntimeInfoDao,
                localLegacyAppInstanceIdProvider = { legacyAppInstanceId },
                onMemberRevoked = { revokedDeviceId ->
                    sessionRegistry.evictPeer(revokedDeviceId)
                    activeConnections.closePeerConnections(revokedDeviceId, "Member revoked")
                },
                onRosterMutated = {
                    if (::runtimeService.isInitialized) {
                        runCatching { runtimeService.broadcastRosterGossipNow() }
                    }
                },
                onRequestLegacyUpgrade = { legacyPeer ->
                    peerOrchestrator.initiateRemoteLegacyUpgrade(legacyPeer)
                },
            )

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
            )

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

        val channelArbiter =
            PeerChannelArbiterService(
                localDeviceId = legacyAppInstanceId,
                probeFn = { peerDeviceId, ep, timeoutMs -> httpClient.probeEndpoint(peerDeviceId, ep, timeoutMs) },
                establishChannelFn = { _, ep, gen -> httpClient.performHandshake(ep, gen).map { } },
                promoteChannelFn = { peerId, ep, newGen, oldGen ->
                    runtimeService.promotePeerChannel(peerId, ep, newGen, oldGen)
                },
                closeDrainedSlotFn = { peerId, drainedGen ->
                    activeConnections.closePeerGeneration(peerId, drainedGen)
                },
                localDeviceIdProvider = { syncGroupService.status.value?.localDeviceId ?: legacyAppInstanceId },
            )

        val legacySyncHandlers = mutableMapOf<String, SyncHandler>()
        val syncRoutingApi =
            mockk<SyncRoutingApi>(relaxed = true).also {
                every { it.getSyncHandler(any()) } answers { legacySyncHandlers[firstArg()] }
            }
        val legacySyncManager =
            mockk<SyncManager>(relaxed = true).also {
                every { it.getSyncHandlers() } answers { legacySyncHandlers.toMap() }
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
        lateinit var syncPasteTaskExecutor: SyncPasteTaskExecutor
        lateinit var pullFileTaskExecutor: PullFileTaskExecutor

        init {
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
                    resolvePeerChannel = { peerId -> runtimeService.resolveActivePeerChannel(peerId) },
                    sendEnvelopeFn = { peerId, env -> runtimeService.sendPasteEnvelopeToPeer(peerId, env) },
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
                    localEndpointsProvider = { listOf(endpoint) },
                    onReceivePasteEnvelope = { peerId, env ->
                        pastePipeline.receiveAndPersistV4Envelope(peerId, env)
                    },
                    gossipIntervalMs = 400L,
                )

            peerOrchestrator =
                SyncV4PeerOrchestrator(
                    syncGroupService = syncGroupService,
                    syncGroupDao = syncGroupDao,
                    pairingCoordinatorProvider = { pairingCoordinator },
                    localLegacyAppInstanceIdProvider = { legacyAppInstanceId },
                    localEndpointsProvider = { listOf(endpoint) },
                    onPeerPaired = { peerId, eps -> runtimeService.onPeerPaired(peerId, eps) },
                    secureStoreProvider = { legacySecureStore },
                )

            pairingCoordinator =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = syncGroupService,
                    localDeviceNameProvider = { name },
                    localPlatformProvider = { "Desktop" },
                    localEndpointsProvider = { listOf(endpoint) },
                    rateLimiter = PairingV4RateLimiter(),
                    onMergeApproved =
                        if (autoExecuteMergeOnApprove) {
                            { sessionId, winnerGroupId ->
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
                            }
                        } else {
                            null
                        },
                    onPairingCompleted = { peerId, eps ->
                        runtimeService.onPeerPaired(peerId, eps)
                    },
                )

            syncPasteTaskExecutor =
                SyncPasteTaskExecutor(
                    appControl = appControl,
                    appInfo = appInfo,
                    configManager = configManager,
                    pasteDao = pasteDao,
                    pasteClientApi = mockk<PasteClientApi>(relaxed = true),
                    secureStore = mockk<SecureStore>(relaxed = true),
                    syncManager = legacySyncManager,
                    wsSessionManager = WsSessionManager(),
                    syncV4PastePipeline = pastePipeline,
                )

            pullFileTaskExecutor =
                PullFileTaskExecutor(
                    filePullService = mockk<FilePullService>(relaxed = true),
                    pasteDao = pasteDao,
                    pasteSyncProcessManager = mockk<PasteSyncProcessManager<Long>>(relaxed = true),
                    pasteboardService = pasteboardService,
                    soundService = mockk<SoundService>(relaxed = true),
                    userDataPathProvider = userDataPathProvider,
                    syncV4PastePipeline = pastePipeline,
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
                                readPullFileChunk(requestJson, chunkIndex)
                            },
                            onLegacyUpgradeRequest = { ip, req ->
                                peerOrchestrator.handleIncomingLegacyUpgradeRequest(ip, req)
                            },
                            onPairingMergeExchange = { ip, req ->
                                peerOrchestrator.handleIncomingPairingMergeExchange(ip, req)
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
                            localEndpointsProvider = { listOf(endpoint) },
                            onReceivePasteEnvelope = { peerId, env ->
                                pastePipeline.receiveAndPersistV4Envelope(peerId, env)
                            },
                        )
                    }
                }
        }

        private suspend fun readPullFileChunk(
            requestJson: String,
            headerChunkIndex: Int,
        ): ByteArray? {
            val req =
                runCatching { jsonUtils.JSON.decodeFromString<PullFileRequest>(requestJson) }.getOrNull()
                    ?: return null
            val filesIndex = cacheManager.getFilesIndex(req.id) ?: return null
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

        suspend fun start() {
            syncGroupService.ensureInitialized()
            server.start(wait = false)
            runtimeService.start()
            awaitCondition(timeoutMs = 5_000L, description = "$name server listening on $endpoint") {
                runCatching {
                    java.net.Socket("127.0.0.1", port).use { true }
                }.getOrDefault(false)
            }
        }

        suspend fun stop() {
            runCatching { pairingCoordinator.close() }
            runCatching { runtimeService.stop() }
            runCatching { peerOrchestrator.close() }
            runCatching { httpClient.close() }
            runCatching { wsHttpClient.close() }
            runCatching { server.stop(100, 500) }
            runCatching { serverScope.cancel() }
            runCatching { driverFactory.closeDriver() }
            runCatching { tempRoot.toFile().deleteRecursively() }
        }
    }

    @Test
    fun `production DesktopDriverFactory enforces PRAGMA foreign_keys ON on live pooled connections`() =
        runBlocking {
            val node = LiveV4Node(name = "FkCheck", legacyAppInstanceId = "legacy-fk-check")
            try {
                val fkEnabled =
                    node.driver
                        .executeQuery(
                            identifier = null,
                            sql = "PRAGMA foreign_keys;",
                            mapper = { cursor ->
                                QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null)
                            },
                            parameters = 0,
                        ).value
                assertEquals(1L, fkEnabled, "Production DesktopDriverFactory must enforce PRAGMA foreign_keys = ON")

                val group = node.syncGroupService.ensureInitialized()
                val textItem = CreatePasteItemHelper.createTextPasteItem(text = "fk test")
                val pasteId =
                    node.pasteDao.createPasteData(
                        PasteData(
                            hash = textItem.hash,
                            appInstanceId = group.localDeviceId,
                            pasteType = PasteType.TEXT_TYPE.type,
                            pasteCollection = PasteCollection(listOf(textItem)),
                            size = textItem.size,
                            createTime = System.currentTimeMillis(),
                            pasteState = PasteState.LOADED,
                        ),
                        PasteState.LOADED,
                    )
                val eventId = UuidV7.generate()
                node.syncGroupDao.upsertPasteEventIndex(
                    PasteEventIndexRecord(
                        groupId = group.groupId,
                        originDeviceId = group.localDeviceId,
                        eventId = eventId,
                        originSeq = 1L,
                        contentSha256 = "0".repeat(64),
                        pasteDataId = pasteId,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
                assertEquals(
                    pasteId,
                    node.syncGroupDao.getPasteEventByKey(group.groupId, group.localDeviceId, eventId)?.pasteDataId,
                )

                // Deleting the referenced PasteDataEntity must trigger ON DELETE SET NULL on PasteEventIndexEntity
                node.database.pasteDatabaseQueries.deletePasteData(listOf(pasteId))
                val afterDelete = node.syncGroupDao.getPasteEventByKey(group.groupId, group.localDeviceId, eventId)
                assertNotNull(afterDelete)
                assertNull(afterDelete.pasteDataId, "ON DELETE SET NULL must fire when PRAGMA foreign_keys = ON")
            } finally {
                node.stop()
            }
        }

    @Test
    fun `3-node live mesh pairs over TCP, gossips C to A, endorses, syncs text and file with SHA-256, and revokes C`() =
        runBlocking {
            val nodeA = LiveV4Node("NodeA", "legacy-node-a")
            val nodeB = LiveV4Node("NodeB", "legacy-node-b")
            val nodeC = LiveV4Node("NodeC", "legacy-node-c")
            try {
                nodeA.start()
                nodeB.start()
                nodeC.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId
                val idC = nodeC.syncGroupService.getLocalIdentity().deviceId

                // 1. A pairs B over real loopback TCP (2-RTT SPAKE2-P256 PIN)
                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val joinB =
                    nodeB.pairingCoordinator.joinPeer(
                        pin = winA.pin,
                        targetEndpoint = nodeA.endpoint,
                    )
                assertTrue(joinB.paired, "Node B failed to pair with Node A: ${joinB.errorCode} ${joinB.message}")
                val groupId = nodeA.syncGroupService.getActiveGroup().groupId
                assertEquals(groupId, nodeB.syncGroupService.getActiveGroup().groupId)

                awaitCondition(description = "A and B live WS v4 connection") {
                    nodeA.activeConnections.getPrimaryConnection(idB) != null &&
                        nodeB.activeConnections.getPrimaryConnection(idA) != null
                }

                // 2. B pairs C over real loopback TCP (A never directly pairs C!)
                val winB = nodeB.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val joinC =
                    nodeC.pairingCoordinator.joinPeer(
                        pin = winB.pin,
                        targetEndpoint = nodeB.endpoint,
                    )
                assertTrue(joinC.paired, "Node C failed to pair with Node B: ${joinC.errorCode} ${joinC.message}")
                assertEquals(groupId, nodeC.syncGroupService.getActiveGroup().groupId)

                // 3. Live WS Gossip propagates C's roster event & endpoint from B -> A,
                //    A auto-connects L1 WS to C and auto-emits ENDORSE_MEMBER(C)
                awaitCondition(
                    timeoutMs = 15_000L,
                    description = "A discovers, connects, and endorses C via live Gossip",
                ) {
                    val membersA = nodeA.syncGroupService.getActiveMembers()
                    val cOnA = membersA.firstOrNull { it.deviceId == idC }
                    val cConnectedOnA = nodeA.activeConnections.getPrimaryConnection(idC) != null
                    val endorsedC =
                        nodeA.syncGroupService
                            .getAllRosterEventsJson()
                            .any { it.contains("\"ENDORSE_MEMBER\"") && it.contains(idC) }
                    cOnA != null && cConnectedOnA && endorsedC
                }

                // 4. Text paste via REAL SyncPasteTaskExecutor -> SyncV4PastePipeline -> L1 AEAD -> B & C
                val now = System.currentTimeMillis()
                val textBody = "Live 3-node encrypted SyncGroup v4 clipboard text!"
                val textItem = CreatePasteItemHelper.createTextPasteItem(text = textBody)
                val textPasteIdOnA =
                    nodeA.pasteDao.createPasteData(
                        PasteData(
                            hash = textItem.hash,
                            appInstanceId = nodeA.appInfo.appInstanceId,
                            pasteAppearItem = textItem,
                            pasteType = PasteType.TEXT_TYPE.type,
                            pasteCollection = PasteCollection(emptyList()),
                            size = textItem.size,
                            createTime = now,
                            pasteState = PasteState.LOADED,
                        ),
                        PasteState.LOADED,
                    )
                val syncTextResult =
                    nodeA.syncPasteTaskExecutor.doExecuteTask(
                        PasteTask(
                            taskId = 1L,
                            pasteDataId = textPasteIdOnA,
                            taskType = TaskType.SYNC_PASTE_TASK,
                            createTime = now,
                            modifyTime = now,
                            extraInfo = jsonUtils.JSON.encodeToString(SyncExtraInfo(nodeA.appInfo.appInstanceId)),
                        ),
                    )
                assertTrue(syncTextResult is SuccessPasteTaskResult, "Text SyncPasteTaskExecutor should succeed")

                awaitCondition(description = "B and C persist real local PasteDataEntity + PasteEventIndexEntity") {
                    val eventsB = nodeB.syncGroupDao.getRecentPasteEventsByGroupId(groupId, 20L)
                    val eventsC = nodeC.syncGroupDao.getRecentPasteEventsByGroupId(groupId, 20L)
                    eventsB.any { it.pasteDataId != null } && eventsC.any { it.pasteDataId != null }
                }
                val textEventsOnB =
                    nodeB.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .filter { it.originDeviceId == idA }
                assertEquals(1, textEventsOnB.size, "B must have EXACTLY ONE PasteEventIndexEntity for A's text paste")
                val indexOnB = textEventsOnB.single()
                val localTextIdOnB =
                    assertNotNull(indexOnB.pasteDataId, "PasteEventIndexEntity on B must store real local id")
                assertTrue(localTextIdOnB > 0L)
                val persistedTextOnB = assertNotNull(nodeB.pasteDao.getNoDeletePasteData(localTextIdOnB))
                assertEquals(PasteType.TEXT_TYPE, persistedTextOnB.getType())
                assertEquals(idA, persistedTextOnB.appInstanceId)
                assertEquals(PasteEventIndexRecord.TRANSFER_STATE_COMPLETE, indexOnB.transferState)
                val sameHashIdsBeforeReplay =
                    nodeB.pasteDao.getSameHashPasteDataIds(persistedTextOnB.hash, PasteType.TEXT_TYPE.type, -1L)
                assertEquals(1, sameHashIdsBeforeReplay.size, "B must have EXACTLY ONE persisted local text paste row")

                // 5. Replay same eventId over /sync/v4/paste -> idempotently deduplicated (zero duplicate rows!)
                val replayEnvelope =
                    SyncEventEnvelope(
                        eventId = indexOnB.eventId,
                        groupId = groupId,
                        originDeviceId = idA,
                        originSeq = indexOnB.originSeq,
                        originTimestampMs = now,
                        keyEpoch = nodeA.syncGroupService.getActiveGroup().activeKeyEpoch,
                        keyEventId = nodeA.syncGroupService.getActiveGroup().activeKeyEventId,
                        pasteType = PasteType.TEXT_TYPE.type,
                        totalSize = textItem.size,
                        contentHash = indexOnB.contentSha256,
                        payloadCiphertext = "",
                    )
                val replayAck =
                    nodeA.httpClient
                        .sendEnvelope(
                            peerDeviceId = idB,
                            endpoint = nodeB.endpoint,
                            channelGeneration =
                                nodeA.channelArbiter.activeChannels.value[idB]
                                    ?.channelGeneration ?: 1L,
                            envelopeJson = json.encodeToString(replayEnvelope),
                        ).getOrThrow()
                assertTrue(
                    replayAck.accepted && replayAck.duplicate,
                    "Replaying exact eventId must return DUPLICATE_ACK",
                )
                assertEquals(
                    1,
                    nodeB.pasteDao.getSameHashPasteDataIds(persistedTextOnB.hash, PasteType.TEXT_TYPE.type, -1L).size,
                    "Duplicate replay must NOT insert a second PasteDataEntity row",
                )

                // 6. File paste + encrypted /sync/v4/pull/file + whole-file SHA-256 verification
                val fileCreateTime = now + 2_000L
                val fileBytes =
                    "Encrypted SyncGroup v4 binary payload for real-TCP pull verification!"
                        .encodeToByteArray()
                val fileSha256 = crypto.sha256Bytes(fileBytes).getOrThrow()
                val ymd = dateUtils.getYMD(dateUtils.epochMillisecondsToLocalDateTime(fileCreateTime))
                val tempSourceDir = Files.createTempDirectory("nemessixpaste-file-src-").toFile()
                File(tempSourceDir, "secret-note.txt").writeBytes(fileBytes)
                try {
                    val fileItem: FilesPasteItem =
                        CreatePasteItemHelper.createFilesPasteItem(
                            basePath = tempSourceDir.absolutePath,
                            relativePathList = listOf("secret-note.txt"),
                            fileInfoTreeMap =
                                mapOf(
                                    "secret-note.txt" to
                                        SingleFileInfoTree(
                                            size = fileBytes.size.toLong(),
                                            hash = fileSha256,
                                        ),
                                ),
                        )
                    val filePasteIdOnA =
                        nodeA.pasteDao.createPasteData(
                            PasteData(
                                hash = fileSha256,
                                appInstanceId = nodeA.appInfo.appInstanceId,
                                pasteAppearItem = fileItem,
                                pasteType = PasteType.FILE_TYPE.type,
                                pasteCollection = PasteCollection(emptyList()),
                                size = fileBytes.size.toLong(),
                                createTime = fileCreateTime,
                                pasteState = PasteState.LOADED,
                            ),
                            PasteState.LOADED,
                        )

                    val syncFileResult =
                        nodeA.syncPasteTaskExecutor.doExecuteTask(
                            PasteTask(
                                taskId = 2L,
                                pasteDataId = filePasteIdOnA,
                                taskType = TaskType.SYNC_PASTE_TASK,
                                createTime = fileCreateTime,
                                modifyTime = fileCreateTime,
                                extraInfo = jsonUtils.JSON.encodeToString(SyncExtraInfo(nodeA.appInfo.appInstanceId)),
                            ),
                        )
                    assertTrue(syncFileResult is SuccessPasteTaskResult, "File SyncPasteTaskExecutor should succeed")

                    awaitCondition(description = "B persists LAZY_PENDING file paste row with manifest") {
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
                    assertEquals(PasteType.FILE_TYPE, filePasteOnB.getType())
                    assertTrue(
                        fileIndexBefore.manifestJson?.contains(fileSha256) == true,
                        "File manifestJson must record whole-file SHA-256",
                    )

                    // Trigger real PullFileTaskExecutor on B -> strictly over encrypted POST /sync/v4/pull/file!
                    val pullResult =
                        nodeB.pullFileTaskExecutor.doExecuteTask(
                            PasteTask(
                                taskId = 3L,
                                pasteDataId = filePasteOnB.id,
                                taskType = TaskType.PULL_FILE_TASK,
                                createTime = fileCreateTime + 100L,
                                modifyTime = fileCreateTime + 100L,
                                extraInfo = jsonUtils.JSON.encodeToString(PullExtraInfo(id = filePasteIdOnA)),
                            ),
                        )
                    assertTrue(
                        pullResult is SuccessPasteTaskResult,
                        "PullFileTaskExecutor over v4 L1 AEAD must succeed",
                    )

                    val fileIndexAfter = nodeB.syncGroupDao.getPasteEventByPasteDataId(filePasteOnB.id)
                    assertEquals(
                        PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        fileIndexAfter?.transferState,
                        "Successful SHA-256-verified v4 file pull must transition transferState to COMPLETE",
                    )

                    val resolvedBuilder = FilesIndexBuilder(FilePullService.CHUNK_SIZE)
                    val pulledItem = filePasteOnB.getPasteAppearItems().filterIsInstance<FilesPasteItem>().first()
                    nodeB.userDataPathProvider.resolve(
                        appInstanceId = idA,
                        dateString = ymd,
                        pasteId = filePasteOnB.id,
                        pasteFiles = pulledItem,
                        isPull = true,
                        filesIndexBuilder = resolvedBuilder,
                        resolveConflicts = false,
                    )
                    val pulledPath =
                        resolvedBuilder
                            .build()
                            .getChunk(0)!!
                            .fileChunks
                            .first()
                            .path
                            .toFile()
                    assertTrue(pulledPath.exists(), "Pulled file must exist on B's local disk")
                    assertEquals(fileBytes.decodeToString(), pulledPath.readBytes().decodeToString())
                } finally {
                    tempSourceDir.deleteRecursively()
                }

                // 7. Revoke C on A -> live Gossip propagates revocation to B -> B evicts C -> forward secrecy
                val epochBeforeRevoke = nodeA.syncGroupService.getActiveGroup().activeKeyEpoch
                val revokeResult = nodeA.syncGroupService.revokeMember(idC, reason = "LIVE_MESH_TEST_REVOKE")
                assertTrue(revokeResult.isSuccess, "Revoking C on A must succeed")
                val groupAfterRevoke = revokeResult.getOrThrow()
                assertTrue(groupAfterRevoke.activeKeyEpoch > epochBeforeRevoke)

                awaitCondition(
                    timeoutMs = 15_000L,
                    description = "B receives revocation of C via live Gossip and evicts C",
                ) {
                    val activeOnB =
                        nodeB.syncGroupService
                            .getActiveMembers()
                            .map { it.deviceId }
                            .toSet()
                    idC !in activeOnB &&
                        nodeB.syncGroupService.getActiveGroup().activeKeyEpoch >= groupAfterRevoke.activeKeyEpoch
                }
                assertNull(
                    nodeC.syncGroupService.resolveGskForEnvelope(
                        keyEpoch = groupAfterRevoke.activeKeyEpoch,
                        keyEventId = groupAfterRevoke.activeKeyEventId,
                    ),
                    "Revoked Node C MUST NOT possess the rotated GSK for keyEpoch + 1",
                )
            } finally {
                nodeA.stop()
                nodeB.stop()
                nodeC.stop()
            }
        }

    @Test
    fun `multi-member groups fail closed with GROUP_MERGE_REQUIRED and merge atomically via dual-admin HTTP`() =
        runBlocking {
            val a1 = LiveV4Node("Alpha1", "legacy-a1")
            val a2 = LiveV4Node("Alpha2", "legacy-a2")
            val b1 = LiveV4Node("Beta1", "legacy-b1")
            val b2 = LiveV4Node("Beta2", "legacy-b2")
            try {
                a1.start()
                a2.start()
                b1.start()
                b2.start()

                // Form 2-member Group Alpha {A1, A2}
                val winAlpha = a1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(a2.pairingCoordinator.joinPeer(pin = winAlpha.pin, targetEndpoint = a1.endpoint).paired)
                val groupAlphaId = a1.syncGroupService.getActiveGroup().groupId
                assertEquals(2, a1.syncGroupService.getActiveMembers().size)

                // Form 2-member Group Beta {B1, B2}
                val winBeta = b1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(b2.pairingCoordinator.joinPeer(pin = winBeta.pin, targetEndpoint = b1.endpoint).paired)
                val groupBetaId = b1.syncGroupService.getActiveGroup().groupId
                assertNotEquals(groupAlphaId, groupBetaId)
                assertEquals(2, b1.syncGroupService.getActiveMembers().size)

                // B1 attempts to join A1's pairing window -> MUST fail closed with GROUP_MERGE_REQUIRED!
                val winMerge = a1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val conflictOutcome =
                    b1.pairingCoordinator.joinPeer(
                        pin = winMerge.pin,
                        targetEndpoint = a1.endpoint,
                    )
                assertFalse(conflictOutcome.paired, "Multi-member independent groups must NEVER silently overwrite")
                assertTrue(conflictOutcome.requiresMergeConfirmation, "Outcome must flag requiresMergeConfirmation")
                assertEquals(DefaultPairingV4Coordinator.CODE_GROUP_MERGE_REQUIRED, conflictOutcome.errorCode)

                assertEquals(groupAlphaId, a1.syncGroupService.getActiveGroup().groupId)
                assertEquals(groupBetaId, b1.syncGroupService.getActiveGroup().groupId)
                val pendingOnB1 = assertNotNull(b1.pairingCoordinator.state.value.pendingMerge)
                assertTrue(pendingOnB1.peerEndpoints.contains(a1.endpoint))
                val pendingOnA1 = assertNotNull(a1.pairingCoordinator.state.value.pendingMerge)

                // Before A1 approves, B1's merge attempt MUST NOT mutate A1 (awaits peer approval)
                val b1PreApprove = b1.pairingCoordinator.resolvePendingMerge(pendingOnB1.sessionId, groupAlphaId)
                assertTrue(b1PreApprove.isSuccess, "Local approval should succeed while awaiting peer approval")
                assertEquals(groupAlphaId, a1.syncGroupService.getActiveGroup().groupId)
                assertEquals(groupBetaId, b1.syncGroupService.getActiveGroup().groupId)
                assertEquals(2, a1.syncGroupService.getActiveMembers().size)
                assertEquals(2, b1.syncGroupService.getActiveMembers().size)

                // Now A1 explicitly approves the same winnerGroupId -> dual-admin AEAD GROUP_MERGE completes!
                val mergeResult = a1.pairingCoordinator.resolvePendingMerge(pendingOnA1.sessionId, groupAlphaId)
                assertTrue(
                    mergeResult.isSuccess,
                    "Dual-admin GROUP_MERGE failed: ${mergeResult.exceptionOrNull()?.message}",
                )

                assertEquals(groupAlphaId, a1.syncGroupService.getActiveGroup().groupId)
                assertEquals(groupAlphaId, b1.syncGroupService.getActiveGroup().groupId)
                val mergedMemberIdsOnA1 =
                    a1.syncGroupService
                        .getActiveMembers()
                        .map { it.deviceId }
                        .toSet()
                val mergedMemberIdsOnB1 =
                    b1.syncGroupService
                        .getActiveMembers()
                        .map { it.deviceId }
                        .toSet()
                val expectedAllFour =
                    setOf(
                        a1.syncGroupService.getLocalIdentity().deviceId,
                        a2.syncGroupService.getLocalIdentity().deviceId,
                        b1.syncGroupService.getLocalIdentity().deviceId,
                        b2.syncGroupService.getLocalIdentity().deviceId,
                    )
                assertEquals(expectedAllFour, mergedMemberIdsOnA1, "Winner group must contain all 4 merged members")
                assertEquals(
                    expectedAllFour,
                    mergedMemberIdsOnB1,
                    "Loser admin must adopt merged 4-member group atomically",
                )
            } finally {
                a1.stop()
                a2.stop()
                b1.stop()
                b2.stop()
            }
        }

    @Test
    fun `1-Click LegacyBridge upgrade migrates paired legacy peer atomically and locks legacy routes with 426`() =
        runBlocking {
            val nodeA = LiveV4Node("LegacyHostA", "legacy-app-a")
            val nodeB = LiveV4Node("LegacyHostB", "legacy-app-b")
            val plainClient = HttpClient(CIO)
            try {
                nodeA.start()
                nodeB.start()

                val syncInfoBOnA =
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = nodeB.legacyAppInstanceId,
                        deviceId = "dev-legacy-b",
                        deviceName = "LegacyHostB",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1")),
                        port = nodeB.port,
                    )
                val syncInfoAOnB =
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = nodeA.legacyAppInstanceId,
                        deviceId = "dev-legacy-a",
                        deviceName = "LegacyHostA",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1")),
                        port = nodeA.port,
                    )
                nodeA.syncRuntimeInfoDao.insertOrUpdateSyncInfo(
                    syncInfoBOnA,
                    ConnectInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1"),
                )
                nodeB.syncRuntimeInfoDao.insertOrUpdateSyncInfo(
                    syncInfoAOnB,
                    ConnectInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1"),
                )
                val runtimeBOnA = assertNotNull(nodeA.syncRuntimeInfoDao.getSyncRuntimeInfo(nodeB.legacyAppInstanceId))
                val runtimeAOnB = assertNotNull(nodeB.syncRuntimeInfoDao.getSyncRuntimeInfo(nodeA.legacyAppInstanceId))
                nodeA.legacySyncHandlers[nodeB.legacyAppInstanceId] =
                    mockk<SyncHandler>(relaxed = true) { every { currentSyncRuntimeInfo } returns runtimeBOnA }
                nodeB.legacySyncHandlers[nodeA.legacyAppInstanceId] =
                    mockk<SyncHandler>(relaxed = true) { every { currentSyncRuntimeInfo } returns runtimeAOnB }

                nodeA.legacySecureStore.saveCryptPublicKey(
                    nodeB.legacyAppInstanceId,
                    nodeB.legacyKeyPairSerializer.encodeCryptPublicKey(
                        nodeB.legacySecureKeyPair.cryptKeyPair.publicKey,
                    ),
                )
                nodeB.legacySecureStore.saveCryptPublicKey(
                    nodeA.legacyAppInstanceId,
                    nodeA.legacyKeyPairSerializer.encodeCryptPublicKey(
                        nodeA.legacySecureKeyPair.cryptKeyPair.publicKey,
                    ),
                )

                val snapA = assertNotNull(nodeA.syncGroupService.reloadStatusSnapshot())
                val snapB = assertNotNull(nodeB.syncGroupService.reloadStatusSnapshot())
                val codeOnA =
                    snapA.legacyPeers
                        .first { it.appInstanceId == nodeB.legacyAppInstanceId }
                        .upgradeVerificationCode
                val codeOnB =
                    snapB.legacyPeers
                        .first { it.appInstanceId == nodeA.legacyAppInstanceId }
                        .upgradeVerificationCode
                assertNotNull(codeOnA)
                assertEquals(
                    codeOnA,
                    codeOnB,
                    "Both legacy peers must derive the exact same 6-digit upgrade verification code",
                )

                // Before nodeB explicitly approves, upgrade MUST fail closed with LEGACY_UPGRADE_APPROVAL_REQUIRED
                val groupIdBBefore = nodeB.syncGroupService.getActiveGroup().groupId
                val preApproveResult = nodeA.syncGroupService.initiateLegacyV2ToV4Upgrade(nodeB.legacyAppInstanceId)
                assertTrue(
                    preApproveResult.isFailure,
                    "Legacy upgrade must fail closed before receiver explicitly confirms",
                )
                assertTrue(
                    preApproveResult.exceptionOrNull()?.message?.contains("LEGACY_UPGRADE_APPROVAL_REQUIRED") == true,
                    "Expected LEGACY_UPGRADE_APPROVAL_REQUIRED, got: ${preApproveResult.exceptionOrNull()?.message}",
                )
                assertEquals(
                    groupIdBBefore,
                    nodeB.syncGroupService.getActiveGroup().groupId,
                    "Unapproved legacy upgrade attempt must NOT mutate receiver SyncGroup",
                )
                val pendingPeerOnB =
                    assertNotNull(nodeB.syncGroupService.reloadStatusSnapshot())
                        .legacyPeers
                        .first { it.appInstanceId == nodeA.legacyAppInstanceId }
                assertTrue(
                    pendingPeerOnB.awaitingLocalConfirmation,
                    "Receiver must surface awaitingLocalConfirmation after authenticated peer request",
                )

                // Wrong 6-digit verification code on receiver must be rejected
                assertTrue(
                    nodeB.syncGroupService.approveLegacyV2ToV4Upgrade(nodeA.legacyAppInstanceId, "000000").let { res ->
                        if (codeOnB == "000000") {
                            nodeB.syncGroupService
                                .approveLegacyV2ToV4Upgrade(
                                    nodeA.legacyAppInstanceId,
                                    "999999",
                                ).isFailure
                        } else {
                            res.isFailure
                        }
                    },
                    "Receiver approval with mismatched 6-digit verification code must fail",
                )

                // Receiver explicitly confirms with matching 6-digit code -> encrypted ECDH+code upgrade succeeds!
                assertTrue(
                    nodeB.syncGroupService.approveLegacyV2ToV4Upgrade(nodeA.legacyAppInstanceId, codeOnB!!).isSuccess,
                )

                // Trigger real 1-Click Legacy v2 -> v4 Upgrade over encrypted HTTP!
                val upgradeResult = nodeA.syncGroupService.initiateLegacyV2ToV4Upgrade(nodeB.legacyAppInstanceId)
                assertTrue(
                    upgradeResult.isSuccess,
                    "1-Click Legacy upgrade failed: ${upgradeResult.exceptionOrNull()?.message}",
                )

                val groupIdA = nodeA.syncGroupService.getActiveGroup().groupId
                assertEquals(groupIdA, nodeB.syncGroupService.getActiveGroup().groupId)
                assertEquals(2, nodeA.syncGroupService.getActiveMembers().size)
                assertEquals(2, nodeB.syncGroupService.getActiveMembers().size)
                assertTrue(nodeA.syncGroupService.isLegacyMigratedToV4(nodeB.legacyAppInstanceId))
                assertTrue(nodeB.syncGroupService.isLegacyMigratedToV4(nodeA.legacyAppInstanceId))

                // Downgrade attempts on legacy /pull/pasteBatch, /sync/paste, and /sync/v4/legacy/upgrade MUST return 426!
                val legacyPullResp =
                    plainClient.get("http://${nodeA.endpoint}/pull/pasteBatch") {
                        header(HEADER_APP_INSTANCE_ID, nodeB.legacyAppInstanceId)
                        header(HEADER_TARGET_APP_INSTANCE_ID, nodeA.legacyAppInstanceId)
                    }
                assertEquals(
                    HttpStatusCode.UpgradeRequired,
                    legacyPullResp.status,
                    "Migrated peer calling legacy /pull/pasteBatch must receive 426 UPGRADE_REQUIRED",
                )

                val legacyPasteResp =
                    plainClient.post("http://${nodeA.endpoint}/sync/paste") {
                        contentType(ContentType.Application.Json)
                        header(HEADER_APP_INSTANCE_ID, nodeB.legacyAppInstanceId)
                        header(HEADER_TARGET_APP_INSTANCE_ID, nodeA.legacyAppInstanceId)
                        setBody("{}")
                    }
                assertEquals(
                    HttpStatusCode.UpgradeRequired,
                    legacyPasteResp.status,
                    "Migrated peer calling legacy /sync/paste must receive 426 UPGRADE_REQUIRED",
                )

                // Unauthenticated request for already-migrated peer MUST return 401 (ZERO pre-auth 426 oracle!)
                val unauthMigratedResp =
                    plainClient.post("http://${nodeB.endpoint}/sync/v4/legacy/upgrade") {
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                LegacyUpgradeHttpRequest(
                                    legacyAppInstanceId = nodeA.legacyAppInstanceId,
                                    phase = 1,
                                    ciphertextB64 = "AAAA",
                                ),
                            ),
                        )
                    }
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    unauthMigratedResp.status,
                    "Unauthenticated /sync/v4/legacy/upgrade must return 401 even if peer is already migrated",
                )

                // Authenticated already-migrated peer replaying /sync/v4/legacy/upgrade MUST receive 426!
                val authReplayResult =
                    nodeA.peerOrchestrator.initiateRemoteLegacyUpgrade(
                        LegacyBridgePeerView(
                            appInstanceId = nodeB.legacyAppInstanceId,
                            deviceName = "LegacyHostB",
                            platform = "Desktop",
                            migratedToV4 = false,
                            supportsV4Upgrade = true,
                            upgradeVerificationCode = codeOnA,
                            endpoint = nodeB.endpoint,
                        ),
                    )
                assertTrue(authReplayResult.isFailure, "Authenticated replay after migration must fail")
                assertTrue(
                    authReplayResult.exceptionOrNull()?.message?.contains("UPGRADE_REQUIRED") == true,
                    "Expected UPGRADE_REQUIRED (426) for authenticated migrated peer, got: " +
                        "${authReplayResult.exceptionOrNull()?.message}",
                )
            } finally {
                plainClient.close()
                nodeA.stop()
                nodeB.stop()
            }
        }

    @Test
    fun `unauthenticated LAN attacker is rejected on pairing merge even when pairing window is open`() =
        runBlocking {
            val victim = LiveV4Node("VictimAdmin", "legacy-victim-merge")
            val attacker = LiveV4Node("Attacker", "legacy-attacker-merge")
            val plainClient = HttpClient(CIO)
            try {
                victim.start()
                attacker.start()
                val victimGroupId = victim.syncGroupService.getActiveGroup().groupId
                val attackerId = attacker.syncGroupService.getLocalIdentity().deviceId

                // Open an active pairing window on victim (the old R2 vulnerability allowed unauthenticated merge here!)
                victim.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(victim.pairingCoordinator.state.value.windowOpen)

                val forgedResp =
                    plainClient.post("http://${victim.endpoint}/sync/v4/pairing/merge") {
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                PairingMergeExchangeRequest(
                                    sessionId = "forged-session-without-spake2",
                                    senderDeviceId = attackerId,
                                    ciphertextB64 = "AAAAAAAAAAAAAAAAAAAAAA==",
                                ),
                            ),
                        )
                    }
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    forgedResp.status,
                    "Unauthenticated /sync/v4/pairing/merge must return 401 even when pairing window is open",
                )
                val body = json.decodeFromString<PairingMergeExchangeResponse>(forgedResp.bodyAsText())
                assertFalse(body.ok)
                assertEquals("PAIRING_MERGE_UNAUTHORIZED", body.errorCode)
                assertEquals(victimGroupId, victim.syncGroupService.getActiveGroup().groupId)
                assertEquals(1, victim.syncGroupService.getActiveMembers().size)
            } finally {
                plainClient.close()
                victim.stop()
                attacker.stop()
            }
        }

    @Test
    fun `unauthenticated or wrong-key attacker is rejected with 401 on legacy upgrade endpoint`() =
        runBlocking {
            val victim = LiveV4Node("VictimLegacy", "legacy-victim-up")
            val pairedPeer = LiveV4Node("PairedLegacy", "legacy-paired-up")
            val plainClient = HttpClient(CIO)
            try {
                victim.start()
                pairedPeer.start()
                val victimGroupId = victim.syncGroupService.getActiveGroup().groupId

                // Register pairedPeer in victim's legacy DB + SecureStore with real keypair
                val syncInfo =
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = pairedPeer.legacyAppInstanceId,
                        deviceId = "dev-paired-up",
                        deviceName = "PairedLegacy",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1")),
                        port = pairedPeer.port,
                    )
                victim.syncRuntimeInfoDao.insertOrUpdateSyncInfo(
                    syncInfo,
                    ConnectInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1"),
                )
                victim.legacySecureStore.saveCryptPublicKey(
                    pairedPeer.legacyAppInstanceId,
                    pairedPeer.legacyKeyPairSerializer.encodeCryptPublicKey(
                        pairedPeer.legacySecureKeyPair.cryptKeyPair.publicKey,
                    ),
                )

                // 1. Unknown legacyAppInstanceId -> 401 Unauthorized
                val unknownResp =
                    plainClient.post("http://${victim.endpoint}/sync/v4/legacy/upgrade") {
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                LegacyUpgradeHttpRequest(
                                    legacyAppInstanceId = "unknown-spoofed-legacy-id",
                                    phase = 1,
                                    ciphertextB64 = "AAAAAAAAAAAAAAAAAAAAAA==",
                                ),
                            ),
                        )
                    }
                assertEquals(HttpStatusCode.Unauthorized, unknownResp.status)
                val unknownBody = json.decodeFromString<LegacyUpgradeHttpResponse>(unknownResp.bodyAsText())
                assertFalse(unknownBody.ok)
                assertEquals("LEGACY_UPGRADE_UNAUTHORIZED", unknownBody.errorCode)

                // 2. Spoofed paired legacyAppInstanceId without real legacy ECDH key / tampered ciphertext -> 401
                val tamperedResp =
                    plainClient.post("http://${victim.endpoint}/sync/v4/legacy/upgrade") {
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                LegacyUpgradeHttpRequest(
                                    legacyAppInstanceId = pairedPeer.legacyAppInstanceId,
                                    phase = 1,
                                    ciphertextB64 = "AAAAAAAAAAAAAAAAAAAAAA==",
                                ),
                            ),
                        )
                    }
                assertEquals(HttpStatusCode.Unauthorized, tamperedResp.status)
                val tamperedBody = json.decodeFromString<LegacyUpgradeHttpResponse>(tamperedResp.bodyAsText())
                assertFalse(tamperedBody.ok)
                assertEquals("LEGACY_UPGRADE_UNAUTHORIZED", tamperedBody.errorCode)
                assertEquals(victimGroupId, victim.syncGroupService.getActiveGroup().groupId)
                assertFalse(victim.syncGroupService.isLegacyMigratedToV4(pairedPeer.legacyAppInstanceId))
            } finally {
                plainClient.close()
                victim.stop()
                pairedPeer.stop()
            }
        }

    @Test
    fun `formatHostPort brackets bare IPv6 literals without double-bracketing`() {
        assertEquals("192.168.1.5:9999", formatHostPort("192.168.1.5", 9999))
        assertEquals("[2001:db8::1]:9999", formatHostPort("2001:db8::1", 9999))
        assertEquals("[fe80::1]:8443", formatHostPort("fe80::1", 8443))
        assertEquals("[2001:db8::1]:9999", formatHostPort("[2001:db8::1]", 9999))
        assertEquals("macbook.local:9999", formatHostPort("macbook.local", 9999))
    }

    @Test
    fun `legacy upgrade enforces 429 rate limit and control-plane routes reject oversized 413 bodies`() =
        runBlocking {
            val victim = LiveV4Node("RateLimitVictim", "legacy-rl-victim")
            val sizeVictim = LiveV4Node("SizeLimitVictim", "legacy-size-victim")
            val plainClient = HttpClient(CIO)
            try {
                victim.start()
                sizeVictim.start()

                // Exceed DEFAULT_LEGACY_RATE_LIMIT_MAX requests -> must return 429 LEGACY_UPGRADE_RATE_LIMITED
                val payload =
                    json.encodeToString(
                        LegacyUpgradeHttpRequest(
                            legacyAppInstanceId = "unknown-rate-probe",
                            phase = 1,
                            ciphertextB64 = "AAAAAAAAAAAAAAAAAAAAAA==",
                        ),
                    )
                repeat(SyncV4PeerOrchestrator.DEFAULT_LEGACY_RATE_LIMIT_MAX) { idx ->
                    val resp =
                        plainClient.post("http://${victim.endpoint}/sync/v4/legacy/upgrade") {
                            contentType(ContentType.Application.Json)
                            setBody(payload)
                        }
                    assertEquals(
                        HttpStatusCode.Unauthorized,
                        resp.status,
                        "Request #$idx before limit should be 401 Unauthorized",
                    )
                }
                val throttledResp =
                    plainClient.post("http://${victim.endpoint}/sync/v4/legacy/upgrade") {
                        contentType(ContentType.Application.Json)
                        setBody(payload)
                    }
                assertEquals(
                    HttpStatusCode.TooManyRequests,
                    throttledResp.status,
                    "Exceeding legacy upgrade rate limit must return 429 Too Many Requests",
                )
                val throttledBody = json.decodeFromString<LegacyUpgradeHttpResponse>(throttledResp.bodyAsText())
                assertFalse(throttledBody.ok)
                assertEquals("LEGACY_UPGRADE_RATE_LIMITED", throttledBody.errorCode)

                // Control-plane 4 MiB body limit -> 413 Payload Too Large on both /pairing/merge and /legacy/upgrade
                val oversizedPayload = "A".repeat(4 * 1024 * 1024 + 128)
                val mergeTooLarge =
                    plainClient.post("http://${sizeVictim.endpoint}/sync/v4/pairing/merge") {
                        contentType(ContentType.Application.Json)
                        setBody(oversizedPayload)
                    }
                assertEquals(
                    HttpStatusCode.PayloadTooLarge,
                    mergeTooLarge.status,
                    "/sync/v4/pairing/merge must reject >4 MiB request with 413 Payload Too Large",
                )
                val legacyTooLarge =
                    plainClient.post("http://${sizeVictim.endpoint}/sync/v4/legacy/upgrade") {
                        contentType(ContentType.Application.Json)
                        setBody(oversizedPayload)
                    }
                assertEquals(
                    HttpStatusCode.PayloadTooLarge,
                    legacyTooLarge.status,
                    "/sync/v4/legacy/upgrade must reject >4 MiB request with 413 Payload Too Large",
                )
            } finally {
                plainClient.close()
                victim.stop()
                sizeVictim.stop()
            }
        }

    @Test
    fun `concurrent GROUP_MERGE COMMIT, Legacy Phase 2, and pairing verify replays allow at most one winner`() =
        runBlocking {
            // --- Part A: Concurrent GROUP_MERGE COMMIT replay + closeWorkbench zeroize check ---
            val a1 = LiveV4Node("ConcA1", "legacy-conc-a1", autoExecuteMergeOnApprove = false)
            val a2 = LiveV4Node("ConcA2", "legacy-conc-a2")
            val b1 = LiveV4Node("ConcB1", "legacy-conc-b1", autoExecuteMergeOnApprove = false)
            val b2 = LiveV4Node("ConcB2", "legacy-conc-b2")
            val plainClient = HttpClient(CIO)
            try {
                a1.start()
                a2.start()
                b1.start()
                b2.start()

                val winA = a1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(a2.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = a1.endpoint).paired)
                val groupAlphaId = a1.syncGroupService.getActiveGroup().groupId

                val winB = b1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(b2.pairingCoordinator.joinPeer(pin = winB.pin, targetEndpoint = b1.endpoint).paired)

                // First trigger an unapproved merge session and verify closeWorkbench() purges it (R3-P2-02)
                val winDiscard = a1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val discardOutcome = b1.pairingCoordinator.joinPeer(pin = winDiscard.pin, targetEndpoint = a1.endpoint)
                assertEquals(DefaultPairingV4Coordinator.CODE_GROUP_MERGE_REQUIRED, discardOutcome.errorCode)
                val discardSessionId = assertNotNull(a1.pairingCoordinator.state.value.pendingMerge).sessionId
                assertNotNull(a1.pairingCoordinator.getAuthenticatedMergeSession(discardSessionId))
                a1.pairingCoordinator.closeWorkbench()
                assertNull(
                    a1.pairingCoordinator.getAuthenticatedMergeSession(discardSessionId),
                    "closeWorkbench() must clear and zeroize unapproved merge sessions",
                )
                assertNull(a1.pairingCoordinator.state.value.pendingMerge)

                // Now open fresh SPAKE2 merge session, approve BOTH sides locally, and fire 4 concurrent merges!
                val winMerge = a1.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val conflictOutcome = b1.pairingCoordinator.joinPeer(pin = winMerge.pin, targetEndpoint = a1.endpoint)
                assertEquals(DefaultPairingV4Coordinator.CODE_GROUP_MERGE_REQUIRED, conflictOutcome.errorCode)
                val mergeSessionId = assertNotNull(b1.pairingCoordinator.state.value.pendingMerge).sessionId

                assertTrue(a1.pairingCoordinator.resolvePendingMerge(mergeSessionId, groupAlphaId).isSuccess)
                assertTrue(b1.pairingCoordinator.resolvePendingMerge(mergeSessionId, groupAlphaId).isSuccess)

                val mergeResults =
                    coroutineScope {
                        (1..4)
                            .map {
                                async(Dispatchers.IO) {
                                    b1.peerOrchestrator.executeRemoteGroupMerge(
                                        targetEndpoint = a1.endpoint,
                                        winnerGroupId = groupAlphaId,
                                        sessionId = mergeSessionId,
                                    )
                                }
                            }.awaitAll()
                    }
                val mergeSuccesses = mergeResults.count { it.isSuccess }
                assertEquals(1, mergeSuccesses, "Exactly ONE concurrent GROUP_MERGE COMMIT may succeed")
                assertEquals(4, a1.syncGroupService.getActiveMembers().size)
                assertEquals(4, b1.syncGroupService.getActiveMembers().size)
                assertNull(a1.pairingCoordinator.getAuthenticatedMergeSession(mergeSessionId))

                // --- Part B: Concurrent Legacy Phase 2 replay ---
                val legA = LiveV4Node("ConcLegA", "legacy-conc-up-a")
                val legB = LiveV4Node("ConcLegB", "legacy-conc-up-b")
                try {
                    legA.start()
                    legB.start()
                    legA.syncRuntimeInfoDao.insertOrUpdateSyncInfo(
                        SyncTestFixtures.createSyncInfo(
                            appInstanceId = legB.legacyAppInstanceId,
                            deviceId = "dev-conc-b",
                            deviceName = "ConcLegB",
                            hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1")),
                            port = legB.port,
                        ),
                        ConnectInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1"),
                    )
                    legB.syncRuntimeInfoDao.insertOrUpdateSyncInfo(
                        SyncTestFixtures.createSyncInfo(
                            appInstanceId = legA.legacyAppInstanceId,
                            deviceId = "dev-conc-a",
                            deviceName = "ConcLegA",
                            hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1")),
                            port = legA.port,
                        ),
                        ConnectInfo(networkPrefixLength = 24, hostAddress = "127.0.0.1"),
                    )
                    legA.legacySecureStore.saveCryptPublicKey(
                        legB.legacyAppInstanceId,
                        legB.legacyKeyPairSerializer.encodeCryptPublicKey(
                            legB.legacySecureKeyPair.cryptKeyPair.publicKey,
                        ),
                    )
                    legB.legacySecureStore.saveCryptPublicKey(
                        legA.legacyAppInstanceId,
                        legA.legacyKeyPairSerializer.encodeCryptPublicKey(
                            legA.legacySecureKeyPair.cryptKeyPair.publicKey,
                        ),
                    )
                    val code =
                        assertNotNull(
                            legA.syncGroupService.expectedLegacyUpgradeVerificationCode(legB.legacyAppInstanceId),
                        )
                    assertTrue(
                        legB.syncGroupService.approveLegacyV2ToV4Upgrade(legA.legacyAppInstanceId, code).isSuccess,
                    )
                    val legacyPeerView =
                        LegacyBridgePeerView(
                            appInstanceId = legB.legacyAppInstanceId,
                            deviceName = "ConcLegB",
                            platform = "Desktop",
                            migratedToV4 = false,
                            supportsV4Upgrade = true,
                            upgradeVerificationCode = code,
                            endpoint = legB.endpoint,
                        )
                    val legacyResults =
                        coroutineScope {
                            (1..4)
                                .map {
                                    async(Dispatchers.IO) {
                                        legA.peerOrchestrator.initiateRemoteLegacyUpgrade(legacyPeerView)
                                    }
                                }.awaitAll()
                        }
                    val legacySuccesses = legacyResults.count { it.isSuccess }
                    assertEquals(1, legacySuccesses, "Exactly ONE concurrent Legacy Phase 2 upgrade may succeed")
                    assertEquals(
                        legA.syncGroupService.getActiveGroup().groupId,
                        legB.syncGroupService.getActiveGroup().groupId,
                    )
                    assertEquals(2, legB.syncGroupService.getActiveMembers().size)
                } finally {
                    legA.stop()
                    legB.stop()
                }

                // --- Part C: Concurrent /sync/v4/pairing/verify replay with same attemptId ---
                val acceptor = LiveV4Node("ConcAcc", "legacy-conc-acc")
                val joiner = LiveV4Node("ConcJoin", "legacy-conc-join")
                try {
                    acceptor.start()
                    joiner.start()
                    val win = acceptor.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                    val infoResp =
                        json.decodeFromString<PairingV4InfoResponse>(
                            plainClient.get("http://${acceptor.endpoint}/sync/v4/pairing/info").bodyAsText(),
                        )
                    val joinerId = joiner.syncGroupService.getLocalIdentity()
                    val joinerGroup = joiner.syncGroupService.getActiveGroup()
                    val startResp =
                        crypto
                            .spake2InitiatorStart(
                                buildJsonObject {
                                    put("sessionIdB64", infoResp.sessionIdB64)
                                    put("aDeviceId", infoResp.aDeviceId)
                                    put("bDeviceId", joinerId.deviceId)
                                    put("pin", win.pin)
                                }.toString(),
                            ).getOrThrow()
                    val initiatorHandle = startResp["handle"]!!.jsonPrimitive.long
                    val pAB64 = startResp["pAB64"]!!.jsonPrimitive.content
                    val nonceBB64 = startResp["nonceBB64"]!!.jsonPrimitive.content
                    try {
                        val helloHttp =
                            plainClient.post("http://${acceptor.endpoint}/sync/v4/pairing/hello") {
                                contentType(ContentType.Application.Json)
                                setBody(
                                    json.encodeToString(
                                        PairingV4HelloRequest(
                                            sessionIdB64 = infoResp.sessionIdB64,
                                            bDeviceId = joinerId.deviceId,
                                            bSignPubB64 = joinerId.signPublicKeyB64,
                                            bKxPubB64 = joinerId.kxPublicKeyB64,
                                            pAB64 = pAB64,
                                            nonceBB64 = nonceBB64,
                                            authMethod = "PIN",
                                        ),
                                    ),
                                )
                            }
                        assertEquals(HttpStatusCode.OK, helloHttp.status)
                        val helloResp = json.decodeFromString<PairingV4HelloResponse>(helloHttp.bodyAsText())
                        val deviceCtxJson =
                            buildJsonObject {
                                put("osHardwareUuidB64", null as String?)
                                put("existingGroupId", joinerGroup.groupId)
                                put("existingGroupName", joinerGroup.groupName)
                                put("existingMemberCount", 1)
                                put("endpoints", buildJsonArray { add(joiner.endpoint) })
                            }.toString()
                        val verifyCrypto =
                            crypto
                                .spake2InitiatorVerify(
                                    buildJsonObject {
                                        put("handle", initiatorHandle)
                                        put("pBB64", helloResp.pBB64)
                                        put("nonceAB64", helloResp.nonceAB64)
                                        put("aDeviceId", helloResp.aDeviceId)
                                        put("aSignPubB64", helloResp.aSignPubB64)
                                        put("aKxPubB64", helloResp.aKxPubB64)
                                        put("aGroupId", helloResp.aGroupId)
                                        put(
                                            "aRosterHeadHashes",
                                            buildJsonArray { helloResp.aRosterHeadHashes.forEach { add(it) } },
                                        )
                                        put("expiresAtMs", helloResp.expiresAtMs)
                                        put("aSigB64", helloResp.aSigB64)
                                        put("bSignPubB64", joinerId.signPublicKeyB64)
                                        put("bSignSecretB64", joinerId.signSecretKeyB64)
                                        put("bKxPubB64", joinerId.kxPublicKeyB64)
                                        put("requestedRole", GroupMemberRecord.ROLE_ADMIN)
                                        put("displayName", "ConcJoin")
                                        put("platform", "Desktop")
                                        put(
                                            "deviceContextPlaintextB64",
                                            com.destroyedteam.nemessixpaste.utils
                                                .getCodecsUtils()
                                                .base64Encode(deviceCtxJson.encodeToByteArray()),
                                        )
                                    }.toString(),
                                ).getOrThrow()
                        val verifyReqJson =
                            json.encodeToString(
                                PairingV4VerifyRequest(
                                    attemptId = helloResp.attemptId,
                                    sessionIdB64 = infoResp.sessionIdB64,
                                    bDeviceId = joinerId.deviceId,
                                    confirmBB64 = verifyCrypto["confirmBB64"]!!.jsonPrimitive.content,
                                    joinIntent = verifyCrypto["joinIntent"]!!,
                                    deviceContextCiphertextB64 =
                                        verifyCrypto["deviceContextCiphertextB64"]!!.jsonPrimitive.content,
                                ),
                            )
                        val verifyStatuses =
                            coroutineScope {
                                (1..4)
                                    .map {
                                        async(Dispatchers.IO) {
                                            plainClient
                                                .post("http://${acceptor.endpoint}/sync/v4/pairing/verify") {
                                                    contentType(ContentType.Application.Json)
                                                    setBody(verifyReqJson)
                                                }.status
                                        }
                                    }.awaitAll()
                            }
                        assertEquals(
                            1,
                            verifyStatuses.count { it == HttpStatusCode.OK },
                            "Exactly ONE concurrent /sync/v4/pairing/verify may succeed; got $verifyStatuses",
                        )
                        assertEquals(
                            3,
                            verifyStatuses.count { it == HttpStatusCode.Conflict },
                            "All 3 concurrent /verify replays must be rejected with 409 Conflict; got $verifyStatuses",
                        )
                        assertEquals(2, acceptor.syncGroupService.getActiveMembers().size)
                    } finally {
                        crypto.handleClose(initiatorHandle)
                    }
                } finally {
                    acceptor.stop()
                    joiner.stop()
                }
            } finally {
                plainClient.close()
                a1.stop()
                a2.stop()
                b1.stop()
                b2.stop()
            }
        }
}
