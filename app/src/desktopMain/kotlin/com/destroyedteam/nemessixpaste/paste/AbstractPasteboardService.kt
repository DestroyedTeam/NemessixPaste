package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onFailure
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.Transferable

private object PasteboardCommitRejectedException :
    IllegalStateException("Clipboard publication ownership expired before commit")

abstract class AbstractPasteboardService :
    PasteboardService,
    ClipboardOwner {

    abstract var ownerTransferable: Transferable?

    abstract val systemClipboard: Clipboard

    abstract val appWindowManager: AppWindowManager

    abstract val notificationManager: NotificationManager

    abstract val pasteConsumer: TransferableConsumer

    abstract val pasteProducer: TransferableProducer

    abstract val soundService: SoundService

    abstract val currentPaste: CurrentPaste

    abstract val sourceExclusionService: DesktopSourceExclusionService

    override val remotePasteboardChannel: Channel<suspend () -> Result<Unit?>> = Channel(Channel.CONFLATED)

    override val serviceScope = namedScope(ioDispatcher, "AbstractPasteboardService")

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
                writePasteboard(pasteItem, it)
                ownerTransferable = it
                owner = true
                id?.let {
                    currentPaste.setPasteId(id, updateCreateTime)
                }
            }
        }.onFailure { e ->
            logger.error(e) { "tryWritePasteboard error" }
        }

    override suspend fun tryWritePasteboard(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
        updateCreateTime: Boolean,
        commit: PasteboardCommit?,
    ): Result<Unit?> {
        val produced =
            runCatching {
                pasteProducer.produce(pasteData, localOnly, primary) as? DesktopWriteTransferable
            }.onFailure { e ->
                logger.error(e) { "tryWritePasteboard produce error" }
            }.getOrElse { return Result.failure(it) }
                ?: return Result.success(null)

        val publish = {
            writePasteboard(pasteData, produced)
            ownerTransferable = produced
            owner = true
            currentPaste.publishPasteId(pasteData.id)
        }
        val published =
            runCatching {
                commit?.publish(publish) ?: run {
                    publish()
                    true
                }
            }.onFailure { e ->
                logger.error(e) { "tryWritePasteboard publish error" }
            }.getOrElse { return Result.failure(it) }

        if (!published) return Result.failure(PasteboardCommitRejectedException)

        return runCatching {
            if (updateCreateTime) currentPaste.pasteDao.updateCreateTime(pasteData.id)
        }.onFailure { e ->
            logger.error(e) { "tryWritePasteboard post-commit error" }
        }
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
