package com.destroyedteam.nemessixpaste.ui.paste.inspector

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles

/**
 * Decides whether selecting a clipboard card on the bottom shelf should automatically show
 * the non-intrusive floating [com.destroyedteam.nemessixpaste.ui.BubbleWindow] above it,
 * and which tab should be active by default.
 *
 * Design contract:
 * - Single ordinary file, single image, color swatch, or loading placeholder: do NOT auto-pop.
 * - Multi-file stack, multi-file folder, multi-image stack, explicit Composite clip, or rich
 *   HTML/RTF/RTFD carrying embedded media/files: auto-pop on [BubbleWindowTab.SUB_ITEMS].
 * - Single/long/multi-paragraph text, code, URLs, or text-centric HTML/RTF: auto-pop on
 *   [BubbleWindowTab.BIG_BANG].
 */
object BubbleAutoPolicy {

    fun resolveAutoBubbleTab(
        pasteData: PasteData,
        extractor: SubItemExtractorService,
    ): BubbleWindowTab? {
        if (pasteData.pasteState == PasteState.LOADING) return null

        val type = pasteData.getType()
        if (type == PasteType.COLOR_TYPE) return null

        val isComposite =
            pasteData
                .getPasteAppearItems()
                .any { it.extraInfo?.containsKey(CompositeClipboardService.COMPOSITE_DOCUMENT_V1) == true }

        val pasteFiles = pasteData.getPasteItem(PasteFiles::class)

        if (!isComposite) {
            when (type) {
                PasteType.FILE_TYPE -> {
                    val isMultiOrDir =
                        pasteFiles != null &&
                            (pasteFiles.count > 1 || pasteFiles.getDirectChildrenCount() > 1)
                    return if (isMultiOrDir) BubbleWindowTab.SUB_ITEMS else null
                }
                PasteType.IMAGE_TYPE -> {
                    val isStackedImages = pasteFiles != null && pasteFiles.count > 1
                    return if (isStackedImages) BubbleWindowTab.SUB_ITEMS else null
                }
                PasteType.TEXT_TYPE, PasteType.URL_TYPE -> {
                    val text = extractor.extractTextForBigBang(pasteData)
                    return if (!text.isNullOrBlank()) BubbleWindowTab.BIG_BANG else null
                }
                else -> Unit
            }
        }

        // Composite, HTML, RTF, or RTFD: inspect whether structured sub-items (images/files/links) exist.
        val subItems = extractor.extractAll(pasteData)
        val hasMediaOrFiles =
            subItems.any {
                it.kind == SubItemKind.IMAGE ||
                    it.kind == SubItemKind.FILE ||
                    it.kind == SubItemKind.DIRECTORY
            }
        if (isComposite && subItems.isNotEmpty()) {
            return BubbleWindowTab.SUB_ITEMS
        }
        if (hasMediaOrFiles) {
            return BubbleWindowTab.SUB_ITEMS
        }

        val text = extractor.extractTextForBigBang(pasteData)
        if (!text.isNullOrBlank()) {
            return BubbleWindowTab.BIG_BANG
        }

        return if (subItems.isNotEmpty()) BubbleWindowTab.SUB_ITEMS else null
    }
}
