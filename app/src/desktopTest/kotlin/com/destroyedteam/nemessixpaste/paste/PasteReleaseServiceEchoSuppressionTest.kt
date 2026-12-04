package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.TestAppConfig
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.sync.PastePullCursorManager
import com.destroyedteam.nemessixpaste.task.TaskBuilder
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasteReleaseServiceEchoSuppressionTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "linux-node",
            appVersion = "0.2.1",
            appRevision = "test",
            userName = "tester",
        )

    private val searchContentService =
        object : SearchContentService {
            override fun createSearchContent(
                source: String?,
                searchContentList: List<String>,
            ): String =
                (listOfNotNull(source?.lowercase()) + searchContentList.map { it.lowercase() })
                    .joinToString(" ")

            override fun createSearchTerms(queryString: String): List<String> =
                queryString.trim().split("\\s+".toRegex()).filter { it.isNotBlank() }
        }

    private class RecordingTaskBuilder : TaskBuilder {
        val deleteIds = CopyOnWriteArrayList<Long>()
        val syncTaskCount = AtomicInteger(0)
        val renderingTaskCount = AtomicInteger(0)

        override fun addDelayedDeletePasteTask(
            id: Long,
            delayMillis: Long,
        ): TaskBuilder = this

        override fun addDeletePasteTasks(ids: List<Long>): TaskBuilder {
            deleteIds.addAll(ids)
            return this
        }

        override fun addPullFileTask(
            id: Long,
            remotePasteDataId: Long,
        ): TaskBuilder = this

        override fun addSyncTask(
            id: Long,
            fileSize: Long,
            appInstanceId: String,
            targetAppInstanceIds: Set<String>?,
        ): TaskBuilder {
            syncTaskCount.incrementAndGet()
            return this
        }

        override fun addRelaySyncTask(
            id: Long,
            appInstanceId: String,
        ): TaskBuilder = this

        override fun addPullIconTask(
            id: Long,
            existIconFile: Boolean,
        ): TaskBuilder = this

        override fun addRenderingTask(
            id: Long,
            pasteType: PasteType,
        ): TaskBuilder {
            renderingTaskCount.incrementAndGet()
            return this
        }
    }

    private inner class Harness(
        initialNowMs: Long = DateUtils.nowEpochMilliseconds(),
    ) {
        var nowMs: Long = initialNowMs
        val database = createDatabase(TestDriverFactory())
        val tasks = RecordingTaskBuilder()
        val taskSubmitter =
            object : TaskSubmitter {
                override suspend fun submit(block: suspend TaskBuilder.() -> Unit) {
                    tasks.block()
                }
            }
        val pasteItemReader = DefaultPasteItemReader()
        val userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true)
        val pasteDao =
            SqlPasteDao(
                appInfo = appInfo,
                database = database,
                pasteItemReader = pasteItemReader,
                searchContentService = searchContentService,
                taskSubmitter = taskSubmitter,
                userDataPathProvider = userDataPathProvider,
            )
        val currentPaste = mockk<CurrentPaste>(relaxed = true)
        val pastePullCursorManager = mockk<PastePullCursorManager>(relaxed = true)
        val configManager =
            mockk<CommonConfigManager>(relaxed = true).also {
                every { it.getCurrentConfig() } returns TestAppConfig(maxNonFilePasteSize = 8)
            }
        val service =
            PasteReleaseService(
                commonConfigManager = configManager,
                currentPaste = currentPaste,
                database = database,
                notificationManager = mockk(relaxed = true),
                pasteDao = pasteDao,
                pasteItemReader = pasteItemReader,
                pasteProcessPlugins = emptyList(),
                pastePullCursorManager = pastePullCursorManager,
                searchContentService = searchContentService,
                syncRuntimeInfoDao = mockk(relaxed = true),
                taskSubmitter = taskSubmitter,
                userDataPathProvider = userDataPathProvider,
                nowMillis = { nowMs },
            )
    }

    @Test
    fun `local capture matching recent remote local-only self-write is suppressed and never synced back`() =
        runTest {
            val h = Harness()
            val item = createTextPasteItem(text = "synced-from-macos")
            val remotePaste =
                PasteData(
                    appInstanceId = "macos-node",
                    pasteAppearItem = item,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    source = "Vivaldi",
                    size = item.size,
                    hash = item.hash,
                    createTime = h.nowMs,
                    remote = true,
                )

            var wroteToClipboard = false
            h.service
                .releaseRemotePasteData(remotePaste) {
                    h.service.recordLocalOnlySelfWrite(it.pasteType, it.hash)
                    wroteToClipboard = true
                }.getOrThrow()
            assertTrue(wroteToClipboard)
            assertEquals(0, h.tasks.syncTaskCount.get())

            // Simulate XWayland / Wayland clipboard manager stripping LocalOnlyFlavor 25ms later
            // and firing two burst local captures of the exact same payload on Linux.
            h.nowMs += 25L
            repeat(2) {
                val echoId =
                    h.pasteDao.createPasteData(
                        PasteData(
                            appInstanceId = appInfo.appInstanceId,
                            pasteAppearItem = null,
                            pasteCollection = PasteCollection(emptyList()),
                            pasteType = PasteType.TEXT_TYPE.type,
                            source = "NemessixPaste",
                            size = 0L,
                            hash = "",
                            createTime = h.nowMs,
                            remote = false,
                        ),
                        PasteState.LOADING,
                    )
                h.service.releaseLocalPasteData(echoId, listOf(item), targetAppInstanceIds = null)
                assertNull(h.pasteDao.getLoadedPasteDataBlock(echoId), "echo capture must be discarded")
                assertTrue(echoId in h.tasks.deleteIds)
            }
            assertEquals(0, h.tasks.syncTaskCount.get(), "suppressed self-write echo must NEVER trigger sync")

            // Capturing a different local item clears the self-write suppression window immediately.
            h.nowMs += 500L
            val otherItem = createTextPasteItem(text = "fresh-linux-copy")
            val otherId =
                h.pasteDao.createPasteData(
                    PasteData(
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = null,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.TEXT_TYPE.type,
                        source = "Terminal",
                        size = 0L,
                        hash = "",
                        createTime = h.nowMs,
                        remote = false,
                    ),
                    PasteState.LOADING,
                )
            h.service.releaseLocalPasteData(otherId, listOf(otherItem), targetAppInstanceIds = null)
            assertNotNull(h.pasteDao.getLoadedPasteDataBlock(otherId))
            assertEquals(1, h.tasks.syncTaskCount.get())

            // Re-copying the original text AFTER another copy is intentional and must succeed.
            h.nowMs += 500L
            val intentionalRecopyId =
                h.pasteDao.createPasteData(
                    PasteData(
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = null,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.TEXT_TYPE.type,
                        source = "Terminal",
                        size = 0L,
                        hash = "",
                        createTime = h.nowMs,
                        remote = false,
                    ),
                    PasteState.LOADING,
                )
            h.service.releaseLocalPasteData(intentionalRecopyId, listOf(item), targetAppInstanceIds = null)
            assertNotNull(h.pasteDao.getLoadedPasteDataBlock(intentionalRecopyId))
            assertEquals(2, h.tasks.syncTaskCount.get())
        }

    @Test
    fun `remote echo matching recent local copy is discarded even under cross-VM clock skew`() =
        runTest {
            val h = Harness()
            val item = createTextPasteItem(text = "copied-on-macos")
            val localId =
                h.pasteDao.createPasteData(
                    PasteData(
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = null,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.TEXT_TYPE.type,
                        source = "Vivaldi",
                        size = 0L,
                        hash = "",
                        createTime = h.nowMs,
                        remote = false,
                    ),
                    PasteState.LOADING,
                )
            h.service.releaseLocalPasteData(localId, listOf(item), targetAppInstanceIds = null)
            assertNotNull(h.pasteDao.getLoadedPasteDataBlock(localId))

            // 150ms later on local wall clock, an unpatched peer with a 30-second skewed clock
            // echoes the exact same payload back.
            h.nowMs += 150L
            val skewedPeerTime = h.nowMs - 30_000L
            val echoedRemote =
                PasteData(
                    appInstanceId = "unpatched-peer",
                    pasteAppearItem = item,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    source = "NemessixPaste",
                    size = item.size,
                    hash = item.hash,
                    createTime = skewedPeerTime,
                    remote = true,
                )

            var wroteToClipboard = false
            h.service.releaseRemotePasteData(echoedRemote) { wroteToClipboard = true }.getOrThrow()
            assertFalse(wroteToClipboard, "discarded cross-device echo must not touch clipboard")
            assertEquals(
                listOf(localId),
                h.pasteDao.getSameHashPasteDataIds(item.hash, PasteType.TEXT_TYPE.type, -1L),
            )
            coVerify(exactly = 1) {
                h.pastePullCursorManager.persistDiscardedMaxCreateTime(
                    appInstanceId = "unpatched-peer",
                    createTime = skewedPeerTime,
                )
            }

            // Once the dedup window elapses (> 5s), an explicit remote copy from that peer is accepted.
            h.nowMs += PasteReleaseService.IMAGE_DEDUP_WINDOW.inWholeMilliseconds + 1_000L
            val laterRemote = echoedRemote.copy(createTime = h.nowMs)
            h.service.releaseRemotePasteData(laterRemote) { wroteToClipboard = true }.getOrThrow()
            assertTrue(wroteToClipboard)
            assertEquals(
                2,
                h.pasteDao.getSameHashPasteDataIds(item.hash, PasteType.TEXT_TYPE.type, -1L).size,
            )
        }

    @Test
    fun `unwritten batch items do not suppress local copies and cross-peer skewed echoes are discarded`() =
        runTest {
            val h = Harness()
            val itemA = createTextPasteItem(text = "batch-item-a")
            val itemB = createTextPasteItem(text = "batch-item-b")
            val remoteA =
                PasteData(
                    appInstanceId = "peer-b",
                    pasteAppearItem = itemA,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    source = "Notes",
                    size = itemA.size,
                    hash = itemA.hash,
                    createTime = h.nowMs - 45_000L, // Peer B clock is 45s behind
                    remote = true,
                )
            val remoteB =
                PasteData(
                    appInstanceId = "peer-b",
                    pasteAppearItem = itemB,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    source = "Notes",
                    size = itemB.size,
                    hash = itemB.hash,
                    createTime = h.nowMs - 44_000L,
                    remote = true,
                )

            // Batch release: only remoteB is written to OS clipboard; remoteA uses no-op callback.
            h.service
                .releaseRemotePasteDataList(listOf(remoteA, remoteB)) { last ->
                    h.service.releaseRemotePasteData(last) {
                        h.service.recordLocalOnlySelfWrite(it.pasteType, it.hash)
                    }
                    Result.success(Unit)
                }.getOrThrow()

            // 1. Peer C (clock 40s ahead!) echoes remoteA 200ms later -> must be discarded despite 85s skew.
            h.nowMs += 200L
            val peerCEcho =
                remoteA.copy(
                    appInstanceId = "peer-c",
                    source = "NemessixPaste",
                    createTime = h.nowMs + 40_000L,
                )
            var wroteEcho = false
            h.service.releaseRemotePasteData(peerCEcho) { wroteEcho = true }.getOrThrow()
            assertFalse(wroteEcho, "cross-peer skewed echo must be discarded using local arrival time")

            // 2. User intentionally copies itemA locally right away -> must NOT be falsely suppressed
            // because remoteA was never written to the OS clipboard!
            val localAId =
                h.pasteDao.createPasteData(
                    PasteData(
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = null,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.TEXT_TYPE.type,
                        source = "Terminal",
                        size = 0L,
                        hash = "",
                        createTime = h.nowMs,
                        remote = false,
                    ),
                    PasteState.LOADING,
                )
            h.service.releaseLocalPasteData(localAId, listOf(itemA), targetAppInstanceIds = null)
            assertNotNull(h.pasteDao.getLoadedPasteDataBlock(localAId))
            assertEquals(1, h.tasks.syncTaskCount.get())
        }

    @Test
    fun `leaked internal managed file URI echoes are discarded remotely and locally`() =
        runTest {
            val h = Harness()
            val leakedLinuxUri =
                "file:///home/npqa/.local/share/.nemessixpaste/images/" +
                    "B95D47BF-F9D6-5CFB-A746-DA3B419C3C63/2026-12-04/201/" +
                    "3d3929e2-aac9-4668-8319-8907343d1bf0.png"
            val leakedMacUri =
                "file:///Users/alice/Library/Application%20Support/NemessixPaste/images/" +
                    "75d337eefe1b/2026-12-04/99/shot%201.png"
            val leakedWinUri =
                "file:///C:/Users/alice/AppData/Local/NemessixPaste/files/" +
                    "B95D47BF-F9D6-5CFB-A746-DA3B419C3C63/2026-12-04/12/doc.pdf"

            assertTrue(PasteReleaseService.isInternalManagedMediaFileUri(leakedLinuxUri))
            assertTrue(PasteReleaseService.isInternalManagedMediaFileUri("$leakedLinuxUri\r\n"))
            assertTrue(PasteReleaseService.isInternalManagedMediaFileUri(leakedMacUri))
            assertTrue(PasteReleaseService.isInternalManagedMediaFileUri(leakedWinUri))
            // Normal user file:// URIs and https URLs must never be rejected.
            assertFalse(PasteReleaseService.isInternalManagedMediaFileUri("file:///Users/alice/Desktop/screenshot.png"))
            assertFalse(
                PasteReleaseService.isInternalManagedMediaFileUri(
                    "file:///Users/alice/Projects/NemessixPaste/README.md",
                ),
            )
            assertFalse(
                PasteReleaseService.isInternalManagedMediaFileUri(
                    "https://example.com/NemessixPaste/images/a/2026-12-04/1/x.png",
                ),
            )

            // 1. Remote leaked URL from an unpatched Linux peer must be discarded and NEVER touch clipboard.
            val urlItem = createUrlPasteItem(url = leakedLinuxUri)
            val leakedRemote =
                PasteData(
                    appInstanceId = "unpatched-linux-v020",
                    pasteAppearItem = urlItem,
                    pasteCollection = PasteCollection(listOf(createTextPasteItem(text = "$leakedLinuxUri\r\n"))),
                    pasteType = PasteType.URL_TYPE.type,
                    source = "NemessixPaste",
                    size = urlItem.size,
                    hash = urlItem.hash,
                    createTime = h.nowMs,
                    remote = true,
                )
            var wroteToClipboard = false
            h.service.releaseRemotePasteData(leakedRemote) { wroteToClipboard = true }.getOrThrow()
            assertFalse(wroteToClipboard, "leaked remote internal URI must never overwrite user's live image clipboard")
            assertTrue(
                h.pasteDao.getSameHashPasteDataIds(urlItem.hash, PasteType.URL_TYPE.type, -1L).isEmpty(),
                "leaked remote internal URI must not be saved to history",
            )
            coVerify(exactly = 1) {
                h.pastePullCursorManager.persistDiscardedMaxCreateTime(
                    appInstanceId = "unpatched-linux-v020",
                    createTime = h.nowMs,
                )
            }

            // 2. Local stripped-flavor capture turning a recent local-only image write into a file:// URL must be suppressed.
            h.service.recordLocalOnlySelfWrite(PasteType.IMAGE_TYPE.type, "image-content-hash-123")
            h.nowMs += 30L
            val localEchoId =
                h.pasteDao.createPasteData(
                    PasteData(
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = null,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.URL_TYPE.type,
                        source = "NemessixPaste",
                        size = 0L,
                        hash = "",
                        createTime = h.nowMs,
                        remote = false,
                    ),
                    PasteState.LOADING,
                )
            h.service.releaseLocalPasteData(localEchoId, listOf(urlItem), targetAppInstanceIds = null)
            assertNull(
                h.pasteDao.getLoadedPasteDataBlock(localEchoId),
                "local leaked internal URI echo must be discarded",
            )
            assertEquals(0, h.tasks.syncTaskCount.get())
        }

    @Test
    fun `remote IMAGE_TYPE echo matching recent local screenshot is discarded even under clock skew`() =
        runTest {
            val h = Harness()
            val imgItem =
                createImagesPasteItem(
                    identifiers = listOf("image/png"),
                    relativePathList = listOf("linux-node/2026-12-04/1/shot.png"),
                    fileInfoTreeMap = mapOf("shot.png" to SingleFileInfoTree(4096L, "img-sha-1")),
                )
            val localId =
                h.pasteDao.createPasteData(
                    PasteData(
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = null,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.IMAGE_TYPE.type,
                        source = "iShot",
                        size = 0L,
                        hash = "",
                        createTime = h.nowMs,
                        remote = false,
                    ),
                    PasteState.LOADING,
                )
            h.service.releaseLocalPasteData(localId, listOf(imgItem), targetAppInstanceIds = null)
            assertNotNull(h.pasteDao.getLoadedPasteDataBlock(localId))

            h.nowMs += 200L
            val skewedRemoteImage =
                PasteData(
                    appInstanceId = "vm-peer",
                    pasteAppearItem = imgItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.IMAGE_TYPE.type,
                    source = "Parallels Control Center",
                    size = imgItem.size,
                    hash = imgItem.hash,
                    createTime = h.nowMs - 120_000L,
                    remote = true,
                )
            var wroteToClipboard = false
            h.service.releaseRemotePasteData(skewedRemoteImage) { wroteToClipboard = true }.getOrThrow()
            assertFalse(wroteToClipboard, "echoed remote image must be discarded before pull or clipboard write")
            assertEquals(
                listOf(localId),
                h.pasteDao.getSameHashPasteDataIds(imgItem.hash, PasteType.IMAGE_TYPE.type, -1L),
            )
            coVerify(exactly = 1) {
                h.pastePullCursorManager.persistDiscardedMaxCreateTime(
                    appInstanceId = "vm-peer",
                    createTime = h.nowMs - 120_000L,
                )
            }
        }
}
