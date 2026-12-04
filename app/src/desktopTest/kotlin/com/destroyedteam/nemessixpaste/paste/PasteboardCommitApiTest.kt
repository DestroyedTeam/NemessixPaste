package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.sound.SoundService
import io.github.oshai.kotlinlogging.KotlinLogging
import io.mockk.coEvery
import io.mockk.coVerify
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
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PasteboardCommitApiTest {
    private class Service(
        private val onBeforeClipboardWrite: ((Service) -> Unit)? = null,
    ) : AbstractPasteboardService() {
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
        override val pasteReleaseService = mockk<PasteReleaseService>(relaxed = true)

        override fun start() = Unit

        override fun stop() = Unit

        override fun writePasteboard(
            pasteData: PasteData,
            transferable: DesktopWriteTransferable,
        ) {
            onBeforeClipboardWrite?.invoke(this)
            super.writePasteboard(pasteData, transferable)
        }

        override fun writePasteboard(
            pasteItem: PasteItem,
            transferable: DesktopWriteTransferable,
        ) {
            onBeforeClipboardWrite?.invoke(this)
            super.writePasteboard(pasteItem, transferable)
        }

        fun checkSelfPublished(contents: Transferable?): Boolean = isSelfPublishedTransferable(contents)
    }

    @Test
    fun `both service APIs preserve committed success when recency maintenance fails`() =
        runTest {
            for (singleItem in listOf(false, true)) {
                val service = Service()
                val data =
                    mockk<PasteData> {
                        every { id } returns 7
                        every { pasteType } returns PasteType.TEXT_TYPE.type
                        every { hash } returns "qa-hash"
                    }
                val item =
                    mockk<PasteItem> {
                        every { getPasteType() } returns PasteType.TEXT_TYPE
                        every { hash } returns "qa-hash"
                    }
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
                val data =
                    mockk<PasteData> {
                        every { id } returns 7
                        every { pasteType } returns PasteType.TEXT_TYPE.type
                        every { hash } returns "qa-hash"
                    }
                val item =
                    mockk<PasteItem> {
                        every { getPasteType() } returns PasteType.TEXT_TYPE
                        every { hash } returns "qa-hash"
                    }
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

    @Test
    fun `ownership is established before clipboard write and stale lostOwnership cannot clobber newer write`() =
        runTest {
            var ownerDuringWrite = false
            var observedOwnerDuringWrite: Transferable? = null
            val service =
                Service {
                    ownerDuringWrite = it.owner
                    observedOwnerDuringWrite = it.ownerTransferable
                }
            val data1 =
                mockk<PasteData> {
                    every { id } returns 1
                    every { pasteType } returns PasteType.TEXT_TYPE.type
                    every { hash } returns "hash-1"
                }
            val data2 =
                mockk<PasteData> {
                    every { id } returns 2
                    every { pasteType } returns PasteType.TEXT_TYPE.type
                    every { hash } returns "hash-2"
                }
            val transferable1 =
                DesktopWriteTransferable(linkedMapOf<DataFlavor, Any>(DataFlavor.stringFlavor to "first"))
            val transferable2 =
                DesktopWriteTransferable(linkedMapOf<DataFlavor, Any>(DataFlavor.stringFlavor to "second"))
            coEvery { service.pasteProducer.produce(data1, true, true) } returns transferable1
            coEvery { service.pasteProducer.produce(data2, true, true) } returns transferable2

            service.tryWritePasteboard(data1, localOnly = true, primary = true, updateCreateTime = false).getOrThrow()
            assertTrue(ownerDuringWrite, "owner must be true BEFORE systemClipboard.setContents fires OS events")
            assertSame(transferable1, observedOwnerDuringWrite)
            assertTrue(service.checkSelfPublished(transferable1))
            coVerify(exactly = 1) {
                service.pasteReleaseService.recordLocalOnlySelfWrite(PasteType.TEXT_TYPE.type, "hash-1")
            }

            service.tryWritePasteboard(data2, localOnly = true, primary = true, updateCreateTime = false).getOrThrow()
            assertTrue(service.owner)
            assertSame(transferable2, service.ownerTransferable)

            // Simulate AWT's async EDT lostOwnership callback for transferable1 arriving AFTER transferable2 published.
            service.lostOwnership(service.systemClipboard, transferable1)
            assertTrue(service.owner, "stale lostOwnership for an earlier transferable must NOT clear current owner")
            assertTrue(service.checkSelfPublished(transferable2))

            // Real external clipboard takeover fires lostOwnership for the current transferable2.
            service.lostOwnership(service.systemClipboard, transferable2)
            assertFalse(service.owner, "lostOwnership for the active transferable must clear owner")
        }
}
