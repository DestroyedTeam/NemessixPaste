package com.destroyedteam.nemessixpaste.paste.plugin.process

import androidx.compose.ui.graphics.toArgb
import com.destroyedteam.nemessixpaste.paste.item.ColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.utils.getColorParser

object TextToColorPlugin : PasteProcessPlugin {

    private val colorParser = getColorParser()

    override fun process(
        pasteCoordinate: PasteCoordinate,
        pasteItems: List<PasteItem>,
        source: String?,
    ): List<PasteItem> {
        if (pasteItems.all { it !is ColorPasteItem }) {
            pasteItems.filterIsInstance<TextPasteItem>().firstOrNull()?.let {
                colorParser.toColor(it.text)?.let { color ->
                    return pasteItems +
                        createColorPasteItem(
                            identifiers = it.identifiers,
                            color = color.toArgb(),
                        )
                }
            }
        }
        return pasteItems
    }
}
