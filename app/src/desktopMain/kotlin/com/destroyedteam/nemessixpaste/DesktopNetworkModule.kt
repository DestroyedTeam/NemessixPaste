package com.destroyedteam.nemessixpaste

import com.destroyedteam.nemessixpaste.app.AppEnv
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.cli.CliEndpointFile
import com.destroyedteam.nemessixpaste.cli.CliMessageDto
import com.destroyedteam.nemessixpaste.cli.CliPairingService
import com.destroyedteam.nemessixpaste.cli.CliServer
import com.destroyedteam.nemessixpaste.cli.CliSyncGroupV4Service
import com.destroyedteam.nemessixpaste.cli.devCliEndpointPointerPath
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.config.ReadWriteConfig
import com.destroyedteam.nemessixpaste.core.nativecore.DesktopSyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.image.DesktopFaviconLoader
import com.destroyedteam.nemessixpaste.image.FaviconLoader
import com.destroyedteam.nemessixpaste.mcp.DesktopMcpServer
import com.destroyedteam.nemessixpaste.mcp.McpResourceProvider
import com.destroyedteam.nemessixpaste.mcp.McpServer
import com.destroyedteam.nemessixpaste.mcp.McpToolProvider
import com.destroyedteam.nemessixpaste.net.DesktopNetworkInterfaceService
import com.destroyedteam.nemessixpaste.net.DesktopNetworkProfileService
import com.destroyedteam.nemessixpaste.net.DesktopPasteBonjourService
import com.destroyedteam.nemessixpaste.net.DesktopPasteServer
import com.destroyedteam.nemessixpaste.net.DesktopResourcesClient
import com.destroyedteam.nemessixpaste.net.DesktopServerFactory
import com.destroyedteam.nemessixpaste.net.DesktopServerModule
import com.destroyedteam.nemessixpaste.net.LinuxNetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.MacosNetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.NetworkInterfaceService
import com.destroyedteam.nemessixpaste.net.NetworkProfileService
import com.destroyedteam.nemessixpaste.net.NetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.NoopNetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.net.PasteClient
import com.destroyedteam.nemessixpaste.net.ResourcesClient
import com.destroyedteam.nemessixpaste.net.Server
import com.destroyedteam.nemessixpaste.net.ServerFactory
import com.destroyedteam.nemessixpaste.net.ServerModule
import com.destroyedteam.nemessixpaste.net.SyncApi
import com.destroyedteam.nemessixpaste.net.TelnetHelper
import com.destroyedteam.nemessixpaste.net.WindowsNetworkStateMonitor
import com.destroyedteam.nemessixpaste.net.clientapi.PairingV3ClientApi
import com.destroyedteam.nemessixpaste.net.clientapi.PairingV3Transport
import com.destroyedteam.nemessixpaste.net.clientapi.PasteClientApi
import com.destroyedteam.nemessixpaste.net.clientapi.PullClientApi
import com.destroyedteam.nemessixpaste.net.clientapi.PushClientApi
import com.destroyedteam.nemessixpaste.net.clientapi.SyncClientApi
import com.destroyedteam.nemessixpaste.net.exception.DesktopExceptionHandler
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.net.readV4PullFileChunk
import com.destroyedteam.nemessixpaste.net.readV4PullIcon
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.net.ws.WS_MAX_PAYLOAD_SIZE
import com.destroyedteam.nemessixpaste.net.ws.WsClientConnector
import com.destroyedteam.nemessixpaste.net.ws.WsMessageHandler
import com.destroyedteam.nemessixpaste.net.ws.WsPendingRequests
import com.destroyedteam.nemessixpaste.net.ws.WsSessionManager
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4ClientConnector
import com.destroyedteam.nemessixpaste.net.ws.WsV4PendingPullRequests
import com.destroyedteam.nemessixpaste.pairing.v3.LibCryptoResolution
import com.destroyedteam.nemessixpaste.pairing.v3.OpenSslPakeEcOps
import com.destroyedteam.nemessixpaste.pairing.v3.PairingAcceptanceWindow
import com.destroyedteam.nemessixpaste.pairing.v3.PairingCapabilityFlag
import com.destroyedteam.nemessixpaste.pairing.v3.PairingProtocolV3Service
import com.destroyedteam.nemessixpaste.pairing.v3.PairingRateLimiter
import com.destroyedteam.nemessixpaste.pairing.v3.PairingReceiptCache
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionStore
import com.destroyedteam.nemessixpaste.pairing.v3.PairingV3
import com.destroyedteam.nemessixpaste.pairing.v3.PairingVersionCoordinator
import com.destroyedteam.nemessixpaste.pairing.v3.PakeProvider
import com.destroyedteam.nemessixpaste.pairing.v3.Spake2PakeProvider
import com.destroyedteam.nemessixpaste.pairing.v3.UnavailablePakeProvider
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.sync.FilePushService
import com.destroyedteam.nemessixpaste.sync.GeneralNearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.GeneralSyncManager
import com.destroyedteam.nemessixpaste.sync.MarketingNearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.MarketingSyncManager
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.PendingExchangeLedger
import com.destroyedteam.nemessixpaste.sync.PendingKeyExchangeStore
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.sync.SharePushOrchestrator
import com.destroyedteam.nemessixpaste.sync.SyncDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.sync.SyncResolver
import com.destroyedteam.nemessixpaste.sync.SyncResolverApi
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelTransport
import com.destroyedteam.nemessixpaste.syncv4.contracts.DiscoveryProvider
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4BeaconSource
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.dedup.WatermarkAdvanceOutcome
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.discovery.MdnsPairingV4BeaconRegistry
import com.destroyedteam.nemessixpaste.syncv4.group.DefaultSyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4RateLimiter
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4PeerOrchestrator
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4RuntimeService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.ui.devices.DefaultPairingV3UiController
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.server.netty.NettyApplicationEngine
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

fun desktopNetworkModule(
    marketingMode: Boolean,
    headless: Boolean,
): Module =
    module {
        // region CLI
        single<CliEndpointFile> { CliEndpointFile(get(), devCliEndpointPointerPath(get())) }
        single<CliPairingService> {
            CliPairingService(
                appTokenApi = get(),
                nearbyDeviceManager = get(),
                pendingKeyExchangeStore = get(),
                pairingCapabilityFlag = get(),
                pairingV3UiController = get(),
                pasteBonjourService = get(),
                syncManager = get(),
            )
        }
        single<CliSyncGroupV4Service> {
            CliSyncGroupV4Service(
                syncGroupService = get(),
                pairingV4Coordinator = get(),
                onInitiateGroupMerge = { targetEndpoint, winnerGroupId ->
                    get<SyncV4PeerOrchestrator>()
                        .executeRemoteGroupMerge(
                            targetEndpoint = targetEndpoint,
                            winnerGroupId = winnerGroupId,
                        ).map { merged ->
                            CliMessageDto(
                                "SyncGroups merged into ${merged.groupId} (keyEpoch=${merged.activeKeyEpoch}).",
                            )
                        }
                },
            )
        }
        single<CliServer> {
            CliServer(
                appInfo = get(),
                cliPairingService = get(),
                configManager = get(),
                cliEndpointFile = get(),
                supportsPasteCopy = !headless,
                pasteboardService = get(),
                pasteDao = get(),
                pasteDataHelper = get(),
                pasteItemReader = get(),
                pasteReleaseService = get(),
                pasteTagDao = get(),
                searchContentService = get(),
                syncRuntimeInfoDao = get(),
                pasteContentEditor = get(),
                taskSubmitter = get(),
                userDataPathProvider = get(),
                cliSyncGroupV4Service = get(),
            )
        }
        // endregion

        // region MCP
        single<McpResourceProvider> { McpResourceProvider(get(), get()) }
        single<McpServer> {
            DesktopMcpServer(
                mcpPort = (get<DesktopConfigManager>().getCurrentConfig()).mcpServerPort,
                mcpToolProvider = get(),
                mcpResourceProvider = get(),
            )
        }
        single<McpToolProvider> { McpToolProvider(get(), get(), get(), get(), get(), get()) }
        // endregion

        // region Network core
        single<ExceptionHandler> { DesktopExceptionHandler() }
        single<NetworkInterfaceService> { DesktopNetworkInterfaceService(get(), get()) }
        single<NetworkProfileService> { DesktopNetworkProfileService(get(), get(), get(), get()) }
        single<NetworkStateMonitor> {
            val platform = get<Platform>()
            when {
                platform.isMacos() -> MacosNetworkStateMonitor()
                platform.isWindows() -> WindowsNetworkStateMonitor()
                platform.isLinux() -> LinuxNetworkStateMonitor()
                else -> NoopNetworkStateMonitor()
            }
        }
        single<PasteBonjourService> {
            DesktopPasteBonjourService(
                appInfo = get(),
                endpointInfoFactory = get(),
                nearbyDeviceManager = get(),
                networkInterfaceService = get(),
                pairingV4BeaconRegistry = get(),
                localV4DeviceIdProvider = {
                    get<SyncGroupService>().status.value?.localDeviceId
                },
            )
        }
        single<TelnetHelper> { TelnetHelper(get(), get(), get(), get()) }
        // endregion

        // region HTTP client & API
        single<FaviconLoader> { DesktopFaviconLoader(get(), get(), get()) }
        single<PairingV3ClientApi> { PairingV3ClientApi(get(), get()) }
        single<PairingV3Transport> { get<PairingV3ClientApi>() }
        single<PasteClient> { PasteClient(get(), get(), get()) }
        single<PasteClientApi> { PasteClientApi(get(), get()) }
        single<PullClientApi> { PullClientApi(get(), get(), get()) }
        single<PushClientApi> { PushClientApi(get(), get(), get()) }
        single<ResourcesClient> { DesktopResourcesClient(get(), get()) }
        single<SyncClientApi> { SyncClientApi(get(), get(), get(), get(), get()) }
        // endregion

        // region Server
        single<Server> {
            DesktopPasteServer(
                get(named("readWritePort")),
                get(),
                get<ServerFactory<NettyApplicationEngine, NettyApplicationEngine.Configuration>>(),
                get(),
            )
        }
        single<ServerFactory<NettyApplicationEngine, NettyApplicationEngine.Configuration>> {
            DesktopServerFactory()
        }
        single<ServerModule> {
            val networkInterfaceService = get<NetworkInterfaceService>()
            val readWritePort = get<ReadWriteConfig<Int>>(named("readWritePort"))
            DesktopServerModule(
                appControl = get(),
                appInfo = get(),
                appTokenApi = get(),
                cacheManager = get(),
                configManager = get(),
                exceptionHandler = get(),
                nearbyDeviceManager = get(),
                networkInterfaceService = networkInterfaceService,
                pairingProtocolV3Service = get(),
                pairingVersionCoordinator = get(),
                pendingKeyExchangeStore = get(),
                pasteboardService = get(),
                pasteDao = get(),
                pastePullService = get(),
                pasteReleaseService = get(),
                pushSessionManager = get(),
                secureKeyPairSerializer = get(),
                secureStore = get(),
                syncApi = get(),
                syncInfoFactory = get(),
                syncRoutingApi = get(),
                serverEncryptPluginFactory = get(),
                serverDecryptionPluginFactory = get(),
                userDataPathProvider = get(),
                wsMessageHandler = get(),
                wsSessionManager = get(),
                syncV4CryptoGateway = get(),
                syncGroupService = get(),
                l1SessionRegistry = get(),
                pairingV4Coordinator = get(),
                syncEventDedupGate = get(),
                peerChannelArbiterService = get(),
                wsV4ActiveConnections = get(),
                gossipEndpointProvider = get(),
                causalEchoGuard = get(),
                localV4EndpointsProvider = {
                    val port = readWritePort.getValue()
                    if (port <= 0) {
                        emptyList()
                    } else {
                        networkInterfaceService.networkInterfaces.value
                            .map { info -> formatHostPort(info.hostAddress, port) }
                            .distinct()
                    }
                },
                syncV4PastePipeline = get(),
                onLegacyUpgradeRequest = { sourceIp, request ->
                    get<SyncV4PeerOrchestrator>().handleIncomingLegacyUpgradeRequest(sourceIp, request)
                },
                onPairingMergeExchange = { sourceIp, request ->
                    get<SyncV4PeerOrchestrator>().handleIncomingPairingMergeExchange(sourceIp, request)
                },
                wsV4PendingPullRequests = get(),
            )
        }
        single<SyncApi> { SyncApi }
        single<SyncRoutingApi> { get<SyncManager>() }
        // endregion

        // region Pairing v3
        single<PairingAcceptanceWindow> { PairingAcceptanceWindow() }
        // Despite the ui.devices package, this controller has no Compose
        // dependency; it lives here so the headless daemon (which swaps the UI
        // module for stubs) can drive initiator-side pairing through the CLI
        single<PairingV3UiController> { DefaultPairingV3UiController(get(), get()) }
        single<PairingProtocolV3Service> {
            val pairingCapabilityFlag = get<PairingCapabilityFlag>()
            PairingProtocolV3Service(
                appInfo = get(),
                pairingV3ClientApi = get(),
                pakeProvider = get(),
                receiptCache = get(),
                rateLimiter = get(),
                secureKeyPairSerializer = get(),
                secureStore = get(),
                sessionStore = get(),
                acceptanceWindow = get(),
                isPairingV3Enabled = { pairingCapabilityFlag.isPairingV3Enabled },
            )
        }
        single<PairingRateLimiter> { PairingRateLimiter() }
        single<PairingReceiptCache> { PairingReceiptCache() }
        single<PairingSessionStore> { PairingSessionStore() }
        single<PairingVersionCoordinator> { PairingVersionCoordinator() }
        single<PakeProvider> { get<DesktopPairingBackend>().pakeProvider }
        // endregion

        // region WebSocket
        single<WsClientConnector> {
            val wsHttpClient =
                HttpClient(CIO) {
                    install(WebSockets) {
                        pingIntervalMillis = 30_000
                        // Receive-side compatibility cap, not an expansion of the
                        // native pairing v2 send contract: legacy peers may still
                        // push a whole paste as one oversized frame, which must keep
                        // being deliverable, but the buffer a paired peer can force
                        // into memory has to stay bounded.
                        maxFrameSize = WS_MAX_PAYLOAD_SIZE
                    }
                }
            WsClientConnector(
                appInfo = get(),
                client = wsHttpClient,
                secureStore = get(),
                wsSessionManager = get(),
                wsMessageHandler = get(),
            )
        }
        single<WsMessageHandler> {
            WsMessageHandler(
                lazyAppControl = lazy { get() },
                lazyCacheManager = lazy { get() },
                lazyPasteDao = lazy { get() },
                lazyPasteboardService = lazy { get() },
                lazySyncRoutingApi = lazy { get() },
                secureStore = get(),
                userDataPathProvider = get(),
                wsPendingRequests = get(),
                wsSessionManager = get(),
            )
        }
        single<WsPendingRequests> {
            WsPendingRequests()
        }
        single<WsSessionManager> {
            WsSessionManager()
        }
        // endregion

        // region SyncGroup v4 (RFC-004 v2.1)
        single<SyncV4CryptoGateway> { DesktopSyncV4CryptoGateway() }
        single<MdnsPairingV4BeaconRegistry> {
            MdnsPairingV4BeaconRegistry(
                refreshTrigger = { runCatching { get<PasteBonjourService>().refreshAll() } },
            )
        }
        single<PairingV4BeaconSource> { get<MdnsPairingV4BeaconRegistry>() }
        single<DiscoveryProvider> { get<MdnsPairingV4BeaconRegistry>() }
        single<GossipEndpointProvider> { GossipEndpointProvider() }
        single<WsV4ActiveConnections> { WsV4ActiveConnections() }
        single<WsV4PendingPullRequests> { WsV4PendingPullRequests() }
        single<L1SessionRegistry> {
            val activeConnections = get<WsV4ActiveConnections>()
            L1SessionRegistry(
                crypto = get(),
                onPeerSessionsEvicted = { peerDeviceId, _ ->
                    activeConnections.closePeerConnections(peerDeviceId, "L1 session evicted")
                },
            )
        }
        single<SyncGroupService> {
            val appInfo = get<AppInfo>()
            val deviceUtils = get<DeviceUtils>()
            val platform = get<Platform>()
            val l1SessionRegistry = get<L1SessionRegistry>()
            val activeConnections = get<WsV4ActiveConnections>()
            DefaultSyncGroupService(
                crypto = get(),
                syncGroupDao = get(),
                secretBox = get(),
                localDeviceNameProvider = { deviceUtils.getDeviceName() },
                localPlatformProvider = { platform.name },
                localHardwareUuidProvider = {
                    deviceUtils
                        .getDeviceId()
                        .takeIf { it.isNotBlank() && it != "Unknown" }
                        ?.encodeToByteArray()
                },
                secureIO = getOrNull(),
                legacySyncRuntimeInfoDao = getOrNull(),
                localLegacyAppInstanceIdProvider = { appInfo.appInstanceId },
                onMemberRevoked = { revokedDeviceId ->
                    activeConnections.closePeerConnectionsForRevocation(revokedDeviceId)
                    l1SessionRegistry.evictPeer(revokedDeviceId)
                },
                onRosterMutated = {
                    runCatching { get<SyncV4RuntimeService>().broadcastRosterGossipNow() }
                },
                onRequestLegacyUpgrade = { legacyPeer ->
                    get<SyncV4PeerOrchestrator>().initiateRemoteLegacyUpgrade(legacyPeer)
                },
            ).apply {
                onLocalIdentityRotated = { oldDeviceId, newDeviceId ->
                    get<SyncV4RuntimeService>().handleLocalIdentityRotated(oldDeviceId, newDeviceId)
                }
            }
        }
        single<SyncEventDedupGate> {
            val crypto = get<SyncV4CryptoGateway>()
            SyncEventDedupGate(
                syncGroupDao = get(),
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
        }
        single<CausalEchoGuard> { CausalEchoGuard() }
        single<SyncV4HttpClient> {
            SyncV4HttpClient(
                crypto = get(),
                syncGroupService = get(),
                sessionRegistry = get(),
            )
        }
        single<ChannelTransport> { get<SyncV4HttpClient>() }
        single<PeerChannelArbiterService> {
            val appInfo = get<AppInfo>()
            val syncGroupService = get<SyncGroupService>()
            val httpClient = get<SyncV4HttpClient>()
            val activeConnections = get<WsV4ActiveConnections>()
            PeerChannelArbiterService(
                localDeviceId = appInfo.appInstanceId,
                probeFn = { peerDeviceId, endpoint, timeoutMs ->
                    httpClient.probeEndpoint(peerDeviceId, endpoint, timeoutMs)
                },
                establishChannelFn = { _, endpoint, channelGen ->
                    httpClient.performHandshake(endpoint, channelGen).map { }
                },
                promoteChannelFn = { peerDeviceId, endpoint, newGen, oldGen ->
                    get<SyncV4RuntimeService>().promotePeerChannel(peerDeviceId, endpoint, newGen, oldGen)
                },
                closeDrainedSlotFn = { peerDeviceId, drainedGen ->
                    activeConnections.closePeerGeneration(peerDeviceId, drainedGen)
                },
                localDeviceIdProvider = {
                    syncGroupService.status.value?.localDeviceId ?: appInfo.appInstanceId
                },
                syncGroupDao = get(),
            )
        }
        single<WsV4ClientConnector> {
            val wsV4HttpClient =
                HttpClient(CIO) {
                    install(WebSockets) {
                        pingIntervalMillis = 30_000
                        maxFrameSize = WS_MAX_PAYLOAD_SIZE
                    }
                }
            WsV4ClientConnector(
                crypto = get(),
                syncGroupService = get(),
                sessionRegistry = get(),
                httpClient = wsV4HttpClient,
                activeConnections = get(),
            )
        }
        single<SyncV4PastePipeline> {
            SyncV4PastePipeline(
                crypto = get(),
                syncGroupService = get(),
                syncGroupDao = get(),
                httpClient = get(),
                pasteDao = get(),
                pasteReleaseService = get(),
                pasteboardService = get(),
                appControl = get(),
                pastePullService = get(),
                userDataPathProvider = get(),
                causalEchoGuard = get(),
                resolvePeerChannel = { peerDeviceId ->
                    get<SyncV4RuntimeService>().resolveActivePeerChannel(peerDeviceId)
                },
                sendEnvelopeFn = { peerDeviceId, envelope ->
                    get<SyncV4RuntimeService>().sendPasteEnvelopeToPeer(peerDeviceId, envelope)
                },
                pullFileChunkViaWsFn = { peerDeviceId, chunkIndex, requestJson ->
                    get<SyncV4RuntimeService>().pullFileChunkOverWs(peerDeviceId, chunkIndex, requestJson)
                },
                pullIconViaWsFn = { peerDeviceId, source, originDeviceId ->
                    get<SyncV4RuntimeService>().pullIconOverWs(peerDeviceId, source, originDeviceId)
                },
            )
        }
        single<SyncV4RuntimeService> {
            val appInfo = get<AppInfo>()
            val cacheManager = get<CacheManager>()
            val networkInterfaceService = get<NetworkInterfaceService>()
            val pasteDao = get<PasteDao>()
            val readWritePort = get<ReadWriteConfig<Int>>(named("readWritePort"))
            val syncGroupDao = get<SyncGroupDao>()
            val userDataPathProvider = get<UserDataPathProvider>()
            SyncV4RuntimeService(
                crypto = get(),
                syncGroupService = get(),
                sessionRegistry = get(),
                httpClient = get(),
                wsConnector = get(),
                activeConnections = get(),
                channelArbiter = get(),
                dedupGate = get(),
                mdnsBeaconRegistry = get(),
                gossipEndpointProvider = get(),
                networkStateMonitor = get(),
                localEndpointsProvider = {
                    val port = readWritePort.getValue()
                    if (port <= 0) {
                        emptyList()
                    } else {
                        networkInterfaceService.networkInterfaces.value
                            .map { info -> formatHostPort(info.hostAddress, port) }
                            .distinct()
                    }
                },
                onReceivePasteEnvelope = { peerDeviceId, envelope ->
                    get<SyncV4PastePipeline>().receiveAndPersistV4Envelope(peerDeviceId, envelope)
                },
                pendingPullRequests = get(),
                onBuildCatchupRequest = {
                    get<SyncV4PastePipeline>().buildCatchupRequestPayload()
                },
                onBuildCatchupPage = { peerDeviceId, request ->
                    get<SyncV4PastePipeline>().buildCatchupPageForPeer(peerDeviceId, request)
                },
                onEnvelopeAcceptedForRelay = { sourcePeerDeviceId, envelope ->
                    get<SyncV4PastePipeline>().relayAcceptedEnvelopeIfEnabled(sourcePeerDeviceId, envelope)
                },
                onPullFile = { peerDeviceId, requestJson, chunkIndex ->
                    readV4PullFileChunk(
                        cacheManager = cacheManager,
                        pasteDao = pasteDao,
                        syncGroupDao = syncGroupDao,
                        syncV4PastePipeline = get(),
                        peerDeviceId = peerDeviceId,
                        requestJson = requestJson,
                        headerChunkIndex = chunkIndex,
                    )
                },
                onPullIcon = { _, source, originDeviceId ->
                    readV4PullIcon(appInfo, userDataPathProvider, source, originDeviceId)
                },
                onLocalIdentityReady = {
                    getOrNull<PasteBonjourService>()?.refreshV4IdentityTxt()
                },
            )
        }
        single<SyncV4PeerOrchestrator> {
            val appInfo = get<AppInfo>()
            val networkInterfaceService = get<NetworkInterfaceService>()
            val readWritePort = get<ReadWriteConfig<Int>>(named("readWritePort"))
            SyncV4PeerOrchestrator(
                syncGroupService = get(),
                syncGroupDao = get(),
                pairingCoordinatorProvider = { get<DefaultPairingV4Coordinator>() },
                localLegacyAppInstanceIdProvider = { appInfo.appInstanceId },
                localEndpointsProvider = {
                    val port = readWritePort.getValue()
                    if (port <= 0) {
                        emptyList()
                    } else {
                        networkInterfaceService.networkInterfaces.value
                            .map { info -> formatHostPort(info.hostAddress, port) }
                            .distinct()
                    }
                },
                onPeerPaired = { peerDeviceId, peerEndpoints ->
                    get<SyncV4RuntimeService>().onPeerPaired(peerDeviceId, peerEndpoints)
                },
                secureStoreProvider = { getOrNull() },
            )
        }
        single<PairingV4RateLimiter> { PairingV4RateLimiter() }
        single<DefaultPairingV4Coordinator> {
            val deviceUtils = get<DeviceUtils>()
            val platform = get<Platform>()
            val networkInterfaceService = get<NetworkInterfaceService>()
            val readWritePort = get<ReadWriteConfig<Int>>(named("readWritePort"))
            val activeConnections = get<WsV4ActiveConnections>()
            val syncGroupService = get<SyncGroupService>()
            DefaultPairingV4Coordinator(
                crypto = get(),
                syncGroupService = syncGroupService,
                localDeviceNameProvider = { deviceUtils.getDeviceName() },
                localPlatformProvider = { platform.name },
                localEndpointsProvider = {
                    val port = readWritePort.getValue()
                    if (port <= 0) {
                        emptyList()
                    } else {
                        networkInterfaceService.networkInterfaces.value
                            .map { info -> formatHostPort(info.hostAddress, port) }
                            .distinct()
                    }
                },
                localHardwareUuidProvider = {
                    deviceUtils
                        .getDeviceId()
                        .takeIf { it.isNotBlank() && it != "Unknown" }
                        ?.encodeToByteArray()
                },
                bonjourService = get(),
                beaconSource = get(),
                rateLimiter = get(),
                isPeerOnline = { deviceId ->
                    activeConnections.getPrimaryConnection(deviceId) != null ||
                        syncGroupService.status.value
                            ?.activeChannels
                            ?.containsKey(deviceId) == true
                },
                onMergeApproved = { sessionId, winnerGroupId ->
                    runCatching {
                        val pending =
                            get<DefaultPairingV4Coordinator>().state.value.pendingMerge
                                ?: error("No pending GROUP_MERGE confirmation active")
                        val endpoint =
                            pending.peerEndpoints.firstOrNull { it.isNotBlank() }
                                ?: error("Pending GROUP_MERGE has no reachable peer endpoint")
                        get<SyncV4PeerOrchestrator>()
                            .executeRemoteGroupMerge(
                                targetEndpoint = endpoint,
                                winnerGroupId = winnerGroupId,
                                sessionId = sessionId,
                            ).getOrThrow()
                    }.map { }
                },
                onPairingCompleted = { peerDeviceId, peerEndpoints ->
                    get<SyncV4RuntimeService>().onPeerPaired(peerDeviceId, peerEndpoints)
                },
            )
        }
        single<PairingV4Coordinator> { get<DefaultPairingV4Coordinator>() }
        // endregion

        // region Sync & devices
        single<FilePushService> {
            FilePushService(
                pasteSyncProcessManager = get(),
                pushClientApi = get(),
                userDataPathProvider = get(),
            )
        }
        single<NearbyDeviceManager> {
            if (marketingMode) {
                MarketingNearbyDeviceManager()
            } else {
                GeneralNearbyDeviceManager(get(), get(), get(), get())
            }
        }
        single<PendingExchangeLedger> { PendingExchangeLedger() }
        single<PendingKeyExchangeStore> { PendingKeyExchangeStore() }
        single<PushSessionManager> {
            PushSessionManager(
                pasteDao = get(),
                pasteboardService = get(),
            )
        }
        single<SharePushOrchestrator> { SharePushOrchestrator(get(), get(), get()) }
        single<SyncDeviceManager> {
            SyncDeviceManager(
                pastePullCursorManager = get(),
                pendingExchangeLedger = get(),
                secureStore = get(),
                syncClientApi = get(),
                syncRuntimeInfoDao = get(),
                wsSessionManager = get(),
            )
        }
        single<SyncManager> {
            if (marketingMode) {
                MarketingSyncManager()
            } else {
                GeneralSyncManager(
                    pendingExchangeLedger = get(),
                    syncResolver = get(),
                    syncRuntimeInfoDao = get(),
                    syncClientApi = get(),
                    wsSessionManager = get(),
                    pairingCapabilityFlag = get(),
                )
            }
        }
        single<SyncResolverApi> {
            SyncResolver(
                appInfo = get(),
                localPlatform = get(),
                lazyPasteBonjourService = lazy { get() },
                networkInterfaceService = get(),
                pendingExchangeLedger = get(),
                ratingPromptManager = get(),
                secureKeyPairSerializer = get(),
                secureStore = get(),
                syncClientApi = get(),
                syncDeviceManager = get(),
                syncInfoFactory = get(),
                syncRuntimeInfoDao = get(),
                telnetHelper = get(),
                tokenCache = get(),
                wsClientConnector = get(),
                wsSessionManager = get(),
            )
        }
        // endregion
    }

/**
 * The advertised pairing capability and the PAKE backend, resolved TOGETHER as
 * one immutable process-level snapshot. Keeping them in one value makes the
 * split-brain state unrepresentable where a device advertises pairing v3 while
 * its PAKE backend is unavailable — peers would select V3_PIN and then fail at
 * the provider instead of negotiating v2.
 */
class DesktopPairingBackend(
    val capabilityFlag: PairingCapabilityFlag,
    val pakeProvider: PakeProvider,
)

internal fun resolveDesktopPairingBackend(
    appEnv: AppEnv,
    developmentV3InteropEnabled: Boolean,
    libcryptoResolution: LibCryptoResolution = LibCryptoResolution.Environment,
    loadPakeProvider: () -> PakeProvider = { Spake2PakeProvider(OpenSslPakeEcOps.load(libcryptoResolution)) },
): DesktopPairingBackend {
    // Pairing v3 is rolled out (PAIRING_VERSION = 3, Phase C review passed).
    // Exactly one probe decides BOTH the advertised capability and the
    // registered provider, so the split-brain state "advertise 3 but the PAKE
    // backend is unavailable" stays unrepresentable:
    // - production/beta load only the bundled libcrypto (LibCryptoResolution
    //   .Bundled, fail-closed, no system fallback — #4865);
    // - DEVELOPMENT loads from the environment, gated by the interop flag
    //   (default on; opting out forces the v2 SAS path for testing);
    // - TEST never loads implicitly — suites that exercise v3 inject their
    //   provider explicitly.
    val attemptLoad =
        libcryptoResolution is LibCryptoResolution.Bundled ||
            (appEnv == AppEnv.DEVELOPMENT && developmentV3InteropEnabled)
    if (attemptLoad) {
        runCatching { loadPakeProvider() }
            .onSuccess { pakeProvider ->
                return DesktopPairingBackend(
                    PairingCapabilityFlag(SyncApi.PAIRING_VERSION),
                    pakeProvider,
                )
            }.onFailure { e ->
                KotlinLogging.logger {}.warn(e) {
                    "OpenSSL libcrypto unavailable, pairing v3 stays disabled; " +
                        "advertising v2 so peers negotiate SAS pairing"
                }
            }
    }
    // Fail-closed fallback: no reviewed backend loaded, so advertise the
    // highest version that works without one (v2 SAS).
    val fallbackVersion = PairingV3.PROTOCOL_VERSION - 1
    return DesktopPairingBackend(PairingCapabilityFlag(fallbackVersion), UnavailablePakeProvider)
}

/**
 * The libcrypto resolution for this build: [LibCryptoResolution.Bundled] in
 * PRODUCTION/BETA, [LibCryptoResolution.Environment] in DEVELOPMENT/TEST.
 *
 * Conveyor moves the bare library inputs (conveyor.conf, pinned in
 * app/openssl.yaml) into the packaged JVM's native-library directory, which
 * [AppPathProvider.pasteAppExePath] resolves on every platform (macOS
 * `runtime/Contents/Home/lib`, Windows `bin`, Linux `runtime/lib`).
 */
internal fun desktopLibcryptoResolution(
    appEnv: AppEnv,
    platform: Platform,
    appPathProvider: AppPathProvider,
): LibCryptoResolution {
    if (appEnv != AppEnv.PRODUCTION && appEnv != AppEnv.BETA) {
        return LibCryptoResolution.Environment
    }
    val libName =
        when {
            platform.isMacos() -> "libcrypto.3.dylib"
            platform.isWindows() -> "libcrypto-3-x64.dll"
            else -> "libcrypto.so.3"
        }
    return LibCryptoResolution.Bundled(
        appPathProvider.pasteAppExePath
            .resolve(libName)
            .toString(),
    )
}

/**
 * Formats a host address and port into a valid `host:port` endpoint string,
 * bracketing bare IPv6 literals (`[2001:db8::1]:9999`) so URL parsers never
 * misinterpret colons in IPv6 addresses as port separators.
 */
internal fun formatHostPort(
    host: String,
    port: Int,
): String {
    val trimmed = host.trim()
    val formattedHost =
        if (trimmed.contains(':') && !trimmed.startsWith('[')) {
            "[$trimmed]"
        } else {
            trimmed
        }
    return "$formattedHost:$port"
}
