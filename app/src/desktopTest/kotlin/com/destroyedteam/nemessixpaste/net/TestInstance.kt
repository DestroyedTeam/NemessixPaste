package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.app.TestAppTokenService
import com.destroyedteam.nemessixpaste.config.TestAppConfig
import com.destroyedteam.nemessixpaste.config.TestConfigManager
import com.destroyedteam.nemessixpaste.config.TestReadWritePort
import com.destroyedteam.nemessixpaste.db.secure.MemorySecureIO
import com.destroyedteam.nemessixpaste.net.clientapi.PairingV3ClientApi
import com.destroyedteam.nemessixpaste.net.clientapi.SyncClientApi
import com.destroyedteam.nemessixpaste.net.exception.DesktopExceptionHandler
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.net.plugin.ClientDecryptPlugin
import com.destroyedteam.nemessixpaste.net.plugin.ClientEncryptPlugin
import com.destroyedteam.nemessixpaste.net.plugin.ServerDecryptionPluginFactory
import com.destroyedteam.nemessixpaste.net.plugin.ServerEncryptPluginFactory
import com.destroyedteam.nemessixpaste.net.routing.TestSyncRoutingApi
import com.destroyedteam.nemessixpaste.pairing.v3.PairingAcceptanceWindow
import com.destroyedteam.nemessixpaste.pairing.v3.PairingProtocolV3Service
import com.destroyedteam.nemessixpaste.pairing.v3.PairingRateLimiter
import com.destroyedteam.nemessixpaste.pairing.v3.PairingReceiptCache
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionStore
import com.destroyedteam.nemessixpaste.pairing.v3.PairingV3
import com.destroyedteam.nemessixpaste.pairing.v3.PairingV3TelemetryObserver
import com.destroyedteam.nemessixpaste.pairing.v3.PairingVersionCoordinator
import com.destroyedteam.nemessixpaste.pairing.v3.PakeProvider
import com.destroyedteam.nemessixpaste.pairing.v3.TestPakeProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.secure.GeneralSecureStore
import com.destroyedteam.nemessixpaste.secure.SecureKeyPair
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.sync.PendingKeyExchangeStore
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils.generateSecureKeyPair
import com.destroyedteam.nemessixpaste.utils.DesktopDeviceUtils
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.time.Duration

class TestInstance(
    val appInstanceId: String,
    userName: String = appInstanceId,
    pairingPinLifetime: Duration = PairingV3.DEFAULT_PIN_LIFETIME,
    pairingGenerationGrace: Duration = PairingV3.DEFAULT_GENERATION_GRACE,
    pairingSessionTtl: Duration = PairingV3.DEFAULT_SESSION_TTL,
    pairingRateLimiter: PairingRateLimiter = PairingRateLimiter(),
    pakeProvider: PakeProvider = TestPakeProvider(),
    pairingV3Enabled: Boolean = true,
    acceptanceWindowMaxProofFailures: Int = PairingV3.MAX_ACCEPTOR_PROOF_FAILURES,
    pairingTelemetryObserver: PairingV3TelemetryObserver = PairingV3TelemetryObserver.NOOP,
) {
    companion object {
        val platform: Platform = getPlatformUtils().platform
        val deviceUtils: DeviceUtils = DesktopDeviceUtils(platform)
        val secureKeyPairSerializer = SecureKeyPairSerializer()
        val syncApi: SyncApi = SyncApi
        val exceptionHandler: ExceptionHandler = DesktopExceptionHandler()
        val networkInterfaceService: NetworkInterfaceService =
            TestNetworkInterfaceService(
                testNetworkInterfaces =
                    listOf(
                        NetworkInterfaceInfo("lo0", 8, "127.0.0.1"),
                    ),
                testPreferredInterface = NetworkInterfaceInfo("lo0", 8, "127.0.0.1"),
            )
    }

    val appInfo =
        AppInfo(
            appInstanceId = appInstanceId,
            appVersion = "0.0.1",
            appRevision = "1",
            userName = userName,
        )

    val secureKeyPair: SecureKeyPair = runBlocking { generateSecureKeyPair() }
    val secureIO: MemorySecureIO = MemorySecureIO()

    val secureStore: SecureStore =
        GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)

    val appTokenApi = TestAppTokenService()

    private val readWritePort = TestReadWritePort()

    private val clientEncryptPlugin = ClientEncryptPlugin(secureStore)
    private val clientDecryptPlugin = ClientDecryptPlugin(secureStore)

    val pasteClient = PasteClient(appInfo, clientEncryptPlugin, clientDecryptPlugin)

    val syncRoutingApi: TestSyncRoutingApi = TestSyncRoutingApi()

    val pairingSessionStore = PairingSessionStore()

    val pairingAcceptanceWindow = PairingAcceptanceWindow(maxProofFailures = acceptanceWindowMaxProofFailures)

    val pairingReceiptCache = PairingReceiptCache()

    val pairingVersionCoordinator = PairingVersionCoordinator()

    val pairingV3ClientApi = PairingV3ClientApi(pasteClient, exceptionHandler)

    internal val pairingJob = SupervisorJob()

    val pairingProtocolV3Service =
        PairingProtocolV3Service(
            appInfo = appInfo,
            pairingV3ClientApi = pairingV3ClientApi,
            pakeProvider = pakeProvider,
            receiptCache = pairingReceiptCache,
            rateLimiter = pairingRateLimiter,
            secureKeyPairSerializer = secureKeyPairSerializer,
            secureStore = secureStore,
            sessionStore = pairingSessionStore,
            acceptanceWindow = pairingAcceptanceWindow,
            isPairingV3Enabled = { pairingV3Enabled },
            pinLifetime = pairingPinLifetime,
            generationGrace = pairingGenerationGrace,
            sessionTtl = pairingSessionTtl,
            telemetryObserver = pairingTelemetryObserver,
            scope = CoroutineScope(pairingJob + ioDispatcher),
        )

    private val serverFactory =
        DesktopServerFactory()

    private val endpointInfoFactory =
        EndpointInfoFactory(deviceUtils, lazy { pasteServer }, platform)

    private val syncInfoFactory =
        SyncInfoFactory(appInfo, endpointInfoFactory)

    private val pendingKeyExchangeStore = PendingKeyExchangeStore()

    private val serverModule =
        TestServerModule(
            appInfo = appInfo,
            appTokenApi = appTokenApi,
            configManager = TestConfigManager(TestAppConfig()),
            exceptionHandler = exceptionHandler,
            networkInterfaceService = networkInterfaceService,
            pendingKeyExchangeStore = pendingKeyExchangeStore,
            secureKeyPairSerializer = secureKeyPairSerializer,
            secureStore = secureStore,
            serverEncryptPluginFactory = ServerEncryptPluginFactory(secureStore),
            serverDecryptionPluginFactory = ServerDecryptionPluginFactory(secureStore),
            syncApi = syncApi,
            syncInfoFactory = syncInfoFactory,
            syncRoutingApi = syncRoutingApi,
            pairingProtocolV3Service = pairingProtocolV3Service,
            pairingVersionCoordinator = pairingVersionCoordinator,
        )

    val pasteServer: Server =
        DesktopPasteServer(
            readWritePort,
            exceptionHandler,
            serverFactory,
            serverModule,
        )

    val syncClientApi =
        SyncClientApi(pasteClient, exceptionHandler, secureKeyPairSerializer, secureStore, syncApi)

    val telnetHelper = TelnetHelper(networkInterfaceService, pasteClient, syncApi, syncInfoFactory)

    suspend fun start() {
        pasteServer.start()
    }

    suspend fun stop() =
        withContext(NonCancellable) {
            // A fixture must not leave rotation/expiry jobs running in later test suites.
            // Join before closing their network dependencies, even if the test was cancelled.
            try {
                pairingJob.cancelAndJoin()
            } finally {
                try {
                    pasteServer.stop()
                } finally {
                    pasteClient.close()
                }
            }
        }

    fun getPort(): Int = pasteServer.port()

    fun getToken(): Int =
        appTokenApi.token.value
            .concatToString()
            .toInt()
}
