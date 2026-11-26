package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopTextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PlainReceiverDesktopIntegrationTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `explicit plain conversion never calls binary plugins or publishes their formats`() =
        runTest {
            val imagePlugin = forbiddenPlugin(PasteType.IMAGE_TYPE)
            val filePlugin = forbiddenPlugin(PasteType.FILE_TYPE)
            val rtfPlugin = forbiddenPlugin(PasteType.RTF_TYPE)
            val producer =
                DesktopTransferableProducer(listOf(DesktopTextTypePlugin(), imagePlugin, filePlugin, rtfPlugin))
            val exact = " \tunchanged  code\r\n🧪 e\u0301\u00a0  "
            val image =
                ImagesPasteItem(
                    identifiers = listOf("image/png"),
                    count = 1,
                    hash = "image",
                    size = 8,
                    basePath = null,
                    relativePathList = listOf("never-read.png"),
                    fileInfoTreeMap = emptyMap(),
                )
            val file =
                FilesPasteItem(
                    identifiers = listOf("application/x-java-file-list"),
                    count = 1,
                    hash = "file",
                    size = 8,
                    basePath = null,
                    relativePathList = listOf("never-read.txt"),
                    fileInfoTreeMap = emptyMap(),
                )
            for (primary in listOf<PasteItem>(
                image,
                file,
                createRtfPasteItem(rtf = "{\\rtf1 ignored}"),
                createTextPasteItem(text = exact),
            )) {
                val data = history(primary, createTextPasteItem(text = exact), image, file)
                val stored = data.toStoredJson()
                for (primaryOnly in listOf(false, true)) {
                    val transferable =
                        assertNotNull(producer.produce(assertNotNull(data.asPlainTextPaste()), true, primaryOnly))
                    assertEquals(exact, transferable.getTransferData(DataFlavor.stringFlavor))
                    assertEquals(
                        setOf(DataFlavor.stringFlavor, LocalOnlyFlavor),
                        transferable.transferDataFlavors.toSet(),
                    )
                }
                assertEquals(stored, data.toStoredJson())
            }
            coVerify(exactly = 0) { imagePlugin.buildTransferable(any(), any(), any()) }
            coVerify(exactly = 0) { filePlugin.buildTransferable(any(), any(), any()) }
            coVerify(exactly = 0) { rtfPlugin.buildTransferable(any(), any(), any()) }
            assertNull(history(image, file).asPlainTextPaste())
        }

    @Test
    fun `a Link in a file aggregate still publishes the verbatim URL as text only`() =
        runTest {
            val url = "custom-app://open/a%2Fb?q=a%20b&plus=%2B#fragment"
            val file =
                FilesPasteItem(
                    identifiers = emptyList(),
                    count = 1,
                    hash = "file",
                    size = 8,
                    basePath = null,
                    relativePathList = listOf("never-read.txt"),
                    fileInfoTreeMap = emptyMap(),
                )
            val plain = assertNotNull(history(file, createUrlPasteItem(url = url)).asPlainTextPaste())
            val result =
                assertNotNull(DesktopTransferableProducer(listOf(DesktopTextTypePlugin())).produce(plain, true, false))
            assertEquals(url, result.getTransferData(DataFlavor.stringFlavor))
            assertEquals(setOf(DataFlavor.stringFlavor, LocalOnlyFlavor), result.transferDataFlavors.toSet())
        }

    private fun forbiddenPlugin(type: PasteType): PasteTypePlugin =
        mockk<PasteTypePlugin>().also {
            every { it.getPasteType() } returns type
            coEvery { it.buildTransferable(any(), any(), any()) } throws
                AssertionError("A binary/rich plugin was invoked for plain text")
        }

    private fun history(
        primary: PasteItem,
        vararg alternatives: PasteItem,
    ) = PasteData(
        id = 61,
        appInstanceId = "plain-receiver-desktop",
        pasteAppearItem = primary,
        pasteCollection = PasteCollection(alternatives.toList()),
        pasteType = primary.getPasteType().type,
        size = primary.size,
        hash = primary.hash,
        pasteState = PasteState.LOADED,
    )
}
