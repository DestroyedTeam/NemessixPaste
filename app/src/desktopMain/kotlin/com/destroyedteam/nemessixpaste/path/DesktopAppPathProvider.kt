package com.destroyedteam.nemessixpaste.path

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.config.DevConfig
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider.Companion.LEGACY_UPSTREAM_DIR_NAME
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider.Companion.USER_DATA_DIR_NAME
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import com.destroyedteam.nemessixpaste.utils.noOptionParent
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.nio.file.Paths

interface AppPathProvider : PathProvider {

    val userHome: Path

    val pasteAppPath: Path

    val pasteAppJarPath: Path

    val pasteAppExePath: Path

    val pasteUserPath: Path
}

class DesktopPathProvider(
    private val pasteAppPath: Path,
    private val pasteUserPath: Path,
) : PathProvider {

    override fun resolve(
        fileName: String?,
        appFileType: AppFileType,
    ): Path {
        val path =
            when (appFileType) {
                AppFileType.APP -> pasteAppPath
                AppFileType.LOG -> pasteUserPath.resolve("logs")
                AppFileType.ENCRYPT -> pasteUserPath.resolve("encrypt")
                AppFileType.USER -> pasteUserPath
                AppFileType.MODULE -> pasteUserPath.resolve("module")
                else -> pasteAppPath
            }

        autoCreateDir(path)

        return fileName?.let {
            path.resolve(fileName)
        } ?: path
    }
}

class DesktopAppPathProvider(
    private val platform: Platform,
) : AppPathProvider {

    private val appEnvUtils = getAppEnvUtils()

    private val appPathProvider = getAppPathProvider()

    override val userHome: Path = appPathProvider.userHome

    override val pasteAppPath: Path = appPathProvider.pasteAppPath

    override val pasteAppJarPath: Path = appPathProvider.pasteAppJarPath

    override val pasteAppExePath: Path = appPathProvider.pasteAppExePath

    override val pasteUserPath: Path = appPathProvider.pasteUserPath

    override fun resolve(
        fileName: String?,
        appFileType: AppFileType,
    ): Path = appPathProvider.resolve(fileName, appFileType)

    private fun getAppPathProvider(): AppPathProvider =
        if (appEnvUtils.isDevelopment()) {
            DevelopmentAppPathProvider(platform)
        } else if (appEnvUtils.isTest()) {
            // In the test environment, DesktopAppPathProvider will be mocked
            this
        } else {
            if (platform.isWindows()) {
                WindowsAppPathProvider()
            } else if (platform.isMacos()) {
                MacosAppPathProvider()
            } else if (platform.isLinux()) {
                LinuxAppPathProvider()
            } else {
                throw IllegalStateException("Unknown platform: ${platform.name}")
            }
        }
}

class DevelopmentAppPathProvider(
    private val platform: Platform,
) : AppPathProvider {

    private val systemProperty = getSystemProperty()

    private val composeAppDir = systemProperty.get("user.dir")

    override val userHome: Path = Paths.get(systemProperty.get("user.home")).toOkioPath()

    override val pasteAppPath: Path = getAppPath()

    override val pasteAppJarPath: Path = getResources()

    override val pasteAppExePath: Path = getResources()

    override val pasteUserPath: Path = getUserPath()

    private val pathProvider: PathProvider = DesktopPathProvider(pasteAppPath, pasteUserPath)

    private fun getAppPath(): Path =
        DevConfig.pasteAppPath?.let {
            val path = it.toPath(normalize = true)
            if (path.isAbsolute) {
                path
            } else {
                composeAppDir.toPath().resolve(it)
            }
        } ?: composeAppDir.toPath()

    private fun getUserPath(): Path =
        DevConfig.pasteUserPath?.let {
            val path = it.toPath(normalize = true)
            if (path.isAbsolute) {
                path
            } else {
                composeAppDir.toPath().resolve(it)
            }
        } ?: composeAppDir.toPath()

    private fun getResources(): Path {
        val resources = composeAppDir.toPath().resolve("resources")
        val platformAndArch =
            if (platform.isWindows() && platform.is64bit()) {
                "windows-x64"
            } else if (platform.isMacos()) {
                if (platform.arch.contains("x86_64")) {
                    "macos-x64"
                } else {
                    "macos-arm64"
                }
            } else if (platform.isLinux() && platform.is64bit()) {
                if (platform.arch.contains("aarch64") || platform.arch.contains("arm")) {
                    "linux-arm64"
                } else {
                    "linux-x64"
                }
            } else {
                throw IllegalStateException("Unknown platform: ${platform.name}")
            }
        return resources.resolve(platformAndArch)
    }

    override fun resolve(
        fileName: String?,
        appFileType: AppFileType,
    ): Path = pathProvider.resolve(fileName, appFileType)
}

class WindowsAppPathProvider : AppPathProvider {

    private val systemProperty = getSystemProperty()

    override val userHome: Path = Paths.get(systemProperty.get("user.home")).toOkioPath()

    override val pasteAppPath: Path = resolveWindowsPackagedAppRoot(getAppJarPath())

    override val pasteAppJarPath: Path = getAppJarPath()

    override val pasteAppExePath: Path = getAppExePath()

    override val pasteUserPath: Path = getUserPath()

    private val pathProvider: PathProvider = DesktopPathProvider(pasteAppPath, pasteUserPath)

    private fun getAppJarPath(): Path {
        systemProperty.getOption("compose.application.resources.dir")?.let {
            return it.toPath()
        }
        systemProperty.getOption("skiko.library.path")?.let {
            return it.toPath()
        }
        throw IllegalStateException("Could not find app path")
    }

    private fun getAppExePath(): Path = resolveWindowsRuntimeLibraryPath(systemProperty.get("java.home"))

    private fun getUserPath(): Path =
        resolveNemessixPasteUserDataDirectory(
            destination = userHome.resolve(USER_DATA_DIR_NAME),
            legacyCandidates = listOf(userHome.resolve(LEGACY_UPSTREAM_DIR_NAME)),
        )

    override fun resolve(
        fileName: String?,
        appFileType: AppFileType,
    ): Path = pathProvider.resolve(fileName, appFileType)
}

class MacosAppPathProvider : AppPathProvider {

    /**
     * .
     * ├── Info.plist
     * ├── MacOS
     * ├── PkgInfo
     * ├── Resources
     * ├── _CodeSignature
     * ├── app
     * └── runtime
     */
    private val systemProperty = getSystemProperty()

    override val userHome: Path = Paths.get(systemProperty.get("user.home")).toOkioPath()

    override val pasteAppPath: Path = getAppJarPath().noOptionParent.noOptionParent.normalized()

    override val pasteAppJarPath: Path = getAppJarPath()

    override val pasteAppExePath: Path = getAppExePath()

    override val pasteUserPath: Path = getUserPath()

    private val pathProvider: PathProvider = DesktopPathProvider(pasteAppPath, pasteUserPath)

    private fun getAppJarPath(): Path {
        systemProperty.getOption("compose.application.resources.dir")?.let {
            return it.toPath()
        }
        systemProperty.getOption("skiko.library.path")?.let {
            return it.toPath()
        }
        throw IllegalStateException("Could not find app path")
    }

    private fun getAppExePath(): Path = resolveMacosRuntimeLibraryPath(systemProperty.get("java.home"))

    private fun getUserPath(): Path {
        val appSupportRoot =
            userHome
                .resolve("Library")
                .resolve("Application Support")
        return resolveNemessixPasteUserDataDirectory(
            destination = appSupportRoot.resolve("NemessixPaste"),
            legacyCandidates = listOf(appSupportRoot.resolve("CrossPaste")),
        )
    }

    override fun resolve(
        fileName: String?,
        appFileType: AppFileType,
    ): Path = pathProvider.resolve(fileName, appFileType)
}

/**
 * Resolves the native-library directory from the JVM that is actually running
 * the packaged app. Deriving it from `compose.application.resources.dir` is
 * incorrect on macOS: resources live below `Contents/app/resources`, while the
 * packaged runtime is a sibling at `Contents/runtime/Contents/Home`.
 */
internal fun resolveMacosRuntimeLibraryPath(javaHome: String): Path =
    javaHome
        .toPath()
        .resolve("lib")
        .normalized()

// Compose and Conveyor place resources differently. Native dependencies belong
// to the running JVM, not to a path guessed from the resource directory.
internal fun resolveWindowsRuntimeLibraryPath(javaHome: String): Path = javaHome.toPath().resolve("bin").normalized()

internal fun resolveLinuxRuntimeLibraryPath(javaHome: String): Path = javaHome.toPath().resolve("lib").normalized()

internal fun resolveWindowsPackagedAppRoot(resources: Path): Path =
    if (resources.name == "resources" && resources.parent?.name == "app") {
        resources.noOptionParent.noOptionParent.normalized()
    } else {
        resources.noOptionParent.normalized()
    }

internal fun resolveLinuxPackagedAppRoot(resources: Path): Path =
    if (resources.name == "resources" && resources.parent?.name == "app" && resources.parent?.parent?.name == "lib") {
        resources.noOptionParent.noOptionParent.noOptionParent
            .normalized()
    } else {
        resources.noOptionParent.noOptionParent.normalized()
    }

class LinuxAppPathProvider : AppPathProvider {

    companion object {

        const val LOCAL = ".local"
        const val SHARE = "share"
    }

    private val systemProperty = getSystemProperty()

    override val userHome: Path = Paths.get(systemProperty.get("user.home")).toOkioPath()

    override val pasteAppPath: Path = resolveLinuxPackagedAppRoot(getAppJarPath())

    override val pasteAppJarPath: Path = getAppJarPath()

    override val pasteAppExePath: Path = getAppExePath()

    override val pasteUserPath: Path = getUserPath()

    private val pathProvider: PathProvider = DesktopPathProvider(pasteAppPath, pasteUserPath)

    private fun getAppJarPath(): Path {
        systemProperty.getOption("compose.application.resources.dir")?.let {
            return it.toPath()
        }
        systemProperty.getOption("skiko.library.path")?.let {
            return it.toPath()
        }
        throw IllegalStateException("Could not find app path")
    }

    private fun getAppExePath(): Path = resolveLinuxRuntimeLibraryPath(systemProperty.get("java.home"))

    private fun getUserPath(): Path =
        resolveNemessixPasteUserDataDirectory(
            destination = userHome.resolve(LOCAL).resolve(SHARE).resolve(USER_DATA_DIR_NAME),
            legacyCandidates =
                listOf(
                    userHome.resolve(LOCAL).resolve(SHARE).resolve(LEGACY_UPSTREAM_DIR_NAME),
                    userHome.resolve(LOCAL).resolve("shard").resolve(LEGACY_UPSTREAM_DIR_NAME),
                ),
        )

    override fun resolve(
        fileName: String?,
        appFileType: AppFileType,
    ): Path = pathProvider.resolve(fileName, appFileType)
}
