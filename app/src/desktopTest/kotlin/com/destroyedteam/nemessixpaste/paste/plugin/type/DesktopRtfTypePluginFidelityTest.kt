package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.copy
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties.NAME
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopRtfTypePluginFidelityTest {

    private companion object {

        val ANSI_RTF_BYTES =
            "{\\rtf1\\ansi\\ansicpg1252 caf".encodeToByteArray() +
                byteArrayOf(0xE9.toByte()) +
                "}".encodeToByteArray()
        val ALTERNATE_ANSI_RTF_BYTES =
            "{\\rtf1\\ansi\\ansicpg1252 caf".encodeToByteArray() +
                byteArrayOf(0xE8.toByte()) +
                "}".encodeToByteArray()
        val UTF8_RTF_BYTES = "{\\rtf1\\ansi valid UTF-8 你好}".encodeToByteArray()
        val WHITESPACE_RTF_BYTES =
            "\t \r\n{\\rtf1\\ansi\\deff0 code\\tab  value\\line\\line end}\r\n \t".encodeToByteArray()

        const val EDITED_RTF = "{\\rtf1\\ansi edited}"
        const val LEGACY_RTF = "{\\rtf1\\ansi legacy-你好}"
    }

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val codecsUtils = getCodecsUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "rtf-fidelity-test",
            appVersion = "1.0.0",
            appRevision = "test",
            userName = "testUser",
        )

    @Test
    fun `ANSI RTF capture survives metadata copy stored JSON and paste-back byte exactly`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()
            val captured = captureRtf(plugin, ANSI_RTF_BYTES)
            val encodedRaw = codecsUtils.base64Encode(ANSI_RTF_BYTES)

            assertEquals(codecsUtils.hash(ANSI_RTF_BYTES), captured.hash)
            assertEquals(ANSI_RTF_BYTES.size.toLong(), captured.size)
            assertEquals(
                encodedRaw,
                captured.extraInfo
                    ?.get(DesktopRtfTypePlugin.RAW_RTF_BASE64_V1)
                    ?.jsonPrimitive
                    ?.content,
            )

            val metadataCopy =
                assertIs<RtfPasteItem>(
                    captured.copy {
                        put(NAME, "renamed")
                    },
                )
            assertEquals(captured.hash, metadataCopy.hash)
            assertEquals(captured.size, metadataCopy.size)
            assertEquals(
                encodedRaw,
                metadataCopy.extraInfo
                    ?.get(DesktopRtfTypePlugin.RAW_RTF_BASE64_V1)
                    ?.jsonPrimitive
                    ?.content,
            )

            val restored = assertIs<RtfPasteItem>(PasteItem.fromStoredJson(metadataCopy.toStoredJson()))
            assertEquals("renamed", restored.getUserEditName())
            assertEquals(captured.hash, restored.hash)
            assertEquals(captured.size, restored.size)
            assertEquals(
                encodedRaw,
                restored.extraInfo
                    ?.get(DesktopRtfTypePlugin.RAW_RTF_BASE64_V1)
                    ?.jsonPrimitive
                    ?.content,
            )
            assertContentEquals(ANSI_RTF_BYTES, produceRtfBytes(plugin, restored))
        }

    @Test
    fun `valid UTF-8 RTF avoids duplicate raw metadata and still pastes byte exactly`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()

            val captured = captureRtf(plugin, UTF8_RTF_BYTES)

            // The legacy String is already a lossless transport for valid UTF-8. Omitting the
            // Base64 duplicate keeps large ASCII/UTF-8 RTF payloads below the WebSocket regression
            // threshold without changing their clipboard bytes.
            assertNull(captured.extraInfo?.get(DesktopRtfTypePlugin.RAW_RTF_BASE64_V1))
            assertEquals(codecsUtils.hash(UTF8_RTF_BYTES), captured.hash)
            assertEquals(UTF8_RTF_BYTES.size.toLong(), captured.size)
            assertContentEquals(UTF8_RTF_BYTES, produceRtfBytes(plugin, captured))
        }

    @Test
    fun `RTF capture storage and paste-back preserve CRLF tabs blank lines and edge whitespace`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()

            val captured = captureRtf(plugin, WHITESPACE_RTF_BYTES)
            val restored = assertIs<RtfPasteItem>(PasteItem.fromStoredJson(captured.toStoredJson()))

            assertContentEquals(WHITESPACE_RTF_BYTES, captured.rtf.encodeToByteArray())
            assertContentEquals(WHITESPACE_RTF_BYTES, restored.rtf.encodeToByteArray())
            assertContentEquals(WHITESPACE_RTF_BYTES, produceRtfBytes(plugin, restored))
        }

    @Test
    fun `distinct ANSI high bytes retain distinct raw identities`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()

            val first = captureRtf(plugin, ANSI_RTF_BYTES)
            val second = captureRtf(plugin, ALTERNATE_ANSI_RTF_BYTES)

            // Both legacy UTF-8 preview Strings contain the same replacement character. Raw
            // identity must nevertheless keep these clipboard payloads from deduplicating.
            assertEquals(first.rtf, second.rtf)
            assertNotEquals(first.hash, second.hash)
            assertEquals(codecsUtils.hash(ANSI_RTF_BYTES), first.hash)
            assertEquals(codecsUtils.hash(ALTERNATE_ANSI_RTF_BYTES), second.hash)
        }

    @Test
    fun `content edit cannot paste stale captured raw RTF bytes`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()
            val captured = captureRtf(plugin, ANSI_RTF_BYTES)

            // RtfPasteItem.copy(rtf) intentionally preserves ordinary metadata. The producer
            // must validate that raw bytes still decode to the current content before using them.
            val edited = captured.copy(EDITED_RTF)

            assertNotNull(edited.extraInfo?.get(DesktopRtfTypePlugin.RAW_RTF_BASE64_V1))
            assertNotEquals(captured.hash, edited.hash)
            assertContentEquals(EDITED_RTF.encodeToByteArray(), produceRtfBytes(plugin, edited))
        }

    @Test
    fun `lossy equivalent raw metadata cannot override a different raw identity`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()
            val captured = captureRtf(plugin, ANSI_RTF_BYTES)
            val mismatchedMetadata =
                assertIs<RtfPasteItem>(
                    captured.copy {
                        put(
                            DesktopRtfTypePlugin.RAW_RTF_BASE64_V1,
                            codecsUtils.base64Encode(ALTERNATE_ANSI_RTF_BYTES),
                        )
                    },
                )

            // E8 and E9 both decode to U+FFFD under the legacy UTF-8 preview path, so String
            // equality alone would incorrectly accept the alternate bytes. The raw hash/size
            // binding must reject them and fall back to the item's current String bytes.
            assertEquals(
                ALTERNATE_ANSI_RTF_BYTES.toString(Charsets.UTF_8),
                mismatchedMetadata.rtf,
            )
            assertContentEquals(
                mismatchedMetadata.rtf.encodeToByteArray(),
                produceRtfBytes(plugin, mismatchedMetadata),
            )
        }

    @Test
    fun `legacy RTF without raw metadata keeps UTF-8 producer fallback`() =
        runTest {
            val plugin = DesktopRtfTypePlugin()
            val legacy =
                createRtfPasteItem(
                    identifiers = listOf(DesktopRtfTypePlugin.RTF_ID),
                    rtf = LEGACY_RTF,
                )

            assertNull(legacy.extraInfo?.get(DesktopRtfTypePlugin.RAW_RTF_BASE64_V1))
            assertEquals(LEGACY_RTF.encodeToByteArray().size.toLong(), legacy.size)
            assertContentEquals(LEGACY_RTF.encodeToByteArray(), produceRtfBytes(plugin, legacy))
        }

    private suspend fun captureRtf(
        plugin: DesktopRtfTypePlugin,
        rawBytes: ByteArray,
    ): RtfPasteItem {
        val pasteDao: PasteDao = mockk(relaxed = true)
        val pasteReleaseService: PasteReleaseService = mockk(relaxed = true)
        val pasteTransferable = DesktopReadTransferable(RawRtfTransferable(rawBytes))
        val collector =
            PasteCollector(
                itemCount = 1,
                appInfo = appInfo,
                pasteDao = pasteDao,
                pasteReleaseService = pasteReleaseService,
                sourceContext = PasteSourceContext(source = null, remote = false),
            )
        val flavor = DesktopRtfTypePlugin.RTF_DATA_FLAVOR.toPasteDataFlavor()

        plugin.createPrePasteItem(
            itemIndex = 0,
            identifier = DesktopRtfTypePlugin.RTF_ID,
            pasteTransferable = pasteTransferable,
            pasteCollector = collector,
        )
        plugin.loadRepresentation(
            pasteId = 1L,
            itemIndex = 0,
            identity = DesktopRtfTypePlugin.RTF_ID,
            dataFlavor = flavor,
            dataFlavorMap = mapOf(DesktopRtfTypePlugin.RTF_ID to listOf(flavor)),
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
        return assertIs(capturedItems.captured.single())
    }

    private suspend fun produceRtfBytes(
        plugin: DesktopRtfTypePlugin,
        pasteItem: RtfPasteItem,
    ): ByteArray {
        val transferable =
            assertNotNull(
                DesktopTransferableProducer(listOf(plugin)).produce(
                    pasteItem = pasteItem,
                    localOnly = false,
                ),
            )
        val stream =
            assertIs<InputStream>(
                transferable.getTransferData(DesktopRtfTypePlugin.RTF_DATA_FLAVOR),
            )
        return stream.use { it.readBytes() }
    }
}

private class RawRtfTransferable(
    private val rawBytes: ByteArray,
) : Transferable {

    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DesktopRtfTypePlugin.RTF_DATA_FLAVOR)

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == DesktopRtfTypePlugin.RTF_DATA_FLAVOR

    override fun getTransferData(flavor: DataFlavor?): Any {
        require(isDataFlavorSupported(flavor)) { "Unsupported flavor: $flavor" }
        return ByteArrayInputStream(rawBytes.copyOf())
    }
}
