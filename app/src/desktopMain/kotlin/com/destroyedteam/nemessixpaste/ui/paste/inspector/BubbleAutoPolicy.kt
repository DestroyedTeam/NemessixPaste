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

    /**
     * Single-pass card analysis shared by [InspectorAnalysisCache], `SidePasteboardContentView`,
     * `BubbleWindow`, and `SubItemInspectorView` so heavy HTML/RTF/RTFD/disk extraction runs at
     * most once per `(pasteId, hash)` and never blocks the AWT EDT.
     */
    fun analyzeForBubble(
        pasteData: PasteData,
        extractor: SubItemExtractorService,
    ): InspectorCardSnapshot {
        if (pasteData.pasteState == PasteState.LOADING) {
            return InspectorCardSnapshot(
                pasteId = pasteData.id,
                hash = pasteData.hash,
                bigBangText = null,
                subItems = emptyList(),
                autoBubbleTab = null,
            )
        }

        val type = pasteData.getType()
        if (type == PasteType.COLOR_TYPE) {
            return InspectorCardSnapshot(
                pasteId = pasteData.id,
                hash = pasteData.hash,
                bigBangText = null,
                subItems = emptyList(),
                autoBubbleTab = null,
            )
        }

        val isComposite =
            pasteData
                .getPasteAppearItems()
                .any { it.extraInfo?.containsKey(CompositeClipboardService.COMPOSITE_DOCUMENT_V1) == true }

        val pasteFiles = pasteData.getPasteItem(PasteFiles::class)

        if (!isComposite) {
            when (type) {
                PasteType.TEXT_TYPE, PasteType.URL_TYPE -> {
                    val text = extractor.extractTextForBigBang(pasteData)
                    val subItems = extractor.extractAll(pasteData)
                    val tab = if (!text.isNullOrBlank()) BubbleWindowTab.BIG_BANG else null
                    return InspectorCardSnapshot(
                        pasteId = pasteData.id,
                        hash = pasteData.hash,
                        bigBangText = text,
                        subItems = subItems,
                        autoBubbleTab = tab,
                    )
                }
                PasteType.FILE_TYPE -> {
                    val isMultiOrDir =
                        pasteFiles != null &&
                            (pasteFiles.count > 1 || pasteFiles.getDirectChildrenCount() > 1)
                    val subItems = if (isMultiOrDir) extractor.extractAll(pasteData) else emptyList()
                    return InspectorCardSnapshot(
                        pasteId = pasteData.id,
                        hash = pasteData.hash,
                        bigBangText = null,
                        subItems = subItems,
                        autoBubbleTab = if (isMultiOrDir) BubbleWindowTab.SUB_ITEMS else null,
                    )
                }
                PasteType.IMAGE_TYPE -> {
                    val isStackedImages = pasteFiles != null && pasteFiles.count > 1
                    val subItems = if (isStackedImages) extractor.extractAll(pasteData) else emptyList()
                    return InspectorCardSnapshot(
                        pasteId = pasteData.id,
                        hash = pasteData.hash,
                        bigBangText = null,
                        subItems = subItems,
                        autoBubbleTab = if (isStackedImages) BubbleWindowTab.SUB_ITEMS else null,
                    )
                }
                else -> Unit
            }
        }

        // Composite, HTML, RTF, or RTFD: extract sub-items once and derive text/tab from the same pass.
        val subItems = extractor.extractAll(pasteData)
        val hasMediaOrFiles =
            subItems.any {
                it.kind == SubItemKind.IMAGE ||
                    it.kind == SubItemKind.FILE ||
                    it.kind == SubItemKind.DIRECTORY
            }
        val text = extractor.extractTextForBigBang(pasteData)
        val autoTab =
            when {
                isComposite && subItems.isNotEmpty() -> BubbleWindowTab.SUB_ITEMS
                hasMediaOrFiles -> BubbleWindowTab.SUB_ITEMS
                !text.isNullOrBlank() -> BubbleWindowTab.BIG_BANG
                subItems.isNotEmpty() -> BubbleWindowTab.SUB_ITEMS
                else -> null
            }
        return InspectorCardSnapshot(
            pasteId = pasteData.id,
            hash = pasteData.hash,
            bigBangText = text,
            subItems = subItems,
            autoBubbleTab = autoTab,
        )
    }

    fun resolveAutoBubbleTab(
        pasteData: PasteData,
        extractor: SubItemExtractorService,
    ): BubbleWindowTab? = analyzeForBubble(pasteData, extractor).autoBubbleTab
}
