package com.destroyedteam.nemessixpaste.headless

import com.destroyedteam.nemessixpaste.DesktopModule
import com.destroyedteam.nemessixpaste.app.AppEnv
import com.destroyedteam.nemessixpaste.app.AppExitService
import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppLock
import com.destroyedteam.nemessixpaste.app.DesktopPidFileService
import com.destroyedteam.nemessixpaste.clean.CleanScheduler
import com.destroyedteam.nemessixpaste.cli.CliServer
import com.destroyedteam.nemessixpaste.config.AppMetadataRepository
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.DriverFactory
import com.destroyedteam.nemessixpaste.log.NemessixPasteLogger
import com.destroyedteam.nemessixpaste.mcp.McpServer
import com.destroyedteam.nemessixpaste.net.NetworkInterfaceService
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.net.PasteClient
import com.destroyedteam.nemessixpaste.net.ResourcesClient
import com.destroyedteam.nemessixpaste.net.Server
import com.destroyedteam.nemessixpaste.net.TestNetworkInterfaceService
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.path.DesktopPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.rendering.RenderingService
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.task.TaskExecutor
import com.destroyedteam.nemessixpaste.utils.DesktopDeviceUtils
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okio.Path
import okio.Path.Companion.toOkioPath
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * Resolves every service the headless startup and shutdown paths in
 * [com.destroyedteam.nemessixpaste.NemessixPaste] touch against the complete headless Koin
 * assembly ([DesktopModule.modules] with headless = true).
 *
 * This is the regression pin for definition gaps that only surface at
 * runtime on a server: a GUI-only binding referenced from a service that
 * headless mode starts (e.g. DesktopAppUpdateService requiring the
 * uiModule-only DesktopAppWindowManager) crashes the daemon with
 * NoDefinitionFoundException after it has already written its pid file.
 */
class HeadlessStartupResolutionTest {

    private class TempAppPathProvider(
        root: Path,
    ) : AppPathProvider {
        override val userHome: Path = root
        override val pasteAppPath: Path = root
        override val pasteAppJarPath: Path = root
        override val pasteAppExePath: Path = root
        override val pasteUserPath: Path = root

        private val pathProvider = DesktopPathProvider(pasteAppPath, pasteUserPath)

        override fun resolve(
            fileName: String?,
            appFileType: AppFileType,
        ): Path = pathProvider.resolve(fileName, appFileType)
    }

    @Test
    fun testHeadlessStartupAndShutdownServicesResolve(): Unit =
        runBlocking {
            val tempRoot = createTempDirectory("nemessixpaste-headless-di").toOkioPath(normalize = true)
            val platform = getPlatformUtils().platform
            val appPathProvider = TempAppPathProvider(tempRoot)
            val configManager =
                DesktopConfigManager(
                    FilePersist.createOneFilePersist(appPathProvider.resolve("appConfig.json", AppFileType.USER)),
                    DesktopLocaleUtils,
                )
            val desktopModule =
                DesktopModule(
                    appEnv = AppEnv.TEST,
                    appMetadataRepository =
                        AppMetadataRepository(
                            FilePersist.createOneFilePersist(appPathProvider.resolve(".metadata", AppFileType.USER)),
                            DesktopDeviceUtils(platform),
                        ),
                    appPathProvider = appPathProvider,
                    configManager = configManager,
                    nemessixPasteLogger = mockk<NemessixPasteLogger>(relaxed = true),
                    deviceUtils = DesktopDeviceUtils(platform),
                    klogger = KotlinLogging.logger {},
                    platform = platform,
                    headless = true,
                )

            val testOverrides =
                module {
                    single<SecureStore> { mockk(relaxed = true) }
                    single<NetworkInterfaceService> { TestNetworkInterfaceService() }
                }
            val koinApplication =
                koinApplication {
                    allowOverride(true)
                    modules(desktopModule.modules() + testOverrides)
                }
            val koin = koinApplication.koin
            var pasteboardService: PasteboardService? = null
            var syncManager: SyncManager? = null
            var server: Server? = null
            var cliServer: CliServer? = null
            var mcpServer: McpServer? = null
            var pasteClient: PasteClient? = null
            var pasteBonjourService: PasteBonjourService? = null
            var cleanScheduler: CleanScheduler? = null
            var renderingService: RenderingService<String>? = null
            var taskExecutor: TaskExecutor? = null
            var resourcesClient: ResourcesClient? = null
            var driverFactory: DriverFactory? = null

            try {
                // The startApplication() service set on the headless path.
                assertNotNull(koin.get<DesktopConfigManager>())
                assertNotNull(koin.get<NotificationManager>())
                pasteboardService = koin.get()
                assertNotNull(pasteboardService)
                assertNotNull(koin.get<QRCodeGenerator>())
                syncManager = koin.get()
                assertNotNull(syncManager)
                assertNotNull(koin.get<PastePullService>())
                server = koin.get()
                assertNotNull(server)
                cliServer = koin.get()
                assertNotNull(cliServer)
                mcpServer = koin.get()
                assertNotNull(mcpServer)
                pasteClient = koin.get()
                assertNotNull(pasteClient)
                pasteBonjourService = koin.get()
                assertNotNull(pasteBonjourService)
                cleanScheduler = koin.get()
                assertNotNull(cleanScheduler)
                assertNotNull(koin.get<DesktopPidFileService>())
                renderingService = koin.get(named("urlRendering"))
                assertNotNull(renderingService)

                // The shutdownAllServices()/runHeadless() service set on the headless path.
                assertNotNull(koin.get<AppExitService>())
                assertNotNull(koin.get<AppLock>())
                taskExecutor = koin.get()
                assertNotNull(taskExecutor)
                assertNotNull(koin.get<UserDataPathProvider>())
                resourcesClient = koin.get()
                assertNotNull(resourcesClient)
                driverFactory = koin.get()
                assertNotNull(driverFactory)
            } finally {
                runCatching { cleanScheduler?.stop() }
                runCatching { taskExecutor?.shutdown() }
                runCatching { renderingService?.stop() }
                runCatching { pasteboardService?.stop() }
                runCatching { pasteBonjourService?.close() }
                runCatching { server?.stop() }
                runCatching { cliServer?.stop() }
                runCatching { mcpServer?.stop() }
                runCatching { syncManager?.stop() }
                runCatching { pasteClient?.close() }
                runCatching { resourcesClient?.close() }
                runCatching { driverFactory?.closeDriver() }
                koinApplication.close()
                Files.walk(tempRoot.toNioPath()).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
                }
            }
        }
}
