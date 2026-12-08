package com.destroyedteam.nemessixpaste.cli

import com.destroyedteam.nemessixpaste.app.AppEnv
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.PasteTagDao
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.paste.PasteContentEditor
import com.destroyedteam.nemessixpaste.paste.PasteDataHelper
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import kotlin.time.Duration.Companion.milliseconds

internal fun cliSocketDirectoryName(userName: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(userName.toByteArray(Charsets.UTF_8))
    val suffix = digest.take(8).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    return "np-$suffix"
}

/**
 * Local-only HTTP API for the CLI, served over a Unix domain socket.
 *
 * Access control model (design D2): the socket has no TCP port, so it is
 * unreachable from the network; the socket file (0600) and its parent
 * directory (0700, ownership-verified) keep other local users out. Same-user
 * processes are inside the trust boundary — they can already read the
 * database files directly.
 *
 * Runs as an independent CIO server so the Netty sync server stays untouched.
 * On successful start it publishes [CliEndpoint] via [CliEndpointFile]; the
 * CLI discovers the socket exclusively through that file.
 */
class CliServer(
    private val appInfo: AppInfo,
    private val cliPairingService: CliPairingService,
    private val configManager: DesktopConfigManager,
    private val cliEndpointFile: CliEndpointFile,
    private val supportsPasteCopy: Boolean,
    private val pasteboardService: PasteboardService,
    private val pasteDao: PasteDao,
    private val pasteDataHelper: PasteDataHelper,
    private val pasteItemReader: PasteItemReader,
    private val pasteReleaseService: PasteReleaseService,
    private val pasteTagDao: PasteTagDao,
    private val searchContentService: SearchContentService,
    private val syncRuntimeInfoDao: SyncRuntimeInfoDao,
    private val pasteContentEditor: PasteContentEditor,
    private val taskSubmitter: TaskSubmitter,
    private val userDataPathProvider: UserDataPathProvider,
    private val socketBaseDir: Path = Paths.get(System.getProperty("java.io.tmpdir")),
    private val cliSyncGroupV4Service: CliSyncGroupV4Service? = null,
) {

    companion object {
        // macOS limits sun_path to 104 bytes; leave headroom
        private const val MAX_SOCKET_PATH_BYTES = 100

        private val SOCKET_READY_POLL_INTERVAL = 50.milliseconds
        private const val SOCKET_READY_MAX_POLLS = 100

        private val socketFileName: String
            get() {
                val appEnv = getAppEnvUtils().getCurrentAppEnv()
                return if (appEnv == AppEnv.PRODUCTION) {
                    "cli.sock"
                } else {
                    // Keep dev/test instances from hijacking the production socket
                    "cli-${appEnv.name.lowercase()}.sock"
                }
            }
    }

    private val logger = KotlinLogging.logger {}

    // start() is launched fire-and-forget at app startup; the mutex plus the
    // stopRequested flag keep a concurrent shutdown from racing it (stop would
    // otherwise run first and the late start would leave a stale socket and
    // endpoint file behind)
    private val lifecycleMutex = Mutex()

    private var stopRequested = false

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    private var socketPath: Path? = null

    // Registered only after the lock-owning GUI initialized its window manager.
    // A headless daemon deliberately leaves this absent and refuses UI requests.
    @Volatile private var uiReopenHandler: (() -> Unit)? = null

    fun registerUiReopenHandler(handler: () -> Unit) {
        uiReopenHandler = handler
    }

    /**
     * Starts the CLI server. On failure the partially created resources are
     * cleaned up and the failure is rethrown: callers decide whether a missing
     * CLI control plane is fatal (headless daemon) or a degraded-but-running
     * state (GUI).
     */
    suspend fun start() {
        withContext(ioDispatcher) {
            lifecycleMutex.withLock {
                if (stopRequested) {
                    logger.info { "CLI server start skipped: stop already requested" }
                    return@withLock
                }
                runCatching {
                    val socket = resolveSocketPath()
                    Files.deleteIfExists(socket)
                    socketPath = socket
                    server =
                        embeddedServer(
                            CIO,
                            configure = {
                                unixConnector(socket.toString())
                            },
                        ) {
                            cliServerModule()
                        }.start(wait = false)
                    awaitSocketFile(socket)
                    restrictSocketToOwner(socket)
                    cliEndpointFile.write(
                        CliEndpoint(
                            pid = ProcessHandle.current().pid(),
                            socketPath = socket.toString(),
                            apiVersion = CLI_API_VERSION,
                            appInstanceId = appInfo.appInstanceId,
                        ),
                    )
                    logger.info { "CLI server started on unix socket $socket" }
                }.onFailure { e ->
                    logger.error(e) { "Failed to start CLI server" }
                    cleanup()
                    throw e
                }
            }
        }
    }

    suspend fun stop() {
        withContext(ioDispatcher) {
            lifecycleMutex.withLock {
                stopRequested = true
                runCatching {
                    cleanup()
                    logger.info { "CLI server stopped" }
                }.onFailure { e ->
                    logger.error(e) { "Failed to stop CLI server" }
                }
            }
        }
    }

    private fun cleanup() {
        uiReopenHandler = null
        cliEndpointFile.delete()
        runCatching { server?.stop() }
        server = null
        socketPath?.let { runCatching { Files.deleteIfExists(it) } }
        socketPath = null
    }

    private fun Application.cliServerModule() {
        install(ContentNegotiation) {
            // ignoreUnknownKeys keeps the add-only DTO contract workable: a
            // newer CLI may send fields this app version does not know yet
            json(
                Json {
                    encodeDefaults = true
                    ignoreUnknownKeys = true
                },
            )
        }
        install(StatusPages) {
            exception<Throwable> { call, cause ->
                call.respond(
                    HttpStatusCode.InternalServerError,
                    CliMessageDto(cause.message ?: "Internal error"),
                )
            }
        }
        routing {
            post("/cli/ui/reopen") {
                if (call.request.headers[CLI_REOPEN_INSTANCE_HEADER] != appInfo.appInstanceId ||
                    call.request.headers[CLI_REOPEN_PID_HEADER] != ProcessHandle.current().pid().toString()
                ) {
                    call.respond(HttpStatusCode.Conflict, CliMessageDto("Instance does not match."))
                    return@post
                }
                val handler = uiReopenHandler
                if (handler == null) {
                    call.respond(HttpStatusCode.ServiceUnavailable, CliMessageDto("Interactive UI is unavailable."))
                    return@post
                }
                handler()
                // This acknowledges queueing, not native window focus or paint completion.
                call.respond(HttpStatusCode.Accepted, CliReopenResponse(appInfo.appInstanceId))
            }
            cliRouting(
                appInfo = appInfo,
                cliPairingService = cliPairingService,
                configManager = configManager,
                supportsPasteCopy = supportsPasteCopy,
                pasteboardService = pasteboardService,
                pasteDao = pasteDao,
                pasteDataHelper = pasteDataHelper,
                pasteItemReader = pasteItemReader,
                pasteReleaseService = pasteReleaseService,
                pasteTagDao = pasteTagDao,
                searchContentService = searchContentService,
                syncRuntimeInfoDao = syncRuntimeInfoDao,
                pasteContentEditor = pasteContentEditor,
                taskSubmitter = taskSubmitter,
                userDataPathProvider = userDataPathProvider,
                cliSyncGroupV4Service = cliSyncGroupV4Service,
            )
        }
    }

    /**
     * The socket lives in a short per-user temp directory instead of the user
     * data path: sun_path is limited to ~104 bytes on macOS and a custom
     * storagePath could exceed it. The directory must be owned by the current
     * user with 0700 so that no other local user can pre-create it and plant a
     * fake socket (relevant on Linux where /tmp is shared).
     */
    private fun resolveSocketPath(): Path {
        val userName = System.getProperty("user.name")
        val socketDir = socketBaseDir.resolve(cliSocketDirectoryName(userName))

        Files.createDirectories(socketDir)
        if (supportsPosixPermissions(socketDir)) {
            // Fail closed: on shared /tmp another local user could have
            // pre-created this directory to plant a fake socket. The ownership
            // check must NOT depend on chmod succeeding — a foreign-owned
            // directory makes chmod fail with EPERM, which must surface as a
            // refusal, never as a silently skipped check.
            val owner = Files.getOwner(socketDir).name
            check(owner == userName) {
                "CLI socket directory $socketDir is owned by '$owner', not '$userName'; refusing to start"
            }
            Files.setPosixFilePermissions(
                socketDir,
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
            )
        }

        val socket = socketDir.resolve(socketFileName)
        check(socket.toString().toByteArray(Charsets.UTF_8).size <= MAX_SOCKET_PATH_BYTES) {
            "CLI socket path too long for sun_path: $socket"
        }
        return socket
    }

    private fun supportsPosixPermissions(path: Path): Boolean =
        path.fileSystem.supportedFileAttributeViews().contains("posix")

    private suspend fun awaitSocketFile(socket: Path) {
        repeat(SOCKET_READY_MAX_POLLS) {
            if (Files.exists(socket)) {
                return
            }
            delay(SOCKET_READY_POLL_INTERVAL)
        }
        error("CLI socket file $socket did not appear after engine start")
    }

    private fun restrictSocketToOwner(socket: Path) {
        runCatching {
            Files.setPosixFilePermissions(
                socket,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }.onFailure {
            // Windows: no POSIX permissions on AF_UNIX socket files; the
            // per-user temp directory ACL restricts access instead
        }
    }
}
