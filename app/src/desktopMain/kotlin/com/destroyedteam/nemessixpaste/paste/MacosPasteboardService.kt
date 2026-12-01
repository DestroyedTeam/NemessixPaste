package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.utils.getControlUtils
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.Transferable
import kotlin.time.Duration.Companion.milliseconds

class MacosPasteboardService(
    override val appWindowManager: DesktopAppWindowManager,
    override val configManager: CommonConfigManager,
    override val currentPaste: CurrentPaste,
    override val notificationManager: NotificationManager,
    override val pasteConsumer: TransferableConsumer,
    override val pasteProducer: TransferableProducer,
    override val pasteReleaseService: PasteReleaseService,
    override val soundService: SoundService,
    override val sourceExclusionService: DesktopSourceExclusionService,
    private val syncManager: SyncManager,
) : AbstractPasteboardService() {
    override val logger: KLogger = KotlinLogging.logger {}

    private val controlUtils = getControlUtils()

    private var changeCount = configManager.getCurrentConfig().lastPasteboardChangeCount

    @Volatile
    override var owner = false

    @Volatile
    override var ownerTransferable: Transferable? = null

    override val systemClipboard: Clipboard = Toolkit.getDefaultToolkit().systemClipboard

    private var job: Job? = null

    private val captureConsumer =
        BoundedClipboardConsumer(serviceScope) { error ->
            logger.error(error) { "Failed to consume captured macOS clipboard" }
        }

    init {
        MacosNativeTransferable.registerNativeFormats()
        startRemotePasteboardListener()
    }

    private fun run(): Job {
        return serviceScope.launch(CoroutineName("MacPasteboardService")) {
            var firstRead = true
            while (isActive) {
                runCatching {
                    val remote = IntByReference()
                    val isNemessixPaste = IntByReference()
                    MacosApi.INSTANCE
                        .getPasteboardChangeCount(changeCount, remote, isNemessixPaste)
                        .let { currentChangeCount ->
                            if (changeCount != currentChangeCount) {
                                logger.info { "currentChangeCount $currentChangeCount changeCount $changeCount" }
                                val firstChange =
                                    firstRead &&
                                        changeCount ==
                                        configManager
                                            .getCurrentConfig()
                                            .lastPasteboardChangeCount

                                changeCount = currentChangeCount

                                if (firstChange &&
                                    configManager
                                        .getCurrentConfig()
                                        .enableSkipPreLaunchPasteboardContent
                                ) {
                                    logger.debug { "Ignoring prior pasteboard" }
                                    return@let
                                }

                                if (isNemessixPaste.value != 0) {
                                    logger.debug { "Ignoring nemessixpaste change" }
                                } else {
                                    var source: String? =
                                        controlUtils
                                            .ensureMinExecutionTime(delayTime = 20) {
                                                appWindowManager.getCurrentActiveAppName()
                                            }.getOrNull()

                                    // https://github.com/CrossPaste/crosspaste-desktop/issues/1874
                                    // If it is the first time to read the pasteboard content and the source is NemessixPaste
                                    // we should ignore its source
                                    if (firstChange && source == AppName) {
                                        source = null
                                    }

                                    if (sourceExclusionService.isExcluded(source)) {
                                        logger.debug { "Ignoring excluded source: $source" }
                                        return@let
                                    }

                                    val contents =
                                        controlUtils.exponentialBackoffUntilValid(
                                            initTime = 20L,
                                            maxTime = 1000L,
                                            isValidResult = ::isValidContents,
                                        ) {
                                            getPasteboardContentsBySafe()
                                        }
                                    if (contents != ownerTransferable) {
                                        contents?.let {
                                            ownerTransferable = it
                                            // Capture before launching the asynchronous consumer. The native
                                            // method rejects a clipboard generation changed during AWT loading.
                                            val nativeUrlPointer = MacosApi.INSTANCE.copyPasteboardUrl(changeCount)
                                            val urlContents =
                                                if (nativeUrlPointer != null) {
                                                    try {
                                                        MacosUrlTransferable(it, nativeUrlPointer.getString(0, "UTF-8"))
                                                    } finally {
                                                        Native.free(Pointer.nativeValue(nativeUrlPointer))
                                                    }
                                                } else {
                                                    it
                                                }
                                            val capturedContents =
                                                MacosNativeTransferable.capture(
                                                    urlContents,
                                                    changeCount,
                                                )
                                            val targetAppInstanceIds =
                                                if (remote.value != 0) {
                                                    syncManager
                                                        .getSyncHandlers()
                                                        .filterValues { handler ->
                                                            !handler.currentSyncRuntimeInfo.platform.isApple()
                                                        }.keys
                                                } else {
                                                    null
                                                }
                                            captureConsumer.submit {
                                                val pasteTransferable = DesktopReadTransferable(capturedContents)
                                                pasteConsumer.consume(
                                                    pasteTransferable,
                                                    PasteSourceContext(
                                                        source = source,
                                                        remote = false,
                                                        targetAppInstanceIds = targetAppInstanceIds,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    firstRead = false
                }.onFailure { e ->
                    logger.error(e) { "Failed to consume transferable" }
                }
                delay(280L.milliseconds)
            }
        }
    }

    override fun lostOwnership(
        clipboard: Clipboard?,
        contents: Transferable?,
    ) {
        owner = false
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
    }
}
