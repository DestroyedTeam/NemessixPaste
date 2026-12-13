package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeContentSummary
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.ImRichDocument
import com.destroyedteam.nemessixpaste.core.nativecore.ImRichElement
import com.destroyedteam.nemessixpaste.core.nativecore.ImXmlDialect
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.PasteDeliveryMode
import com.destroyedteam.nemessixpaste.core.nativecore.PastePlanRequest
import com.destroyedteam.nemessixpaste.core.nativecore.PasteProfile
import com.destroyedteam.nemessixpaste.core.nativecore.TargetAppFamily
import com.destroyedteam.nemessixpaste.core.nativecore.TargetOs
import com.destroyedteam.nemessixpaste.paste.DesktopWriteTransferable
import com.destroyedteam.nemessixpaste.paste.LocalOnlyFlavor
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.windows.html.HTMLCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.Reader
import java.io.StringReader
import java.nio.charset.Charset
import java.security.MessageDigest
import java.security.SecureRandom

internal const val WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT =
    "NemessixPaste Clipboard Owner Nonce v1"

internal const val WINDOWS_PNG_CLIPBOARD_FORMAT_NAME = ClipboardFormats.PNG_FORMAT_NAME

internal const val WINDOWS_MAX_NATIVE_PNG_BYTES = 64 * 1024 * 1024

internal const val WINDOWS_MAX_IM_RICHEDIT_BYTES = 16 * 1024 * 1024

internal const val WINDOWS_CLIPBOARD_OWNER_NONCE_SIZE = 32

internal val windowsNativePngFlavor =
    DataFlavor("image/png;class=java.io.InputStream", "image/png")

internal val windowsImRichEditFlavor =
    DataFlavor(
        "application/x-nemessixpaste-im-richedit+xml;class=java.io.InputStream",
        "NemessixPaste Windows IM RichEdit XML",
    )

private val PNG_SIGNATURE =
    byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )

private val compositeMetadataJson =
    Json {
        ignoreUnknownKeys = true
    }

private val IMAGE_FILE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

internal fun isValidPngPayload(bytes: ByteArray?): Boolean =
    bytes != null &&
        bytes.size in PNG_SIGNATURE.size..WINDOWS_MAX_NATIVE_PNG_BYTES &&
        PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] }

internal val windowsClipboardOwnerNonceFlavor =
    DataFlavor(
        "application/x-nemessixpaste-clipboard-owner-nonce;class=java.io.InputStream",
        "NemessixPaste clipboard owner nonce",
    )

private val ownerNonceRandom = SecureRandom()

/**
 * Adds a private nonce to the same AWT Transferable that carries the visible clipboard payload.
 *
 * Mapping the flavor to an explicit registered-format name lets the native overlay read it back
 * without relying on JDK-generated native names. The returned nonce is a separate array so code
 * outside the Transferable cannot mutate the published proof accidentally.
 */
internal fun tagWindowsClipboardWrite(transferable: DesktopWriteTransferable): ByteArray {
    val flavorMap = SystemFlavorMap.getDefaultFlavorMap() as SystemFlavorMap
    flavorMap.setNativesForFlavor(
        windowsClipboardOwnerNonceFlavor,
        arrayOf(WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT),
    )
    flavorMap.setFlavorsForNative(
        WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT,
        arrayOf(windowsClipboardOwnerNonceFlavor),
    )

    val expectedNonce = ByteArray(WINDOWS_CLIPBOARD_OWNER_NONCE_SIZE)
    ownerNonceRandom.nextBytes(expectedNonce)
    val publishedNonce = expectedNonce.copyOf()
    transferable.putPrivateTransferData(windowsClipboardOwnerNonceFlavor) {
        // OpenJDK DataTransferer passes arbitrary non-text InputStreams through as raw bytes.
        // Return a fresh stream in case AWT asks for delayed rendering more than once.
        ByteArrayInputStream(publishedNonce.copyOf())
    }
    return expectedNonce
}

/** Both the sequence and the unguessable transaction nonce must still identify our AWT write. */
internal fun isExpectedClipboardWrite(
    expectedSequence: Int,
    actualSequence: Int,
    expectedNonce: ByteArray,
    actualNonce: ByteArray?,
): Boolean =
    expectedSequence != 0 &&
        actualSequence == expectedSequence &&
        matchesClipboardOwnershipNonce(expectedNonce, actualNonce)

internal fun matchesClipboardOwnershipNonce(
    expectedNonce: ByteArray,
    actualNonce: ByteArray?,
): Boolean =
    expectedNonce.size == WINDOWS_CLIPBOARD_OWNER_NONCE_SIZE &&
        actualNonce?.size == WINDOWS_CLIPBOARD_OWNER_NONCE_SIZE &&
        MessageDigest.isEqual(expectedNonce, actualNonce)

/**
 * Builds the native `HTML Format` payload without involving AWT's text normalization.
 *
 * If [html] is already wrapped in a `CF_HTML` transport envelope (e.g. projected by
 * [com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer] on Windows), emit its
 * UTF-8 bytes + NUL directly instead of double-wrapping `Version:0.9`.
 */
internal fun buildCfHtmlClipboardPayload(html: String): ByteArray {
    val trimmed = html.removeSuffix("\u0000")
    return if (isCfHtmlEnvelope(trimmed)) {
        trimmed.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
    } else {
        HTMLCodec.convertToHTMLFormat(trimmed) + byteArrayOf(0)
    }
}

private fun isCfHtmlEnvelope(html: String): Boolean =
    html.startsWith("Version:", ignoreCase = true) &&
        html.contains("StartHTML:", ignoreCase = true) &&
        html.contains("EndHTML:", ignoreCase = true)

/** Builds native CF_UNICODETEXT while retaining the model's exact line endings and whitespace. */
internal fun buildCfUnicodeTextClipboardPayload(text: String): ByteArray =
    text.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)

/** Decodes CF_UNICODETEXT up to its aligned two-byte transport terminator. */
internal fun decodeCfUnicodeTextClipboardPayload(bytes: ByteArray): String? {
    if (bytes.size < 2) return null

    var end = bytes.size - (bytes.size % 2)
    for (index in 0 until bytes.size - 1 step 2) {
        if (bytes[index] == 0.toByte() && bytes[index + 1] == 0.toByte()) {
            end = index
            break
        }
    }
    return bytes.copyOfRange(0, end).toString(Charsets.UTF_16LE)
}

/** Decodes UTF-8 CF_HTML up to the native one-byte transport terminator. */
internal fun decodeCfHtmlClipboardPayload(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return null
    val terminator = bytes.indexOf(0)
    val end = if (terminator >= 0) terminator else bytes.size
    return bytes.copyOfRange(0, end).toString(Charsets.UTF_8)
}

/**
 * Native Windows IM RichEdit XML payload (`WeChat_RichEdit_Format` or `QQ_Unicode_RichEdit_Format`).
 */
class WindowsImRichEditPayload(
    val formatName: String,
    val dialect: ImXmlDialect,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WindowsImRichEditPayload) return false
        return formatName == other.formatName &&
            dialect == other.dialect &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = formatName.hashCode()
        result = 31 * result + dialect.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

internal fun windowsImRichEditFormatName(dialect: ImXmlDialect): String =
    when (dialect) {
        ImXmlDialect.WE_CHAT -> ClipboardFormats.WECHAT_RICHEDIT_FORMAT_NAME
        ImXmlDialect.QQ -> ClipboardFormats.QQ_UNICODE_RICHEDIT_FORMAT_NAME
    }

/**
 * Encodes XML generated by [NemessixCoreBridge.emitImRichEditXml] into the wire format expected
 * by Windows WeChat (UTF-8 + NUL) or QQ (`QQ_Unicode_RichEdit_Format`, UTF-16LE + NUL).
 */
internal fun buildImRichEditClipboardPayload(
    dialect: ImXmlDialect,
    xml: String,
): WindowsImRichEditPayload {
    val cleanXml = xml.removeSuffix("\u0000")
    val bytes =
        when (dialect) {
            ImXmlDialect.WE_CHAT -> cleanXml.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
            ImXmlDialect.QQ -> cleanXml.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)
        }
    return WindowsImRichEditPayload(
        formatName = windowsImRichEditFormatName(dialect),
        dialect = dialect,
        bytes = bytes,
    )
}

internal data class WindowsImRichEditCaptureProjection(
    val document: ImRichDocument,
    val fallbackPlainText: String?,
    val synthesizedCfHtml: String?,
)

/**
 * Delegates Windows `WeChat_RichEdit_Format` / `QQ_Unicode_RichEdit_Format` parsing to the
 * shared Rust core (`NemessixCoreBridge.parseImRichEdit`) and builds a clean `CF_HTML` + plain
 * text projection so `DesktopHtmlTypePlugin` automatically hydrates volatile IM local images
 * into durable assets at capture time.
 */
internal fun projectImRichEditForCapture(
    rawBytes: ByteArray,
    parser: (ByteArray) -> Result<ImRichDocument> = NemessixCoreBridge::parseImRichEdit,
): WindowsImRichEditCaptureProjection? {
    if (rawBytes.isEmpty() || rawBytes.size > WINDOWS_MAX_IM_RICHEDIT_BYTES) return null
    val doc = parser(rawBytes).getOrNull() ?: return null
    if (doc.elements.isEmpty()) return null

    val plainBuilder = StringBuilder()
    val htmlBody = StringBuilder()
    var hasSafeImage = false

    for (element in doc.elements) {
        when (element) {
            is ImRichElement.Text -> {
                plainBuilder.append(element.text)
                htmlBody.append("<span>").append(escapeHtmlText(element.text)).append("</span>")
            }
            is ImRichElement.Emoji -> {
                plainBuilder.append(element.shortcut)
                htmlBody.append("<span>").append(escapeHtmlText(element.shortcut)).append("</span>")
            }
            is ImRichElement.Mention -> {
                plainBuilder.append(element.display)
                htmlBody.append("<span>").append(escapeHtmlText(element.display)).append("</span>")
            }
            is ImRichElement.Image -> {
                val rawPath = element.filePath.trim()
                if (rawPath.isNotEmpty() && !isWindowsUncPath(rawPath)) {
                    hasSafeImage = true
                    val uri = toLocalFileUri(rawPath)
                    htmlBody
                        .append("<img src=\"")
                        .append(escapeHtmlAttr(uri))
                        .append("\"/>")
                }
            }
        }
    }

    val fallbackPlain = plainBuilder.toString().takeIf { it.isNotEmpty() }
    val synthesizedCfHtml =
        if (hasSafeImage) {
            val html = "<html><body><!--StartFragment-->$htmlBody<!--EndFragment--></body></html>"
            String(HTMLCodec.convertToHTMLFormat(html), Charsets.UTF_8)
        } else {
            null
        }
    return WindowsImRichEditCaptureProjection(
        document = doc,
        fallbackPlainText = fallbackPlain,
        synthesizedCfHtml = synthesizedCfHtml,
    )
}

private val LOCAL_FILE_URI_AUTHORITIES = setOf("localhost", "127.0.0.1", "[::1]")

/**
 * Pure-string predicate blocking Windows UNC, NT UNC, and non-localhost `file:` network paths.
 *
 * Performs **zero** filesystem or network I/O so untrusted clipboard paths cannot trigger
 * outbound SMB / WebDAV / NTLM authentication handshakes.
 */
fun isBlockedWindowsNetworkPath(rawPath: String): Boolean {
    val trimmed = rawPath.trim()
    if (trimmed.isEmpty()) return false

    if (trimmed.startsWith("file:", ignoreCase = true)) {
        return isBlockedFileUri(trimmed.substring(5))
    }

    if (isNtUncPrefix(trimmed)) return true
    if (isExtendedLocalDrivePath(trimmed)) return false
    if (startsWithDoubleSeparator(trimmed)) return true

    return false
}

internal fun isWindowsUncPath(path: String): Boolean = isBlockedWindowsNetworkPath(path)

private fun isBlockedFileUri(afterScheme: String): Boolean {
    if (afterScheme.isEmpty()) return false
    val decoded = decodePercentSlashes(afterScheme)

    if (startsWithDoubleSeparator(decoded)) {
        val afterTwoSlashes = decoded.substring(2)
        if (afterTwoSlashes.isEmpty()) return false

        // Three or more slashes (empty authority): file:///C:/... is local, whereas
        // file:////host/share or file://\\host\share is a UNC URI.
        if (isSlash(afterTwoSlashes[0])) {
            val withoutLeadingSlash = afterTwoSlashes.substring(1)
            if (isExtendedLocalDrivePath(withoutLeadingSlash)) {
                return false
            }
            if (withoutLeadingSlash.isNotEmpty() && isSlash(withoutLeadingSlash[0])) {
                return true
            }
            return isNtUncPrefix(afterTwoSlashes) || isNtUncPrefix(withoutLeadingSlash)
        }

        val authorityEnd =
            afterTwoSlashes.indexOfFirst { ch ->
                isSlash(ch) || ch == '?' || ch == '#'
            }
        val authority =
            if (authorityEnd >= 0) {
                afterTwoSlashes.substring(0, authorityEnd)
            } else {
                afterTwoSlashes
            }
        if (authority.lowercase() !in LOCAL_FILE_URI_AUTHORITIES) {
            return true
        }

        val remainingPath = if (authorityEnd >= 0) afterTwoSlashes.substring(authorityEnd) else ""
        if (remainingPath.isEmpty()) return false
        if (startsWithDoubleSeparator(remainingPath)) return true
        if (isSlash(remainingPath[0])) {
            val stripped = remainingPath.substring(1)
            if (isNtUncPrefix(remainingPath) || isNtUncPrefix(stripped)) return true
            if (startsWithDoubleSeparator(stripped) && !isExtendedLocalDrivePath(stripped)) {
                return true
            }
        }
        return false
    }

    if (isNtUncPrefix(decoded)) return true
    if (isSlash(decoded[0])) {
        val stripped = decoded.substring(1)
        if (isNtUncPrefix(stripped)) return true
        if (startsWithDoubleSeparator(stripped) && !isExtendedLocalDrivePath(stripped)) {
            return true
        }
    }
    return false
}

private fun decodePercentSlashes(input: String): String {
    if ('%' !in input) return input
    return input
        .replace("%5C", "\\", ignoreCase = true)
        .replace("%2F", "/", ignoreCase = true)
}

private fun isNtUncPrefix(value: String): Boolean =
    value.length >= 7 &&
        isSlash(value[0]) &&
        value[1] == '?' &&
        value[2] == '?' &&
        isSlash(value[3]) &&
        value.regionMatches(4, "UNC", 0, 3, ignoreCase = true) &&
        (value.length == 7 || isSlash(value[7]))

private fun isExtendedLocalDrivePath(value: String): Boolean =
    value.length >= 6 &&
        value[0] == '\\' &&
        value[1] == '\\' &&
        (value[2] == '?' || value[2] == '.') &&
        isSlash(value[3]) &&
        isAsciiDriveLetter(value[4]) &&
        value[5] == ':' &&
        (value.length == 6 || isSlash(value[6]))

private fun startsWithDoubleSeparator(value: String): Boolean =
    value.length >= 2 && isSlash(value[0]) && isSlash(value[1])

private fun isSlash(ch: Char): Boolean = ch == '\\' || ch == '/'

private fun isAsciiDriveLetter(ch: Char): Boolean = ch in 'A'..'Z' || ch in 'a'..'z'

/**
 * Filters blocked Windows network/UNC entries out of [DataFlavor.javaFileListFlavor] at capture
 * time without touching the filesystem, preventing SMB / WebDAV probing in downstream consumers.
 *
 * Returns `null` when the transferable only carried blocked file-list entries and no other flavors
 * remain after filtering.
 */
internal fun sanitizeWindowsCapturedTransferable(
    delegate: Transferable,
    onBlockedPaths: ((Int) -> Unit)? = null,
): Transferable? {
    if (!delegate.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
        return delegate
    }
    val rawData =
        runCatching {
            delegate.getTransferData(DataFlavor.javaFileListFlavor)
        }.getOrNull() as? List<*>
            ?: return delegate

    val rawFiles = rawData.filterIsInstance<File>()
    if (rawFiles.isEmpty()) {
        return delegate
    }
    val safeFiles = rawFiles.filterNot { isBlockedWindowsNetworkPath(it.path) }
    val blockedCount = rawFiles.size - safeFiles.size
    if (blockedCount == 0) {
        return delegate
    }

    onBlockedPaths?.invoke(blockedCount)

    if (safeFiles.isEmpty()) {
        val remainingFlavors =
            delegate.transferDataFlavors
                .filterNot { it == DataFlavor.javaFileListFlavor }
                .toTypedArray()
        if (remainingFlavors.isEmpty()) {
            return null
        }
        return WindowsFilteredFileListTransferable(
            delegate = delegate,
            filteredFiles = null,
            exposedFlavors = remainingFlavors,
        )
    }

    return WindowsFilteredFileListTransferable(
        delegate = delegate,
        filteredFiles = safeFiles,
        exposedFlavors = delegate.transferDataFlavors.copyOf(),
    )
}

internal fun emptyWindowsCapturedTransferable(): Transferable = EmptyWindowsCapturedTransferable

private object EmptyWindowsCapturedTransferable : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = emptyArray()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = false

    override fun getTransferData(flavor: DataFlavor?): Any = throw UnsupportedFlavorException(flavor)
}

private class WindowsFilteredFileListTransferable(
    private val delegate: Transferable,
    private val filteredFiles: List<File>?,
    private val exposedFlavors: Array<DataFlavor>,
) : Transferable {

    override fun getTransferDataFlavors(): Array<DataFlavor> = exposedFlavors.copyOf()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean =
        when {
            flavor == DataFlavor.javaFileListFlavor -> filteredFiles != null
            else ->
                flavor != null &&
                    exposedFlavors.any { it == flavor } &&
                    delegate.isDataFlavorSupported(flavor)
        }

    override fun getTransferData(flavor: DataFlavor?): Any {
        if (flavor == DataFlavor.javaFileListFlavor) {
            return filteredFiles?.toList() ?: throw UnsupportedFlavorException(flavor)
        }
        if (flavor == null || !isDataFlavorSupported(flavor)) {
            throw UnsupportedFlavorException(flavor)
        }
        return delegate.getTransferData(flavor)
    }
}

private fun toLocalFileUri(rawPath: String): String {
    if (rawPath.startsWith("file:", ignoreCase = true)) return rawPath
    val normalized = rawPath.replace('\\', '/')
    val prefixed = if (normalized.startsWith("/")) normalized else "/$normalized"
    val encoded =
        buildString(prefixed.length) {
            for (ch in prefixed) {
                when (ch) {
                    ' ' -> append("%20")
                    '#' -> append("%23")
                    '%' -> append("%25")
                    '?' -> append("%3F")
                    else -> append(ch)
                }
            }
        }
    return "file://$encoded"
}

private fun escapeHtmlText(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\n' -> append("<br/>")
                '\r' -> Unit
                else -> append(ch)
            }
        }
    }

private fun escapeHtmlAttr(value: String): String =
    value
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

internal class WindowsClipboardRawFormats(
    val unicodeText: String?,
    val cfHtml: String?,
    val pngBytes: ByteArray? = null,
    val imRichEditBytes: ByteArray? = null,
    val imRichEditDialect: ImXmlDialect? = null,
) {
    fun isEmpty(): Boolean =
        unicodeText == null &&
            cfHtml == null &&
            pngBytes == null &&
            imRichEditBytes == null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WindowsClipboardRawFormats) return false
        return unicodeText == other.unicodeText &&
            cfHtml == other.cfHtml &&
            pngBytes.contentEquals(other.pngBytes) &&
            imRichEditBytes.contentEquals(other.imRichEditBytes) &&
            imRichEditDialect == other.imRichEditDialect
    }

    override fun hashCode(): Int {
        var result = unicodeText?.hashCode() ?: 0
        result = 31 * result + (cfHtml?.hashCode() ?: 0)
        result = 31 * result + (pngBytes?.contentHashCode() ?: 0)
        result = 31 * result + (imRichEditBytes?.contentHashCode() ?: 0)
        result = 31 * result + (imRichEditDialect?.hashCode() ?: 0)
        return result
    }
}

/**
 * Overlays AWT's normalized text and lossy DIB image representations with raw bytes captured
 * from the same native clipboard sequence. Always prefers `CF_UNICODETEXT` over `CF_TEXT` across
 * all `text/plain` flavor representations, and projects Windows IM RichEdit XML (`WeChat` / `QQ`)
 * through [NemessixCoreBridge.parseImRichEdit] when present.
 */
internal class WindowsFidelityTransferable(
    private val delegate: Transferable,
    private val rawFormats: WindowsClipboardRawFormats,
    imParser: (ByteArray) -> Result<ImRichDocument> = NemessixCoreBridge::parseImRichEdit,
) : Transferable {

    private val imProjection: WindowsImRichEditCaptureProjection? =
        rawFormats.imRichEditBytes?.let { projectImRichEditForCapture(it, imParser) }

    // Always prefer native CF_UNICODETEXT; fall back to IM XML plain text only when absent.
    private val effectiveUnicodeText: String? =
        rawFormats.unicodeText ?: imProjection?.fallbackPlainText

    private val effectiveCfHtml: String? =
        rawFormats.cfHtml ?: imProjection?.synthesizedCfHtml

    private val dataFlavors: Array<DataFlavor> =
        buildList {
            delegate.transferDataFlavors.forEach { flavor ->
                // When lossless native PNG bytes are captured, do not also expose AWT's
                // lossy CF_DIB image flavor (which flattens alpha and may be DPI-scaled).
                if (rawFormats.pngBytes != null && flavor.primaryType == "image") return@forEach
                add(flavor)
            }
            if (effectiveUnicodeText != null && none { it == DataFlavor.stringFlavor }) {
                add(DataFlavor.stringFlavor)
            }
            if (effectiveCfHtml != null && none(::isStringHtmlFlavor)) {
                add(DataFlavor.selectionHtmlFlavor)
            }
            if (rawFormats.pngBytes != null) {
                add(windowsNativePngFlavor)
            }
            if (rawFormats.imRichEditBytes != null) {
                add(windowsImRichEditFlavor)
            }
        }.toTypedArray()

    override fun getTransferDataFlavors(): Array<DataFlavor> = dataFlavors.copyOf()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean =
        when {
            flavor == windowsImRichEditFlavor && rawFormats.imRichEditBytes != null -> true
            flavor == windowsNativePngFlavor && rawFormats.pngBytes != null -> true
            flavor != null && flavor.primaryType == "image" && rawFormats.pngBytes != null -> false
            flavor != null && isPlainTextFlavor(flavor) && effectiveUnicodeText != null -> true
            flavor != null && isStringHtmlFlavor(flavor) && effectiveCfHtml != null -> true
            else -> delegate.isDataFlavorSupported(flavor)
        }

    override fun getTransferData(flavor: DataFlavor?): Any =
        when {
            flavor == windowsImRichEditFlavor && rawFormats.imRichEditBytes != null ->
                ByteArrayInputStream(rawFormats.imRichEditBytes.copyOf())
            flavor == windowsNativePngFlavor && rawFormats.pngBytes != null ->
                ByteArrayInputStream(rawFormats.pngBytes.copyOf())
            flavor != null && isPlainTextFlavor(flavor) && effectiveUnicodeText != null ->
                providePlainTextForFlavor(flavor, effectiveUnicodeText)
            flavor != null && isStringHtmlFlavor(flavor) && effectiveCfHtml != null ->
                effectiveCfHtml
            else -> delegate.getTransferData(flavor)
        }

    private fun isPlainTextFlavor(flavor: DataFlavor): Boolean {
        if (flavor == DataFlavor.stringFlavor) return true
        if (!flavor.isMimeTypeEqual("text/plain")) return false
        return flavor.representationClass == String::class.java ||
            Reader::class.java.isAssignableFrom(flavor.representationClass) ||
            InputStream::class.java.isAssignableFrom(flavor.representationClass)
    }

    private fun providePlainTextForFlavor(
        flavor: DataFlavor,
        text: String,
    ): Any =
        when {
            flavor == DataFlavor.stringFlavor || flavor.representationClass == String::class.java -> text
            Reader::class.java.isAssignableFrom(flavor.representationClass) -> StringReader(text)
            InputStream::class.java.isAssignableFrom(flavor.representationClass) -> {
                val charset =
                    flavor
                        .getParameter("charset")
                        ?.let { name -> runCatching { Charset.forName(name) }.getOrNull() }
                        ?: Charsets.UTF_8
                ByteArrayInputStream(text.toByteArray(charset))
            }
            else -> text
        }

    private fun isStringHtmlFlavor(flavor: DataFlavor): Boolean =
        flavor.representationClass == String::class.java && flavor.isMimeTypeEqual("text/html")
}

/**
 * Resolved native Win32 formats to overlay after AWT publishes a [DesktopWriteTransferable].
 *
 * Strictly mirrors the target-filtered flavors in [DesktopWriteTransferable] (`P1`–`P5`) and
 * optionally switches to a clean plain-text + native IM XML payload for Windows `P6`
 * (`NATIVE_IM_XML_ATOMIC` targeting WeChat or QQ/NTQQ).
 */
internal data class WindowsNativeWriteOverlay(
    val unicodeText: String? = null,
    val html: String? = null,
    val ansiText: String? = null,
    val pngBytes: ByteArray? = null,
    val imRichEdit: WindowsImRichEditPayload? = null,
    val stripNonTextAwtFlavorsForImAtomic: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WindowsNativeWriteOverlay) return false
        return unicodeText == other.unicodeText &&
            html == other.html &&
            ansiText == other.ansiText &&
            pngBytes.contentEquals(other.pngBytes) &&
            imRichEdit == other.imRichEdit &&
            stripNonTextAwtFlavorsForImAtomic == other.stripNonTextAwtFlavorsForImAtomic
    }

    override fun hashCode(): Int {
        var result = unicodeText?.hashCode() ?: 0
        result = 31 * result + (html?.hashCode() ?: 0)
        result = 31 * result + (ansiText?.hashCode() ?: 0)
        result = 31 * result + (pngBytes?.contentHashCode() ?: 0)
        result = 31 * result + (imRichEdit?.hashCode() ?: 0)
        result = 31 * result + stripNonTextAwtFlavorsForImAtomic.hashCode()
        return result
    }
}

internal fun resolveWindowsNativeWriteOverlayForItem(
    pasteItem: PasteItem,
    transferable: DesktopWriteTransferable,
    legacySoftwareCompatibility: Boolean,
    pngBytesResolver: (PasteItem?) -> ByteArray?,
): WindowsNativeWriteOverlay {
    val unicodeText =
        if (transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
            (pasteItem as? PasteText)?.text
                ?: (transferable.getTransferData(DataFlavor.stringFlavor) as? String)
        } else {
            null
        }
    val html = resolveOverlayHtml(pasteItem as? PasteHtml, transferable)
    val pngBytes =
        if (hasBitmapImageFlavor(transferable)) {
            pngBytesResolver(pasteItem)?.takeIf(::isValidPngPayload)
        } else {
            null
        }
    return WindowsNativeWriteOverlay(
        unicodeText = unicodeText,
        html = html,
        ansiText = unicodeText.takeIf { legacySoftwareCompatibility },
        pngBytes = pngBytes,
    )
}

internal fun resolveWindowsNativeWriteOverlayForPasteData(
    pasteData: PasteData,
    transferable: DesktopWriteTransferable,
    targetAppName: String?,
    legacySoftwareCompatibility: Boolean,
    userDataPathProvider: UserDataPathProvider,
    pngBytesResolver: (PasteItem?) -> ByteArray?,
    planPaste: (PastePlanRequest) -> Result<com.destroyedteam.nemessixpaste.core.nativecore.PastePlan> =
        NemessixCoreBridge::planPaste,
    emitImXml: (ImRichDocument) -> Result<String> = NemessixCoreBridge::emitImRichEditXml,
): WindowsNativeWriteOverlay {
    val pasteAppearItems = pasteData.getPasteAppearItems()

    // P6 Windows Native IM XML atomic path (WeChat / QQ mixed text + local images).
    if (!targetAppName.isNullOrBlank()) {
        val nativeIm =
            tryBuildNativeImAtomicOverlay(
                pasteData = pasteData,
                pasteAppearItems = pasteAppearItems,
                targetAppName = targetAppName,
                legacySoftwareCompatibility = legacySoftwareCompatibility,
                userDataPathProvider = userDataPathProvider,
                planPaste = planPaste,
                emitImXml = emitImXml,
            )
        if (nativeIm != null) {
            return nativeIm
        }
    }

    // Honor target-filtered flavors produced by DesktopTransferableProducer (P1-P5):
    // - P2 (single image -> Discord/Edge/Slack): bitmap only -> overlay PNG, NO text/HTML.
    // - P3 (file batch -> Explorer): javaFileListFlavor only -> NO PNG, NO HTML, NO text.
    // - P4/P5 (Web rich / Office): HTML + text (and RTF in AWT) -> overlay CF_HTML + CF_UNICODETEXT, NO PNG.
    val supportsString = transferable.isDataFlavorSupported(DataFlavor.stringFlavor)
    val unicodeText =
        if (supportsString) {
            (pasteAppearItems.firstOrNull { it is PasteText } as? PasteText)?.text
                ?: (transferable.getTransferData(DataFlavor.stringFlavor) as? String)
        } else {
            null
        }
    val html = resolveOverlayHtml(pasteAppearItems.firstOrNull { it is PasteHtml } as? PasteHtml, transferable)
    val pngBytes =
        if (hasBitmapImageFlavor(transferable)) {
            pngBytesResolver(pasteAppearItems.firstOrNull { it is ImagesPasteItem })
                ?.takeIf(::isValidPngPayload)
        } else {
            null
        }
    return WindowsNativeWriteOverlay(
        unicodeText = unicodeText,
        html = html,
        ansiText = unicodeText.takeIf { legacySoftwareCompatibility },
        pngBytes = pngBytes,
    )
}

internal fun buildPlainTextOnlyTransferableForImAtomic(
    plainText: String,
    sourceTransferable: DesktopWriteTransferable,
): DesktopWriteTransferable {
    val flavors = LinkedHashMap<DataFlavor, Any>()
    flavors[DataFlavor.stringFlavor] = plainText
    if (sourceTransferable.isDataFlavorSupported(LocalOnlyFlavor)) {
        flavors[LocalOnlyFlavor] = sourceTransferable.getTransferData(LocalOnlyFlavor)
    }
    return DesktopWriteTransferable(flavors)
}

private fun tryBuildNativeImAtomicOverlay(
    pasteData: PasteData,
    pasteAppearItems: List<PasteItem>,
    targetAppName: String,
    legacySoftwareCompatibility: Boolean,
    userDataPathProvider: UserDataPathProvider,
    planPaste: (PastePlanRequest) -> Result<com.destroyedteam.nemessixpaste.core.nativecore.PastePlan>,
    emitImXml: (ImRichDocument) -> Result<String>,
): WindowsNativeWriteOverlay? {
    val compositeDoc = extractStoredCompositeDocument(pasteAppearItems)
    val localFilesByName = collectLocalFilesByName(pasteData, userDataPathProvider)
    val orderedElements = buildImElementsFromPasteData(compositeDoc, pasteAppearItems, localFilesByName)
    val imageCount = orderedElements.count { it is ImRichElement.Image }
    val hasText =
        orderedElements.any {
            it is ImRichElement.Text ||
                it is ImRichElement.Emoji ||
                it is ImRichElement.Mention
        }
    val nonImageFileCount =
        compositeDoc?.blocks?.count { it is CompositeBlock.File }
            ?: localFilesByName.values.count { !isImageFile(it) }

    if (!hasText || imageCount == 0 || nonImageFileCount > 0) return null

    val summary =
        CompositeContentSummary(
            hasText = true,
            imageCount = imageCount,
            fileCount = nonImageFileCount,
            linkCount = compositeDoc?.blocks?.count { it is CompositeBlock.Link } ?: 0,
            totalBlocks = orderedElements.size,
        )
    val normalizedTargetApp =
        if (targetAppName.trim().equals("qq.exe", ignoreCase = true)) {
            "QQ"
        } else {
            targetAppName
        }
    val plan =
        planPaste(
            PastePlanRequest(
                os = TargetOs.WINDOWS,
                appName = normalizedTargetApp,
                forcePlainText = false,
                allowNativeImXml = true,
                content = summary,
            ),
        ).getOrNull() ?: return null

    if (plan.profile != PasteProfile.P6_SPLIT_OR_NATIVE_IM ||
        plan.deliveryMode != PasteDeliveryMode.NATIVE_IM_XML_ATOMIC
    ) {
        return null
    }

    val dialect =
        when (plan.targetFamily) {
            TargetAppFamily.WE_CHAT -> ImXmlDialect.WE_CHAT
            TargetAppFamily.QQ_NTQQ -> ImXmlDialect.QQ
            else -> return null
        }

    val xml = emitImXml(ImRichDocument(dialect = dialect, elements = orderedElements)).getOrNull() ?: return null
    val imPayload = buildImRichEditClipboardPayload(dialect, xml)
    val fallbackText =
        (pasteAppearItems.firstOrNull { it is PasteText } as? PasteText)?.text
            ?: orderedElements
                .mapNotNull {
                    when (it) {
                        is ImRichElement.Text -> it.text
                        is ImRichElement.Emoji -> it.shortcut
                        is ImRichElement.Mention -> it.display
                        is ImRichElement.Image -> null
                    }
                }.joinToString("\n")
                .takeIf { it.isNotEmpty() }
            ?: ""

    return WindowsNativeWriteOverlay(
        unicodeText = fallbackText,
        html = null,
        ansiText = fallbackText.takeIf { legacySoftwareCompatibility && it.isNotEmpty() },
        pngBytes = null,
        imRichEdit = imPayload,
        stripNonTextAwtFlavorsForImAtomic = true,
    )
}

private fun extractStoredCompositeDocument(pasteAppearItems: List<PasteItem>): CompositeDocument? {
    val raw =
        pasteAppearItems.firstNotNullOfOrNull { item ->
            item.extraInfo
                ?.get(CompositeClipboardService.COMPOSITE_DOCUMENT_V1)
                ?.jsonPrimitive
                ?.contentOrNull
        } ?: return null
    return runCatching { compositeMetadataJson.decodeFromString<CompositeDocument>(raw) }
        .getOrNull()
        ?.takeIf { it.blocks.isNotEmpty() }
}

private fun collectLocalFilesByName(
    pasteData: PasteData,
    userDataPathProvider: UserDataPathProvider,
): Map<String, File> {
    val result = LinkedHashMap<String, File>()
    val allItems =
        buildList {
            addAll(pasteData.getPasteAppearItems())
            addAll(pasteData.pasteCollection.pasteItems)
        }
    for (item in allItems) {
        val paths =
            when (item) {
                is ImagesPasteItem -> item.getFilePaths(userDataPathProvider)
                is PasteFiles -> item.getFilePaths(userDataPathProvider)
                else -> emptyList()
            }
        for (p in paths) {
            val file = p.toFile()
            if (file.isFile) {
                result.putIfAbsent(file.name, file)
            }
        }
    }
    return result
}

private fun buildImElementsFromPasteData(
    compositeDoc: CompositeDocument?,
    pasteAppearItems: List<PasteItem>,
    localFilesByName: Map<String, File>,
): List<ImRichElement> {
    if (compositeDoc != null) {
        val out = mutableListOf<ImRichElement>()
        for (block in compositeDoc.blocks) {
            when (block) {
                is CompositeBlock.Text ->
                    if (block.text.isNotEmpty()) out.add(ImRichElement.Text(block.text))
                is CompositeBlock.Link ->
                    if (block.url.isNotEmpty()) out.add(ImRichElement.Text(block.url))
                is CompositeBlock.Image -> {
                    val file = localFilesByName[block.fileName]
                    if (file != null && file.isFile) {
                        out.add(ImRichElement.Image(file.absolutePath))
                    }
                }
                is CompositeBlock.File -> Unit
            }
        }
        return out
    }

    val text = (pasteAppearItems.firstOrNull { it is PasteText } as? PasteText)?.text
    val imageFiles = localFilesByName.values.filter(::isImageFile)
    if (text.isNullOrBlank() || imageFiles.isEmpty()) return emptyList()
    return buildList {
        add(ImRichElement.Text(text))
        imageFiles.forEach { add(ImRichElement.Image(it.absolutePath)) }
    }
}

private fun isImageFile(file: File): Boolean = file.isFile && file.extension.lowercase() in IMAGE_FILE_EXTENSIONS

private fun hasBitmapImageFlavor(transferable: DesktopWriteTransferable): Boolean =
    transferable.isDataFlavorSupported(DataFlavor.imageFlavor) ||
        transferable.isDataFlavorSupported(windowsNativePngFlavor) ||
        transferable.isDataFlavorSupported(MacosNativeTransferable.PNG_FLAVOR)

private fun resolveOverlayHtml(
    pasteHtml: PasteHtml?,
    transferable: DesktopWriteTransferable,
): String? {
    val htmlFlavor =
        listOf(
            DataFlavor.selectionHtmlFlavor,
            DataFlavor.fragmentHtmlFlavor,
            DataFlavor.allHtmlFlavor,
        ).firstOrNull { transferable.isDataFlavorSupported(it) }
            ?: return null
    return pasteHtml?.html ?: (transferable.getTransferData(htmlFlavor) as? String)
}
