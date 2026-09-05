package com.destroyedteam.nemessixpaste.paste.plugin.process

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.utils.getUrlUtils
import com.destroyedteam.nemessixpaste.utils.normalizeUrl

object GenerateUrlPlugin : PasteProcessPlugin {

    private val urlUtils = getUrlUtils()

    override fun process(
        pasteCoordinate: PasteCoordinate,
        pasteItems: List<PasteItem>,
        source: String?,
    ): List<PasteItem> {
        if (pasteItems.all { it !is UrlPasteItem }) {
            pasteItems.filterIsInstance<TextPasteItem>().firstOrNull()?.let {
                val text = normalizeUrl(it.text)
                if (urlUtils.isValidUrl(text)) {
                    return pasteItems +
                        createUrlPasteItem(
                            identifiers = it.identifiers,
                            url = text,
                        )
                }
            }
        }
        return pasteItems
    }
}
