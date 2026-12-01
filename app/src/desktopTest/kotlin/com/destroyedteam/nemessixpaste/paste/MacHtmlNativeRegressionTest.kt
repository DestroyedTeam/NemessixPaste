package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.copy
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** No system clipboard access: the opt-in native probe separately verifies the final AppKit boundary. */
class MacHtmlNativeRegressionTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val flavor =
        DataFlavor("application/x-nemessixpaste-html;class=java.io.InputStream", "application/x-nemessixpaste-html")
    private val plugin = DesktopHtmlTypePlugin(Platform(Platform.MACOS, "aarch64", 64, "qa"))
    private val text = " \r\n<html><body><pre>\t  one\n two  \r\n🧪 e\u0301</pre></body></html>\n\t "

    @Test
    fun `Mac HTML emits repeatable opaque bytes before String alternates`() =
        runTest {
            val output =
                assertNotNull(
                    DesktopTransferableProducer(listOf(plugin)).produce(createHtmlPasteItem(html = text), false),
                )
            assertTrue(
                output.isDataFlavorSupported(flavor),
                "String-only HTML is normalized by AWT at the native boundary",
            )
            repeat(
                3,
            ) {
                assertContentEquals(
                    text.encodeToByteArray(),
                    (output.getTransferData(flavor) as InputStream).readBytes(),
                )
            }
            val flavors = output.transferDataFlavors.toList()
            assertTrue(flavors.indexOf(flavor) < flavors.indexOf(DataFlavor.selectionHtmlFlavor))
            assertEquals(text, output.getTransferData(DataFlavor.selectionHtmlFlavor))
        }

    @Test
    fun `native HTML raw bytes and identity survive storage but never override edits`() =
        runTest {
            val bytes =
                "<html><pre> \r\n".encodeToByteArray() + byteArrayOf(0x80.toByte()) +
                    "\n\t </pre></html>".encodeToByteArray()
            val item = capture(bytes)
            val other = capture(bytes.copyOf().also { it[14] = 0x81.toByte() })
            val stored = assertIs<HtmlPasteItem>(PasteItem.fromStoredJson(item.toStoredJson()))
            assertEquals(getCodecsUtils().hash(bytes), stored.hash)
            assertEquals(bytes.size.toLong(), stored.size)
            assertNotEquals(item.hash, other.hash)
            val output = assertNotNull(DesktopTransferableProducer(listOf(plugin)).produce(stored, false))
            assertContentEquals(bytes, (output.getTransferData(flavor) as InputStream).readBytes())
            val edited = stored.copy("<b>edited</b>")
            val editedOutput = assertNotNull(DesktopTransferableProducer(listOf(plugin)).produce(edited, false))
            assertContentEquals(
                edited.html.encodeToByteArray(),
                (editedOutput.getTransferData(flavor) as InputStream).readBytes(),
            )
        }

    private suspend fun capture(bytes: ByteArray): HtmlPasteItem {
        val input =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(flavor)

                override fun isDataFlavorSupported(value: DataFlavor?): Boolean = value == flavor

                override fun getTransferData(value: DataFlavor?): Any = bytes.inputStream()
            }
        val dao = mockk<PasteDao>(relaxed = true)
        coEvery { dao.createPasteData(any()) } returns 1L
        val release = mockk<PasteReleaseService>(relaxed = true)
        DesktopTransferableConsumer(
            AppInfo("native-html-regression", "0.0.1", "qa", "qa"),
            dao,
            release,
            listOf(plugin),
        ).consume(DesktopReadTransferable(input), PasteSourceContext("Native HTML QA", false))
            .getOrThrow()
        val items = slot<List<PasteItem>>()
        coVerify { release.releaseLocalPasteData(1L, capture(items), null) }
        return assertIs(items.captured.single())
    }
}
