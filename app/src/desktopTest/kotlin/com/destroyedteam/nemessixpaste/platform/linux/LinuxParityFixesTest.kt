package com.destroyedteam.nemessixpaste.platform.linux

import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.AppExitService
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.DesktopPidFileService
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.image.DesktopImageHandler
import com.destroyedteam.nemessixpaste.paste.DesktopPasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableConsumer
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.LinuxDirectBytesTransferable
import com.destroyedteam.nemessixpaste.paste.LinuxLargePayloadTransferable
import com.destroyedteam.nemessixpaste.paste.LinuxPasteboardService
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.process.DistinctPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.FilesToImagesPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopFilesTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.linux.api.WMCtrl
import com.destroyedteam.nemessixpaste.ui.base.linuxShowItemsCommand
import com.destroyedteam.nemessixpaste.ui.computeBubbleWindowY
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxParityFixesTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo = AppInfo("linux-parity-test", "0.0.1", "test", "testUser")
    private val linuxPlatform = Platform(Platform.LINUX, "test", 64, "test")

    @Test
    fun `parseWmClassBytes handles standard, single-string, malformed, and empty values safely`() {
        assertEquals(
            Pair("nemessixpaste", "NemessixPaste"),
            WMCtrl.parseWmClassBytes("nemessixpaste\u0000NemessixPaste\u0000".encodeToByteArray()),
        )
        assertEquals(
            Pair("OnlyInstance", "OnlyInstance"),
            WMCtrl.parseWmClassBytes("OnlyInstance\u0000".encodeToByteArray()),
        )
        assertEquals(
            Pair("NoNul", "NoNul"),
            WMCtrl.parseWmClassBytes("NoNul".encodeToByteArray()),
        )
        assertNull(WMCtrl.parseWmClassBytes(ByteArray(0)))
        assertNull(WMCtrl.parseWmClassBytes(byteArrayOf(0, 0)))
    }

    @Test
    fun `LinuxAwtIdentity returns false gracefully for non-XToolkit`() {
        val fakeToolkit = mockk<Toolkit>(relaxed = true)
        assertFalse(LinuxAwtIdentity.configureAppClassName("NemessixPaste") { fakeToolkit })
    }

    @Test
    fun `linuxShowItemsCommand builds percent-encoded FileManager1 ShowItems call`() {
        val file = File("/tmp/dir/测试 #1 + O'Brien %20 🚀.txt")
        val cmd = linuxShowItemsCommand(file)
        assertEquals("gdbus", cmd[0])
        assertEquals("org.freedesktop.FileManager1.ShowItems", cmd[8])
        val uriArg = cmd[9]
        assertTrue(uriArg.startsWith("['file:///"), "Expected file:/// GVariant array, got $uriArg")
        assertTrue(uriArg.endsWith("']"))
        assertFalse(uriArg.contains("O'Brien"), "Single quotes must be percent-encoded")
        assertTrue(uriArg.contains("%27"))
        assertTrue(uriArg.contains("%E6%B5%8B%E8%AF%95"))
        assertTrue(uriArg.contains("%231"))
        assertTrue(uriArg.contains("%2520"))
    }

    @Test
    fun `Linux PNG capture prefers lossless PNG bytes over larger AWT re-encode and replays byte-exact`() =
        runTest {
            withStorage { paths ->
                val image =
                    BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).apply {
                        for (x in 0 until width) {
                            for (y in 0 until height) {
                                setRGB(
                                    x,
                                    y,
                                    (0x80 shl 24) or (x * 16 shl 16) or (y * 16 shl 8) or 0x55,
                                )
                            }
                        }
                    }
                val basePng = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
                val losslessPng = injectTextChunk(basePng, "Comment", "LinuxLosslessMarker")
                val pngFlavor = DataFlavor("image/png;class=java.io.InputStream", "image/png")
                val javaImageFlavor = DataFlavor("image/x-java-image;class=java.awt.Image", "image/x-java-image")

                val transferable =
                    object : Transferable {
                        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(javaImageFlavor, pngFlavor)

                        override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in transferDataFlavors

                        override fun getTransferData(flavor: DataFlavor?): Any =
                            when (flavor) {
                                pngFlavor -> ByteArrayInputStream(losslessPng)
                                javaImageFlavor -> image
                                else -> error("Unsupported flavor")
                            }
                    }

                val dao = mockk<PasteDao>(relaxed = true)
                coEvery { dao.createPasteData(any()) } returns 1L
                val release = mockk<PasteReleaseService>(relaxed = true)
                val plugin = DesktopImageTypePlugin(appInfo, DesktopImageHandler, linuxPlatform, paths)
                val consumer = DesktopTransferableConsumer(appInfo, dao, release, listOf(plugin))
                consumer
                    .consume(
                        DesktopReadTransferable(transferable),
                        PasteSourceContext("Firefox", false),
                    ).getOrThrow()

                val captured = slot<List<PasteItem>>()
                coVerify(exactly = 1) { release.releaseLocalPasteData(1L, capture(captured), null) }
                val retained =
                    assertIs<ImagesPasteItem>(
                        DistinctPlugin(paths)
                            .process(PasteCoordinate(1L, appInfo.appInstanceId), captured.captured, "Firefox")
                            .single(),
                    )
                val storedBytes =
                    retained
                        .getFilePaths(paths)
                        .single()
                        .toFile()
                        .readBytes()
                assertContentEquals(losslessPng, storedBytes, "Stored PNG must preserve original lossless bytes")

                val output = LinkedHashMap<PasteDataFlavor, Any>()
                plugin.buildTransferable(retained, false, output)
                val flavors = output.keys.map { (it as DesktopPasteDataFlavor).dataFlavor }
                val pngIndex = flavors.indexOf(MacosNativeTransferable.PNG_FLAVOR)
                val imageIndex = flavors.indexOf(DataFlavor.imageFlavor)
                assertTrue(pngIndex >= 0, "Linux replay must publish PNG_FLAVOR")
                assertTrue(pngIndex < imageIndex, "PNG_FLAVOR must precede DataFlavor.imageFlavor")
                val replayedBytes =
                    assertIs<InputStream>(output[MacosNativeTransferable.PNG_FLAVOR.toPasteDataFlavor()]).use {
                        it.readBytes()
                    }
                assertContentEquals(losslessPng, replayedBytes, "Linux replay must emit byte-exact PNG")
            }
        }

    @Test
    fun `application rtf captures cleanly and replays alongside text rtf when registered`() =
        runTest {
            val rtfBytes = "{\\rtf1\\ansi {\\b LinuxAppRtf}}".encodeToByteArray()
            val plugin = DesktopRtfTypePlugin()
            val dao = mockk<PasteDao>(relaxed = true)
            coEvery { dao.createPasteData(any()) } returns 1L
            val release = mockk<PasteReleaseService>(relaxed = true)
            val consumer = DesktopTransferableConsumer(appInfo, dao, release, listOf(plugin))
            val transferable =
                object : Transferable {
                    override fun getTransferDataFlavors(): Array<DataFlavor> =
                        arrayOf(DesktopRtfTypePlugin.APPLICATION_RTF_DATA_FLAVOR)

                    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean =
                        flavor == DesktopRtfTypePlugin.APPLICATION_RTF_DATA_FLAVOR

                    override fun getTransferData(flavor: DataFlavor?): Any = ByteArrayInputStream(rtfBytes)
                }

            consumer
                .consume(
                    DesktopReadTransferable(transferable),
                    PasteSourceContext("LibreOffice", false),
                ).getOrThrow()
            val captured = slot<List<PasteItem>>()
            coVerify(exactly = 1) { release.releaseLocalPasteData(1L, capture(captured), null) }
            val rtfItem = assertIs<RtfPasteItem>(captured.captured.single())
            assertContentEquals(rtfBytes, DesktopRtfTypePlugin.resolveTransportBytes(rtfItem))

            LinuxPasteboardService.registerNativeFormats()
            assertTrue(DesktopRtfTypePlugin.isApplicationRtfRegistered())
            val produced = DesktopTransferableProducer(listOf(plugin)).produce(rtfItem, false)!!
            repeat(2) {
                assertContentEquals(
                    rtfBytes,
                    assertIs<InputStream>(produced.getTransferData(DesktopRtfTypePlugin.RTF_DATA_FLAVOR)).use {
                        it.readBytes()
                    },
                )
                assertContentEquals(
                    rtfBytes,
                    assertIs<InputStream>(
                        produced.getTransferData(DesktopRtfTypePlugin.APPLICATION_RTF_DATA_FLAVOR),
                    ).use {
                        it.readBytes()
                    },
                )
            }
        }

    @Test
    fun `Linux file replay publishes RFC 3986 percent-encoded text uri-list and gnome-copied-files`() =
        runTest {
            withStorage { paths ->
                val dir = Files.createTempDirectory("linux-uri-list-test").toFile()
                try {
                    val special = File(dir, "测试 #1 + literal%20file 🚀.txt").apply { writeText("ok") }
                    val plugin = DesktopFilesTypePlugin(appInfo, mockk(relaxed = true), linuxPlatform, paths)
                    val item =
                        createFilesPasteItem(
                            identifiers = listOf(DesktopFilesTypePlugin.FILE_LIST_ID),
                            basePath = dir.absolutePath,
                            relativePathList = listOf(special.name),
                            fileInfoTreeMap = emptyMap(),
                        )
                    val produced = DesktopTransferableProducer(listOf(plugin)).produce(item, false)!!
                    val flavors = produced.transferDataFlavors.toList()
                    val uriFlavor = PasteDataFlavors.URI_LIST_STRING_FLAVOR
                    val gnomeFlavor = PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR
                    assertTrue(flavors.indexOf(uriFlavor) >= 0)
                    assertTrue(flavors.indexOf(uriFlavor) < flavors.indexOf(DataFlavor.javaFileListFlavor))

                    val expectedUri = special.toPath().toUri().toASCIIString()
                    assertEquals(
                        "$expectedUri\r\n",
                        assertIs<String>(produced.getTransferData(uriFlavor)),
                    )
                    assertEquals(
                        "copy\n$expectedUri",
                        assertIs<InputStream>(
                            produced.getTransferData(gnomeFlavor),
                        ).use { it.readBytes().decodeToString() },
                    )
                } finally {
                    dir.deleteRecursively()
                }
            }
        }

    @Test
    fun `DesktopPidFileService tightens PID file and parent directory permissions under umask 0002`() {
        val dir = Files.createTempDirectory("pid-perms-test")
        try {
            if (!dir.fileSystem.supportedFileAttributeViews().contains("posix")) return
            Files.setPosixFilePermissions(
                dir,
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_READ,
                    PosixFilePermission.GROUP_WRITE,
                    PosixFilePermission.GROUP_EXECUTE,
                ),
            )
            val appPaths = mockk<AppPathProvider>()
            every { appPaths.pasteUserPath } returns dir.toOkioPath()
            val exitService = mockk<AppExitService>(relaxed = true)
            val service = DesktopPidFileService(appPaths, exitService)
            service.start()

            val pidPath = service.pidFilePath.toNioPath()
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(pidPath),
            )
            val dirPerms = Files.getPosixFilePermissions(dir)
            assertFalse(PosixFilePermission.GROUP_WRITE in dirPerms)
            assertFalse(PosixFilePermission.OTHERS_WRITE in dirPerms)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `LinuxLargePayloadTransferable recovers truncated 4MB PNG without probing normal payloads`() {
        val pngFlavor = DataFlavor("image/png;class=java.io.InputStream", "image/png")
        val smallBytes = ByteArray(1024) { 7 }
        var readerCalls = 0
        val smallDelegate =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(pngFlavor)

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == pngFlavor

                override fun getTransferData(flavor: DataFlavor?): Any = ByteArrayInputStream(smallBytes)
            }
        val smallWrapped =
            LinuxLargePayloadTransferable(smallDelegate) {
                readerCalls++
                null
            }
        assertContentEquals(
            smallBytes,
            assertIs<InputStream>(smallWrapped.getTransferData(pngFlavor)).use { it.readBytes() },
        )
        assertEquals(0, readerCalls, "Normal payloads below threshold must not trigger X11 fallback")

        val truncatedAwt = ByteArray(4_000_000) { (it % 251).toByte() }
        val fullIncrPayload = ByteArray(4_500_000) { (it % 251).toByte() }
        val bigDelegate =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(pngFlavor)

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == pngFlavor

                override fun getTransferData(flavor: DataFlavor?): Any = ByteArrayInputStream(truncatedAwt)
            }
        val bigWrapped =
            LinuxLargePayloadTransferable(bigDelegate) { target ->
                readerCalls++
                assertEquals("image/png", target)
                fullIncrPayload
            }
        assertContentEquals(
            fullIncrPayload,
            assertIs<InputStream>(bigWrapped.getTransferData(pngFlavor)).use { it.readBytes() },
        )
        assertEquals(1, readerCalls, "Truncated 4,000,000-byte payload must recover via X11 target reader")
    }

    @Test
    fun `Linux stacked multi-image replay emits RFC 3986 ASCII text uri-list before javaFileListFlavor`() =
        runTest {
            withStorage { paths ->
                val dir = Files.createTempDirectory("linux-stacked-img-test").toFile()
                try {
                    val img1 = File(dir, "01_alpha_图.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
                    val img2 = File(dir, "02_photo #2.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
                    val img3 = File(dir, "03_anim 🚀.gif").apply { writeBytes(byteArrayOf(7, 8, 9)) }
                    val files = listOf(img1, img2, img3)
                    val plugin = DesktopImageTypePlugin(appInfo, DesktopImageHandler, linuxPlatform, paths)
                    val item =
                        createImagesPasteItem(
                            identifiers = listOf(DesktopFilesTypePlugin.FILE_LIST_ID),
                            basePath = dir.absolutePath,
                            relativePathList = files.map { it.name },
                            fileInfoTreeMap =
                                files.associate {
                                    it.name to
                                        com.destroyedteam.nemessixpaste.utils
                                            .getFileUtils()
                                            .getFileInfoTree(it.toOkioPath())
                                },
                        )
                    val pasteData =
                        PasteData(
                            id = 43L,
                            appInstanceId = appInfo.appInstanceId,
                            pasteAppearItem = item,
                            pasteCollection = PasteCollection(listOf(item)),
                            pasteType = PasteType.IMAGE_TYPE.type,
                            size = item.size,
                            hash = item.hash,
                            pasteState = PasteState.LOADED,
                        )
                    val produced =
                        DesktopTransferableProducer(listOf(plugin)).produce(
                            pasteData = pasteData,
                            localOnly = false,
                            primary = false,
                        )!!
                    val flavors = produced.transferDataFlavors.toList()
                    val uriIdx = flavors.indexOf(PasteDataFlavors.URI_LIST_STRING_FLAVOR)
                    val fileListIdx = flavors.indexOf(DataFlavor.javaFileListFlavor)
                    assertTrue(uriIdx >= 0, "Linux image replay must expose URI_LIST_STRING_FLAVOR")
                    assertTrue(uriIdx < fileListIdx, "URI_LIST_STRING_FLAVOR must precede javaFileListFlavor")
                    assertFalse(
                        PasteDataFlavors.URI_LIST_FLAVOR in flavors,
                        "Linux image replay must not inject InputStream URI_LIST_FLAVOR alongside String flavor",
                    )
                    val uriList = assertIs<String>(produced.getTransferData(PasteDataFlavors.URI_LIST_STRING_FLAVOR))
                    assertTrue(uriList.all { it.code < 128 }, "text/uri-list must be pure ASCII: $uriList")
                    assertTrue(uriList.contains("%E5%9B%BE"))
                    assertTrue(uriList.contains("%232"))
                    assertTrue(uriList.contains("%F0%9F%9A%80"))
                } finally {
                    dir.deleteRecursively()
                }
            }
        }

    @Test
    fun `FilesToImagesPlugin keeps folders named with image extension as FilesPasteItem`() =
        runTest {
            withStorage { paths ->
                val root = Files.createTempDirectory("linux-folder-ext-test").toFile()
                try {
                    val folder = File(root, "photos.png").apply { mkdirs() }
                    File(folder, "notes.txt").writeText("inside folder")
                    val item =
                        createFilesPasteItem(
                            identifiers = listOf(DesktopFilesTypePlugin.FILE_LIST_ID),
                            basePath = root.absolutePath,
                            relativePathList = listOf(folder.name),
                            fileInfoTreeMap =
                                mapOf(
                                    folder.name to
                                        com.destroyedteam.nemessixpaste.utils
                                            .getFileUtils()
                                            .getFileInfoTree(folder.toOkioPath()),
                                ),
                        )
                    val result =
                        FilesToImagesPlugin(paths).process(
                            PasteCoordinate(50L, appInfo.appInstanceId),
                            listOf(item),
                            source = null,
                        )
                    assertIs<FilesPasteItem>(result.single())
                } finally {
                    root.deleteRecursively()
                }
            }
        }

    @Test
    fun `computeBubbleWindowY places BubbleWindow cleanly above SearchWindow and respects monitorTopY`() {
        val searchY = 782.dp
        val bubbleHeight = 368.dp
        val gap = 10.dp

        val primaryY = computeBubbleWindowY(searchY, bubbleHeight, gap, monitorTopY = 0.dp)
        assertEquals(404.dp, primaryY)
        assertTrue(primaryY + bubbleHeight <= searchY - gap)

        // Stacked upper monitor with negative coordinates must remain on that monitor instead of clamping to 0dp.
        val upperMonitorY =
            computeBubbleWindowY(
                searchWindowY = (-332).dp,
                bubbleWindowHeight = bubbleHeight,
                gap = gap,
                monitorTopY = (-1080).dp,
            )
        assertEquals((-710).dp, upperMonitorY)
        assertTrue(upperMonitorY >= (-1080).dp)
        assertTrue(upperMonitorY + bubbleHeight <= (-332).dp - gap)
    }

    @Test
    fun `LinuxLargePayloadTransferable recovers when AWT throws INCR IOException`() {
        val pngFlavor = DataFlavor("image/png;class=java.io.InputStream", "image/png")
        val textFlavor = DataFlavor.stringFlavor
        val expectedPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val expectedText = "Recovered full UTF-8 INCR text 🚀"

        val failingDelegate =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(pngFlavor, textFlavor)

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in transferDataFlavors

                override fun getTransferData(flavor: DataFlavor?): Any = throw IOException("INCR data is missed.")
            }

        val wrapper =
            LinuxLargePayloadTransferable(failingDelegate) { target ->
                when (target) {
                    "image/png" -> expectedPng
                    "UTF8_STRING" -> expectedText.encodeToByteArray()
                    else -> null
                }
            }

        val recoveredPng = assertIs<InputStream>(wrapper.getTransferData(pngFlavor)).use { it.readBytes() }
        assertContentEquals(expectedPng, recoveredPng)

        val recoveredText = assertIs<String>(wrapper.getTransferData(textFlavor))
        assertEquals(expectedText, recoveredText)
    }

    @Test
    fun `LinuxLargePayloadTransferable serves preloaded bytes without invoking failing AWT delegate`() {
        val pngFlavor = DataFlavor("image/png;class=java.io.InputStream", "image/png")
        val expectedPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x01, 0x02, 0x03)
        var delegateCalls = 0
        val delegate =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(pngFlavor)

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == pngFlavor

                override fun getTransferData(flavor: DataFlavor?): Any {
                    delegateCalls++
                    throw IOException("INCR data is missed.")
                }
            }

        val wrapper =
            LinuxLargePayloadTransferable(
                delegate = delegate,
                preloadedTargets = mapOf("image/png" to expectedPng),
                rawTargetReader = { error("Should not re-read X11 when preloaded") },
            )
        val actual = assertIs<InputStream>(wrapper.getTransferData(pngFlavor)).use { it.readBytes() }
        assertContentEquals(expectedPng, actual)
        assertEquals(0, delegateCalls)

        val direct = LinuxDirectBytesTransferable("image/png", expectedPng)
        val directFlavor = direct.transferDataFlavors.single()
        assertEquals("image/png", directFlavor.humanPresentableName)
        assertContentEquals(
            expectedPng,
            assertIs<InputStream>(direct.getTransferData(directFlavor)).use { it.readBytes() },
        )
    }

    private fun injectTextChunk(
        png: ByteArray,
        keyword: String,
        value: String,
    ): ByteArray {
        // Insert a PNG tEXt chunk right before the 12-byte IEND chunk.
        val data = keyword.encodeToByteArray() + byteArrayOf(0) + value.encodeToByteArray()
        val type = "tEXt".encodeToByteArray()
        val crc =
            CRC32().apply {
                update(type)
                update(data)
            }
        val chunk =
            ByteBuffer
                .allocate(4 + 4 + data.size + 4)
                .putInt(data.size)
                .put(type)
                .put(data)
                .putInt(crc.value.toInt())
                .array()
        val iendStart = png.size - 12
        return png.copyOfRange(0, iendStart) + chunk + png.copyOfRange(iendStart, png.size)
    }

    private suspend fun withStorage(block: suspend (UserDataPathProvider) -> Unit) {
        val directory = Files.createTempDirectory("linux-parity-storage")
        try {
            val config = mockk<CommonConfigManager>()
            val appConfig = mockk<AppConfig>()
            every { appConfig.useDefaultStoragePath } returns true
            every { config.getCurrentConfig() } returns appConfig
            val platformPaths = mockk<PlatformUserDataPathProvider>()
            every { platformPaths.getUserDefaultStoragePath() } returns directory.toOkioPath()
            block(UserDataPathProvider(config, platformPaths))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
