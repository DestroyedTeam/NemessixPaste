package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Locale

internal const val LEGACY_APP_NAME: String = "CrossPaste"
internal const val LINUX_LAUNCHER_NAME: String = "nemessixpaste"
internal const val CURRENT_LINUX_DESKTOP_FILE: String = "nemessixpaste.desktop"
internal const val LEGACY_LINUX_DESKTOP_FILE: String = "crosspaste.desktop"
internal const val LEGACY_MAC_BUNDLE_ID: String = "com.crosspaste.mac"

private const val LEGACY_MAC_ARCHIVE_SUFFIX = ".disabled-by-nemessixpaste"

internal fun resolveMacLauncherPath(appPath: Path): Path {
    // Compose Desktop reports the bundle's Contents directory, while Conveyor
    // reports the .app root. Accept both layouts instead of ever producing
    // .../Contents/Contents/MacOS/<app> in the LaunchAgent.
    val contentsPath = if (appPath.name == "Contents") appPath else appPath.resolve("Contents")
    return contentsPath.resolve("MacOS").resolve(AppName)
}

internal fun windowsRunRegistryValue(executablePath: Path): String = "\"$executablePath\" --minimize"

internal fun windowsRunRegistryValueNamesToRemove(): List<String> =
    listOf(LEGACY_APP_NAME, AppName).distinctBy { it.lowercase(Locale.ROOT) }

internal fun windowsLauncherPath(appPath: Path): Path {
    val composeLauncher = appPath.resolve("$AppName.exe")
    return if (composeLauncher.toFile().isFile) composeLauncher else appPath.resolve("bin").resolve("$AppName.exe")
}

internal fun linuxLauncherPath(appPath: Path): Path {
    val composeLauncher = appPath.resolve("bin").resolve(AppName)
    return if (composeLauncher.toFile().isFile) composeLauncher else appPath.resolve("bin").resolve(LINUX_LAUNCHER_NAME)
}

/**
 * Resolves the stable executable that a Linux desktop entry may retain.
 *
 * AppImage mounts are deliberately temporary (`/tmp/.mount_*`), so the
 * packaged launcher below [appPath] must never be persisted in that case.
 * The AppImage runtime exports the original image through `APPIMAGE`; `APPDIR`
 * is also exported and lets us fail closed if `APPIMAGE` is unexpectedly
 * missing. A present but malformed `APPIMAGE` is not treated as a normal
 * package, because falling back would persist the ephemeral mount path.
 */
internal fun resolveLinuxAutoStartLauncherPath(
    appPath: Path,
    appImageEnv: String?,
    appDirEnv: String? = null,
): Path? {
    if (appImageEnv == null) {
        return if (appDirEnv == null) linuxLauncherPath(appPath) else null
    }
    if (appImageEnv.isEmpty()) return null

    return runCatching { appImageEnv.toPath(normalize = false) }
        .getOrNull()
        ?.takeIf { path -> path.isAbsolute && path.name.isNotEmpty() }
}

internal fun linuxAutostartDesktopFileNamesToRemove(): List<String> =
    listOf(LEGACY_LINUX_DESKTOP_FILE, CURRENT_LINUX_DESKTOP_FILE)

/**
 * Quotes one argv element according to the Desktop Entry Specification's two
 * escaping passes (string-value parsing, then Exec quoting).
 *
 * The Exec parser is not a shell, but leaving a reserved character unquoted
 * can still split the executable path or turn part of it into another argv
 * element. Percent signs are doubled so file names cannot be interpreted as
 * field codes. Control characters and '=' cannot be represented as an Exec
 * executable and therefore fail closed.
 */
internal fun linuxDesktopExecArgument(value: String): String? {
    if (
        value.isEmpty() ||
        '=' in value ||
        value.any { character -> character.code < 0x20 || character.code == 0x7f }
    ) {
        return null
    }

    val escaped =
        buildString {
            value.forEach { character ->
                when (character) {
                    '\\' -> repeat(4) { append('\\') }
                    '"', '`', '$' -> {
                        repeat(2) { append('\\') }
                        append(character)
                    }
                    '%' -> append("%%")
                    else -> append(character)
                }
            }
        }
    return "\"$escaped\""
}

internal fun linuxAutoStartDesktopEntry(
    appName: String,
    launcherPath: Path,
): String? {
    val execArgument = linuxDesktopExecArgument(launcherPath.toString()) ?: return null
    return """
        [Desktop Entry]
        Type=Application
        Name=$appName
        Exec=$execArgument --minimize
        Categories=Utility
        Terminal=false
        X-GNOME-Autostart-enabled=true
        X-GNOME-Autostart-Delay=10
        X-MATE-Autostart-Delay=10
        X-KDE-autostart-after=panel
        """.trimIndent()
}

internal fun legacyMacLaunchAgentArchiveFileName(
    sourceFileName: String,
    sourceIdentity: ByteArray,
    variant: Int,
): String {
    require(variant >= 0) { "Archive variant must not be negative" }
    val baseName = "$sourceFileName$LEGACY_MAC_ARCHIVE_SUFFIX"
    if (variant == 0) return baseName

    val digest =
        MessageDigest
            .getInstance("SHA-256")
            .digest(sourceIdentity)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    return if (variant == 1) "$baseName.$digest" else "$baseName.$digest.$variant"
}

private fun archiveIdentity(path: java.nio.file.Path): ByteArray? =
    when {
        Files.isSymbolicLink(path) ->
            byteArrayOf(1) + Files.readSymbolicLink(path).toString().encodeToByteArray()
        Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ->
            byteArrayOf(2) + Files.readAllBytes(path)
        else -> null
    }

/**
 * Moves the legacy LaunchAgent out of launchd's login scan directory without
 * replacing any existing archive. The first archive name stays stable; when
 * it is occupied by different content, a deterministic content-hash variant
 * is used instead. An identical existing archive is treated as a safe dedupe.
 */
internal fun archiveLegacyMacLaunchAgent(
    source: Path,
    archiveDirectory: Path,
): Path? {
    val sourceNio = source.toNioPath()
    if (!Files.exists(sourceNio, LinkOption.NOFOLLOW_LINKS)) return null

    val archiveDirectoryNio = archiveDirectory.toNioPath()
    Files.createDirectories(archiveDirectoryNio)
    val sourceIdentity = archiveIdentity(sourceNio) ?: source.name.encodeToByteArray()
    var variant = 0

    while (true) {
        val archiveName =
            legacyMacLaunchAgentArchiveFileName(
                sourceFileName = source.name,
                sourceIdentity = sourceIdentity,
                variant = variant,
            )
        val destination = archiveDirectoryNio.resolve(archiveName)
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            val destinationIdentity = archiveIdentity(destination)
            if (destinationIdentity != null && destinationIdentity.contentEquals(sourceIdentity)) {
                Files.delete(sourceNio)
                return destination.toOkioPath()
            }
            variant += 1
            continue
        }

        try {
            Files.move(sourceNio, destination)
            return destination.toOkioPath()
        } catch (_: FileAlreadyExistsException) {
            // A concurrent writer claimed this candidate. Re-evaluate it and
            // continue to the next deterministic variant without overwriting.
            variant += 1
        }
    }
}

internal fun escapeXmlText(value: String): String =
    value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

internal fun macLaunchAgentPlist(
    bundleID: String,
    launcherPath: Path,
): String {
    val escapedBundleID = escapeXmlText(bundleID)
    val escapedLauncherPath = escapeXmlText(launcherPath.toString())
    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>Label</key>
            <string>$escapedBundleID</string>
            <key>ProgramArguments</key>
            <array>
                <string>$escapedLauncherPath</string>
                <string>--minimize</string>
            </array>
            <key>RunAtLoad</key>
            <true/>
        </dict>
        </plist>
        """.trimIndent()
}

class DesktopAppStartUpService(
    appLaunchState: DesktopAppLaunchState,
    appPathProvider: AppPathProvider,
    configManager: DesktopConfigManager,
    platform: Platform,
) : AppStartUpService {

    private val appEnvUtils = getAppEnvUtils()

    private val isProduction = appEnvUtils.isProduction()

    private val appStartUpService: AppStartUpService =
        if (platform.isMacos()) {
            MacAppStartUpService(configManager, appPathProvider)
        } else if (platform.isWindows()) {
            WindowsAppStartUpService(appLaunchState, appPathProvider, configManager)
        } else if (platform.isLinux()) {
            LinuxAppStartUpService(appPathProvider, configManager)
        } else {
            throw IllegalStateException("Unsupported platform: $platform")
        }

    override fun followConfig() {
        if (isProduction) {
            appStartUpService.followConfig()
        }
    }

    override fun isAutoStartUp(): Boolean =
        if (isProduction) {
            appStartUpService.isAutoStartUp()
        } else {
            false
        }

    override fun makeAutoStartUp() {
        if (isProduction) {
            appStartUpService.makeAutoStartUp()
        }
    }

    override fun removeAutoStartUp() {
        if (isProduction) {
            appStartUpService.removeAutoStartUp()
        }
    }
}

class MacAppStartUpService(
    private val configManager: DesktopConfigManager,
    private val appPathProvider: AppPathProvider,
) : AppStartUpService {

    private val logger: KLogger = KotlinLogging.logger {}

    private val bundleID = getSystemProperty().get("mac.bundleID")

    private val plist = "$bundleID.plist"

    private val filePersist = FilePersist

    private val plistPath = appPathProvider.userHome.resolve("Library/LaunchAgents/$plist")

    private val legacyPlistPath =
        appPathProvider.userHome.resolve("Library/LaunchAgents/$LEGACY_MAC_BUNDLE_ID.plist")

    private val disabledLaunchAgentsPath =
        appPathProvider.userHome.resolve("Library/LaunchAgents.disabled")

    private fun expectedPlist(): String =
        macLaunchAgentPlist(
            bundleID = bundleID,
            launcherPath = resolveMacLauncherPath(appPathProvider.pasteAppPath),
        )

    private fun archiveLegacyAutoStartUp() {
        archiveLegacyMacLaunchAgent(legacyPlistPath, disabledLaunchAgentsPath)?.let { archivedPath ->
            logger.info { "Archived legacy auto startup at $archivedPath" }
        }
    }

    override fun followConfig() {
        if (configManager.getCurrentConfig().enableAutoStartUp) {
            makeAutoStartUp()
        } else {
            removeAutoStartUp()
        }
    }

    override fun isAutoStartUp(): Boolean =
        runCatching {
            val file = plistPath.toFile()
            file.exists() && file.readText() == expectedPlist()
        }.getOrElse { e ->
            logger.error(e) { "Failed to check auto startup" }
            false
        }

    override fun makeAutoStartUp() {
        runCatching {
            // Retire NemessixPaste first. If archival fails, do not create a
            // second login launcher that could start both products.
            archiveLegacyAutoStartUp()
            if (!isAutoStartUp()) {
                logger.info { "Create or repair auto startup" }
                filePersist
                    .createOneFilePersist(plistPath)
                    .saveBytes(expectedPlist().encodeToByteArray())
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to make auto startup" }
        }
    }

    override fun removeAutoStartUp() {
        runCatching {
            archiveLegacyAutoStartUp()
            if (Files.exists(plistPath.toNioPath(), LinkOption.NOFOLLOW_LINKS)) {
                logger.info { "Remove auto startup" }
                Files.delete(plistPath.toNioPath())
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to remove auto startup" }
        }
    }
}

class WindowsAppStartUpService(
    appLaunchState: DesktopAppLaunchState,
    appPathProvider: AppPathProvider,
    private val configManager: DesktopConfigManager,
) : AppStartUpService {

    private val logger: KLogger = KotlinLogging.logger {}

    private val isMicrosoftStore = appLaunchState.installFrom == MICROSOFT_STORE

    private val appExePath = windowsLauncherPath(appPathProvider.pasteAppPath)

    // This private fork has no Microsoft Store identity. Reusing NemessixPaste's PFN
    // would register a command that launches a different product, so Store startup
    // stays disabled until NemessixPaste has its own assigned package identity.
    private fun getRegValue(): String? = if (isMicrosoftStore) null else windowsRunRegistryValue(appExePath)

    override fun followConfig() {
        if (configManager.getCurrentConfig().enableAutoStartUp) {
            makeAutoStartUp()
        } else {
            removeAutoStartUp()
        }
    }

    override fun isAutoStartUp(): Boolean {
        val expectedValue = getRegValue() ?: return false
        val command =
            listOf(
                "reg",
                "query",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                "/v",
                AppName,
            )

        runCatching {
            val process =
                ProcessBuilder()
                    .command(command)
                    .start()

            val result =
                process.inputStream.bufferedReader().use { reader ->
                    reader.lineSequence().firstOrNull { it.contains("REG_SZ") }
                }
            process.waitFor()

            if (result != null) {
                val registryValue = result.substringAfter("REG_SZ").trim()
                if (registryValue.equals(expectedValue, ignoreCase = true)) {
                    logger.info { "$AppName is set to start on boot with the correct path." }
                    return true
                } else {
                    logger.info { "$AppName is set to start on boot with the path is not current path." }
                    return false
                }
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to check if $AppName is set to start on boot." }
        }
        logger.info { "$AppName is not set to start on boot." }
        return false
    }

    override fun makeAutoStartUp() {
        runCatching {
            // Run value names are case-insensitive on Windows; deleting the
            // canonical legacy name retires every casing of NemessixPaste.
            check(deleteRunValue(LEGACY_APP_NAME)) {
                "Unable to remove the legacy $LEGACY_APP_NAME Run value"
            }
            val registryValue = getRegValue()
            if (registryValue == null) {
                logger.warn { "Auto startup is unavailable until NemessixPaste has a Microsoft Store identity." }
                return@runCatching
            }
            if (!isAutoStartUp()) {
                val command =
                    listOf(
                        "reg",
                        "add",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                        "/v",
                        AppName,
                        "/d",
                        registryValue,
                        "/f",
                    )
                val process =
                    ProcessBuilder()
                        .command(command)
                        .redirectErrorStream(true)
                        .start()

                process.inputStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()

                if (exitCode == 0) {
                    logger.info { "Command executed successfully: $command" }
                } else {
                    logger.warn { "Command exited with code $exitCode: ${command.joinToString(" ")}" }
                }
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to make auto startup" }
        }
    }

    override fun removeAutoStartUp() {
        runCatching {
            val failedNames = windowsRunRegistryValueNamesToRemove().filterNot(::deleteRunValue)
            check(failedNames.isEmpty()) {
                "Unable to remove Run values: ${failedNames.joinToString()}"
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to remove auto startup" }
        }
    }

    private fun deleteRunValue(valueName: String): Boolean {
        val command =
            listOf(
                "reg",
                "delete",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                "/v",
                valueName,
                "/f",
            )
        val process =
            ProcessBuilder()
                .command(command)
                .redirectErrorStream(true)
                .start()
        process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        // reg.exe returns 1 when the value does not exist; cleanup is idempotent.
        if (exitCode == 0) {
            logger.info { "Auto startup removed successfully for $valueName" }
            return true
        } else if (exitCode != 1) {
            logger.warn { "Command exited with code $exitCode: ${command.joinToString(" ")}" }
            return false
        }
        return true
    }
}

class LinuxAppStartUpService(
    private val appPathProvider: AppPathProvider,
    private val configManager: DesktopConfigManager,
    private val environment: (String) -> String? = System::getenv,
) : AppStartUpService {

    private val logger: KLogger = KotlinLogging.logger {}

    private val desktopFile = CURRENT_LINUX_DESKTOP_FILE

    private val filePersist = FilePersist

    private fun expectedDesktopFile(): String? =
        resolveLinuxAutoStartLauncherPath(
            appPath = appPathProvider.pasteAppPath,
            appImageEnv = environment("APPIMAGE"),
            appDirEnv = environment("APPDIR"),
        )?.let { launcherPath -> linuxAutoStartDesktopEntry(AppName, launcherPath) }

    override fun followConfig() {
        if (configManager.getCurrentConfig().enableAutoStartUp) {
            makeAutoStartUp()
        } else {
            removeAutoStartUp()
        }
    }

    override fun isAutoStartUp(): Boolean =
        runCatching {
            val expectedDesktopFile = expectedDesktopFile() ?: return@runCatching false
            val file =
                appPathProvider.userHome
                    .resolve(".config/autostart/$desktopFile")
                    .toFile()
            file.exists() && file.readText() == expectedDesktopFile
        }.getOrElse { e ->
            logger.error(e) { "Failed to check auto startup" }
            false
        }

    override fun makeAutoStartUp() {
        runCatching {
            val expectedDesktopFile = expectedDesktopFile()
            if (expectedDesktopFile == null) {
                logger.warn {
                    "Auto startup was not created because no stable Linux launcher path is available."
                }
                return@runCatching
            }
            // Do not register the fork until the legacy entry is gone; this
            // keeps the next login from launching both applications.
            deleteDesktopFile(LEGACY_LINUX_DESKTOP_FILE)
            val desktopFilePath = appPathProvider.userHome.resolve(".config/autostart/$desktopFile")
            if (!desktopFilePath.toFile().exists() || desktopFilePath.toFile().readText() != expectedDesktopFile) {
                logger.info { "Make auto startup" }
                filePersist
                    .createOneFilePersist(desktopFilePath)
                    .saveBytes(expectedDesktopFile.encodeToByteArray())
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to make auto startup" }
        }
    }

    override fun removeAutoStartUp() {
        runCatching {
            linuxAutostartDesktopFileNamesToRemove().forEach(::deleteDesktopFile)
        }.onFailure { e ->
            logger.error(e) { "Failed to remove auto startup" }
        }
    }

    private fun deleteDesktopFile(fileName: String) {
        val path =
            appPathProvider.userHome
                .resolve(".config/autostart/$fileName")
                .toNioPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            logger.info { "Remove auto startup file $fileName" }
            Files.delete(path)
        }
    }
}
