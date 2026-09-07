package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils

fun PasteData.supportsPlainTextPaste(): Boolean =
    pasteState == PasteState.LOADED && (getType().isUrl() || getType().isHtml())

/**
 * An ephemeral clipboard payload, never a replacement for the stored history item. Retaining the
 * history ID lets the existing paste transaction update recency without inserting converted data.
 * Clear every alternate representation: even primary=true can otherwise publish rich flavors.
 */
fun PasteData.asPlainTextPaste(): PasteData? {
    if (!supportsPlainTextPaste()) return null
    val items = getPasteAppearItems()
    val text =
        when (getType()) {
            PasteType.URL_TYPE -> items.filterIsInstance<PasteUrl>().firstOrNull()?.url
            PasteType.HTML_TYPE ->
                items.filterIsInstance<PasteText>().firstOrNull { it.text.isNotEmpty() }?.text
                    ?: items.filterIsInstance<PasteHtml>().firstOrNull()?.html?.let {
                        getHtmlUtils().getPlainTextForPaste(it)
                    }
            else -> null
        } ?: return null
    // Whitespace-only text is meaningful; do not trim, normalize or use preview/search content.
    if (text.isEmpty()) return null
    val item = createTextPasteItem(text = text)
    return copy(
        pasteAppearItem = item,
        pasteCollection = PasteCollection(emptyList()),
        pasteType = PasteType.TEXT_TYPE.type,
        size = item.size,
        hash = item.hash,
    )
}
