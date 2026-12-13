package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.net.plugin.ServerDecryptionPluginFactory
import com.destroyedteam.nemessixpaste.net.plugin.ServerEncryptPluginFactory
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpRequest
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpResponse
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeRequest
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeResponse
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.net.ws.WsMessageHandler
import com.destroyedteam.nemessixpaste.net.ws.WsSessionManager
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4PendingPullRequests
import com.destroyedteam.nemessixpaste.pairing.v3.PairingProtocolV3Service
import com.destroyedteam.nemessixpaste.pairing.v3.PairingVersionCoordinator
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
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
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import io.ktor.server.application.*
import io.ktor.server.plugins.compression.*
import io.ktor.server.request.*

class DesktopServerModule(
    appControl: AppControl,
    appInfo: AppInfo,
    appTokenApi: AppTokenApi,
    cacheManager: CacheManager,
    configManager: CommonConfigManager,
    exceptionHandler: ExceptionHandler,
    nearbyDeviceManager: NearbyDeviceManager,
    networkInterfaceService: NetworkInterfaceService,
    pairingProtocolV3Service: PairingProtocolV3Service,
    pairingVersionCoordinator: PairingVersionCoordinator,
    pendingKeyExchangeStore: PendingKeyExchangeStore,
    pasteboardService: PasteboardService,
    pasteDao: PasteDao,
    pastePullService: PastePullService,
    pasteReleaseService: PasteReleaseService,
    pushSessionManager: PushSessionManager,
    secureKeyPairSerializer: SecureKeyPairSerializer,
    secureStore: SecureStore,
    syncApi: SyncApi,
    syncInfoFactory: SyncInfoFactory,
    syncRoutingApi: SyncRoutingApi,
    serverEncryptPluginFactory: ServerEncryptPluginFactory,
    serverDecryptionPluginFactory: ServerDecryptionPluginFactory,
    userDataPathProvider: UserDataPathProvider,
    wsMessageHandler: WsMessageHandler,
    wsSessionManager: WsSessionManager,
    syncV4CryptoGateway: SyncV4CryptoGateway? = null,
    syncGroupService: SyncGroupService? = null,
    l1SessionRegistry: L1SessionRegistry? = null,
    pairingV4Coordinator: DefaultPairingV4Coordinator? = null,
    syncEventDedupGate: SyncEventDedupGate? = null,
    peerChannelArbiterService: PeerChannelArbiterService? = null,
    wsV4ActiveConnections: WsV4ActiveConnections? = null,
    gossipEndpointProvider: GossipEndpointProvider? = null,
    causalEchoGuard: CausalEchoGuard? = null,
    localV4EndpointsProvider: (suspend () -> List<String>)? = null,
    syncV4PastePipeline: SyncV4PastePipeline? = null,
    onLegacyUpgradeRequest: (
        suspend (sourceIp: String, request: LegacyUpgradeHttpRequest) -> LegacyUpgradeHttpResponse
    )? = null,
    onPairingMergeExchange: (
        suspend (sourceIp: String, request: PairingMergeExchangeRequest) -> PairingMergeExchangeResponse
    )? = null,
    wsV4PendingPullRequests: WsV4PendingPullRequests? = null,
) : DefaultServerModule(
        appControl,
        appInfo,
        appTokenApi,
        cacheManager,
        configManager,
        exceptionHandler,
        nearbyDeviceManager,
        networkInterfaceService,
        pairingProtocolV3Service,
        pairingVersionCoordinator,
        pendingKeyExchangeStore,
        pasteboardService,
        pasteDao,
        pastePullService,
        pasteReleaseService,
        pushSessionManager,
        secureKeyPairSerializer,
        secureStore,
        syncApi,
        syncInfoFactory,
        syncRoutingApi,
        serverEncryptPluginFactory,
        serverDecryptionPluginFactory,
        userDataPathProvider,
        wsMessageHandler,
        wsSessionManager,
        syncV4CryptoGateway,
        syncGroupService,
        l1SessionRegistry,
        pairingV4Coordinator,
        syncEventDedupGate,
        peerChannelArbiterService,
        wsV4ActiveConnections,
        gossipEndpointProvider,
        causalEchoGuard,
        localV4EndpointsProvider,
        syncV4PastePipeline,
        onLegacyUpgradeRequest,
        onPairingMergeExchange,
        wsV4PendingPullRequests,
    ) {

    override fun installModules(): Application.() -> Unit =
        {
            install(Compression) {
                gzip {
                    priority = 1.0
                    condition { !request.uri.startsWith("/sync/v4") }
                }
                deflate {
                    priority = 10.0
                    minimumSize(1024)
                    condition { !request.uri.startsWith("/sync/v4") }
                }
            }
            super.installModules()()
        }
}
