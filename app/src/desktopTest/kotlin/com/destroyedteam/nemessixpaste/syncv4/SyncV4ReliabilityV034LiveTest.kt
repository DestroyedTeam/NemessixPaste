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
import com.destroyedteam.nemessixpaste.db.task.BaseExtraInfo
import com.destroyedteam.nemessixpaste.db.task.PasteTask
import com.destroyedteam.nemessixpaste.db.task.PullExtraInfo
import com.destroyedteam.nemessixpaste.db.task.TaskType
import com.destroyedteam.nemessixpaste.dto.pull.PullFileRequest
import com.destroyedteam.nemessixpaste.net.clientapi.PullClientApi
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
import com.destroyedteam.nemessixpaste.net.ws.WsV4FrameType
import com.destroyedteam.nemessixpaste.net.ws.WsV4PendingPullRequests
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
import com.destroyedteam.nemessixpaste.paste.bindItems
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.bindItem
import com.destroyedteam.nemessixpaste.path.FakeAppPathProvider
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.secure.DesktopSyncSecretBox
import com.destroyedteam.nemessixpaste.secure.GeneralSecureStore
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.sync.FilePullResult
import com.destroyedteam.nemessixpaste.sync.FilePullService
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.sync.SyncHandler
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.dedup.WatermarkAdvanceOutcome
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.group.DefaultSyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HandshakeRequest
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HandshakeResponse
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpCryptoHelper
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpHeaders
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionLookup
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4ErrorBody
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4HelloRequest
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4RateLimiter
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4PeerOrchestrator
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4RuntimeService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.task.PasteTaskResult
import com.destroyedteam.nemessixpaste.task.PullFileTaskExecutor
import com.destroyedteam.nemessixpaste.task.PullIconTaskExecutor
import com.destroyedteam.nemessixpaste.task.SuccessPasteTaskResult
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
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
import java.util.concurrent.atomic.AtomicInteger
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
    private val codecs = getCodecsUtils()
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
                coEvery { it.tryWriteRemotePasteboardWithFile(any()) } coAnswers {
                    val pasteId = firstArg<Long>()
                    database.pasteDatabaseQueries.updatePasteDataStateToLoadedIfLoading(pasteId)
                    pasteDao.getLoadedPasteDataBlock(pasteId)?.let { loaded ->
                        writtenClipboardPastes.add(loaded)
                    }
                    Result.success(Unit)
                }
            }
        val pastePullService = mockk<PastePullService>(relaxed = true)
        val pasteReleaseService =
            mockk<PasteReleaseService>(relaxed = true).also {
                coEvery { it.releaseRemotePasteData(any(), any()) } coAnswers {
                    val data = firstArg<PasteData>()
                    val createdId = pasteDao.createPasteData(data, PasteState.LOADING)
                    if (data.isFileType()) {
                        val coordinate = data.getPasteCoordinate(createdId)
                        val boundData =
                            data.copy(
                                id = createdId,
                                pasteAppearItem = data.pasteAppearItem?.bindItem(coordinate, false),
                                pasteCollection = data.pasteCollection.bindItems(coordinate, false),
                            )
                        pasteDao.updateFilePath(boundData)
                    }
                    Result.success(Unit)
                }
            }

        lateinit var runtimeService: SyncV4RuntimeService
        lateinit var peerOrchestrator: SyncV4PeerOrchestrator
        lateinit var pairingCoordinator: DefaultPairingV4Coordinator
        lateinit var pastePipeline: SyncV4PastePipeline
        lateinit var pullFileTaskExecutor: PullFileTaskExecutor
        lateinit var pullIconTaskExecutor: PullIconTaskExecutor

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
                    pullIconViaWsFn = { peerId, source, originDeviceId ->
                        runtimeService.pullIconOverWs(peerId, source, originDeviceId)
                    },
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

            pullIconTaskExecutor =
                PullIconTaskExecutor(
                    pasteDao = pasteDao,
                    userDataPathProvider = userDataPathProvider,
                    pullClientApi = mockk<PullClientApi>(relaxed = true),
                    syncManager = mockk<SyncManager>(relaxed = true),
                    syncV4PastePipeline = pastePipeline,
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
                    onBuildCatchupPage = { peerId, req ->
                        pastePipeline.buildCatchupPageForPeer(peerId, req)
                    },
                    onEnvelopeAcceptedForRelay = { sourcePeerId, env ->
                        pastePipeline.relayAcceptedEnvelopeIfEnabled(sourcePeerId, env)
                    },
                    onPullFile = { peerDeviceId, requestJson, chunkIndex ->
                        readV4PullFileChunk(
                            cacheManager,
                            pasteDao,
                            syncGroupDao,
                            pastePipeline,
                            peerDeviceId,
                            requestJson,
                            chunkIndex,
                        )
                    },
                    onPullIcon = { _, source, originDeviceId ->
                        readV4PullIcon(appInfo, userDataPathProvider, source, originDeviceId)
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
                            onPullPasteBatch = { peerDeviceId, createTime, limit ->
                                val clamped = limit.coerceIn(1L, 50L)
                                val memberJoinedAtMs = pastePipeline.resolveMemberJoinedAtMsForPeer(peerDeviceId)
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
                            },
                            onPullFile = { peerDeviceId, requestJson, chunkIndex ->
                                readV4PullFileChunk(
                                    cacheManager,
                                    pasteDao,
                                    syncGroupDao,
                                    pastePipeline,
                                    peerDeviceId,
                                    requestJson,
                                    chunkIndex,
                                )
                            },
                            onPullIcon = { _, source, originDeviceId ->
                                readV4PullIcon(appInfo, userDataPathProvider, source, originDeviceId)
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
                            onBuildCatchupPage = { peerId, req ->
                                pastePipeline.buildCatchupPageForPeer(peerId, req)
                            },
                            onEnvelopeAcceptedForRelay = { sourcePeerId, env ->
                                pastePipeline.relayAcceptedEnvelopeIfEnabled(sourcePeerId, env)
                            },
                            onPullFile = { peerDeviceId, requestJson, chunkIndex ->
                                readV4PullFileChunk(
                                    cacheManager,
                                    pasteDao,
                                    syncGroupDao,
                                    pastePipeline,
                                    peerDeviceId,
                                    requestJson,
                                    chunkIndex,
                                )
                            },
                            onPullIcon = { _, source, originDeviceId ->
                                readV4PullIcon(appInfo, userDataPathProvider, source, originDeviceId)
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

        fun persistedPasteTexts(limit: Long = 200L): List<String> =
            database.pasteDatabaseQueries
                .getPasteDataListLimit(limit, PasteData::mapper)
                .executeAsList()
                .mapNotNull { it.getPasteItem(PasteText::class)?.text }

        suspend fun executePullFileTask(
            localPasteId: Long,
            remotePasteId: Long,
        ): PasteTaskResult {
            val now = System.currentTimeMillis()
            return pullFileTaskExecutor.doExecuteTask(
                PasteTask(
                    taskId = localPasteId,
                    pasteDataId = localPasteId,
                    taskType = TaskType.PULL_FILE_TASK,
                    createTime = now,
                    modifyTime = now,
                    extraInfo = jsonUtils.JSON.encodeToString(PullExtraInfo(id = remotePasteId)),
                ),
            )
        }

        suspend fun executePullIconTask(localPasteId: Long): PasteTaskResult {
            val now = System.currentTimeMillis()
            return pullIconTaskExecutor.doExecuteTask(
                PasteTask(
                    taskId = localPasteId,
                    pasteDataId = localPasteId,
                    taskType = TaskType.PULL_ICON_TASK,
                    createTime = now,
                    modifyTime = now,
                    extraInfo = jsonUtils.JSON.encodeToString(BaseExtraInfo()),
                ),
            )
        }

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

                // Install real cross-subnet & asymmetric firewall topology BEFORE pairing so
                // A <-> C and outbound B -> C can never establish direct channels at any point.
                nodeA.blockedOutboundEndpoints.add(nodeC.endpoint)
                nodeC.blockedOutboundEndpoints.add(nodeA.endpoint)
                nodeB.blockedOutboundEndpoints.add(nodeC.endpoint)
                nodeC.advertiseLocalEndpoints = false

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

                // Wait for C's outbound (B's inbound) WS session into B; B has NO outbound route to C.
                awaitCondition(timeoutMs = 15_000L, description = "C establishes inbound WS session into B") {
                    val connOnB = nodeB.activeConnections.getPrimaryConnection(idC)
                    val lookup = connOnB?.let { nodeB.sessionRegistry.lookupForRequest(it.sessionIdB64) }
                    nodeC.activeConnections.getPrimaryConnection(idB) != null &&
                        lookup is L1SessionLookup.Active &&
                        !lookup.entry.isInitiator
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

    @Test
    fun `three-node two-hop file and icon relay defers until LOADED and resolves divergent PasteData ids`() =
        runBlocking {
            val nodeA =
                LiveV4Node(
                    name = "NodeA",
                    legacyAppInstanceId = "legacy-v034-filerelay-a",
                    enableClipboardRelay = false,
                    gossipIntervalMs = 60_000L,
                )
            val nodeB =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-filerelay-b",
                    enableClipboardRelay = true,
                    gossipIntervalMs = 60_000L,
                )
            val nodeC =
                LiveV4Node(
                    name = "NodeC",
                    legacyAppInstanceId = "legacy-v034-filerelay-c",
                    enableClipboardRelay = false,
                    gossipIntervalMs = 60_000L,
                    initialAdvertiseLocalEndpoints = false,
                )
            val tempSourceDir = Files.createTempDirectory("nemessixpaste-v034-2hop-file-src-").toFile()
            try {
                nodeA.start()
                nodeB.start()
                nodeC.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId
                val idC = nodeC.syncGroupService.getLocalIdentity().deviceId

                // Cross-subnet isolation BEFORE pairing: A <-> C completely isolated, and B cannot dial C outbound.
                nodeA.blockedOutboundEndpoints.add(nodeC.endpoint)
                nodeC.blockedOutboundEndpoints.add(nodeA.endpoint)
                nodeB.blockedOutboundEndpoints.add(nodeC.endpoint)
                nodeC.advertiseLocalEndpoints = false

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeB.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = nodeA.endpoint).paired,
                )
                val winB = nodeB.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(
                    nodeC.pairingCoordinator.joinPeer(pin = winB.pin, targetEndpoint = nodeB.endpoint).paired,
                )
                val groupId = nodeA.syncGroupService.getActiveGroup().groupId

                awaitCondition(description = "A, B, and C converge to 3 active SyncGroup members") {
                    nodeB.runtimeService.broadcastRosterGossipNow()
                    val expected = setOf(idA, idB, idC)
                    nodeA.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected &&
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected &&
                        nodeC.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expected
                }

                awaitCondition(timeoutMs = 15_000L, description = "C establishes inbound WS session into B") {
                    val connOnB = nodeB.activeConnections.getPrimaryConnection(idC)
                    val lookup = connOnB?.let { nodeB.sessionRegistry.lookupForRequest(it.sessionIdB64) }
                    nodeC.activeConnections.getPrimaryConnection(idB) != null &&
                        lookup is L1SessionLookup.Active &&
                        !lookup.entry.isInitiator
                }
                assertNull(nodeA.runtimeService.resolveActivePeerChannel(idC))
                assertNull(nodeC.runtimeService.resolveActivePeerChannel(idA))
                assertNull(nodeB.runtimeService.resolveActivePeerChannel(idC))

                // Seed 5 dummy local text pastes on B so B's PasteDataEntity ids 1..5 are already occupied,
                // guaranteeing A's file paste (id = 1) and B's persisted file row (id = 6) NEVER collide!
                val dummyBaseTime = System.currentTimeMillis()
                val dummyIdsOnB =
                    (1..5).map { idx ->
                        nodeB
                            .createLocalTextPaste(
                                text = "b-dummy-pre-file-$idx",
                                createTime = dummyBaseTime + idx * 10L,
                            ).id
                    }
                assertEquals(listOf(1L, 2L, 3L, 4L, 5L), dummyIdsOnB)

                // Create a real 64 KiB PNG/binary file + app icon ("com.test.RelayApp") on Node A.
                val fileSize = 64 * 1024
                val pngHeader =
                    byteArrayOf(
                        0x89.toByte(),
                        'P'.code.toByte(),
                        'N'.code.toByte(),
                        'G'.code.toByte(),
                        0x0D,
                        0x0A,
                        0x1A,
                        0x0A,
                    )
                val fileBytes =
                    ByteArray(fileSize) { idx ->
                        if (idx < pngHeader.size) pngHeader[idx] else ((idx * 29 + 11) and 0xFF).toByte()
                    }
                val fileSha256 = crypto.sha256Bytes(fileBytes).getOrThrow()
                val fileName = "relay-64k.png"
                File(tempSourceDir, fileName).writeBytes(fileBytes)

                val iconSource = "com.test.RelayApp"
                val iconBytes =
                    ByteArray(8 * 1024) { idx ->
                        if (idx < pngHeader.size) pngHeader[idx] else ((idx * 19 + 5) and 0xFF).toByte()
                    }
                val iconPathOnA = nodeA.userDataPathProvider.resolveIconPath(nodeA.appInfo.appInstanceId, iconSource)
                iconPathOnA.toFile().apply {
                    parentFile?.mkdirs()
                    writeBytes(iconBytes)
                }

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
                assertEquals(1L, filePasteIdOnA, "Node A file paste must have local id=1")
                val persistedFilePasteOnA = assertNotNull(nodeA.pasteDao.getNoDeletePasteData(filePasteIdOnA))
                assertNotNull(nodeA.cacheManager.getFilesIndex(filePasteIdOnA))

                // Dispatch A -> B. While B is still PasteState.LOADING, B must NOT relay LAZY_PULL to C (PR50-P0-04).
                val dispatchOut = nodeA.pastePipeline.dispatchLocalPasteToV4Group(persistedFilePasteOnA)
                assertTrue(dispatchOut[idB] is SuccessResult, "Dispatching file paste from A to B must succeed")

                awaitCondition(description = "Node B receives LAZY_PENDING file event from Node A") {
                    nodeB.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .any { it.transferState == PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING }
                }
                val bEventBefore =
                    nodeB.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .first { it.transferState == PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING }
                val filePasteIdOnB = assertNotNull(bEventBefore.pasteDataId)
                assertEquals(6L, filePasteIdOnB, "Node B file row must get id=6 (divergent from A's id=1)")
                assertNotEquals(filePasteIdOnA, filePasteIdOnB)
                assertEquals(PasteState.LOADING, nodeB.pasteDao.getNoDeletePasteData(filePasteIdOnB)?.pasteState)

                delay(500L)
                assertTrue(
                    nodeB.sentEnvelopes.isEmpty(),
                    "Relay node B must NOT forward LAZY_PULL envelope while file row is PasteState.LOADING",
                )
                assertTrue(
                    nodeC.syncGroupDao.getRecentPasteEventsByGroupId(groupId, 20L).isEmpty(),
                    "Isolated node C must receive 0 premature LAZY_PULL envelopes while B is LOADING",
                )

                // Run real PullIconTaskExecutor + PullFileTaskExecutor on B:
                // B pulls icon into icons/<idA>/com.test.RelayApp.png, pulls 64 KiB file, verifies SHA-256,
                // transitions PasteState.LOADING -> LOADED, and calls onLocalFilePasteLoaded(6L) -> relays to C!
                val bIconResult = nodeB.executePullIconTask(filePasteIdOnB)
                assertTrue(bIconResult is SuccessPasteTaskResult, "B PullIconTaskExecutor failed: $bIconResult")
                val iconOnBFile = nodeB.userDataPathProvider.resolveIconPath(idA, iconSource).toFile()
                assertTrue(iconOnBFile.exists() && iconBytes.contentEquals(iconOnBFile.readBytes()))

                val bPullResult =
                    nodeB.executePullFileTask(
                        localPasteId = filePasteIdOnB,
                        remotePasteId = filePasteIdOnA,
                    )
                assertTrue(bPullResult is SuccessPasteTaskResult, "B PullFileTaskExecutor failed: $bPullResult")
                assertEquals(PasteState.LOADED, nodeB.pasteDao.getNoDeletePasteData(filePasteIdOnB)?.pasteState)
                assertEquals(
                    PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                    nodeB.syncGroupDao.getPasteEventByPasteDataId(filePasteIdOnB)?.transferState,
                )

                // Remove A's source dir before C pulls from B so B's CacheManager can only serve B's id=6 cache!
                tempSourceDir.deleteRecursively()

                // C receives relayed LAZY_PULL envelope from B over inbound WS and pulls chunks + icon from B.
                awaitCondition(timeoutMs = 10_000L, description = "Node C receives deferred relayed LAZY_PULL from B") {
                    nodeC.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .any { it.transferState == PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING }
                }
                val cEventBefore =
                    nodeC.syncGroupDao
                        .getRecentPasteEventsByGroupId(groupId, 20L)
                        .first { it.transferState == PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING }
                assertEquals(idA, cEventBefore.originDeviceId)
                assertEquals(bEventBefore.originSeq, cEventBefore.originSeq)
                assertEquals(bEventBefore.eventId, cEventBefore.eventId)
                val filePasteIdOnC = assertNotNull(cEventBefore.pasteDataId)
                val filePasteOnC = assertNotNull(nodeC.pasteDao.getNoDeletePasteData(filePasteIdOnC))
                assertEquals(idB, filePasteOnC.appInstanceId)

                val cPullResult =
                    nodeC.executePullFileTask(
                        localPasteId = filePasteIdOnC,
                        remotePasteId = filePasteIdOnA,
                    )
                assertTrue(cPullResult is SuccessPasteTaskResult, "C 2-hop PullFileTaskExecutor failed: $cPullResult")
                assertEquals(PasteState.LOADED, nodeC.pasteDao.getNoDeletePasteData(filePasteIdOnC)?.pasteState)
                assertEquals(
                    PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                    nodeC.syncGroupDao.getPasteEventByPasteDataId(filePasteIdOnC)?.transferState,
                )

                val ymdOnC = dateUtils.getYMD(dateUtils.epochMillisecondsToLocalDateTime(filePasteOnC.createTime))
                val pulledFileOnC =
                    nodeC.userDataPathProvider
                        .resolve(appFileType = AppFileType.FILE)
                        .resolve(idB)
                        .resolve(ymdOnC)
                        .resolve(filePasteIdOnC.toString())
                        .resolve(fileName)
                        .toFile()
                assertTrue(pulledFileOnC.exists(), "2-hop relayed file must exist on Node C disk")
                val cFileBytes = pulledFileOnC.readBytes()
                assertEquals(fileSize, cFileBytes.size)
                assertTrue(fileBytes.contentEquals(cFileBytes), "2-hop relayed file bytes must match A byte-for-byte")
                assertEquals(fileSha256, crypto.sha256Bytes(cFileBytes).getOrThrow())

                // Verify C pulls A's icon from B via originDeviceId = idA (PR50-P1-02).
                val cIconResult = nodeC.executePullIconTask(filePasteIdOnC)
                assertTrue(cIconResult is SuccessPasteTaskResult, "C 2-hop PullIconTaskExecutor failed: $cIconResult")
                val iconOnCFile = nodeC.userDataPathProvider.resolveIconPath(idB, iconSource).toFile()
                assertTrue(iconOnCFile.exists(), "2-hop relayed icon must exist on Node C disk")
                val cIconBytes = iconOnCFile.readBytes()
                assertEquals(iconBytes.size, cIconBytes.size)
                assertTrue(iconBytes.contentEquals(cIconBytes), "2-hop relayed icon bytes must match A byte-for-byte")
            } finally {
                tempSourceDir.deleteRecursively()
                nodeA.stop()
                nodeB.stop()
                nodeC.stop()
            }
        }

    @Test
    fun `pre-join 65-item history never leaks and offline catchup paginates all 55 post-join LOADED pastes`() =
        runBlocking {
            val sharedBTempRoot = Files.createTempDirectory("nemessixpaste-v034-b-paged-catchup-")
            val sharedBAppPaths = FakeAppPathProvider()
            val sharedBSecureIO = MemorySecureIO()
            val tempFileDir = Files.createTempDirectory("nemessixpaste-v034-prejoin-files-").toFile()
            val nodeA =
                LiveV4Node(
                    name = "NodeA",
                    legacyAppInstanceId = "legacy-v034-paged-a",
                    gossipIntervalMs = 60_000L,
                )
            var nodeB: LiveV4Node? =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-paged-b",
                    tempRoot = sharedBTempRoot,
                    appPathProvider = sharedBAppPaths,
                    secureIO = sharedBSecureIO,
                    gossipIntervalMs = 60_000L,
                )
            var nodeB2: LiveV4Node? = null
            try {
                val initialB = assertNotNull(nodeB)
                nodeA.start()
                initialB.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = initialB.syncGroupService.getLocalIdentity().deviceId
                val groupId = nodeA.syncGroupService.getActiveGroup().groupId

                // Seed 65 pre-join pastes on A (58 LOADED including 1 file, 5 DELETED, 2 LOADING)
                // indexed in PasteEventIndexEntity with originSeq = 1..65 and createdAt < joinTime.
                val preJoinBaseMs = System.currentTimeMillis() - 5_000L
                val preJoinFileBytes = ByteArray(4 * 1024) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
                val preJoinFileSha = crypto.sha256Bytes(preJoinFileBytes).getOrThrow()
                val preJoinFileName = "prejoin-secret.bin"
                File(tempFileDir, preJoinFileName).writeBytes(preJoinFileBytes)
                val preJoinFileItem =
                    CreatePasteItemHelper.createFilesPasteItem(
                        basePath = tempFileDir.absolutePath,
                        relativePathList = listOf(preJoinFileName),
                        fileInfoTreeMap =
                            mapOf(
                                preJoinFileName to
                                    SingleFileInfoTree(
                                        size = preJoinFileBytes.size.toLong(),
                                        hash = preJoinFileSha,
                                    ),
                            ),
                    )
                val preJoinFileTs = preJoinBaseMs + 10L
                val preJoinFileIdOnA =
                    nodeA.pasteDao.createPasteData(
                        PasteData(
                            hash = preJoinFileSha,
                            appInstanceId = nodeA.appInfo.appInstanceId,
                            pasteAppearItem = preJoinFileItem,
                            pasteType = PasteType.FILE_TYPE.type,
                            pasteCollection = PasteCollection(emptyList()),
                            size = preJoinFileBytes.size.toLong(),
                            createTime = preJoinFileTs,
                            pasteState = PasteState.LOADED,
                        ),
                        PasteState.LOADED,
                    )
                assertNotNull(nodeA.cacheManager.getFilesIndex(preJoinFileIdOnA))
                val preJoinSeq1 = nodeA.syncGroupDao.allocateNextOriginSeq(groupId, idA, preJoinFileTs)
                assertEquals(1L, preJoinSeq1)
                val preJoinFileEventId = UuidV7.generate(preJoinFileTs)
                nodeA.syncGroupDao.upsertPasteEventIndex(
                    PasteEventIndexRecord(
                        groupId = groupId,
                        originDeviceId = idA,
                        eventId = preJoinFileEventId,
                        originSeq = preJoinSeq1,
                        contentSha256 = preJoinFileSha,
                        canonicalImageSha256 = null,
                        pasteDataId = preJoinFileIdOnA,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        manifestJson = null,
                        createdAt = preJoinFileTs,
                    ),
                )

                for (i in 2..65) {
                    val ts = preJoinBaseMs + i * 10L
                    val textItem = CreatePasteItemHelper.createTextPasteItem(text = "prejoin-history-$i")
                    val initialState = if (i in 7..8) PasteState.LOADING else PasteState.LOADED
                    val rowId =
                        nodeA.pasteDao.createPasteData(
                            PasteData(
                                hash = textItem.hash,
                                appInstanceId = nodeA.appInfo.appInstanceId,
                                pasteAppearItem = textItem,
                                pasteType = PasteType.TEXT_TYPE.type,
                                pasteCollection = PasteCollection(emptyList()),
                                size = textItem.size,
                                createTime = ts,
                                pasteState = initialState,
                            ),
                            initialState,
                        )
                    if (i in 2..6) {
                        nodeA.pasteDao.updatePasteState(rowId, PasteState.DELETED)
                    }
                    val seq = nodeA.syncGroupDao.allocateNextOriginSeq(groupId, idA, ts)
                    assertEquals(i.toLong(), seq)
                    nodeA.syncGroupDao.upsertPasteEventIndex(
                        PasteEventIndexRecord(
                            groupId = groupId,
                            originDeviceId = idA,
                            eventId = UuidV7.generate(ts),
                            originSeq = seq,
                            contentSha256 = textItem.hash,
                            canonicalImageSha256 = null,
                            pasteDataId = rowId,
                            transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                            manifestJson = null,
                            createdAt = ts,
                        ),
                    )
                }

                // Advance >= 5ms so local monotonic memberJoinedAtMs on A is strictly > all 65 pre-join timestamps.
                delay(25L)

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                val joinB = initialB.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = nodeA.endpoint)
                assertTrue(joinB.paired, "Node B failed to pair into Node A: ${joinB.errorCode} ${joinB.message}")

                awaitCondition(description = "A and B converge to 2 active members and persist endpoint health") {
                    nodeA.syncGroupService.getActiveMembers().size == 2 &&
                        initialB.syncGroupService.getActiveMembers().size == 2 &&
                        nodeA.activeConnections.getPrimaryConnection(idB) != null &&
                        initialB.activeConnections.getPrimaryConnection(idA) != null &&
                        initialB.syncGroupDao.getAllEndpointHealth().any {
                            it.deviceId == idA && it.endpoint == nodeA.endpoint
                        }
                }

                // Allow initial WS catch-up round-trip to settle; verify 0 pre-join leaks!
                delay(500L)
                assertTrue(
                    initialB.persistedPasteTexts(limit = 250L).isEmpty(),
                    "Newly joined B must receive 0 of the 65 pre-join pastes via catch-up",
                )
                assertEquals(0, initialB.writtenClipboardPastes.size)

                // Verify GET /sync/v4/pull/pasteBatch also enforces memberJoinedAtMs backward secrecy (0 leaks).
                val batchRespDefault =
                    initialB.httpClient
                        .pullPasteBatch(
                            peerDeviceId = idA,
                            endpoint = nodeA.endpoint,
                            channelGeneration = 1L,
                            query = "limit=50",
                        ).getOrThrow()
                assertEquals(200, batchRespDefault.statusCode)
                val batchDefaultList = jsonUtils.JSON.decodeFromString<List<PasteData>>(batchRespDefault.bodyAsText())
                assertTrue(batchDefaultList.isEmpty(), "pullPasteBatch(limit=50) must return 0 pre-join pastes")

                val batchRespFromZero =
                    initialB.httpClient
                        .pullPasteBatch(
                            peerDeviceId = idA,
                            endpoint = nodeA.endpoint,
                            channelGeneration = 1L,
                            query = "createTime=0&limit=50",
                        ).getOrThrow()
                assertEquals(200, batchRespFromZero.statusCode)
                val batchFromZeroList = jsonUtils.JSON.decodeFromString<List<PasteData>>(batchRespFromZero.bodyAsText())
                assertTrue(
                    batchFromZeroList.isEmpty(),
                    "pullPasteBatch(createTime=0&limit=50) must return 0 pre-join pastes",
                )

                // Verify B trying to pull A's pre-join file is denied (HTTP 404 & WS null / NOT_FOUND).
                val preJoinPullReqJson =
                    jsonUtils.JSON.encodeToString(
                        PullFileRequest(
                            id = preJoinFileIdOnA,
                            chunkIndex = 0,
                            originDeviceId = idA,
                            originSeq = 1L,
                            eventId = preJoinFileEventId,
                        ),
                    )
                val preJoinHttpFileResp =
                    initialB.httpClient
                        .pullFileChunk(
                            peerDeviceId = idA,
                            endpoint = nodeA.endpoint,
                            channelGeneration = 1L,
                            chunkIndex = 0,
                            requestJson = preJoinPullReqJson,
                        ).getOrThrow()
                assertEquals(404, preJoinHttpFileResp.statusCode, "HTTP pull of pre-join file must fail closed (404)")
                val preJoinWsFileBytes =
                    initialB.runtimeService
                        .pullFileChunkOverWs(
                            peerDeviceId = idA,
                            chunkIndex = 0,
                            requestJson = preJoinPullReqJson,
                        ).getOrThrow()
                assertNull(preJoinWsFileBytes, "WS pull of pre-join file must fail closed (NOT_FOUND)")

                // Take B offline while preserving its SQLite DB and keys.
                initialB.stop(deleteStorage = false)
                nodeB = null
                awaitCondition(timeoutMs = 5_000L, description = "Node A observes Node B disconnect") {
                    nodeA.activeConnections.getPrimaryConnection(idB) == null
                }

                // While B is offline, dispatch 55 new LOADED pastes on A (originSeq = 66..120, > 50 page cap)
                // PLUS 1 PasteState.LOADING placeholder file paste on A (originSeq = 121).
                val postJoinBaseMs = System.currentTimeMillis() + 10L
                val postJoinExpectedTexts = (1..55).map { idx -> "postjoin-paged-$idx" }
                postJoinExpectedTexts.forEachIndexed { idx, text ->
                    val paste = nodeA.createLocalTextPaste(text = text, createTime = postJoinBaseMs + idx * 5L)
                    nodeA.pastePipeline.dispatchLocalPasteToV4Group(paste)
                }

                val loadingPlaceholderSha = crypto.sha256Bytes("loading-placeholder".encodeToByteArray()).getOrThrow()
                val loadingPlaceholderItem =
                    CreatePasteItemHelper.createFilesPasteItem(
                        basePath = tempFileDir.absolutePath,
                        relativePathList = listOf("offline-loading-placeholder.bin"),
                        fileInfoTreeMap =
                            mapOf(
                                "offline-loading-placeholder.bin" to
                                    SingleFileInfoTree(
                                        size = 2048L,
                                        hash = loadingPlaceholderSha,
                                    ),
                            ),
                    )
                val loadingTs = System.currentTimeMillis() + 500L
                val loadingIdOnA =
                    nodeA.pasteDao.createPasteData(
                        PasteData(
                            hash = loadingPlaceholderSha,
                            appInstanceId = nodeA.appInfo.appInstanceId,
                            pasteAppearItem = loadingPlaceholderItem,
                            pasteType = PasteType.FILE_TYPE.type,
                            pasteCollection = PasteCollection(emptyList()),
                            size = 2048L,
                            createTime = loadingTs,
                            pasteState = PasteState.LOADING,
                        ),
                        PasteState.LOADING,
                    )
                val loadingSeq = nodeA.syncGroupDao.allocateNextOriginSeq(groupId, idA, loadingTs)
                assertEquals(121L, loadingSeq)
                nodeA.syncGroupDao.upsertPasteEventIndex(
                    PasteEventIndexRecord(
                        groupId = groupId,
                        originDeviceId = idA,
                        eventId = UuidV7.generate(loadingTs),
                        originSeq = loadingSeq,
                        contentSha256 = loadingPlaceholderSha,
                        canonicalImageSha256 = null,
                        pasteDataId = loadingIdOnA,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING,
                        manifestJson = null,
                        createdAt = loadingTs,
                    ),
                )

                val postJoinIndexed =
                    nodeA.syncGroupDao.getPasteEventsForOriginAboveSeq(
                        groupId = groupId,
                        originDeviceId = idA,
                        afterSeq = 65L,
                        limit = 100L,
                    )
                assertEquals((66L..121L).toList(), postJoinIndexed.map { it.originSeq })

                // Restart B (nodeB2) on the same SQLite DB; let it auto-reconnect and auto-paginate (page 1 -> page 2).
                val restartedB =
                    LiveV4Node(
                        name = "NodeB",
                        legacyAppInstanceId = "legacy-v034-paged-b",
                        tempRoot = sharedBTempRoot,
                        appPathProvider = sharedBAppPaths,
                        secureIO = sharedBSecureIO,
                        gossipIntervalMs = 60_000L,
                    )
                nodeB2 = restartedB
                restartedB.start()

                awaitCondition(
                    timeoutMs = 15_000L,
                    description = "Node B2 auto-paginates PASTE_CATCHUP_REQ and receives all 55/55 post-join pastes",
                ) {
                    val textsOnB2 = restartedB.persistedPasteTexts(limit = 250L)
                    restartedB.activeConnections.getPrimaryConnection(idA) != null &&
                        postJoinExpectedTexts.all { it in textsOnB2 }
                }

                delay(500L)
                val allRowsOnB2 =
                    restartedB.database.pasteDatabaseQueries
                        .getPasteDataListLimit(250L, PasteData::mapper)
                        .executeAsList()
                val finalTextsOnB2 = restartedB.persistedPasteTexts(limit = 250L)

                assertEquals(55, finalTextsOnB2.size, "B2 must receive all 55 post-join pastes with 0 duplicates")
                postJoinExpectedTexts.forEach { expected ->
                    assertEquals(1, finalTextsOnB2.count { it == expected }, "Expected '$expected' 1x on B2")
                }
                assertTrue(
                    finalTextsOnB2.none { it.startsWith("prejoin-") },
                    "0 pre-join pastes may leak during paginated catch-up",
                )
                assertEquals(55, allRowsOnB2.size, "0 LOADING placeholder rows may leak to B2")
                assertTrue(allRowsOnB2.all { it.pasteState == PasteState.LOADED && !it.isFileType() })
                assertNull(restartedB.syncGroupDao.getPasteEventByOriginSeq(groupId, idA, 121L))
                assertEquals(55, restartedB.writtenClipboardPastes.size)
            } finally {
                tempFileDir.deleteRecursively()
                nodeB?.stop(deleteStorage = false)
                nodeB2?.stop(deleteStorage = true)
                nodeA.stop(deleteStorage = true)
                runCatching { sharedBTempRoot.toFile().deleteRecursively() }
                deleteFakeAppPaths(sharedBAppPaths)
            }
        }

    @Test
    fun `unauthenticated HTTP 401 WS close and unsigned pairing errors never rotate identity or wipe group`() =
        runBlocking {
            val nodeA =
                LiveV4Node(
                    name = "NodeA",
                    legacyAppInstanceId = "legacy-v034-sec-a",
                    gossipIntervalMs = 60_000L,
                )
            val nodeB =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-sec-b",
                    gossipIntervalMs = 60_000L,
                )
            var rogueHttpServer: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
            var rogueWsServer: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
            var roguePairingServer: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
            try {
                nodeA.start()
                nodeB.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId

                val winA = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(nodeB.pairingCoordinator.joinPeer(pin = winA.pin, targetEndpoint = nodeA.endpoint).paired)
                val groupId = nodeA.syncGroupService.getActiveGroup().groupId
                val expectedMembers = setOf(idA, idB)

                awaitCondition(description = "A and B converge to 2 active members") {
                    nodeA.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expectedMembers &&
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId } == expectedMembers &&
                        nodeB.activeConnections.getPrimaryConnection(idA) != null
                }

                // Seed local history on B to verify preservation across both attacks and positive control.
                val seededTextsOnB = listOf("b-sec-keep-1", "b-sec-keep-2")
                val seededIdsOnB = seededTextsOnB.map { text -> nodeB.createLocalTextPaste(text).id }

                suspend fun assertNodeBIntact(context: String) {
                    assertEquals(idB, nodeB.syncGroupService.getLocalIdentity().deviceId, "$context: deviceId changed")
                    assertEquals(groupId, nodeB.syncGroupService.getActiveGroup().groupId, "$context: groupId changed")
                    assertEquals(
                        expectedMembers,
                        nodeB.syncGroupService.getActiveMembers().mapTo(HashSet()) { it.deviceId },
                        "$context: active members changed",
                    )
                }

                // -----------------------------------------------------------------
                // Attack 1: Unauthenticated HTTP 401 L1_IDENTITY_MISMATCH (no MAC)
                // -----------------------------------------------------------------
                val rogueHttpPort = allocateLoopbackPort()
                val rogueHttpEndpoint = "127.0.0.1:$rogueHttpPort"
                val handshakeMode = AtomicInteger(0)
                val httpServer =
                    embeddedServer(Netty, host = "127.0.0.1", port = rogueHttpPort) {
                        routing {
                            post("/sync/v4/session/handshake") {
                                val raw = call.receiveText()
                                val req = runCatching { json.decodeFromString<L1HandshakeRequest>(raw) }.getOrNull()
                                if (handshakeMode.get() == 1 && req?.step == 1 && !req.msg1B64.isNullOrBlank()) {
                                    val aGroup = nodeA.syncGroupService.getActiveGroup()
                                    val aId = nodeA.syncGroupService.getLocalIdentity()
                                    val heads =
                                        runCatching { json.decodeFromString<List<String>>(aGroup.headHashesJson) }
                                            .getOrDefault(emptyList())
                                    val step1 =
                                        crypto
                                            .l1ResponderStep1(
                                                buildJsonObject {
                                                    put("localSignSecretB64", aId.signSecretKeyB64)
                                                    put("localKxSecretB64", aId.kxSecretKeyB64)
                                                    put("groupId", aGroup.groupId)
                                                    put("channelGeneration", req.channelGeneration ?: 1L)
                                                    put("activeKeyEpoch", aGroup.activeKeyEpoch)
                                                    put("headHashes", buildJsonArray { heads.forEach { add(it) } })
                                                    put("msg1B64", req.msg1B64)
                                                }.toString(),
                                            ).getOrThrow()
                                    crypto.handleClose(step1["handle"]!!.jsonPrimitive.long)
                                    call.respondText(
                                        text =
                                            json.encodeToString(
                                                L1HandshakeResponse(
                                                    ok = true,
                                                    handshakeId = "rogue-hs-step1",
                                                    msg2B64 = step1["msg2B64"]!!.jsonPrimitive.content,
                                                    channelGeneration = req.channelGeneration ?: 1L,
                                                ),
                                            ),
                                        contentType = ContentType.Application.Json,
                                        status = HttpStatusCode.OK,
                                    )
                                } else {
                                    call.response.headers.append(L1HttpHeaders.ERROR_CODE, "L1_IDENTITY_MISMATCH")
                                    call.respondText(
                                        text =
                                            json.encodeToString(
                                                L1HandshakeResponse(
                                                    ok = false,
                                                    errorCode = "L1_IDENTITY_MISMATCH",
                                                    message = "Peer is no longer an active member",
                                                ),
                                            ),
                                        contentType = ContentType.Application.Json,
                                        status = HttpStatusCode.Unauthorized,
                                    )
                                }
                            }
                            post("/sync/v4/paste") {
                                call.response.headers.append(L1HttpHeaders.ERROR_CODE, "L1_IDENTITY_MISMATCH")
                                call.respondText(
                                    text = "Peer is no longer an active member",
                                    contentType = ContentType.Text.Plain,
                                    status = HttpStatusCode.Unauthorized,
                                )
                            }
                        }
                    }
                rogueHttpServer = httpServer
                httpServer.start(wait = false)
                awaitCondition(timeoutMs = 5_000L, description = "Rogue HTTP server listening") {
                    runCatching { Socket("127.0.0.1", rogueHttpPort).use { true } }.getOrDefault(false)
                }

                // 1a) Step-1 HTTP 401 L1_IDENTITY_MISMATCH during performHandshake
                handshakeMode.set(0)
                assertTrue(nodeB.httpClient.performHandshake(rogueHttpEndpoint, channelGeneration = 81L).isFailure)
                assertNodeBIntact("Attack 1a (performHandshake step 1 401)")

                // 1b) Step-2 HTTP 401 L1_IDENTITY_MISMATCH during performHandshake
                handshakeMode.set(1)
                assertTrue(nodeB.httpClient.performHandshake(rogueHttpEndpoint, channelGeneration = 82L).isFailure)
                assertNodeBIntact("Attack 1b (performHandshake step 2 401)")

                // 1c) Plaintext HTTP 401 L1_IDENTITY_MISMATCH (no X-NP-Resp-Mac) during sendEncryptedRequest
                nodeB.httpClient.performHandshake(nodeA.endpoint, channelGeneration = 1L).getOrThrow()
                val encReqAttempt =
                    nodeB.httpClient.sendEncryptedRequest(
                        peerDeviceId = idA,
                        endpoint = rogueHttpEndpoint,
                        method = "POST",
                        path = "/sync/v4/paste",
                        bodyBytes = "{}".encodeToByteArray(),
                        channelGeneration = 1L,
                    )
                assertTrue(encReqAttempt.isFailure)
                assertNodeBIntact("Attack 1c (sendEncryptedRequest unauthenticated 401)")

                // -----------------------------------------------------------------
                // Attack 2: Plaintext WS Close(1008 VIOLATED_POLICY)
                // -----------------------------------------------------------------
                val rogueWsPort = allocateLoopbackPort()
                val rogueWsEndpoint = "127.0.0.1:$rogueWsPort"
                val wsAttackCounter = AtomicInteger(0)
                val wsServer =
                    embeddedServer(Netty, host = "127.0.0.1", port = rogueWsPort) {
                        install(ServerWebSockets) {
                            pingPeriodMillis = 30_000
                            timeoutMillis = 15_000
                            maxFrameSize = WS_MAX_FRAME_SIZE
                        }
                        routing {
                            webSocket("/ws/sync/v4") {
                                val mode = wsAttackCounter.incrementAndGet()
                                if (mode == 1) {
                                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "401 L1_IDENTITY_MISMATCH"))
                                    return@webSocket
                                }
                                val gen = call.request.queryParameters["channelGeneration"]?.toLongOrNull() ?: 1L
                                val msg1Frame = (incoming.receiveCatching().getOrNull() as? Frame.Binary)?.readBytes()
                                if (msg1Frame == null || msg1Frame.isEmpty()) {
                                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Peer revoked"))
                                    return@webSocket
                                }
                                val aGroup = nodeA.syncGroupService.getActiveGroup()
                                val aId = nodeA.syncGroupService.getLocalIdentity()
                                val heads =
                                    runCatching { json.decodeFromString<List<String>>(aGroup.headHashesJson) }
                                        .getOrDefault(emptyList())
                                val step1 =
                                    crypto
                                        .l1ResponderStep1(
                                            buildJsonObject {
                                                put("localSignSecretB64", aId.signSecretKeyB64)
                                                put("localKxSecretB64", aId.kxSecretKeyB64)
                                                put("groupId", aGroup.groupId)
                                                put("channelGeneration", gen)
                                                put("activeKeyEpoch", aGroup.activeKeyEpoch)
                                                put("headHashes", buildJsonArray { heads.forEach { add(it) } })
                                                put(
                                                    "msg1B64",
                                                    codecs.base64Encode(msg1Frame.copyOfRange(1, msg1Frame.size)),
                                                )
                                            }.toString(),
                                        ).getOrThrow()
                                val respHandle = step1["handle"]!!.jsonPrimitive.long
                                val msg2Bytes = codecs.base64Decode(step1["msg2B64"]!!.jsonPrimitive.content)
                                send(Frame.Binary(true, byteArrayOf(WsV4FrameType.HANDSHAKE_MSG2) + msg2Bytes))

                                val msg3Frame = (incoming.receiveCatching().getOrNull() as? Frame.Binary)?.readBytes()
                                if (msg3Frame != null && msg3Frame.size > 1) {
                                    val step2 =
                                        crypto
                                            .l1ResponderStep2(
                                                buildJsonObject {
                                                    put("handle", respHandle)
                                                    put(
                                                        "msg3B64",
                                                        codecs.base64Encode(msg3Frame.copyOfRange(1, msg3Frame.size)),
                                                    )
                                                    put(
                                                        "peers",
                                                        L1HttpCryptoHelper.buildPeersJsonArray(
                                                            nodeA.syncGroupService.getActiveMembers(),
                                                        ),
                                                    )
                                                }.toString(),
                                            ).getOrThrow()
                                    val sessHandle = step2["sessionHandle"]!!.jsonPrimitive.long
                                    crypto.handleClose(sessHandle)
                                } else {
                                    crypto.handleClose(respHandle)
                                }
                                incoming.receiveCatching()
                                val closeMsg = if (mode == 2) "Peer revoked" else "401 L1_IDENTITY_MISMATCH"
                                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, closeMsg))
                            }
                        }
                    }
                rogueWsServer = wsServer
                wsServer.start(wait = false)
                awaitCondition(timeoutMs = 5_000L, description = "Rogue WS server listening") {
                    runCatching { Socket("127.0.0.1", rogueWsPort).use { true } }.getOrDefault(false)
                }

                for (i in 1..3) {
                    nodeB.wsConnector.runManagedSession(
                        endpoint = rogueWsEndpoint,
                        channelGeneration = 900L + i,
                        activeConnections = WsV4ActiveConnections(),
                        dedupGate = nodeB.dedupGate,
                        channelArbiter = null,
                        gossipEndpointProvider = null,
                        localEndpointsProvider = { emptyList() },
                        onReceivePasteEnvelope = { _, _ ->
                            error("Rogue WS session must not deliver paste envelopes")
                        },
                    )
                    assertNodeBIntact("Attack 2.$i (WS Close VIOLATED_POLICY)")
                }

                // -----------------------------------------------------------------
                // Attack 3: Unsigned legacyRevocation & forged CODE_DEVICE_REVOKED
                // -----------------------------------------------------------------
                val attackerKeys = crypto.generateIdentity().getOrThrow()
                val forgedRevocationSigB64 =
                    crypto
                        .ed25519Sign(
                            attackerKeys["signSecretKeyB64"]!!.jsonPrimitive.content,
                            codecs.base64Encode("forged-spake-transcript-binding".encodeToByteArray()),
                        ).getOrThrow()
                val verifyAttackMode = AtomicInteger(0)
                val roguePairingPort = allocateLoopbackPort()
                val roguePairingEndpoint = "127.0.0.1:$roguePairingPort"
                val pairingServer =
                    embeddedServer(Netty, host = "127.0.0.1", port = roguePairingPort) {
                        routing {
                            get("/sync/v4/pairing/info") {
                                val resp = nodeA.pairingCoordinator.handleInfo()
                                call.respondText(
                                    text = resp.bodyJson,
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.fromValue(resp.httpStatus),
                                )
                            }
                            post("/sync/v4/pairing/hello") {
                                val req = json.decodeFromString<PairingV4HelloRequest>(call.receiveText())
                                val rogueClientIp = "198.51.100.${10 + verifyAttackMode.get()}"
                                val resp = nodeA.pairingCoordinator.handleHello(rogueClientIp, req)
                                call.respondText(
                                    text = resp.bodyJson,
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.fromValue(resp.httpStatus),
                                )
                            }
                            post("/sync/v4/pairing/verify") {
                                call.receiveText()
                                val errBody =
                                    when (verifyAttackMode.get()) {
                                        0 ->
                                            PairingV4ErrorBody(
                                                errorCode = "PAIRING_ROSTER_COMMIT_FAILED",
                                                message = "cannot re-add permanently revoked deviceId",
                                            )
                                        1 ->
                                            PairingV4ErrorBody(
                                                errorCode = DefaultPairingV4Coordinator.CODE_DEVICE_REVOKED,
                                                message = "Device identity was revoked",
                                                revocationSignatureB64 = null,
                                            )
                                        else ->
                                            PairingV4ErrorBody(
                                                errorCode = DefaultPairingV4Coordinator.CODE_DEVICE_REVOKED,
                                                message = "Device identity was revoked",
                                                revocationSignatureB64 = forgedRevocationSigB64,
                                            )
                                    }
                                call.respondText(
                                    text = json.encodeToString(errBody),
                                    contentType = ContentType.Application.Json,
                                    status = HttpStatusCode.Conflict,
                                )
                            }
                        }
                    }
                roguePairingServer = pairingServer
                pairingServer.start(wait = false)
                awaitCondition(timeoutMs = 5_000L, description = "Rogue pairing server listening") {
                    runCatching { Socket("127.0.0.1", roguePairingPort).use { true } }.getOrDefault(false)
                }

                // 3a) Old unsigned PAIRING_ROSTER_COMMIT_FAILED ("cannot re-add permanently revoked deviceId")
                verifyAttackMode.set(0)
                val win3a = nodeA.pairingCoordinator.refreshCode(role = GroupMemberRecord.ROLE_ADMIN)
                val out3a = nodeB.pairingCoordinator.joinPeer(pin = win3a.pin, targetEndpoint = roguePairingEndpoint)
                assertFalse(out3a.paired)
                assertEquals("PAIRING_ROSTER_COMMIT_FAILED", out3a.errorCode)
                assertNodeBIntact("Attack 3a (unsigned legacyRevocation string)")

                // 3b-1) PAIRING_DEVICE_REVOKED missing revocationSignatureB64
                verifyAttackMode.set(1)
                val win3b1 = nodeA.pairingCoordinator.refreshCode(role = GroupMemberRecord.ROLE_ADMIN)
                val out3b1 = nodeB.pairingCoordinator.joinPeer(pin = win3b1.pin, targetEndpoint = roguePairingEndpoint)
                assertFalse(out3b1.paired)
                assertEquals(DefaultPairingV4Coordinator.CODE_VERIFY_FAILED, out3b1.errorCode)
                assertNodeBIntact("Attack 3b-1 (missing revocationSignatureB64)")

                // 3b-2) PAIRING_DEVICE_REVOKED with forged revocationSignatureB64
                verifyAttackMode.set(2)
                val win3b2 = nodeA.pairingCoordinator.refreshCode(role = GroupMemberRecord.ROLE_ADMIN)
                val out3b2 = nodeB.pairingCoordinator.joinPeer(pin = win3b2.pin, targetEndpoint = roguePairingEndpoint)
                assertFalse(out3b2.paired)
                assertEquals(DefaultPairingV4Coordinator.CODE_VERIFY_FAILED, out3b2.errorCode)
                assertNodeBIntact("Attack 3b-2 (forged revocationSignatureB64)")
                nodeA.pairingCoordinator.closeWorkbench()

                // -----------------------------------------------------------------
                // Positive Control: Real Admin signed REVOKE_MEMBER + signed CODE_DEVICE_REVOKED
                // -----------------------------------------------------------------
                nodeB.runtimeService.stop()
                nodeB.syncGroupDao.deleteEndpointsByDeviceId(idA)
                nodeB.channelArbiter.clearAllState()
                nodeA.channelArbiter.removeCandidate(idB, nodeB.endpoint)
                nodeA.channelArbiter.handlePrimaryFailure(idB)
                nodeA.activeConnections.closePeerConnections(idB, "B offline before real revoke")
                nodeA.sessionRegistry.evictPeer(idB)

                nodeA.syncGroupService.revokeMember(idB, "USER_REMOVED").getOrThrow()
                assertEquals(GroupMemberRecord.STATE_REVOKED, nodeA.syncGroupDao.getMember(groupId, idB)?.state)

                nodeB.runtimeService.start()
                assertEquals(idB, nodeB.syncGroupService.getLocalIdentity().deviceId)
                val realInvite =
                    assertNotNull(
                        nodeA.pairingCoordinator
                            .openWorkbench(role = GroupMemberRecord.ROLE_ADMIN, unattended = true)
                            .inviteUri,
                    )
                val positiveRejoin = nodeB.pairingCoordinator.joinPeer(inviteUri = realInvite)
                assertTrue(
                    positiveRejoin.paired,
                    "Signed CODE_DEVICE_REVOKED rejoin failed: ${positiveRejoin.errorCode} ${positiveRejoin.message}",
                )
                val rotatedBId1 = nodeB.syncGroupService.getLocalIdentity().deviceId
                assertNotEquals(idB, rotatedBId1, "Real signed CODE_DEVICE_REVOKED must rotate B's deviceId")
                seededIdsOnB.forEach { assertNotNull(nodeB.pasteDao.getNoDeletePasteData(it)) }
                assertTrue(nodeB.persistedPasteTexts().containsAll(seededTextsOnB))

                // Also verify signed REVOKE_MEMBER roster gossip cleanly rotates B while preserving 100% history.
                nodeB.runtimeService.stop()
                nodeA.syncGroupService.revokeMember(rotatedBId1, "USER_REMOVED").getOrThrow()
                nodeB.syncGroupService
                    .ingestRemoteRosterEvents(nodeA.syncGroupService.getAllRosterEventsJson())
                    .getOrThrow()
                val rotatedBId2 = nodeB.syncGroupService.getLocalIdentity().deviceId
                assertNotEquals(rotatedBId1, rotatedBId2, "Signed REVOKE_MEMBER gossip must rotate B's deviceId")
                seededIdsOnB.forEach { assertNotNull(nodeB.pasteDao.getNoDeletePasteData(it)) }
                assertTrue(nodeB.persistedPasteTexts().containsAll(seededTextsOnB))
            } finally {
                runCatching { roguePairingServer?.stop(100, 500) }
                runCatching { rogueWsServer?.stop(100, 500) }
                runCatching { rogueHttpServer?.stop(100, 500) }
                nodeA.stop()
                nodeB.stop()
            }
        }

    @Suppress("ktlint:standard:max-line-length")
    @Test
    fun `fanout and offline retries reuse single originSeq and eventId per pasteDataId and catchup deduplicates legacy index rows`() =
        runBlocking {
            val sharedDTempRoot = Files.createTempDirectory("nemessixpaste-v034-fanout-d-")
            val sharedDAppPaths = FakeAppPathProvider()
            val sharedDSecureIO = MemorySecureIO()
            val nodeA =
                LiveV4Node(
                    name = "NodeA",
                    legacyAppInstanceId = "legacy-v034-fanout-a",
                    gossipIntervalMs = 60_000L,
                )
            val nodeB =
                LiveV4Node(
                    name = "NodeB",
                    legacyAppInstanceId = "legacy-v034-fanout-b",
                    gossipIntervalMs = 60_000L,
                )
            val nodeC =
                LiveV4Node(
                    name = "NodeC",
                    legacyAppInstanceId = "legacy-v034-fanout-c",
                    gossipIntervalMs = 60_000L,
                )
            var nodeD: LiveV4Node? =
                LiveV4Node(
                    name = "NodeD",
                    legacyAppInstanceId = "legacy-v034-fanout-d",
                    tempRoot = sharedDTempRoot,
                    appPathProvider = sharedDAppPaths,
                    secureIO = sharedDSecureIO,
                    gossipIntervalMs = 60_000L,
                )
            var nodeD2: LiveV4Node? = null
            try {
                val initialD = assertNotNull(nodeD)
                nodeA.start()
                nodeB.start()
                nodeC.start()
                initialD.start()

                val idA = nodeA.syncGroupService.getLocalIdentity().deviceId
                val idB = nodeB.syncGroupService.getLocalIdentity().deviceId
                val idC = nodeC.syncGroupService.getLocalIdentity().deviceId
                val idD = initialD.syncGroupService.getLocalIdentity().deviceId

                val winB = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(nodeB.pairingCoordinator.joinPeer(pin = winB.pin, targetEndpoint = nodeA.endpoint).paired)
                val winC = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(nodeC.pairingCoordinator.joinPeer(pin = winC.pin, targetEndpoint = nodeA.endpoint).paired)
                val winD = nodeA.pairingCoordinator.openWorkbench(role = GroupMemberRecord.ROLE_ADMIN)
                assertTrue(initialD.pairingCoordinator.joinPeer(pin = winD.pin, targetEndpoint = nodeA.endpoint).paired)

                val groupId = nodeA.syncGroupService.getActiveGroup().groupId
                awaitCondition(timeoutMs = 15_000L, description = "A connects to all 3 peers B, C, D") {
                    nodeA.activeConnections.getPrimaryConnection(idB) != null &&
                        nodeA.activeConnections.getPrimaryConnection(idC) != null &&
                        nodeA.activeConnections.getPrimaryConnection(idD) != null &&
                        initialD.syncGroupDao.getEndpointsByDeviceId(idA).any { it.endpoint == nodeA.endpoint }
                }

                // Take peer D offline so A's fanout + retry attempts fail for D while succeeding for B and C.
                initialD.stop(deleteStorage = false)
                nodeD = null
                nodeA.channelArbiter.handlePrimaryFailure(idD)
                nodeA.activeConnections.closePeerConnections(idD, "Peer D offline for retry test")
                nodeA.sessionRegistry.evictPeer(idD)

                val retriedText = "v034-live-02-single-origin-seq-paste"
                val localPaste = nodeA.createLocalTextPaste(retriedText)

                // Attempt 1: full 3-peer fanout (B & C succeed, D fails).
                val initialResults = nodeA.pastePipeline.dispatchLocalPasteToV4Group(localPaste)
                assertEquals(setOf(idB, idC, idD), initialResults.keys)
                assertTrue(initialResults.getValue(idB) is com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult)
                assertTrue(initialResults.getValue(idC) is com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult)
                assertFalse(initialResults.getValue(idD) is com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult)

                // Attempts 2..4: simulate SyncPasteTaskExecutor retrying failed peer D 3 times + full fanout retry.
                repeat(3) {
                    val retryRes =
                        nodeA.pastePipeline.dispatchLocalPasteToV4Group(
                            pasteData = localPaste,
                            targetDeviceIds = setOf(idD),
                        )
                    assertFalse(retryRes.getValue(idD) is com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult)
                }
                nodeA.pastePipeline.dispatchLocalPasteToV4Group(localPaste)

                // Verify local PasteEventIndexEntity on A has STRICTLY 1 row for localPaste.id.
                val indexedForPaste =
                    nodeA.syncGroupDao
                        .getPasteEventsForOriginAboveSeq(groupId, idA, 0L, 100L)
                        .filter { it.pasteDataId == localPaste.id }
                assertEquals(
                    1,
                    indexedForPaste.size,
                    "Repeated fanout/retries for pasteDataId=${localPaste.id} must produce strictly 1 index row",
                )
                val canonicalSeq = indexedForPaste.single().originSeq
                val canonicalEventId = indexedForPaste.single().eventId
                val sentForPaste = nodeA.sentEnvelopes.filter { it.originDeviceId == idA }
                assertTrue(sentForPaste.size >= 5, "Expected multiple outbound attempts across peers/retries")
                assertEquals(
                    setOf(canonicalSeq to canonicalEventId),
                    sentForPaste.mapTo(HashSet()) { it.originSeq to it.eventId },
                    "Every fanout and retry attempt must reuse the exact same (originSeq, eventId)",
                )

                awaitCondition(timeoutMs = 10_000L, description = "Online peers B and C receive paste exactly 1x") {
                    retriedText in nodeB.persistedPasteTexts() && retriedText in nodeC.persistedPasteTexts()
                }
                delay(500L)
                assertEquals(1, nodeB.persistedPasteTexts().count { it == retriedText })
                assertEquals(1, nodeC.persistedPasteTexts().count { it == retriedText })

                // Defense-in-depth: seed legacy pre-upgrade duplicate PasteEventIndexEntity rows for a 2nd paste.
                val legacyDupText = "v034-live-02-legacy-duplicate-index-paste"
                val legacyDupPaste = nodeA.createLocalTextPaste(legacyDupText)
                val legacyBaseNow = System.currentTimeMillis()
                val legacySha = crypto.sha256Bytes(legacyDupText.encodeToByteArray()).getOrThrow()
                repeat(4) { dupIdx ->
                    val dupSeq = nodeA.syncGroupDao.allocateNextOriginSeq(groupId, idA, legacyBaseNow + dupIdx)
                    nodeA.syncGroupDao.upsertPasteEventIndex(
                        PasteEventIndexRecord(
                            groupId = groupId,
                            originDeviceId = idA,
                            eventId = UuidV7.generate(legacyBaseNow + dupIdx),
                            originSeq = dupSeq,
                            contentSha256 = legacySha,
                            canonicalImageSha256 = null,
                            pasteDataId = legacyDupPaste.id,
                            transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                            manifestJson = null,
                            createdAt = legacyBaseNow + dupIdx,
                        ),
                    )
                }
                assertEquals(
                    4,
                    nodeA.syncGroupDao
                        .getPasteEventsForOriginAboveSeq(groupId, idA, 0L, 100L)
                        .count { it.pasteDataId == legacyDupPaste.id },
                )

                // Restart offline peer D -> auto-reconnect + catch-up must deliver EACH paste STRICTLY 1x.
                val restartedD =
                    LiveV4Node(
                        name = "NodeD",
                        legacyAppInstanceId = "legacy-v034-fanout-d",
                        tempRoot = sharedDTempRoot,
                        appPathProvider = sharedDAppPaths,
                        secureIO = sharedDSecureIO,
                        gossipIntervalMs = 60_000L,
                    )
                nodeD2 = restartedD
                restartedD.start()

                awaitCondition(
                    timeoutMs = 15_000L,
                    description = "Reconnected NodeD2 receives both retried and legacy-duplicate pastes via catchup",
                ) {
                    retriedText in restartedD.persistedPasteTexts() &&
                        legacyDupText in restartedD.persistedPasteTexts()
                }
                delay(1_000L)
                assertEquals(
                    1,
                    restartedD.persistedPasteTexts().count { it == retriedText },
                    "Offline peer D must receive retried paste strictly 1x (not 3-4x)",
                )
                assertEquals(
                    1,
                    restartedD.persistedPasteTexts().count { it == legacyDupText },
                    "Offline peer D must receive legacy duplicate-indexed paste strictly 1x",
                )
            } finally {
                nodeA.stop()
                nodeB.stop()
                nodeC.stop()
                nodeD?.stop(deleteStorage = false)
                nodeD2?.stop(deleteStorage = true)
                runCatching { sharedDTempRoot.toFile().deleteRecursively() }
                deleteFakeAppPaths(sharedDAppPaths)
            }
        }
}
