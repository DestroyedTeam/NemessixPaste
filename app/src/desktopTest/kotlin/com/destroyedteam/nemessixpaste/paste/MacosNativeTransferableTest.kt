package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.copy
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacosNativeTransferableTest {
    private val codecs = getCodecsUtils()
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0, 1, 2, 3)
    private val rtfd = byteArrayOf(0x72, 0x74, 0x66, 0x64, 0, 0xff.toByte(), 0x80.toByte())
    private val text = "  keep\tspaces\r\n🧪 e\u0301  "

    @Test
    fun `raw PNG suppresses only lossy image alternates and is repeatable`() {
        val html = "<b>original</b>"
        val raw =
            MacosNativeTransferable(
                delegate(mapOf(DataFlavor.imageFlavor to Any(), DataFlavor.selectionHtmlFlavor to html)),
                image = png,
            )
        assertFalse(raw.transferDataFlavors.contains(DataFlavor.imageFlavor))
        assertEquals(html, raw.getTransferData(DataFlavor.selectionHtmlFlavor))
        repeat(2) {
            assertContentEquals(
                png,
                (raw.getTransferData(MacosNativeTransferable.PNG_FLAVOR) as InputStream).readBytes(),
            )
        }
        val exposed = raw.transferDataFlavors
        exposed[0] = DataFlavor.imageFlavor
        assertFalse(raw.transferDataFlavors.contains(DataFlavor.imageFlavor))
    }

    @Test
    fun `RTFD replaces only alternate RTF and retains exact explicit plain text`() {
        val raw =
            MacosNativeTransferable(
                delegate(
                    mapOf(DesktopRtfTypePlugin.RTF_DATA_FLAVOR to "lossy", DataFlavor.stringFlavor to "normalized"),
                ),
                rtfd = rtfd,
                rtfdText = text,
            )
        assertFalse(raw.transferDataFlavors.contains(DesktopRtfTypePlugin.RTF_DATA_FLAVOR))
        assertEquals(text, raw.getTransferData(DataFlavor.stringFlavor))
        repeat(2) {
            assertContentEquals(
                rtfd,
                (raw.getTransferData(MacosNativeTransferable.RTFD_FLAVOR) as InputStream).readBytes(),
            )
        }
    }

    @Test
    fun `RTFD is registered under the native AppKit type not a Java private UTI`() {
        MacosNativeTransferable.registerNativeFormats()
        val map = SystemFlavorMap.getDefaultFlavorMap() as SystemFlavorMap
        assertEquals(listOf("com.apple.flat-rtfd"), map.getNativesForFlavor(MacosNativeTransferable.RTFD_FLAVOR))
        assertEquals(listOf(MacosNativeTransferable.RTFD_FLAVOR), map.getFlavorsForNative("com.apple.flat-rtfd"))
    }

    @Test
    fun `RTFD raw identity and preview are bound across metadata copy and storage`() {
        val item = richItem()
        val stored = PasteItem.fromStoredJson(item.toStoredJson())!!
        assertContentEquals(
            rtfd,
            DesktopRtfTypePlugin.resolveRtfdBytes(stored as com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem),
        )
        assertNull(DesktopRtfTypePlugin.resolveRtfdBytes(item.copy("{\\rtf1 edited}")))
    }

    @Test
    fun `corrupt or mismatched RTFD metadata cannot override content`() {
        val valid = richItem()
        val wrong =
            valid.copy(
                buildJsonObject {
                    put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, codecs.base64Encode(rtfd + byteArrayOf(1)))
                    put(DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1, codecs.hash(valid.rtf.encodeToByteArray()))
                },
            )
        assertNull(DesktopRtfTypePlugin.resolveRtfdBytes(wrong))
        assertNull(DesktopRtfTypePlugin.resolveRtfdBytes(createRtfPasteItem(rtf = "{\\rtf1 legacy}")))
    }

    @Test
    fun `RTFD transport and fallback streams can each be probed repeatedly`() =
        runTest {
            val output =
                assertNotNull(DesktopTransferableProducer(listOf(DesktopRtfTypePlugin())).produce(richItem(), false))
            repeat(3) {
                assertContentEquals(
                    rtfd,
                    (output.getTransferData(MacosNativeTransferable.RTFD_FLAVOR) as InputStream).readBytes(),
                )
                assertTrue(
                    (
                        output.getTransferData(
                            DesktopRtfTypePlugin.RTF_DATA_FLAVOR,
                        ) as InputStream
                    ).readBytes().isNotEmpty(),
                )
                assertEquals(text, output.getTransferData(DataFlavor.stringFlavor))
            }
        }

    private fun richItem(): com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem {
        val preview = "{\\rtf1 preview}"
        return createRtfPasteItem(
            identifiers = listOf(MacosNativeTransferable.RTFD_ID),
            rtf = preview,
            rawBytes = rtfd,
            extraInfo =
                buildJsonObject {
                    put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, codecs.base64Encode(rtfd))
                    put(DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1, codecs.hash(preview.encodeToByteArray()))
                    put(DesktopRtfTypePlugin.RTFD_PLAIN_V1, text)
                },
        )
    }

    private fun delegate(values: Map<DataFlavor, Any>): Transferable =
        object : Transferable {
            override fun getTransferDataFlavors(): Array<DataFlavor> = values.keys.toTypedArray()

            override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in values

            override fun getTransferData(flavor: DataFlavor?): Any = requireNotNull(values[flavor])
        }
}
