package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.image.DesktopImageHandler
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage
import java.io.InputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class MacNativeContentRegressionTest {
    private val appInfo = AppInfo("native-content-regression", "0.0.1", "test", "qa")
    private val platform = Platform(Platform.MACOS, "aarch64", 64, "test")
    private val rtfdFlavor =
        DataFlavor("application/x-nemessixpaste-rtfd;class=java.io.InputStream", "application/x-nemessixpaste-rtfd")
    private val javaImageFlavor = DataFlavor("image/x-java-image;class=java.awt.Image", "image/x-java-image")

    @Test
    fun `multi resolution image does not flatten Retina pixels to logical points`() =
        runTest {
            val root = Files.createTempDirectory("retina-regression")
            try {
                val config = mockk<CommonConfigManager>()
                val appConfig = mockk<AppConfig>()
                every { appConfig.useDefaultStoragePath } returns true
                every { config.getCurrentConfig() } returns appConfig
                val paths = mockk<PlatformUserDataPathProvider>()
                every { paths.getUserDefaultStoragePath() } returns root.toOkioPath()
                val storage = UserDataPathProvider(config, paths)
                val plugin = DesktopImageTypePlugin(appInfo, DesktopImageHandler, platform, storage)
                val base = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
                val pixels = BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)
                pixels.setRGB(127, 127, 0xff123456.toInt())
                val transfer = transfer(mapOf(javaImageFlavor to BaseMultiResolutionImage(base, pixels)))
                val item = assertIs<ImagesPasteItem>(capture(plugin, transfer).single())
                val image = ImageIO.read(item.getFilePaths(storage).single().toFile())
                assertEquals(128, image.width)
                assertEquals(128, image.height)
                assertEquals(0xff123456.toInt(), image.getRGB(127, 127))
            } finally {
                root.toFile().deleteRecursively()
            }
        }

    @Test
    fun `opaque RTFD attachment bytes survive collector stored JSON and producer`() =
        runTest {
            val bytes = byteArrayOf(0x72, 0x74, 0x66, 0x64, 0, 0xff.toByte(), 0x80.toByte(), 1, 2, 3)
            val plugin = DesktopRtfTypePlugin()
            val plain = "  NP-QA-20261019\n\tattachment text  "
            val item =
                assertIs<RtfPasteItem>(
                    capture(plugin, transfer(mapOf(rtfdFlavor to bytes, DataFlavor.stringFlavor to plain))).single(),
                )
            val restored = assertIs<RtfPasteItem>(PasteItem.fromStoredJson(item.toStoredJson()))
            val produced = assertNotNull(DesktopTransferableProducer(listOf(plugin)).produce(restored, false))
            val output = assertIs<InputStream>(produced.getTransferData(rtfdFlavor)).use { it.readBytes() }
            assertContentEquals(bytes, output)
            assertEquals(plain, produced.getTransferData(DataFlavor.stringFlavor))
        }

    private fun transfer(values: Map<DataFlavor, Any>): Transferable =
        object : Transferable {
            override fun getTransferDataFlavors(): Array<DataFlavor> = values.keys.toTypedArray()

            override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in values

            override fun getTransferData(flavor: DataFlavor?): Any =
                when (val value = values[flavor]) {
                    is ByteArray -> value.inputStream()
                    else -> requireNotNull(value)
                }
        }

    private suspend fun capture(
        plugin: PasteTypePlugin,
        transfer: Transferable,
    ): List<PasteItem> {
        val dao = mockk<PasteDao>(relaxed = true)
        coEvery { dao.createPasteData(any()) } returns 1L
        val release = mockk<PasteReleaseService>(relaxed = true)
        DesktopTransferableConsumer(appInfo, dao, release, listOf(plugin))
            .consume(DesktopReadTransferable(transfer), PasteSourceContext("Native QA", false))
            .getOrThrow()
        val items = slot<List<PasteItem>>()
        coVerify { release.releaseLocalPasteData(1L, capture(items), null) }
        return items.captured
    }
}
