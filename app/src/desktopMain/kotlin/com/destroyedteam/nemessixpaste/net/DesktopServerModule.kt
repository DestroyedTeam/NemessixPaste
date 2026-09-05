package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.net.plugin.ServerDecryptionPluginFactory
import com.destroyedteam.nemessixpaste.net.plugin.ServerEncryptPluginFactory
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.net.ws.WsMessageHandler
import com.destroyedteam.nemessixpaste.net.ws.WsSessionManager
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
import io.ktor.server.application.*
import io.ktor.server.plugins.compression.*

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
    ) {

    override fun installModules(): Application.() -> Unit =
        {
            install(Compression) {
                gzip {
                    priority = 1.0
                }
                deflate {
                    priority = 10.0
                    minimumSize(1024)
                }
            }
            super.installModules()()
        }
}
