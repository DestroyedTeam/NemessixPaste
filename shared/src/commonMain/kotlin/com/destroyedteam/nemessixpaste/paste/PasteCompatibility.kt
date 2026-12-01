package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteRtf
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl

enum class PasteContentKind { TEXT, LINK, RICH_TEXT, IMAGE, FILE, OTHER }

private data class PasteContentPath(
    val basePath: String?,
    val relativePath: String,
)

/** One history entry, with content families rather than one card per MIME representation. */
data class PasteContentSummary(
    val kinds: Set<PasteContentKind>,
    val textualFormats: Set<PasteType>,
    val imageCount: Long,
    val fileCount: Long,
    val binaryAlternatesMayOverlap: Boolean,
) {
    val hasTextualContent: Boolean
        get() = textualFormats.isNotEmpty()

    /** Presentation sections, NOT a count of independent source clipboard items. */
    val sectionCount: Int
        get() =
            (if (hasTextualContent) 1 else 0) + (if (imageCount > 0) 1 else 0) +
                (if (fileCount > 0) 1 else 0) + (if (PasteContentKind.OTHER in kinds) 1 else 0)

    val isMixed: Boolean
        get() = sectionCount > 1
}

/** Bounded by stored metadata; no parsing, file IO, OCR, or inspection of a foreign app. */
fun PasteData.contentSummary(): PasteContentSummary {
    val kinds = linkedSetOf<PasteContentKind>()
    val formats = linkedSetOf<PasteType>()
    val imagePaths = linkedSetOf<PasteContentPath>()
    val filePaths = linkedSetOf<PasteContentPath>()
    val imageHashes = mutableSetOf<String>()
    val fileHashes = mutableSetOf<String>()
    for (item in getPasteAppearItems()) {
        when (item) {
            is PasteText -> if (item.text.isNotEmpty()) kinds.add(PasteContentKind.TEXT)
            is PasteUrl -> if (item.url.isNotEmpty()) kinds.add(PasteContentKind.LINK)
            is PasteHtml, is PasteRtf -> kinds.add(PasteContentKind.RICH_TEXT)
            is PasteImages -> {
                if (item.count > 0) {
                    item.relativePathList.forEach { imagePaths.add(PasteContentPath(item.basePath, it)) }
                }
                if (item.hash.isNotEmpty()) imageHashes.add(item.hash)
            }
            is PasteFiles -> {
                if (item.count > 0) item.relativePathList.forEach { filePaths.add(PasteContentPath(item.basePath, it)) }
                if (item.hash.isNotEmpty()) fileHashes.add(item.hash)
            }
            else -> kinds.add(PasteContentKind.OTHER)
        }
        if (
            (item is PasteText && item.text.isNotEmpty()) ||
            (item is PasteUrl && item.url.isNotEmpty()) ||
            item is PasteHtml ||
            item is PasteRtf
        ) {
            formats.add(item.getPasteType())
        }
    }
    if (imagePaths.isNotEmpty()) kinds.add(PasteContentKind.IMAGE)
    if (filePaths.isNotEmpty()) kinds.add(PasteContentKind.FILE)
    // Count copied top-level entries, not every descendant in a directory tree; structured path
    // identities avoid collisions such as one file named "a, b" versus two files "a" and "b".
    return PasteContentSummary(
        kinds,
        formats,
        imagePaths.size.toLong(),
        filePaths.size.toLong(),
        imageHashes.any { it in fileHashes },
    )
}

enum class ReceiverCapabilityEvidence { UNKNOWN, USER_CONFIRMED, RECEIVER_DECLARED }

/**
 * Capabilities are valid only for the exact input/focus session. An app name or AX role alone
 * is never confirmation: a browser can contain both search fields and rich message composers.
 */
data class ReceiverPasteCapabilities(
    val inputSession: String,
    val evidence: ReceiverCapabilityEvidence,
    val acceptedKinds: Set<PasteContentKind>,
) {
    init {
        require(inputSession.isNotBlank())
        require(evidence != ReceiverCapabilityEvidence.UNKNOWN || acceptedKinds.isEmpty())
    }
}

enum class PasteCompatibilityStatus { UNAVAILABLE, UNKNOWN, COMPATIBLE, CONFIRM_PLAIN_TEXT, NO_COMPATIBLE_ALTERNATIVE }

data class PasteCompatibilityAssessment(
    val status: PasteCompatibilityStatus,
    val originalKinds: Set<PasteContentKind>,
    val unsupportedKinds: Set<PasteContentKind>,
    val plainTextAvailable: Boolean,
) {
    val canSubmitOriginal: Boolean
        get() = status == PasteCompatibilityStatus.UNKNOWN || status == PasteCompatibilityStatus.COMPATIBLE

    val requiresChoice: Boolean
        get() =
            status == PasteCompatibilityStatus.CONFIRM_PLAIN_TEXT ||
                status == PasteCompatibilityStatus.NO_COMPATIBLE_ALTERNATIVE
}

/**
 * A preparation decision, never an automatic filter or proof of successful insertion. The caller
 * must obtain an explicit choice before publishing a converted payload, revalidate focus at commit,
 * and keep the original stored entry intact. Unknown/mismatched capabilities preserve the full
 * payload. Run on the preparation worker, not a render/menu predicate: HTML fallback may need parsing.
 */
fun PasteData.assessPasteCompatibility(
    inputSession: String,
    receiver: ReceiverPasteCapabilities? = null,
): PasteCompatibilityAssessment = assessPasteCompatibility(inputSession, receiver) { asPlainTextPaste() != null }

/**
 * Preparation-only overload for callers already retaining a one-shot plain payload. The thunk is
 * evaluated exactly where the original API evaluated conversion: after availability validation,
 * before receiver evidence. Existing callers keep their signature, results and evaluation order.
 */
fun PasteData.assessPasteCompatibility(
    inputSession: String,
    receiver: ReceiverPasteCapabilities?,
    plainTextAvailable: () -> Boolean,
): PasteCompatibilityAssessment {
    val kinds = contentSummary().kinds
    if (pasteState != PasteState.LOADED || pasteAppearItem?.getPasteType() != getType() || kinds.isEmpty()) {
        return PasteCompatibilityAssessment(PasteCompatibilityStatus.UNAVAILABLE, kinds, emptySet(), false)
    }
    val plainAvailable = plainTextAvailable()
    if (receiver == null ||
        receiver.inputSession != inputSession ||
        receiver.evidence == ReceiverCapabilityEvidence.UNKNOWN
    ) {
        return PasteCompatibilityAssessment(PasteCompatibilityStatus.UNKNOWN, kinds, emptySet(), plainAvailable)
    }
    val unsupported = kinds - receiver.acceptedKinds
    if (unsupported.isEmpty()) {
        return PasteCompatibilityAssessment(PasteCompatibilityStatus.COMPATIBLE, kinds, emptySet(), plainAvailable)
    }
    val status =
        if (PasteContentKind.TEXT in receiver.acceptedKinds && plainAvailable) {
            PasteCompatibilityStatus.CONFIRM_PLAIN_TEXT
        } else {
            PasteCompatibilityStatus.NO_COMPATIBLE_ALTERNATIVE
        }
    return PasteCompatibilityAssessment(status, kinds, unsupported, plainAvailable)
}
