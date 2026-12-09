package com.destroyedteam.nemessixpaste

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.application
import androidx.navigation.compose.rememberNavController
import com.destroyedteam.nemessixpaste.app.AppExitService
import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppLaunchState
import com.destroyedteam.nemessixpaste.app.AppLock
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.AppStartUpService
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.DesktopAppSize
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopPidFileService
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.NativeMessagingHostService
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.bootstrap.DesktopBootstrap
import com.destroyedteam.nemessixpaste.clean.CleanScheduler
import com.destroyedteam.nemessixpaste.cli.CLI_ENDPOINT_FILE_NAME
import com.destroyedteam.nemessixpaste.cli.CliReopenClient
import com.destroyedteam.nemessixpaste.cli.CliServer
import com.destroyedteam.nemessixpaste.cli.CliSymlinkService
import com.destroyedteam.nemessixpaste.config.AppMetadataRepository
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.DriverFactory
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.log.DesktopNemessixPasteLogger
import com.destroyedteam.nemessixpaste.mcp.McpServer
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.net.PasteClient
import com.destroyedteam.nemessixpaste.net.ResourcesClient
import com.destroyedteam.nemessixpaste.net.Server
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.GuidePasteDataService
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.path.DesktopAppPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.linux.LinuxAwtIdentity
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.rendering.RenderingService
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.runtime.SyncV4RuntimeService
import com.destroyedteam.nemessixpaste.task.TaskExecutor
import com.destroyedteam.nemessixpaste.ui.DesktopScreenProvider
import com.destroyedteam.nemessixpaste.ui.LocalAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.LocalExitApplication
import com.destroyedteam.nemessixpaste.ui.LocalNavHostController
import com.destroyedteam.nemessixpaste.ui.NemessixPasteWindows
import com.destroyedteam.nemessixpaste.ui.theme.DesktopTheme
import com.destroyedteam.nemessixpaste.utils.DesktopDeviceUtils
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.ioCoroutineDispatcher
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.vinceglb.filekit.FileKit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skiko.SkikoProperties
import org.koin.compose.koinInject
import org.koin.core.KoinApplication
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

class NemessixPaste {

    companion object {

        private val appEnvUtils by lazy { getAppEnvUtils() }

        private val appEnv by lazy { appEnvUtils.getCurrentAppEnv() }

        private val platform by lazy { getPlatformUtils().platform }

        private val appPathProvider by lazy { DesktopAppPathProvider(platform) }

        private val deviceUtils by lazy { DesktopDeviceUtils(platform) }

        private val localeUtils = DesktopLocaleUtils

        private val configFilePersist by lazy {
            FilePersist.createOneFilePersist(
                appPathProvider.resolve("appConfig.json", AppFileType.USER),
            )
        }

        private val metadataFilePersist by lazy {
            FilePersist.createOneFilePersist(
                appPathProvider.resolve(".metadata", AppFileType.USER),
            )
        }

        private val appMetadataRepository by lazy {
            AppMetadataRepository(metadataFilePersist, deviceUtils)
        }

        private val configManager by lazy {
            DesktopConfigManager(configFilePersist, localeUtils)
        }

        private val nemessixPasteLogger by lazy {
            DesktopNemessixPasteLogger(
                appPathProvider.resolve("nemessixpaste.log", AppFileType.LOG).toString(),
                configManager,
            )
        }

        private val logger: KLogger = KotlinLogging.logger {}

        var headless: Boolean = false

        private var launchMinimized: Boolean = false
            private set

        private lateinit var module: DesktopModule

        lateinit var koinApplication: KoinApplication
            private set

        private enum class ManagedService {
            APP_UPDATE,
            CLEAN_SCHEDULER,
            CLI_SERVER,
            DRIVER_FACTORY,
            GLOBAL_LISTENER,
            MCP_SERVER,
            PASTE_CLIENT,
            PASTE_SERVER,
            PASTEBOARD,
            PASTE_BONJOUR,
            RENDERING,
            RESOURCES_CLIENT,
            SYNC_V4_RUNTIME,
            SYNC_MANAGER,
            TASK_EXECUTOR,
            USER_DATA_PATH,
            WINDOW_MANAGER,
        }

        /** Services are registered when startup first resolves them. Shutdown must
         * never use Koin to create a service that was not part of this lifecycle. */
        private val managedServices = ConcurrentHashMap<ManagedService, Any>()

        private fun initModule() {
            module =
                DesktopModule(
                    appEnv,
                    appMetadataRepository,
                    appPathProvider,
                    configManager,
                    nemessixPasteLogger,
                    deviceUtils,
                    logger,
                    platform,
                    headless,
                )
            koinApplication = module.initKoinApplication()
        }

        @Throws(Exception::class)
        private suspend fun startApplication() {
            runCatching {
                if (appEnvUtils.isProduction()) {
                    System.setProperty("jna.library.path", appPathProvider.pasteAppExePath.toString())
                }
                if (!headless) {
                    // Initialize AWT Toolkit to prevent potential deadlock issues
                    java.awt.Toolkit.getDefaultToolkit()
                    if (platform.isLinux()) {
                        LinuxAwtIdentity.configureAppClassName()
                    }
                }

                val koin = koinApplication.koin
                val appLaunchState = koin.get<AppLaunchState>()
                if (appLaunchState.acquiredLock) {
                    if (headless) {
                        // Register as soon as the single-instance lock is held (and
                        // never earlier: a second instance must not run this hook and
                        // delete the running daemon's files): from here on SIGTERM and
                        // the startup-failure exitProcess(1) run the same shutdown
                        // chain even while services are still starting.
                        registerHeadlessShutdownHook()
                    }
                    getManagedService<UserDataPathProvider>(ManagedService.USER_DATA_PATH)
                    getManagedService<DriverFactory>(ManagedService.DRIVER_FACTORY)
                    getManagedService<ResourcesClient>(ManagedService.RESOURCES_CLIENT)
                    val configManager = koin.get<DesktopConfigManager>()
                    val notificationManager = koin.get<NotificationManager>()
                    configManager.notificationManager = notificationManager
                    // Register runtime-toggleable services even when initially
                    // disabled. Settings can start these Koin singletons later,
                    // and shutdown must still perform their ordered cleanup.
                    val pasteboardService =
                        getManagedService<PasteboardService>(ManagedService.PASTEBOARD)
                    if (configManager.getCurrentConfig().enablePasteboardListening) {
                        pasteboardService.start()
                    }
                    koin.get<QRCodeGenerator>()
                    getManagedService<SyncManager>(ManagedService.SYNC_MANAGER).start()
                    koin.getOrNull<SyncV4RuntimeService>()?.let { runtime ->
                        manageService(ManagedService.SYNC_V4_RUNTIME, runtime).start()
                    }
                    koin.get<PastePullService>().init()
                    val pasteServer = getManagedService<Server>(ManagedService.PASTE_SERVER)
                    if (headless) {
                        // A daemon without its sync endpoint is not operational.
                        pasteServer.start()
                    } else {
                        // Preserve the desktop app's degraded mode: local pasteboard
                        // management remains usable when the sync endpoint cannot bind.
                        runCatching { pasteServer.start() }
                            .onFailure { e -> logger.warn(e) { "Sync server unavailable for this session" } }
                    }
                    if (headless) {
                        // The UDS CLI API is the daemon's only control plane, so a
                        // CliServer startup failure is a daemon startup failure
                        // (fail-closed, propagates to the headless exit-1 path).
                        getManagedService<CliServer>(ManagedService.CLI_SERVER).start()
                    } else {
                        // The GUI tolerates a degraded CLI and keeps running.
                        ioCoroutineDispatcher.launch {
                            runCatching {
                                getManagedService<CliServer>(ManagedService.CLI_SERVER).start()
                            }.onFailure { logger.warn { "CLI unavailable for this session" } }
                        }
                    }
                    val mcpServer = getManagedService<McpServer>(ManagedService.MCP_SERVER)
                    if (configManager.getCurrentConfig().enableMcpServer) {
                        ioCoroutineDispatcher.launch {
                            mcpServer.start()
                        }
                    }
                    getManagedService<PasteClient>(ManagedService.PASTE_CLIENT)
                    getManagedService<PasteBonjourService>(ManagedService.PASTE_BONJOUR)
                    val cleanScheduler =
                        getManagedService<CleanScheduler>(ManagedService.CLEAN_SCHEDULER)
                    // CleanScheduler resolves TaskExecutor as a dependency. Record the
                    // existing singleton so its worker scope is closed on shutdown.
                    getManagedService<TaskExecutor>(ManagedService.TASK_EXECUTOR)
                    cleanScheduler.start()
                    koin.get<DesktopPidFileService>().start()

                    if (!headless) {
                        // These only serve an interactive desktop session: OS login-item
                        // autostart would relaunch the GUI app on login, native-messaging
                        // manifests target local browsers, guide pastes are onboarding
                        // content, the CLI symlink probe drives the install prompt and
                        // the extension-page entry, and the update service drives the
                        // in-app update UI (its DesktopAppUpdateService implementation
                        // requires the GUI-only DesktopAppWindowManager binding; server
                        // updates are an OS package-manager concern).
                        // Register the window manager before AppUpdateService resolves it
                        // as a dependency, so partial GUI startup can still stop it.
                        val appWindowManager =
                            getManagedService<DesktopAppWindowManager>(ManagedService.WINDOW_MANAGER)
                        getManagedService<AppUpdateService>(ManagedService.APP_UPDATE).start()
                        val appStartUpService = koin.get<AppStartUpService>()
                        appStartUpService.followConfig()
                        ioCoroutineDispatcher.launch {
                            configManager.config
                                .map { it.enableAutoStartUp }
                                .distinctUntilChanged()
                                .drop(1)
                                .collect { appStartUpService.followConfig() }
                        }
                        koin.get<NativeMessagingHostService>().register()
                        koin.get<GuidePasteDataService>().initData()
                        ioCoroutineDispatcher.launch { koin.get<CliSymlinkService>().refresh() }

                        appWindowManager.startWindowService()
                        koin.get<CliServer>().registerUiReopenHandler {
                            koin.get<DesktopScreenProvider>().reopenManagement {
                                appWindowManager.showMainWindow(WindowTrigger.SYSTEM)
                            }
                        }
                        FileKit.init(appId = AppName)
                    }

                    ioCoroutineDispatcher.launch {
                        val jobs =
                            listOf(
                                async(ioDispatcher) {
                                    getManagedService<RenderingService<String>>(
                                        service = ManagedService.RENDERING,
                                        qualifier = named("urlRendering"),
                                    ).start()
                                },
                            )

                        jobs.awaitAll()
                    }
                } else {
                    // The lock loser never starts services. A GUI invocation asks the
                    // owner's existing local-only CLI socket to queue a safe reopen.
                    // Headless conflicts remain nonzero for service managers.
                    if (headless) {
                        val runningPid = readRunningPid()?.let { " (pid $it)" }.orEmpty()
                        System.err.println(
                            "Error: another NemessixPaste instance is already running$runningPid. " +
                                "Only one NemessixPaste process (desktop app or headless daemon) can run per user.",
                        )
                        exitProcess(1)
                    }
                    if (launchMinimized) exitProcess(0)
                    val config = configManager.getCurrentConfig()
                    val dataRoot =
                        if (config.useDefaultStoragePath) {
                            appPathProvider.pasteUserPath.toNioPath()
                        } else {
                            java.nio.file.Path
                                .of(config.storagePath)
                                .toAbsolutePath()
                                .normalize()
                        }
                    val queued =
                        CliReopenClient().request(
                            dataRoot.resolve(CLI_ENDPOINT_FILE_NAME),
                            appPathProvider.pasteUserPath.resolve(DesktopPidFileService.PID_FILE_NAME).toNioPath(),
                        )
                    if (!queued) {
                        logger.warn {
                            "Running instance could not queue a GUI reopen; no second services were started."
                        }
                    }
                    exitProcess(if (queued) 0 else 1)
                }
            }.onFailure { e ->
                logger.error(e) { "Cannot start NemessixPaste" }
                if (headless) {
                    // exitProcess(1) triggers the headless shutdown hook (registered
                    // once the lock was acquired), which runs the full cleanup chain;
                    // before lock acquisition there is nothing to clean up.
                    System.err.println("Error: NemessixPaste failed to start in headless mode: ${e.message}")
                    exitProcess(1)
                }
                showStartupFailureDialog(e)
                exitProcess(1)
            }
        }

        private fun showStartupFailureDialog(error: Throwable) {
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName.orEmpty()
            val platformHint =
                when {
                    platform.isMacos() ->
                        "\n\nLocal development builds use a build-bound signature. If macOS asked for " +
                            "access to the login keychain, reopen NemessixPaste and approve that request; " +
                            "the installer never creates or unlocks a separate keychain."
                    platform.isLinux() ->
                        "\n\nCheck the application log under ~/.local/share/.nemessixpaste/logs " +
                            "and verify your desktop keyring / display session is available."
                    else -> ""
                }
            val message =
                "NemessixPaste could not start.\n\n$detail\n\n" +
                    "The existing clipboard data was left in place.$platformHint"
            System.err.println(message)
            if (headless) return

            runCatching {
                val showDialog =
                    Runnable {
                        javax.swing.JOptionPane.showMessageDialog(
                            null,
                            message,
                            "NemessixPaste",
                            javax.swing.JOptionPane.ERROR_MESSAGE,
                        )
                    }
                if (java.awt.EventQueue.isDispatchThread()) {
                    showDialog.run()
                } else {
                    java.awt.EventQueue.invokeAndWait(showDialog)
                }
            }
        }

        private fun readRunningPid(): String? =
            runCatching {
                koinApplication.koin
                    .get<DesktopPidFileService>()
                    .pidFilePath
                    .toFile()
                    .readText()
                    .trim()
                    .takeIf { it.isNotEmpty() }
            }.getOrNull()

        private suspend fun exitNemessixPasteApplication(
            exitMode: ExitMode,
            exitApplication: () -> Unit,
        ) {
            val koin = koinApplication.koin
            val appExitService = koin.get<AppExitService>()
            appExitService.beforeExitList.forEach {
                it.invoke()
            }

            shutdownAllServices()

            appExitService.beforeReleaseLockList.forEach { it.invoke() }
            logger.info { "beforeReleaseLockList execution completed" }
            koin.get<AppLock>().releaseLock()
            logger.info { "AppLock release completed" }
            if (!headless && exitMode == ExitMode.MIGRATION) {
                val appWindowManager = koin.get<DesktopAppWindowManager>()
                appWindowManager.hideMainWindow()
            }
            exitApplication()
        }

        private suspend fun shutdownAllServices() {
            // Stop managed Sync v4 before the paste server and legacy sync manager so
            // no new encrypted session can race the transport shutdown.
            stopManagedService<SyncV4RuntimeService>(
                ManagedService.SYNC_V4_RUNTIME,
                "SyncV4RuntimeService",
            ) { it.stop() }
            withTimeoutOrNull(5.seconds) {
                supervisorScope {
                    val jobs =
                        buildList {
                            add(
                                async {
                                    stopManagedService<TaskExecutor>(
                                        ManagedService.TASK_EXECUTOR,
                                        "TaskExecutor",
                                    ) { it.shutdown() }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<RenderingService<String>>(
                                        service = ManagedService.RENDERING,
                                        serviceName = "RenderingService",
                                    ) { it.stop() }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<PasteboardService>(
                                        ManagedService.PASTEBOARD,
                                        "PasteboardService",
                                    ) { it.shutdown() }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<PasteBonjourService>(
                                        ManagedService.PASTE_BONJOUR,
                                        "PasteBonjourService",
                                    ) { it.close() }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<Server>(ManagedService.PASTE_SERVER, "PasteServer") {
                                        it.stop()
                                    }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<CliServer>(ManagedService.CLI_SERVER, "CliServer") {
                                        it.stop()
                                    }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<McpServer>(ManagedService.MCP_SERVER, "McpServer") {
                                        it.stop()
                                    }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<SyncManager>(ManagedService.SYNC_MANAGER, "SyncManager") {
                                        it.stop()
                                    }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<CleanScheduler>(
                                        ManagedService.CLEAN_SCHEDULER,
                                        "CleanPasteScheduler",
                                    ) { it.stop() }
                                },
                            )
                            if (!headless) {
                                add(
                                    async {
                                        stopManagedService<AppUpdateService>(
                                            ManagedService.APP_UPDATE,
                                            "AppUpdateService",
                                        ) { it.stop() }
                                    },
                                )
                                add(
                                    async {
                                        stopManagedService<DesktopAppWindowManager>(
                                            ManagedService.WINDOW_MANAGER,
                                            "DesktopAppWindowManager",
                                        ) {
                                            it.stopWindowService()
                                        }
                                    },
                                )
                                add(
                                    async {
                                        stopManagedService<GlobalListener>(
                                            ManagedService.GLOBAL_LISTENER,
                                            "GlobalListener",
                                        ) { it.stop() }
                                    },
                                )
                            }
                            add(
                                async {
                                    stopManagedService<UserDataPathProvider>(
                                        ManagedService.USER_DATA_PATH,
                                        "UserDataPathProvider",
                                    ) { it.cleanTemp() }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<PasteClient>(ManagedService.PASTE_CLIENT, "PasteClient") {
                                        it.close()
                                    }
                                },
                            )
                            add(
                                async {
                                    stopManagedService<ResourcesClient>(
                                        ManagedService.RESOURCES_CLIENT,
                                        "ResourcesClient",
                                    ) { it.close() }
                                },
                            )
                        }

                    jobs.awaitAll()
                }
            }

            runCatching {
                stopManagedService<DriverFactory>(ManagedService.DRIVER_FACTORY, "DriverFactory") {
                    it.closeDriver()
                }
            }
        }

        private inline fun <reified T : Any> getManagedService(
            service: ManagedService,
            qualifier: Qualifier? = null,
        ): T =
            koinApplication.koin.get<T>(qualifier = qualifier).also { instance ->
                managedServices[service] = instance
            }

        private fun <T : Any> manageService(
            service: ManagedService,
            instance: T,
        ): T = instance.also { managedServices[service] = it }

        private inline fun <reified T : Any> stopManagedService(
            service: ManagedService,
            serviceName: String,
            stopAction: (T) -> Unit,
        ) {
            val instance = managedServices.remove(service) as? T ?: return
            runCatching {
                stopAction(instance)
            }.onSuccess {
                logger.info { "$serviceName stop completed" }
            }.onFailure { e ->
                logger.error(e) { "Error stopping $serviceName" }
            }
        }

        private val headlessLatch = java.util.concurrent.CountDownLatch(1)

        private val headlessShutdownStarted =
            java.util.concurrent.atomic
                .AtomicBoolean(false)

        /**
         * The daemon counterpart of [exitNemessixPasteApplication]: runs the exit
         * hooks around [shutdownAllServices] and releases the lock. Idempotent,
         * and each step is guarded, so the SIGTERM hook and the startup-failure
         * path cannot double-clean and one failing step cannot skip the rest.
         */
        private fun headlessShutdown() {
            if (!headlessShutdownStarted.compareAndSet(false, true)) {
                return
            }
            val koin = koinApplication.koin
            val appExitService = runCatching { koin.get<AppExitService>() }.getOrNull()
            appExitService?.beforeExitList?.forEach { hook ->
                runCatching { hook.invoke() }
                    .onFailure { e -> logger.error(e) { "beforeExit hook failed" } }
            }
            runCatching { runBlocking { shutdownAllServices() } }
                .onFailure { e -> logger.error(e) { "shutdownAllServices failed" } }
            appExitService?.beforeReleaseLockList?.forEach { hook ->
                runCatching { hook.invoke() }
                    .onFailure { e -> logger.error(e) { "beforeReleaseLock hook failed" } }
            }
            runCatching { koin.get<AppLock>().releaseLock() }
                .onFailure { e -> logger.error(e) { "releaseLock failed" } }
        }

        private fun registerHeadlessShutdownHook() {
            Runtime.getRuntime().addShutdownHook(
                Thread {
                    logger.info { "Shutdown signal received" }
                    headlessShutdown()
                    headlessLatch.countDown()
                },
            )
        }

        private fun runHeadless() {
            logger.info { "Running in headless mode" }
            headlessLatch.await()
        }

        @OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
        @JvmStatic
        fun main(args: Array<String>) {
            launchMinimized = args.contains("--minimize")
            headless = args.contains("--headless") || java.awt.GraphicsEnvironment.isHeadless()
            runCatching {
                DesktopBootstrap.preClassLoad(
                    appPathProvider = appPathProvider,
                    metadataFilePersist = metadataFilePersist,
                    configFilePersist = configFilePersist,
                )
                DesktopBootstrap.preStart(logger)
                initModule()
            }.onFailure { error ->
                showStartupFailureDialog(error)
                exitProcess(1)
            }

            logger.info { "Starting NemessixPaste${if (headless) " (headless)" else ""}" }
            runBlocking { startApplication() }
            logger.info { "NemessixPaste started" }

            if (headless) {
                runHeadless()
            } else {
                // Reading SkikoProperties loads skiko; keep it off the headless path.
                logger.info { "SkikoProperties.renderApi=${SkikoProperties.renderApi}" }

                application {
                    val appWindowManager = koinInject<DesktopAppWindowManager>()
                    val appSize = koinInject<DesktopAppSize>()
                    val globalListener =
                        manageService(ManagedService.GLOBAL_LISTENER, koinInject<GlobalListener>())

                    val appSizeValue by appSize.appSizeValue.collectAsState()

                    var exiting by remember { mutableStateOf(false) }

                    val exitApplication: (ExitMode) -> Unit = { mode ->
                        exiting = true
                        if (mode == ExitMode.EXIT || mode == ExitMode.RESTART) {
                            appWindowManager.hideMainWindow()
                        }
                        appWindowManager.hideSearchWindow()
                        ioCoroutineDispatcher.launch {
                            exitNemessixPasteApplication(mode) { exitApplication() }
                        }
                    }

                    val navController = rememberNavController()

                    LaunchedEffect(Unit) {
                        if (!globalListener.isRegistered()) {
                            globalListener.start()
                        }
                    }

                    CompositionLocalProvider(
                        LocalAppSizeValueState provides appSizeValue,
                        LocalDesktopAppSizeValueState provides appSizeValue,
                        LocalExitApplication provides exitApplication,
                        LocalNavHostController provides navController,
                    ) {
                        DesktopTheme {
                            NemessixPasteWindows(exiting, launchMinimized)
                        }
                    }
                }
            }
        }
    }
}
