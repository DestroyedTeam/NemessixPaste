package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.task.TaskBuilder
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okio.Path
import okio.Path.Companion.toPath
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipboardDedupRegressionTest {

    // Eagerly initialize JsonUtils to avoid circular class initialization between
    // PasteItem.Companion (which calls getJsonUtils()) and paste item classes
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "test-instance",
            appVersion = "1.0.0",
            appRevision = "abc",
            userName = "testUser",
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

    // Thread-safe: the concurrent-release test records from parallel coroutines.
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

    private class Fixture {
        val root = Files.createTempDirectory("np-dedup-regression-").toString().toPath()
        val paths = mockk<UserDataPathProvider>()

        init {
            every { paths.resolve(null, any<AppFileType>()) } answers { root.resolve(secondArg<AppFileType>().name) }
            every { paths.resolve(any<Path>(), any<String>(), any<Boolean>(), any<Boolean>()) } answers {
                firstArg<Path>().resolve(secondArg<String>())
            }
            val fs = getFileUtils().fileSystem
            for (type in listOf(AppFileType.IMAGE, AppFileType.FILE)) {
                for (relative in listOf("img/a.png", "owner/day/123/one.png", "owner/day/123/two.png")) {
                    val path = root.resolve(type.name).resolve(relative)
                    fs.createDirectories(path.parent!!)
                    fs.write(path) { write(ByteArray(10)) }
                }
            }
        }

        val taskSubmitter = ImmediateTaskSubmitter()
        val currentPaste = mockk<CurrentPaste>(relaxed = true)
        val database = createDatabase(TestDriverFactory())
        private val pasteItemReader = DefaultPasteItemReader()

        lateinit var pasteDao: SqlPasteDao
        lateinit var service: PasteReleaseService

        fun init(
            appInfo: AppInfo,
            searchContentService: SearchContentService,
        ) {
            pasteDao =
                SqlPasteDao(
                    appInfo = appInfo,
                    database = database,
                    pasteItemReader = pasteItemReader,
                    searchContentService = searchContentService,
                    taskSubmitter = taskSubmitter,
                    userDataPathProvider = paths,
                )
            service =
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
        }
    }

    private val fixtures = mutableListOf<Fixture>()

    private fun newFixture(): Fixture =
        Fixture().apply { init(appInfo, searchContentService) }.also { fixtures.add(it) }

    @AfterTest
    fun cleanupOwnedResources() {
        fixtures.forEach { java.io.File(it.root.toString()).deleteRecursively() }
    }

    private val imageSequence = AtomicInteger(0)

    private fun imageItem(fileHash: String = "file-hash"): ImagesPasteItem {
        val name = "image-" + imageSequence.incrementAndGet() + ".png"
        val path =
            fixtures
                .last()
                .root
                .resolve(AppFileType.IMAGE.name)
                .resolve("owned")
                .resolve(name)
        getFileUtils().fileSystem.createDirectories(path.parent!!)
        getFileUtils().fileSystem.write(path) { write(ByteArray(10)) }
        return createImagesPasteItem(
            identifiers = listOf("image/png"),
            relativePathList = listOf("owned/" + name),
            fileInfoTreeMap = mapOf(name to SingleFileInfoTree(size = 10L, hash = fileHash)),
        )
    }

    private suspend fun Fixture.createLoadedRecord(
        item: PasteItem,
        pasteType: PasteType,
        createTime: Long,
        remote: Boolean = false,
    ): Long =
        pasteDao.createPasteData(
            PasteData(
                appInstanceId = if (remote) "remote-device" else appInfo.appInstanceId,
                pasteAppearItem = item,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = pasteType.type,
                size = item.size,
                hash = item.hash,
                createTime = createTime,
                pasteState = PasteState.LOADED,
                remote = remote,
            ),
        )

    private suspend fun Fixture.createLoadingRecord(createTime: Long = DateUtils.nowEpochMilliseconds()): Long =
        pasteDao.createPasteData(
            PasteData(
                appInstanceId = appInfo.appInstanceId,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.INVALID_TYPE.type,
                size = 0L,
                hash = "",
                createTime = createTime,
                pasteState = PasteState.LOADING,
            ),
        )

    private suspend fun Fixture.existing(
        items: List<PasteItem>,
        time: Long,
        favorite: Boolean = false,
        remote: Boolean = false,
        instance: String = appInfo.appInstanceId,
    ): Long =
        pasteDao.createPasteData(
            PasteData(
                appInstanceId = instance,
                favorite = favorite,
                pasteAppearItem = items.first(),
                pasteCollection = PasteCollection(items.drop(1)),
                pasteType = items.first().getPasteType().type,
                size = items.sumOf { it.size },
                hash = items.first().hash,
                createTime = time,
                pasteState = PasteState.LOADED,
                remote = remote,
            ),
        )

    private suspend fun Fixture.requireReused(
        kept: Long,
        discarded: Long,
    ) {
        assertNotNull(pasteDao.getLoadedPasteDataBlock(kept))
        assertNotNull(assertNotNull(pasteDao.getDeletePasteData(discarded)).pasteAppearItem)
        assertContentEquals(listOf(discarded), taskSubmitter.builder.deleteIds)
        coVerify(exactly = 1) { currentPaste.setPasteId(kept) }
        assertEquals(0, taskSubmitter.builder.renderingTaskCount.get())
    }

    @Test
    fun `identical image after five seconds reuses the original entry`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(imageItem()), now - 60_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(imageItem()), null)
            f.requireReused(kept, id)
            assertTrue(assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept)).createTime >= now)
        }

    @Test
    fun `identical text older than a day reuses the original entry`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val text = createTextPasteItem(text = "  same\tcontent\r\n")
            val kept = f.existing(listOf(text), now - 172_800_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(text), null)
            f.requireReused(kept, id)
        }

    @Test
    fun `regenerated image storage names do not create another content entry`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()

            fun generated(name: String) =
                createImagesPasteItem(
                    identifiers = listOf("image/png"),
                    relativePathList = listOf("owner/day/123/" + name),
                    fileInfoTreeMap = mapOf(name to SingleFileInfoTree(size = 10L, hash = "same-file-bytes")),
                )
            val text = createTextPasteItem(text = "one aggregate")
            val kept = f.existing(listOf(generated("one.png"), text), now - 30_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(generated("two.png"), text), null)
            f.requireReused(kept, id)
        }

    @Test
    fun `same image with different captured text is not discarded inside five seconds`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(imageItem(), createTextPasteItem(text = "first")), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(imageItem(), createTextPasteItem(text = "other")), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }

    @Test
    fun `image only and image plus text are different payloads`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(imageItem()), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(imageItem(), createTextPasteItem(text = "must survive")), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }

    @Test
    fun `same primary text with different rich formatting keeps both payloads`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val text = createTextPasteItem(text = "same")
            val kept = f.existing(listOf(text, createHtmlPasteItem(html = "<b>same</b>")), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(text, createHtmlPasteItem(html = "<i>same</i>")), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }

    @Test
    fun `duplicate preserves the favorite entry and stable id`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val text = createTextPasteItem(text = "favorite")
            val kept = f.existing(listOf(text), now - 20_000, favorite = true)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(text), emptySet())
            f.requireReused(kept, id)
            assertTrue(assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept)).favorite)
            assertEquals(
                0,
                f.taskSubmitter.builder.syncTaskCount
                    .get(),
            )
        }

    @Test
    fun `recopy still creates a sync task for the reused entry`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val text = createTextPasteItem(text = "sync me")
            val kept = f.existing(listOf(text), now - 20_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(text), setOf("peer"))
            f.requireReused(kept, id)
            assertEquals(
                1,
                f.taskSubmitter.builder.syncTaskCount
                    .get(),
            )
        }

    @Test
    fun `newer existing timestamp never moves backwards for an older event`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(imageItem()), now)
            val id = f.createLoadingRecord(now - 10_000)
            f.service.releaseLocalPasteData(id, listOf(imageItem()), emptySet())
            f.requireReused(kept, id)
            assertEquals(now, assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept)).createTime)
        }

    @Test
    fun `concurrent identical image releases commit one active record`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val ids = listOf(f.createLoadingRecord(now), f.createLoadingRecord(now + 10_000))
            ids
                .map { id ->
                    async(Dispatchers.Default) { f.service.releaseLocalPasteData(id, listOf(imageItem()), emptySet()) }
                }.awaitAll()
            assertEquals(1, ids.count { f.pasteDao.getLoadedPasteDataBlock(it) != null })
            assertEquals(1, ids.count { f.pasteDao.getDeletePasteData(it) != null })
        }

    @Test
    fun `different whitespace remains different text`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(createTextPasteItem(text = "a  b")), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(createTextPasteItem(text = "a b")), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
        }

    @Test
    fun `a remote record is not reused as a local resource owner`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(imageItem()), now, remote = true, instance = "remote")
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(imageItem()), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
        }

    private fun generatedImage(name: String) =
        createImagesPasteItem(
            identifiers = listOf("image/png"),
            relativePathList = listOf("owner/day/123/" + name),
            fileInfoTreeMap = mapOf(name to SingleFileInfoTree(size = 10L, hash = "same-file-bytes")),
        )

    @Test
    fun `missing old image resource does not swallow a valid new capture`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            f.existing(listOf(generatedImage("one.png")), now)
            getFileUtils().fileSystem.delete(f.root.resolve(AppFileType.IMAGE.name).resolve("owner/day/123/one.png"))
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(generatedImage("two.png")), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(id !in f.taskSubmitter.builder.deleteIds)
        }

    @Test
    fun `stored metadata hash collision cannot merge different actual image bytes`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept = f.existing(listOf(generatedImage("one.png")), now)
            getFileUtils().fileSystem.write(f.root.resolve(AppFileType.IMAGE.name).resolve("owner/day/123/one.png")) {
                write(ByteArray(10) { 1 })
            }
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(generatedImage("two.png")), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }

    @Test
    fun `shared owned storage paths must not be reclaimed by duplicate cleanup`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val image = generatedImage("one.png")
            val kept = f.existing(listOf(image), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(image), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(id !in f.taskSubmitter.builder.deleteIds)
        }

    @Test
    fun `transport file URLs are not silently erased while comparing image payloads`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val urlA =
                com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem(
                    url = "file:/tmp/first.png",
                )
            val urlB =
                com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem(
                    url = "file:/tmp/other.png",
                )
            val kept = f.existing(listOf(imageItem(), urlA), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(imageItem(), urlB), null)
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }

    @Test
    fun `delete executor reclaims only the new duplicate resource`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val original = imageItem()
            val fresh = imageItem()
            val kept = f.existing(listOf(original), now - 20_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(fresh), emptySet())
            f.requireReused(kept, id)
            f.pasteDao.deletePasteData(id)
            val fs = getFileUtils().fileSystem
            assertTrue(fs.exists(f.root.resolve(AppFileType.IMAGE.name).resolve(original.relativePathList.single())))
            assertTrue(!fs.exists(f.root.resolve(AppFileType.IMAGE.name).resolve(fresh.relativePathList.single())))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNull(f.pasteDao.getDeletePasteData(id))
        }

    @Test
    fun `transport identifier changes do not duplicate exact text bytes`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val kept =
                f.existing(
                    listOf(createTextPasteItem(identifiers = listOf("old-flavor"), text = " exact\tbytes ")),
                    now - 10_000,
                )
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(
                id,
                listOf(createTextPasteItem(identifiers = listOf("new-flavor"), text = " exact\tbytes ")),
                emptySet(),
            )
            f.requireReused(kept, id)
        }

    @Test
    fun `binary comparison budget preserves an oversized new capture`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val size = 65L * 1024 * 1024

            fun large(name: String): ImagesPasteItem {
                val path = f.root.resolve(AppFileType.IMAGE.name).resolve("owned/" + name)
                Files.createDirectories(
                    java.nio.file.Path
                        .of(path.parent.toString()),
                )
                java.io.RandomAccessFile(path.toString(), "rw").use { it.setLength(size) }
                return createImagesPasteItem(
                    relativePathList = listOf("owned/" + name),
                    fileInfoTreeMap = mapOf(name to SingleFileInfoTree(size, "large-same-metadata")),
                )
            }
            val kept = f.existing(listOf(large("old.png")), now)
            val id = f.createLoadingRecord(now + 50)
            f.service.releaseLocalPasteData(id, listOf(large("new.png")), emptySet())
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }

    @Test
    fun `url recopy reuses existing record after async opengraph title enrichment`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val enrichedUrl =
                createUrlPasteItem(
                    identifiers = listOf("application/x-java-url"),
                    url = "https://priceai.cc/",
                    extraInfo =
                        buildJsonObject {
                            put(PasteItemProperties.TITLE, JsonPrimitive("PriceAI"))
                        },
                )
            val text = createTextPasteItem(identifiers = listOf("Unicode String"), text = "https://priceai.cc/")
            val kept = f.existing(listOf(enrichedUrl, text), now - 5_000, favorite = true)

            val freshUrl =
                createUrlPasteItem(
                    identifiers = listOf("Unicode String"),
                    url = "https://priceai.cc/",
                )
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(freshUrl, text), emptySet())
            f.requireReused(kept, id)
            val stored = assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertTrue(stored.favorite)
            val storedTitle =
                stored.pasteAppearItem
                    ?.extraInfo
                    ?.get(PasteItemProperties.TITLE)
                    ?.let { (it as JsonPrimitive).content }
            assertEquals("PriceAI", storedTitle)
        }

    private fun buildFlatRtfdV3(
        rtfBody: ByteArray,
        mtimeSeconds: Int,
    ): ByteArray {
        fun int32LE(value: Int): ByteArray =
            byteArrayOf(
                (value and 0xFF).toByte(),
                ((value ushr 8) and 0xFF).toByte(),
                ((value ushr 16) and 0xFF).toByte(),
                ((value ushr 24) and 0xFF).toByte(),
            )

        val out = ByteArrayOutputStream()
        val txtName = "TXT.rtf".encodeToByteArray()
        val dotName = ".".encodeToByteArray()
        val attrEntry = ByteArrayOutputStream()
        attrEntry.write(int32LE(1))
        attrEntry.write(int32LE(txtName.size))
        attrEntry.write(txtName)
        attrEntry.write(int32LE(16))
        attrEntry.write(int32LE(mtimeSeconds))
        attrEntry.write(int32LE(0x1b6))
        attrEntry.write(ByteArray(8))
        val attrPayload = attrEntry.toByteArray()
        val dotSection = ByteArrayOutputStream()
        dotSection.write(int32LE(1))
        dotSection.write(int32LE(attrPayload.size))
        dotSection.write(attrPayload)
        val dotBytes = dotSection.toByteArray()

        out.write("rtfd".encodeToByteArray())
        out.write(int32LE(0))
        out.write(int32LE(3))
        out.write(int32LE(2))
        out.write(int32LE(txtName.size))
        out.write(txtName)
        out.write(int32LE(dotName.size))
        out.write(dotName)
        out.write(int32LE(rtfBody.size))
        out.write(int32LE(dotBytes.size))
        out.write(rtfBody)
        out.write(dotBytes)
        return out.toByteArray()
    }

    @Test
    fun `html with flat rtfd differing only by mtime reuses existing entry`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val codecs = getCodecsUtils()
            val html = createHtmlPasteItem(html = "<p>hello</p>")
            val text = createTextPasteItem(text = "hello")
            val rtfBody = "{\\rtf1 hello}".encodeToByteArray()
            val previewHash = codecs.hash(rtfBody)
            val raw1 = buildFlatRtfdV3(rtfBody, 1_794_639_152)
            val raw2 = buildFlatRtfdV3(rtfBody, 1_794_639_709)

            fun rtfdItem(raw: ByteArray) =
                createRtfPasteItem(
                    identifiers = listOf("application/x-nemessixpaste-rtfd"),
                    rtf = "{\\rtf1 hello}",
                    rawBytes = raw,
                    extraInfo =
                        buildJsonObject {
                            put("rawRtfdBase64V1", JsonPrimitive(codecs.base64Encode(raw)))
                            put("rtfdPreviewHashV1", JsonPrimitive(previewHash))
                            put("rtfdPlainV1", JsonPrimitive("hello"))
                        },
                )

            val kept = f.existing(listOf(html, rtfdItem(raw1), text), now - 30_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(html, rtfdItem(raw2), text), emptySet())
            f.requireReused(kept, id)
        }

    @Test
    fun `html with flat rtfd differing in rtf content keeps both entries`() =
        runTest {
            val f = newFixture()
            val now = DateUtils.nowEpochMilliseconds()
            val codecs = getCodecsUtils()
            val html = createHtmlPasteItem(html = "<p>hello</p>")
            val text = createTextPasteItem(text = "hello")
            val previewHash = codecs.hash("{\\rtf1 hello}".encodeToByteArray())
            val raw1 = buildFlatRtfdV3("{\\rtf1\\b hello}".encodeToByteArray(), 1_794_639_152)
            val raw2 = buildFlatRtfdV3("{\\rtf1\\i hello}".encodeToByteArray(), 1_794_639_152)

            fun rtfdItem(raw: ByteArray) =
                createRtfPasteItem(
                    identifiers = listOf("application/x-nemessixpaste-rtfd"),
                    rtf = "{\\rtf1 hello}",
                    rawBytes = raw,
                    extraInfo =
                        buildJsonObject {
                            put("rawRtfdBase64V1", JsonPrimitive(codecs.base64Encode(raw)))
                            put("rtfdPreviewHashV1", JsonPrimitive(previewHash))
                            put("rtfdPlainV1", JsonPrimitive("hello"))
                        },
                )

            val kept = f.existing(listOf(html, rtfdItem(raw1), text), now - 30_000)
            val id = f.createLoadingRecord(now)
            f.service.releaseLocalPasteData(id, listOf(html, rtfdItem(raw2), text), emptySet())
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(kept))
            assertNotNull(f.pasteDao.getLoadedPasteDataBlock(id))
            assertTrue(
                f.taskSubmitter.builder.deleteIds
                    .isEmpty(),
            )
        }
}
