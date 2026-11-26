package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class MacShelfMetadataAsyncTest {
    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    @Test
    fun metadataAndRichPreviewsActuallyShareTheSameTwoWorkerPermits() =
        runBlocking {
            val caller = Thread.currentThread()
            val release = CountDownLatch(1)
            val twoStarted = CountDownLatch(2)
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val calls = AtomicInteger()

            fun work() {
                assertTrue(Thread.currentThread() !== caller)
                assertFalse(SwingUtilities.isEventDispatchThread())
                calls.incrementAndGet()
                val count = active.incrementAndGet()
                peak.accumulateAndGet(count, ::maxOf)
                twoStarted.countDown()
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                } finally {
                    active.decrementAndGet()
                }
            }
            val metadata =
                (0..3).map {
                    async(start = CoroutineStart.UNDISPATCHED) {
                        SidePreviewCaches.getMacShelfContentSummary(
                            data(
                                paths(1) {
                                    work()
                                    "report.pdf"
                                },
                            ),
                        )
                    }
                }
            val reader =
                mockk<PasteItemReader> {
                    every { getText(any()) } answers {
                        work()
                        "existing rich text"
                    }
                }
            val rich =
                async(start = CoroutineStart.UNDISPATCHED) {
                    SidePreviewCaches.getRichTextPreview(
                        createRtfPasteItem(rtf = "{\\rtf1 phase1b-shared-permits}"),
                        reader,
                    )
                }
            try {
                assertTrue(twoStarted.await(5, TimeUnit.SECONDS))
                assertEquals(2, active.get())
                assertEquals(2, calls.get())
                release.countDown()
                withTimeout(5000) {
                    metadata.awaitAll()
                    rich.await()
                }
                assertEquals(5, calls.get())
                assertEquals(2, peak.get())
                println("PHASE1B shared permits: peak=${peak.get()}, calls=${calls.get()}")
            } finally {
                release.countDown()
                metadata.forEach { it.cancel() }
                rich.cancel()
                (metadata + rich).joinAll()
            }
        }

    @Test
    fun cancellationDuringARealTraversalStopsBeforeTheNextPathAndReleasesItsPermit() =
        runBlocking {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val reads = AtomicInteger()
            val source =
                paths(1_000_000) { index ->
                    reads.incrementAndGet()
                    if (index == 2) {
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                    }
                    "report.pdf"
                }
            val job =
                async(start = CoroutineStart.UNDISPATCHED) { SidePreviewCaches.getMacShelfContentSummary(data(source)) }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                job.cancel()
                release.countDown()
                assertFailsWith<CancellationException> { job.await() }
                assertEquals(3, reads.get())
                println("PHASE1B traversal cancelled: pathReads=${reads.get()}")
                withTimeout(5000) {
                    assertEquals(
                        1,
                        SidePreviewCaches.getMacShelfContentSummary(data(listOf("report.pdf"))).knownAttachmentCount,
                    )
                }
            } finally {
                release.countDown()
                job.cancel()
                job.join()
            }
        }

    @Test
    fun cancellingAQueuedRequestNeverReadsItsMetadata() =
        runBlocking {
            val entered = CountDownLatch(2)
            val release = CountDownLatch(1)
            val queuedReads = AtomicInteger()
            val blockers =
                (0..1).map {
                    async(start = CoroutineStart.UNDISPATCHED) {
                        SidePreviewCaches.getMacShelfContentSummary(
                            data(
                                paths(1) {
                                    entered.countDown()
                                    assertTrue(release.await(5, TimeUnit.SECONDS))
                                    "report.pdf"
                                },
                            ),
                        )
                    }
                }
            val queued =
                async(start = CoroutineStart.UNDISPATCHED) {
                    SidePreviewCaches.getMacShelfContentSummary(
                        data(
                            paths(1) {
                                queuedReads.incrementAndGet()
                                "report.pdf"
                            },
                        ),
                    )
                }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                queued.cancel()
                assertFailsWith<CancellationException> { queued.await() }
                release.countDown()
                withTimeout(5000) { blockers.awaitAll() }
                assertEquals(0, queuedReads.get())
                println("PHASE1B queued cancellation: pathReads=${queuedReads.get()}")
            } finally {
                release.countDown()
                blockers.forEach { it.cancel() }
                queued.cancel()
                (blockers + queued).joinAll()
            }
        }

    @Test
    fun giantNamesAndHugeListsAreBoundedBeforeSubstringHashOrMapGrowth() =
        runBlocking {
            val reads = AtomicInteger()
            val bulk =
                paths(Int.MAX_VALUE) { index ->
                    reads.incrementAndGet()
                    "file-$index.pdf"
                }
            val bulkSummary = SidePreviewCaches.getMacShelfContentSummary(data(bulk))
            assertTrue(bulkSummary.metadataWasTruncated)
            assertFalse(bulkSummary.isFileCountComplete)
            assertTrue(bulkSummary.knownAttachmentCount in 1..64)
            assertTrue(reads.get() <= 65)
            assertTrue(bulkSummary.metadataBudgetBytes <= MAC_SHELF_METADATA_BUDGET_BYTES)
            assertEquals(0, bulkSummary.remainingAttachmentCount)
            val speech = macShelfAccessibleSummary(bulkSummary, 2, DesktopCopywriter("en"))
            assertTrue(speech.contains("at least"))
            assertTrue(speech.contains("total and remaining unknown"))
            assertFalse(speech.contains("more"))
            val giant = "n".repeat(1_000_000) + "😀.pdf"
            val giantSummary = SidePreviewCaches.getMacShelfContentSummary(data(listOf(giant)))
            assertTrue(giantSummary.metadataWasTruncated)
            assertTrue(giantSummary.hasUnknownFileRepresentations)
            assertTrue(giantSummary.attachments.isEmpty())
            assertEquals(0, giantSummary.remainingAttachmentCount)
            assertTrue(giantSummary.metadataBudgetBytes <= MAC_SHELF_METADATA_BUDGET_BYTES)
            assertEquals(320, macShelfDisplayBasename(giant).length)
            assertEquals(1_000_006, giant.length)
            println(
                "PHASE1B bounded metadata: reads=${reads.get()}, known=${bulkSummary.knownAttachmentCount}, " +
                    "budget=${bulkSummary.metadataBudgetBytes}, giantBudget=${giantSummary.metadataBudgetBytes}",
            )
        }

    @Test
    fun composeReplacementAndHideCancelOldRequestsWithoutPublishingStaleNames() {
        val oldEntered = CountDownLatch(1)
        val oldRelease = CountDownLatch(1)
        val hiddenEntered = CountDownLatch(1)
        val hiddenRelease = CountDownLatch(1)
        val old =
            data(
                paths(1) {
                    assertFalse(SwingUtilities.isEventDispatchThread())
                    oldEntered.countDown()
                    assertTrue(oldRelease.await(5, TimeUnit.SECONDS))
                    "old.pdf"
                },
                "old.pdf",
            )
        // Deliberately the same id/hash: only real content-object identity distinguishes these.
        val replacement = data(listOf("new.pdf"), "new.pdf")
        val current = mutableStateOf(old)
        val visible = mutableStateOf(true)
        val observed = ConcurrentLinkedQueue<String>()
        val scene =
            edt {
                ImageComposeScene(226, 118) {
                    CompositionLocalProvider(LocalShelfRuntimeTarget provides "macos") {
                        if (visible.value) {
                            val result = rememberMacShelfMetadata(current.value)
                            SideEffect {
                                result
                                    ?.summary
                                    ?.attachments
                                    ?.firstOrNull()
                                    ?.name
                                    ?.let(observed::add)
                            }
                        }
                    }
                }
            }
        try {
            settle(scene)
            assertTrue(oldEntered.await(5, TimeUnit.SECONDS))
            edt { current.value = replacement }
            await(scene) { "new.pdf" in observed }
            oldRelease.countDown()
            settle(scene)
            assertFalse("old.pdf" in observed)
            edt {
                current.value =
                    data(
                        paths(1) {
                            hiddenEntered.countDown()
                            assertTrue(hiddenRelease.await(5, TimeUnit.SECONDS))
                            "hidden.pdf"
                        },
                        "hidden.pdf",
                    )
            }
            settle(scene)
            assertTrue(hiddenEntered.await(5, TimeUnit.SECONDS))
            edt { visible.value = false }
            settle(scene)
            hiddenRelease.countDown()
            settle(scene)
            assertFalse("hidden.pdf" in observed)
            println("PHASE1B Compose lifecycle: observed=${observed.toSet()}")
        } finally {
            oldRelease.countDown()
            hiddenRelease.countDown()
            edt { scene.close() }
        }
    }

    @Test
    fun metadataSchedulingGuardIsNegativeForEveryWindowsLinuxHiddenAndUnloadedCase() {
        for (target in listOf("macos", "windows", "linux-generic")) {
            for (state in listOf(PasteState.LOADED, PasteState.LOADING, PasteState.DELETED)) {
                for (shown in listOf(false, true)) {
                    for (visible in listOf(false, true)) {
                        assertEquals(
                            target == "macos" && state == PasteState.LOADED && shown && visible,
                            shouldLoadMacShelfMetadata(target, state, shown, visible, PasteType.TEXT_TYPE),
                        )
                    }
                }
            }
        }
        assertFalse(shouldLoadMacShelfMetadata("macos", PasteState.LOADED, true, true, PasteType.COLOR_TYPE))
    }

    private fun paths(
        size: Int,
        read: (Int) -> String,
    ): List<String> =
        object : AbstractList<String>() {
            override val size = size

            override fun get(index: Int): String = read(index)
        }

    private fun data(
        paths: List<String>,
        name: String = "report.pdf",
    ): PasteData =
        MacShelfTestFixtures.history(
            createTextPasteItem(text = "body"),
            FilesPasteItem(
                identifiers = listOf("application/x-java-file-list"),
                count = paths.size.toLong(),
                hash = "same-hash",
                size = 8,
                basePath = null,
                relativePathList = paths,
                fileInfoTreeMap = mapOf(name to SingleFileInfoTree(8, "file")),
            ),
        )

    private fun settle(scene: ImageComposeScene) =
        edt {
            Snapshot.sendApplyNotifications()
            repeat(3) { scene.render(System.nanoTime()).close() }
        }

    private fun await(
        scene: ImageComposeScene,
        ready: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            settle(scene)
            if (ready()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("Async Mac metadata did not settle")
    }

    private fun <T> edt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
