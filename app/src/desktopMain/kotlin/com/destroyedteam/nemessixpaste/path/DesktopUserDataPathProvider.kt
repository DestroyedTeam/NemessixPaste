package com.destroyedteam.nemessixpaste.path

import com.destroyedteam.nemessixpaste.config.DevConfig
import com.destroyedteam.nemessixpaste.path.LinuxAppPathProvider.Companion.LOCAL
import com.destroyedteam.nemessixpaste.path.LinuxAppPathProvider.Companion.SHARE
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider.Companion.LEGACY_UPSTREAM_DIR_NAME
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider.Companion.USER_DATA_DIR_NAME
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import kotlin.io.path.createTempDirectory

fun getPlatformPathProvider(platform: Platform): PlatformUserDataPathProvider {
    val appEnvUtils = getAppEnvUtils()
    return if (appEnvUtils.isDevelopment()) {
        DevelopmentPlatformUserDataPathProvider()
    } else if (appEnvUtils.isTest()) {
        // In the test environment, DesktopPathProvider will be mocked
        TestPlatformUserDataPathProvider()
    } else {
        if (platform.isWindows()) {
            WindowsPlatformUserDataPathProvider()
        } else if (platform.isMacos()) {
            MacosPlatformUserDataPathProvider()
        } else if (platform.isLinux()) {
            LinuxPlatformUserDataPathProvider()
        } else {
            throw IllegalStateException("Unknown platform: ${platform.name}")
        }
    }
}

class DevelopmentPlatformUserDataPathProvider : PlatformUserDataPathProvider {

    private val systemProperty = getSystemProperty()

    private val composeAppDir = systemProperty.get("user.dir")

    override fun getUserDefaultStoragePath(): Path =
        DevConfig.pasteUserPath?.let {
            val path = it.toPath(normalize = true)
            if (path.isAbsolute) {
                path
            } else {
                composeAppDir.toPath().resolve(it)
            }
        } ?: composeAppDir.toPath()
}

class TestPlatformUserDataPathProvider : PlatformUserDataPathProvider {

    private val tempDir = createTempDirectory(USER_DATA_DIR_NAME)

    override fun getUserDefaultStoragePath(): Path = tempDir.toOkioPath(normalize = true)
}

class WindowsPlatformUserDataPathProvider : PlatformUserDataPathProvider {

    private val systemProperty = getSystemProperty()

    private val userHome: Path = systemProperty.get("user.home").toPath(normalize = true)

    override fun getUserDefaultStoragePath(): Path =
        resolveNemessixPasteUserDataDirectory(
            destination = userHome.resolve(USER_DATA_DIR_NAME),
            legacyCandidates = listOf(userHome.resolve(LEGACY_UPSTREAM_DIR_NAME)),
        )
}

class MacosPlatformUserDataPathProvider : PlatformUserDataPathProvider {

    private val systemProperty = getSystemProperty()

    private val userHome: Path = systemProperty.get("user.home").toPath(normalize = true)

    override fun getUserDefaultStoragePath(): Path {
        val appSupportRoot =
            userHome
                .resolve("Library")
                .resolve("Application Support")
        return resolveNemessixPasteUserDataDirectory(
            destination = appSupportRoot.resolve("NemessixPaste"),
            legacyCandidates = listOf(appSupportRoot.resolve("CrossPaste")),
        )
    }
}

class LinuxPlatformUserDataPathProvider : PlatformUserDataPathProvider {

    private val logger = KotlinLogging.logger {}

    private val migrateLock = Mutex()

    @Volatile private var migrationChecked = false

    private val systemProperty = getSystemProperty()

    private val userHome: Path = systemProperty.get("user.home").toPath(normalize = true)

    override fun getUserDefaultStoragePath(): Path {
        // Migrate the current upstream location and the historic shard typo without
        // overwriting a NemessixPaste directory that has already been initialized.
        val oldPath = userHome.resolve(LOCAL).resolve("shard").resolve(LEGACY_UPSTREAM_DIR_NAME)
        val legacyPath = userHome.resolve(LOCAL).resolve(SHARE).resolve(LEGACY_UPSTREAM_DIR_NAME)
        val newPath = userHome.resolve(LOCAL).resolve(SHARE).resolve(USER_DATA_DIR_NAME)

        if (!migrationChecked) {
            runBlockingMigrationOnce(listOf(legacyPath, oldPath), newPath)
        }

        return newPath
    }

    private fun runBlockingMigrationOnce(
        oldPaths: List<Path>,
        newPath: Path,
    ) {
        // double-check locking
        if (migrationChecked) return

        runBlocking {
            migrateLock.withLock {
                if (migrationChecked) return@withLock

                runCatching {
                    resolveNemessixPasteUserDataDirectory(newPath, oldPaths)
                }.onFailure { e ->
                    logger.error(e) { "Error migrating legacy user data to $newPath" }
                    throw e
                }

                migrationChecked = true
            }
        }
    }
}
