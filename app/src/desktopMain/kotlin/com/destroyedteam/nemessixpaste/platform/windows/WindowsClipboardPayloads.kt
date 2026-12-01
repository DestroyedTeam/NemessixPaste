package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.paste.DesktopWriteTransferable
import com.destroyedteam.nemessixpaste.platform.windows.html.HTMLCodec
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.SecureRandom

internal const val WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT =
    "NemessixPaste Clipboard Owner Nonce v1"

internal const val WINDOWS_PNG_CLIPBOARD_FORMAT_NAME = "PNG"

internal const val WINDOWS_MAX_NATIVE_PNG_BYTES = 64 * 1024 * 1024

internal const val WINDOWS_CLIPBOARD_OWNER_NONCE_SIZE = 32

internal val windowsNativePngFlavor =
    DataFlavor("image/png;class=java.io.InputStream", "image/png")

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

/** Builds the native `HTML Format` payload without involving AWT's text normalization. */
internal fun buildCfHtmlClipboardPayload(html: String): ByteArray = HTMLCodec.convertToHTMLFormat(html) + byteArrayOf(0)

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

internal class WindowsClipboardRawFormats(
    val unicodeText: String?,
    val cfHtml: String?,
    val pngBytes: ByteArray? = null,
) {
    fun isEmpty(): Boolean = unicodeText == null && cfHtml == null && pngBytes == null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WindowsClipboardRawFormats) return false
        return unicodeText == other.unicodeText &&
            cfHtml == other.cfHtml &&
            pngBytes.contentEquals(other.pngBytes)
    }

    override fun hashCode(): Int {
        var result = unicodeText?.hashCode() ?: 0
        result = 31 * result + (cfHtml?.hashCode() ?: 0)
        result = 31 * result + (pngBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Overlays AWT's normalized text and lossy DIB image representations with raw bytes captured
 * from the same native clipboard sequence. Unrelated flavors still delegate unchanged.
 */
internal class WindowsFidelityTransferable(
    private val delegate: Transferable,
    private val rawFormats: WindowsClipboardRawFormats,
) : Transferable {

    private val dataFlavors: Array<DataFlavor> =
        buildList {
            delegate.transferDataFlavors.forEach { flavor ->
                // When lossless native PNG bytes are captured, do not also expose AWT's
                // lossy CF_DIB image flavor (which flattens alpha and may be DPI-scaled).
                if (rawFormats.pngBytes != null && flavor.primaryType == "image") return@forEach
                add(flavor)
            }
            if (rawFormats.unicodeText != null && none { it == DataFlavor.stringFlavor }) {
                add(DataFlavor.stringFlavor)
            }
            if (rawFormats.cfHtml != null && none(::isStringHtmlFlavor)) {
                add(DataFlavor.selectionHtmlFlavor)
            }
            if (rawFormats.pngBytes != null) {
                add(windowsNativePngFlavor)
            }
        }.toTypedArray()

    override fun getTransferDataFlavors(): Array<DataFlavor> = dataFlavors.copyOf()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean =
        when {
            flavor == windowsNativePngFlavor && rawFormats.pngBytes != null -> true
            flavor != null && flavor.primaryType == "image" && rawFormats.pngBytes != null -> false
            flavor != null && isStringTextFlavor(flavor) && rawFormats.unicodeText != null -> true
            flavor != null && isStringHtmlFlavor(flavor) && rawFormats.cfHtml != null -> true
            else -> delegate.isDataFlavorSupported(flavor)
        }

    override fun getTransferData(flavor: DataFlavor?): Any =
        when {
            flavor == windowsNativePngFlavor && rawFormats.pngBytes != null ->
                ByteArrayInputStream(rawFormats.pngBytes.copyOf())
            flavor != null && isStringTextFlavor(flavor) && rawFormats.unicodeText != null -> rawFormats.unicodeText
            flavor != null && isStringHtmlFlavor(flavor) && rawFormats.cfHtml != null -> rawFormats.cfHtml
            else -> delegate.getTransferData(flavor)
        }

    private fun isStringTextFlavor(flavor: DataFlavor): Boolean =
        flavor == DataFlavor.stringFlavor ||
            (flavor.representationClass == String::class.java && flavor.isMimeTypeEqual("text/plain"))

    private fun isStringHtmlFlavor(flavor: DataFlavor): Boolean =
        flavor.representationClass == String::class.java && flavor.isMimeTypeEqual("text/html")
}
