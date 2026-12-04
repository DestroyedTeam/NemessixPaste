package com.destroyedteam.nemessixpaste.paste.extract

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangResult
import com.destroyedteam.nemessixpaste.core.nativecore.HtmlAnalyzeOptions
import com.destroyedteam.nemessixpaste.core.nativecore.HtmlAssetSource
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.RtfAnalyzeOptions
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteColor
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangTokenCache
import com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

enum class SubItemKind {
    IMAGE,
    FILE,
    DIRECTORY,
    TEXT,
    HTML,
    RTF,
    LINK,
}

sealed interface SubItemPayload {
    data class LocalPath(
        val path: Path,
        val isDirectory: Boolean = false,
    ) : SubItemPayload

    data class InMemoryBytes(
        val bytes: ByteArray,
        val mimeType: String? = null,
    ) : SubItemPayload {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is InMemoryBytes) return false
            return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + (mimeType?.hashCode() ?: 0)
    }

    data class TextContent(
        val text: String,
        val mimeType: String = "text/plain",
    ) : SubItemPayload

    data class RemoteUrl(
        val url: String,
        val label: String? = null,
    ) : SubItemPayload
}

data class ExtractedSubItem(
    val id: String,
    val kind: SubItemKind,
    val displayName: String,
    val extension: String?,
    val sizeBytes: Long?,
    val sourceLabel: String,
    val payload: SubItemPayload,
    val sourceIndex: Int? = null,
)

data class CardExtractionResult(
    val subItems: List<ExtractedSubItem>,
    val bigBangText: String?,
    val prefetchedBigBang: BigBangResult? = null,
    val prefetchedBigBangAnalyzedText: String? = null,
)

class SubItemExtractorService(
    private val userDataPathProvider: UserDataPathProvider,
) {

    private val logger = KotlinLogging.logger {}
    private val codecsUtils = getCodecsUtils()
    private val htmlUtils = getHtmlUtils()

    companion object {
        private val IMAGE_EXTENSIONS =
            setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "tif", "tiff", "svg", "heic", "avif", "ico")
        private const val MAX_NESTED_DIR_ENTRIES = 128

        fun sanitizeFileName(
            raw: String,
            fallback: String = "item",
        ): String {
            val cleaned =
                raw
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .replace(Regex("[\\u0000-\\u001F<>:\"|?*]"), "_")
                    .trim()
                    .trim('.')
            return cleaned.ifEmpty { fallback }
        }

        fun splitNameAndExtension(
            fileName: String,
            fallbackExt: String? = null,
        ): Pair<String, String?> {
            val safe = sanitizeFileName(fileName)
            val dot = safe.lastIndexOf('.')
            return if (dot > 0 && dot < safe.lastIndex) {
                safe.substring(0, dot) to safe.substring(dot + 1).lowercase()
            } else {
                safe to fallbackExt?.trimStart('.')?.lowercase()?.ifBlank { null }
            }
        }

        fun uniqueFileInDirectory(
            directory: File,
            fileName: String,
        ): File {
            val (stem, ext) = splitNameAndExtension(fileName)
            val fullExt = if (ext != null) ".$ext" else ""
            var candidate = File(directory, "$stem$fullExt")
            var suffix = 1
            while (candidate.exists()) {
                candidate = File(directory, "$stem ($suffix)$fullExt")
                suffix += 1
            }
            return candidate
        }

        private fun mimeToExtension(mimeType: String?): String? =
            when (mimeType?.lowercase()?.substringBefore(';')?.trim()) {
                "image/png" -> "png"
                "image/jpeg", "image/jpg" -> "jpg"
                "image/gif" -> "gif"
                "image/webp" -> "webp"
                "image/bmp" -> "bmp"
                "image/tiff" -> "tiff"
                "image/svg+xml" -> "svg"
                "text/html" -> "html"
                "text/rtf", "application/rtf" -> "rtf"
                "text/plain" -> "txt"
                "application/pdf" -> "pdf"
                else -> null
            }
    }

    fun extractAll(pasteData: PasteData): List<ExtractedSubItem> =
        analyzeCard(pasteData, includeInitialBigBang = false).subItems

    fun analyzeCard(
        pasteData: PasteData,
        includeInitialBigBang: Boolean = false,
        initialBigBangMaxChars: Int = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
    ): CardExtractionResult {
        val result = mutableListOf<ExtractedSubItem>()
        val seenLocalPaths = LinkedHashSet<String>()
        val seenBlobHashes = LinkedHashSet<String>()
        val seenLinks = LinkedHashSet<String>()
        val seenTexts = LinkedHashSet<String>()
        var seq = 0

        fun nextId(prefix: String): String = "$prefix-${++seq}"

        val items = pasteData.getPasteAppearItems()
        val directTextCandidate =
            items.firstNotNullOfOrNull { (it as? PasteText)?.text?.takeIf(String::isNotBlank) }
        val directUrlCandidate =
            if (directTextCandidate == null) {
                items.firstNotNullOfOrNull { (it as? PasteUrl)?.url?.takeIf(String::isNotBlank) }
            } else {
                null
            }
        val hasDirectTextOrUrl = directTextCandidate != null || directUrlCandidate != null
        val hasHtmlItem = items.any { it is PasteHtml }

        var htmlBigBangText: String? = null
        var htmlPrefetchedBigBang: BigBangResult? = null
        var htmlPrefetchedBigBangAnalyzedText: String? = null

        var rtfBigBangText: String? = null
        var rtfPrefetchedBigBang: BigBangResult? = null
        var rtfPrefetchedBigBangAnalyzedText: String? = null

        // 1. Stacked Images & Files (including DirFileInfoTree nested files)
        for (item in items) {
            if (item is PasteFiles) {
                val paths = item.getFilePaths(userDataPathProvider)
                val sourceLabel = if (item is PasteImages) "Images" else "Files"
                paths.forEachIndexed { idx, path ->
                    val file = path.toFile()
                    val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                    if (!seenLocalPaths.add(canonical)) return@forEachIndexed
                    val name = file.name.ifBlank { "file_$idx" }
                    val ext = file.extension.lowercase().ifBlank { null }
                    val tree = item.fileInfoTreeMap[name]
                    val isDir = (tree is DirFileInfoTree) || file.isDirectory
                    val kind =
                        when {
                            isDir -> SubItemKind.DIRECTORY
                            item is PasteImages || (ext != null && ext in IMAGE_EXTENSIONS) -> SubItemKind.IMAGE
                            else -> SubItemKind.FILE
                        }
                    val size = tree?.size ?: if (file.isFile) file.length() else null
                    result.add(
                        ExtractedSubItem(
                            id = nextId("path"),
                            kind = kind,
                            displayName = name,
                            extension = if (isDir) null else ext,
                            sizeBytes = size,
                            sourceLabel = sourceLabel,
                            payload = SubItemPayload.LocalPath(path = path, isDirectory = isDir),
                            sourceIndex = idx,
                        ),
                    )
                    if (isDir && file.isDirectory) {
                        var nestedCount = 0
                        file
                            .walkTopDown()
                            .drop(1)
                            .filter { it.isFile }
                            .take(MAX_NESTED_DIR_ENTRIES)
                            .forEach { child ->
                                val childCanonical =
                                    runCatching { child.canonicalPath }.getOrDefault(
                                        child.absolutePath,
                                    )
                                if (!seenLocalPaths.add(childCanonical)) return@forEach
                                nestedCount += 1
                                val rel = runCatching { child.relativeTo(file).path }.getOrDefault(child.name)
                                val childExt = child.extension.lowercase().ifBlank { null }
                                result.add(
                                    ExtractedSubItem(
                                        id = nextId("nested"),
                                        kind =
                                            if (childExt != null &&
                                                childExt in IMAGE_EXTENSIONS
                                            ) {
                                                SubItemKind.IMAGE
                                            } else {
                                                SubItemKind.FILE
                                            },
                                        displayName = "$name/$rel",
                                        extension = childExt,
                                        sizeBytes = child.length(),
                                        sourceLabel = name,
                                        payload =
                                            SubItemPayload.LocalPath(
                                                path = child.toOkioPath(),
                                                isDirectory = false,
                                            ),
                                    ),
                                )
                            }
                    }
                }
            }
        }

        // 2. RTF & macOS flat-RTFD embedded attachments + text
        for (item in items) {
            if (item is RtfPasteItem) {
                val rtfdBytes = DesktopRtfTypePlugin.resolveRtfdBytes(item)
                val needBigBangFromRtf =
                    includeInitialBigBang && !hasDirectTextOrUrl && !hasHtmlItem && rtfBigBangText == null
                val rtfBigBangMax = if (needBigBangFromRtf) initialBigBangMaxChars else null
                if (rtfdBytes != null && NemessixCoreBridge.isAvailable) {
                    val analyzed =
                        NemessixCoreBridge
                            .analyzeFlatRtfd(
                                rtfdBytes = rtfdBytes,
                                options = RtfAnalyzeOptions(bigBangMaxChars = rtfBigBangMax),
                            ).getOrNull()
                    if (analyzed != null) {
                        analyzed.attachments.forEachIndexed { idx, att ->
                            val raw =
                                runCatching { Base64.getDecoder().decode(att.dataBase64) }.getOrNull()
                                    ?: return@forEachIndexed
                            val hash = att.sha256.ifBlank { codecsUtils.hash(raw) }
                            if (!seenBlobHashes.add(hash)) return@forEachIndexed
                            val ext =
                                att.displayName
                                    .substringAfterLast('.', "")
                                    .lowercase()
                                    .ifBlank { mimeToExtension(att.mimeType) }
                            val kind =
                                if (att.mimeType?.startsWith("image/") == true ||
                                    (ext != null && ext in IMAGE_EXTENSIONS)
                                ) {
                                    SubItemKind.IMAGE
                                } else {
                                    SubItemKind.FILE
                                }
                            val name = sanitizeFileName(att.displayName, "rtfd_attachment_${idx + 1}")
                            result.add(
                                ExtractedSubItem(
                                    id = nextId("rtfd"),
                                    kind = kind,
                                    displayName = name,
                                    extension = ext,
                                    sizeBytes = raw.size.toLong(),
                                    sourceLabel = "RTFD",
                                    payload = SubItemPayload.InMemoryBytes(bytes = raw, mimeType = att.mimeType),
                                ),
                            )
                        }
                        val plainText = analyzed.plainText.trim()
                        if (plainText.isNotEmpty()) {
                            if (rtfBigBangText == null) {
                                rtfBigBangText = plainText
                                val canUsePrefetched =
                                    isUsablePrefetchedBigBang(
                                        plainText = plainText,
                                        bigBang = analyzed.bigBang,
                                        analyzedText = analyzed.bigBangAnalyzedText,
                                        maxChars = initialBigBangMaxChars,
                                    )
                                if (canUsePrefetched) {
                                    rtfPrefetchedBigBang = analyzed.bigBang
                                    rtfPrefetchedBigBangAnalyzedText = analyzed.bigBangAnalyzedText
                                }
                            }
                            if (seenTexts.add(plainText)) {
                                result.add(
                                    ExtractedSubItem(
                                        id = nextId("rtfd-text"),
                                        kind = SubItemKind.TEXT,
                                        displayName = "Text from RTFD.txt",
                                        extension = "txt",
                                        sizeBytes = plainText.encodeToByteArray().size.toLong(),
                                        sourceLabel = "RTFD",
                                        payload = SubItemPayload.TextContent(plainText),
                                    ),
                                )
                            }
                        }
                    } else if (rtfBigBangText == null) {
                        val fallbackBytes = DesktopRtfTypePlugin.resolveTransportBytes(item)
                        val fallbackAnalyzed =
                            NemessixCoreBridge
                                .analyzeRtf(
                                    rtfBytes = fallbackBytes,
                                    options = RtfAnalyzeOptions(bigBangMaxChars = rtfBigBangMax),
                                ).getOrNull()
                        val fallbackPlain = fallbackAnalyzed?.plainText?.trim()
                        if (fallbackAnalyzed != null && !fallbackPlain.isNullOrEmpty()) {
                            rtfBigBangText = fallbackPlain
                            val canUsePrefetched =
                                isUsablePrefetchedBigBang(
                                    plainText = fallbackPlain,
                                    bigBang = fallbackAnalyzed.bigBang,
                                    analyzedText = fallbackAnalyzed.bigBangAnalyzedText,
                                    maxChars = initialBigBangMaxChars,
                                )
                            if (canUsePrefetched) {
                                rtfPrefetchedBigBang = fallbackAnalyzed.bigBang
                                rtfPrefetchedBigBangAnalyzedText = fallbackAnalyzed.bigBangAnalyzedText
                            }
                        }
                    }
                } else {
                    val rtfBytes = DesktopRtfTypePlugin.resolveTransportBytes(item)
                    val plain: String?
                    if (NemessixCoreBridge.isAvailable) {
                        val analyzed =
                            NemessixCoreBridge
                                .analyzeRtf(
                                    rtfBytes = rtfBytes,
                                    options =
                                        RtfAnalyzeOptions(
                                            includePictures = true,
                                            bigBangMaxChars = rtfBigBangMax,
                                        ),
                                ).getOrNull()
                        analyzed?.pictures.orEmpty().forEachIndexed { idx, pic ->
                            val raw =
                                runCatching { Base64.getDecoder().decode(pic.dataBase64) }.getOrNull()
                                    ?: return@forEachIndexed
                            val hash = pic.sha256.ifBlank { codecsUtils.hash(raw) }
                            if (!seenBlobHashes.add(hash)) return@forEachIndexed
                            result.add(
                                ExtractedSubItem(
                                    id = nextId("rtf-pic"),
                                    kind = SubItemKind.IMAGE,
                                    displayName =
                                        sanitizeFileName(
                                            pic.displayName,
                                            "rtf_image_${idx + 1}.${pic.extension}",
                                        ),
                                    extension = pic.extension.lowercase(),
                                    sizeBytes = raw.size.toLong(),
                                    sourceLabel = "RTF",
                                    payload = SubItemPayload.InMemoryBytes(bytes = raw, mimeType = pic.mimeType),
                                ),
                            )
                        }
                        plain = analyzed?.plainText?.trim() ?: DesktopRtfUtils.getText(rtfBytes)?.trim()
                        if (!plain.isNullOrEmpty() && rtfBigBangText == null) {
                            rtfBigBangText = plain
                            val canUsePrefetched =
                                isUsablePrefetchedBigBang(
                                    plainText = plain,
                                    bigBang = analyzed?.bigBang,
                                    analyzedText = analyzed?.bigBangAnalyzedText,
                                    maxChars = initialBigBangMaxChars,
                                )
                            if (canUsePrefetched) {
                                rtfPrefetchedBigBang = analyzed?.bigBang
                                rtfPrefetchedBigBangAnalyzedText = analyzed?.bigBangAnalyzedText
                            }
                        }
                    } else {
                        plain = DesktopRtfUtils.getText(rtfBytes)?.trim()
                        if (!plain.isNullOrEmpty() && rtfBigBangText == null) {
                            rtfBigBangText = plain
                        }
                    }
                    if (!plain.isNullOrEmpty() && seenTexts.add(plain)) {
                        result.add(
                            ExtractedSubItem(
                                id = nextId("rtf-text"),
                                kind = SubItemKind.TEXT,
                                displayName = "Text from RTF.txt",
                                extension = "txt",
                                sizeBytes = plain.encodeToByteArray().size.toLong(),
                                sourceLabel = "RTF",
                                payload = SubItemPayload.TextContent(plain),
                            ),
                        )
                    }
                }
            }
        }

        // 3. HTML embedded data:image, inline SVG, safe local files, remote links & text
        for (item in items) {
            if (item is PasteHtml) {
                val htmlText: String
                if (NemessixCoreBridge.isAvailable) {
                    val needBigBangFromHtml =
                        includeInitialBigBang && !hasDirectTextOrUrl && htmlBigBangText == null
                    val analyzed =
                        NemessixCoreBridge
                            .analyzeHtml(
                                html = item.html,
                                options =
                                    HtmlAnalyzeOptions(
                                        includeAssets = true,
                                        bigBangMaxChars = if (needBigBangFromHtml) initialBigBangMaxChars else null,
                                    ),
                            ).getOrNull()
                    val assets = analyzed?.assets.orEmpty()
                    assets.forEachIndexed { idx, asset ->
                        when (asset.source) {
                            HtmlAssetSource.DATA_URI -> {
                                val b64 = asset.dataBase64 ?: return@forEachIndexed
                                val raw =
                                    runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
                                        ?: return@forEachIndexed
                                val hash = asset.sha256?.takeIf { it.isNotBlank() } ?: codecsUtils.hash(raw)
                                if (!seenBlobHashes.add(hash)) return@forEachIndexed
                                val ext =
                                    asset.displayName
                                        .substringAfterLast('.', "")
                                        .lowercase()
                                        .ifBlank { mimeToExtension(asset.mimeType) ?: "png" }
                                val name = sanitizeFileName(asset.displayName, "html_image_${idx + 1}.$ext")
                                result.add(
                                    ExtractedSubItem(
                                        id = nextId("html-img"),
                                        kind = SubItemKind.IMAGE,
                                        displayName = name,
                                        extension = ext,
                                        sizeBytes = raw.size.toLong(),
                                        sourceLabel = "HTML",
                                        payload = SubItemPayload.InMemoryBytes(bytes = raw, mimeType = asset.mimeType),
                                    ),
                                )
                            }
                            HtmlAssetSource.INLINE_SVG -> {
                                val svgBytes =
                                    asset.dataBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                                        ?: return@forEachIndexed
                                val hash = asset.sha256?.takeIf { it.isNotBlank() } ?: codecsUtils.hash(svgBytes)
                                if (!seenBlobHashes.add(hash)) return@forEachIndexed
                                result.add(
                                    ExtractedSubItem(
                                        id = nextId("html-svg"),
                                        kind = SubItemKind.IMAGE,
                                        displayName = sanitizeFileName(asset.displayName, "vector_${idx + 1}.svg"),
                                        extension = "svg",
                                        sizeBytes = svgBytes.size.toLong(),
                                        sourceLabel = "HTML",
                                        payload =
                                            SubItemPayload.InMemoryBytes(
                                                bytes = svgBytes,
                                                mimeType = "image/svg+xml",
                                            ),
                                    ),
                                )
                            }
                            HtmlAssetSource.LOCAL_FILE -> {
                                val rawPath = asset.localPath ?: return@forEachIndexed
                                val file = resolveLocalFileUrlOrPath(rawPath) ?: return@forEachIndexed
                                if (!file.isFile) return@forEachIndexed
                                val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                                if (!seenLocalPaths.add(canonical)) return@forEachIndexed
                                val ext = file.extension.lowercase().ifBlank { null }
                                result.add(
                                    ExtractedSubItem(
                                        id = nextId("html-file"),
                                        kind =
                                            if (ext != null &&
                                                ext in IMAGE_EXTENSIONS
                                            ) {
                                                SubItemKind.IMAGE
                                            } else {
                                                SubItemKind.FILE
                                            },
                                        displayName = file.name,
                                        extension = ext,
                                        sizeBytes = file.length(),
                                        sourceLabel = "HTML",
                                        payload =
                                            SubItemPayload.LocalPath(
                                                path = file.toOkioPath(),
                                                isDirectory = false,
                                            ),
                                    ),
                                )
                            }
                            HtmlAssetSource.REMOTE_URL, HtmlAssetSource.HYPERLINK -> {
                                val url = asset.remoteUrl?.trim() ?: return@forEachIndexed
                                if (url.isEmpty() || !seenLinks.add(url)) return@forEachIndexed
                                result.add(
                                    ExtractedSubItem(
                                        id = nextId("html-link"),
                                        kind = SubItemKind.LINK,
                                        displayName = asset.displayName.ifBlank { url },
                                        extension = null,
                                        sizeBytes = null,
                                        sourceLabel =
                                            if (asset.source == HtmlAssetSource.REMOTE_URL) {
                                                "HTML Image URL"
                                            } else {
                                                "HTML Link"
                                            },
                                        payload = SubItemPayload.RemoteUrl(url = url, label = asset.displayName),
                                    ),
                                )
                            }
                        }
                    }
                    htmlText =
                        analyzed?.plainText?.trim()
                            ?: htmlUtils.getPlainTextForPaste(item.html).trim()
                    if (htmlText.isNotEmpty() && htmlBigBangText == null) {
                        htmlBigBangText = htmlText
                        val prefetched = analyzed?.bigBang
                        val analyzedBbText = analyzed?.bigBangAnalyzedText
                        if (prefetched != null && !analyzedBbText.isNullOrBlank()) {
                            htmlPrefetchedBigBang = prefetched
                            htmlPrefetchedBigBangAnalyzedText = analyzedBbText
                        }
                    }
                } else {
                    htmlText = htmlUtils.getPlainTextForPaste(item.html).trim()
                    if (htmlText.isNotEmpty() && htmlBigBangText == null) {
                        htmlBigBangText = htmlText
                    }
                }
                if (htmlText.isNotEmpty() && seenTexts.add(htmlText)) {
                    result.add(
                        ExtractedSubItem(
                            id = nextId("html-text"),
                            kind = SubItemKind.TEXT,
                            displayName = "Text from HTML.txt",
                            extension = "txt",
                            sizeBytes = htmlText.encodeToByteArray().size.toLong(),
                            sourceLabel = "HTML",
                            payload = SubItemPayload.TextContent(htmlText),
                        ),
                    )
                }
            }
        }

        // 4. Plain Text & URL items
        for (item in items) {
            when (item) {
                is PasteText -> {
                    val text = item.text
                    if (text.isNotBlank() && seenTexts.add(text.trim())) {
                        result.add(
                            ExtractedSubItem(
                                id = nextId("text"),
                                kind = SubItemKind.TEXT,
                                displayName = "clip.txt",
                                extension = "txt",
                                sizeBytes = text.encodeToByteArray().size.toLong(),
                                sourceLabel = "Text",
                                payload = SubItemPayload.TextContent(text),
                            ),
                        )
                    }
                }
                is PasteUrl -> {
                    val url = item.url.trim()
                    if (url.isNotEmpty() && seenLinks.add(url)) {
                        result.add(
                            ExtractedSubItem(
                                id = nextId("url"),
                                kind = SubItemKind.LINK,
                                displayName = url,
                                extension = null,
                                sizeBytes = null,
                                sourceLabel = "URL",
                                payload = SubItemPayload.RemoteUrl(url = url, label = null),
                            ),
                        )
                    }
                }
                else -> Unit
            }
        }

        return when {
            directTextCandidate != null ->
                CardExtractionResult(
                    subItems = result,
                    bigBangText = directTextCandidate,
                )
            directUrlCandidate != null ->
                CardExtractionResult(
                    subItems = result,
                    bigBangText = directUrlCandidate,
                )
            htmlBigBangText != null ->
                CardExtractionResult(
                    subItems = result,
                    bigBangText = htmlBigBangText,
                    prefetchedBigBang = htmlPrefetchedBigBang,
                    prefetchedBigBangAnalyzedText = htmlPrefetchedBigBangAnalyzedText,
                )
            rtfBigBangText != null ->
                CardExtractionResult(
                    subItems = result,
                    bigBangText = rtfBigBangText,
                    prefetchedBigBang = rtfPrefetchedBigBang,
                    prefetchedBigBangAnalyzedText = rtfPrefetchedBigBangAnalyzedText,
                )
            else -> {
                val colorText =
                    items
                        .firstNotNullOfOrNull { (it as? PasteColor)?.color }
                        ?.let { color -> String.format("#%08X", color) }
                CardExtractionResult(
                    subItems = result,
                    bigBangText = colorText,
                )
            }
        }
    }

    fun hasRichSubItems(pasteData: PasteData): Boolean {
        val all = extractAll(pasteData)
        if (all.size > 1) return true
        val files = pasteData.getPasteItem(PasteFiles::class)
        if (files != null && files.count > 1) return true
        return false
    }

    fun primarySaveCandidate(pasteData: PasteData): ExtractedSubItem? {
        val type = pasteData.getType()
        return when (type) {
            PasteType.IMAGE_TYPE, PasteType.FILE_TYPE -> {
                val files = pasteData.getPasteItem(PasteFiles::class) ?: return null
                val paths = files.getFilePaths(userDataPathProvider)
                if (paths.size != 1) return null
                val file = paths.first().toFile()
                if (file.isDirectory) return null
                val ext = file.extension.lowercase().ifBlank { null }
                ExtractedSubItem(
                    id = "primary-file",
                    kind = if (type == PasteType.IMAGE_TYPE) SubItemKind.IMAGE else SubItemKind.FILE,
                    displayName = file.name,
                    extension = ext,
                    sizeBytes = if (file.isFile) file.length() else files.size,
                    sourceLabel = if (type == PasteType.IMAGE_TYPE) "Image" else "File",
                    payload = SubItemPayload.LocalPath(path = paths.first(), isDirectory = false),
                    sourceIndex = 0,
                )
            }
            PasteType.TEXT_TYPE -> {
                val text = pasteData.getPasteItem(PasteText::class)?.text ?: return null
                ExtractedSubItem(
                    id = "primary-text",
                    kind = SubItemKind.TEXT,
                    displayName = "clip_${pasteData.id}.txt",
                    extension = "txt",
                    sizeBytes = text.encodeToByteArray().size.toLong(),
                    sourceLabel = "Text",
                    payload = SubItemPayload.TextContent(text),
                )
            }
            PasteType.HTML_TYPE -> {
                val html = pasteData.getPasteItem(HtmlPasteItem::class)?.html ?: return null
                val bytes = html.encodeToByteArray()
                ExtractedSubItem(
                    id = "primary-html",
                    kind = SubItemKind.HTML,
                    displayName = "clip_${pasteData.id}.html",
                    extension = "html",
                    sizeBytes = bytes.size.toLong(),
                    sourceLabel = "HTML",
                    payload = SubItemPayload.InMemoryBytes(bytes = bytes, mimeType = "text/html"),
                )
            }
            PasteType.RTF_TYPE -> {
                val rtf = pasteData.getPasteItem(RtfPasteItem::class) ?: return null
                val rtfdBytes = DesktopRtfTypePlugin.resolveRtfdBytes(rtf)
                if (rtfdBytes != null) {
                    ExtractedSubItem(
                        id = "primary-rtfd",
                        kind = SubItemKind.RTF,
                        displayName = "clip_${pasteData.id}.rtfd",
                        extension = "rtfd",
                        sizeBytes = rtfdBytes.size.toLong(),
                        sourceLabel = "RTFD",
                        payload = SubItemPayload.InMemoryBytes(bytes = rtfdBytes, mimeType = "application/x-rtfd"),
                    )
                } else {
                    val bytes = DesktopRtfTypePlugin.resolveTransportBytes(rtf)
                    ExtractedSubItem(
                        id = "primary-rtf",
                        kind = SubItemKind.RTF,
                        displayName = "clip_${pasteData.id}.rtf",
                        extension = "rtf",
                        sizeBytes = bytes.size.toLong(),
                        sourceLabel = "RTF",
                        payload = SubItemPayload.InMemoryBytes(bytes = bytes, mimeType = "application/rtf"),
                    )
                }
            }
            PasteType.URL_TYPE -> {
                val url = pasteData.getPasteItem(PasteUrl::class)?.url ?: return null
                ExtractedSubItem(
                    id = "primary-url",
                    kind = SubItemKind.LINK,
                    displayName = "link_${pasteData.id}.txt",
                    extension = "txt",
                    sizeBytes = url.encodeToByteArray().size.toLong(),
                    sourceLabel = "URL",
                    payload = SubItemPayload.TextContent(url),
                )
            }
            else -> null
        }
    }

    fun extractTextForBigBang(pasteData: PasteData): String? {
        val items = pasteData.getPasteAppearItems()
        // Prefer direct PasteText first
        items
            .firstNotNullOfOrNull { (it as? PasteText)?.text?.takeIf(String::isNotBlank) }
            ?.let { return it }

        items
            .firstNotNullOfOrNull { (it as? PasteUrl)?.url?.takeIf(String::isNotBlank) }
            ?.let { return it }

        for (item in items) {
            if (item is PasteHtml) {
                val text =
                    if (NemessixCoreBridge.isAvailable) {
                        NemessixCoreBridge
                            .analyzeHtml(item.html)
                            .getOrNull()
                            ?.plainText
                            ?.trim()
                            ?: htmlUtils.getPlainTextForPaste(item.html).trim()
                    } else {
                        htmlUtils.getPlainTextForPaste(item.html).trim()
                    }
                if (text.isNotEmpty()) return text
            }
        }

        for (item in items) {
            if (item is RtfPasteItem) {
                val rtfdBytes = DesktopRtfTypePlugin.resolveRtfdBytes(item)
                if (rtfdBytes != null && NemessixCoreBridge.isAvailable) {
                    val plain =
                        NemessixCoreBridge
                            .analyzeFlatRtfd(rtfdBytes)
                            .getOrNull()
                            ?.plainText
                            ?.trim()
                    if (!plain.isNullOrEmpty()) return plain
                }
                val rtfBytes = DesktopRtfTypePlugin.resolveTransportBytes(item)
                val plain =
                    if (NemessixCoreBridge.isAvailable) {
                        NemessixCoreBridge
                            .analyzeRtf(rtfBytes)
                            .getOrNull()
                            ?.plainText
                            ?.trim()
                            ?: DesktopRtfUtils.getText(rtfBytes)?.trim()
                    } else {
                        DesktopRtfUtils.getText(rtfBytes)?.trim()
                    }
                if (!plain.isNullOrEmpty()) return plain
            }
        }

        items
            .firstNotNullOfOrNull { (it as? PasteColor)?.color }
            ?.let { color ->
                return String.format("#%08X", color)
            }

        return null
    }

    fun writeSubItemTo(
        subItem: ExtractedSubItem,
        destination: File,
    ): Result<File> =
        runCatching {
            destination.parentFile?.mkdirs()
            when (val payload = subItem.payload) {
                is SubItemPayload.LocalPath -> {
                    val source = payload.path.toFile()
                    require(source.exists()) { "Source file no longer exists: ${source.name}" }
                    if (payload.isDirectory || source.isDirectory) {
                        copyDirectoryRecursively(source, destination)
                    } else {
                        copyFileAtomically(source, destination)
                    }
                    destination
                }
                is SubItemPayload.InMemoryBytes -> {
                    if (payload.mimeType == "application/x-rtfd" && NemessixCoreBridge.isAvailable) {
                        materializeFlatRtfdBundle(payload.bytes, destination)
                    } else {
                        writeBytesAtomically(payload.bytes, destination)
                    }
                    destination
                }
                is SubItemPayload.TextContent -> {
                    writeBytesAtomically(payload.text.encodeToByteArray(), destination)
                    destination
                }
                is SubItemPayload.RemoteUrl -> {
                    writeBytesAtomically(payload.url.encodeToByteArray(), destination)
                    destination
                }
            }
        }.onFailure { e ->
            logger.warn(e) { "Failed to write sub-item ${subItem.id} to destination" }
        }

    fun exportSubItemsToDirectory(
        subItems: List<ExtractedSubItem>,
        directory: File,
    ): Result<List<File>> =
        runCatching {
            require(subItems.isNotEmpty()) { "No sub-items selected to export" }
            directory.mkdirs()
            val written = mutableListOf<File>()
            for (item in subItems) {
                val baseName =
                    if (item.kind == SubItemKind.LINK && !item.displayName.endsWith(".txt")) {
                        "${sanitizeFileName(item.displayName, "link")}.txt"
                    } else {
                        sanitizeFileName(item.displayName, "item")
                    }
                val target = uniqueFileInDirectory(directory, baseName)
                writeSubItemTo(item, target).getOrThrow()
                written.add(target)
            }
            written
        }

    /**
     * Builds a standalone [PasteItem] for copying one or more extracted sub-items onto the clipboard.
     * In-memory attachments (e.g., images extracted from RTFD/RTF/HTML) are materialized cleanly into
     * the app's cache folder so native file/image clipboard targets can serve them losslessly.
     */
    fun buildPasteItemForSubItems(subItems: List<ExtractedSubItem>): PasteItem? {
        if (subItems.isEmpty()) return null
        if (subItems.size == 1) {
            return when (val payload = subItems.first().payload) {
                is SubItemPayload.TextContent -> createTextPasteItem(text = payload.text)
                is SubItemPayload.RemoteUrl -> createTextPasteItem(text = payload.url)
                is SubItemPayload.LocalPath ->
                    buildFileOrImageItem(
                        listOf(payload.path.toFile()),
                        subItems.first().kind == SubItemKind.IMAGE,
                    )
                is SubItemPayload.InMemoryBytes -> {
                    val tempFile = materializeToTempCache(subItems.first(), payload.bytes)
                    buildFileOrImageItem(listOf(tempFile), subItems.first().kind == SubItemKind.IMAGE)
                }
            }
        }

        val allTextLike =
            subItems.all {
                it.payload is SubItemPayload.TextContent ||
                    it.payload is SubItemPayload.RemoteUrl
            }
        if (allTextLike) {
            val joined =
                subItems.joinToString("\n") { item ->
                    when (val p = item.payload) {
                        is SubItemPayload.TextContent -> p.text
                        is SubItemPayload.RemoteUrl -> p.url
                        else -> ""
                    }
                }
            return createTextPasteItem(text = joined)
        }

        val files =
            subItems.mapNotNull { item ->
                when (val payload = item.payload) {
                    is SubItemPayload.LocalPath -> payload.path.toFile().takeIf { it.exists() }
                    is SubItemPayload.InMemoryBytes -> materializeToTempCache(item, payload.bytes)
                    is SubItemPayload.TextContent -> materializeToTempCache(item, payload.text.encodeToByteArray())
                    is SubItemPayload.RemoteUrl -> materializeToTempCache(item, payload.url.encodeToByteArray())
                }
            }
        if (files.isEmpty()) return null
        val allImages = subItems.all { it.kind == SubItemKind.IMAGE }
        return buildFileOrImageItem(files, allImages)
    }

    private fun buildFileOrImageItem(
        files: List<File>,
        asImages: Boolean,
    ): PasteItem? {
        val existing = files.filter { it.exists() }
        if (existing.isEmpty()) return null

        // If files live in different parent folders, stage hardlinks/copies in a single temp batch dir
        // because PasteFiles uses a single basePath + relativePathList.
        val parents = existing.mapNotNull { it.parentFile?.canonicalPath }.distinct()
        val (baseDir, stagedFiles) =
            if (parents.size == 1) {
                File(parents.first()) to existing
            } else {
                val batchDir = createExtractCacheDir("batch")
                val copied =
                    existing.map { src ->
                        val dst = uniqueFileInDirectory(batchDir, src.name)
                        if (src.isDirectory) copyDirectoryRecursively(src, dst) else copyFileAtomically(src, dst)
                        dst
                    }
                batchDir to copied
            }

        val treeMap = LinkedHashMap<String, FileInfoTree>()
        val relPaths = mutableListOf<String>()
        for (file in stagedFiles) {
            relPaths.add(file.name)
            treeMap[file.name] = buildFileInfoTree(file)
        }

        return if (asImages) {
            createImagesPasteItem(
                basePath = baseDir.absolutePath,
                relativePathList = relPaths,
                fileInfoTreeMap = treeMap,
            )
        } else {
            createFilesPasteItem(
                basePath = baseDir.absolutePath,
                relativePathList = relPaths,
                fileInfoTreeMap = treeMap,
            )
        }
    }

    private fun buildFileInfoTree(file: File): FileInfoTree {
        if (NemessixCoreBridge.isAvailable) {
            NemessixCoreBridge
                .buildFileInfoTree(
                    path = file.absolutePath,
                    emptyDirHashName = false,
                    emptyFileEmptyHash = true,
                    unreadableFallbackNameSize = true,
                    followSymlinks = false,
                ).getOrNull()
                ?.let { return it }
        }
        return buildFileInfoTreeFallback(file)
    }

    private fun buildFileInfoTreeFallback(file: File): FileInfoTree {
        if (file.isDirectory) {
            val children = LinkedHashMap<String, FileInfoTree>()
            file.listFiles().orEmpty().sortedBy { it.name }.forEach { child ->
                children[child.name] = buildFileInfoTreeFallback(child)
            }
            val size = children.values.sumOf { it.size }
            val hash = codecsUtils.hashByArray(children.values.map { it.hash }.toTypedArray())
            return DirFileInfoTree(tree = children, size = size, hash = hash)
        }
        val size = file.length()
        val hash =
            runCatching {
                codecsUtils.hash(file.readBytes())
            }.getOrDefault("${file.name}:$size")
        return SingleFileInfoTree(size = size, hash = hash)
    }

    private fun materializeToTempCache(
        item: ExtractedSubItem,
        bytes: ByteArray,
    ): File {
        val dir = createExtractCacheDir("item")
        val name =
            sanitizeFileName(item.displayName, "extracted").let { safe ->
                val ext = item.extension
                if (ext != null && !safe.lowercase().endsWith(".$ext")) "$safe.$ext" else safe
            }
        val target = uniqueFileInDirectory(dir, name)
        writeBytesAtomically(bytes, target)
        return target
    }

    private fun createExtractCacheDir(prefix: String): File {
        val root = userDataPathProvider.resolve("extracted-subitems", AppFileType.TEMP).toFile()
        root.mkdirs()
        return Files.createTempDirectory(root.toPath(), "$prefix-").toFile()
    }

    private fun materializeFlatRtfdBundle(
        rtfdBytes: ByteArray,
        bundleDir: File,
    ) {
        val extracted = NemessixCoreBridge.extractFlatRtfd(rtfdBytes).getOrThrow()
        bundleDir.mkdirs()
        val rtfText = extracted.rtfText ?: "{\\rtf1\\ansi}"
        writeBytesAtomically(rtfText.encodeToByteArray(), File(bundleDir, "TXT.rtf"))
        extracted.attachments.forEach { att ->
            val raw = Base64.getDecoder().decode(att.dataBase64)
            val attFile = File(bundleDir, sanitizeFileName(att.displayName, att.id))
            writeBytesAtomically(raw, attFile)
        }
    }

    private fun writeBytesAtomically(
        bytes: ByteArray,
        destination: File,
    ) {
        val parent = destination.parentFile ?: File(".")
        parent.mkdirs()
        val tmp = File(parent, ".${destination.name}.nemessix.tmp")
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun copyFileAtomically(
        source: File,
        destination: File,
    ) {
        val parent = destination.parentFile ?: File(".")
        parent.mkdirs()
        val tmp = File(parent, ".${destination.name}.nemessix.tmp")
        Files.copy(source.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING)
        Files.move(tmp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun copyDirectoryRecursively(
        sourceDir: File,
        destDir: File,
    ) {
        destDir.mkdirs()
        sourceDir.walkTopDown().forEach { src ->
            val rel = src.relativeTo(sourceDir).path
            if (rel.isEmpty()) return@forEach
            val target = File(destDir, rel)
            if (src.isDirectory) {
                target.mkdirs()
            } else {
                copyFileAtomically(src, target)
            }
        }
    }

    private fun isUsablePrefetchedBigBang(
        plainText: String,
        bigBang: BigBangResult?,
        analyzedText: String?,
        maxChars: Int,
    ): Boolean =
        bigBang != null &&
            !analyzedText.isNullOrBlank() &&
            (plainText.length > maxChars || analyzedText.trim() == plainText)

    private fun resolveLocalFileUrlOrPath(raw: String): File? =
        runCatching {
            if (raw.startsWith("file://", ignoreCase = true)) {
                File(URI(raw))
            } else {
                File(raw)
            }
        }.getOrNull()
}
