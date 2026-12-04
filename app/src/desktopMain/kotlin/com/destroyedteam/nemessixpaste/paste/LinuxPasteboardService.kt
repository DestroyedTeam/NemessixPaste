package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.platform.linux.LinuxClipboardTargetPolicy
import com.destroyedteam.nemessixpaste.platform.linux.api.X11Api
import com.destroyedteam.nemessixpaste.platform.linux.api.X11ClipboardReader
import com.destroyedteam.nemessixpaste.platform.linux.api.XFixes
import com.destroyedteam.nemessixpaste.platform.linux.api.XFixesSelectionNotifyEvent
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.utils.getControlUtils
import com.sun.jna.NativeLong
import com.sun.jna.platform.unix.X11
import com.sun.jna.ptr.IntByReference
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.nio.charset.Charset

class LinuxPasteboardService(
    override val appWindowManager: DesktopAppWindowManager,
    override val configManager: CommonConfigManager,
    override val currentPaste: CurrentPaste,
    override val notificationManager: NotificationManager,
    override val pasteConsumer: TransferableConsumer,
    override val pasteProducer: TransferableProducer,
    override val pasteReleaseService: PasteReleaseService,
    override val soundService: SoundService,
    override val sourceExclusionService: DesktopSourceExclusionService,
) : AbstractPasteboardService() {

    companion object {
        const val XFIXES_SET_SELECTION_OWNER_NOTIFY_MASK = (1 shl 0).toLong()

        // Generous headroom for XWayland's bridge to start serving the new
        // selection; native X11 owners typically answer the first probe.
        private const val CLIPBOARD_READY_TIMEOUT_MS = 2000L

        internal val PREFERRED_DIRECT_IMAGE_TARGETS: List<String> =
            LinuxClipboardTargetPolicy.CANONICAL_IMAGE_PRIORITY

        /**
         * Registers Linux clipboard MIME types missing from OpenJDK's default
         * `flavormap.properties` (such as `application/rtf`, commonly advertised
         * by LibreOffice, Qt, and GTK rich-text editors).
         */
        internal fun registerNativeFormats() {
            runCatching {
                val map = SystemFlavorMap.getDefaultFlavorMap() as? SystemFlavorMap ?: return
                map.addUnencodedNativeForFlavor(
                    DesktopRtfTypePlugin.APPLICATION_RTF_DATA_FLAVOR,
                    DesktopRtfTypePlugin.APPLICATION_RTF_ID,
                )
                map.addFlavorForUnencodedNative(
                    DesktopRtfTypePlugin.APPLICATION_RTF_ID,
                    DesktopRtfTypePlugin.APPLICATION_RTF_DATA_FLAVOR,
                )
            }
        }

        internal fun selectPreloadableImageTarget(targets: List<String>?): Pair<String, String>? {
            if (targets.isNullOrEmpty()) return null
            return LinuxClipboardTargetPolicy.selectPreferredImageAtom(targets)
        }

        internal fun isPureImageSelection(targets: List<String>?): Boolean =
            LinuxClipboardTargetPolicy.isPureImageSelection(targets)
    }

    override val logger: KLogger = KotlinLogging.logger {}

    private val controlUtils = getControlUtils()

    private var changeCount = configManager.getCurrentConfig().lastPasteboardChangeCount

    @Volatile
    override var owner: Boolean = false

    @Volatile
    override var ownerTransferable: Transferable? = null

    @Volatile
    private var lastObservedTransferable: Transferable? = null

    override val systemClipboard: Clipboard = Toolkit.getDefaultToolkit().systemClipboard

    private var job: Job? = null

    private val captureConsumer =
        BoundedClipboardConsumer(serviceScope) { error ->
            logger.error(error) { "Failed to consume captured Linux clipboard" }
        }

    init {
        registerNativeFormats()
        startRemotePasteboardListener()
    }

    private fun run(): Job =
        serviceScope.launch(CoroutineName("LinuxPasteboardService")) {
            val firstChange = changeCount == configManager.getCurrentConfig().lastPasteboardChangeCount

            if (firstChange && !configManager.getCurrentConfig().enableSkipPreLaunchPasteboardContent) {
                onChange(firstChange = true)
            }

            val x11 = X11Api.INSTANCE
            x11.XOpenDisplay(null)?.let { display ->
                runCatching {
                    val rootWindow = x11.XDefaultRootWindow(display)
                    val clipboardAtom = x11.XInternAtom(display, "CLIPBOARD", false)

                    val eventBaseReturnBuffer = IntByReference()
                    val errorBaseReturnBuffer = IntByReference()

                    if (XFixes.INSTANCE.XFixesQueryExtension(display, eventBaseReturnBuffer, errorBaseReturnBuffer) ==
                        0
                    ) {
                        throw RuntimeException("XFixes extension missing")
                    }

                    val eventBaseReturn = eventBaseReturnBuffer.value

                    XFixes.INSTANCE.XFixesSelectSelectionInput(
                        display,
                        rootWindow,
                        clipboardAtom,
                        NativeLong(XFIXES_SET_SELECTION_OWNER_NOTIFY_MASK),
                    )

                    val event = X11.XEvent()
                    while (isActive) {
                        runCatching {
                            x11.XNextEvent(display, event)

                            if (event.type == (eventBaseReturn + XFixes.XFixesSelectionNotify)) {
                                val selectionNotify = XFixesSelectionNotifyEvent(event.pointer)

                                if (selectionNotify.selection?.toLong() == clipboardAtom.toLong()) {
                                    logger.info { "notify change event" }
                                    changeCount++
                                    onChange()
                                }
                                selectionNotify.clear()
                            }
                        }.onFailure { e ->
                            logger.error(e) { "Failed to consume transferable" }
                        }
                    }
                }.apply {
                    x11.XCloseDisplay(display)
                }
            }
        }

    private suspend fun onChange(firstChange: Boolean = false) {
        var source =
            if (firstChange) {
                null
            } else {
                controlUtils
                    .ensureMinExecutionTime(delayTime = 20) {
                        appWindowManager.getCurrentActiveAppName()
                    }.getOrNull()
            }

        if (firstChange && source == AppName) {
            source = null
        }

        if (sourceExclusionService.isExcluded(source)) {
            logger.debug { "Ignoring excluded source: $source" }
            return
        }

        // If this process currently owns the AWT clipboard, check in-memory
        // identity first without triggering any X11 selection transfer.
        if (owner && isSelfPublishedTransferable(getPasteboardContentsBySafe())) {
            logger.debug { "Ignoring clipboard change owned by NemessixPaste" }
            return
        }

        // XFixes only says the selection owner changed, not that the owner can
        // already serve data. Under XWayland the bridge keeps failing conversions
        // ("Owner failed to convert data") for hundreds of ms after the notify,
        // so probe TARGETS directly and start the read only once the owner
        // actually answers. Returning the advertised TARGETS also lets us
        // enforce our strict MIME allowlist and pre-read ONLY ONE canonical
        // image payload via bounded ICCCM INCR BEFORE OpenJDK's AWT XSelection
        // touches the clipboard owner (OpenJDK truncates at 4 MB or throws
        // "INCR data is missed." and can wedge single-transfer owners).
        val rawTargets = X11ClipboardReader.awaitClipboardTargets(CLIPBOARD_READY_TIMEOUT_MS)
        if (rawTargets == null) {
            logger.warn {
                "Clipboard owner not ready within ${CLIPBOARD_READY_TIMEOUT_MS}ms, reading anyway"
            }
        } else if (rawTargets.any(LinuxClipboardTargetPolicy::isLocalOnlyTarget)) {
            logger.info { "Ignoring local only flavor from X11 TARGETS" }
            return
        }
        val allowedTargets = rawTargets?.let(LinuxClipboardTargetPolicy::filterAllowedTargets)
        if (rawTargets != null && rawTargets.isNotEmpty() && allowedTargets.isNullOrEmpty()) {
            logger.debug {
                "Ignoring clipboard selection containing only unsupported/ephemeral targets: $rawTargets"
            }
            return
        }

        // Prefer a direct single-connection allowlisted X11 capture so OpenJDK
        // AWT's ClipboardTransferable never eagerly requests unknown custom
        // targets (which stall Qt6/Wayland owners >25x), all 12 Qt6 image
        // transcodes, or GNOME Files ephemeral portal handles.
        if (!allowedTargets.isNullOrEmpty()) {
            val snapshot = X11ClipboardReader.captureAllowlistedClipboard(allowedTargets)
            if (snapshot != null && !snapshot.isEmpty()) {
                val direct = LinuxDirectSnapshotTransferable(snapshot)
                lastObservedTransferable = direct
                val capturedSource = source
                captureConsumer.submit {
                    pasteConsumer.consume(
                        DesktopReadTransferable(direct),
                        PasteSourceContext(source = capturedSource, remote = false),
                    )
                }
                return
            }
        }

        val preloadedImages = preloadNativeImageTarget(allowedTargets)
        if (preloadedImages.isNotEmpty() && isPureImageSelection(allowedTargets)) {
            val (mimeType, bytes) = preloadedImages.entries.first()
            val direct = LinuxDirectBytesTransferable(mimeType, bytes)
            lastObservedTransferable = direct
            val capturedSource = source
            captureConsumer.submit {
                pasteConsumer.consume(
                    DesktopReadTransferable(direct),
                    PasteSourceContext(source = capturedSource, remote = false),
                )
            }
            return
        }

        val contents =
            controlUtils.linearBackoffUntilValid(
                initTime = 20L,
                maxTime = 1000L,
                isValidResult = ::isValidContents,
            ) {
                getPasteboardContentsBySafe()
            }
        if (!isValidContents(contents)) {
            logger.warn { "Clipboard contents still invalid after backoff; this change may be lost" }
        }
        if (!isSelfPublishedTransferable(contents) && contents != lastObservedTransferable) {
            contents?.let {
                lastObservedTransferable = it
                val capturedSource = source
                captureConsumer.submit {
                    val pasteTransferable =
                        DesktopReadTransferable(
                            LinuxLargePayloadTransferable(
                                delegate = correctHtmlEncoding(it),
                                preloadedTargets = preloadedImages,
                            ),
                        )
                    pasteConsumer.consume(
                        pasteTransferable,
                        PasteSourceContext(source = capturedSource, remote = false),
                    )
                }
            }
        }
    }

    private fun preloadNativeImageTarget(targets: List<String>?): Map<String, ByteArray> {
        val (canonicalMime, exactTarget) = selectPreloadableImageTarget(targets) ?: return emptyMap()
        val bytes = X11ClipboardReader.readClipboardTarget(exactTarget) ?: return emptyMap()
        return mapOf(canonicalMime to bytes)
    }

    /**
     * AWT exposes `text/html` only through a `charset=Unicode` (UTF-16) flavor,
     * so html published in any other encoding (e.g. UTF-8 from IntelliJ / JBR)
     * arrives mojibaked. Re-read the raw `text/html` bytes straight from the
     * X11 selection and decode them with proper charset detection, overriding
     * just that flavor. Falls back to the original transferable on any failure.
     *
     * Known tradeoff: this raw read happens after AWT captured [transferable]
     * (the readiness probe plus backoff in [onChange] can add up to a few
     * seconds, plus the dispatch of the consumer coroutine this runs in), so a
     * copy performed inside
     * that window would pair the newer clipboard's html with the older entry's
     * other flavors. The window is narrow and the result is still well-formed
     * html, so we accept it — there is no reliable cheap equivalence check
     * between html and the other flavors, and a false mismatch would silently
     * reintroduce the mojibake this fix exists to remove.
     */
    private fun correctHtmlEncoding(transferable: Transferable): Transferable =
        runCatching {
            if (!LinuxHtmlCorrectingTransferable.supportsHtml(transferable)) {
                logger.debug { "correctHtmlEncoding: transferable has no text/html flavor, skipping" }
                return transferable
            }
            val htmlBytes = X11ClipboardReader.readClipboardHtml()
            if (htmlBytes == null) {
                logger.warn {
                    "correctHtmlEncoding: X11 read returned null, falling back to AWT value (may be mojibaked)"
                }
                return transferable
            }
            val knownCharset =
                htmlBytes.charsetName?.let { name ->
                    runCatching { Charset.forName(name) }.getOrNull()
                }
            val html = HtmlClipboardDecoder.decode(htmlBytes.bytes, knownCharset)
            logger.debug { "correctHtmlEncoding: corrected html prefix=${html.take(120)}" }
            LinuxHtmlCorrectingTransferable(transferable, html)
        }.getOrElse { e ->
            logger.warn(e) { "Failed to correct html clipboard encoding" }
            transferable
        }

    @Synchronized
    override fun start() {
        if (job?.isActive != true) {
            job = run()
        }
    }

    @Synchronized
    override fun stop() {
        job?.cancel()
        configManager.updateConfig("lastPasteboardChangeCount", changeCount)
    }

    override suspend fun shutdown() {
        stop()
        captureConsumer.close()
        super.shutdown()
    }
}
