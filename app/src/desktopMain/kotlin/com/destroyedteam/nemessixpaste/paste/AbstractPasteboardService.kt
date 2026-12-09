package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.flow.firstOrNull
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.Transferable

private object PasteboardCommitRejectedException :
    IllegalStateException("Clipboard publication ownership expired before commit")

abstract class AbstractPasteboardService :
    PasteboardService,
    ClipboardOwner {

    abstract var ownerTransferable: Transferable?

    @Volatile
    protected var lastPublishedTransferable: Transferable? = null

    abstract val systemClipboard: Clipboard

    abstract val appWindowManager: AppWindowManager

    abstract val notificationManager: NotificationManager

    abstract val pasteConsumer: TransferableConsumer

    abstract val pasteProducer: TransferableProducer

    abstract val soundService: SoundService

    abstract val currentPaste: CurrentPaste

    abstract val sourceExclusionService: DesktopSourceExclusionService

    @Volatile
    protected var currentWriteLocalOnly: Boolean = false

    override val remotePasteboardChannel: Channel<suspend () -> Result<Unit?>> = Channel(Channel.CONFLATED)

    override val serviceScope = namedScope(ioDispatcher, "AbstractPasteboardService")

    protected fun isSelfPublishedTransferable(contents: Transferable?): Boolean =
        contents != null && (contents === ownerTransferable || contents === lastPublishedTransferable)

    override fun lostOwnership(
        clipboard: Clipboard?,
        contents: Transferable?,
    ) {
        // AWT delivers lostOwnership asynchronously on the EDT when a newer
        // setContents() replaces our own previous transferable. Never clear
        // ownership of the current self-write because of a stale callback.
        if (contents == null || contents === ownerTransferable) {
            owner = false
        }
    }

    fun isValidContents(contents: Transferable?): Boolean =
        contents != null && contents.transferDataFlavors.isNotEmpty()

    fun getPasteboardContentsBySafe(): Transferable? =
        runCatching {
            systemClipboard.getContents(null)
        }.onFailure { e ->
            logger.error(e) { "getContentsBySafe error" }
        }.getOrNull()

    override suspend fun tryWritePasteboard(
        id: Long?,
        pasteItem: PasteItem,
        localOnly: Boolean,
        updateCreateTime: Boolean,
    ): Result<Unit?> =
        runCatching {
            pasteProducer.produce(pasteItem, localOnly)?.let {
                it as DesktopWriteTransferable
                if (localOnly && pasteItem.hash.isNotEmpty()) {
                    pasteReleaseService.recordLocalOnlySelfWrite(
                        pasteType = pasteItem.getPasteType().type,
                        hash = pasteItem.hash,
                    )
                }
                publishClipboard(null) {
                    val previousOwner = ownerTransferable
                    val wasOwner = owner
                    ownerTransferable = it
                    lastPublishedTransferable = it
                    owner = true
                    try {
                        currentWriteLocalOnly = localOnly
                        try {
                            writePasteboard(pasteItem, it)
                        } finally {
                            currentWriteLocalOnly = false
                        }
                    } catch (error: Throwable) {
                        if (ownerTransferable === it) {
                            ownerTransferable = previousOwner
                            owner = wasOwner
                        }
                        throw error
                    }
                    id?.let(currentPaste::publishPasteId)
                }
                maintainCommittedPasteboard(
                    update = { if (id != null && updateCreateTime) currentPaste.pasteDao.updateCreateTime(id) },
                    onFailure = { logger.error(it) { "tryWritePasteboard post-commit maintenance error" } },
                )
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            logger.error(e) { "tryWritePasteboard error" }
        }

    override suspend fun tryWritePasteboard(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
        updateCreateTime: Boolean,
        commit: PasteboardCommit?,
    ): Result<Unit?> {
        // Background remote sync writes (localOnly=true) are not targeted at the
        // previously focused SearchWindow app — using a stale prevAppName (e.g. Finder)
        // would strip bitmap flavors from synced screenshots.
        val targetAppName =
            if (localOnly) {
                null
            } else {
                runCatching {
                    (appWindowManager as? DesktopAppWindowManager)?.getPrevAppName()?.firstOrNull()
                }.getOrNull()
            }
        val produced =
            runCatching {
                val transferable =
                    if (targetAppName != null) {
                        pasteProducer.produceForTarget(pasteData, localOnly, primary, targetAppName)
                    } else {
                        pasteProducer.produce(pasteData, localOnly, primary)
                    }
                transferable as? DesktopWriteTransferable
            }.onFailure { e ->
                if (e is CancellationException) throw e
                logger.error(e) { "tryWritePasteboard produce error" }
            }.getOrElse { return Result.failure(it) }
                ?: return Result.success(null)

        val publish = {
            val previousOwner = ownerTransferable
            val previousPublished = lastPublishedTransferable
            val wasOwner = owner
            ownerTransferable = produced
            lastPublishedTransferable = produced
            owner = true
            val selfWriteToken =
                if (localOnly && pasteData.hash.isNotEmpty()) {
                    pasteReleaseService.recordLocalOnlySelfWrite(
                        pasteType = pasteData.pasteType,
                        hash = pasteData.hash,
                    )
                } else {
                    0L
                }
            try {
                currentWriteLocalOnly = localOnly
                try {
                    writePasteboard(pasteData, produced)
                } finally {
                    currentWriteLocalOnly = false
                }
            } catch (error: Throwable) {
                pasteReleaseService.removeLocalOnlySelfWrite(selfWriteToken)
                if (ownerTransferable === produced || ownerTransferable === lastPublishedTransferable) {
                    ownerTransferable = previousOwner
                    lastPublishedTransferable = previousPublished
                    owner = wasOwner
                }
                throw error
            }
            currentPaste.publishPasteId(pasteData.id)
        }
        val published =
            runCatching {
                publishClipboard(commit, publish)
            }.onFailure { e ->
                if (e is CancellationException) throw e
                logger.error(e) { "tryWritePasteboard publish error" }
            }.getOrElse { return Result.failure(it) }

        if (!published) return Result.failure(PasteboardCommitRejectedException)

        return runCatching {
            maintainCommittedPasteboard(
                update = { if (updateCreateTime) currentPaste.pasteDao.updateCreateTime(pasteData.id) },
                onFailure = { logger.error(it) { "tryWritePasteboard post-commit maintenance error" } },
            )
        }.onFailure { e ->
            if (e is CancellationException) throw e
            logger.error(e) { "tryWritePasteboard post-commit error" }
        }
    }

    override suspend fun updatePasteRecency(pasteData: PasteData) {
        if (pasteData.id > 0L) currentPaste.pasteDao.updateCreateTime(pasteData.id)
    }

    protected open fun publishClipboard(
        commit: PasteboardCommit?,
        publish: () -> Unit,
    ): Boolean =
        commit?.publish(publish) ?: run {
            publish()
            true
        }

    open fun writePasteboard(
        pasteItem: PasteItem,
        transferable: DesktopWriteTransferable,
    ) {
        systemClipboard.setContents(transferable, this)
    }

    open fun writePasteboard(
        pasteData: PasteData,
        transferable: DesktopWriteTransferable,
    ) {
        systemClipboard.setContents(transferable, this)
    }

    override suspend fun tryWriteRemotePasteboard(pasteData: PasteData): Result<Unit?> =
        pasteReleaseService.releaseRemotePasteData(pasteData) { storePasteData ->
            remotePasteboardChannel
                .trySend {
                    tryWritePasteboard(
                        pasteData = storePasteData,
                        localOnly = true,
                    ).onFailure {
                        notificationManager.sendNotification(
                            title = { copyWriter -> copyWriter.getText("copy_failed") },
                            messageType = MessageType.Error,
                        )
                    }
                }.onFailure { e ->
                    logger.error(e) { "Failed to send remote pasteboard task to channel" }
                }
        }

    override suspend fun tryWriteRemotePasteboardList(pasteDataList: List<PasteData>): Result<Unit?> =
        pasteReleaseService.releaseRemotePasteDataList(pasteDataList, ::tryWriteRemotePasteboard)

    override suspend fun tryWriteRemotePasteboardWithFile(pasteId: Long): Result<Unit?> =
        pasteReleaseService.releaseRemotePasteDataWithFile(pasteId) { storePasteData ->
            remotePasteboardChannel
                .trySend {
                    tryWritePasteboard(
                        pasteData = storePasteData,
                        localOnly = true,
                    ).onFailure {
                        notificationManager.sendNotification(
                            title = { copyWriter -> copyWriter.getText("copy_failed") },
                            messageType = MessageType.Error,
                        )
                    }
                }.onFailure { e ->
                    logger.error(e) { "Failed to send remote pasteboard task to channel" }
                }
        }

    @Synchronized
    override fun toggle() {
        val enablePasteboardListening = configManager.getCurrentConfig().enablePasteboardListening
        if (enablePasteboardListening) {
            stop()
            soundService.disablePasteboardListening()
        } else {
            start()
            soundService.enablePasteboardListening()
        }
        configManager.updateConfig("enablePasteboardListening", !enablePasteboardListening)
    }
}

/** Clipboard publication has succeeded; recency maintenance is not a second paste outcome. */
internal suspend fun maintainCommittedPasteboard(
    update: suspend () -> Unit,
    onFailure: (Exception) -> Unit,
) {
    try {
        update()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        onFailure(error)
    }
}
