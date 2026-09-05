package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasteStoredCodecTest {

    private companion object {

        const val WHITESPACE_SENTINEL = "\u00A0 \tfoo  \r\n\r\nbar\t \r\n"
        const val HTML_SENTINEL =
            " \r\n<html><body><pre>\tval text = &quot;a  b&quot;\r\n\r\nend\u00A0&nbsp;  " +
                "</pre></body></html>\r\n\t "
        const val RTF_SENTINEL =
            "\t \r\n{\\rtf1\\ansi\\deff0 {\\fonttbl {\\f0 Menlo;}}\\f0 code\\tab  value\\line\\line end}\r\n \t"
    }

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `stored text item roundtrip preserves whitespace exactly`() {
        val original = createTextPasteItem(text = WHITESPACE_SENTINEL)

        val restored = PasteItem.fromStoredJson(original.toStoredJson())

        assertTrue(restored is TextPasteItem)
        assertEquals(WHITESPACE_SENTINEL, restored.text)
        assertEquals(original.hash, restored.hash)
        assertEquals(original.size, restored.size)
        assertEquals(original.toStoredJson(), restored.toStoredJson())
    }

    @Test
    fun `stored collection roundtrip preserves text whitespace exactly`() {
        val original =
            PasteCollection(
                listOf(
                    createTextPasteItem(text = WHITESPACE_SENTINEL),
                ),
            )

        val restored = PasteCollection.fromStoredJson(original.toStoredJson())
        val restoredItem = restored.pasteItems.single()

        assertTrue(restoredItem is TextPasteItem)
        assertEquals(WHITESPACE_SENTINEL, restoredItem.text)
        assertEquals(original.pasteItems.single().toStoredJson(), restoredItem.toStoredJson())
    }

    @Test
    fun `stored PasteData roundtrip preserves text html and rtf payloads exactly`() {
        val html = createHtmlPasteItem(identifiers = listOf("text/html"), html = HTML_SENTINEL)
        val text = createTextPasteItem(identifiers = listOf("text/plain"), text = WHITESPACE_SENTINEL)
        val rtf = createRtfPasteItem(identifiers = listOf("text/rtf"), rtf = RTF_SENTINEL)
        val original =
            PasteData(
                appInstanceId = "fidelity-storage-test",
                pasteAppearItem = html,
                pasteCollection = PasteCollection(listOf(text, rtf)),
                pasteType = PasteType.HTML_TYPE.type,
                size = html.size + text.size + rtf.size,
                hash = html.hash,
            )

        val restored = requireNotNull(PasteData.fromStoredJson(original.toStoredJson()))

        assertEquals(HTML_SENTINEL, (restored.pasteAppearItem as HtmlPasteItem).html)
        assertEquals(WHITESPACE_SENTINEL, (restored.pasteCollection.pasteItems[0] as TextPasteItem).text)
        assertEquals(RTF_SENTINEL, (restored.pasteCollection.pasteItems[1] as RtfPasteItem).rtf)
        assertEquals(original.toStoredJson(), restored.toStoredJson())
    }

    @Test
    fun `stored collection roundtrip keeps every item`() {
        val original =
            PasteCollection(
                listOf(
                    createTextPasteItem(text = "first"),
                    createTextPasteItem(text = "second"),
                ),
            )

        val restored = PasteCollection.fromStoredJson(original.toStoredJson())

        assertEquals(original.pasteItems.size, restored.pasteItems.size)
        assertEquals(original.pasteItems.map { it.toStoredJson() }, restored.pasteItems.map { it.toStoredJson() })
        assertEquals(emptyList(), restored.pasteItems.first().identifiers)
    }

    @Test
    fun `stored collection rejects unknown item type atomically`() {
        val stored =
            buildJsonArray {
                add(createTextPasteItem(text = "known").toStoredJson())
                add("""{"type":999,"hash":"future"}""")
            }.toString()

        assertFailsWith<IllegalArgumentException> {
            PasteCollection.fromStoredJson(stored)
        }
    }

    @Test
    fun `stored PasteData rejects unknown appear item`() {
        val stored =
            buildJsonObject {
                put("appInstanceId", "compatibility-test")
                put("favorite", false)
                put("pasteAppearItem", """{"type":999,"hash":"future"}""")
                put("pasteCollection", "[]")
                put("pasteType", 999)
                put("size", 0L)
                put("hash", "future")
            }.toString()

        assertNull(PasteData.fromStoredJson(stored))
    }

    @Test
    fun `database mapper tolerates unknown appear item and skips bad collection items`() {
        val knownItem = createTextPasteItem(text = "known")
        val storedCollection =
            buildJsonArray {
                add(knownItem.toStoredJson())
                add("""{"type":999,"hash":"future"}""")
                add("not-json")
            }.toString()

        val mapped = mapDatabaseRow("""{"type":999,"hash":"future"}""", storedCollection)

        assertNull(mapped.pasteAppearItem)
        assertEquals(1, mapped.pasteCollection.pasteItems.size)
        assertEquals(
            knownItem.toStoredJson(),
            mapped.pasteCollection.pasteItems
                .single()
                .toStoredJson(),
        )
    }

    @Test
    fun `database mapper uses empty collection when stored JSON is corrupt`() {
        val mapped = mapDatabaseRow(null, "not-json")

        assertEquals(emptyList(), mapped.pasteCollection.pasteItems)
    }

    private fun mapDatabaseRow(
        pasteAppearItem: String?,
        pasteCollection: String,
    ): PasteData =
        PasteData.mapper(
            id = 1L,
            appInstanceId = "database-test",
            favorite = false,
            pasteAppearItem = pasteAppearItem,
            pasteCollection = pasteCollection,
            pasteType = PasteType.TEXT_TYPE.type.toLong(),
            source = null,
            size = 0L,
            hash = "database-test",
            createTime = 1L,
            pasteSearchContent = null,
            pasteState = PasteState.LOADED.toLong(),
            remote = false,
        )
}
