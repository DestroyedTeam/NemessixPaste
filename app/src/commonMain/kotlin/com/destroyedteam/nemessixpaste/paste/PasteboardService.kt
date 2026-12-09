package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import io.github.oshai.kotlinlogging.KLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

interface PasteboardService : PasteboardMonitor {

    val logger: KLogger

    var owner: Boolean

    val pasteReleaseService: PasteReleaseService

    val configManager: CommonConfigManager

    val remotePasteboardChannel: Channel<suspend () -> Result<Unit?>>

    val serviceScope: CoroutineScope

    fun startRemotePasteboardListener() {
        serviceScope.launch {
            for (task in remotePasteboardChannel) {
                try {
                    if (configManager.getCurrentConfig().enablePasteboardListening) {
                        task()
                    }
                } catch (e: Exception) {
                    logger.error(e) { "Run write remote pasteboard" }
                }
            }
        }
    }

    suspend fun tryWritePasteboard(
        id: Long? = null,
        pasteItem: PasteItem,
        localOnly: Boolean = false,
        updateCreateTime: Boolean = false,
    ): Result<Unit?>

    suspend fun tryWritePasteboard(
        pasteData: PasteData,
        localOnly: Boolean = false,
        primary: Boolean = configManager.getCurrentConfig().pastePrimaryTypeOnly,
        updateCreateTime: Boolean = false,
        commit: PasteboardCommit? = null,
    ): Result<Unit?>

    /** Updates history recency after a delivery that did not touch the system pasteboard. */
    suspend fun updatePasteRecency(pasteData: PasteData) {}

    suspend fun tryWriteRemotePasteboard(pasteData: PasteData): Result<Unit?>

    suspend fun tryWriteRemotePasteboardList(pasteDataList: List<PasteData>): Result<Unit?>

    suspend fun tryWriteRemotePasteboardWithFile(pasteId: Long): Result<Unit?>
}

/**
 * Publishes an already-produced clipboard payload under a platform ownership guard. Production of
 * rich text/files may suspend, but [publish] itself must remain a short, synchronous commit.
 */
fun interface PasteboardCommit {
    fun publish(action: () -> Unit): Boolean

    companion object {
        val IMMEDIATE =
            PasteboardCommit { action ->
                action()
                true
            }
    }
}
