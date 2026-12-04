package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeContentSummary
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.PastePlanRequest
import com.destroyedteam.nemessixpaste.core.nativecore.PasteProfile
import com.destroyedteam.nemessixpaste.core.nativecore.ProjectCompositeRequest
import com.destroyedteam.nemessixpaste.core.nativecore.TargetOs
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import com.destroyedteam.nemessixpaste.platform.windows.html.HTMLCodec
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import java.awt.datatransfer.DataFlavor

class DesktopTransferableProducer(
    pasteTypePlugins: List<PasteTypePlugin>,
) : TransferableProducer {

    private val pasteTypePluginMap: Map<PasteType, PasteTypePlugin> =
        pasteTypePlugins.associateBy { it.getPasteType() }

    private fun currentTargetOs(): TargetOs {
        val platform = getPlatformUtils().platform
        return when {
            platform.isMacos() -> TargetOs.MACOS
            platform.isWindows() -> TargetOs.WINDOWS
            else -> TargetOs.LINUX
        }
    }

    override suspend fun produce(
        pasteItem: PasteItem,
        localOnly: Boolean,
    ): DesktopWriteTransferable? {
        val builder = DesktopWriteTransferableBuilder()

        pasteTypePluginMap[pasteItem.getPasteType()]?.let {
            builder.add(it, pasteItem, mixedCategory = false)
        }

        return if (builder.isEmpty()) {
            null
        } else {
            if (localOnly) {
                builder.add(LocalOnlyFlavor.toPasteDataFlavor(), true)
            }
            builder.build()
        }
    }

    override suspend fun produce(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
    ): DesktopWriteTransferable? =
        produceForTarget(
            pasteData = pasteData,
            localOnly = localOnly,
            primary = primary,
            targetAppName = null,
            windowTitle = null,
        )

    override suspend fun produceForTarget(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
        targetAppName: String?,
        windowTitle: String?,
    ): DesktopWriteTransferable? {
        val builder = DesktopWriteTransferableBuilder()

        val pasteAppearItems = pasteData.getPasteAppearItems()

        val pasteAppearItem = pasteAppearItems.firstOrNull() ?: return null

        val isFileCategory = pasteAppearItem is PasteFiles

        // Reverse so the primary item (first in pasteAppearItems) is added last to the
        // LinkedHashMap-backed builder, giving its DataFlavors the highest priority for
        // clipboard consumers that pick the last supported flavor.
        val itemsToProcess =
            if (primary) {
                pasteAppearItems.reversed().filter { (it is PasteFiles) == isFileCategory }
            } else {
                pasteAppearItems.reversed()
            }

        val mixedCategory = !primary

        for (item in itemsToProcess) {
            pasteTypePluginMap[item.getPasteType()]?.let {
                builder.add(it, item, mixedCategory = mixedCategory)
            }
        }

        if (targetAppName != null && NemessixCoreBridge.isAvailable) {
            applyTargetPasteProfile(
                pasteData = pasteData,
                pasteAppearItems = pasteAppearItems,
                targetAppName = targetAppName,
                windowTitle = windowTitle,
                builder = builder,
            )
        } else if (localOnly && pasteData.getType().isImage() && pasteAppearItems.size == 1) {
            val imageCount = (pasteAppearItem as? PasteImages)?.relativePathList?.size ?: 1
            val hasBitmap =
                builder.containsFlavor(MacosNativeTransferable.PNG_FLAVOR.toPasteDataFlavor()) ||
                    builder.containsFlavor(DataFlavor.imageFlavor.toPasteDataFlavor())
            if (imageCount == 1 && hasBitmap) {
                // Background synced screenshots must never publish internal file:/... URL or
                // random UUID filename text flavors onto the live OS clipboard (which causes
                // browsers/editors/bridges to paste or echo a broken path instead of the image).
                builder.remove(PasteDataFlavors.URL_FLAVOR.toPasteDataFlavor())
                builder.remove(DataFlavor.stringFlavor.toPasteDataFlavor())
            }
        }

        return if (builder.isEmpty()) {
            null
        } else {
            if (localOnly) {
                builder.add(LocalOnlyFlavor.toPasteDataFlavor(), true)
            }
            builder.build()
        }
    }

    private fun applyTargetPasteProfile(
        pasteData: PasteData,
        pasteAppearItems: List<PasteItem>,
        targetAppName: String,
        windowTitle: String?,
        builder: DesktopWriteTransferableBuilder,
    ) {
        val primaryType = pasteData.getType()
        val imageCount =
            if (primaryType.isImage()) {
                (pasteData.pasteAppearItem as? PasteImages)?.relativePathList?.size ?: 1
            } else {
                0
            }
        val fileCount =
            if (primaryType.isFile()) {
                (pasteData.pasteAppearItem as? PasteFiles)?.relativePathList?.size ?: 1
            } else {
                0
            }
        val hasText =
            primaryType.isText() ||
                primaryType.isUrl() ||
                primaryType.isHtml() ||
                primaryType.isRtf() ||
                primaryType.isColor()

        val summary =
            CompositeContentSummary(
                hasText = hasText,
                imageCount = imageCount,
                fileCount = fileCount,
                linkCount = if (primaryType.isUrl()) 1 else 0,
                totalBlocks = maxOf(1, imageCount + fileCount + if (hasText) 1 else 0),
            )
        val os = currentTargetOs()
        val plan =
            NemessixCoreBridge
                .planPaste(
                    PastePlanRequest(
                        os = os,
                        appName = targetAppName,
                        windowTitle = windowTitle,
                        forcePlainText = false,
                        allowNativeImXml = os == TargetOs.WINDOWS,
                        content = summary,
                    ),
                ).getOrNull() ?: return

        when (plan.profile) {
            PasteProfile.P2_SINGLE_IMAGE_BITMAP -> {
                // Eliminate Discord / Slack / Chrome double-paste and WeChat/Telegram filename
                // leakage: publish lossless bitmap flavors ONLY when a single image targets a
                // non-file-manager application.
                val hasBitmap =
                    builder.containsFlavor(MacosNativeTransferable.PNG_FLAVOR.toPasteDataFlavor()) ||
                        builder.containsFlavor(DataFlavor.imageFlavor.toPasteDataFlavor())
                if (hasBitmap) {
                    builder.remove(DataFlavor.javaFileListFlavor.toPasteDataFlavor())
                    builder.remove(PasteDataFlavors.URI_LIST_FLAVOR.toPasteDataFlavor())
                    builder.remove(PasteDataFlavors.URI_LIST_STRING_FLAVOR.toPasteDataFlavor())
                    builder.remove(PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR.toPasteDataFlavor())
                    builder.remove(PasteDataFlavors.URL_FLAVOR.toPasteDataFlavor())
                    builder.remove(DataFlavor.stringFlavor.toPasteDataFlavor())
                }
            }
            PasteProfile.P3_FILE_BATCH -> {
                if (builder.containsFlavor(DataFlavor.javaFileListFlavor.toPasteDataFlavor())) {
                    builder.remove(MacosNativeTransferable.PNG_FLAVOR.toPasteDataFlavor())
                    builder.remove(DataFlavor.imageFlavor.toPasteDataFlavor())
                    builder.remove(DataFlavor.selectionHtmlFlavor.toPasteDataFlavor())
                    builder.remove(DataFlavor.fragmentHtmlFlavor.toPasteDataFlavor())
                    builder.remove(DataFlavor.allHtmlFlavor.toPasteDataFlavor())
                }
            }
            PasteProfile.P5_NATIVE_DOC_RICH,
            PasteProfile.P4_WEB_RICH_INLINE,
            -> {
                // Cross-OS flat-RTFD projection: if the item carries macOS flat-RTFD but the
                // target cannot consume flat-RTFD (Windows/Linux or macOS WPS/Word/browsers),
                // dynamically project its text + embedded images to RTF \pict and HTML data:image!
                if (!plan.emitFlatRtfd) {
                    val rtfItem = pasteAppearItems.filterIsInstance<RtfPasteItem>().firstOrNull()
                    val rtfdBytes = rtfItem?.let { DesktopRtfTypePlugin.resolveRtfdBytes(it) }
                    if (rtfdBytes != null) {
                        projectFlatRtfdForCrossOs(rtfdBytes, os, plan.emitRtfPict, plan.emitHtmlDataUri, builder)
                    }
                }
            }
            else -> Unit
        }
    }

    private fun projectFlatRtfdForCrossOs(
        rtfdBytes: ByteArray,
        os: TargetOs,
        emitRtfPict: Boolean,
        emitHtmlDataUri: Boolean,
        builder: DesktopWriteTransferableBuilder,
    ) {
        val extracted = NemessixCoreBridge.extractFlatRtfd(rtfdBytes).getOrNull() ?: return
        if (extracted.attachments.isEmpty()) return

        val blocks = mutableListOf<CompositeBlock>()
        val assetBytesB64 = LinkedHashMap<String, String>()
        val plainText =
            extracted.rtfText
                ?.let { rtfText ->
                    com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
                        .getText(rtfText.toByteArray())
                }?.trim()
                .orEmpty()
        if (plainText.isNotEmpty()) {
            blocks.add(CompositeBlock.Text(text = plainText))
        }
        extracted.attachments.forEach { att ->
            assetBytesB64[att.id] = att.dataBase64
            blocks.add(
                CompositeBlock.Image(
                    assetId = att.id,
                    fileName = att.displayName,
                    mimeType = att.mimeType ?: "image/png",
                ),
            )
        }
        val projected =
            NemessixCoreBridge
                .projectComposite(
                    ProjectCompositeRequest(
                        document = CompositeDocument(blocks = blocks),
                        assetBytesBase64 = assetBytesB64,
                        includeRtfPict = emitRtfPict,
                        includeHtmlInline = emitHtmlDataUri,
                    ),
                ).getOrNull() ?: return

        builder.remove(MacosNativeTransferable.RTFD_FLAVOR.toPasteDataFlavor())
        if (emitRtfPict && !projected.rtfPict.isNullOrEmpty()) {
            val rtfBytes = projected.rtfPict.encodeToByteArray()
            builder.add(DesktopRtfTypePlugin.RTF_DATA_FLAVOR.toPasteDataFlavor(), rtfBytes.inputStream())
            if (DesktopRtfTypePlugin.isApplicationRtfRegistered()) {
                builder.add(
                    DesktopRtfTypePlugin.APPLICATION_RTF_DATA_FLAVOR.toPasteDataFlavor(),
                    rtfBytes.inputStream(),
                )
            }
        }
        if (emitHtmlDataUri && !projected.htmlInline.isNullOrEmpty()) {
            val htmlPayload =
                if (os == TargetOs.WINDOWS) {
                    String(HTMLCodec.convertToHTMLFormat(projected.htmlInline), Charsets.UTF_8)
                } else {
                    projected.htmlInline
                }
            if (os == TargetOs.MACOS) {
                builder.add(
                    MacosNativeTransferable.HTML_FLAVOR.toPasteDataFlavor(),
                    projected.htmlInline.encodeToByteArray().inputStream(),
                )
            }
            builder.add(DataFlavor.selectionHtmlFlavor.toPasteDataFlavor(), htmlPayload)
            builder.add(DataFlavor.fragmentHtmlFlavor.toPasteDataFlavor(), htmlPayload)
            builder.add(DataFlavor.allHtmlFlavor.toPasteDataFlavor(), htmlPayload)
        }
    }
}
