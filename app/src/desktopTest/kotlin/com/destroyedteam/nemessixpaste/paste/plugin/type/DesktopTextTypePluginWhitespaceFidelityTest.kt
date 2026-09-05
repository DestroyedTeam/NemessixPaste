package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DesktopTextTypePluginWhitespaceFidelityTest {

    private companion object {

        const val WHITESPACE_SENTINEL =
            "\u00A0 \tfun main() {  \r\n\tprintln(\"a  b\")\r\n}\r\n\r\n\t \r\n"
    }

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "whitespace-fidelity-test",
            appVersion = "1.0.0",
            appRevision = "test",
            userName = "testUser",
        )

    @Test
    fun `desktop text plugin collection preserves whitespace exactly`() =
        runTest {
            val plugin = DesktopTextTypePlugin()
            val pasteDao: PasteDao = mockk(relaxed = true)
            val pasteReleaseService: PasteReleaseService = mockk(relaxed = true)
            val pasteTransferable = DesktopReadTransferable(StringSelection(WHITESPACE_SENTINEL))
            val collector =
                PasteCollector(
                    itemCount = 1,
                    appInfo = appInfo,
                    pasteDao = pasteDao,
                    pasteReleaseService = pasteReleaseService,
                    sourceContext = PasteSourceContext(source = null, remote = false),
                )
            val stringFlavor = DataFlavor.stringFlavor.toPasteDataFlavor()

            plugin.createPrePasteItem(
                itemIndex = 0,
                identifier = DesktopTextTypePlugin.TEXT,
                pasteTransferable = pasteTransferable,
                pasteCollector = collector,
            )
            plugin.loadRepresentation(
                pasteId = 1L,
                itemIndex = 0,
                identity = DesktopTextTypePlugin.TEXT,
                dataFlavor = stringFlavor,
                dataFlavorMap = mapOf(DesktopTextTypePlugin.TEXT to listOf(stringFlavor)),
                pasteTransferable = pasteTransferable,
                pasteCollector = collector,
            )
            collector.completeCollect(1L)

            val capturedItems = slot<List<PasteItem>>()
            coVerify {
                pasteReleaseService.releaseLocalPasteData(
                    id = 1L,
                    pasteItems = capture(capturedItems),
                    targetAppInstanceIds = null,
                )
            }
            val collectedItem = capturedItems.captured.single()

            assertEquals(WHITESPACE_SENTINEL, (collectedItem as TextPasteItem).text)
            assertEquals(WHITESPACE_SENTINEL.encodeToByteArray().size.toLong(), collectedItem.size)
        }

    @Test
    fun `desktop transferable producer writes string flavor without changing whitespace`() =
        runTest {
            val pasteItem =
                createTextPasteItem(
                    identifiers = listOf(DesktopTextTypePlugin.TEXT),
                    text = WHITESPACE_SENTINEL,
                )
            val transferable =
                assertNotNull(
                    DesktopTransferableProducer(listOf(DesktopTextTypePlugin()))
                        .produce(pasteItem, localOnly = false),
                )

            assertEquals(WHITESPACE_SENTINEL, transferable.getTransferData(DataFlavor.stringFlavor))
        }
}
