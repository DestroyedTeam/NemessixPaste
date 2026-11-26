package com.destroyedteam.nemessixpaste.cli

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.PasteTagDao
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.paste.PasteContentEditor
import com.destroyedteam.nemessixpaste.paste.PasteDataHelper
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.test.IntegrationTest
import com.sun.jna.platform.win32.Advapi32Util
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Real local UDS transport; success only proves the GUI callback was queued. */
@IntegrationTest
class CliReopenClientTest {
    private fun createPrivateDirectory(path: Path): Path =
        Files.createDirectories(path).also {
            // Windows service-account temp directories can inherit broad grants.
            // The success fixture must meet the production trust boundary; never
            // weaken endpoint validation to accommodate the build user's TEMP.
            Files.getFileAttributeView(path, AclFileAttributeView::class.java)?.let { view ->
                val user = path.fileSystem.userPrincipalLookupService.lookupPrincipalByName(Advapi32Util.getUserName())
                view.acl =
                    listOf(
                        AclEntry
                            .newBuilder()
                            .setType(AclEntryType.ALLOW)
                            .setPrincipal(user)
                            .setPermissions(AclEntryPermission.entries.toSet())
                            .setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT)
                            .build(),
                    )
            }
        }

    private fun writeOwnerPid(
        path: Path,
        pid: Long,
    ) {
        Files.writeString(path, pid.toString())
        if (path.fileSystem.supportedFileAttributeViews().contains("posix")) {
            // Match the private production lock file even on systems with umask 0002.
            Files.setPosixFilePermissions(
                path,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private fun createServer(
        userDataDir: Path,
        socketBaseDir: Path,
    ): Pair<CliServer, CliEndpointFile> {
        val configManager = mockk<DesktopConfigManager>()
        every { configManager.getCurrentConfig() } returns DesktopAppConfig(language = "en")
        val pathConfigManager = mockk<CommonConfigManager>()
        every { pathConfigManager.getCurrentConfig() } returns DesktopAppConfig(language = "en")
        val platformProvider =
            object : PlatformUserDataPathProvider {
                override fun getUserDefaultStoragePath() = userDataDir.toFile().toOkioPath()
            }
        val userDataPathProvider = UserDataPathProvider(pathConfigManager, platformProvider)
        val endpointFile = CliEndpointFile(userDataPathProvider)

        val pasteDao = mockk<PasteDao>()
        coEvery { pasteDao.getActiveCount() } returns 3L
        val syncRuntimeInfoDao = mockk<SyncRuntimeInfoDao>()
        coEvery { syncRuntimeInfoDao.getAllSyncRuntimeInfos() } returns listOf()

        val server =
            CliServer(
                appInfo =
                    AppInfo(
                        appInstanceId = "test-instance",
                        appVersion = "2.1.7.9999",
                        appRevision = "Unknown",
                        userName = "tester",
                    ),
                cliPairingService = mockk<CliPairingService>(),
                configManager = configManager,
                cliEndpointFile = endpointFile,
                supportsPasteCopy = true,
                pasteboardService = mockk<PasteboardService>(),
                pasteDao = pasteDao,
                pasteDataHelper = PasteDataHelper(DefaultPasteItemReader()),
                pasteItemReader = DefaultPasteItemReader(),
                pasteReleaseService = mockk<PasteReleaseService>(),
                pasteTagDao = mockk<PasteTagDao>(),
                searchContentService = mockk<SearchContentService>(),
                syncRuntimeInfoDao = syncRuntimeInfoDao,
                pasteContentEditor = mockk<PasteContentEditor>(),
                taskSubmitter = mockk<TaskSubmitter>(),
                userDataPathProvider = userDataPathProvider,
                socketBaseDir = socketBaseDir,
            )
        return server to endpointFile
    }

    @Test
    fun `existing socket rejects missing GUI and mismatched instance then queues reopen`() =
        runBlocking {
            val data = createPrivateDirectory(Files.createTempDirectory("reopen-data"))
            val sockets = Path.of(System.getProperty("java.io.tmpdir"), "ro-${(100000..999999).random()}")
            createPrivateDirectory(sockets)
            val (server, file) = createServer(data, sockets)
            val pidPath = data.resolve("owner.pid")
            writeOwnerPid(pidPath, ProcessHandle.current().pid())
            val diagnostics = mutableListOf<String>()
            val client = CliReopenClient(timeoutMillis = 650, trustDiagnostic = diagnostics::add)
            var queued = 0
            try {
                server.start()
                // The server exists but no interactive window manager is registered.
                assertFalse(client.request(file.getPath(), pidPath))
                server.registerUiReopenHandler { queued++ }
                assertTrue(client.request(file.getPath(), pidPath), diagnostics.joinToString())
                assertEquals(1, queued)
                if (pidPath.fileSystem.supportedFileAttributeViews().contains("posix")) {
                    Files.setPosixFilePermissions(
                        pidPath,
                        setOf(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.GROUP_WRITE,
                        ),
                    )
                    assertFalse(
                        client.request(file.getPath(), pidPath),
                        "group-writable PID file must not activate a window",
                    )
                    assertEquals(1, queued)
                }
                writeOwnerPid(pidPath, Long.MAX_VALUE)
                assertFalse(client.request(file.getPath(), pidPath))
                assertEquals(1, queued, "another app-lock owner must not be activated")
                writeOwnerPid(pidPath, ProcessHandle.current().pid())
                val endpoint = Json.decodeFromString<CliEndpoint>(Files.readString(file.getPath()))
                file.write(endpoint.copy(appInstanceId = "wrong-instance"))
                assertFalse(client.request(file.getPath(), pidPath))
                assertEquals(1, queued, "wrong instance must not invoke the GUI callback")
                file.write(endpoint)
                assertTrue(client.request(file.getPath(), pidPath))
                assertEquals(2, queued)
            } finally {
                server.stop()
                data.toFile().deleteRecursively()
                sockets.toFile().deleteRecursively()
            }
        }

    @Test
    fun `stale endpoint and unsafe permissions never send a reopen`() =
        runBlocking {
            val data = createPrivateDirectory(Files.createTempDirectory("reopen-data"))
            val sockets = Path.of(System.getProperty("java.io.tmpdir"), "ro-${(100000..999999).random()}")
            createPrivateDirectory(sockets)
            val (server, file) = createServer(data, sockets)
            val pidPath = data.resolve("owner.pid")
            writeOwnerPid(pidPath, ProcessHandle.current().pid())
            val diagnostics = mutableListOf<String>()
            val client = CliReopenClient(timeoutMillis = 300, trustDiagnostic = diagnostics::add)
            try {
                server.start()
                val endpoint = Json.decodeFromString<CliEndpoint>(Files.readString(file.getPath()))
                assertTrue(client.readTrustedEndpoint(file.getPath()) != null, diagnostics.joinToString())
                file.write(endpoint.copy(pid = Long.MAX_VALUE))
                assertEquals(null, client.readTrustedEndpoint(file.getPath()))
                file.write(endpoint.copy(apiVersion = CLI_API_VERSION + 1))
                assertEquals(null, client.readTrustedEndpoint(file.getPath()))
                file.write(endpoint)
                if (file
                        .getPath()
                        .fileSystem
                        .supportedFileAttributeViews()
                        .contains("posix")
                ) {
                    Files.setPosixFilePermissions(
                        file.getPath(),
                        setOf(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OTHERS_READ,
                        ),
                    )
                    assertEquals(null, client.readTrustedEndpoint(file.getPath()))
                }
            } finally {
                server.stop()
                assertFalse(client.request(file.getPath(), pidPath))
                data.toFile().deleteRecursively()
                sockets.toFile().deleteRecursively()
            }
        }
}
