package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.sound.SoundService
import io.github.oshai.kotlinlogging.KotlinLogging
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PasteboardCommitApiTest {
    private class Service : AbstractPasteboardService() {
        override val logger = KotlinLogging.logger {}
        override var ownerTransferable: Transferable? = null
        override var owner = false
        override val systemClipboard = Clipboard("in-memory QA clipboard")
        override val appWindowManager = mockk<AppWindowManager>(relaxed = true)
        override val notificationManager = mockk<NotificationManager>(relaxed = true)
        override val pasteConsumer = mockk<TransferableConsumer>()
        override val pasteProducer = mockk<TransferableProducer>()
        override val soundService = mockk<SoundService>()
        override val currentPaste = mockk<CurrentPaste>(relaxed = true)
        override val sourceExclusionService = mockk<DesktopSourceExclusionService>()
        override val configManager = mockk<CommonConfigManager>(relaxed = true)
        override val pasteReleaseService = mockk<PasteReleaseService>()

        override fun start() = Unit

        override fun stop() = Unit

        override fun lostOwnership(
            clipboard: Clipboard?,
            contents: Transferable?,
        ) = Unit
    }

    @Test
    fun `both service APIs preserve committed success when recency maintenance fails`() =
        runTest {
            for (singleItem in listOf(false, true)) {
                val service = Service()
                val data = mockk<PasteData> { every { id } returns 7 }
                val item = mockk<PasteItem>()
                val transferable =
                    DesktopWriteTransferable(linkedMapOf<DataFlavor, Any>(DataFlavor.stringFlavor to "QA"))
                coEvery { service.pasteProducer.produce(data, true, true) } returns transferable
                coEvery { service.pasteProducer.produce(item, true) } returns transferable
                coEvery {
                    service.currentPaste.pasteDao.updateCreateTime(7)
                } throws
                    IllegalStateException("QA DAO unavailable")
                val result =
                    if (singleItem) {
                        service.tryWritePasteboard(7, item, true, true)
                    } else {
                        service.tryWritePasteboard(data, true, true, true, PasteboardCommit.IMMEDIATE)
                    }
                assertEquals(Unit, result.getOrThrow())
                assertEquals("QA", service.systemClipboard.getContents(null).getTransferData(DataFlavor.stringFlavor))
            }
        }

    @Test
    fun `both service APIs propagate DAO cancellation instead of copy failure`() =
        runTest {
            for (singleItem in listOf(false, true)) {
                val service = Service()
                val data = mockk<PasteData> { every { id } returns 7 }
                val item = mockk<PasteItem>()
                val transferable =
                    DesktopWriteTransferable(linkedMapOf<DataFlavor, Any>(DataFlavor.stringFlavor to "QA"))
                coEvery { service.pasteProducer.produce(data, true, true) } returns transferable
                coEvery { service.pasteProducer.produce(item, true) } returns transferable
                coEvery {
                    service.currentPaste.pasteDao.updateCreateTime(7)
                } throws
                    CancellationException("QA cancelled")
                assertFailsWith<CancellationException> {
                    if (singleItem) {
                        service.tryWritePasteboard(7, item, true, true)
                    } else {
                        service.tryWritePasteboard(data, true, true, true, PasteboardCommit.IMMEDIATE)
                    }
                }
            }
        }
}
