package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.core.nativecore.ImXmlDialect
import com.destroyedteam.nemessixpaste.platform.windows.api.Kernel32
import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.sun.jna.WString
import com.sun.jna.platform.win32.BaseTSD
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.datatransfer.Transferable
import java.nio.charset.Charset
import com.sun.jna.platform.win32.Kernel32 as Win32Kernel32

object WindowClipboard {

    private const val CF_HTML_NAME = ClipboardFormats.HTML_FORMAT_NAME
    private const val MAX_MARKER_DWORD_BYTES = 64
    private const val OPEN_CLIPBOARD_MAX_ATTEMPTS = 5
    private const val OPEN_CLIPBOARD_INITIAL_BACKOFF_MS = 5L

    private val logger = KotlinLogging.logger {}

    private val user32: User32 by lazy { User32.INSTANCE }
    private val kernel32: Kernel32 by lazy { Kernel32.INSTANCE }

    private data class ClipboardWriteOutcome(
        val success: Boolean,
        val lastError: Int = 0,
    )

    /**
     * Pure exclusion evaluator for Windows privacy, password-manager, and cloud-history markers.
     */
    internal fun shouldExcludeClipboard(
        presentFormatNames: Set<String>,
        dwordValues: Map<String, ByteArray?> = emptyMap(),
    ): Boolean {
        if (presentFormatNames.isEmpty()) return false
        val normalizedPresent = presentFormatNames.mapTo(HashSet()) { it.lowercase() }

        val hasPresenceExclusion =
            ClipboardFormats.PRESENCE_EXCLUSION_FORMAT_NAMES.any { formatName ->
                formatName.lowercase() in normalizedPresent
            }
        if (hasPresenceExclusion) return true

        return ClipboardFormats.ZERO_DWORD_EXCLUSION_FORMAT_NAMES.any { formatName ->
            if (formatName.lowercase() !in normalizedPresent) {
                false
            } else {
                val payload =
                    dwordValues.entries
                        .firstOrNull { (key, _) -> key.equals(formatName, ignoreCase = true) }
                        ?.value
                isZeroDwordPayload(payload)
            }
        }
    }

    /**
     * Evaluates a present zero-DWORD exclusion marker (`CanIncludeInClipboardHistory` /
     * `CanUploadClipboardContentToCloud`) fail-closed: once `IsClipboardFormatAvailable` confirms
     * the marker exists on the clipboard, an unreadable (`null`) or empty payload cannot prove the
     * flag is non-zero and must still exclude the snapshot.
     */
    private fun isZeroDwordPayload(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty()) return true
        val checkLen = minOf(bytes.size, 4)
        for (index in 0 until checkLen) {
            if (bytes[index] != 0.toByte()) {
                return false
            }
        }
        return true
    }

    /**
     * Checks Windows privacy, password-manager, and cloud-history exclusion markers without
     * touching `CF_UNICODETEXT`, `CF_HTML`, `CF_HDROP`, or image payloads.
     */
    fun isConcealedOrExcluded(): Boolean {
        val hasPresenceMarker =
            ClipboardFormats.PRESENCE_EXCLUSION_FORMAT_IDS.values.any { formatId ->
                formatId != 0 && user32.IsClipboardFormatAvailable(formatId)
            }
        if (hasPresenceMarker) {
            return true
        }

        val availableZeroDwordFormats =
            ClipboardFormats.ZERO_DWORD_EXCLUSION_FORMAT_IDS.filter { (_, formatId) ->
                formatId != 0 && user32.IsClipboardFormatAvailable(formatId)
            }
        if (availableZeroDwordFormats.isEmpty()) {
            return false
        }

        if (!openClipboardWithRetry(ownerHwnd = null)) {
            val lastError = lastWin32Error()
            logger.warn {
                "Failed to open clipboard to inspect exclusion DWORD markers " +
                    "(lastError=$lastError); failing closed to avoid capturing protected data"
            }
            return true
        }

        val dwordValues =
            try {
                availableZeroDwordFormats.mapValues { (_, formatId) ->
                    readClipboardData(formatId, MAX_MARKER_DWORD_BYTES)
                }
            } finally {
                user32.CloseClipboard()
            }

        return shouldExcludeClipboard(
            presentFormatNames = availableZeroDwordFormats.keys,
            dwordValues = dwordValues,
        )
    }

    /** Read the private nonce without keeping the native clipboard open during focus/input. */
    fun ownsPublication(expectedNonce: ByteArray?): Boolean {
        if (expectedNonce == null) return false
        val format = user32.RegisterClipboardFormatW(WString(WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT))
        if (format == 0 || !openClipboardWithRetry(ownerHwnd = null)) return false
        return try {
            matchesClipboardOwnershipNonce(expectedNonce, readClipboardData(format))
        } finally {
            user32.CloseClipboard()
        }
    }

    /** Captures text, lossless PNG, and Windows IM RichEdit formats before AWT normalization. */
    fun withFidelitySnapshot(delegate: Transferable): Transferable {
        val sanitizedDelegate =
            sanitizeWindowsCapturedTransferable(delegate) { blockedCount ->
                logger.warn {
                    "Filtered out $blockedCount blocked Windows network/UNC path(s) from clipboard file list"
                }
            } ?: return emptyWindowsCapturedTransferable()

        if (!openClipboardWithRetry(ownerHwnd = null)) {
            val lastError = lastWin32Error()
            logger.warn {
                "Failed to open clipboard for fidelity snapshot (lastError=$lastError); using AWT data"
            }
            return sanitizedDelegate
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
            sanitizedDelegate
        } else {
            WindowsFidelityTransferable(sanitizedDelegate, rawFormats)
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
            val lastError = lastWin32Error()
            logger.error {
                "Failed to register clipboard ownership format (lastError=$lastError); skipping native overlay"
            }
            return
        }
        val htmlFormat = html?.let { user32.RegisterClipboardFormatW(WString(CF_HTML_NAME)) }
        if (html != null && htmlFormat == 0) {
            val lastError = lastWin32Error()
            logger.error { "Failed to register $CF_HTML_NAME clipboard format (lastError=$lastError)" }
        }
        val pngFormat =
            validPngBytes?.let {
                user32.RegisterClipboardFormatW(
                    WString(WINDOWS_PNG_CLIPBOARD_FORMAT_NAME),
                )
            }
        if (validPngBytes != null && pngFormat == 0) {
            val lastError = lastWin32Error()
            logger.error {
                "Failed to register $WINDOWS_PNG_CLIPBOARD_FORMAT_NAME clipboard format (lastError=$lastError)"
            }
        }
        val imFormat =
            validImRichEdit?.let {
                user32.RegisterClipboardFormatW(WString(it.formatName))
            }
        if (validImRichEdit != null && imFormat == 0) {
            val lastError = lastWin32Error()
            logger.error {
                "Failed to register ${validImRichEdit.formatName} clipboard format (lastError=$lastError)"
            }
        }

        val sameProcessOwnerHwnd = resolveCurrentProcessClipboardOwner()
        if (!openClipboardWithRetry(ownerHwnd = sameProcessOwnerHwnd)) {
            val lastError = lastWin32Error()
            logger.error {
                "Failed to open clipboard to supplement fidelity formats (lastError=$lastError)"
            }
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
                supplementUnicodeTextIfNeeded(text)
            }
            if (html != null && htmlFormat != null && htmlFormat != 0) {
                val outcome = addClipboardData(htmlFormat, CF_HTML_NAME, buildCfHtmlClipboardPayload(html))
                if (!outcome.success) {
                    logger.error { "Failed to add $CF_HTML_NAME format (lastError=${outcome.lastError})" }
                }
            }
            if (validPngBytes != null && pngFormat != null && pngFormat != 0) {
                val outcome = addClipboardData(pngFormat, WINDOWS_PNG_CLIPBOARD_FORMAT_NAME, validPngBytes)
                if (!outcome.success) {
                    logger.error {
                        "Failed to add $WINDOWS_PNG_CLIPBOARD_FORMAT_NAME format (lastError=${outcome.lastError})"
                    }
                }
            }
            if (validImRichEdit != null && imFormat != null && imFormat != 0) {
                val outcome = addClipboardData(imFormat, validImRichEdit.formatName, validImRichEdit.bytes)
                if (!outcome.success) {
                    logger.error {
                        "Failed to add ${validImRichEdit.formatName} format (lastError=${outcome.lastError})"
                    }
                }
            }
            ansiText?.let { text ->
                // Overwrite CF_TEXT while the same clipboard sequence remains
                // exclusively open, so legacy compatibility cannot mix owners.
                val outcome = addAnsiText(text)
                if (outcome.success) {
                    logger.info { "Successfully supplemented CF_TEXT format" }
                    addLocale()
                } else {
                    logger.error { "Failed to add CF_TEXT format (lastError=${outcome.lastError})" }
                }
            }
        } finally {
            user32.CloseClipboard()
        }
    }

    /**
     * Avoids redundant `SetClipboardData(CF_UNICODETEXT, ...)` calls when AWT has already placed
     * identical `CF_UNICODETEXT` bytes on the clipboard, while still overlaying raw UTF-16LE bytes
     * whenever AWT normalized bare LF line endings.
     */
    private fun supplementUnicodeTextIfNeeded(expectedText: String) {
        val hasUnicodeOnClipboard = user32.IsClipboardFormatAvailable(ClipboardFormats.CF_UNICODETEXT)
        if (hasUnicodeOnClipboard && readUnicodeText() == expectedText) {
            return
        }

        val outcome =
            addClipboardData(
                format = ClipboardFormats.CF_UNICODETEXT,
                formatLabel = "CF_UNICODETEXT",
                data = buildCfUnicodeTextClipboardPayload(expectedText),
            )
        if (!outcome.success) {
            if (hasUnicodeOnClipboard) {
                logger.warn {
                    "Could not replace AWT CF_UNICODETEXT overlay; keeping AWT CF_UNICODETEXT " +
                        "(lastError=${outcome.lastError})"
                }
            } else {
                logger.error { "Failed to add CF_UNICODETEXT format (lastError=${outcome.lastError})" }
            }
        }
    }

    private fun resolveCurrentProcessClipboardOwner(): HWND? {
        val ownerHwnd = user32.GetClipboardOwner() ?: return null
        val ownerPidRef = IntByReference()
        user32.GetWindowThreadProcessId(ownerHwnd, ownerPidRef)
        val currentPid = kernel32.GetCurrentProcessId()
        return if (ownerPidRef.value != 0 && ownerPidRef.value == currentPid) {
            ownerHwnd
        } else {
            null
        }
    }

    private fun openClipboardWithRetry(
        ownerHwnd: HWND?,
        maxAttempts: Int = OPEN_CLIPBOARD_MAX_ATTEMPTS,
    ): Boolean {
        var delayMillis = OPEN_CLIPBOARD_INITIAL_BACKOFF_MS
        repeat(maxAttempts) { attempt ->
            if (user32.OpenClipboard(ownerHwnd)) {
                return true
            }
            if (attempt < maxAttempts - 1) {
                try {
                    Thread.sleep(delayMillis)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
                delayMillis *= 2
            }
        }
        if (ownerHwnd != null && user32.OpenClipboard(null)) {
            return true
        }
        return false
    }

    private fun lastWin32Error(): Int = Win32Kernel32.INSTANCE.GetLastError()

    /**
     * Add ANSI text format
     */
    private fun addAnsiText(text: String): ClipboardWriteOutcome =
        runCatching {
            val codePage = kernel32.GetACP()
            val charsetName = getCharsetForCodePage(codePage)

            logger.info { "Using code page: $codePage ($charsetName)" }

            addClipboardData(
                format = ClipboardFormats.CF_TEXT,
                formatLabel = "CF_TEXT",
                data = "$text\u0000".toByteArray(Charset.forName(charsetName)),
            )
        }.getOrElse { e ->
            logger.error(e) { "Error adding CF_TEXT format" }
            ClipboardWriteOutcome(success = false, lastError = lastWin32Error())
        }

    /** Sets one format without emptying or otherwise changing the clipboard. */
    private fun addClipboardData(
        format: Int,
        formatLabel: String,
        data: ByteArray,
    ): ClipboardWriteOutcome {
        val hGlobal =
            kernel32.GlobalAlloc(
                GlobalMemoryFlags.GMEM_MOVEABLE or GlobalMemoryFlags.GMEM_SHARE,
                BaseTSD.SIZE_T(data.size.toLong()),
            )
        if (hGlobal == null) {
            val lastError = lastWin32Error()
            logger.error {
                "Memory allocation failed for clipboard format $formatLabel " +
                    "(format=$format, size=${data.size}, lastError=$lastError)"
            }
            return ClipboardWriteOutcome(success = false, lastError = lastError)
        }

        val ptr = kernel32.GlobalLock(hGlobal)
        if (ptr == null) {
            val lastError = lastWin32Error()
            kernel32.GlobalFree(hGlobal)
            logger.error {
                "Memory lock failed for clipboard format $formatLabel (format=$format, lastError=$lastError)"
            }
            return ClipboardWriteOutcome(success = false, lastError = lastError)
        }

        if (data.isNotEmpty()) {
            ptr.write(0, data, 0, data.size)
        }
        kernel32.GlobalUnlock(hGlobal)

        // The system owns the allocation after a successful SetClipboardData call.
        val result = user32.SetClipboardData(format, hGlobal)
        if (result == null) {
            val lastError = lastWin32Error()
            kernel32.GlobalFree(hGlobal)
            return ClipboardWriteOutcome(success = false, lastError = lastError)
        }
        return ClipboardWriteOutcome(success = true)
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
        val size = kernel32.GlobalSize(handle).toLong()
        if (size <= 0L || size > maxBytes.toLong()) return null

        val ptr = kernel32.GlobalLock(handle) ?: return null
        return try {
            ptr.getByteArray(0, size.toInt())
        } finally {
            kernel32.GlobalUnlock(handle)
        }
    }

    /**
     * Add locale information (optional)
     */
    private fun addLocale() {
        runCatching {
            if (user32.IsClipboardFormatAvailable(ClipboardFormats.CF_LOCALE)) {
                return
            }

            val lcid = kernel32.GetUserDefaultLCID()
            val lcidValue = lcid.toInt()

            val hGlobal =
                kernel32.GlobalAlloc(
                    GlobalMemoryFlags.GMEM_MOVEABLE or GlobalMemoryFlags.GMEM_SHARE,
                    BaseTSD.SIZE_T(4L),
                )
            if (hGlobal == null) {
                val lastError = lastWin32Error()
                logger.warn { "Failed to allocate CF_LOCALE clipboard memory (lastError=$lastError)" }
                return
            }

            val ptr = kernel32.GlobalLock(hGlobal)
            if (ptr == null) {
                val lastError = lastWin32Error()
                kernel32.GlobalFree(hGlobal)
                logger.warn { "Failed to lock CF_LOCALE clipboard memory (lastError=$lastError)" }
                return
            }

            ptr.setInt(0, lcidValue)
            kernel32.GlobalUnlock(hGlobal)

            val result = user32.SetClipboardData(ClipboardFormats.CF_LOCALE, hGlobal)
            if (result == null) {
                val lastError = lastWin32Error()
                kernel32.GlobalFree(hGlobal)
                logger.warn { "Failed to set CF_LOCALE clipboard data (lastError=$lastError)" }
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
                runCatching {
                    val cpName = "cp$codePage"
                    "test".toByteArray(Charset.forName(cpName))
                    cpName
                }.getOrElse {
                    "GBK"
                }
            }
        }
}
