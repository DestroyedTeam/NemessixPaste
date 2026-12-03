package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.core.nativecore.ImXmlDialect
import com.destroyedteam.nemessixpaste.platform.windows.api.Kernel32
import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.sun.jna.WString
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.datatransfer.Transferable
import java.nio.charset.Charset

object WindowClipboard {

    private const val CF_HTML_NAME = ClipboardFormats.HTML_FORMAT_NAME

    private val logger = KotlinLogging.logger {}

    private val user32 = User32.INSTANCE
    private val kernel32 = Kernel32.INSTANCE

    /** Read the private nonce without keeping the native clipboard open during focus/input. */
    fun ownsPublication(expectedNonce: ByteArray?): Boolean {
        if (expectedNonce == null) return false
        val format = user32.RegisterClipboardFormatW(WString(WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT))
        if (format == 0 || !user32.OpenClipboard(null)) return false
        return try {
            matchesClipboardOwnershipNonce(expectedNonce, readClipboardData(format))
        } finally {
            user32.CloseClipboard()
        }
    }

    /** Captures text, lossless PNG, and Windows IM RichEdit formats before AWT normalization. */
    fun withFidelitySnapshot(delegate: Transferable): Transferable {
        if (!user32.OpenClipboard(null)) {
            logger.warn { "Failed to open clipboard for fidelity snapshot; using AWT data" }
            return delegate
        }

        val rawFormats =
            try {
                // Never snapshot PNG when CF_HDROP is present so file thumbnails/icons are not
                // mistaken for standalone clipboard images.
                val hasFileDrop = user32.IsClipboardFormatAvailable(ClipboardFormats.CF_HDROP)
                val imRichEdit = readImRichEdit()
                WindowsClipboardRawFormats(
                    unicodeText = readUnicodeText(),
                    cfHtml = readCfHtml(),
                    pngBytes = if (hasFileDrop) null else readPng(),
                    imRichEditBytes = imRichEdit?.second,
                    imRichEditDialect = imRichEdit?.first,
                )
            } finally {
                user32.CloseClipboard()
            }

        return if (rawFormats.isEmpty()) {
            delegate
        } else {
            WindowsFidelityTransferable(delegate, rawFormats)
        }
    }

    /**
     * Replaces AWT's normalized native text formats without emptying the clipboard.
     *
     * OpenJDK's Windows text bridge rewrites line endings. For CF_HTML that also shifts the byte
     * offsets calculated inside the envelope. A native overlay after AWT publishes the remaining
     * flavors preserves exact content; failure leaves AWT's representation available.
     */
    fun supplementFidelityFormats(
        expectedSequenceNumber: Int,
        expectedOwnershipNonce: ByteArray,
        unicodeText: String?,
        html: String?,
        ansiText: String?,
        pngBytes: ByteArray? = null,
        imRichEdit: WindowsImRichEditPayload? = null,
    ) {
        val validPngBytes = pngBytes?.takeIf(::isValidPngPayload)
        val validImRichEdit =
            imRichEdit?.takeIf {
                it.bytes.isNotEmpty() &&
                    it.bytes.size <= WINDOWS_MAX_IM_RICHEDIT_BYTES
            }
        if (unicodeText == null &&
            html == null &&
            ansiText == null &&
            validPngBytes == null &&
            validImRichEdit == null
        ) {
            return
        }

        val ownershipFormat = user32.RegisterClipboardFormatW(WString(WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT))
        if (ownershipFormat == 0) {
            logger.error { "Failed to register clipboard ownership format; skipping native overlay" }
            return
        }
        val htmlFormat = html?.let { user32.RegisterClipboardFormatW(WString(CF_HTML_NAME)) }
        if (html != null && htmlFormat == 0) {
            logger.error { "Failed to register $CF_HTML_NAME clipboard format" }
        }
        val pngFormat =
            validPngBytes?.let {
                user32.RegisterClipboardFormatW(
                    WString(WINDOWS_PNG_CLIPBOARD_FORMAT_NAME),
                )
            }
        if (validPngBytes != null && pngFormat == 0) {
            logger.error { "Failed to register $WINDOWS_PNG_CLIPBOARD_FORMAT_NAME clipboard format" }
        }
        val imFormat =
            validImRichEdit?.let {
                user32.RegisterClipboardFormatW(WString(it.formatName))
            }
        if (validImRichEdit != null && imFormat == 0) {
            logger.error { "Failed to register ${validImRichEdit.formatName} clipboard format" }
        }
        if (!user32.OpenClipboard(null)) {
            logger.error { "Failed to open clipboard to supplement fidelity formats" }
            return
        }

        try {
            // Capture before GetClipboardData: delayed rendering of the nonce may itself advance
            // the clipboard sequence even though ownership has not changed.
            val actualSequenceNumber = user32.GetClipboardSequenceNumber()
            val actualOwnershipNonce = readClipboardData(ownershipFormat)
            if (!isExpectedClipboardWrite(
                    expectedSequence = expectedSequenceNumber,
                    actualSequence = actualSequenceNumber,
                    expectedNonce = expectedOwnershipNonce,
                    actualNonce = actualOwnershipNonce,
                )
            ) {
                logger.warn {
                    "Clipboard ownership changed before fidelity formats could be supplemented; " +
                        "skipping overlay (expectedSequence=$expectedSequenceNumber, " +
                        "actualSequence=$actualSequenceNumber, ownershipNonceMatched=" +
                        "${matchesClipboardOwnershipNonce(expectedOwnershipNonce, actualOwnershipNonce)})"
                }
                return
            }
            // Ownership is proven before the first SetClipboardData call. OpenClipboard keeps
            // competing writers out until CloseClipboard; our own format writes may advance the
            // sequence, so rechecking it after the overlay starts would reject our transaction.
            unicodeText?.let { text ->
                if (!addClipboardData(ClipboardFormats.CF_UNICODETEXT, buildCfUnicodeTextClipboardPayload(text))) {
                    logger.error { "Failed to add CF_UNICODETEXT format" }
                }
            }
            if (html != null && htmlFormat != null && htmlFormat != 0) {
                if (!addClipboardData(htmlFormat, buildCfHtmlClipboardPayload(html))) {
                    logger.error { "Failed to add $CF_HTML_NAME format" }
                }
            }
            if (validPngBytes != null && pngFormat != null && pngFormat != 0) {
                if (!addClipboardData(pngFormat, validPngBytes)) {
                    logger.error { "Failed to add $WINDOWS_PNG_CLIPBOARD_FORMAT_NAME format" }
                }
            }
            if (validImRichEdit != null && imFormat != null && imFormat != 0) {
                if (!addClipboardData(imFormat, validImRichEdit.bytes)) {
                    logger.error { "Failed to add ${validImRichEdit.formatName} format" }
                }
            }
            ansiText?.let { text ->
                // Overwrite CF_TEXT while the same clipboard sequence remains
                // exclusively open, so legacy compatibility cannot mix owners.
                if (addAnsiText(text)) {
                    logger.info { "Successfully supplemented CF_TEXT format" }
                    addLocale()
                } else {
                    logger.error { "Failed to add CF_TEXT format" }
                }
            }
        } finally {
            user32.CloseClipboard()
        }
    }

    /**
     * Add ANSI text format
     */
    private fun addAnsiText(text: String): Boolean =
        runCatching {
            // Get system code page
            val codePage = kernel32.GetACP()
            val charsetName = getCharsetForCodePage(codePage)

            logger.info { "Using code page: $codePage ($charsetName)" }

            // Encode using system code page, add null terminator.
            addClipboardData(
                ClipboardFormats.CF_TEXT,
                "$text\u0000".toByteArray(Charset.forName(charsetName)),
            )
        }.getOrElse { e ->
            logger.error(e) { "Error adding CF_TEXT format" }
            false
        }

    /** Sets one format without emptying or otherwise changing the clipboard. */
    private fun addClipboardData(
        format: Int,
        data: ByteArray,
    ): Boolean {
        val hGlobal =
            kernel32.GlobalAlloc(
                GlobalMemoryFlags.GMEM_MOVEABLE or GlobalMemoryFlags.GMEM_SHARE,
                data.size,
            ) ?: run {
                logger.error { "Memory allocation failed for clipboard format $format" }
                return false
            }

        val ptr = kernel32.GlobalLock(hGlobal)
        if (ptr == null) {
            kernel32.GlobalFree(hGlobal)
            logger.error { "Memory lock failed for clipboard format $format" }
            return false
        }

        ptr.write(0, data, 0, data.size)
        kernel32.GlobalUnlock(hGlobal)

        // The system owns the allocation after a successful SetClipboardData call.
        val result = user32.SetClipboardData(format, hGlobal)
        if (result == null) {
            kernel32.GlobalFree(hGlobal)
        }
        return result != null
    }

    private fun readUnicodeText(): String? {
        if (!user32.IsClipboardFormatAvailable(ClipboardFormats.CF_UNICODETEXT)) return null
        return readClipboardData(ClipboardFormats.CF_UNICODETEXT)?.let(::decodeCfUnicodeTextClipboardPayload)
    }

    private fun readCfHtml(): String? {
        val htmlFormat = user32.RegisterClipboardFormatW(WString(CF_HTML_NAME))
        if (htmlFormat == 0 || !user32.IsClipboardFormatAvailable(htmlFormat)) return null
        return readClipboardData(htmlFormat)?.let(::decodeCfHtmlClipboardPayload)
    }

    private fun readPng(): ByteArray? {
        val pngFormat = user32.RegisterClipboardFormatW(WString(WINDOWS_PNG_CLIPBOARD_FORMAT_NAME))
        if (pngFormat == 0 || !user32.IsClipboardFormatAvailable(pngFormat)) return null
        return readClipboardData(pngFormat, WINDOWS_MAX_NATIVE_PNG_BYTES)?.takeIf(::isValidPngPayload)
    }

    private fun readImRichEdit(): Pair<ImXmlDialect, ByteArray>? {
        val weChatFormat = user32.RegisterClipboardFormatW(WString(ClipboardFormats.WECHAT_RICHEDIT_FORMAT_NAME))
        if (weChatFormat != 0 && user32.IsClipboardFormatAvailable(weChatFormat)) {
            readClipboardData(weChatFormat, WINDOWS_MAX_IM_RICHEDIT_BYTES)
                ?.takeIf { it.isNotEmpty() }
                ?.let { return ImXmlDialect.WE_CHAT to it }
        }
        val qqFormat = user32.RegisterClipboardFormatW(WString(ClipboardFormats.QQ_UNICODE_RICHEDIT_FORMAT_NAME))
        if (qqFormat != 0 && user32.IsClipboardFormatAvailable(qqFormat)) {
            readClipboardData(qqFormat, WINDOWS_MAX_IM_RICHEDIT_BYTES)
                ?.takeIf { it.isNotEmpty() }
                ?.let { return ImXmlDialect.QQ to it }
        }
        return null
    }

    private fun readClipboardData(
        format: Int,
        maxBytes: Int = Int.MAX_VALUE,
    ): ByteArray? {
        val handle = user32.GetClipboardData(format) ?: return null
        val size = kernel32.GlobalSize(handle)
        if (size <= 0 || size > maxBytes) return null

        val ptr = kernel32.GlobalLock(handle) ?: return null
        return try {
            ptr.getByteArray(0, size)
        } finally {
            kernel32.GlobalUnlock(handle)
        }
    }

    /**
     * Add locale information (optional)
     */
    private fun addLocale() {
        runCatching {
            // Check if locale information already exists
            if (user32.IsClipboardFormatAvailable(ClipboardFormats.CF_LOCALE)) {
                return
            }

            // Get current locale ID
            val lcid = kernel32.GetUserDefaultLCID()
            val lcidValue = lcid.toInt()

            // Allocate memory to store LCID (4 bytes)
            val hGlobal =
                kernel32.GlobalAlloc(
                    GlobalMemoryFlags.GMEM_MOVEABLE or GlobalMemoryFlags.GMEM_SHARE,
                    4,
                )

            if (hGlobal == null) return

            val ptr = kernel32.GlobalLock(hGlobal)
            if (ptr == null) {
                kernel32.GlobalFree(hGlobal)
                return
            }

            ptr.setInt(0, lcidValue)
            kernel32.GlobalUnlock(hGlobal)

            val result = user32.SetClipboardData(ClipboardFormats.CF_LOCALE, hGlobal)
            if (result == null) {
                kernel32.GlobalFree(hGlobal)
            } else {
                logger.info { "Added locale information: $lcidValue (0x${lcidValue.toString(16)})" }
            }
        }
    }

    /**
     * Get charset name based on code page
     */
    private fun getCharsetForCodePage(codePage: Int): String =
        when (codePage) {
            936 -> "GBK" // Simplified Chinese
            950 -> "Big5" // Traditional Chinese
            932 -> "Shift_JIS" // Japanese
            949 -> "EUC-KR" // Korean
            1252 -> "Windows-1252" // Western European
            65001 -> "UTF-8" // UTF-8
            else -> {
                // Try using Cp + code page number
                runCatching {
                    val cpName = "cp$codePage"
                    // Test if this encoding is supported
                    "test".toByteArray(Charset.forName(cpName))
                    cpName
                }.getOrElse {
                    "GBK" // Default to GBK
                }
            }
        }
}
