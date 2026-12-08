package com.destroyedteam.nemessixpaste.db

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.destroyedteam.nemessixpaste.Database
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupRosterEventRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.OriginWatermarkRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PeerEndpointHealthRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SeenSyncEventRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncGroupMigration4Test {

    private fun openInMemoryDriver(): JdbcSqliteDriver {
        val properties =
            Properties().apply {
                put("foreign_keys", "true")
            }
        return JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties)
    }

    private fun wrapDatabase(driver: SqlDriver): Database =
        Database(
            driver,
            PasteTaskEntity.Adapter(Int2LongAdapter, Int2LongAdapter),
        )

    private fun createFreshV5Database(): Pair<JdbcSqliteDriver, Database> {
        val driver = openInMemoryDriver()
        Database.Schema.create(driver).value
        return driver to wrapDatabase(driver)
    }

    /**
     * Constructs an exact v0.2.x (Schema v4) SQLite database so that
     * `Database.Schema.migrate(driver, 4, 5)` executes against a realistic pre-v0.3.0 schema.
     */
    private fun createLegacyV4Schema(driver: SqlDriver) {
        val statements =
            listOf(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS PasteDataEntityFts USING fts5(
                    pasteSearchContent,
                    content=PasteDataEntity,
                    content_rowid=id
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS PasteDataEntity (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    appInstanceId TEXT NOT NULL,
                    favorite INTEGER NOT NULL,
                    pasteAppearItem TEXT,
                    pasteCollection TEXT NOT NULL,
                    pasteType INTEGER NOT NULL DEFAULT -1,
                    source TEXT,
                    size INTEGER NOT NULL,
                    hash TEXT NOT NULL,
                    createTime INTEGER NOT NULL,
                    pasteSearchContent TEXT,
                    pasteState INTEGER NOT NULL DEFAULT 0,
                    remote INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS PastePullCursorEntity (
                    appInstanceId TEXT PRIMARY KEY NOT NULL,
                    maxCreateTime INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TRIGGER IF NOT EXISTS PasteDataEntityAI AFTER INSERT ON PasteDataEntity BEGIN
                    INSERT INTO PasteDataEntityFts(rowid, pasteSearchContent)
                    VALUES (new.id, new.pasteSearchContent);
                END
                """.trimIndent(),
                """
                CREATE TRIGGER IF NOT EXISTS PasteData_AD AFTER DELETE ON PasteDataEntity BEGIN
                    INSERT INTO PasteDataEntityFts(PasteDataEntityFts, rowid, pasteSearchContent)
                    VALUES('delete', old.id, old.pasteSearchContent);
                END
                """.trimIndent(),
                """
                CREATE TRIGGER IF NOT EXISTS PasteData_AU AFTER UPDATE ON PasteDataEntity BEGIN
                    INSERT INTO PasteDataEntityFts(PasteDataEntityFts, rowid, pasteSearchContent)
                    VALUES('delete', old.id, old.pasteSearchContent);
                    INSERT INTO PasteDataEntityFts(rowid, pasteSearchContent)
                    VALUES (new.id, new.pasteSearchContent);
                END
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS IdxPasteDataStateCreateTime ON PasteDataEntity(pasteState, createTime)",
                "CREATE INDEX IF NOT EXISTS IdxPasteDataFavorite ON PasteDataEntity(favorite) WHERE pasteState != -1",
                "CREATE INDEX IF NOT EXISTS IdxPasteDataHashType ON PasteDataEntity(hash, pasteType) WHERE pasteState != -1",
                "CREATE INDEX IF NOT EXISTS IdxPasteDataInstancePasteId ON PasteDataEntity(appInstanceId) WHERE pasteState != -1",
                "CREATE INDEX IF NOT EXISTS IdxPasteDataType ON PasteDataEntity(pasteType) WHERE pasteState != -1",
                """
                CREATE TABLE IF NOT EXISTS SyncRuntimeInfoEntity (
                    appInstanceId TEXT PRIMARY KEY NOT NULL,
                    appVersion TEXT NOT NULL,
                    userName TEXT NOT NULL,
                    deviceId TEXT NOT NULL,
                    deviceName TEXT NOT NULL,
                    platformName TEXT NOT NULL,
                    platformArch TEXT NOT NULL,
                    platformBitMode INTEGER NOT NULL,
                    platformVersion TEXT NOT NULL,
                    hostInfo TEXT NOT NULL,
                    port INTEGER NOT NULL,
                    noteName TEXT,
                    connectNetworkPrefixLength INTEGER,
                    connectHostAddress TEXT,
                    connectState INTEGER NOT NULL,
                    allowSend INTEGER NOT NULL DEFAULT 1,
                    allowReceive INTEGER NOT NULL DEFAULT 1,
                    createTime INTEGER NOT NULL,
                    modifyTime INTEGER NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS CryptPublicKey (
                    appInstanceId TEXT PRIMARY KEY NOT NULL,
                    serialized BLOB NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS TagEntity (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    name TEXT NOT NULL,
                    color INTEGER NOT NULL,
                    sortOrder INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS PasteTagEntity (
                    pasteId INTEGER NOT NULL,
                    tagId INTEGER NOT NULL,
                    PRIMARY KEY (pasteId, tagId),
                    FOREIGN KEY (pasteId) REFERENCES PasteDataEntity(id) ON DELETE CASCADE,
                    FOREIGN KEY (tagId) REFERENCES TagEntity(id) ON DELETE CASCADE
                )
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS IdxPasteTagTagId ON PasteTagEntity(tagId)",
                """
                CREATE TABLE IF NOT EXISTS PasteTaskEntity (
                    taskId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    pasteDataId INTEGER,
                    taskType INTEGER NOT NULL,
                    status INTEGER NOT NULL,
                    createTime INTEGER NOT NULL,
                    modifyTime INTEGER NOT NULL,
                    extraInfo TEXT NOT NULL
                )
                """.trimIndent(),
            )
        statements.forEach { sql ->
            driver.execute(null, sql, 0)
        }
    }

    private fun countRows(
        driver: SqlDriver,
        table: String,
    ): Long =
        driver
            .executeQuery(
                identifier = null,
                sql = "SELECT COUNT(*) FROM $table",
                mapper = { cursor ->
                    cursor.next()
                    QueryResult.Value(cursor.getLong(0) ?: 0L)
                },
                parameters = 0,
            ).value

    private fun queryMasterNames(
        driver: SqlDriver,
        type: String,
    ): Set<String> =
        driver
            .executeQuery(
                identifier = null,
                sql = "SELECT name FROM sqlite_master WHERE type = ? ORDER BY name",
                mapper = { cursor ->
                    val names = linkedSetOf<String>()
                    while (cursor.next().value) {
                        cursor.getString(0)?.let(names::add)
                    }
                    QueryResult.Value(names)
                },
                parameters = 1,
                binders = { bindString(0, type) },
            ).value

    @Test
    fun `migration 4 to 5 preserves all v0_2_x tables FTS5 and creates all 7 SyncGroup tables and 5 indexes`(): Unit =
        runBlocking {
            assertEquals(5L, Database.Schema.version)

            val driver = openInMemoryDriver()
            try {
                createLegacyV4Schema(driver)
                val db = wrapDatabase(driver)

                // Seed realistic v0.2.x rows across all existing tables.
                db.pasteDatabaseQueries.createPasteDataEntity(
                    appInstanceId = "legacy-mac-001",
                    favorite = true,
                    pasteAppearItem = """{"type":"text","value":"hello v0.2"}""",
                    pasteCollection = """[{"type":"text","value":"hello v0.2"}]""",
                    pasteType = 0L,
                    source = "Terminal",
                    size = 42L,
                    hash = "sha256-paste-1",
                    createTime = 1700000001000L,
                    pasteSearchContent = "nemessixpaste alpha synchronization token",
                    pasteState = 1L,
                    remote = false,
                )
                val pasteId1 = db.pasteDatabaseQueries.getLastId().executeAsOne()

                db.pasteDatabaseQueries.createPasteDataEntity(
                    appInstanceId = "legacy-win-002",
                    favorite = false,
                    pasteAppearItem = """{"type":"text","value":"remote paste"}""",
                    pasteCollection = """[{"type":"text","value":"remote paste"}]""",
                    pasteType = 0L,
                    source = "Notepad",
                    size = 128L,
                    hash = "sha256-paste-2",
                    createTime = 1700000002000L,
                    pasteSearchContent = "clipboard history beta preservation",
                    pasteState = 1L,
                    remote = true,
                )
                val pasteId2 = db.pasteDatabaseQueries.getLastId().executeAsOne()

                db.pasteDatabaseQueries.upsertPastePullCursorMaxCreateTime(
                    appInstanceId = "legacy-win-002",
                    maxCreateTime = 1700000002000L,
                )

                db.syncRuntimeInfoDatabaseQueries.createSyncRuntimeInfo(
                    appInstanceId = "legacy-win-002",
                    appVersion = "0.2.3",
                    userName = "alice",
                    deviceId = "win-hw-002",
                    deviceName = "Alice-Win11",
                    platformName = "Windows",
                    platformArch = "amd64",
                    platformBitMode = 64L,
                    platformVersion = "11",
                    hostInfo = """[{"networkPrefixLength":24,"hostAddress":"10.200.0.3"}]""",
                    port = 13129L,
                    connectNetworkPrefixLength = 24L,
                    connectHostAddress = "10.200.0.3",
                    connectState = 1L,
                    createTime = 1700000000000L,
                    modifyTime = 1700000002000L,
                )

                val legacyKeyBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
                db.secureDatabaseQueries.saveCryptPublicKey("legacy-win-002", legacyKeyBytes)

                db.tagDatabaseQueries.createTag("Favorite", 0xFF00AAFFL, 1L)
                val tagId = db.tagDatabaseQueries.getLastId().executeAsOne()
                db.tagDatabaseQueries.pinPasteTag(pasteId1, tagId)

                db.pasteTaskDatabaseQueries.createTask(
                    pasteDataId = pasteId2,
                    taskType = 1,
                    status = 2,
                    createTime = 1700000002000L,
                    modifyTime = 1700000003000L,
                    extraInfo = """{"kind":"sync"}""",
                )
                val taskId = db.pasteTaskDatabaseQueries.getLastId().executeAsOne()

                // Execute real schema migration v4 -> v5.
                Database.Schema.migrate(driver, 4, 5).value

                // Verify idempotency if re-run.
                Database.Schema.migrate(driver, 4, 5).value

                // Assert all 7 new tables and 5 new indexes exist.
                val tables = queryMasterNames(driver, "table")
                val expectedNewTables =
                    setOf(
                        "SyncGroupEntity",
                        "GroupMemberEntity",
                        "GroupRosterEventEntity",
                        "PeerEndpointHealthEntity",
                        "OriginWatermarkEntity",
                        "SeenSyncEventEntity",
                        "PasteEventIndexEntity",
                    )
                for (table in expectedNewTables) {
                    assertTrue(table in tables, "Expected table $table after migration v4->v5")
                }

                val indexes = queryMasterNames(driver, "index")
                val expectedNewIndexes =
                    setOf(
                        "IdxGroupMemberLegacy",
                        "IdxRosterEventGroupHeight",
                        "IdxSeenSyncEventSeq",
                        "IdxPasteEventPasteId",
                        "IdxPasteEventGroupSeq",
                    )
                for (index in expectedNewIndexes) {
                    assertTrue(index in indexes, "Expected index $index after migration v4->v5")
                }

                // Assert 100% lossless preservation of all v0.2.x rows.
                val pastes = db.pasteDatabaseQueries.getPasteDataListLimit(10L).executeAsList()
                assertEquals(2, pastes.size)
                assertEquals(setOf(pasteId1, pasteId2), pastes.map { it.id }.toSet())
                assertEquals("sha256-paste-1", pastes.single { it.id == pasteId1 }.hash)
                assertTrue(pastes.single { it.id == pasteId1 }.favorite)
                assertFalse(pastes.single { it.id == pasteId1 }.remote)
                assertTrue(pastes.single { it.id == pasteId2 }.remote)

                // Assert FTS5 virtual table and search triggers continue working seamlessly.
                val ftsHits =
                    db.pasteDatabaseQueries
                        .complexSearch(
                            searchQuery = "synchronization",
                            appInstanceId = null,
                            local = true,
                            filterByPasteType = true,
                            pasteType = emptyList(),
                            tagId = null,
                            sort = true,
                            number = 10L,
                        ).executeAsList()
                assertEquals(listOf(pasteId1), ftsHits.map { it.id })

                // Assert SyncRuntimeInfoEntity preserved.
                val runtimeInfos = db.syncRuntimeInfoDatabaseQueries.getAllSyncRuntimeInfos().executeAsList()
                assertEquals(1, runtimeInfos.size)
                assertEquals("legacy-win-002", runtimeInfos[0].appInstanceId)
                assertEquals("Alice-Win11", runtimeInfos[0].deviceName)
                assertEquals("10.200.0.3", runtimeInfos[0].connectHostAddress)

                // Assert CryptPublicKey preserved.
                assertTrue(db.secureDatabaseQueries.checkKeyExists("legacy-win-002").executeAsOne())
                assertContentEquals(
                    legacyKeyBytes,
                    db.secureDatabaseQueries.getSerialized("legacy-win-002").executeAsOne(),
                )

                // Assert TagEntity & PasteTagEntity preserved.
                val tags = db.tagDatabaseQueries.getAllTags().executeAsList()
                assertEquals(1, tags.size)
                assertEquals("Favorite", tags[0].name)
                assertEquals(listOf(tagId), db.tagDatabaseQueries.getPasteTags(pasteId1).executeAsList())

                // Assert PastePullCursorEntity preserved.
                val cursors = db.pasteDatabaseQueries.getPastePullCursorMaxCreateTimes().executeAsList()
                assertEquals(1, cursors.size)
                assertEquals("legacy-win-002", cursors[0].appInstanceId)
                assertEquals(1700000002000L, cursors[0].maxCreateTime)

                // Assert PasteTaskEntity preserved.
                val task = db.pasteTaskDatabaseQueries.getTask(taskId).executeAsOneOrNull()
                assertNotNull(task)
                assertEquals(pasteId2, task.pasteDataId)
                assertEquals(2, task.status)

                // Verify migrated DB supports full SyncGroupDao operations immediately.
                val dao = SqlSyncGroupDao(db)
                assertNull(dao.getActiveSyncGroup())
                val group = sampleGroup("group-migrated", updatedAt = 100L)
                dao.upsertSyncGroup(group)
                assertEquals(group, dao.getActiveSyncGroup())
            } finally {
                driver.close()
            }
        }

    @Test
    fun `composite PKs isolate watermarks seen events and paste index across groupIds`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)
                val bitmapG1 = ByteArray(32) { i -> (i + 1).toByte() }
                val bitmapG2 = ByteArray(32) { i -> (0xFF - i).toByte() }

                // OriginWatermark isolation across groupIds for the same originDeviceId.
                val wmG1 = OriginWatermarkRecord("group-1", "dev-A", 42L, bitmapG1, 1000L)
                val wmG2 = OriginWatermarkRecord("group-2", "dev-A", 7L, bitmapG2, 2000L)
                dao.upsertWatermark(wmG1)
                dao.upsertWatermark(wmG2)

                assertEquals(wmG1, dao.getWatermark("group-1", "dev-A"))
                assertEquals(wmG2, dao.getWatermark("group-2", "dev-A"))

                dao.deleteWatermarksByGroupId("group-1")
                assertNull(dao.getWatermark("group-1", "dev-A"))
                assertEquals(wmG2, dao.getWatermark("group-2", "dev-A"))

                // SeenSyncEvent isolation across groupIds and seq pruning.
                assertTrue(dao.insertSeenEventIgnore(SeenSyncEventRecord("group-1", "dev-A", "evt-1", 10L, 100L)))
                assertFalse(dao.insertSeenEventIgnore(SeenSyncEventRecord("group-1", "dev-A", "evt-1", 10L, 101L)))
                assertTrue(dao.insertSeenEventIgnore(SeenSyncEventRecord("group-1", "dev-A", "evt-2", 20L, 102L)))
                assertTrue(dao.insertSeenEventIgnore(SeenSyncEventRecord("group-2", "dev-A", "evt-1", 10L, 103L)))

                assertTrue(dao.existsSeenEvent("group-1", "dev-A", "evt-1"))
                assertTrue(dao.existsSeenEvent("group-2", "dev-A", "evt-1"))
                assertFalse(dao.existsSeenEvent("group-3", "dev-A", "evt-1"))

                dao.pruneSeenEventsBelowSeq("group-1", "dev-A", minSeq = 15L)
                assertFalse(dao.existsSeenEvent("group-1", "dev-A", "evt-1"))
                assertTrue(dao.existsSeenEvent("group-1", "dev-A", "evt-2"))
                assertTrue(dao.existsSeenEvent("group-2", "dev-A", "evt-1"))

                dao.deleteSeenEventsByGroupId("group-2")
                assertFalse(dao.existsSeenEvent("group-2", "dev-A", "evt-1"))
                assertTrue(dao.existsSeenEvent("group-1", "dev-A", "evt-2"))

                // PasteEventIndex isolation across groupIds.
                val idxG1 =
                    PasteEventIndexRecord(
                        groupId = "group-1",
                        originDeviceId = "dev-A",
                        eventId = "evt-shared",
                        originSeq = 5L,
                        contentSha256 = "hash-g1",
                        canonicalImageSha256 = "img-g1",
                        pasteDataId = null,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        manifestJson = """{"v":1}""",
                        createdAt = 500L,
                    )
                val idxG2 =
                    idxG1.copy(
                        groupId = "group-2",
                        contentSha256 = "hash-g2",
                        createdAt = 600L,
                    )
                dao.upsertPasteEventIndex(idxG1)
                dao.upsertPasteEventIndex(idxG2)

                assertEquals(idxG1, dao.getPasteEventByKey("group-1", "dev-A", "evt-shared"))
                assertEquals(idxG2, dao.getPasteEventByKey("group-2", "dev-A", "evt-shared"))
                assertEquals(listOf(idxG1), dao.getRecentPasteEventsByGroupId("group-1", 10L))
                assertEquals(listOf(idxG2), dao.getRecentPasteEventsByGroupId("group-2", 10L))

                dao.deletePasteEventsByGroupId("group-1")
                assertNull(dao.getPasteEventByKey("group-1", "dev-A", "evt-shared"))
                assertEquals(idxG2, dao.getPasteEventByKey("group-2", "dev-A", "evt-shared"))
            } finally {
                driver.close()
            }
        }

    @Test
    fun `PasteEventIndexEntity foreign key sets pasteDataId to null on PasteDataEntity delete`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)

                db.pasteDatabaseQueries.createPasteDataEntity(
                    appInstanceId = "dev-origin",
                    favorite = false,
                    pasteAppearItem = """{"type":"text","value":"sync payload"}""",
                    pasteCollection = """[{"type":"text","value":"sync payload"}]""",
                    pasteType = 0L,
                    source = "Test",
                    size = 16L,
                    hash = "hash-sync-payload",
                    createTime = 1700001000000L,
                    pasteSearchContent = "sync payload",
                    pasteState = 1L,
                    remote = true,
                )
                val pasteId = db.pasteDatabaseQueries.getLastId().executeAsOne()

                val indexRecord =
                    PasteEventIndexRecord(
                        groupId = "group-fk",
                        originDeviceId = "dev-origin",
                        eventId = "evt-fk-1",
                        originSeq = 1L,
                        contentSha256 = "sha256-content",
                        canonicalImageSha256 = null,
                        pasteDataId = null,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING,
                        manifestJson = """{"chunks":1}""",
                        createdAt = 1700001000000L,
                    )
                dao.upsertPasteEventIndex(indexRecord)

                // Transition transfer state and attach pasteDataId while preserving manifestJson.
                assertTrue(
                    dao.updatePasteEventTransferState(
                        groupId = "group-fk",
                        originDeviceId = "dev-origin",
                        eventId = "evt-fk-1",
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        manifestJson = null,
                        pasteDataId = pasteId,
                    ),
                )

                val linked = dao.getPasteEventByPasteDataId(pasteId)
                assertNotNull(linked)
                assertEquals(PasteEventIndexRecord.TRANSFER_STATE_COMPLETE, linked.transferState)
                assertEquals("""{"chunks":1}""", linked.manifestJson)
                assertEquals(pasteId, linked.pasteDataId)

                // Deleting the referenced PasteDataEntity must trigger ON DELETE SET NULL,
                // keeping the PasteEventIndexEntity row intact with pasteDataId == null.
                db.pasteDatabaseQueries.deletePasteData(listOf(pasteId))

                assertNull(dao.getPasteEventByPasteDataId(pasteId))
                val afterDelete = dao.getPasteEventByKey("group-fk", "dev-origin", "evt-fk-1")
                assertNotNull(afterDelete)
                assertNull(afterDelete.pasteDataId)
                assertEquals("sha256-content", afterDelete.contentSha256)
                assertEquals("""{"chunks":1}""", afterDelete.manifestJson)
                assertEquals(PasteEventIndexRecord.TRANSFER_STATE_COMPLETE, afterDelete.transferState)
            } finally {
                driver.close()
            }
        }

    @Test
    fun `migratedToV4 downgrade lock and local member preferences survive roster recompilation`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)
                val groupV1 = sampleGroup("group-v4", epoch = 1L, updatedAt = 1000L)
                val localMember =
                    sampleMember(
                        groupId = "group-v4",
                        deviceId = "dev-local",
                        displayName = "MacBook Pro",
                        role = GroupMemberRecord.ROLE_ADMIN,
                        updatedAt = 1000L,
                    )
                val peerMember =
                    sampleMember(
                        groupId = "group-v4",
                        deviceId = "dev-win",
                        legacyAppInstanceId = "legacy-win-app-id",
                        migratedToV4 = false,
                        displayName = "Win11-OldName",
                        noteName = null,
                        role = GroupMemberRecord.ROLE_ADMIN,
                        allowSend = true,
                        allowReceive = true,
                        updatedAt = 1000L,
                    )
                val event1 = sampleEvent("evt-1", "group-v4", height = 1L, receivedAt = 1000L)

                dao.replaceActiveGroupAtomically(groupV1, listOf(localMember, peerMember), listOf(event1))

                assertFalse(dao.isLegacyAppInstanceMigratedToV4("legacy-win-app-id"))

                // Engage one-way migratedToV4 lock and configure local preferences.
                assertTrue(dao.markMigratedToV4("group-v4", "dev-win", "legacy-win-app-id", updatedAt = 1100L))
                assertTrue(dao.isLegacyAppInstanceMigratedToV4("legacy-win-app-id"))
                assertTrue(
                    dao.updateMemberPermissions(
                        groupId = "group-v4",
                        deviceId = "dev-win",
                        allowSend = false,
                        allowReceive = true,
                        updatedAt = 1200L,
                    ),
                )
                assertTrue(
                    dao.updateMemberNoteName(
                        groupId = "group-v4",
                        deviceId = "dev-win",
                        noteName = "Office Desktop",
                        updatedAt = 1300L,
                    ),
                )

                val byLegacy = dao.getMemberByLegacyAppInstanceId("legacy-win-app-id")
                assertNotNull(byLegacy)
                assertTrue(byLegacy.migratedToV4)
                assertEquals("Office Desktop", byLegacy.effectiveDisplayName())

                // Recompile roster with fresh DAG output (defaults: migratedToV4=false,
                // legacyAppInstanceId=null, noteName=null, allowSend=true, allowReceive=true).
                val groupV2 = groupV1.copy(epoch = 2L, updatedAt = 2000L)
                val recompiledPeer =
                    peerMember.copy(
                        legacyAppInstanceId = null,
                        migratedToV4 = false,
                        displayName = "Win11-Renamed",
                        noteName = null,
                        state = GroupMemberRecord.STATE_ACTIVE,
                        endorsementsJson = """[{"endorseEventId":"e2"}]""",
                        allowSend = true,
                        allowReceive = true,
                        updatedAt = 2000L,
                    )
                val newMember =
                    sampleMember(
                        groupId = "group-v4",
                        deviceId = "dev-linux",
                        displayName = "Debian 13",
                        role = GroupMemberRecord.ROLE_ADMIN,
                        updatedAt = 2000L,
                    )
                val event2 = sampleEvent("evt-2", "group-v4", height = 2L, receivedAt = 2000L)

                dao.commitCompiledRosterAtomically(
                    group = groupV2,
                    members = listOf(localMember, recompiledPeer, newMember),
                    newEvents = listOf(event1, event2),
                )

                assertEquals(2L, dao.getActiveSyncGroup()?.epoch)
                assertEquals(listOf("evt-1", "evt-2"), dao.getRosterEventIdsByGroupId("group-v4"))
                assertEquals(2, dao.getRosterEventsByGroupId("group-v4").size)
                assertEquals(event2, dao.getRosterEventById("evt-2"))

                val preservedPeer = dao.getMember("group-v4", "dev-win")
                assertNotNull(preservedPeer)
                // DAG fields updated:
                assertEquals("Win11-Renamed", preservedPeer.displayName)
                assertEquals("""[{"endorseEventId":"e2"}]""", preservedPeer.endorsementsJson)
                // Local preferences and downgrade lock preserved:
                assertTrue(preservedPeer.migratedToV4)
                assertEquals("legacy-win-app-id", preservedPeer.legacyAppInstanceId)
                assertFalse(preservedPeer.allowSend)
                assertTrue(preservedPeer.allowReceive)
                assertEquals("Office Desktop", preservedPeer.noteName)
                assertTrue(dao.isLegacyAppInstanceMigratedToV4("legacy-win-app-id"))

                assertNotNull(dao.getMember("group-v4", "dev-linux"))
            } finally {
                driver.close()
            }
        }

    @Test
    fun `replaceActiveGroupAtomically enforces single active group and rolls back on mismatch`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)
                val groupA = sampleGroup("group-A", updatedAt = 100L)
                val memberA1 = sampleMember("group-A", "dev-1", updatedAt = 100L)
                val memberA2 = sampleMember("group-A", "dev-2", updatedAt = 100L)
                val eventA1 = sampleEvent("evt-a1", "group-A", height = 1L, receivedAt = 100L)

                dao.replaceActiveGroupAtomically(groupA, listOf(memberA1, memberA2), listOf(eventA1))
                assertEquals(groupA, dao.getActiveSyncGroup())
                assertEquals(2, dao.getMembersByGroupId("group-A").size)
                assertEquals(1, dao.getRosterEventsByGroupId("group-A").size)

                // Invalid cross-group member must throw before mutating the active group.
                val groupB = sampleGroup("group-B", updatedAt = 200L)
                val mismatchedMember = sampleMember("group-WRONG", "dev-3", updatedAt = 200L)
                assertFailsWith<IllegalArgumentException> {
                    dao.replaceActiveGroupAtomically(groupB, listOf(mismatchedMember), emptyList())
                }
                assertEquals(groupA, dao.getActiveSyncGroup())
                assertEquals(2, dao.getMembersByGroupId("group-A").size)

                // Valid replacement atomically wipes group-A and installs group-B.
                val memberB1 = sampleMember("group-B", "dev-3", updatedAt = 200L)
                val eventB1 = sampleEvent("evt-b1", "group-B", height = 1L, receivedAt = 200L)
                dao.replaceActiveGroupAtomically(groupB, listOf(memberB1), listOf(eventB1))

                assertEquals(groupB, dao.getActiveSyncGroup())
                assertTrue(dao.getMembersByGroupId("group-A").isEmpty())
                assertTrue(dao.getRosterEventsByGroupId("group-A").isEmpty())
                assertEquals(listOf(memberB1), dao.getMembersByGroupId("group-B"))
                assertEquals(listOf(eventB1), dao.getRosterEventsByGroupId("group-B"))

                // Update group name and verify.
                assertTrue(dao.updateGroupName("group-B", "Studio Devices", updatedAt = 300L))
                assertEquals("Studio Devices", dao.getActiveSyncGroup()?.groupName)

                // Verify single-row count in SyncGroupEntity.
                val groupCount =
                    driver
                        .executeQuery(
                            identifier = null,
                            sql = "SELECT COUNT(*) FROM SyncGroupEntity",
                            mapper = { cursor ->
                                cursor.next()
                                QueryResult.Value(cursor.getLong(0) ?: 0L)
                            },
                            parameters = 0,
                        ).value
                assertEquals(1L, groupCount)
            } finally {
                driver.close()
            }
        }

    @Test
    fun `peer endpoint health ordering quarantine clearing and reactive flows work`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)

                // Endpoint health ordering: tier DESC, non-null ewmaRttMs ASC, null last, endpoint ASC.
                val epRelay =
                    PeerEndpointHealthRecord(
                        deviceId = "dev-peer",
                        endpoint = "https://relay.example:443",
                        localRouteHintTier = 20,
                        source = PeerEndpointHealthRecord.SOURCE_COORD,
                        ewmaRttMs = 40.0,
                        consecutiveFailures = 0,
                        quarantineUntil = 0L,
                        lastSeenAt = 100L,
                    )
                val epLanSlow =
                    PeerEndpointHealthRecord(
                        deviceId = "dev-peer",
                        endpoint = "192.168.1.50:13129",
                        localRouteHintTier = 100,
                        source = PeerEndpointHealthRecord.SOURCE_MDNS,
                        ewmaRttMs = 5.5,
                        consecutiveFailures = 2,
                        quarantineUntil = 999_999L,
                        lastSeenAt = 100L,
                    )
                val epLanFast =
                    PeerEndpointHealthRecord(
                        deviceId = "dev-peer",
                        endpoint = "10.200.0.3:13129",
                        localRouteHintTier = 110,
                        source = PeerEndpointHealthRecord.SOURCE_MDNS,
                        ewmaRttMs = 1.2,
                        consecutiveFailures = 0,
                        quarantineUntil = 0L,
                        lastSeenAt = 100L,
                    )
                val epLanUnprobed =
                    PeerEndpointHealthRecord(
                        deviceId = "dev-peer",
                        endpoint = "192.168.1.60:13129",
                        localRouteHintTier = 100,
                        source = PeerEndpointHealthRecord.SOURCE_GOSSIP,
                        ewmaRttMs = null,
                        consecutiveFailures = 3,
                        quarantineUntil = 888_888L,
                        lastSeenAt = 100L,
                    )
                val epOtherDevice =
                    PeerEndpointHealthRecord(
                        deviceId = "dev-other",
                        endpoint = "10.0.0.2:13129",
                        localRouteHintTier = 60,
                        source = PeerEndpointHealthRecord.SOURCE_MANUAL,
                        ewmaRttMs = 12.0,
                        consecutiveFailures = 4,
                        quarantineUntil = 777_777L,
                        lastSeenAt = 100L,
                    )

                listOf(epRelay, epLanSlow, epLanFast, epLanUnprobed, epOtherDevice).forEach {
                    dao.upsertEndpointHealth(it)
                }

                val ordered = dao.getEndpointsByDeviceId("dev-peer")
                assertEquals(
                    listOf(
                        "10.200.0.3:13129",
                        "192.168.1.50:13129",
                        "192.168.1.60:13129",
                        "https://relay.example:443",
                    ),
                    ordered.map { it.endpoint },
                )

                // Clear quarantine for one device only.
                dao.clearQuarantineByDeviceId("dev-peer")
                assertTrue(
                    dao.getEndpointsByDeviceId("dev-peer").all {
                        it.consecutiveFailures == 0 &&
                            it.quarantineUntil == 0L
                    },
                )
                assertEquals(4, dao.getEndpointsByDeviceId("dev-other").single().consecutiveFailures)

                // Clear all quarantines.
                dao.clearAllQuarantines()
                assertTrue(dao.getAllEndpointHealth().all { it.consecutiveFailures == 0 && it.quarantineUntil == 0L })

                dao.deleteEndpointHealth("dev-peer", "https://relay.example:443")
                assertEquals(3, dao.getEndpointsByDeviceId("dev-peer").size)
                dao.deleteEndpointsByDeviceId("dev-peer")
                assertTrue(dao.getEndpointsByDeviceId("dev-peer").isEmpty())

                // Reactive flows emit initial snapshot and subsequent updates.
                assertNull(dao.observeActiveSyncGroup().first())

                val groupEmissions =
                    async {
                        dao.observeActiveSyncGroup().take(3).toList()
                    }
                delay(50)
                val group1 = sampleGroup("group-flow", groupName = "Initial", updatedAt = 10L)
                val member1 = sampleMember("group-flow", "dev-1", updatedAt = 10L)
                dao.replaceActiveGroupAtomically(group1, listOf(member1), emptyList())
                delay(50)
                dao.updateGroupName("group-flow", "Renamed", updatedAt = 20L)

                val collectedGroups = groupEmissions.await()
                assertEquals(3, collectedGroups.size)
                assertNull(collectedGroups[0])
                assertEquals("Initial", collectedGroups[1]?.groupName)
                assertEquals("Renamed", collectedGroups[2]?.groupName)

                val memberEmissions =
                    async {
                        dao.observeMembers("group-flow").take(2).toList()
                    }
                delay(50)
                dao.updateMemberNoteName("group-flow", "dev-1", "My Mac", updatedAt = 30L)
                val collectedMembers = memberEmissions.await()
                assertEquals(2, collectedMembers.size)
                assertNull(collectedMembers[0].single().noteName)
                assertEquals("My Mac", collectedMembers[1].single().noteName)
            } finally {
                driver.close()
            }
        }

    @Test
    fun `record data classes compare ByteArray fields by content and redact keys in toString`() {
        val g1 = sampleGroup("g1")
        val g2 =
            g1.copy(
                activeGskEnc = g1.activeGskEnc.copyOf(),
                groupHintKeyEnc = g1.groupHintKeyEnc.copyOf(),
            )
        val gDiff = g1.copy(activeGskEnc = byteArrayOf(9, 9, 9))
        assertEquals(g1, g2)
        assertEquals(g1.hashCode(), g2.hashCode())
        assertNotEquals(g1, gDiff)
        assertTrue(g1.toString().contains("activeGskEnc=<"))

        val m1 = sampleMember("g1", "d1")
        val m2 =
            m1.copy(
                signPublicKey = m1.signPublicKey.copyOf(),
                kxPublicKey = m1.kxPublicKey.copyOf(),
            )
        val mDiff = m1.copy(signPublicKey = byteArrayOf(7, 7, 7))
        assertEquals(m1, m2)
        assertEquals(m1.hashCode(), m2.hashCode())
        assertNotEquals(m1, mDiff)

        val e1 = sampleEvent("e1", "g1")
        val e2 = e1.copy(eventBytes = e1.eventBytes.copyOf())
        val eDiff = e1.copy(eventBytes = byteArrayOf(42))
        assertEquals(e1, e2)
        assertEquals(e1.hashCode(), e2.hashCode())
        assertNotEquals(e1, eDiff)

        val w1 = OriginWatermarkRecord("g1", "d1", 5L, ByteArray(32) { 1 }, 100L)
        val w2 = w1.copy(seenBitmap = ByteArray(32) { 1 })
        val wDiff = w1.copy(seenBitmap = ByteArray(32) { 2 })
        assertEquals(w1, w2)
        assertEquals(w1.hashCode(), w2.hashCode())
        assertNotEquals(w1, wDiff)
    }

    @Test
    fun `replaceActiveGroupAtomically wipes 6 group-owned tables preserves pastes and allows groupId reuse`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)

                // Seed a historical PasteDataEntity row that must survive group replacement.
                db.pasteDatabaseQueries.createPasteDataEntity(
                    appInstanceId = "dev-local",
                    favorite = true,
                    pasteAppearItem = """{"type":"text","value":"precious history"}""",
                    pasteCollection = """[{"type":"text","value":"precious history"}]""",
                    pasteType = 0L,
                    source = "Editor",
                    size = 16L,
                    hash = "hash-history-preserve",
                    createTime = 1700000100000L,
                    pasteSearchContent = "precious history",
                    pasteState = 1L,
                    remote = false,
                )
                val preservedPasteId = db.pasteDatabaseQueries.getLastId().executeAsOne()

                // Populate group-1 across ALL 7 SyncGroup tables.
                val group1 = sampleGroup("group-reuse", groupName = "Incarnation 1", epoch = 5L, updatedAt = 1000L)
                val member1 = sampleMember("group-reuse", "dev-local", updatedAt = 1000L)
                val member2 = sampleMember("group-reuse", "dev-peer", updatedAt = 1000L)
                val rosterEvent1 = sampleEvent("evt-r1", "group-reuse", height = 1L, receivedAt = 1000L)
                dao.replaceActiveGroupAtomically(group1, listOf(member1, member2), listOf(rosterEvent1))

                dao.upsertWatermark(
                    OriginWatermarkRecord(
                        groupId = "group-reuse",
                        originDeviceId = "dev-local",
                        highSeq = 42L,
                        seenBitmap = ByteArray(32) { 0x01 },
                        updatedAt = 1001L,
                    ),
                )
                assertTrue(
                    dao.insertSeenEventIgnore(
                        SeenSyncEventRecord("group-reuse", "dev-local", "sync-evt-42", 42L, 1002L),
                    ),
                )
                dao.upsertPasteEventIndex(
                    PasteEventIndexRecord(
                        groupId = "group-reuse",
                        originDeviceId = "dev-local",
                        eventId = "sync-evt-42",
                        originSeq = 42L,
                        contentSha256 = "hash-history-preserve",
                        canonicalImageSha256 = null,
                        pasteDataId = preservedPasteId,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        manifestJson = null,
                        createdAt = 1003L,
                    ),
                )
                dao.upsertEndpointHealth(
                    PeerEndpointHealthRecord(
                        deviceId = "dev-peer",
                        endpoint = "192.168.1.99:13129",
                        localRouteHintTier = 100,
                        source = PeerEndpointHealthRecord.SOURCE_MDNS,
                        ewmaRttMs = 3.5,
                        consecutiveFailures = 0,
                        quarantineUntil = 0L,
                        lastSeenAt = 1004L,
                    ),
                )

                assertEquals(1L, countRows(driver, "SyncGroupEntity"))
                assertEquals(2L, countRows(driver, "GroupMemberEntity"))
                assertEquals(1L, countRows(driver, "GroupRosterEventEntity"))
                assertEquals(1L, countRows(driver, "OriginWatermarkEntity"))
                assertEquals(1L, countRows(driver, "SeenSyncEventEntity"))
                assertEquals(1L, countRows(driver, "PasteEventIndexEntity"))
                assertEquals(1L, countRows(driver, "PeerEndpointHealthEntity"))

                // Replace active group reusing the EXACT same groupId ("group-reuse").
                val groupReused = sampleGroup("group-reuse", groupName = "Incarnation 2", epoch = 1L, updatedAt = 2000L)
                val memberFresh = sampleMember("group-reuse", "dev-local", updatedAt = 2000L)
                val rosterFresh = sampleEvent("evt-r2", "group-reuse", height = 1L, receivedAt = 2000L)
                dao.replaceActiveGroupAtomically(groupReused, listOf(memberFresh), listOf(rosterFresh))

                // All 6 prior group-owned tables must be cleanly wiped (only new members/events remain).
                assertEquals(groupReused, dao.getActiveSyncGroup())
                assertEquals(1L, countRows(driver, "SyncGroupEntity"))
                assertEquals(listOf(memberFresh), dao.getMembersByGroupId("group-reuse"))
                assertEquals(listOf(rosterFresh), dao.getRosterEventsByGroupId("group-reuse"))
                assertEquals(0L, countRows(driver, "OriginWatermarkEntity"))
                assertEquals(0L, countRows(driver, "SeenSyncEventEntity"))
                assertEquals(0L, countRows(driver, "PasteEventIndexEntity"))
                assertEquals(0L, countRows(driver, "PeerEndpointHealthEntity"))
                assertNull(dao.getWatermark("group-reuse", "dev-local"))
                assertFalse(dao.existsSeenEvent("group-reuse", "dev-local", "sync-evt-42"))
                assertNull(dao.getPasteEventByKey("group-reuse", "dev-local", "sync-evt-42"))
                assertTrue(dao.getAllEndpointHealth().isEmpty())

                // Reused groupId can allocate fresh sequence starting at 1 with zero stale state.
                assertEquals(1L, dao.allocateNextOriginSeq("group-reuse", "dev-local", updatedAtMs = 2005L))

                // Historical PasteDataEntity row MUST remain 100% preserved.
                val pastes = db.pasteDatabaseQueries.getPasteDataListLimit(10L).executeAsList()
                assertEquals(1, pastes.size)
                assertEquals(preservedPasteId, pastes.single().id)
                assertEquals("hash-history-preserve", pastes.single().hash)
            } finally {
                driver.close()
            }
        }

    @Test
    fun `upsertSyncGroup enforces single active group invariant across distinct groupIds`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)
                val g1 = sampleGroup("group-alpha", groupName = "Alpha", updatedAt = 100L)
                val g2 = sampleGroup("group-beta", groupName = "Beta", updatedAt = 200L)
                val g3 = sampleGroup("group-gamma", groupName = "Gamma", updatedAt = 50L)

                dao.upsertSyncGroup(g1)
                assertEquals(1L, countRows(driver, "SyncGroupEntity"))
                assertEquals(g1, dao.getActiveSyncGroup())

                dao.upsertSyncGroup(g2)
                assertEquals(1L, countRows(driver, "SyncGroupEntity"))
                assertEquals(g2, dao.getActiveSyncGroup())

                // Even with an older updatedAt, g3 must be the sole row in SyncGroupEntity.
                dao.upsertSyncGroup(g3)
                assertEquals(1L, countRows(driver, "SyncGroupEntity"))
                assertEquals(g3, dao.getActiveSyncGroup())
            } finally {
                driver.close()
            }
        }

    @Test
    fun `OriginWatermarkEntity CHECK constraints and DAO validation reject corrupt rows`(): Unit =
        runBlocking {
            // Verify on BOTH fresh v5 schema AND migrated v4 -> v5 schema.
            val freshDriver = openInMemoryDriver()
            val migratedDriver = openInMemoryDriver()
            try {
                Database.Schema.create(freshDriver).value
                createLegacyV4Schema(migratedDriver)
                Database.Schema.migrate(migratedDriver, 4, 5).value

                for ((label, driver) in listOf("fresh-v5" to freshDriver, "migrated-v4-to-v5" to migratedDriver)) {
                    val db = wrapDatabase(driver)
                    val dao = SqlSyncGroupDao(db)

                    // 1. SQLite schema CHECK(length(seenBitmap) = 32) rejects short and long blobs directly.
                    val insertPrefix =
                        "INSERT INTO OriginWatermarkEntity" +
                            "(groupId, originDeviceId, highSeq, seenBitmap, updatedAt) "
                    assertFailsWith<Exception>("$label must reject 0-byte seenBitmap via CHECK") {
                        driver.execute(
                            identifier = null,
                            sql = "${insertPrefix}VALUES ('g1', 'd1', 1, X'', 100)",
                            parameters = 0,
                        )
                    }
                    assertFailsWith<Exception>("$label must reject 31-byte seenBitmap via CHECK") {
                        driver.execute(
                            identifier = null,
                            sql = "${insertPrefix}VALUES ('g1', 'd1', 1, zeroblob(31), 100)",
                            parameters = 0,
                        )
                    }
                    assertFailsWith<Exception>("$label must reject 33-byte seenBitmap via CHECK") {
                        driver.execute(
                            identifier = null,
                            sql = "${insertPrefix}VALUES ('g1', 'd1', 1, zeroblob(33), 100)",
                            parameters = 0,
                        )
                    }

                    // 2. SQLite schema CHECK(highSeq >= 0) rejects negative highSeq directly.
                    assertFailsWith<Exception>("$label must reject negative highSeq via CHECK") {
                        driver.execute(
                            identifier = null,
                            sql = "${insertPrefix}VALUES ('g1', 'd1', -1, zeroblob(32), 100)",
                            parameters = 0,
                        )
                    }

                    // 3. DAO upsertWatermark rejects invalid bitmap sizes and negative highSeq.
                    assertFailsWith<IllegalArgumentException> {
                        dao.upsertWatermark(OriginWatermarkRecord("g1", "d1", 1L, ByteArray(16), 100L))
                    }
                    assertFailsWith<IllegalArgumentException> {
                        dao.upsertWatermark(OriginWatermarkRecord("g1", "d1", -5L, ByteArray(32), 100L))
                    }

                    // 4. DAO getWatermark rejects corrupt persisted rows with IllegalStateException.
                    driver.execute(null, "PRAGMA ignore_check_constraints = ON", 0)
                    try {
                        driver.execute(
                            identifier = null,
                            sql = "${insertPrefix}VALUES ('g-corrupt', 'd-bad-len', 1, zeroblob(12), 100)",
                            parameters = 0,
                        )
                        driver.execute(
                            identifier = null,
                            sql = "${insertPrefix}VALUES ('g-corrupt', 'd-neg-seq', -7, zeroblob(32), 100)",
                            parameters = 0,
                        )
                    } finally {
                        driver.execute(null, "PRAGMA ignore_check_constraints = OFF", 0)
                    }

                    assertFailsWith<IllegalStateException> {
                        dao.getWatermark("g-corrupt", "d-bad-len")
                    }
                    assertFailsWith<IllegalStateException> {
                        dao.getWatermark("g-corrupt", "d-neg-seq")
                    }
                }
            } finally {
                freshDriver.close()
                migratedDriver.close()
            }
        }

    @Test
    fun `allocateNextOriginSeq is strictly monotonic persistent across restarts and keeps 32-byte bitmap`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao1 = SqlSyncGroupDao(db)

                val allocated = mutableListOf<Long>()
                for (i in 1..9) {
                    allocated += dao1.allocateNextOriginSeq("group-seq", "dev-local", updatedAtMs = 1000L + i)
                }
                assertEquals((1L..9L).toList(), allocated)

                val wmAfter9 = dao1.getWatermark("group-seq", "dev-local")
                assertNotNull(wmAfter9)
                assertEquals(9L, wmAfter9.highSeq)
                assertEquals(OriginWatermarkRecord.BITMAP_BYTES, wmAfter9.seenBitmap.size)
                // After 9 consecutive allocations (seqs 1..9), bits 0..8 are set in big-endian layout:
                // byte 31 == 0xFF (bits 0..7), byte 30 == 0x01 (bit 8), bytes 0..29 == 0x00.
                assertEquals(0xFF.toByte(), wmAfter9.seenBitmap[31])
                assertEquals(0x01.toByte(), wmAfter9.seenBitmap[30])
                assertTrue(wmAfter9.seenBitmap.sliceArray(0..29).all { it == 0.toByte() })

                // Re-instantiating DAO simulates process restart: counter resumes strictly at 10.
                val dao2 = SqlSyncGroupDao(db)
                assertEquals(10L, dao2.allocateNextOriginSeq("group-seq", "dev-local", updatedAtMs = 2000L))

                // Independent (groupId, originDeviceId) tuples maintain independent counters.
                assertEquals(1L, dao2.allocateNextOriginSeq("group-seq", "dev-other", updatedAtMs = 2001L))
                assertEquals(1L, dao2.allocateNextOriginSeq("group-other", "dev-local", updatedAtMs = 2002L))
                assertEquals(11L, dao2.allocateNextOriginSeq("group-seq", "dev-local", updatedAtMs = 2003L))
            } finally {
                driver.close()
            }
        }

    @Test
    fun `commitGroupUpdateAndMarkLegacyMigrated is atomic and rolls back cleanly on invalid peer`(): Unit =
        runBlocking {
            val (driver, db) = createFreshV5Database()
            try {
                val dao = SqlSyncGroupDao(db)
                val groupV1 = sampleGroup("group-mig", epoch = 1L, updatedAt = 100L)
                val localMember = sampleMember("group-mig", "dev-local", updatedAt = 100L)
                val evt1 = sampleEvent("evt-1", "group-mig", height = 1L, receivedAt = 100L)
                dao.replaceActiveGroupAtomically(groupV1, listOf(localMember), listOf(evt1))

                // Invalid call (peerDeviceId absent from members) must fail without mutating groupV1.
                val groupV2 = groupV1.copy(epoch = 2L, updatedAt = 200L)
                val evt2 = sampleEvent("evt-2", "group-mig", height = 2L, receivedAt = 200L)
                assertFailsWith<IllegalArgumentException> {
                    dao.commitGroupUpdateAndMarkLegacyMigrated(
                        group = groupV2,
                        members = listOf(localMember),
                        newEvents = listOf(evt2),
                        peerDeviceId = "dev-missing",
                        legacyAppInstanceId = "legacy-win-999",
                        updatedAt = 200L,
                    )
                }
                assertEquals(1L, dao.getActiveSyncGroup()?.epoch)
                assertNull(dao.getRosterEventById("evt-2"))
                assertFalse(dao.isLegacyAppInstanceMigratedToV4("legacy-win-999"))

                // Valid call commits groupV2, new member, new roster event, and migratedToV4=1 atomically.
                val peerMember = sampleMember("group-mig", "dev-win", migratedToV4 = false, updatedAt = 200L)
                dao.commitGroupUpdateAndMarkLegacyMigrated(
                    group = groupV2,
                    members = listOf(localMember, peerMember),
                    newEvents = listOf(evt2),
                    peerDeviceId = "dev-win",
                    legacyAppInstanceId = "legacy-win-999",
                    updatedAt = 250L,
                )

                assertEquals(2L, dao.getActiveSyncGroup()?.epoch)
                assertEquals(1L, countRows(driver, "SyncGroupEntity"))
                assertNotNull(dao.getRosterEventById("evt-2"))
                assertTrue(dao.isLegacyAppInstanceMigratedToV4("legacy-win-999"))
                val storedPeer = dao.getMember("group-mig", "dev-win")
                assertNotNull(storedPeer)
                assertTrue(storedPeer.migratedToV4)
                assertEquals("legacy-win-999", storedPeer.legacyAppInstanceId)

                // Verify runInTransaction rolls back on thrown exception.
                assertFailsWith<IllegalStateException> {
                    dao.runInTransaction {
                        db.syncGroupDatabaseQueries.updateGroupName("ShouldRollback", 999L, "group-mig")
                        error("simulated crash")
                    }
                }
                assertEquals("My Sync Group", dao.getActiveSyncGroup()?.groupName)
            } finally {
                driver.close()
            }
        }

    @Test
    fun `PRAGMA foreign_keys ON enforces PasteEventIndexEntity FK and ON DELETE SET NULL after migration`(): Unit =
        runBlocking {
            val driver = openInMemoryDriver()
            try {
                createLegacyV4Schema(driver)
                Database.Schema.migrate(driver, 4, 5).value
                val db = wrapDatabase(driver)
                val dao = SqlSyncGroupDao(db)

                // Confirm PRAGMA foreign_keys is active (1).
                val fkEnabled =
                    driver
                        .executeQuery(
                            identifier = null,
                            sql = "PRAGMA foreign_keys",
                            mapper = { cursor ->
                                cursor.next()
                                QueryResult.Value(cursor.getLong(0) ?: 0L)
                            },
                            parameters = 0,
                        ).value
                assertEquals(1L, fkEnabled)

                // Inserting a PasteEventIndexEntity referencing a non-existent PasteDataEntity must fail.
                assertFailsWith<Exception> {
                    dao.upsertPasteEventIndex(
                        PasteEventIndexRecord(
                            groupId = "group-fk-mig",
                            originDeviceId = "dev-a",
                            eventId = "evt-orphan",
                            originSeq = 1L,
                            contentSha256 = "hash-orphan",
                            canonicalImageSha256 = null,
                            pasteDataId = 999_999L,
                            transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                            manifestJson = null,
                            createdAt = 1000L,
                        ),
                    )
                }

                // Insert a real PasteDataEntity, link PasteEventIndexEntity, then delete PasteDataEntity.
                db.pasteDatabaseQueries.createPasteDataEntity(
                    appInstanceId = "dev-a",
                    favorite = false,
                    pasteAppearItem = """{"type":"text","value":"fk test"}""",
                    pasteCollection = """[{"type":"text","value":"fk test"}]""",
                    pasteType = 0L,
                    source = "Test",
                    size = 7L,
                    hash = "hash-fk-mig",
                    createTime = 1700002000000L,
                    pasteSearchContent = "fk test",
                    pasteState = 1L,
                    remote = true,
                )
                val pasteId = db.pasteDatabaseQueries.getLastId().executeAsOne()

                dao.upsertPasteEventIndex(
                    PasteEventIndexRecord(
                        groupId = "group-fk-mig",
                        originDeviceId = "dev-a",
                        eventId = "evt-linked",
                        originSeq = 2L,
                        contentSha256 = "hash-fk-mig",
                        canonicalImageSha256 = null,
                        pasteDataId = pasteId,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        manifestJson = """{"v":1}""",
                        createdAt = 1001L,
                    ),
                )
                assertEquals(pasteId, dao.getPasteEventByKey("group-fk-mig", "dev-a", "evt-linked")?.pasteDataId)

                db.pasteDatabaseQueries.deletePasteData(listOf(pasteId))

                val afterDelete = dao.getPasteEventByKey("group-fk-mig", "dev-a", "evt-linked")
                assertNotNull(afterDelete)
                assertNull(afterDelete.pasteDataId)
                assertEquals("hash-fk-mig", afterDelete.contentSha256)
            } finally {
                driver.close()
            }
        }

    private fun sampleGroup(
        groupId: String,
        groupName: String = "My Sync Group",
        epoch: Long = 1L,
        updatedAt: Long = 1000L,
    ): SyncGroupRecord =
        SyncGroupRecord(
            groupId = groupId,
            groupName = groupName,
            localDeviceId = "dev-local",
            epoch = epoch,
            activeKeyEpoch = 1L,
            activeKeyEventId = "key-evt-1",
            headHashesJson = """["head-1"]""",
            compileStatus = SyncGroupRecord.STATUS_CONVERGED,
            activeGskEnc = byteArrayOf(10, 20, 30, 40),
            groupHintKeyEnc = byteArrayOf(50, 60, 70, 80),
            compiledRosterJson = """{"members":[]}""",
            updatedAt = updatedAt,
        )

    private fun sampleMember(
        groupId: String,
        deviceId: String,
        legacyAppInstanceId: String? = null,
        migratedToV4: Boolean = false,
        displayName: String = "Device-$deviceId",
        noteName: String? = null,
        role: String = GroupMemberRecord.ROLE_ADMIN,
        state: String = GroupMemberRecord.STATE_ACTIVE,
        allowSend: Boolean = true,
        allowReceive: Boolean = true,
        updatedAt: Long = 1000L,
    ): GroupMemberRecord =
        GroupMemberRecord(
            groupId = groupId,
            deviceId = deviceId,
            legacyAppInstanceId = legacyAppInstanceId,
            migratedToV4 = migratedToV4,
            displayName = displayName,
            noteName = noteName,
            platform = "macOS",
            role = role,
            state = state,
            signPublicKey = ByteArray(32) { 1 },
            kxPublicKey = ByteArray(32) { 2 },
            machineHint = "hint-$deviceId",
            addEventId = "add-$deviceId",
            endorsementsJson = "[]",
            allowSend = allowSend,
            allowReceive = allowReceive,
            updatedAt = updatedAt,
        )

    private fun sampleEvent(
        eventId: String,
        groupId: String,
        height: Long = 1L,
        receivedAt: Long = 1000L,
    ): GroupRosterEventRecord =
        GroupRosterEventRecord(
            eventId = eventId,
            groupId = groupId,
            height = height,
            eventBytes = byteArrayOf(1, 2, 3, 4),
            receivedAt = receivedAt,
        )
}
