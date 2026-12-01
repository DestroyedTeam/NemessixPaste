package com.destroyedteam.nemessixpaste.paste.plugin.type

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteTransferable
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem.Companion.updateExtraInfo
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties.BACKGROUND
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.html.HTMLCodec
import com.destroyedteam.nemessixpaste.plugin.office.OfficeHtmlPlugin
import com.destroyedteam.nemessixpaste.utils.HtmlColorUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.awt.datatransfer.DataFlavor
import java.io.InputStream

class DesktopHtmlTypePlugin(
    private val platform: Platform,
) : HtmlTypePlugin {

    companion object {

        const val HTML_ID = "text/html"
        const val RAW_HTML_BASE64_V1 = "rawHtmlBase64V1"

        private val codecs = getCodecsUtils()

        internal fun resolveTransportBytes(item: HtmlPasteItem): ByteArray {
            val raw =
                runCatching {
                    val encoded =
                        item.extraInfo
                            ?.get(RAW_HTML_BASE64_V1)
                            ?.jsonPrimitive
                            ?.contentOrNull ?: return@runCatching null
                    codecs.base64Decode(encoded).takeIf {
                        it.size.toLong() == item.size &&
                            codecs.hash(it) == item.hash &&
                            it.toString(Charsets.UTF_8) == item.html
                    }
                }.getOrNull()
            return raw ?: item.html.encodeToByteArray()
        }

        private val officeHtmlPlugin = OfficeHtmlPlugin()
    }

    override fun getPasteType(): PasteType = PasteType.HTML_TYPE

    override fun getIdentifiers(): List<String> =
        if (platform.isMacos()) listOf(HTML_ID, MacosNativeTransferable.HTML_ID) else listOf(HTML_ID)

    override fun createPrePasteItem(
        itemIndex: Int,
        identifier: String,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        createHtmlPasteItem(
            identifiers = listOf(identifier),
            html = "",
        ).let {
            pasteCollector.preCollectItem(itemIndex, this::class, it)
        }
    }

    override suspend fun doLoadRepresentation(
        transferData: Any,
        pasteId: Long,
        itemIndex: Int,
        identity: String,
        dataFlavor: PasteDataFlavor,
        dataFlavorMap: Map<String, List<PasteDataFlavor>>,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        val raw =
            if (identity == MacosNativeTransferable.HTML_ID && transferData is InputStream) {
                transferData.use { it.readBytes() }
            } else {
                null
            }
        if (raw != null || transferData is String) {
            val html = raw?.toString(Charsets.UTF_8) ?: extractHtml(transferData as String)
            val background = HtmlColorUtils.getBackgroundColor(html) ?: Color.Transparent
            val update: (PasteItem) -> PasteItem = { pasteItem ->
                createHtmlPasteItem(
                    identifiers = pasteItem.identifiers,
                    html = html,
                    extraInfo =
                        updateExtraInfo(
                            pasteItem.extraInfo,
                            update = {
                                put(BACKGROUND, background.toArgb())
                                if (raw != null && !raw.contentEquals(html.encodeToByteArray())) {
                                    put(RAW_HTML_BASE64_V1, codecs.base64Encode(raw))
                                }
                            },
                        ),
                    rawBytes = raw,
                )
            }
            pasteCollector.updateCollectItem(itemIndex, this::class, update)
        }
    }

    override suspend fun buildTransferable(
        pasteItem: PasteItem,
        mixedCategory: Boolean,
        map: MutableMap<PasteDataFlavor, Any>,
    ) {
        pasteItem as HtmlPasteItem
        val plainTextFlavor = DataFlavor.stringFlavor.toPasteDataFlavor()
        if (!map.containsKey(plainTextFlavor)) {
            map[plainTextFlavor] = getHtmlUtils().getPlainTextForPaste(pasteItem.html)
        }
        var currentHtml = pasteItem.html
        if (platform.isWindows()) {
            currentHtml = String(HTMLCodec.convertToHTMLFormat(currentHtml), Charsets.UTF_8)
        }
        if (platform.isMacos()) {
            // Keep this before text/html String alternates: AWT resolves duplicate native
            // formats by Transferable order. Other Java callers can still request Strings.
            map[MacosNativeTransferable.HTML_FLAVOR.toPasteDataFlavor()] =
                resolveTransportBytes(pasteItem).inputStream()
        }
        map[DataFlavor.selectionHtmlFlavor.toPasteDataFlavor()] = currentHtml
        map[DataFlavor.fragmentHtmlFlavor.toPasteDataFlavor()] = currentHtml
        map[DataFlavor.allHtmlFlavor.toPasteDataFlavor()] = currentHtml
    }

    private fun extractHtml(inputStr: String): String {
        // this is microsoft html format
        // https://learn.microsoft.com/zh-cn/windows/win32/dataxchg/html-clipboard-format?redirectedfrom=MSDN
        return if (inputStr.startsWith("Version:")) {
            extractHtmlFromMicrosoftHtml(inputStr)
        } else {
            inputStr
        }
    }

    private fun extractHtmlFromMicrosoftHtml(inputStr: String): String {
        // CF_HTML offsets are UTF-8 byte offsets, not String character indexes. Slice the
        // transport envelope by those offsets so leading/trailing whitespace, CRLF, tabs,
        // entities and the document's original markup remain byte-for-byte unchanged. Parsing
        // and serializing the DOM here used to rewrite the payload merely to add a charset meta
        // tag; the clipboard String is already decoded, and preview sanitization belongs only in
        // the derived preview path.
        val bytes = inputStr.encodeToByteArray()
        val start = readCfHtmlOffset(inputStr, "StartHTML")
        val end = readCfHtmlOffset(inputStr, "EndHTML")
        if (start != null && end != null && start in 0..bytes.size && end in start..bytes.size) {
            return bytes.copyOfRange(start, end).toString(Charsets.UTF_8)
        }

        // Some producers publish incomplete/legacy headers. Preserve the old recovery behavior,
        // but remove only the CF_HTML transport terminator rather than normalizing the document.
        val htmlStart = inputStr.indexOfFirst { it == '<' }
        return (if (htmlStart >= 0) inputStr.substring(htmlStart) else inputStr)
            .removeSuffix("\u0000")
    }

    private fun readCfHtmlOffset(
        inputStr: String,
        field: String,
    ): Int? =
        inputStr
            .lineSequence()
            .firstOrNull { it.startsWith("$field:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toIntOrNull()

    override fun normalizeHtml(
        html: String,
        source: String?,
    ): String =
        source?.let {
            if (officeHtmlPlugin.match(source)) {
                officeHtmlPlugin.officeNormalizationHTML(html)
            } else {
                html
            }
        } ?: html
}
