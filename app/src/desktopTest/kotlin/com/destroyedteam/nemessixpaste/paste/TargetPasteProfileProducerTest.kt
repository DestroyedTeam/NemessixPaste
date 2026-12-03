package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.ProjectCompositeRequest
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.io.InputStream
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TargetPasteProfileProducerTest {

    private val tinyPng =
        Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )

    private fun fakeImagePlugin(): PasteTypePlugin {
        val plugin = mockk<PasteTypePlugin>()
        coEvery { plugin.getPasteType() } returns PasteType.IMAGE_TYPE
        coEvery { plugin.buildTransferable(any(), any(), any()) } answers {
            val map = thirdArg<MutableMap<PasteDataFlavor, Any>>()
            map[MacosNativeTransferable.PNG_FLAVOR.toPasteDataFlavor()] = tinyPng.inputStream()
            map[DataFlavor.javaFileListFlavor.toPasteDataFlavor()] = listOf(File("/tmp/demo.png"))
            map[DataFlavor.stringFlavor.toPasteDataFlavor()] = "demo.png"
        }
        return plugin
    }

    private fun singleImagePasteData(): PasteData {
        val img =
            createImagesPasteItem(
                identifiers = listOf("image/png"),
                relativePathList = listOf("demo.png"),
                fileInfoTreeMap = emptyMap(),
            )
        return PasteData(
            id = 1L,
            appInstanceId = "test",
            pasteAppearItem = img,
            pasteCollection = PasteCollection(emptyList()),
            pasteType = PasteType.IMAGE_TYPE.type,
            size = tinyPng.size.toLong(),
            hash = "h1",
        )
    }

    @Test
    fun `single image targeting Discord emits P2 bitmap only without duplicate file list`() =
        runTest {
            val producer = DesktopTransferableProducer(listOf(fakeImagePlugin()))
            val transfer =
                producer.produceForTarget(
                    pasteData = singleImagePasteData(),
                    localOnly = true,
                    primary = true,
                    targetAppName = "Discord",
                )
            assertNotNull(transfer)
            assertTrue(transfer.isDataFlavorSupported(MacosNativeTransferable.PNG_FLAVOR))
            assertFalse(transfer.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
            assertFalse(transfer.isDataFlavorSupported(DataFlavor.stringFlavor))
        }

    @Test
    fun `single image targeting Finder emits P3 file list only without bitmap`() =
        runTest {
            val producer = DesktopTransferableProducer(listOf(fakeImagePlugin()))
            val transfer =
                producer.produceForTarget(
                    pasteData = singleImagePasteData(),
                    localOnly = true,
                    primary = true,
                    targetAppName = "Finder",
                )
            assertNotNull(transfer)
            assertTrue(transfer.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
            assertFalse(transfer.isDataFlavorSupported(MacosNativeTransferable.PNG_FLAVOR))
        }

    @Test
    fun `flat-rtfd targeting WPS Office dynamically projects to cross-OS RTF pict and HTML data URI`() =
        runTest {
            val pngB64 = Base64.getEncoder().encodeToString(tinyPng)
            val projected =
                NemessixCoreBridge
                    .projectComposite(
                        ProjectCompositeRequest(
                            document =
                                CompositeDocument(
                                    blocks =
                                        listOf(
                                            CompositeBlock.Text("报告图片"),
                                            CompositeBlock.Image("i1", "chart.png", "image/png", 1, 1),
                                        ),
                                ),
                            assetBytesBase64 = mapOf("i1" to pngB64),
                            includeFlatRtfd = true,
                        ),
                    ).getOrThrow()
            val rtfdB64 = assertNotNull(projected.flatRtfdBase64)
            val rtfdBytes = Base64.getDecoder().decode(rtfdB64)
            val previewRtf = "{\\rtf1 报告图片}"
            val previewHash =
                com.destroyedteam.nemessixpaste.utils
                    .getCodecsUtils()
                    .hash(previewRtf.encodeToByteArray())
            val rtfItem: RtfPasteItem =
                createRtfPasteItem(
                    identifiers = listOf(MacosNativeTransferable.RTFD_ID),
                    rtf = previewRtf,
                    rawBytes = rtfdBytes,
                    extraInfo =
                        buildJsonObject {
                            put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, rtfdB64)
                            put(DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1, previewHash)
                            put(DesktopRtfTypePlugin.RTFD_PLAIN_V1, "报告图片")
                        },
                )
            val pasteData =
                PasteData(
                    id = 2L,
                    appInstanceId = "test",
                    pasteAppearItem = rtfItem as PasteItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.RTF_TYPE.type,
                    size = rtfdBytes.size.toLong(),
                    hash = rtfItem.hash,
                )
            val producer = DesktopTransferableProducer(listOf(DesktopRtfTypePlugin()))

            // Target WPS Office -> flat-RTFD must be projected to RTF \pict + HTML data:image!
            val wpsTransfer =
                producer.produceForTarget(
                    pasteData = pasteData,
                    localOnly = true,
                    primary = true,
                    targetAppName = "WPS Office",
                )
            assertNotNull(wpsTransfer)
            assertFalse(wpsTransfer.isDataFlavorSupported(MacosNativeTransferable.RTFD_FLAVOR))
            assertTrue(wpsTransfer.isDataFlavorSupported(DesktopRtfTypePlugin.RTF_DATA_FLAVOR))
            val rtfOut =
                (wpsTransfer.getTransferData(DesktopRtfTypePlugin.RTF_DATA_FLAVOR) as InputStream)
                    .use { it.readBytes().decodeToString() }
            assertTrue(rtfOut.contains("\\pngblip"), "Expected RTF \\pngblip in projected WPS output")
            assertTrue(wpsTransfer.isDataFlavorSupported(DataFlavor.fragmentHtmlFlavor))
            val htmlOut = wpsTransfer.getTransferData(DataFlavor.fragmentHtmlFlavor) as String
            assertTrue(htmlOut.contains("data:image/png;base64,"))
        }
}
