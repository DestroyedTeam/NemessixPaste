package com.destroyedteam.nemessixpaste.db

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import io.mockk.every
import io.mockk.mockk
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopDriverFactoryTest {

    private fun querySingle(
        driver: SqlDriver,
        sql: String,
    ): String? =
        driver
            .executeQuery(
                null,
                sql,
                { cursor ->
                    cursor.next()
                    QueryResult.Value(cursor.getString(0))
                },
                0,
                null,
            ).value

    // Guards against regressing to a multi-statement connectionInitSql: sqlite-jdbc
    // silently executes only its first statement of such a string, leaving
    // synchronous=FULL and busy_timeout at the driver default (3 s), which surfaces
    // as SQLITE_BUSY under concurrent writes.
    @Test
    fun `sqlite pragmas are applied on pooled connections`() {
        val tempDb =
            Files
                .createTempDirectory("nemessixpaste-driver-test")
                .resolve(DesktopDriverFactory.CURRENT_DB_NAME)
        val userDataPathProvider = mockk<UserDataPathProvider>()
        every {
            userDataPathProvider.resolve(DesktopDriverFactory.CURRENT_DB_NAME, AppFileType.DATA)
        } returns tempDb.toOkioPath()

        val factory = DesktopDriverFactory(userDataPathProvider)
        val driver = factory.createDriver()
        try {
            assertEquals("wal", querySingle(driver, "PRAGMA journal_mode"))
            // 1 = NORMAL
            assertEquals("1", querySingle(driver, "PRAGMA synchronous"))
            assertEquals("10000", querySingle(driver, "PRAGMA busy_timeout"))
            assertTrue(Files.exists(tempDb))
        } finally {
            factory.closeDriver()
        }
    }

    @Test
    fun `migrates preview database and WAL sidecars losslessly into nemessixpaste db`() {
        val dataDir = Files.createTempDirectory("nemessixpaste-db-migration-test")
        val legacyDb = dataDir.resolve(DesktopDriverFactory.LEGACY_PREVIEW_DB_NAME)
        val targetDb = dataDir.resolve(DesktopDriverFactory.CURRENT_DB_NAME)

        // Seed a real SQLite WAL database under the preview filename with persisted data.
        DriverManager.getConnection("jdbc:sqlite:$legacyDb").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("PRAGMA journal_mode=WAL")
                stmt.execute("CREATE TABLE legacy_marker (id INTEGER PRIMARY KEY, payload TEXT NOT NULL)")
                stmt.execute("INSERT INTO legacy_marker (id, payload) VALUES (1, 'preserved-history')")
            }
        }
        assertTrue(Files.exists(legacyDb))

        val userDataPathProvider = mockk<UserDataPathProvider>()
        every {
            userDataPathProvider.resolve(DesktopDriverFactory.CURRENT_DB_NAME, AppFileType.DATA)
        } returns targetDb.toOkioPath()

        val factory = DesktopDriverFactory(userDataPathProvider)
        val driver = factory.createDriver()
        try {
            assertTrue(Files.exists(targetDb))
            assertFalse(Files.exists(legacyDb))
            assertEquals("preserved-history", querySingle(driver, "SELECT payload FROM legacy_marker WHERE id = 1"))
        } finally {
            factory.closeDriver()
        }
    }

    @Test
    fun `existing nemessixpaste db is never overwritten by a stale preview db`() {
        val dataDir = Files.createTempDirectory("nemessixpaste-db-no-overwrite-test")
        val legacyDb = dataDir.resolve(DesktopDriverFactory.LEGACY_PREVIEW_DB_NAME)
        val targetDb = dataDir.resolve(DesktopDriverFactory.CURRENT_DB_NAME)

        DriverManager.getConnection("jdbc:sqlite:$legacyDb").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("CREATE TABLE marker (v TEXT)")
                stmt.execute("INSERT INTO marker (v) VALUES ('legacy')")
            }
        }
        DriverManager.getConnection("jdbc:sqlite:$targetDb").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("CREATE TABLE marker (v TEXT)")
                stmt.execute("INSERT INTO marker (v) VALUES ('current')")
            }
        }

        val userDataPathProvider = mockk<UserDataPathProvider>()
        every {
            userDataPathProvider.resolve(DesktopDriverFactory.CURRENT_DB_NAME, AppFileType.DATA)
        } returns targetDb.toOkioPath()

        val factory = DesktopDriverFactory(userDataPathProvider)
        val driver = factory.createDriver()
        try {
            assertEquals("current", querySingle(driver, "SELECT v FROM marker"))
            assertTrue(Files.exists(legacyDb))
        } finally {
            factory.closeDriver()
        }
    }
}
