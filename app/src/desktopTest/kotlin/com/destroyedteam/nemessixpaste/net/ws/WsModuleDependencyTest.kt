package com.destroyedteam.nemessixpaste.net.ws

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.RatingPromptManager
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.net.NetworkInterfaceService
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.net.SyncApi
import com.destroyedteam.nemessixpaste.net.SyncInfoFactory
import com.destroyedteam.nemessixpaste.net.TelnetHelper
import com.destroyedteam.nemessixpaste.net.clientapi.SyncClientApi
import com.destroyedteam.nemessixpaste.net.routing.SyncRoutingApi
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.PendingExchangeLedger
import com.destroyedteam.nemessixpaste.sync.SyncDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.sync.SyncResolver
import com.destroyedteam.nemessixpaste.sync.SyncResolverApi
import com.destroyedteam.nemessixpaste.sync.TokenCacheApi
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.websocket.*
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.core.context.GlobalContext
import org.koin.dsl.module
import org.koin.test.KoinTest
import org.koin.test.get
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * Verifies that WebSocket-related Koin singletons can be resolved without
 * circular dependency (StackOverflowError). This catches cycles like:
 * WsMessageHandler → SyncRoutingApi → SyncManager → SyncResolver → WsClientConnector → WsMessageHandler
 */
class WsModuleDependencyTest : KoinTest {

    @AfterTest
    fun tearDown() {
        GlobalContext.stopKoin()
    }

    @Test
    fun allWsComponentsResolvableWithoutCircularDependency() {
        val mockSyncManager =
            mockk<SyncManager>(relaxed = true) {
                every { realTimeSyncScope } returns CoroutineScope(ioDispatcher + SupervisorJob())
            }

        val testModule =
            module {
                // Stubs for dependencies outside the cycle
                single<AppControl> { mockk(relaxed = true) }
                single<CommonConfigManager> { mockk(relaxed = true) }
                single<AppInfo> { mockk(relaxed = true) { every { appInstanceId } returns "test" } }
                single<Platform> { mockk(relaxed = true) { every { isDesktop() } returns true } }
                single<NearbyDeviceManager> { mockk(relaxed = true) }
                single<NetworkInterfaceService> { mockk(relaxed = true) }
                single<PasteBonjourService> { mockk(relaxed = true) }
                single<PasteboardService> { mockk(relaxed = true) }
                single<RatingPromptManager> { mockk(relaxed = true) }
                single<SecureKeyPairSerializer> { mockk(relaxed = true) }
                single<SecureStore> { mockk(relaxed = true) }
                single<SyncApi> { SyncApi }
                single<SyncClientApi> { mockk(relaxed = true) }
                single<SyncDeviceManager> { mockk(relaxed = true) }
                single<SyncInfoFactory> { mockk(relaxed = true) }
                single<SyncRuntimeInfoDao> { mockk(relaxed = true) }
                single<TelnetHelper> { mockk(relaxed = true) }
                single<TokenCacheApi> { mockk(relaxed = true) }

                // The actual components under test — mirrors DesktopNetworkModule wiring
                single<CacheManager> { mockk(relaxed = true) }
                single<PasteDao> { mockk(relaxed = true) }
                single<UserDataPathProvider> { mockk(relaxed = true) }
                single<WsSessionManager> {
                    WsSessionManager()
                }
                single<WsPendingRequests> {
                    WsPendingRequests()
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
                single<WsClientConnector> {
                    val wsHttpClient =
                        HttpClient(CIO) {
                            install(WebSockets) {
                                pingIntervalMillis = 30_000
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
                single<SyncResolverApi> {
                    SyncResolver(
                        appInfo = get(),
                        localPlatform = get(),
                        lazyPasteBonjourService = lazy { get() },
                        networkInterfaceService = get(),
                        pendingExchangeLedger = PendingExchangeLedger(),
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
                single<SyncManager> { mockSyncManager }
                single<SyncRoutingApi> { get<SyncManager>() }
            }

        GlobalContext.startKoin { modules(testModule) }

        // If any of these throw StackOverflowError, we have a circular dependency
        assertNotNull(get<WsSessionManager>())
        assertNotNull(get<WsMessageHandler>())
        assertNotNull(get<WsClientConnector>())
        assertNotNull(get<SyncResolverApi>())
    }
}
