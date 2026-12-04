package com.destroyedteam.nemessixpaste.paste.composite

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.ProjectCompositeRequest
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import javax.imageio.ImageIO

class CompositeClipboardService(
    private val userDataPathProvider: UserDataPathProvider,
    private val subItemExtractorService: SubItemExtractorService,
) {

    companion object {
        const val COMPOSITE_DOCUMENT_V1 = "compositeDocumentV1"
        private const val MAX_INLINE_IMAGE_BYTES = 16 * 1024 * 1024
        private const val LONG_IMAGE_WIDTH = 960
        private const val LONG_IMAGE_PADDING = 36
        private const val LONG_IMAGE_BLOCK_GAP = 18

        private val compositeJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }

    private sealed interface RenderedBlock {
        val height: Int

        data class TextBlock(
            val lines: List<String>,
            override val height: Int,
        ) : RenderedBlock

        data class ImageBlock(
            val image: BufferedImage,
            val drawWidth: Int,
            val drawHeight: Int,
            override val height: Int,
        ) : RenderedBlock

        data class PillBlock(
            val badge: String,
            val label: String,
            val accent: Color,
            override val height: Int,
        ) : RenderedBlock
    }

    private val logger = KotlinLogging.logger {}
    private val codecsUtils = getCodecsUtils()
    private val htmlUtils = getHtmlUtils()

    fun extractCompositeDocument(pasteData: PasteData): CompositeDocument? {
        // 1. Check explicit canonical CompositeDocument stored in extraInfo
        val stored =
            pasteData
                .getPasteAppearItems()
                .firstNotNullOfOrNull { item ->
                    item.extraInfo
                        ?.get(COMPOSITE_DOCUMENT_V1)
                        ?.jsonPrimitive
                        ?.contentOrNull
                }
        if (stored != null) {
            runCatching { compositeJson.decodeFromString<CompositeDocument>(stored) }
                .getOrNull()
                ?.takeIf { it.blocks.isNotEmpty() }
                ?.let { return it }
        }

        // 2. Otherwise synthesize a CompositeDocument from mixed clips (RTFD / RTF+pict / HTML+img / Files+Text)
        val subs = subItemExtractorService.extractAll(pasteData)
        val hasTextOrLink = subs.any { it.kind == SubItemKind.TEXT || it.kind == SubItemKind.LINK }
        val hasMediaOrFile =
            subs.any {
                it.kind == SubItemKind.IMAGE || it.kind == SubItemKind.FILE || it.kind == SubItemKind.DIRECTORY
            }
        if (!hasTextOrLink || !hasMediaOrFile) return null

        val blocks =
            subs.mapNotNull { sub ->
                when (val payload = sub.payload) {
                    is SubItemPayload.TextContent ->
                        payload.text.takeIf { it.isNotBlank() }?.let { CompositeBlock.Text(it) }
                    is SubItemPayload.RemoteUrl ->
                        CompositeBlock.Link(url = payload.url, title = payload.label)
                    is SubItemPayload.LocalPath ->
                        if (sub.kind == SubItemKind.IMAGE) {
                            CompositeBlock.Image(
                                assetId = sub.id,
                                fileName = sub.displayName,
                                mimeType = guessMimeFromExt(sub.extension),
                            )
                        } else {
                            CompositeBlock.File(
                                assetId = sub.id,
                                fileName = sub.displayName,
                                mimeType = guessMimeFromExt(sub.extension),
                                sizeBytes = sub.sizeBytes ?: 0L,
                            )
                        }
                    is SubItemPayload.InMemoryBytes ->
                        if (sub.kind == SubItemKind.IMAGE) {
                            CompositeBlock.Image(
                                assetId = sub.id,
                                fileName = sub.displayName,
                                mimeType = payload.mimeType ?: guessMimeFromExt(sub.extension),
                            )
                        } else {
                            CompositeBlock.File(
                                assetId = sub.id,
                                fileName = sub.displayName,
                                mimeType = payload.mimeType ?: "application/octet-stream",
                                sizeBytes = payload.bytes.size.toLong(),
                            )
                        }
                }
            }
        return if (blocks.isNotEmpty()) CompositeDocument(blocks = blocks) else null
    }

    fun hasCompositeStructure(pasteData: PasteData): Boolean = extractCompositeDocument(pasteData) != null

    /**
     * Merges 2+ clipboard history items (in exact selection / collector order) into a single
     * cross-OS composite [PasteData] carrying:
     * - `HtmlPasteItem` (primary appear item with inline `data:image` HTML + `COMPOSITE_DOCUMENT_V1` metadata),
     * - `RtfPasteItem` (`flat-rtfd` on macOS or cross-OS `RTF \pict`),
     * - `TextPasteItem` (clean plain-text fallback), and
     * - `FilesPasteItem` / `ImagesPasteItem` (all durable local assets for lossless LAN file sync!).
     */
    fun mergeIntoComposite(
        items: List<PasteData>,
        appInstanceId: String,
    ): Result<PasteData> =
        runCatching {
            require(items.isNotEmpty()) { "At least one clipboard item is required to merge" }

            val blocks = mutableListOf<CompositeBlock>()
            val assetBytesB64 = LinkedHashMap<String, String>()
            val assetLocalFiles = LinkedHashMap<String, File>()
            var assetSeq = 0

            fun nextAssetId(): String = "asset-${++assetSeq}"

            for (entry in items) {
                val existingDoc =
                    entry
                        .getPasteAppearItems()
                        .firstNotNullOfOrNull { item ->
                            item.extraInfo
                                ?.get(COMPOSITE_DOCUMENT_V1)
                                ?.jsonPrimitive
                                ?.contentOrNull
                        }?.let { runCatching { compositeJson.decodeFromString<CompositeDocument>(it) }.getOrNull() }

                if (existingDoc != null) {
                    // Unpack nested composite blocks & resolve their assets cleanly
                    val subMap = subItemExtractorService.extractAll(entry).associateBy { it.displayName }
                    for (block in existingDoc.blocks) {
                        when (block) {
                            is CompositeBlock.Text, is CompositeBlock.Link -> blocks.add(block)
                            is CompositeBlock.Image -> {
                                val newId = nextAssetId()
                                val sub = subMap[block.fileName]
                                registerSubItemAsset(
                                    newId,
                                    sub?.payload,
                                    block.fileName,
                                    assetBytesB64,
                                    assetLocalFiles,
                                )
                                blocks.add(block.copy(assetId = newId))
                            }
                            is CompositeBlock.File -> {
                                val newId = nextAssetId()
                                val sub = subMap[block.fileName]
                                registerSubItemAsset(
                                    newId,
                                    sub?.payload,
                                    block.fileName,
                                    assetBytesB64,
                                    assetLocalFiles,
                                )
                                blocks.add(block.copy(assetId = newId))
                            }
                        }
                    }
                    continue
                }

                when (entry.getType()) {
                    PasteType.TEXT_TYPE -> {
                        val txt = entry.getPasteItem(PasteText::class)?.text
                        if (!txt.isNullOrBlank()) {
                            blocks.add(CompositeBlock.Text(text = txt))
                        }
                    }
                    PasteType.URL_TYPE -> {
                        val url = entry.getPasteItem(PasteUrl::class)?.url
                        if (!url.isNullOrBlank()) {
                            blocks.add(CompositeBlock.Link(url = url))
                        }
                    }
                    PasteType.IMAGE_TYPE -> {
                        val imgs = entry.getPasteItem(PasteImages::class)
                        imgs?.getFilePaths(userDataPathProvider)?.forEach { path ->
                            val file = path.toFile()
                            if (file.isFile) {
                                val id = nextAssetId()
                                registerFileAsset(id, file, assetBytesB64, assetLocalFiles)
                                val dims = readImageDimensions(file)
                                blocks.add(
                                    CompositeBlock.Image(
                                        assetId = id,
                                        fileName = file.name,
                                        mimeType = guessMimeFromExt(file.extension),
                                        width = dims?.first,
                                        height = dims?.second,
                                    ),
                                )
                            }
                        }
                    }
                    PasteType.FILE_TYPE -> {
                        val files = entry.getPasteItem(PasteFiles::class)
                        files?.getFilePaths(userDataPathProvider)?.forEach { path ->
                            val file = path.toFile()
                            if (file.exists()) {
                                val id = nextAssetId()
                                registerFileAsset(id, file, assetBytesB64, assetLocalFiles)
                                val ext = file.extension.lowercase()
                                if (file.isFile && ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")) {
                                    val dims = readImageDimensions(file)
                                    blocks.add(
                                        CompositeBlock.Image(
                                            assetId = id,
                                            fileName = file.name,
                                            mimeType = guessMimeFromExt(ext),
                                            width = dims?.first,
                                            height = dims?.second,
                                        ),
                                    )
                                } else {
                                    blocks.add(
                                        CompositeBlock.File(
                                            assetId = id,
                                            fileName = file.name,
                                            mimeType = guessMimeFromExt(ext),
                                            sizeBytes = if (file.isFile) file.length() else 0L,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                    PasteType.HTML_TYPE, PasteType.RTF_TYPE -> {
                        val subs = subItemExtractorService.extractAll(entry)
                        for (sub in subs) {
                            when (val p = sub.payload) {
                                is SubItemPayload.TextContent ->
                                    if (p.text.isNotBlank()) blocks.add(CompositeBlock.Text(p.text))
                                is SubItemPayload.RemoteUrl ->
                                    blocks.add(CompositeBlock.Link(url = p.url, title = p.label))
                                is SubItemPayload.LocalPath, is SubItemPayload.InMemoryBytes -> {
                                    val id = nextAssetId()
                                    registerSubItemAsset(id, p, sub.displayName, assetBytesB64, assetLocalFiles)
                                    if (sub.kind == SubItemKind.IMAGE) {
                                        blocks.add(
                                            CompositeBlock.Image(
                                                assetId = id,
                                                fileName = sub.displayName,
                                                mimeType = guessMimeFromExt(sub.extension),
                                            ),
                                        )
                                    } else {
                                        blocks.add(
                                            CompositeBlock.File(
                                                assetId = id,
                                                fileName = sub.displayName,
                                                mimeType = guessMimeFromExt(sub.extension),
                                                sizeBytes = sub.sizeBytes ?: 0L,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val text = subItemExtractorService.extractTextForBigBang(entry)
                        if (!text.isNullOrBlank()) {
                            blocks.add(CompositeBlock.Text(text))
                        }
                    }
                }
            }

            require(blocks.isNotEmpty()) { "Selected clips produced no mergeable blocks" }
            val document = CompositeDocument(blocks = blocks)
            val docJsonString = compositeJson.encodeToString(document)

            val isMac = runCatching { getPlatformUtils().platform.isMacos() }.getOrDefault(false)
            val projected =
                if (NemessixCoreBridge.isAvailable) {
                    NemessixCoreBridge
                        .projectComposite(
                            ProjectCompositeRequest(
                                document = document,
                                assetBytesBase64 = assetBytesB64,
                                includeHtmlInline = true,
                                includeRtfPict = true,
                                includeFlatRtfd = isMac,
                                includeMarkdown = true,
                            ),
                        ).getOrNull()
                } else {
                    null
                }

            val htmlContent = projected?.htmlInline ?: fallbackHtmlFromBlocks(blocks)
            val plainText = projected?.plainText ?: fallbackPlainFromBlocks(blocks)

            val htmlItem =
                createHtmlPasteItem(
                    html = htmlContent,
                    extraInfo =
                        buildJsonObject {
                            put(COMPOSITE_DOCUMENT_V1, docJsonString)
                        },
                )

            val collectionItems = mutableListOf<PasteItem>()
            if (plainText.isNotBlank()) {
                collectionItems.add(createTextPasteItem(text = plainText))
            }

            // Include cross-OS RTF (\pict) or macOS flat-RTFD
            val rtfdB64 = projected?.flatRtfdBase64
            val rtfPict = projected?.rtfPict
            if (isMac && !rtfdB64.isNullOrEmpty()) {
                val rtfdBytes = Base64.getDecoder().decode(rtfdB64)
                val previewRtf = rtfPict ?: "{\\rtf1\\ansi ${plainText.take(200)}}"
                collectionItems.add(
                    createRtfPasteItem(
                        rtf = previewRtf,
                        rawBytes = rtfdBytes,
                        extraInfo =
                            buildJsonObject {
                                put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, rtfdB64)
                                put(
                                    DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1,
                                    codecsUtils.hash(previewRtf.encodeToByteArray()),
                                )
                            },
                    ),
                )
            } else if (!rtfPict.isNullOrEmpty()) {
                collectionItems.add(createRtfPasteItem(rtf = rtfPict))
            }

            // Stage referenced local files into a clean composite asset folder so PasteFiles syncs them across LAN
            if (assetLocalFiles.isNotEmpty()) {
                val staged = buildStagedFilesItem(assetLocalFiles.values.toList())
                if (staged != null) {
                    collectionItems.add(staged)
                }
            }

            val totalSize = htmlItem.size + collectionItems.sumOf { it.size }
            val compositeHash = codecsUtils.hash(docJsonString.encodeToByteArray())
            PasteData(
                id = -1L,
                appInstanceId = appInstanceId,
                pasteAppearItem = htmlItem,
                pasteCollection = PasteCollection(collectionItems),
                pasteType = PasteType.HTML_TYPE.type,
                source = "Composite",
                size = totalSize,
                hash = compositeHash,
                pasteState = PasteState.LOADED,
            )
        }

    /**
     * Decomposes a composite or mixed clip into ordered atomic paste steps (`P6_SEQUENTIAL_MULTI_STEP`),
     * e.g., `[TextPasteItem, ImagesPasteItem, TextPasteItem, FilesPasteItem]`, so target apps that
     * reject mixed payloads receive every piece cleanly in exact visual order without pressing Enter.
     */
    fun buildSequentialSteps(pasteData: PasteData): List<PasteItem> {
        val doc = extractCompositeDocument(pasteData) ?: return emptyList()
        val subs = subItemExtractorService.extractAll(pasteData)
        val subsByName = subs.associateBy { it.displayName }
        val steps = mutableListOf<PasteItem>()
        val pendingText = StringBuilder()

        fun flushText() {
            val txt = pendingText.toString().trim()
            if (txt.isNotEmpty()) {
                steps.add(createTextPasteItem(text = txt))
            }
            pendingText.clear()
        }

        for (block in doc.blocks) {
            when (block) {
                is CompositeBlock.Text -> {
                    if (pendingText.isNotEmpty()) pendingText.append('\n')
                    pendingText.append(block.text)
                }
                is CompositeBlock.Link -> {
                    if (pendingText.isNotEmpty()) pendingText.append('\n')
                    pendingText.append(block.url)
                }
                is CompositeBlock.Image -> {
                    flushText()
                    val sub = subsByName[block.fileName]
                    if (sub != null) {
                        subItemExtractorService.buildPasteItemForSubItems(listOf(sub))?.let(steps::add)
                    }
                }
                is CompositeBlock.File -> {
                    flushText()
                    val sub = subsByName[block.fileName]
                    if (sub != null) {
                        subItemExtractorService.buildPasteItemForSubItems(listOf(sub))?.let(steps::add)
                    }
                }
            }
        }
        flushText()
        return steps
    }

    /**
     * Renders any composite or rich clip into a clean, high-resolution long PNG card
     * (optional fallback when a target app only accepts a single image, such as X/Twitter/WeChat Web).
     */
    fun renderCompositeAsLongImage(pasteData: PasteData): Result<File> =
        runCatching {
            val doc =
                extractCompositeDocument(pasteData)
                    ?: CompositeDocument(
                        blocks =
                            listOfNotNull(
                                subItemExtractorService
                                    .extractTextForBigBang(pasteData)
                                    ?.takeIf(String::isNotBlank)
                                    ?.let { CompositeBlock.Text(it) },
                            ),
                    )
            require(doc.blocks.isNotEmpty()) { "Nothing to render into long image" }

            val subsByName = subItemExtractorService.extractAll(pasteData).associateBy { it.displayName }
            val contentWidth = LONG_IMAGE_WIDTH - LONG_IMAGE_PADDING * 2
            val textFont = selectCjkCapableFont(Font.PLAIN, 22)
            val metaFont = selectCjkCapableFont(Font.BOLD, 17)

            // Measure layout on a 1x1 scratch graphics context
            val probe = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
            val probeG = probe.createGraphics()
            val textFm = probeG.getFontMetrics(textFont)
            val metaFm = probeG.getFontMetrics(metaFont)

            val measured = mutableListOf<RenderedBlock>()
            for (block in doc.blocks) {
                when (block) {
                    is CompositeBlock.Text -> {
                        val lines = wrapText(block.text, textFm, contentWidth)
                        val h = (lines.size * (textFm.height + 6)).coerceAtLeast(textFm.height)
                        measured.add(RenderedBlock.TextBlock(lines, h))
                    }
                    is CompositeBlock.Link -> {
                        val label = block.title?.takeIf { it.isNotBlank() }?.let { "$it — ${block.url}" } ?: block.url
                        measured.add(RenderedBlock.PillBlock("LINK", label, Color(0x2563EB), metaFm.height + 24))
                    }
                    is CompositeBlock.File -> {
                        measured.add(
                            RenderedBlock.PillBlock("FILE", block.fileName, Color(0x7C3AED), metaFm.height + 24),
                        )
                    }
                    is CompositeBlock.Image -> {
                        val sub = subsByName[block.fileName]
                        val img = decodeSubItemImage(sub?.payload)
                        if (img != null) {
                            val scale =
                                if (img.width > contentWidth) {
                                    contentWidth.toDouble() / img.width.toDouble()
                                } else {
                                    1.0
                                }
                            val dw = (img.width * scale).toInt().coerceAtLeast(1)
                            val dh = (img.height * scale).toInt().coerceAtLeast(1)
                            measured.add(RenderedBlock.ImageBlock(img, dw, dh, dh + 8))
                        } else {
                            measured.add(
                                RenderedBlock.PillBlock(
                                    "IMG",
                                    block.fileName,
                                    Color(0x059669),
                                    metaFm.height + 24,
                                ),
                            )
                        }
                    }
                }
            }
            probeG.dispose()

            val totalHeight =
                (
                    LONG_IMAGE_PADDING * 2 +
                        measured.sumOf { it.height } +
                        (measured.size - 1).coerceAtLeast(0) * LONG_IMAGE_BLOCK_GAP
                ).coerceIn(120, 12_000)

            val canvas = BufferedImage(LONG_IMAGE_WIDTH, totalHeight, BufferedImage.TYPE_INT_RGB)
            val g = canvas.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)

                // Crisp light paper card background
                g.color = Color(0xF8FAFC)
                g.fillRect(0, 0, LONG_IMAGE_WIDTH, totalHeight)

                g.color = Color.WHITE
                val card =
                    RoundRectangle2D.Float(
                        12f,
                        12f,
                        (LONG_IMAGE_WIDTH - 24).toFloat(),
                        (totalHeight - 24).toFloat(),
                        20f,
                        20f,
                    )
                g.fill(card)
                g.color = Color(0xE2E8F0)
                g.stroke = BasicStroke(1.5f)
                g.draw(card)

                var y = LONG_IMAGE_PADDING
                for (block in measured) {
                    when (block) {
                        is RenderedBlock.TextBlock -> {
                            g.font = textFont
                            g.color = Color(0x0F172A)
                            var lineY = y + textFm.ascent
                            for (line in block.lines) {
                                g.drawString(line, LONG_IMAGE_PADDING, lineY)
                                lineY += textFm.height + 6
                            }
                        }
                        is RenderedBlock.ImageBlock -> {
                            val x = LONG_IMAGE_PADDING + (contentWidth - block.drawWidth) / 2
                            val clipRect =
                                RoundRectangle2D.Float(
                                    x.toFloat(),
                                    y.toFloat(),
                                    block.drawWidth.toFloat(),
                                    block.drawHeight.toFloat(),
                                    12f,
                                    12f,
                                )
                            val prevClip = g.clip
                            g.clip(clipRect)
                            g.drawImage(block.image, x, y, block.drawWidth, block.drawHeight, null)
                            g.clip = prevClip
                            g.color = Color(0xCBD5E1)
                            g.stroke = BasicStroke(1f)
                            g.draw(clipRect)
                        }
                        is RenderedBlock.PillBlock -> {
                            val pill =
                                RoundRectangle2D.Float(
                                    LONG_IMAGE_PADDING.toFloat(),
                                    y.toFloat(),
                                    contentWidth.toFloat(),
                                    block.height.toFloat(),
                                    10f,
                                    10f,
                                )
                            g.color = Color(block.accent.red, block.accent.green, block.accent.blue, 24)
                            g.fill(pill)
                            g.color = Color(block.accent.red, block.accent.green, block.accent.blue, 120)
                            g.stroke = BasicStroke(1f)
                            g.draw(pill)

                            val badgeFont = selectCjkCapableFont(Font.BOLD, 12)
                            val badgeFm = g.getFontMetrics(badgeFont)
                            val badgeWidth = badgeFm.stringWidth(block.badge) + 14
                            val badgeHeight = badgeFm.height + 6
                            val badgeX = LONG_IMAGE_PADDING + 12
                            val badgeY = y + (block.height - badgeHeight) / 2
                            val badgeRect =
                                RoundRectangle2D.Float(
                                    badgeX.toFloat(),
                                    badgeY.toFloat(),
                                    badgeWidth.toFloat(),
                                    badgeHeight.toFloat(),
                                    6f,
                                    6f,
                                )
                            g.color = block.accent
                            g.fill(badgeRect)
                            g.font = badgeFont
                            g.color = Color.WHITE
                            g.drawString(block.badge, badgeX + 7, badgeY + 3 + badgeFm.ascent)

                            val textStartX = badgeX + badgeWidth + 10
                            val maxLabelWidth = (LONG_IMAGE_PADDING + contentWidth - 14 - textStartX).coerceAtLeast(80)
                            g.font = metaFont
                            g.color = block.accent
                            val trimmed = truncateToWidth(block.label, metaFm, maxLabelWidth)
                            g.drawString(trimmed, textStartX, y + 12 + metaFm.ascent)
                        }
                    }
                    y += block.height + LONG_IMAGE_BLOCK_GAP
                }
            } finally {
                g.dispose()
            }

            val outDir = userDataPathProvider.resolve("composite-long-images", AppFileType.TEMP).toFile()
            outDir.mkdirs()
            val outFile = File(outDir, "composite_${System.currentTimeMillis()}.png")
            val tmpFile = File(outDir, ".${outFile.name}.tmp")
            ImageIO.write(canvas, "png", tmpFile)
            Files.move(tmpFile.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            outFile
        }.onFailure { e ->
            logger.warn(e) { "Failed to render composite clip as long image" }
        }

    fun buildLongImagePasteItem(pasteData: PasteData): Result<ImagesPasteItem> =
        renderCompositeAsLongImage(pasteData).map { file ->
            val bytes = file.readBytes()
            val tree = SingleFileInfoTree(size = bytes.size.toLong(), hash = codecsUtils.hash(bytes))
            createImagesPasteItem(
                basePath = file.parentFile.absolutePath,
                relativePathList = listOf(file.name),
                fileInfoTreeMap = mapOf(file.name to tree),
            )
        }

    private fun registerFileAsset(
        assetId: String,
        file: File,
        assetBytesB64: MutableMap<String, String>,
        assetLocalFiles: MutableMap<String, File>,
    ) {
        assetLocalFiles[assetId] = file
        if (file.isFile && file.length() in 1..MAX_INLINE_IMAGE_BYTES) {
            runCatching {
                assetBytesB64[assetId] = Base64.getEncoder().encodeToString(file.readBytes())
            }
        }
    }

    private fun registerSubItemAsset(
        assetId: String,
        payload: SubItemPayload?,
        fileName: String,
        assetBytesB64: MutableMap<String, String>,
        assetLocalFiles: MutableMap<String, File>,
    ) {
        when (payload) {
            is SubItemPayload.LocalPath ->
                registerFileAsset(
                    assetId,
                    payload.path.toFile(),
                    assetBytesB64,
                    assetLocalFiles,
                )
            is SubItemPayload.InMemoryBytes -> {
                if (payload.bytes.size <= MAX_INLINE_IMAGE_BYTES) {
                    assetBytesB64[assetId] = Base64.getEncoder().encodeToString(payload.bytes)
                }
                val dir = userDataPathProvider.resolve("composite-assets", AppFileType.TEMP).toFile()
                dir.mkdirs()
                val staged = SubItemExtractorService.uniqueFileInDirectory(dir, fileName)
                staged.writeBytes(payload.bytes)
                assetLocalFiles[assetId] = staged
            }
            else -> Unit
        }
    }

    private fun buildStagedFilesItem(files: List<File>): PasteItem? {
        val existing = files.filter { it.exists() }
        if (existing.isEmpty()) return null
        val batchDir =
            Files
                .createTempDirectory(
                    userDataPathProvider
                        .resolve("composite-batches", AppFileType.TEMP)
                        .toFile()
                        .apply { mkdirs() }
                        .toPath(),
                    "batch-",
                ).toFile()
        val relPaths = mutableListOf<String>()
        val treeMap = LinkedHashMap<String, FileInfoTree>()
        for (src in existing) {
            val dst = SubItemExtractorService.uniqueFileInDirectory(batchDir, src.name)
            if (src.isDirectory) {
                src.copyRecursively(dst, overwrite = true)
                treeMap[dst.name] = buildDirTree(dst)
            } else {
                Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                val rustHash =
                    if (NemessixCoreBridge.isAvailable) {
                        NemessixCoreBridge.hashFile(dst.absolutePath, emptyReturnsEmpty = true).getOrNull()
                    } else {
                        null
                    }
                treeMap[dst.name] =
                    if (rustHash != null) {
                        SingleFileInfoTree(size = rustHash.sizeBytes, hash = rustHash.hash)
                    } else {
                        val bytes = dst.readBytes()
                        SingleFileInfoTree(size = bytes.size.toLong(), hash = codecsUtils.hash(bytes))
                    }
            }
            relPaths.add(dst.name)
        }
        return createFilesPasteItem(
            basePath = batchDir.absolutePath,
            relativePathList = relPaths,
            fileInfoTreeMap = treeMap,
        )
    }

    private fun buildDirTree(dir: File): FileInfoTree {
        if (NemessixCoreBridge.isAvailable) {
            NemessixCoreBridge
                .buildFileInfoTree(
                    path = dir.absolutePath,
                    emptyDirHashName = false,
                    emptyFileEmptyHash = true,
                    followSymlinks = false,
                ).getOrNull()
                ?.let { return it }
        }
        val map = LinkedHashMap<String, FileInfoTree>()
        dir.listFiles().orEmpty().sortedBy { it.name }.forEach { child ->
            map[child.name] =
                if (child.isDirectory) {
                    buildDirTree(child)
                } else {
                    val bytes = child.readBytes()
                    SingleFileInfoTree(size = bytes.size.toLong(), hash = codecsUtils.hash(bytes))
                }
        }
        val size = map.values.sumOf { it.size }
        val hash = codecsUtils.hashByArray(map.values.map { it.hash }.toTypedArray())
        return DirFileInfoTree(tree = map, size = size, hash = hash)
    }

    private fun decodeSubItemImage(payload: SubItemPayload?): BufferedImage? =
        runCatching {
            when (payload) {
                is SubItemPayload.LocalPath -> ImageIO.read(payload.path.toFile())
                is SubItemPayload.InMemoryBytes -> ImageIO.read(ByteArrayInputStream(payload.bytes))
                else -> null
            }
        }.getOrNull()

    private fun readImageDimensions(file: File): Pair<Int, Int>? {
        if (NemessixCoreBridge.isAvailable) {
            NemessixCoreBridge.probeImageFile(file.absolutePath).getOrNull()?.let { probed ->
                if (probed.width > 0 && probed.height > 0) {
                    return probed.width to probed.height
                }
            }
        }
        return runCatching {
            ImageIO.read(file)?.let { it.width to it.height }
        }.getOrNull()
    }

    private fun guessMimeFromExt(ext: String?): String =
        when (ext?.lowercase()?.trimStart('.')) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }

    private fun fallbackPlainFromBlocks(blocks: List<CompositeBlock>): String =
        blocks.joinToString("\n") { b ->
            when (b) {
                is CompositeBlock.Text -> b.text
                is CompositeBlock.Link -> b.url
                is CompositeBlock.Image -> "[Image: ${b.fileName}]"
                is CompositeBlock.File -> "[File: ${b.fileName}]"
            }
        }

    private fun fallbackHtmlFromBlocks(blocks: List<CompositeBlock>): String =
        blocks.joinToString("") { b ->
            when (b) {
                is CompositeBlock.Text -> "<p>${b.text}</p>"
                is CompositeBlock.Link -> "<p><a href=\"${b.url}\">${b.title ?: b.url}</a></p>"
                is CompositeBlock.Image -> "<p>[Image: ${b.fileName}]</p>"
                is CompositeBlock.File -> "<p>[File: ${b.fileName}]</p>"
            }
        }

    private fun selectCjkCapableFont(
        style: Int,
        size: Int,
    ): Font {
        // Query actually installed font families first: Java2D `Font(missingName, ...)` silently
        // falls back to logical Dialog (SimSun serif on Windows), whose `canDisplay('中')` is true!
        val installed =
            runCatching {
                java.awt.GraphicsEnvironment
                    .getLocalGraphicsEnvironment()
                    .availableFontFamilyNames
                    .associateBy { it.lowercase() }
            }.getOrDefault(emptyMap())
        val candidates =
            listOf(
                "PingFang SC",
                "Microsoft YaHei UI",
                "Microsoft YaHei",
                "Noto Sans CJK SC",
                "Source Han Sans SC",
                "WenQuanYi Micro Hei",
            )
        for (name in candidates) {
            val resolved = installed[name.lowercase()] ?: continue
            val font = Font(resolved, style, size)
            if (font.canDisplay('中')) return font
        }
        return Font(Font.SANS_SERIF, style, size)
    }

    private fun wrapText(
        text: String,
        fm: FontMetrics,
        maxWidth: Int,
    ): List<String> {
        val out = mutableListOf<String>()
        for (paragraph in text.split('\n')) {
            if (paragraph.isEmpty()) {
                out.add("")
                continue
            }
            val current = StringBuilder()
            for (ch in paragraph) {
                val next = current.toString() + ch
                if (current.isNotEmpty() && fm.stringWidth(next) > maxWidth) {
                    out.add(current.toString())
                    current.clear()
                }
                current.append(ch)
            }
            if (current.isNotEmpty()) out.add(current.toString())
        }
        return out
    }

    private fun truncateToWidth(
        text: String,
        fm: FontMetrics,
        maxWidth: Int,
    ): String {
        if (fm.stringWidth(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && fm.stringWidth(text.substring(0, end) + "…") > maxWidth) {
            end -= 1
        }
        return text.substring(0, end) + "…"
    }
}
