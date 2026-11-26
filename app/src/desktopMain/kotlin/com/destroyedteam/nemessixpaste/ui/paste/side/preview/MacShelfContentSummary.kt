package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteRtf
import com.destroyedteam.nemessixpaste.paste.item.PasteText

/** Display hints from stored metadata, not verified MIME types or native attachment provenance. */
enum class MacShelfFileKind { IMAGE, PDF, FILE, FOLDER }

data class MacShelfFileRepresentation(
    val name: String,
    val kind: MacShelfFileKind,
)

/**
 * Counts distinct, stored top-level file representations, not independent native attachments.
 * The legacy property names are a UI projection only; no clipboard/history bytes are rewritten.
 * An incomplete projection is a lower bound, never a claim that there are zero attachments.
 */
data class MacShelfContentSummary(
    val attachments: List<MacShelfFileRepresentation>,
    val knownAttachmentCount: Int,
    val remainingAttachmentCount: Int,
    val hasTextBody: Boolean,
    val hasUnknownRichAttachments: Boolean,
    val hasUnknownFileRepresentations: Boolean,
    val textFormats: List<String>,
    val textBody: PasteItem?,
    val primaryType: PasteType,
    /** Conservative metadata-work accounting, not a JVM heap-size measurement. */
    val metadataBudgetBytes: Int,
    val metadataWasTruncated: Boolean,
) {
    val isFileCountComplete: Boolean
        get() = !hasUnknownRichAttachments && !hasUnknownFileRepresentations
}

private data class MacStoredFileIdentity(
    val basePath: String?,
    val relativePath: String,
)

private data class MacStoredFileHint(
    val basename: String,
    val image: Boolean,
    val folder: Boolean,
)

internal const val MAC_SHELF_METADATA_BUDGET_BYTES = 16 * 1024
private const val MAC_SHELF_METADATA_ITEM_LIMIT = 64

/** Bounds both temporary identity/name maps and work; never retains a second global cache. */
private class MacShelfMetadataBudget {
    // Reserve the two bounded display names, fixed summary fields and format/body references.
    var used = 2048
        private set
    var truncated = false
        private set

    fun reserve(bytes: Long): Boolean {
        if (bytes > MAC_SHELF_METADATA_BUDGET_BYTES - used) {
            used = MAC_SHELF_METADATA_BUDGET_BYTES
            truncated = true
            return false
        }
        used += bytes.toInt()
        return true
    }

    fun markTruncated() {
        truncated = true
    }
}

/** Basenames are display-only; structured identities retain the exact, unnormalized strings. */
internal fun macShelfDisplayBasename(path: String): String {
    var end = path.length
    while (end > 0 && (path[end - 1] == '/' || path[end - 1] == '\\')) end--
    var start = end
    while (start > 0 && path[start - 1] != '/' && path[start - 1] != '\\') start--
    var displayEnd = minOf(end, start + 320)
    if (displayEnd < end && displayEnd > start && path[displayEnd - 1].isHighSurrogate()) displayEnd--
    return buildString(displayEnd - start) {
        for (index in start until displayEnd) append(if (path[index].isISOControl()) ' ' else path[index])
    }
}

/** Metadata only: no file stat, directory traversal, HTML/RTFD parse, OCR, or network access. */
fun summarizeMacShelfContent(data: PasteData): MacShelfContentSummary = summarizeMacShelfContent(data) {}

/** The production async owner supplies its coroutine cancellation check; the public one-arg API stays intact. */
internal fun summarizeMacShelfContent(
    data: PasteData,
    checkCancellation: () -> Unit,
): MacShelfContentSummary {
    // Do not clone all representations before the first cancellation/budget check.
    val items = sequenceOf(data.pasteAppearItem).filterNotNull() + data.pasteCollection.pasteItems.asSequence()
    val formats = linkedSetOf<String>()
    val files = linkedMapOf<MacStoredFileIdentity, MacStoredFileHint>()
    val budget = MacShelfMetadataBudget()
    var unknownFiles = false
    var unknownRich = false
    var plainBody: PasteItem? = null
    var htmlBody: PasteItem? = null
    var rtfBody: PasteItem? = null
    var visitedItems = 0

    for (item in items) {
        checkCancellation()
        if (++visitedItems > MAC_SHELF_METADATA_ITEM_LIMIT) {
            budget.markTruncated()
            unknownFiles = true
            break
        }
        when (item) {
            is PasteText -> {
                formats.add("TEXT")
                if (plainBody == null) plainBody = item
            }
            is PasteHtml -> {
                formats.add("HTML")
                if (htmlBody == null) htmlBody = item
            }
            is PasteRtf -> {
                if (rtfBody == null) rtfBody = item
                val opaqueRtfd = item.extraInfo?.containsKey("rawRtfdBase64V1") == true
                formats.add(if (opaqueRtfd) "RTFD" else "RTF")
                // There is no production native attachment manifest in the current model.
                unknownRich = unknownRich || opaqueRtfd
            }
            else -> Unit
        }
        if (item !is PasteFiles) continue
        if (!budget.reserve(64L + (item.basePath?.length ?: 0).toLong() * 2L)) {
            unknownFiles = true
            continue
        }
        if (item.relativePathList.isEmpty() || item.basePath?.isBlank() == true) unknownFiles = true
        val representedBasenames = hashSetOf<String>()
        for (relativePath in item.relativePathList) {
            checkCancellation()
            // Reserve before hashing or allocating substrings. Giant names and large lists become
            // an honest partial lower bound; no full temporary map bypasses the 16KiB work budget.
            if (!budget.reserve(256L + relativePath.length.toLong() * 8L)) {
                unknownFiles = true
                break
            }
            val basename = relativePath.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
            if (basename.isBlank() || basename == "." || basename == "..") {
                unknownFiles = true
                continue
            }
            representedBasenames.add(basename)
            // FileInfoTreeMap keys are the top-level basename, never a complete stored path.
            val tree = item.fileInfoTreeMap[basename]
            if (tree == null) unknownFiles = true
            val identity = MacStoredFileIdentity(item.basePath, relativePath)
            val previous = files[identity]
            files[identity] =
                MacStoredFileHint(
                    basename = basename,
                    // PasteImages extends PasteFiles. Upgrade a file-first duplicate in place.
                    image = item is PasteImages || previous?.image == true,
                    folder = tree?.isFile() == false || previous?.folder == true,
                )
        }
        // Every represented basename was looked up above. Equal sizes plus that subset check
        // prove completeness without walking/copying the entire top-level map or any descendants.
        if (item.fileInfoTreeMap.size != representedBasenames.size) unknownFiles = true
    }

    val visible =
        files.values.take(2).map { file ->
            MacShelfFileRepresentation(
                name = macShelfDisplayBasename(file.basename),
                kind =
                    when {
                        file.folder -> MacShelfFileKind.FOLDER
                        file.image -> MacShelfFileKind.IMAGE
                        file.basename
                            .substringAfterLast(
                                '.',
                                "",
                            ).equals("pdf", ignoreCase = true) -> MacShelfFileKind.PDF
                        else -> MacShelfFileKind.FILE
                    },
            )
        }
    checkCancellation()
    val textBody = plainBody ?: htmlBody ?: rtfBody
    val complete = !unknownFiles && !unknownRich
    return MacShelfContentSummary(
        attachments = visible,
        knownAttachmentCount = files.size,
        // Int API compatibility: zero is unavailable when isFileCountComplete is false, not "none".
        remainingAttachmentCount = if (complete) (files.size - visible.size).coerceAtLeast(0) else 0,
        hasTextBody = textBody != null,
        hasUnknownRichAttachments = unknownRich,
        hasUnknownFileRepresentations = unknownFiles,
        textFormats = formats.toList(),
        textBody = textBody,
        primaryType = data.getType(),
        metadataBudgetBytes = budget.used,
        metadataWasTruncated = budget.truncated,
    )
}

/** Keep all Windows/Linux branches and the valid standalone image/color/URL/file previews intact. */
internal fun shouldUseMacShelfContentPreview(
    runtimeTarget: String,
    summary: MacShelfContentSummary,
): Boolean =
    runtimeTarget == "macos" &&
        summary.primaryType != PasteType.COLOR_TYPE &&
        (summary.primaryType != PasteType.URL_TYPE || (summary.hasTextBody && summary.knownAttachmentCount > 0)) &&
        (
            summary.textFormats.size > 1 ||
                summary.hasUnknownRichAttachments ||
                summary.hasUnknownFileRepresentations ||
                (summary.hasTextBody && summary.knownAttachmentCount > 0)
        )

internal fun shouldLoadMacShelfMetadata(
    runtimeTarget: String,
    pasteState: Int,
    isSearchWindowVisible: Boolean,
    isCurrentItemVisible: Boolean,
    pasteType: PasteType,
): Boolean =
    runtimeTarget == "macos" &&
        pasteState == PasteState.LOADED &&
        isSearchWindowVisible &&
        isCurrentItemVisible &&
        pasteType != PasteType.COLOR_TYPE
