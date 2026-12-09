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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.Transferable
import java.nio.charset.StandardCharsets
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

    @Volatile
    private var lastObservedTransferable: Transferable? = null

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
                    val isNexusDroidOrigin = IntByReference()
                    val isConcealed = IntByReference()
                    MacosApi.INSTANCE
                        .getPasteboardChangeCount(changeCount, remote, isNemessixPaste, isNexusDroidOrigin, isConcealed)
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

                                if (isConcealed.value != 0) {
                                    logger.debug { "Ignoring concealed/transient pasteboard change" }
                                } else if (isNemessixPaste.value != 0) {
                                    logger.debug { "Ignoring nemessixpaste change" }
                                } else {
                                    val droidOrigin =
                                        if (isNexusDroidOrigin.value != 0) {
                                            readNexusDroidOrigin(changeCount)
                                        } else {
                                            null
                                        }
                                    var source: String? =
                                        droidOrigin?.sourceLabel
                                            ?: controlUtils
                                                .ensureMinExecutionTime(delayTime = 20) {
                                                    appWindowManager.getCurrentActiveAppName()
                                                }.getOrNull()

                                    // On the initial clipboard read after launch, ignore NemessixPaste
                                    // as the apparent source app to avoid misattributing pre-existing items.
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
                                    if (!isSelfPublishedTransferable(contents) &&
                                        contents != lastObservedTransferable
                                    ) {
                                        contents?.let {
                                            lastObservedTransferable = it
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

    private fun readNexusDroidOrigin(expectedChangeCount: Int): NexusDroidOrigin? {
        val size = IntByReference()
        val pointer =
            MacosApi.INSTANCE.copyPasteboardBinary(
                expectedChangeCount,
                "dev.nexus.droid.origin",
                size,
            ) ?: return null
        return try {
            if (size.value <= 0 || size.value > 4096) return null
            val json = pointer.getByteArray(0, size.value).toString(StandardCharsets.UTF_8)
            parseNexusDroidOrigin(json)
        } finally {
            Native.free(Pointer.nativeValue(pointer))
        }
    }

    override fun writePasteboard(
        pasteItem: com.destroyedteam.nemessixpaste.paste.item.PasteItem,
        transferable: DesktopWriteTransferable,
        localOnly: Boolean,
    ) {
        val preWriteChangeCount = currentPasteboardChangeCount()
        super.writePasteboard(pasteItem, transferable, localOnly)
        val postWriteChangeCount = currentPasteboardChangeCount()
        if (localOnly &&
            postWriteChangeCount != preWriteChangeCount &&
            MacosApi.INSTANCE.markPasteboardOriginMarkers(postWriteChangeCount) == 0
        ) {
            logger.warn { "Failed to stamp pasteboard origin markers" }
        }
    }

    override fun writePasteboard(
        pasteData: PasteData,
        transferable: DesktopWriteTransferable,
        localOnly: Boolean,
    ) {
        val preWriteChangeCount = currentPasteboardChangeCount()
        super.writePasteboard(pasteData, transferable, localOnly)
        val postWriteChangeCount = currentPasteboardChangeCount()
        if (localOnly &&
            postWriteChangeCount != preWriteChangeCount &&
            MacosApi.INSTANCE.markPasteboardOriginMarkers(postWriteChangeCount) == 0
        ) {
            logger.warn { "Failed to stamp pasteboard origin markers" }
        }
    }

    private fun currentPasteboardChangeCount(): Int =
        MacosApi.INSTANCE.getPasteboardChangeCount(
            -1,
            IntByReference(),
            IntByReference(),
            IntByReference(),
            IntByReference(),
        )

    override suspend fun shutdown() {
        stop()
        captureConsumer.close()
    }
}

internal data class NexusDroidOrigin(
    val avdName: String,
    val kind: String?,
) {
    val sourceLabel: String get() = "Nexus Droid · $avdName"
}

@Serializable
private data class NexusDroidOriginWire(
    val avdName: String,
    val kind: String? = null,
    val ts: Long? = null,
)

private val nexusDroidOriginJson =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

internal fun parseNexusDroidOrigin(rawJson: String): NexusDroidOrigin? {
    val wire =
        runCatching { nexusDroidOriginJson.decodeFromString<NexusDroidOriginWire>(rawJson) }
            .getOrNull() ?: return null
    val avdName = sanitizeAvdName(wire.avdName) ?: return null
    return NexusDroidOrigin(avdName = avdName, kind = wire.kind)
}

internal fun sanitizeAvdName(value: String): String? {
    val sanitized =
        value
            .filter { character ->
                character.code !in 0x00..0x1F &&
                    character.code != 0x7F &&
                    character.code !in 0x202A..0x202E &&
                    character.code !in 0x2066..0x2069 &&
                    character != '/' &&
                    character != '\\'
            }.trim()
            .replace("..", "")
            .take(64)
            .trim()
    return sanitized.takeIf { it.isNotBlank() }
}
