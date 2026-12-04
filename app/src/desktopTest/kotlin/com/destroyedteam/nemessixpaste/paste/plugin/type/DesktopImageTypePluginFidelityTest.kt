package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.image.DesktopImageHandler
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableConsumer
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.process.DistinctPlugin
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DesktopImageTypePluginFidelityTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo = AppInfo("image-fidelity-test", "0.0.1", "test", "testUser")
    private val platform = Platform(Platform.LINUX, "test", 64, "test")
    private val pngFlavor = DataFlavor("image/png;class=java.io.InputStream", "image/png")
    private val javaImageFlavor = DataFlavor("image/x-java-image;class=java.awt.Image", "image/x-java-image")

    @Test
    fun `browser image flavors survive dedup and paste back with original pixels`() =
        runTest {
            withStorage { paths ->
                val source = testImage(0xff1278dd.toInt())
                val (plugin, items) = capture(paths, source, source)
                val images = items.filterIsInstance<ImagesPasteItem>()
                assertEquals(2, images.size)

                val retained =
                    assertIs<ImagesPasteItem>(
                        DistinctPlugin(paths)
                            .process(PasteCoordinate(1L, appInfo.appInstanceId), images, "Firefox")
                            .single(),
                    )
                val retainedFile = retained.getFilePaths(paths).single().toFile()
                assertTrue(
                    retainedFile.isFile,
                    "Discarding an alternate image flavor must not delete the retained file",
                )
                val restored = assertIs<ImagesPasteItem>(PasteItem.fromStoredJson(retained.toStoredJson()))
                val output = mutableMapOf<PasteDataFlavor, Any>()
                plugin.buildTransferable(restored, false, output)
                val pasted = assertIs<BufferedImage>(output.values.first { it is BufferedImage })
                assertEquals(source.width, pasted.width)
                assertEquals(source.height, pasted.height)
                assertEquals(source.getRGB(0, 0), pasted.getRGB(0, 0))
                assertEquals(1, retainedFile.parentFile.listFiles()!!.size, "Discarded flavor files must be reclaimed")
            }
        }

    @Test
    fun `same HTML filename cannot overwrite an earlier image representation`() =
        runTest {
            withStorage { paths ->
                val first = testImage(0xff1278dd.toInt())
                val second = testImage(0xfff2bf33.toInt())
                val (_, items) = capture(paths, first, second)
                val images = items.filterIsInstance<ImagesPasteItem>()
                val files = images.map { it.getFilePaths(paths).single().toFile() }
                assertEquals(2, files.distinct().size)
                assertEquals(first.getRGB(0, 0), ImageIO.read(files[0]).getRGB(0, 0))
                assertEquals(second.getRGB(0, 0), ImageIO.read(files[1]).getRGB(0, 0))
                images.zip(files).forEach { (item, file) ->
                    assertTrue(file.name in item.fileInfoTreeMap, "Sync metadata must use the resolved filename")
                }
            }
        }

    @Test
    fun `single browser image keeps its original filename`() =
        runTest {
            withStorage { paths ->
                val (_, items) = capture(paths, testImage(0xff1278dd.toInt()), null)
                val image = items.filterIsInstance<ImagesPasteItem>().single()
                assertEquals("image.png", image.getFilePaths(paths).single().name)
            }
        }

    @Test
    fun `single synced image and P2 bitmap profile strip internal file URL and filename string flavors`() =
        runTest {
            withStorage { paths ->
                val (plugin, items) = capture(paths, testImage(0xff1278dd.toInt()), null)
                val image = items.filterIsInstance<ImagesPasteItem>().single()
                val pasteData =
                    PasteData(
                        id = 10L,
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = image,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.IMAGE_TYPE.type,
                        size = image.size,
                        hash = image.hash,
                        pasteState = PasteState.LOADED,
                    )
                val producer = DesktopTransferableProducer(listOf(plugin))

                // 1. Background remote sync (localOnly=true, targetAppName=null) strips URL_FLAVOR & stringFlavor.
                val synced =
                    producer.produce(pasteData = pasteData, localOnly = true, primary = false)!!
                val syncedFlavors = synced.transferDataFlavors.toList()
                assertTrue(DataFlavor.imageFlavor in syncedFlavors)
                assertFalse(
                    PasteDataFlavors.URL_FLAVOR in syncedFlavors,
                    "Synced single image must not leak internal file:// URL_FLAVOR",
                )
                assertFalse(
                    DataFlavor.stringFlavor in syncedFlavors,
                    "Synced single image must not leak filename stringFlavor",
                )

                // 2. Targeted chat/web paste (P2_SINGLE_IMAGE_BITMAP) strips all path/URL/text flavors.
                val targeted =
                    producer.produceForTarget(
                        pasteData = pasteData,
                        localOnly = false,
                        primary = false,
                        targetAppName = "Discord",
                    )!!
                val targetedFlavors = targeted.transferDataFlavors.toList()
                assertTrue(DataFlavor.imageFlavor in targetedFlavors)
                assertFalse(PasteDataFlavors.URL_FLAVOR in targetedFlavors)
                assertFalse(DataFlavor.stringFlavor in targetedFlavors)
                assertFalse(DataFlavor.javaFileListFlavor in targetedFlavors)
                assertFalse(PasteDataFlavors.URI_LIST_STRING_FLAVOR in targetedFlavors)
            }
        }

    private suspend fun capture(
        paths: UserDataPathProvider,
        png: BufferedImage,
        alternate: BufferedImage?,
    ): Pair<DesktopImageTypePlugin, List<PasteItem>> {
        val pngBytes = ByteArrayOutputStream().also { ImageIO.write(png, "png", it) }.toByteArray()
        val transferable =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> =
                    listOfNotNull(
                        pngFlavor,
                        javaImageFlavor.takeIf { alternate != null },
                        DataFlavor.selectionHtmlFlavor,
                    ).toTypedArray()

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in transferDataFlavors

                override fun getTransferData(flavor: DataFlavor?): Any =
                    when (flavor) {
                        pngFlavor -> ByteArrayInputStream(pngBytes)
                        javaImageFlavor -> requireNotNull(alternate)
                        DataFlavor.selectionHtmlFlavor ->
                            "<html><body><img src='https://example.invalid/image.png'></body></html>"
                        else -> error("Unsupported test flavor")
                    }
            }
        val dao = mockk<PasteDao>(relaxed = true)
        coEvery { dao.createPasteData(any()) } returns 1L
        val release = mockk<PasteReleaseService>(relaxed = true)
        val plugin = DesktopImageTypePlugin(appInfo, DesktopImageHandler, platform, paths)
        val consumer =
            DesktopTransferableConsumer(appInfo, dao, release, listOf(plugin, DesktopHtmlTypePlugin(platform)))
        consumer.consume(DesktopReadTransferable(transferable), PasteSourceContext("Firefox", false)).getOrThrow()
        val captured = slot<List<PasteItem>>()
        coVerify(exactly = 1) { release.releaseLocalPasteData(1L, capture(captured), null) }
        return plugin to captured.captured
    }

    private fun testImage(rgb: Int): BufferedImage =
        BufferedImage(8, 6, BufferedImage.TYPE_INT_ARGB).apply {
            for (x in 0 until width) {
                for (y in 0 until height) setRGB(x, y, rgb)
            }
        }

    private suspend fun withStorage(block: suspend (UserDataPathProvider) -> Unit) {
        val directory = Files.createTempDirectory("image-flavor-fidelity")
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
