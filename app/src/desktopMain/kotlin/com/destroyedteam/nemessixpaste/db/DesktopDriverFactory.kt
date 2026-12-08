package com.destroyedteam.nemessixpaste.db

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.destroyedteam.nemessixpaste.Database
import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class DesktopDriverFactory(
    private val userDataPathProvider: UserDataPathProvider,
) : DriverFactory {
    companion object {
        internal const val CURRENT_DB_NAME: String = "nemessixpaste.db"

        // Pre-1.0 NemessixPaste preview builds (0.0.1-preview.1..preview.3) stored the
        // SQLite database under this filename inside NemessixPaste's own data directory.
        internal const val LEGACY_PREVIEW_DB_NAME: String = "crosspaste.db"
    }

    private val logger = KotlinLogging.logger {}

    override val dbName: String = CURRENT_DB_NAME

    override var sqlDriver: SqlDriver? = null

    private var dataSource: HikariDataSource? = null

    override fun createDriver(): SqlDriver {
        val path = userDataPathProvider.resolve(dbName, appFileType = AppFileType.DATA)
        migrateLegacyPreviewDatabaseIfNeeded(path.toNioPath())

        val config =
            HikariConfig().apply {
                jdbcUrl = "jdbc:sqlite:$path"

                driverClassName = "org.sqlite.JDBC"
                maximumPoolSize = 10
                minimumIdle = 2
                isAutoCommit = true
                poolName = "NemessixPastePool"

                // Pragmas must go through connection properties (sqlite-jdbc's
                // SQLiteConfig): a multi-statement connectionInitSql silently
                // executes only its first statement, leaving synchronous=FULL
                // and busy_timeout at the driver default (3 s) — which surfaced
                // as SQLITE_BUSY under concurrent clipboard-burst writes.
                addDataSourceProperty("journal_mode", "WAL")
                addDataSourceProperty("synchronous", "NORMAL")
                addDataSourceProperty("busy_timeout", "10000")
                addDataSourceProperty("transaction_mode", "IMMEDIATE")
                addDataSourceProperty("foreign_keys", "true")
                // Single-statement init SQL reinforces PRAGMA foreign_keys = ON on every
                // pooled SQLite connection so ON DELETE SET NULL / CASCADE always execute.
                connectionInitSql = "PRAGMA foreign_keys = ON;"
            }

        val hikariDataSource = HikariDataSource(config)
        this.dataSource = hikariDataSource

        val driver = HikariSqliteDriver(hikariDataSource)
        migrateIfNeeded(driver, Database.Schema)
        sqlDriver = driver
        return driver
    }

    /**
     * Losslessly renames an existing NemessixPaste preview database ([LEGACY_PREVIEW_DB_NAME] plus its
     * optional `-wal` and `-shm` sidecar files inside NemessixPaste's own data directory) to
     * [CURRENT_DB_NAME] on first startup after upgrading. Never overwrites an existing
     * [CURRENT_DB_NAME] and never follows symbolic links.
     */
    internal fun migrateLegacyPreviewDatabaseIfNeeded(targetDbPath: Path) {
        if (Files.exists(targetDbPath, LinkOption.NOFOLLOW_LINKS)) return
        val dataDir = targetDbPath.parent ?: return
        val legacyDbPath = dataDir.resolve(LEGACY_PREVIEW_DB_NAME)
        if (!Files.isRegularFile(legacyDbPath, LinkOption.NOFOLLOW_LINKS)) return

        val companionSuffixes = listOf("-wal", "-shm")
        val movedPairs = mutableListOf<Pair<Path, Path>>()
        try {
            // Move WAL/SHM sidecars before the main DB file so targetDbPath only appears once
            // its WAL sidecars are already in place (making interrupted moves safely retryable).
            for (suffix in companionSuffixes) {
                val legacySidecar = dataDir.resolve("$LEGACY_PREVIEW_DB_NAME$suffix")
                val targetSidecar = dataDir.resolve("$CURRENT_DB_NAME$suffix")
                if (
                    Files.isRegularFile(legacySidecar, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.exists(targetSidecar, LinkOption.NOFOLLOW_LINKS)
                ) {
                    Files.move(legacySidecar, targetSidecar, StandardCopyOption.ATOMIC_MOVE)
                    movedPairs += legacySidecar to targetSidecar
                }
            }
            Files.move(legacyDbPath, targetDbPath, StandardCopyOption.ATOMIC_MOVE)
            logger.info { "Migrated NemessixPaste preview database to $CURRENT_DB_NAME" }
        } catch (e: Exception) {
            // Roll back any companion files moved before the failure so the legacy DB stays intact.
            for ((legacySidecar, targetSidecar) in movedPairs.asReversed()) {
                runCatching {
                    if (
                        Files.exists(targetSidecar, LinkOption.NOFOLLOW_LINKS) &&
                        !Files.exists(legacySidecar, LinkOption.NOFOLLOW_LINKS)
                    ) {
                        Files.move(targetSidecar, legacySidecar, StandardCopyOption.ATOMIC_MOVE)
                    }
                }
            }
            throw e
        }
    }

    private fun migrateIfNeeded(
        driver: HikariSqliteDriver,
        schema: SqlSchema<QueryResult.Value<Unit>>,
    ) {
        val transacter = object : TransacterImpl(driver) {}

        transacter.transaction {
            val version = driver.getVersion()

            if (version == 0L) {
                schema.create(driver).value
            }

            if (version < schema.version) {
                schema.migrate(driver, version, schema.version).value
                driver.setVersion(schema.version)
            }
        }
    }

    override fun closeDriver() {
        sqlDriver?.close()
        dataSource?.close()
        sqlDriver = null
        dataSource = null
    }
}
