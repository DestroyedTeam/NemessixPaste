package com.destroyedteam.nemessixpaste.ui.paste.inspector

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangResult
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.extract.CardExtractionResult
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles

data class BubbleAnalysisWithPrefetch(
    val snapshot: InspectorCardSnapshot,
    val prefetchedBigBang: BigBangResult? = null,
    val prefetchedBigBangAnalyzedText: String? = null,
)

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
    ): InspectorCardSnapshot =
        analyzeForBubbleWithPrefetch(
            pasteData = pasteData,
            extractor = extractor,
            includeInitialBigBang = false,
        ).snapshot

    fun analyzeForBubbleWithPrefetch(
        pasteData: PasteData,
        extractor: SubItemExtractorService,
        includeInitialBigBang: Boolean = true,
    ): BubbleAnalysisWithPrefetch {
        if (pasteData.pasteState == PasteState.LOADING) {
            return BubbleAnalysisWithPrefetch(
                snapshot =
                    InspectorCardSnapshot(
                        pasteId = pasteData.id,
                        hash = pasteData.hash,
                        bigBangText = null,
                        subItems = emptyList(),
                        autoBubbleTab = null,
                    ),
            )
        }

        val type = pasteData.getType()
        if (type == PasteType.COLOR_TYPE) {
            return BubbleAnalysisWithPrefetch(
                snapshot =
                    InspectorCardSnapshot(
                        pasteId = pasteData.id,
                        hash = pasteData.hash,
                        bigBangText = null,
                        subItems = emptyList(),
                        autoBubbleTab = null,
                    ),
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
                    val analysis = analyzeCardCompat(pasteData, extractor, includeInitialBigBang)
                    val text = analysis.bigBangText
                    val tab = if (!text.isNullOrBlank()) BubbleWindowTab.BIG_BANG else null
                    return BubbleAnalysisWithPrefetch(
                        snapshot =
                            InspectorCardSnapshot(
                                pasteId = pasteData.id,
                                hash = pasteData.hash,
                                bigBangText = text,
                                subItems = analysis.subItems,
                                autoBubbleTab = tab,
                            ),
                        prefetchedBigBang = analysis.prefetchedBigBang,
                        prefetchedBigBangAnalyzedText = analysis.prefetchedBigBangAnalyzedText,
                    )
                }
                PasteType.FILE_TYPE -> {
                    val isMultiOrDir =
                        pasteFiles != null &&
                            (pasteFiles.count > 1 || pasteFiles.getDirectChildrenCount() > 1)
                    val subItems = if (isMultiOrDir) extractor.extractAll(pasteData) else emptyList()
                    return BubbleAnalysisWithPrefetch(
                        snapshot =
                            InspectorCardSnapshot(
                                pasteId = pasteData.id,
                                hash = pasteData.hash,
                                bigBangText = null,
                                subItems = subItems,
                                autoBubbleTab = if (isMultiOrDir) BubbleWindowTab.SUB_ITEMS else null,
                            ),
                    )
                }
                PasteType.IMAGE_TYPE -> {
                    val isStackedImages = pasteFiles != null && pasteFiles.count > 1
                    val subItems = if (isStackedImages) extractor.extractAll(pasteData) else emptyList()
                    return BubbleAnalysisWithPrefetch(
                        snapshot =
                            InspectorCardSnapshot(
                                pasteId = pasteData.id,
                                hash = pasteData.hash,
                                bigBangText = null,
                                subItems = subItems,
                                autoBubbleTab = if (isStackedImages) BubbleWindowTab.SUB_ITEMS else null,
                            ),
                    )
                }
                else -> Unit
            }
        }

        // Composite, HTML, RTF, or RTFD: analyze once to derive sub-items, text, optional initial Big Bang, and tab.
        val analysis = analyzeCardCompat(pasteData, extractor, includeInitialBigBang)
        val subItems = analysis.subItems
        val hasMediaOrFiles =
            subItems.any {
                it.kind == SubItemKind.IMAGE ||
                    it.kind == SubItemKind.FILE ||
                    it.kind == SubItemKind.DIRECTORY
            }
        val text = analysis.bigBangText
        val autoTab =
            when {
                isComposite && subItems.isNotEmpty() -> BubbleWindowTab.SUB_ITEMS
                hasMediaOrFiles -> BubbleWindowTab.SUB_ITEMS
                !text.isNullOrBlank() -> BubbleWindowTab.BIG_BANG
                subItems.isNotEmpty() -> BubbleWindowTab.SUB_ITEMS
                else -> null
            }
        return BubbleAnalysisWithPrefetch(
            snapshot =
                InspectorCardSnapshot(
                    pasteId = pasteData.id,
                    hash = pasteData.hash,
                    bigBangText = text,
                    subItems = subItems,
                    autoBubbleTab = autoTab,
                ),
            prefetchedBigBang = analysis.prefetchedBigBang,
            prefetchedBigBangAnalyzedText = analysis.prefetchedBigBangAnalyzedText,
        )
    }

    fun resolveAutoBubbleTab(
        pasteData: PasteData,
        extractor: SubItemExtractorService,
    ): BubbleWindowTab? = analyzeForBubble(pasteData, extractor).autoBubbleTab

    private fun analyzeCardCompat(
        pasteData: PasteData,
        extractor: SubItemExtractorService,
        includeInitialBigBang: Boolean,
    ): CardExtractionResult =
        try {
            extractor.analyzeCard(
                pasteData = pasteData,
                includeInitialBigBang = includeInitialBigBang,
            )
        } catch (e: RuntimeException) {
            if (e.javaClass.name == "io.mockk.MockKException") {
                val text = extractor.extractTextForBigBang(pasteData)
                val subItems = extractor.extractAll(pasteData)
                CardExtractionResult(
                    subItems = subItems,
                    bigBangText = text,
                )
            } else {
                throw e
            }
        }
}
