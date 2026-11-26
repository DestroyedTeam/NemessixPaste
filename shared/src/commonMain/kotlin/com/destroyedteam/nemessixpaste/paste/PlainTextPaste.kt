package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteRtf
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils

/** Cheap menu predicate: never parse HTML, read files, run OCR or query another application here. */
fun PasteData.supportsPlainTextPaste(): Boolean {
    if (pasteState != PasteState.LOADED) return false
    val primary = pasteAppearItem ?: return false
    if (primary.getPasteType() != getType()) return false
    return when (primary) {
        is PasteUrl -> primary.url.isNotEmpty()
        is PasteText -> primary.text.isNotEmpty()
        is PasteHtml -> true // Empty HTML still fails closed during actual preparation.
        is PasteRtf, is PasteFiles ->
            getPasteAppearItems().any {
                (it is PasteText && it.text.isNotEmpty()) ||
                    (it is PasteUrl && it.url.isNotEmpty()) ||
                    it is PasteHtml
            }
        else -> false
    }
}

/**
 * An ephemeral clipboard payload, never a replacement for the stored history item. Retaining the
 * history ID lets the existing paste transaction update recency without inserting converted data.
 * Clear every alternate representation: even primary=true can otherwise publish rich flavors.
 */
fun PasteData.asPlainTextPaste(): PasteData? {
    if (!supportsPlainTextPaste()) return null
    val items = getPasteAppearItems()
    val capturedText = items.filterIsInstance<PasteText>().firstOrNull { it.text.isNotEmpty() }?.text

    fun htmlFallback(): String? =
        items.filterIsInstance<PasteHtml>().firstOrNull()?.html?.let {
            getHtmlUtils().getPlainTextForPaste(it)
        }
    val text =
        when (val primary = pasteAppearItem) {
            is PasteUrl -> primary.url
            is PasteText -> primary.text
            is PasteHtml -> capturedText ?: htmlFallback()
            // These are explicitly supplied text representations, never fabricated file names,
            // RTF control words or automatic OCR. Distinct text alternatives are not concatenated:
            // legacy history does not retain the provenance required to infer their order.
            is PasteRtf, is PasteFiles ->
                capturedText ?: items.filterIsInstance<PasteUrl>().firstOrNull()?.url ?: htmlFallback()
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
