package com.destroyedteam.nemessixpaste.paste.plugin.type

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
import kotlinx.serialization.json.put
import java.awt.datatransfer.DataFlavor

class DesktopHtmlTypePlugin(
    private val platform: Platform,
) : HtmlTypePlugin {

    companion object {

        const val HTML_ID = "text/html"

        private val officeHtmlPlugin = OfficeHtmlPlugin()
    }

    override fun getPasteType(): PasteType = PasteType.HTML_TYPE

    override fun getIdentifiers(): List<String> = listOf(HTML_ID)

    override fun createPrePasteItem(
        itemIndex: Int,
        identifier: String,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        createHtmlPasteItem(
            identifiers = listOf(HTML_ID),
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
        if (transferData is String) {
            val html = extractHtml(transferData)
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
                            },
                        ),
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
        var currentHtml = pasteItem.html
        if (platform.isWindows()) {
            currentHtml = String(HTMLCodec.convertToHTMLFormat(currentHtml), Charsets.UTF_8)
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
