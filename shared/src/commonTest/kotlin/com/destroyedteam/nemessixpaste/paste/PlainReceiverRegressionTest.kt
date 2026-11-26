package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlainReceiverRegressionTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val exact = " \tcode  line\r\n\r\n🧪 e\u0301\u00a0tail  "

    @Test
    fun `image with captured text can explicitly paste only that text`() {
        assertEquals(exact, text(history(image(), createTextPasteItem(text = exact))))
    }

    @Test
    fun `file with text uses captured text not file names or paths`() {
        assertEquals(exact, text(history(file(), createTextPasteItem(text = exact))))
    }

    @Test
    fun `RTF with captured text has a plain text route without decoding RTF commands`() {
        val data =
            history(createRtfPasteItem(rtf = "{\\rtf1 not-the-captured-text}"), createTextPasteItem(text = exact))
        assertEquals(exact, text(data))
    }

    @Test
    fun `text image and file remain one immutable history item during conversion`() {
        val primary = createTextPasteItem(text = exact)
        val data = history(primary, image(), file())
        val stored = data.toStoredJson()
        val plain = assertNotNull(data.asPlainTextPaste())
        assertEquals(exact, assertIs<TextPasteItem>(plain.pasteAppearItem).text)
        assertEquals(1, plain.getPasteAppearItems().size)
        assertEquals(data.id, plain.id)
        assertEquals(data.createTime, plain.createTime)
        assertEquals(data.appInstanceId, plain.appInstanceId)
        assertEquals(stored, data.toStoredJson())
        assertTrue(data.supportsPlainTextPaste())
    }

    @Test
    fun `file and exact Link can explicitly become a URL string`() {
        val url = "custom-app://open/a%2Fb?q=a%20b&plus=%2B#section"
        assertEquals(url, text(history(file(), createUrlPasteItem(url = url))))
    }

    @Test
    fun `whitespace-only captured text survives an image primary item`() {
        val whitespace = " \t\r\n  "
        assertEquals(whitespace, text(history(image(), createTextPasteItem(text = whitespace))))
    }

    @Test
    fun `image and file without text do not fabricate OCR names or paths`() {
        for (data in listOf(history(image()), history(file()), history(image(), file()))) {
            assertFalse(data.supportsPlainTextPaste())
            assertNull(data.asPlainTextPaste())
        }
    }

    @Test
    fun `loading or inconsistent primary identity fails closed`() {
        val data = history(image(), createTextPasteItem(text = exact))
        assertFalse(data.copy(pasteState = PasteState.LOADING).supportsPlainTextPaste())
        assertNull(data.copy(pasteState = PasteState.LOADING).asPlainTextPaste())
        assertFalse(data.copy(pasteType = PasteType.URL_TYPE.type).supportsPlainTextPaste())
        assertNull(data.copy(pasteType = PasteType.URL_TYPE.type).asPlainTextPaste())
    }

    private fun image() =
        ImagesPasteItem(
            identifiers = listOf("image/png"),
            count = 1,
            hash = "image-fixture",
            size = 8,
            basePath = null,
            fileInfoTreeMap = emptyMap(),
            relativePathList = listOf("image.png"),
        )

    private fun file() =
        FilesPasteItem(
            identifiers = listOf("application/x-java-file-list"),
            count = 1,
            hash = "file-fixture",
            size = 8,
            basePath = null,
            fileInfoTreeMap = emptyMap(),
            relativePathList = listOf("not-the-selected-text.txt"),
        )

    private fun history(
        primary: PasteItem,
        vararg alternatives: PasteItem,
    ) = PasteData(
        id = 57,
        appInstanceId = "plain-receiver-fixture",
        pasteAppearItem = primary,
        pasteCollection = PasteCollection(alternatives.toList()),
        pasteType = primary.getPasteType().type,
        size = primary.size,
        hash = primary.hash,
        pasteState = PasteState.LOADED,
        createTime = 1234,
    )

    private fun text(data: PasteData): String =
        assertIs<TextPasteItem>(assertNotNull(data.asPlainTextPaste()).pasteAppearItem).text
}
