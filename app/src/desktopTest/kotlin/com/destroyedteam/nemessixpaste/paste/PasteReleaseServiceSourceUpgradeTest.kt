package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.task.TaskBuilder
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okio.Path
import okio.Path.Companion.toPath
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PasteReleaseServiceSourceUpgradeTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "mac-local-node",
            appVersion = "0.3.4",
            appRevision = "test",
            userName = "tester",
        )

    private val searchContentService =
        object : SearchContentService {
            override fun createSearchContent(
                source: String?,
                searchContentList: List<String>,
            ): String =
                (
                    listOfNotNull(source?.lowercase()) +
                        searchContentList.map { it.lowercase() }
                ).joinToString(" ")

            override fun createSearchTerms(queryString: String): List<String> =
                queryString.trim().split("\\s+".toRegex()).filter {
                    it.isNotBlank()
                }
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

    private class ImmediateTaskSubmitter : TaskSubmitter {
        val builder = RecordingTaskBuilder()

        override suspend fun submit(block: suspend TaskBuilder.() -> Unit) {
            builder.block()
        }
    }

    private inner class Fixture {
        val root = Files.createTempDirectory("np-source-upgrade-").toString().toPath()
        val paths = mockk<UserDataPathProvider>(relaxed = true)
        val taskSubmitter = ImmediateTaskSubmitter()
        val currentPaste = mockk<CurrentPaste>(relaxed = true)
        val database = createDatabase(TestDriverFactory())
        private val pasteItemReader = DefaultPasteItemReader()

        init {
            every { paths.getUserDataPath() } returns root
            every { paths.resolve(null, any<AppFileType>()) } answers { root.resolve(secondArg<AppFileType>().name) }
            every { paths.resolve(any<Path>(), any<String>(), any<Boolean>(), any<Boolean>()) } answers {
                firstArg<Path>().resolve(secondArg<String>())
            }
        }

        val pasteDao =
            SqlPasteDao(
                appInfo = appInfo,
                database = database,
                pasteItemReader = pasteItemReader,
                searchContentService = searchContentService,
                taskSubmitter = taskSubmitter,
                userDataPathProvider = paths,
            )

        val service =
            PasteReleaseService(
                commonConfigManager = mockk(relaxed = true),
                currentPaste = currentPaste,
                database = database,
                notificationManager = mockk(relaxed = true),
                pasteDao = pasteDao,
                pasteItemReader = pasteItemReader,
                pasteProcessPlugins = emptyList(),
                pastePullCursorManager = mockk(relaxed = true),
                searchContentService = searchContentService,
                syncRuntimeInfoDao = mockk(relaxed = true),
                taskSubmitter = taskSubmitter,
                userDataPathProvider = paths,
            )

        fun activeCount(): Long =
            database.pasteDatabaseQueries
                .getActiveCount()
                .executeAsOne()

        val syncTaskCount: Int get() = taskSubmitter.builder.syncTaskCount.get()

        val renderingTaskCount: Int get() = taskSubmitter.builder.renderingTaskCount.get()

        suspend fun createLoadingRecord(
            source: String?,
            createTime: Long,
        ): Long =
            pasteDao.createPasteData(
                PasteData(
                    appInstanceId = appInfo.appInstanceId,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.INVALID_TYPE.type,
                    source = source,
                    size = 0L,
                    hash = "",
                    createTime = createTime,
                    pasteState = PasteState.LOADING,
                ),
            )
    }

    private val fixtures = mutableListOf<Fixture>()

    private fun newFixture(): Fixture = Fixture().also { fixtures.add(it) }

    @AfterTest
    fun cleanupFixtures() {
        fixtures.forEach { java.io.File(it.root.toString()).deleteRecursively() }
    }

    @Test
    fun `shouldUpgradeLocalDedupSource upgrades fallback and emulator sources within window`() {
        val baseTime = 1_700_000_000_000L
        val incomingSource = "Nexus Droid · AVD_KR_Seoul"
        val upgradeableSources =
            listOf(
                "NemessixPaste",
                "nemessixpaste",
                "dev.nexus.paste",
                null,
                "",
                "   ",
                "unbundled.qemu-system-aarch64",
                "qemu-system-x86_64",
                "com.google.android.emulator",
                "com.android.emulator",
                "emulator",
                "unbundled.emulator",
                "Android Emulator",
            )

        for (existingSource in upgradeableSources) {
            assertTrue(
                PasteReleaseService.shouldUpgradeLocalDedupSource(
                    existingSource = existingSource,
                    incomingSource = incomingSource,
                    existingCreateTime = baseTime,
                    incomingCreateTime = baseTime + 860L,
                ),
                "Expected source='$existingSource' to upgrade to '$incomingSource'",
            )
        }
    }

    @Test
    fun `shouldUpgradeLocalDedupSource does not overwrite real apps or existing explicit Nexus Droid source`() {
        val baseTime = 1_700_000_000_000L
        val incomingSource = "Nexus Droid · AVD_KR_Seoul"
        val protectedSources =
            listOf(
                "Safari",
                "Notes",
                "Visual Studio Code",
                "Nexus Droid · Pixel_8",
                "com.apple.Safari",
                "unbundled.python3",
            )

        for (existingSource in protectedSources) {
            assertFalse(
                PasteReleaseService.shouldUpgradeLocalDedupSource(
                    existingSource = existingSource,
                    incomingSource = incomingSource,
                    existingCreateTime = baseTime,
                    incomingCreateTime = baseTime + 860L,
                ),
                "Expected source='$existingSource' to remain protected",
            )
        }
    }

    @Test
    fun `shouldUpgradeLocalDedupSource rejects non-Nexus-Droid or malformed incoming sources`() {
        val baseTime = 1_700_000_000_000L
        val invalidIncomingSources =
            listOf(
                "Safari",
                "NemessixPaste",
                "Nexus Droid · ",
                "Nexus Droid ·   ",
                "Nexus Droid",
                null,
                "",
            )

        for (incomingSource in invalidIncomingSources) {
            assertFalse(
                PasteReleaseService.shouldUpgradeLocalDedupSource(
                    existingSource = "NemessixPaste",
                    incomingSource = incomingSource,
                    existingCreateTime = baseTime,
                    incomingCreateTime = baseTime + 860L,
                ),
                "Expected incomingSource='$incomingSource' to be rejected",
            )
        }
    }

    @Test
    fun `shouldUpgradeLocalDedupSource enforces upgrade window and handles both timestamp orderings`() {
        val baseTime = 1_700_000_000_000L
        val windowMs = PasteReleaseService.NEXUS_DROID_SOURCE_UPGRADE_WINDOW.inWholeMilliseconds

        // Incoming slightly later than existing (normal QEMU-before-Nexus-Droid race)
        assertTrue(
            PasteReleaseService.shouldUpgradeLocalDedupSource(
                existingSource = "NemessixPaste",
                incomingSource = "Nexus Droid · AVD_KR_Seoul",
                existingCreateTime = baseTime,
                incomingCreateTime = baseTime + 860L,
            ),
        )
        // Incoming slightly earlier than existing within window
        assertTrue(
            PasteReleaseService.shouldUpgradeLocalDedupSource(
                existingSource = "unbundled.qemu-system-aarch64",
                incomingSource = "Nexus Droid · AVD_KR_Seoul",
                existingCreateTime = baseTime,
                incomingCreateTime = baseTime - 500L,
            ),
        )
        // Exact boundary is inclusive
        assertTrue(
            PasteReleaseService.shouldUpgradeLocalDedupSource(
                existingSource = "NemessixPaste",
                incomingSource = "Nexus Droid · AVD_KR_Seoul",
                existingCreateTime = baseTime,
                incomingCreateTime = baseTime + windowMs,
            ),
        )
        assertTrue(
            PasteReleaseService.shouldUpgradeLocalDedupSource(
                existingSource = "NemessixPaste",
                incomingSource = "Nexus Droid · AVD_KR_Seoul",
                existingCreateTime = baseTime,
                incomingCreateTime = baseTime - windowMs,
            ),
        )
        // Outside window in either direction
        assertFalse(
            PasteReleaseService.shouldUpgradeLocalDedupSource(
                existingSource = "NemessixPaste",
                incomingSource = "Nexus Droid · AVD_KR_Seoul",
                existingCreateTime = baseTime,
                incomingCreateTime = baseTime + windowMs + 1L,
            ),
        )
        assertFalse(
            PasteReleaseService.shouldUpgradeLocalDedupSource(
                existingSource = "NemessixPaste",
                incomingSource = "Nexus Droid · AVD_KR_Seoul",
                existingCreateTime = baseTime,
                incomingCreateTime = baseTime - windowMs - 1L,
            ),
        )
    }

    @Test
    fun `releaseLocalPasteData upgrades NemessixPaste fallback source and FTS on Nexus Droid race`() =
        runTest {
            val fixture = newFixture()
            val payload = "reverse-copy payload from Seoul emulator"
            val firstTime = 1_700_000_000_000L
            val secondTime = firstTime + 860L

            val firstId = fixture.createLoadingRecord(source = "NemessixPaste", createTime = firstTime)
            fixture.service.releaseLocalPasteData(
                id = firstId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            val secondId =
                fixture.createLoadingRecord(source = "Nexus Droid · AVD_KR_Seoul", createTime = secondTime)
            fixture.service.releaseLocalPasteData(
                id = secondId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            assertEquals(1L, fixture.activeCount())
            assertNotNull(fixture.pasteDao.getDeletePasteData(secondId))
            assertContentEquals(listOf(secondId), fixture.taskSubmitter.builder.deleteIds)

            val kept = assertNotNull(fixture.pasteDao.getLoadedPasteDataBlock(firstId))
            assertEquals("Nexus Droid · AVD_KR_Seoul", kept.source)
            assertEquals(secondTime, kept.createTime)

            // FTS trigger (PasteData_AU) must index the upgraded source immediately
            val ftsByAvd =
                fixture.pasteDao.searchPasteData(
                    searchTerms = listOf("AVD_KR_Seoul"),
                    limit = 20,
                )
            assertEquals(listOf(firstId), ftsByAvd.map { it.id })

            val ftsByText =
                fixture.pasteDao.searchPasteData(
                    searchTerms = listOf("reverse-copy"),
                    limit = 20,
                )
            assertEquals(listOf(firstId), ftsByText.map { it.id })

            // Within IMAGE_DEDUP_WINDOW: no extra sync or rendering task triggered by the race upgrade
            assertEquals(1, fixture.syncTaskCount)
            assertEquals(1, fixture.renderingTaskCount)
            coVerify(exactly = 2) { fixture.currentPaste.setPasteId(firstId) }
        }

    @Test
    fun `releaseLocalPasteData upgrades unbundled qemu emulator source and FTS on Nexus Droid race`() =
        runTest {
            val fixture = newFixture()
            val payload = "qemu bridge beat nexus droid by 860ms"
            val firstTime = 1_700_000_010_000L
            val secondTime = firstTime + 860L

            val firstId =
                fixture.createLoadingRecord(source = "unbundled.qemu-system-aarch64", createTime = firstTime)
            fixture.service.releaseLocalPasteData(
                id = firstId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            val secondId =
                fixture.createLoadingRecord(source = "Nexus Droid · AVD_KR_Seoul", createTime = secondTime)
            fixture.service.releaseLocalPasteData(
                id = secondId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            assertEquals(1L, fixture.activeCount())
            assertNotNull(fixture.pasteDao.getDeletePasteData(secondId))

            val kept = assertNotNull(fixture.pasteDao.getLoadedPasteDataBlock(firstId))
            assertEquals("Nexus Droid · AVD_KR_Seoul", kept.source)
            assertEquals(secondTime, kept.createTime)

            val ftsByAvd =
                fixture.pasteDao.searchPasteData(
                    searchTerms = listOf("AVD_KR_Seoul"),
                    limit = 20,
                )
            assertEquals(listOf(firstId), ftsByAvd.map { it.id })
            assertEquals(1, fixture.syncTaskCount)
        }

    @Test
    fun `releaseLocalPasteData preserves real app source when identical Nexus Droid payload arrives`() =
        runTest {
            val fixture = newFixture()
            val payload = "copied originally in Safari"
            val firstTime = 1_700_000_020_000L
            val secondTime = firstTime + 860L

            val firstId = fixture.createLoadingRecord(source = "Safari", createTime = firstTime)
            fixture.service.releaseLocalPasteData(
                id = firstId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            val secondId =
                fixture.createLoadingRecord(source = "Nexus Droid · AVD_KR_Seoul", createTime = secondTime)
            fixture.service.releaseLocalPasteData(
                id = secondId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            assertEquals(1L, fixture.activeCount())
            assertNotNull(fixture.pasteDao.getDeletePasteData(secondId))

            val kept = assertNotNull(fixture.pasteDao.getLoadedPasteDataBlock(firstId))
            assertEquals("Safari", kept.source)
            assertEquals(secondTime, kept.createTime)

            val ftsByAvd =
                fixture.pasteDao.searchPasteData(
                    searchTerms = listOf("AVD_KR_Seoul"),
                    limit = 20,
                )
            assertTrue(ftsByAvd.isEmpty())

            val ftsBySafari =
                fixture.pasteDao.searchPasteData(
                    searchTerms = listOf("Safari"),
                    limit = 20,
                )
            assertEquals(listOf(firstId), ftsBySafari.map { it.id })
            assertEquals(1, fixture.syncTaskCount)
        }

    @Test
    fun `releaseLocalPasteData does not upgrade source outside Nexus Droid upgrade window`() =
        runTest {
            val fixture = newFixture()
            val payload = "re-copied much later from emulator"
            val firstTime = 1_700_000_030_000L
            val secondTime =
                firstTime + PasteReleaseService.NEXUS_DROID_SOURCE_UPGRADE_WINDOW.inWholeMilliseconds + 5_000L

            val firstId = fixture.createLoadingRecord(source = "NemessixPaste", createTime = firstTime)
            fixture.service.releaseLocalPasteData(
                id = firstId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            val secondId =
                fixture.createLoadingRecord(source = "Nexus Droid · AVD_KR_Seoul", createTime = secondTime)
            fixture.service.releaseLocalPasteData(
                id = secondId,
                pasteItems = listOf(createTextPasteItem(text = payload)),
                targetAppInstanceIds = null,
            )

            assertEquals(1L, fixture.activeCount())
            assertNotNull(fixture.pasteDao.getDeletePasteData(secondId))

            val kept = assertNotNull(fixture.pasteDao.getLoadedPasteDataBlock(firstId))
            assertEquals("NemessixPaste", kept.source)
            assertEquals(secondTime, kept.createTime)
            assertEquals(2, fixture.syncTaskCount)
        }
}
