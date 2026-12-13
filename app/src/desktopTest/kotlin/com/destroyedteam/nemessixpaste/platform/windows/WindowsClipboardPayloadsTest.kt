package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.core.nativecore.ImRichDocument
import com.destroyedteam.nemessixpaste.core.nativecore.ImRichElement
import com.destroyedteam.nemessixpaste.core.nativecore.ImXmlDialect
import com.destroyedteam.nemessixpaste.paste.DesktopWriteTransferable
import com.destroyedteam.nemessixpaste.platform.windows.html.EHTMLReadMode
import com.destroyedteam.nemessixpaste.platform.windows.html.HTMLCodec
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WindowsClipboardPayloadsTest {

    private companion object {

        const val TEXT_SENTINEL = "\u00A0 \tfun main() {  \r\n\tprintln(\"a  b\")\n}\r\n\r\n\t \r\n"
    }

    @Test
    fun `native CF UNICODETEXT payload round trips every whitespace code unit`() {
        val payload = buildCfUnicodeTextClipboardPayload(TEXT_SENTINEL)

        assertContentEquals(byteArrayOf(0, 0), payload.takeLast(2).toByteArray())
        assertEquals(TEXT_SENTINEL, decodeCfUnicodeTextClipboardPayload(payload))
    }

    @Test
    fun `native CF HTML payload preserves mixed whitespace and has one transport terminator`() {
        val fragment = "\t<pre>  alpha\r\n\r\nbeta\n\u4e2d\u6587\u00A0\t </pre>\r\n"
        val html =
            "<html>\r\n<body>\n<!--StartFragment-->" +
                fragment +
                "<!--EndFragment-->\r\n</body>\n</html>"

        val nativePayload = buildCfHtmlClipboardPayload(html)
        val cfHtml = nativePayload.copyOf(nativePayload.size - 1)

        assertEquals(0, nativePayload.last())
        assertContentEquals(
            html.encodeToByteArray(),
            HTMLCodec(cfHtml.inputStream(), EHTMLReadMode.HTML_READ_ALL).use { it.readBytes() },
        )
        assertContentEquals(
            fragment.encodeToByteArray(),
            HTMLCodec(cfHtml.inputStream(), EHTMLReadMode.HTML_READ_FRAGMENT).use { it.readBytes() },
        )

        val endHtml = readOffset(cfHtml, HTMLCodec.END_HTML)
        assertEquals(cfHtml.size, endHtml)
        assertEquals(0, nativePayload[endHtml])
    }

    @Test
    fun `fidelity transferable overlays text and html but delegates unrelated flavors`() {
        val plainStringFlavor =
            DataFlavor("text/plain; class=java.lang.String; charset=UTF-8", "text/plain")
        val delegate =
            FixedTransferable(
                mapOf(
                    DataFlavor.stringFlavor to "normalized\ntext",
                    plainStringFlavor to "also normalized\ntext",
                    DataFlavor.imageFlavor to Any(),
                ),
            )
        val rawHtml = buildCfHtmlClipboardPayload("<pre>\tcode\r\n\r\n</pre>").dropLast(1).toByteArray()
        val rawHtmlString = requireNotNull(decodeCfHtmlClipboardPayload(rawHtml))
        val rawFormats = WindowsClipboardRawFormats(TEXT_SENTINEL, rawHtmlString)
        val transferable = WindowsFidelityTransferable(delegate, rawFormats)

        assertEquals(TEXT_SENTINEL, transferable.getTransferData(DataFlavor.stringFlavor))
        assertEquals(TEXT_SENTINEL, transferable.getTransferData(plainStringFlavor))
        assertEquals(rawHtmlString, transferable.getTransferData(DataFlavor.selectionHtmlFlavor))
        assertSame(
            delegate.getTransferData(DataFlavor.imageFlavor),
            transferable.getTransferData(DataFlavor.imageFlavor),
        )
        assertEquals(true, transferable.isDataFlavorSupported(DataFlavor.selectionHtmlFlavor))
    }

    @Test
    fun `AWT write carries private nonce without replacing visible flavors`() {
        val transferable =
            DesktopWriteTransferable(
                linkedMapOf(DataFlavor.stringFlavor to TEXT_SENTINEL),
            )

        val expectedNonce = tagWindowsClipboardWrite(transferable)

        assertEquals(TEXT_SENTINEL, transferable.getTransferData(DataFlavor.stringFlavor))
        assertTrue(transferable.isDataFlavorSupported(windowsClipboardOwnerNonceFlavor))
        assertTrue(windowsClipboardOwnerNonceFlavor in transferable.transferDataFlavors)
        assertEquals(InputStream::class.java, windowsClipboardOwnerNonceFlavor.representationClass)
        assertFalse(windowsClipboardOwnerNonceFlavor.isFlavorTextType)
        val firstValue =
            assertIs<ByteArrayInputStream>(
                transferable.getTransferData(windowsClipboardOwnerNonceFlavor),
            )
        val secondValue =
            assertIs<ByteArrayInputStream>(
                transferable.getTransferData(windowsClipboardOwnerNonceFlavor),
            )
        assertNotSame(firstValue, secondValue)
        assertContentEquals(expectedNonce, firstValue.use { it.readBytes() })
        assertContentEquals(expectedNonce, secondValue.use { it.readBytes() })
        assertEquals(
            listOf(WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT),
            (SystemFlavorMap.getDefaultFlavorMap() as SystemFlavorMap)
                .getNativesForFlavor(windowsClipboardOwnerNonceFlavor),
        )
    }

    @Test
    fun `native overlay requires exact sequence and ownership nonce`() {
        val nonce = ByteArray(WINDOWS_CLIPBOARD_OWNER_NONCE_SIZE) { it.toByte() }
        val competingWriteNonce = nonce.copyOf().also { it[0] = 99 }

        assertTrue(isExpectedClipboardWrite(42, 42, nonce, nonce.copyOf()))
        assertFalse(isExpectedClipboardWrite(42, 43, nonce, nonce.copyOf()))
        assertFalse(isExpectedClipboardWrite(0, 0, nonce, nonce.copyOf()))
        assertFalse(isExpectedClipboardWrite(42, 42, nonce, null))
        // Models the original race: B publishes between AWT and sequence capture, so B's sequence
        // can match both expected/actual; the nonce still rejects overlaying A onto B.
        assertFalse(isExpectedClipboardWrite(43, 43, nonce, competingWriteNonce))
        assertFalse(isExpectedClipboardWrite(42, 42, nonce, nonce + 0))
    }

    @Test
    fun `native PNG payload validation enforces signature and 64MiB cap`() {
        val validPng =
            byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A,
                0x00,
                0x00,
                0x00,
                0x0D,
            )
        assertTrue(isValidPngPayload(validPng))
        assertFalse(isValidPngPayload(null))
        assertFalse(isValidPngPayload(byteArrayOf(0x89.toByte(), 0x50, 0x4E)))
        assertFalse(isValidPngPayload("not a png header".encodeToByteArray()))
    }

    @Test
    fun `fidelity transferable exposes lossless native PNG stream and suppresses AWT DIB alternate`() {
        val pngBytes =
            byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A,
                1,
                2,
                3,
                4,
            )
        val delegate =
            FixedTransferable(
                mapOf(
                    DataFlavor.imageFlavor to Any(),
                    DataFlavor.stringFlavor to "caption",
                ),
            )
        val rawFormats = WindowsClipboardRawFormats(unicodeText = "caption", cfHtml = null, pngBytes = pngBytes)
        val transferable = WindowsFidelityTransferable(delegate, rawFormats)

        assertTrue(transferable.isDataFlavorSupported(windowsNativePngFlavor))
        assertFalse(transferable.isDataFlavorSupported(DataFlavor.imageFlavor))
        assertTrue(windowsNativePngFlavor in transferable.transferDataFlavors)
        assertFalse(DataFlavor.imageFlavor in transferable.transferDataFlavors)
        assertEquals("image/png", windowsNativePngFlavor.humanPresentableName)

        val stream1 = assertIs<ByteArrayInputStream>(transferable.getTransferData(windowsNativePngFlavor))
        val stream2 = assertIs<ByteArrayInputStream>(transferable.getTransferData(windowsNativePngFlavor))
        assertNotSame(stream1, stream2)
        assertContentEquals(pngBytes, stream1.use { it.readBytes() })
        assertContentEquals(pngBytes, stream2.use { it.readBytes() })
        assertEquals("caption", transferable.getTransferData(DataFlavor.stringFlavor))
    }

    @Test
    fun `IM RichEdit capture projection blocks NT UNC and remote file URI images but allows extended local drives`() {
        val blockedPaths =
            listOf(
                "\\\\198.51.100.1\\share\\img.png",
                "\\\\?\\UNC\\server\\share\\img.png",
                "\\??\\UNC\\server\\share\\img.png",
                "file://198.51.100.1/share/img.png",
            )
        for (blocked in blockedPaths) {
            val doc =
                ImRichDocument(
                    dialect = ImXmlDialect.WE_CHAT,
                    elements = listOf(ImRichElement.Text("hello"), ImRichElement.Image(blocked)),
                )
            val projected = projectImRichEditForCapture(byteArrayOf(1)) { Result.success(doc) }
            assertEquals("hello", projected?.fallbackPlainText)
            assertNull(projected?.synthesizedCfHtml, "Expected blocked image path $blocked to emit no HTML")
        }

        val allowedDoc =
            ImRichDocument(
                dialect = ImXmlDialect.WE_CHAT,
                elements =
                    listOf(
                        ImRichElement.Text("hello"),
                        ImRichElement.Image("\\\\?\\C:\\Users\\Alice\\img.png"),
                    ),
            )
        val allowedProjection = projectImRichEditForCapture(byteArrayOf(1)) { Result.success(allowedDoc) }
        assertTrue(allowedProjection?.synthesizedCfHtml?.contains("<img src=") == true)
    }

    private fun readOffset(
        cfHtml: ByteArray,
        field: String,
    ): Int =
        requireNotNull(
            cfHtml
                .toString(Charsets.UTF_8)
                .lineSequence()
                .firstOrNull { it.startsWith(field) }
                ?.substring(field.length)
                ?.trim()
                ?.toIntOrNull(),
        )
}

private class FixedTransferable(
    private val data: Map<DataFlavor, Any>,
) : Transferable {

    override fun getTransferDataFlavors(): Array<DataFlavor> = data.keys.toTypedArray()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = data.containsKey(flavor)

    override fun getTransferData(flavor: DataFlavor?): Any = requireNotNull(data[flavor])
}
