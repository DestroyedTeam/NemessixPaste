package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopFilesTypePlugin
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.File
import java.io.FileFilter
import java.io.FilenameFilter
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsPrivacyAndUncBlockerTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo = AppInfo("win-audit-test", "0.3.4", "test", "testUser")
    private val windowsPlatform = Platform("Windows", "11", 64, "amd64")

    private val dwordZero = byteArrayOf(0, 0, 0, 0)
    private val dwordOne = byteArrayOf(1, 0, 0, 0)

    @Test
    fun `ExcludeClipboardContentFromMonitorProcessing excludes regardless of DWORD value or empty payload`() {
        val format = ClipboardFormats.EXCLUDE_MONITOR_PROCESSING_FORMAT_NAME
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(format),
                dwordValues = mapOf(format to dwordZero),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(format),
                dwordValues = mapOf(format to dwordOne),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(format),
                dwordValues = mapOf(format to null),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(format),
                dwordValues = mapOf(format to ByteArray(0)),
            ),
        )
        assertTrue(WindowClipboard.shouldExcludeClipboard(presentFormatNames = setOf(format)))
    }

    @Test
    fun `CanIncludeInClipboardHistory and CanUploadClipboardContentToCloud exclude when DWORD is zero or unreadable`() {
        val historyFmt = ClipboardFormats.CAN_INCLUDE_IN_CLIPBOARD_HISTORY_FORMAT_NAME
        val cloudFmt = ClipboardFormats.CAN_UPLOAD_TO_CLOUD_FORMAT_NAME

        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt),
                dwordValues = mapOf(historyFmt to dwordZero),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt),
                dwordValues = mapOf(historyFmt to byteArrayOf(0)),
            ),
        )
        assertFalse(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt),
                dwordValues = mapOf(historyFmt to dwordOne),
            ),
        )
        // Fail-closed: when the marker format is present on the clipboard, an unreadable (null)
        // or empty payload cannot prove it is non-zero and must still exclude the snapshot.
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt),
                dwordValues = mapOf(historyFmt to null),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt),
                dwordValues = mapOf(historyFmt to ByteArray(0)),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(cloudFmt),
                dwordValues = emptyMap(),
            ),
        )

        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(cloudFmt),
                dwordValues = mapOf(cloudFmt to dwordZero),
            ),
        )
        assertFalse(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(cloudFmt),
                dwordValues = mapOf(cloudFmt to dwordOne),
            ),
        )
        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt, cloudFmt),
                dwordValues = mapOf(historyFmt to dwordOne, cloudFmt to dwordZero),
            ),
        )
        assertFalse(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf(historyFmt, cloudFmt),
                dwordValues = mapOf(historyFmt to dwordOne, cloudFmt to dwordOne),
            ),
        )
    }

    @Test
    fun `all password manager and concealed presence markers exclude case-insensitively`() {
        val markers =
            listOf(
                ClipboardFormats.CLIPBOARD_VIEWER_IGNORE_FORMAT_NAME,
                ClipboardFormats.CONCEALED_TYPE_FORMAT_NAME,
                ClipboardFormats.TRANSIENT_TYPE_FORMAT_NAME,
                ClipboardFormats.AUTO_GENERATED_TYPE_FORMAT_NAME,
                ClipboardFormats.ONE_PASSWORD_FORMAT_NAME,
                ClipboardFormats.KEEPASS_FORMAT_NAME,
            )
        for (marker in markers) {
            assertTrue(
                WindowClipboard.shouldExcludeClipboard(setOf(marker)),
                "Expected marker '$marker' to exclude clipboard capture",
            )
            assertTrue(
                WindowClipboard.shouldExcludeClipboard(setOf(marker.lowercase())),
                "Expected lowercase marker '${marker.lowercase()}' to exclude clipboard capture",
            )
            assertTrue(
                WindowClipboard.shouldExcludeClipboard(setOf(marker.uppercase())),
                "Expected uppercase marker '${marker.uppercase()}' to exclude clipboard capture",
            )
        }

        assertTrue(
            WindowClipboard.shouldExcludeClipboard(
                presentFormatNames = setOf("CANINCLUDEINCLIPBOARDHISTORY"),
                dwordValues = mapOf("canincludeinclipboardhistory" to dwordZero),
            ),
        )
    }

    @Test
    fun `normal clipboard formats are not excluded`() {
        assertFalse(WindowClipboard.shouldExcludeClipboard(emptySet()))
        assertFalse(
            WindowClipboard.shouldExcludeClipboard(
                setOf("CF_UNICODETEXT", ClipboardFormats.HTML_FORMAT_NAME, ClipboardFormats.PNG_FORMAT_NAME),
            ),
        )
    }

    @Test
    fun `isBlockedWindowsNetworkPath blocks UNC NT-UNC and remote file URIs without touching filesystem`() {
        val blockedPaths =
            listOf(
                "\\\\198.51.100.1\\share\\secret.txt",
                "\\\\server\\share",
                "//198.51.100.1/share/a.txt",
                "\\\\?\\UNC\\server\\share\\a.txt",
                "\\\\?\\unc\\server\\share\\a.txt",
                "\\\\.\\UNC\\server\\share\\a.txt",
                "\\??\\UNC\\server\\share\\a.txt",
                "/??/UNC/server/share/a.txt",
                "file://198.51.100.1/share/a.txt",
                "file://fileserver/share/doc.pdf",
                "FILE://FILESERVER/share/doc.pdf",
                "file:////198.51.100.1/share/a.txt",
                "file://\\\\198.51.100.1\\share\\a.txt",
                "file:///%5C%5C198.51.100.1%5Cshare%5Ca.txt",
                "  \\\\198.51.100.1\\share\\secret.txt  ",
            )
        for (path in blockedPaths) {
            assertTrue(isBlockedWindowsNetworkPath(path), "Expected '$path' to be blocked")
            assertTrue(isWindowsUncPath(path), "Expected isWindowsUncPath('$path') parity")
        }

        val allowedPaths =
            listOf(
                "C:\\Users\\Alice\\doc.txt",
                "\\\\?\\C:\\Users\\Alice\\doc.txt",
                "\\\\.\\D:\\Data\\archive.zip",
                "/Users/alice/doc.txt",
                "file:///C:/Users/Alice/doc.txt",
                "file://localhost/C:/Users/Alice/doc.txt",
                "file://LOCALHOST/C:/Users/Alice/doc.txt",
                "file://127.0.0.1/share/a.txt",
                "file://[::1]/share/a.txt",
                "",
                "   ",
            )
        for (path in allowedPaths) {
            assertFalse(isBlockedWindowsNetworkPath(path), "Expected '$path' to be allowed")
            assertFalse(isWindowsUncPath(path), "Expected isWindowsUncPath('$path') parity")
        }
    }

    @Test
    fun `DesktopFilesTypePlugin skips UNC File immediately with zero filesystem or SMB IO`() =
        runTest {
            withStorage { userDataPaths, configManager ->
                val plugin =
                    DesktopFilesTypePlugin(
                        appInfo = appInfo,
                        configManager = configManager,
                        platform = windowsPlatform,
                        userDataPathProvider = userDataPaths,
                    )
                val uncFile = ForbiddenIoUncFile("\\\\198.51.100.1\\share\\secret.txt")
                val transferable =
                    DesktopReadTransferable(
                        SingleFlavorTransferable(DataFlavor.javaFileListFlavor, listOf(uncFile)),
                    )
                val collector =
                    PasteCollector(
                        itemCount = 1,
                        appInfo = appInfo,
                        pasteDao = mockk(relaxed = true),
                        pasteReleaseService = mockk<PasteReleaseService>(relaxed = true),
                        sourceContext = PasteSourceContext(source = "explorer.exe", remote = false),
                    )
                plugin.createPrePasteItem(0, DesktopFilesTypePlugin.FILE_LIST_ID, transferable, collector)
                plugin.doLoadRepresentation(
                    transferData = listOf(uncFile),
                    pasteId = 1L,
                    itemIndex = 0,
                    identity = DesktopFilesTypePlugin.FILE_LIST_ID,
                    dataFlavor = DataFlavor.javaFileListFlavor.toPasteDataFlavor(),
                    dataFlavorMap = emptyMap(),
                    pasteTransferable = transferable,
                    pasteCollector = collector,
                )

                assertTrue(
                    collector.needUpdateCollectItem(0, DesktopFilesTypePlugin::class),
                    "Pure UNC list must not update collector or trigger file IO",
                )
            }
        }

    @Test
    fun `DesktopFilesTypePlugin filters UNC entries from mixed file list with zero UNC IO`() =
        runTest {
            withStorage { userDataPaths, configManager ->
                val tempDir = Files.createTempDirectory("win-mixed-unc-test").toFile()
                try {
                    val localFile = File(tempDir, "local-note.txt").apply { writeText("safe local content") }
                    val uncFile = ForbiddenIoUncFile("\\\\198.51.100.1\\share\\secret.txt")
                    val plugin =
                        DesktopFilesTypePlugin(
                            appInfo = appInfo,
                            configManager = configManager,
                            platform = windowsPlatform,
                            userDataPathProvider = userDataPaths,
                        )
                    val mixedList = listOf<File>(uncFile, localFile)
                    val transferable =
                        DesktopReadTransferable(
                            SingleFlavorTransferable(DataFlavor.javaFileListFlavor, mixedList),
                        )

                    var updatedItem: PasteItem? = null
                    val collector =
                        PasteCollector(
                            itemCount = 1,
                            appInfo = appInfo,
                            pasteDao = mockk(relaxed = true),
                            pasteReleaseService = mockk(relaxed = true),
                            sourceContext = PasteSourceContext(source = "explorer.exe", remote = false),
                        )
                    plugin.createPrePasteItem(0, DesktopFilesTypePlugin.FILE_LIST_ID, transferable, collector)
                    plugin.doLoadRepresentation(
                        transferData = mixedList,
                        pasteId = 42L,
                        itemIndex = 0,
                        identity = DesktopFilesTypePlugin.FILE_LIST_ID,
                        dataFlavor = DataFlavor.javaFileListFlavor.toPasteDataFlavor(),
                        dataFlavorMap = emptyMap(),
                        pasteTransferable = transferable,
                        pasteCollector = collector,
                    )
                    assertFalse(collector.needUpdateCollectItem(0, DesktopFilesTypePlugin::class))
                    collector.updateCollectItem(0, DesktopFilesTypePlugin::class) { current ->
                        updatedItem = current
                        current
                    }
                    val filesItem = assertIs<FilesPasteItem>(assertNotNull(updatedItem))
                    assertEquals(1, filesItem.relativePathList.size)
                    assertTrue(filesItem.relativePathList.single().endsWith("local-note.txt"))
                } finally {
                    tempDir.deleteRecursively()
                }
            }
        }

    @Test
    fun `sanitizeWindowsCapturedTransferable strips UNC CF_HDROP entries at capture time`() {
        val uncFile = ForbiddenIoUncFile("\\\\198.51.100.1\\share\\secret.txt")
        var blockedCallbackCount = 0

        val pureUncResult =
            sanitizeWindowsCapturedTransferable(
                SingleFlavorTransferable(DataFlavor.javaFileListFlavor, listOf(uncFile)),
            ) { blockedCallbackCount += it }
        assertNull(pureUncResult)
        assertEquals(1, blockedCallbackCount)

        val uncPlusTextDelegate =
            MultiFlavorTransferable(
                linkedMapOf(
                    DataFlavor.javaFileListFlavor to listOf(uncFile),
                    DataFlavor.stringFlavor to "plain note",
                ),
            )
        val sanitizedWithText = assertNotNull(sanitizeWindowsCapturedTransferable(uncPlusTextDelegate))
        assertFalse(sanitizedWithText.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
        assertTrue(sanitizedWithText.isDataFlavorSupported(DataFlavor.stringFlavor))
        assertEquals("plain note", sanitizedWithText.getTransferData(DataFlavor.stringFlavor))
        assertFailsWith<UnsupportedFlavorException> {
            sanitizedWithText.getTransferData(DataFlavor.javaFileListFlavor)
        }

        val localDummy = File("/tmp/local-safe.txt")
        val mixedDelegate =
            SingleFlavorTransferable(DataFlavor.javaFileListFlavor, listOf(uncFile, localDummy))
        val sanitizedMixed = assertNotNull(sanitizeWindowsCapturedTransferable(mixedDelegate))
        assertEquals(listOf(localDummy), sanitizedMixed.getTransferData(DataFlavor.javaFileListFlavor))
    }

    private suspend fun withStorage(block: suspend (UserDataPathProvider, CommonConfigManager) -> Unit) {
        val directory = Files.createTempDirectory("win-privacy-unc-storage")
        try {
            val configManager = mockk<CommonConfigManager>()
            val appConfig = mockk<AppConfig>()
            every { appConfig.useDefaultStoragePath } returns true
            every { appConfig.maxBackupFileSize } returns 32L
            every { configManager.getCurrentConfig() } returns appConfig
            val platformPaths = mockk<PlatformUserDataPathProvider>()
            every { platformPaths.getUserDefaultStoragePath() } returns directory.toOkioPath()
            block(UserDataPathProvider(configManager, platformPaths), configManager)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}

/**
 * Guard [File] test double that fails immediately if any filesystem-probing method is invoked.
 */
private class ForbiddenIoUncFile(
    rawPath: String,
) : File(rawPath) {
    private fun failIo(method: String): Nothing =
        throw AssertionError("Forbidden filesystem/SMB IO '$method' invoked on blocked path: $path")

    override fun exists(): Boolean = failIo("exists")

    override fun isFile(): Boolean = failIo("isFile")

    override fun isDirectory(): Boolean = failIo("isDirectory")

    override fun length(): Long = failIo("length")

    override fun lastModified(): Long = failIo("lastModified")

    override fun canRead(): Boolean = failIo("canRead")

    override fun canWrite(): Boolean = failIo("canWrite")

    override fun getCanonicalPath(): String = failIo("getCanonicalPath")

    override fun getCanonicalFile(): File = failIo("getCanonicalFile")

    override fun list(): Array<String>? = failIo("list")

    override fun list(filter: FilenameFilter?): Array<String>? = failIo("list(FilenameFilter)")

    override fun listFiles(): Array<File>? = failIo("listFiles")

    override fun listFiles(filter: FilenameFilter?): Array<File>? = failIo("listFiles(FilenameFilter)")

    override fun listFiles(filter: FileFilter?): Array<File>? = failIo("listFiles(FileFilter)")
}

private class SingleFlavorTransferable(
    private val flavor: DataFlavor,
    private val value: Any,
) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(flavor)

    override fun isDataFlavorSupported(target: DataFlavor?): Boolean = target == flavor

    override fun getTransferData(target: DataFlavor?): Any =
        if (target == flavor) value else throw UnsupportedFlavorException(target)
}

private class MultiFlavorTransferable(
    private val entries: Map<DataFlavor, Any>,
) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = entries.keys.toTypedArray()

    override fun isDataFlavorSupported(target: DataFlavor?): Boolean = entries.containsKey(target)

    override fun getTransferData(target: DataFlavor?): Any = entries[target] ?: throw UnsupportedFlavorException(target)
}
