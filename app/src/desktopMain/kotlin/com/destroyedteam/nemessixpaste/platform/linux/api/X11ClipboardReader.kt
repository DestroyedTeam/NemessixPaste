package com.destroyedteam.nemessixpaste.platform.linux.api

import com.destroyedteam.nemessixpaste.platform.linux.LinuxClipboardTargetPolicy
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.platform.unix.X11
import com.sun.jna.platform.unix.X11.AtomByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import com.sun.jna.ptr.PointerByReference
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

/**
 * Reads the `text/html` payload of the X11 `CLIPBOARD` selection as **raw
 * bytes**, bypassing AWT's charset handling. Also hosts
 * [awaitClipboardReadable], a selection-readiness probe built on the same
 * ICCCM machinery.
 *
 * AWT exposes `text/html` to consumers only through `charset=Unicode` (UTF-16)
 * String/Reader flavors and, on Linux, picks the source target with logic that
 * can mangle non-ASCII text (e.g. IntelliJ / JBR html copied as CJK arrives as
 * U+FFFD garbage). To recover, we enumerate the selection's real `TARGETS`,
 * pick the html target whose encoding preserves every character, read its bytes
 * ourselves, and decode them downstream with a charset we actually know.
 *
 * Toolkits advertise html differently:
 *  - IntelliJ / JBR (AWT source) offer only charset-tagged variants such as
 *    `text/html;charset=UTF-16` / `;charset=ISO-8859-1` — there is **no** bare
 *    `text/html` and no UTF-8 variant, so a UTF-16 target is the lossless pick.
 *  - Browsers / GTK / Qt typically offer a bare `text/html` carrying UTF-8.
 *
 * This performs a standard ICCCM selection transfer on its own display
 * connection: convert the selection into a property on a throwaway window, wait
 * for `SelectionNotify`, then read the property. Large `INCR` transfers are not
 * handled and fall back to null (the caller keeps AWT's value).
 */
object X11ClipboardReader {

    private val logger = KotlinLogging.logger {}

    private const val SELECTION_TIMEOUT_MS = 1000L
    private const val INCR_TOTAL_TIMEOUT_MS = 8000L

    // Readiness probe cadence: how long to wait for each TARGETS answer and
    // how long to pause before re-asking an owner that said "not yet".
    private const val PROBE_NOTIFY_TIMEOUT_MS = 200L
    private const val PROBE_INTERVAL_MS = 20L

    // long_length for XGetWindowProperty is in 32-bit units; cap a single read
    // at 16 MiB of payload, looping on bytesAfter for anything larger.
    private const val MAX_READ_LONGS = (16L * 1024 * 1024) / 4

    // Upper bound on the total accumulated payload; anything larger is not a
    // plausible html clipboard and falls back to AWT's value instead of
    // ballooning the heap.
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024

    private val CHARSET_PARAM = Regex("""charset\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE)

    // ICCCM prefers the timestamp of the user event that triggered the request,
    // but this reader runs outside any X event stream, so CurrentTime is the
    // only option (xclip/xsel do the same); owners accept it in practice.
    private val NO_EVENT_TIMESTAMP = NativeLong(X11.CurrentTime.toLong())

    /**
     * JNA's bundled [X11] interface declares `XGetAtomName` as returning a Java
     * `String`, which copies the native `char*` but never `XFree`s it, leaking a
     * few bytes per call. This minimal re-binding returns the raw [Pointer] so
     * [atomName] can free it.
     */
    private interface X11AtomNameApi : Library {
        fun XGetAtomName(
            display: X11.Display,
            atom: X11.Atom,
        ): Pointer?

        companion object {
            val INSTANCE: X11AtomNameApi = Native.load("X11", X11AtomNameApi::class.java)
        }
    }

    /**
     * Raw clipboard html bytes plus the charset we already know from the chosen
     * target name ([charsetName] is null for a bare `text/html` target, where
     * the caller must detect the encoding instead).
     */
    class HtmlBytes(
        val bytes: ByteArray,
        val charsetName: String?,
    )

    /**
     * Bounded, allowlist-only snapshot read directly over a single X11
     * connection without invoking OpenJDK AWT's eager `ClipboardTransferable`,
     * preventing AWT from probing unknown custom MIME targets (Qt6 stalls),
     * redundant image transcodes (Qt6 12-format explosion), or ephemeral XDG
     * Portal transfer tokens (GNOME Files / Nautilus).
     */
    class AllowlistedClipboardSnapshot(
        val files: List<File> = emptyList(),
        val imageMime: String? = null,
        val imageBytes: ByteArray? = null,
        val htmlBytes: HtmlBytes? = null,
        val rtfMime: String? = null,
        val rtfBytes: ByteArray? = null,
        val plainText: String? = null,
    ) {
        fun isEmpty(): Boolean =
            files.isEmpty() &&
                imageBytes == null &&
                htmlBytes == null &&
                rtfBytes == null &&
                plainText == null
    }

    /**
     * Blocks until the `CLIPBOARD` selection owner can actually convert data,
     * or [timeoutMs] elapses.
     *
     * X11 has no "owner is ready" event — XFixes only reports that ownership
     * changed, and the only readiness signal ICCCM offers is a successful
     * conversion. Under XWayland the bridge often answers conversions with
     * `property=None` ("Owner failed to convert data" in AWT) for hundreds of
     * ms after the ownership change, so reading via AWT right after the notify
     * fails repeatedly. This probe issues cheap `TARGETS` conversions every
     * [PROBE_INTERVAL_MS] until one succeeds, letting the caller's real read
     * start as soon as the owner is actually serving data.
     *
     * Returns true once the owner answers a `TARGETS` request. Returns false
     * fast when the selection has no owner (a cleared clipboard; the next copy
     * fires its own XFixes notify) and false on timeout or any X error.
     * Callers should still read defensively: `TARGETS` success does not
     * guarantee that every concrete data target converts.
     */
    fun awaitClipboardReadable(timeoutMs: Long): Boolean = awaitClipboardTargets(timeoutMs) != null

    /**
     * Blocks until the `CLIPBOARD` selection owner responds to `TARGETS` (or
     * [timeoutMs] elapses) and returns the advertised target atom names.
     *
     * Returning the target names from the readiness probe costs zero extra X11
     * round-trips and lets callers pre-read large targets (such as `image/png`)
     * via bounded ICCCM `INCR` before OpenJDK's AWT `XSelection` can truncate
     * them or wedge the clipboard owner mid-`INCR`.
     */
    fun awaitClipboardTargets(timeoutMs: Long): List<String>? {
        val x11 = X11Api.INSTANCE
        val display = x11.XOpenDisplay(null)
        if (display == null) {
            logger.warn { "awaitClipboardTargets: XOpenDisplay returned null" }
            return null
        }
        return try {
            awaitClipboardTargets(x11, display, timeoutMs)
        } catch (e: Throwable) {
            logger.warn(e) { "Failed to probe X11 clipboard targets" }
            null
        } finally {
            x11.XCloseDisplay(display)
        }
    }

    private fun awaitClipboardTargets(
        x11: X11Api,
        display: X11.Display,
        timeoutMs: Long,
    ): List<String>? {
        val clipboard = x11.XInternAtom(display, "CLIPBOARD", false)
        val targets = x11.XInternAtom(display, "TARGETS", false)
        val property = x11.XInternAtom(display, "NEMESSIXPASTE_READY_PROBE", false)
        val root = x11.XDefaultRootWindow(display)
        val window = x11.XCreateSimpleWindow(display, root, 0, 0, 1, 1, 0, 0, 0)
        try {
            x11.XSelectInput(display, window, NativeLong(X11.PropertyChangeMask.toLong()))
            // Monotonic clock: a wall-clock (NTP) jump must not stretch or cut the wait.
            val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000
            while (true) {
                if (x11.XGetSelectionOwner(display, clipboard) == null) {
                    logger.debug { "awaitClipboardTargets: CLIPBOARD has no owner" }
                    return null
                }
                drainSelectionNotifies(x11, display, window)
                x11.XConvertSelection(display, clipboard, targets, property, window, NO_EVENT_TIMESTAMP)
                x11.XFlush(display)

                val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000
                if (remainingMs <= 0) {
                    return null
                }
                val notify =
                    waitForSelectionNotify(
                        x11 = x11,
                        display = display,
                        window = window,
                        expectedSelection = clipboard,
                        expectedTarget = targets,
                        timeoutMs = minOf(PROBE_NOTIFY_TIMEOUT_MS, remainingMs),
                    )
                if (notify?.property != null && notify.property.toLong() != 0L) {
                    return readAtomListProperty(x11, display, window, notify.property)
                }

                if (System.nanoTime() + PROBE_INTERVAL_MS * 1_000_000 >= deadlineNanos) {
                    return null
                }
                Thread.sleep(PROBE_INTERVAL_MS)
            }
        } finally {
            x11.XDestroyWindow(display, window)
        }
    }

    /**
     * Reads the best available `text/html` target of the `CLIPBOARD` selection.
     * Returns null if there is no owner, no usable html target, the data arrives
     * via INCR, or anything fails — in every such case the caller keeps AWT's
     * (possibly mojibaked) value.
     */
    fun readClipboardHtml(): HtmlBytes? {
        val x11 = X11Api.INSTANCE
        val display = x11.XOpenDisplay(null)
        if (display == null) {
            logger.warn { "readClipboardHtml: XOpenDisplay returned null" }
            return null
        }
        return try {
            readClipboardHtml(x11, display)
        } catch (e: Throwable) {
            logger.warn(e) { "Failed to read X11 clipboard html" }
            null
        } finally {
            x11.XCloseDisplay(display)
        }
    }

    private fun readClipboardHtml(
        x11: X11Api,
        display: X11.Display,
    ): HtmlBytes? {
        val clipboard = x11.XInternAtom(display, "CLIPBOARD", false)
        val selectionOwner = x11.XGetSelectionOwner(display, clipboard)
        if (selectionOwner == null) {
            logger.warn { "readClipboardHtml: CLIPBOARD has no selection owner" }
            return null
        }

        val root = x11.XDefaultRootWindow(display)
        val window = x11.XCreateSimpleWindow(display, root, 0, 0, 1, 1, 0, 0, 0)
        return try {
            x11.XSelectInput(display, window, NativeLong(X11.PropertyChangeMask.toLong()))

            val targets = queryTargets(x11, display, window, clipboard)
            logger.debug { "Clipboard TARGETS (${targets.size}): $targets" }

            val htmlTarget = chooseHtmlTarget(targets)
            if (htmlTarget == null) {
                logger.warn { "readClipboardHtml: no usable text/html target among $targets" }
                return null
            }
            logger.debug { "readClipboardHtml: requesting target '$htmlTarget'" }

            val bytes = convertAndReadBytes(x11, display, window, clipboard, htmlTarget) ?: return null
            HtmlBytes(bytes, htmlTargetCharset(htmlTarget))
        } finally {
            x11.XDestroyWindow(display, window)
        }
    }

    /**
     * Reads ONLY allowlisted canonical targets from the current X11 `CLIPBOARD`
     * over a single X11 connection (with bounded ICCCM `INCR` support and
     * strict `SelectionNotify` target verification), completely avoiding
     * OpenJDK AWT's eager full-`TARGETS` conversion loop.
     */
    fun captureAllowlistedClipboard(rawTargets: List<String>): AllowlistedClipboardSnapshot? {
        val allowedTargets = LinuxClipboardTargetPolicy.filterAllowedTargets(rawTargets)
        if (allowedTargets.isEmpty()) return null
        val x11 = X11Api.INSTANCE
        val display = x11.XOpenDisplay(null)
        if (display == null) {
            logger.warn { "captureAllowlistedClipboard: XOpenDisplay returned null" }
            return null
        }
        return try {
            captureAllowlistedClipboard(x11, display, allowedTargets)
        } catch (e: Throwable) {
            logger.warn(e) { "Failed to capture allowlisted X11 clipboard snapshot" }
            null
        } finally {
            x11.XCloseDisplay(display)
        }
    }

    private fun captureAllowlistedClipboard(
        x11: X11Api,
        display: X11.Display,
        allowedTargets: List<String>,
    ): AllowlistedClipboardSnapshot? {
        val clipboard = x11.XInternAtom(display, "CLIPBOARD", false)
        if (x11.XGetSelectionOwner(display, clipboard) == null) return null

        val root = x11.XDefaultRootWindow(display)
        val window = x11.XCreateSimpleWindow(display, root, 0, 0, 1, 1, 0, 0, 0)
        return try {
            x11.XSelectInput(display, window, NativeLong(X11.PropertyChangeMask.toLong()))

            val fileTarget = LinuxClipboardTargetPolicy.selectPreferredFileListAtom(allowedTargets)
            val files =
                if (fileTarget != null) {
                    convertAndReadBytes(x11, display, window, clipboard, fileTarget)
                        ?.let { LinuxClipboardTargetPolicy.parseFileListTarget(fileTarget, it) }
                        .orEmpty()
                } else {
                    emptyList()
                }

            val imageSelection =
                if (files.isEmpty()) {
                    LinuxClipboardTargetPolicy.selectPreferredImageAtom(allowedTargets)
                } else {
                    null
                }
            val imageBytes =
                imageSelection?.let { (_, exactAtom) ->
                    convertAndReadBytes(x11, display, window, clipboard, exactAtom)
                }
            val imageMime = if (imageBytes != null) imageSelection.first else null

            val htmlTarget = chooseHtmlTarget(allowedTargets)
            val htmlBytes =
                htmlTarget?.let { target ->
                    convertAndReadBytes(x11, display, window, clipboard, target)
                        ?.let { HtmlBytes(it, htmlTargetCharset(target)) }
                }

            val rtfSelection = LinuxClipboardTargetPolicy.selectPreferredRtfAtom(allowedTargets)
            val rtfBytes =
                rtfSelection?.let { (_, exactAtom) ->
                    convertAndReadBytes(x11, display, window, clipboard, exactAtom)
                }
            val rtfMime = if (rtfBytes != null) rtfSelection.first else null

            val plainText = readPreferredPlainText(x11, display, window, clipboard, allowedTargets)

            AllowlistedClipboardSnapshot(
                files = files,
                imageMime = imageMime,
                imageBytes = imageBytes,
                htmlBytes = htmlBytes,
                rtfMime = rtfMime,
                rtfBytes = rtfBytes,
                plainText = plainText,
            ).takeUnless { it.isEmpty() }
        } finally {
            x11.XDestroyWindow(display, window)
        }
    }

    private fun readPreferredPlainText(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        clipboard: X11.Atom,
        allowedTargets: List<String>,
    ): String? {
        val preferred = LinuxClipboardTargetPolicy.selectPreferredPlainTextAtom(allowedTargets) ?: return null
        val bytes = convertAndReadBytes(x11, display, window, clipboard, preferred) ?: return null
        val charset = plainTextCharset(preferred, bytes)
        return bytes.toString(charset)
    }

    private fun plainTextCharset(
        targetName: String,
        bytes: ByteArray,
    ): Charset {
        val declared = htmlTargetCharset(targetName)
        if (declared != null) {
            runCatching { Charset.forName(declared) }.getOrNull()?.let { return it }
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return Charsets.UTF_16LE
            if (b0 == 0xFE && b1 == 0xFF) return Charsets.UTF_16BE
        }
        return Charsets.UTF_8
    }

    /**
     * Reads raw bytes for an exact X11 `CLIPBOARD` target (e.g. `image/png`,
     * `image/jpeg`, `UTF8_STRING`, `application/rtf`), supporting bounded ICCCM
     * `INCR` transfers up to [MAX_TOTAL_BYTES].
     *
     * Used on Linux to bypass OpenJDK's hardcoded `sun.awt.X11.XSelection.MAX_LENGTH`
     * (4,000,000-byte) silent truncation on large clipboard payloads such as
     * high-resolution screenshots.
     */
    fun readClipboardTarget(targetName: String): ByteArray? {
        if (!LinuxClipboardTargetPolicy.isAllowedX11Target(targetName)) {
            logger.debug { "readClipboardTarget('$targetName'): skipping disallowed/ephemeral target" }
            return null
        }
        val x11 = X11Api.INSTANCE
        val display = x11.XOpenDisplay(null)
        if (display == null) {
            logger.warn { "readClipboardTarget('$targetName'): XOpenDisplay returned null" }
            return null
        }
        return try {
            readClipboardTarget(x11, display, targetName)
        } catch (e: Throwable) {
            logger.warn(e) { "Failed to read X11 clipboard target '$targetName'" }
            null
        } finally {
            x11.XCloseDisplay(display)
        }
    }

    private fun readClipboardTarget(
        x11: X11Api,
        display: X11.Display,
        targetName: String,
    ): ByteArray? {
        val clipboard = x11.XInternAtom(display, "CLIPBOARD", false)
        val selectionOwner = x11.XGetSelectionOwner(display, clipboard) ?: return null
        val root = x11.XDefaultRootWindow(display)
        val window = x11.XCreateSimpleWindow(display, root, 0, 0, 1, 1, 0, 0, 0)
        return try {
            x11.XSelectInput(display, window, NativeLong(X11.PropertyChangeMask.toLong()))
            val targets = queryTargets(x11, display, window, clipboard)
            val matchedTarget = targets.firstOrNull { it.equals(targetName, ignoreCase = true) } ?: return null
            convertAndReadBytes(x11, display, window, clipboard, matchedTarget)
        } finally {
            x11.XDestroyWindow(display, window)
        }
    }

    /**
     * Picks the html target whose encoding best preserves the original text.
     * Prefers UTF-8, then a bare `text/html` (detected downstream, usually
     * UTF-8), then a lossless UTF-16/32 variant, and only falls back to a legacy
     * single-byte charset when nothing better is offered.
     */
    private fun chooseHtmlTarget(targets: List<String>): String? {
        var best: String? = null
        var bestScore = Int.MIN_VALUE
        for (target in targets) {
            val lower = target.lowercase()
            if (lower != "text/html" && !lower.startsWith("text/html;")) {
                continue
            }
            val charset = htmlTargetCharset(target)
            val score =
                when {
                    charset == null -> 90
                    charset == "utf-8" -> 100
                    charset == "utf-16" || charset == "unicode" -> 82
                    charset == "utf-16le" || charset == "utf-16be" -> 80
                    charset.startsWith("utf-32") -> 70
                    else -> 10
                }
            if (score > bestScore) {
                bestScore = score
                best = target
            }
        }
        return best
    }

    private fun htmlTargetCharset(target: String): String? {
        val semicolon = target.indexOf(';')
        if (semicolon < 0) return null
        return CHARSET_PARAM
            .find(target.substring(semicolon + 1))
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?.lowercase()
    }

    /** Enumerates the `TARGETS` the selection owner advertises. */
    private fun queryTargets(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        clipboard: X11.Atom,
    ): List<String> {
        val targets = x11.XInternAtom(display, "TARGETS", false)
        val property = x11.XInternAtom(display, "NEMESSIXPASTE_TARGETS", false)
        drainSelectionNotifies(x11, display, window)
        x11.XConvertSelection(display, clipboard, targets, property, window, NO_EVENT_TIMESTAMP)
        x11.XFlush(display)

        val notify =
            waitForSelectionNotify(
                x11 = x11,
                display = display,
                window = window,
                expectedSelection = clipboard,
                expectedTarget = targets,
            ) ?: return emptyList()
        if (notify.property == null || notify.property.toLong() == 0L) {
            logger.warn { "TARGETS request returned property=None" }
            return emptyList()
        }
        return readAtomListProperty(x11, display, window, notify.property)
    }

    private fun readAtomListProperty(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        property: X11.Atom,
    ): List<String> {
        val actualType = AtomByReference()
        val actualFormat = IntByReference()
        val nItems = NativeLongByReference()
        val bytesAfter = NativeLongByReference()
        val prop = PointerByReference()
        val status =
            x11.XGetWindowProperty(
                display,
                window,
                property,
                NativeLong(0),
                NativeLong(1024),
                false,
                X11.Atom(X11.AnyPropertyType.toLong()),
                actualType,
                actualFormat,
                nItems,
                bytesAfter,
                prop,
            )
        if (status != X11.Success || prop.value == null) {
            logger.warn { "TARGETS XGetWindowProperty failed status=$status" }
            x11.XDeleteProperty(display, window, property)
            return emptyList()
        }
        return try {
            val count = nItems.value.toInt()
            // format-32 atom list is returned as an array of C long.
            val atomIds =
                when (Native.LONG_SIZE) {
                    java.lang.Long.BYTES -> prop.value.getLongArray(0, count).toList()
                    Integer.BYTES -> prop.value.getIntArray(0, count).map { it.toLong() }
                    else -> emptyList()
                }
            atomIds
                .mapNotNull { id ->
                    if (id == 0L) {
                        null
                    } else {
                        atomName(x11, display, X11.Atom(id))
                    }
                }.distinct()
        } finally {
            prop.value?.let { x11.XFree(it) }
            x11.XDeleteProperty(display, window, property)
        }
    }

    /** Converts the selection into [targetName] and reads the resulting bytes. */
    private fun convertAndReadBytes(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        clipboard: X11.Atom,
        targetName: String,
    ): ByteArray? {
        val target = x11.XInternAtom(display, targetName, false)
        val property = x11.XInternAtom(display, "NEMESSIXPASTE_CLIPBOARD", false)

        drainSelectionNotifies(x11, display, window)
        x11.XConvertSelection(display, clipboard, target, property, window, NO_EVENT_TIMESTAMP)
        x11.XFlush(display)

        val notify =
            waitForSelectionNotify(
                x11 = x11,
                display = display,
                window = window,
                expectedSelection = clipboard,
                expectedTarget = target,
            ) ?: return null
        // property == None means the owner could not provide the target.
        if (notify.property == null || notify.property.toLong() == 0L) {
            logger.warn { "convertAndReadBytes('$targetName'): owner returned property=None" }
            return null
        }

        val incr = x11.XInternAtom(display, "INCR", false)
        val bytes = readProperty(x11, display, window, notify.property, incr)
        logger.debug { "convertAndReadBytes('$targetName'): read ${bytes?.size ?: -1} bytes" }
        return bytes
    }

    /** Resolves an atom's name, freeing the native string JNA would otherwise leak. */
    private fun atomName(
        x11: X11Api,
        display: X11.Display,
        atom: X11.Atom,
    ): String? =
        runCatching {
            X11AtomNameApi.INSTANCE.XGetAtomName(display, atom)?.let { ptr ->
                try {
                    ptr.getString(0)
                } finally {
                    x11.XFree(ptr)
                }
            }
        }.getOrNull()

    internal fun isMatchingSelectionNotify(
        eventSelection: Long?,
        eventTarget: Long?,
        expectedSelection: Long,
        expectedTarget: Long,
    ): Boolean = eventSelection == expectedSelection && eventTarget == expectedTarget

    private fun drainSelectionNotifies(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
    ) {
        val stale = X11.XEvent()
        while (x11.XCheckTypedWindowEvent(display, window, X11.SelectionNotify, stale)) {
            // Discard late SelectionNotify events from prior timed-out conversions
            // so XWayland cannot bleed an earlier target's bytes into the next read.
        }
    }

    private fun waitForSelectionNotify(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        expectedSelection: X11.Atom,
        expectedTarget: X11.Atom,
        timeoutMs: Long = SELECTION_TIMEOUT_MS,
    ): X11.XSelectionEvent? {
        val event = X11.XEvent()
        // Monotonic clock: a wall-clock (NTP) jump must not stretch or cut the wait.
        val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadlineNanos) {
            if (x11.XCheckTypedWindowEvent(display, window, X11.SelectionNotify, event)) {
                event.setType(X11.XSelectionEvent::class.java)
                event.read()
                val selectionEvent = event.xselection
                if (isMatchingSelectionNotify(
                        eventSelection = selectionEvent.selection?.toLong(),
                        eventTarget = selectionEvent.target?.toLong(),
                        expectedSelection = expectedSelection.toLong(),
                        expectedTarget = expectedTarget.toLong(),
                    )
                ) {
                    return selectionEvent
                }
                logger.debug {
                    "Discarding mismatched SelectionNotify: got selection=${selectionEvent.selection?.toLong()} " +
                        "target=${selectionEvent.target?.toLong()}, expected selection=${expectedSelection.toLong()} " +
                        "target=${expectedTarget.toLong()}"
                }
                continue
            }
            Thread.sleep(5L)
        }
        if (timeoutMs >= SELECTION_TIMEOUT_MS) {
            logger.warn { "Timed out waiting for SelectionNotify" }
        } else {
            // Short-timeout waits are probe attempts that retry anyway.
            logger.debug { "Timed out waiting for SelectionNotify (${timeoutMs}ms probe)" }
        }
        return null
    }

    private fun readProperty(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        property: X11.Atom,
        incr: X11.Atom,
    ): ByteArray? {
        val result = ByteArrayOutputStream()
        var offsetLongs = 0L
        while (true) {
            val actualType = AtomByReference()
            val actualFormat = IntByReference()
            val nItems = NativeLongByReference()
            val bytesAfter = NativeLongByReference()
            val prop = PointerByReference()

            val status =
                x11.XGetWindowProperty(
                    display,
                    window,
                    property,
                    NativeLong(offsetLongs),
                    NativeLong(MAX_READ_LONGS),
                    false,
                    X11.Atom(X11.AnyPropertyType.toLong()),
                    actualType,
                    actualFormat,
                    nItems,
                    bytesAfter,
                    prop,
                )

            if (status != X11.Success) {
                return null
            }

            try {
                val type = actualType.value
                if (type != null && incr.toLong() == type.toLong()) {
                    return readIncrProperty(x11, display, window, property)
                }

                val format = actualFormat.value
                val count = nItems.value.toLong()
                val pointer = prop.value
                if (format != 8 || count <= 0L || pointer == null) {
                    break
                }

                val chunk = pointer.getByteArray(0, count.toInt())
                if (result.size().toLong() + chunk.size > MAX_TOTAL_BYTES) {
                    logger.warn {
                        "Clipboard html exceeds $MAX_TOTAL_BYTES bytes; skipping native read"
                    }
                    return null
                }
                result.write(chunk)

                // long_offset advances in 32-bit units; format-8 data packs 4
                // bytes per unit.
                offsetLongs += (chunk.size + 3) / 4
                if (bytesAfter.value.toLong() <= 0L) {
                    break
                }
            } finally {
                prop.value?.let { x11.XFree(it) }
            }
        }

        x11.XDeleteProperty(display, window, property)
        return if (result.size() == 0) null else result.toByteArray()
    }

    /**
     * Completes a bounded ICCCM `INCR` chunked selection transfer.
     *
     * Deletes the initial `INCR` property to signal readiness, then reads each
     * subsequent `PropertyNewValue` chunk until the zero-length terminator arrives,
     * rejecting transfers that exceed [MAX_TOTAL_BYTES] or [INCR_TOTAL_TIMEOUT_MS].
     */
    private fun readIncrProperty(
        x11: X11Api,
        display: X11.Display,
        window: X11.Window,
        property: X11.Atom,
    ): ByteArray? {
        val event = X11.XEvent()
        // Drain any PropertyNotify queued for the initial INCR marker property
        // before deleting it; otherwise the loop below runs one PropertyNotify
        // behind the owner and can read an already-deleted property as EOF.
        while (x11.XCheckTypedWindowEvent(display, window, X11.PropertyNotify, event)) {
            // discard stale pre-delete notifications
        }
        x11.XDeleteProperty(display, window, property)
        x11.XFlush(display)

        val result = ByteArrayOutputStream()
        val deadlineNanos = System.nanoTime() + INCR_TOTAL_TIMEOUT_MS * 1_000_000
        while (System.nanoTime() < deadlineNanos) {
            if (!x11.XCheckTypedWindowEvent(display, window, X11.PropertyNotify, event)) {
                Thread.sleep(5L)
                continue
            }
            event.setType(X11.XPropertyEvent::class.java)
            event.read()
            val propEvent = event.xproperty
            if (propEvent.atom?.toLong() != property.toLong() || propEvent.state != X11.PropertyNewValue) {
                continue
            }

            var chunkBytes = 0L
            var sawProperty = false
            var offsetLongs = 0L
            while (true) {
                val actualType = AtomByReference()
                val actualFormat = IntByReference()
                val nItems = NativeLongByReference()
                val bytesAfter = NativeLongByReference()
                val prop = PointerByReference()
                val status =
                    x11.XGetWindowProperty(
                        display,
                        window,
                        property,
                        NativeLong(offsetLongs),
                        NativeLong(MAX_READ_LONGS),
                        false,
                        X11.Atom(X11.AnyPropertyType.toLong()),
                        actualType,
                        actualFormat,
                        nItems,
                        bytesAfter,
                        prop,
                    )
                if (status != X11.Success) {
                    x11.XDeleteProperty(display, window, property)
                    x11.XFlush(display)
                    return null
                }
                try {
                    val typeAtom = actualType.value?.toLong() ?: 0L
                    if (typeAtom == 0L) {
                        // Property does not exist (stale notification); wait for next chunk.
                        break
                    }
                    sawProperty = true
                    val format = actualFormat.value
                    val count = nItems.value.toLong()
                    val pointer = prop.value
                    if (format != 8 || count <= 0L || pointer == null) {
                        break
                    }
                    val bytes = pointer.getByteArray(0, count.toInt())
                    if (result.size().toLong() + bytes.size > MAX_TOTAL_BYTES) {
                        logger.warn {
                            "Clipboard INCR payload exceeds $MAX_TOTAL_BYTES bytes; skipping native read"
                        }
                        x11.XDeleteProperty(display, window, property)
                        x11.XFlush(display)
                        return null
                    }
                    result.write(bytes)
                    chunkBytes += bytes.size
                    offsetLongs += (bytes.size + 3) / 4
                    if (bytesAfter.value.toLong() <= 0L) {
                        break
                    }
                } finally {
                    prop.value?.let { x11.XFree(it) }
                }
            }
            if (!sawProperty) {
                continue
            }
            x11.XDeleteProperty(display, window, property)
            x11.XFlush(display)
            if (chunkBytes == 0L) {
                return if (result.size() == 0) null else result.toByteArray()
            }
        }
        logger.warn { "Timed out waiting for INCR clipboard transfer completion" }
        x11.XDeleteProperty(display, window, property)
        x11.XFlush(display)
        return null
    }
}
