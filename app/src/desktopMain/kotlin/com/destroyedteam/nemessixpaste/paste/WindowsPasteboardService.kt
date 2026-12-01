package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.WINDOWS_MAX_NATIVE_PNG_BYTES
import com.destroyedteam.nemessixpaste.platform.windows.WindowClipboard
import com.destroyedteam.nemessixpaste.platform.windows.WindowsPastePublication
import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.destroyedteam.nemessixpaste.platform.windows.isValidPngPayload
import com.destroyedteam.nemessixpaste.platform.windows.tagWindowsClipboardWrite
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.utils.cpuDispatcher
import com.destroyedteam.nemessixpaste.utils.getControlUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser.MSG
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.Transferable
import kotlin.time.Duration.Companion.seconds

class WindowsPasteboardService(
    override val appWindowManager: DesktopAppWindowManager,
    override val configManager: CommonConfigManager,
    override val currentPaste: CurrentPaste,
    override val notificationManager: NotificationManager,
    override val pasteConsumer: TransferableConsumer,
    override val pasteProducer: TransferableProducer,
    override val pasteReleaseService: PasteReleaseService,
    private val platform: Platform,
    override val soundService: SoundService,
    override val sourceExclusionService: DesktopSourceExclusionService,
    private val userDataPathProvider: UserDataPathProvider,
) : AbstractPasteboardService(),
    User32.WNDPROC {
    override val logger: KLogger = KotlinLogging.logger {}

    private val controlUtils = getControlUtils()

    private val desktopConfigManager = configManager as DesktopConfigManager

    @Volatile
    private var changeCount = configManager.getCurrentConfig().lastPasteboardChangeCount

    @Volatile
    override var owner = false

    @Volatile
    override var ownerTransferable: Transferable? = null

    override val systemClipboard: Clipboard = Toolkit.getDefaultToolkit().systemClipboard

    private val serviceConsumerScope = namedScope(cpuDispatcher, "WindowsPasteboardService")

    // Single-consumer pipeline (#4793): the message-thread callback only records events;
    // this worker coalesces bursts, takes one snapshot per burst, and consumes serially.
    private val pipeline =
        ClipboardEventPipeline<Transferable>(
            currentSequence = { User32.INSTANCE.GetClipboardSequenceNumber() },
            takeSnapshot = { event ->
                if (sourceExclusionService.isExcluded(event.source)) {
                    logger.debug { "Ignoring excluded source: ${event.source}" }
                    null
                } else {
                    // The AWT snapshot is a blocking native read (retried on failure);
                    // keep it off the CPU worker pool.
                    withContext(ioDispatcher) {
                        controlUtils.exponentialBackoffUntilValid(
                            initTime = 20L,
                            maxTime = 1000L,
                            isValidResult = ::isValidContents,
                        ) {
                            getPasteboardContentsBySafe()?.let { contents ->
                                // Keep our in-process owner object recognizable so the consume
                                // stage still ignores our own write. External clipboard snapshots
                                // overlay AWT-normalized text with bytes from this same sequence.
                                if (contents == ownerTransferable) {
                                    contents
                                } else {
                                    WindowClipboard.withFidelitySnapshot(contents)
                                }
                            }
                        }
                    }
                }
            },
            consume = { contents, event ->
                if (contents != ownerTransferable) {
                    ownerTransferable = contents
                    val pasteTransferable = DesktopReadTransferable(contents)
                    // in windows, we don't know if the pasteboard is local or remote
                    pasteConsumer.consume(
                        pasteTransferable,
                        PasteSourceContext(source = event.source, remote = false),
                    )
                }
            },
        )

    private var job: Job? = null
    private var viewer: HWND? = null
    private val event =
        Kernel32.INSTANCE.CreateEvent(
            null,
            false,
            false,
            null,
        )

    init {
        startRemotePasteboardListener()
    }

    private fun run() {
        viewer =
            User32.INSTANCE.CreateWindowEx(
                0,
                "STATIC",
                "",
                0,
                0,
                0,
                0,
                0,
                null,
                0,
                0,
                null,
            )
        if (platform.is64bit()) {
            User32.INSTANCE.SetWindowLongPtr(
                viewer,
                User32.GWL_WNDPROC,
                this,
            )
        } else {
            User32.INSTANCE.SetWindowLong(
                viewer,
                User32.GWL_WNDPROC,
                this,
            )
        }
        if (User32.INSTANCE.AddClipboardFormatListener(viewer)) {
            logger.info { "Clipboard format listener registered" }
        } else {
            logger.error {
                "AddClipboardFormatListener failed, err=${Kernel32.INSTANCE.GetLastError()}"
            }
        }
        val msg = MSG()
        val handles = arrayOf(event)
        while (true) {
            val result: Int =
                User32.INSTANCE.MsgWaitForMultipleObjects(
                    handles.size,
                    handles,
                    false,
                    Kernel32.INFINITE,
                    User32.QS_ALLINPUT,
                )

            if (result == Kernel32.WAIT_OBJECT_0) {
                User32.INSTANCE.RemoveClipboardFormatListener(viewer)
                User32.INSTANCE.DestroyWindow(viewer)
                return
            }
            if (result != Kernel32.WAIT_OBJECT_0 + handles.size) {
                // Serious problem!
                break
            }
            while (User32.INSTANCE.PeekMessage(
                    msg,
                    null,
                    0,
                    0,
                    User32.PM_REMOVE,
                )
            ) {
                User32.INSTANCE.TranslateMessage(msg)
                User32.INSTANCE.DispatchMessage(msg)
            }
        }
    }

    override fun lostOwnership(
        clipboard: Clipboard?,
        contents: Transferable?,
    ) {
        owner = false
    }

    override fun start() {
        if (job?.isActive != true) {
            pipeline.startCapture(serviceConsumerScope)
            job =
                serviceScope.launch(CoroutineName("WindowsPasteboardService")) {
                    val firstChange =
                        changeCount ==
                            configManager
                                .getCurrentConfig()
                                .lastPasteboardChangeCount
                    if (firstChange &&
                        !configManager
                            .getCurrentConfig()
                            .enableSkipPreLaunchPasteboardContent
                    ) {
                        pipeline.onEvent(
                            sequence = User32.INSTANCE.GetClipboardSequenceNumber(),
                            source = null,
                        )
                    }
                    run()
                }
        }
    }

    override fun stop() {
        Kernel32.INSTANCE.SetEvent(event)
        // Only capture stops here: the pipeline's consumer keeps draining snapshots that
        // were already taken, so a consume in the middle of persisting is not cancelled.
        pipeline.stopCapture()
        job?.cancel()
        configManager.updateConfig("lastPasteboardChangeCount", changeCount)
    }

    override suspend fun shutdown() {
        stop()
        pipeline.close(gracePeriod = 3.seconds)
    }

    override fun callback(
        hWnd: HWND?,
        uMsg: Int,
        uParam: WPARAM?,
        lParam: LPARAM?,
    ): Int {
        if (uMsg == User32.WM_CLIPBOARDUPDATE) {
            runCatching {
                val clipboardSequenceNumber = User32.INSTANCE.GetClipboardSequenceNumber()
                if (changeCount != clipboardSequenceNumber) {
                    changeCount = clipboardSequenceNumber
                    // Sample the source at event time so it stays bound to this sequence;
                    // no clipboard read happens on the message thread.
                    val source =
                        runCatching {
                            appWindowManager.getCurrentActiveAppName()
                        }.getOrNull()
                    pipeline.onEvent(clipboardSequenceNumber, source)
                }
            }
            return 0
        }
        return User32.INSTANCE.DefWindowProc(hWnd, uMsg, uParam, lParam).toInt()
    }

    override suspend fun tryWritePasteboard(
        id: Long?,
        pasteItem: PasteItem,
        localOnly: Boolean,
        updateCreateTime: Boolean,
    ): Result<Unit?> =
        withContext(ioDispatcher) {
            super.tryWritePasteboard(id, pasteItem, localOnly, updateCreateTime)
        }

    override suspend fun tryWritePasteboard(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
        updateCreateTime: Boolean,
        commit: PasteboardCommit?,
    ): Result<Unit?> =
        withContext(ioDispatcher) {
            super.tryWritePasteboard(pasteData, localOnly, primary, updateCreateTime, commit)
        }

    override fun publishClipboard(
        commit: PasteboardCommit?,
        publish: () -> Unit,
    ): Boolean =
        WindowsPastePublication.shared.exclusive {
            // Rich production and post-commit DAO work are outside this publication boundary.
            super.publishClipboard(commit, publish)
        }

    override fun writePasteboard(
        pasteItem: PasteItem,
        transferable: DesktopWriteTransferable,
    ) {
        val unicodeText = (pasteItem as? PasteText)?.text
        val html = (pasteItem as? PasteHtml)?.html
        val pngBytes = resolveSinglePngBytes(pasteItem)
        val legacyText =
            if (desktopConfigManager.getCurrentConfig().legacySoftwareCompatibility) {
                unicodeText
            } else {
                null
            }
        val expectedOwnershipNonce = prepareWindowsWrite(transferable)

        super.writePasteboard(pasteItem, transferable)
        WindowsPastePublication.shared.recordWrite(expectedOwnershipNonce)
        if (expectedOwnershipNonce == null) return

        WindowClipboard.supplementFidelityFormats(
            expectedSequenceNumber = User32.INSTANCE.GetClipboardSequenceNumber(),
            expectedOwnershipNonce = expectedOwnershipNonce,
            unicodeText = unicodeText,
            html = html,
            ansiText = legacyText,
            pngBytes = pngBytes,
        )
    }

    override fun writePasteboard(
        pasteData: PasteData,
        transferable: DesktopWriteTransferable,
    ) {
        val pasteAppearItems = pasteData.getPasteAppearItems()
        val text = (pasteAppearItems.firstOrNull { it is PasteText } as? PasteText)?.text
        val html = (pasteAppearItems.firstOrNull { it is PasteHtml } as? PasteHtml)?.html
        val pngBytes = resolveSinglePngBytes(pasteAppearItems.firstOrNull { it is ImagesPasteItem })
        val ansiText = text.takeIf { desktopConfigManager.getCurrentConfig().legacySoftwareCompatibility }
        val expectedOwnershipNonce = prepareWindowsWrite(transferable)

        super.writePasteboard(pasteData, transferable)
        WindowsPastePublication.shared.recordWrite(expectedOwnershipNonce)
        if (expectedOwnershipNonce == null) return

        WindowClipboard.supplementFidelityFormats(
            expectedSequenceNumber = User32.INSTANCE.GetClipboardSequenceNumber(),
            expectedOwnershipNonce = expectedOwnershipNonce,
            unicodeText = text,
            html = html,
            ansiText = ansiText,
            pngBytes = pngBytes,
        )
    }

    private fun resolveSinglePngBytes(pasteItem: PasteItem?): ByteArray? {
        val imagesItem = pasteItem as? ImagesPasteItem ?: return null
        val file =
            imagesItem
                .getFilePaths(userDataPathProvider)
                .singleOrNull()
                ?.toFile()
                ?: return null
        if (!file.isFile || !file.extension.equals("png", ignoreCase = true)) return null
        val size = file.length()
        if (size <= 0L || size > WINDOWS_MAX_NATIVE_PNG_BYTES) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf(::isValidPngPayload)
    }

    private fun prepareWindowsWrite(transferable: DesktopWriteTransferable): ByteArray? =
        runCatching {
            tagWindowsClipboardWrite(transferable)
        }.onFailure { error ->
            logger.error(error) {
                "Failed to attach clipboard ownership nonce; publishing AWT payload without native overlay"
            }
        }.getOrNull()
}
