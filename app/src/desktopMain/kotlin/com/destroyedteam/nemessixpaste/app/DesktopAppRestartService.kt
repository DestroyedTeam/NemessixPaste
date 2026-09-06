package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path
import java.io.File

private const val MAC_APP_BUNDLE_SUFFIX = ".app"

private val MAC_RESTART_HELPER_SCRIPT =
    """
    while /bin/kill -0 "${'$'}1" 2>/dev/null; do
        /bin/sleep 0.2
    done
    exec /usr/bin/open "${'$'}2"
    """.trimIndent()

internal fun resolveMacAppBundlePath(appPath: Path): Path {
    val bundlePath =
        if (appPath.name == "Contents") {
            requireNotNull(appPath.parent) { "macOS Contents path has no app bundle parent: $appPath" }
        } else {
            appPath
        }
    require(bundlePath.name.endsWith(MAC_APP_BUNDLE_SUFFIX, ignoreCase = true)) {
        "macOS app path is not an app bundle: $appPath"
    }
    return bundlePath
}

internal fun macRestartHelperCommand(
    pid: Long,
    appPath: Path,
): List<String> {
    require(pid > 0) { "macOS restart PID must be positive: $pid" }
    val bundlePath = resolveMacAppBundlePath(appPath)
    return listOf(
        "/usr/bin/nohup",
        "/bin/sh",
        "-c",
        MAC_RESTART_HELPER_SCRIPT,
        "nemessixpaste-restart-helper",
        pid.toString(),
        bundlePath.toString(),
    )
}

class DesktopAppRestartService(
    platform: Platform,
    appPathProvider: AppPathProvider,
) : AppRestartService {

    private val appEnvUtils = getAppEnvUtils()

    private val appRestartService: AppRestartService =
        if (platform.isMacos()) {
            MacAppRestartService(appPathProvider)
        } else if (platform.isWindows()) {
            WindowsAppRestartService(appPathProvider)
        } else if (platform.isLinux()) {
            LinuxAppRestartService(appPathProvider)
        } else {
            throw IllegalStateException("Unsupported platform: $platform")
        }

    override fun restart(exitApplication: () -> Unit) {
        if (appEnvUtils.isProduction()) {
            appRestartService.restart(exitApplication)
        } else {
            exitApplication()
        }
    }
}

class MacAppRestartService(
    private val appPathProvider: AppPathProvider,
) : AppRestartService {

    private val logger: KLogger = KotlinLogging.logger {}

    override fun restart(exitApplication: () -> Unit) {
        val pid = ProcessHandle.current().pid()
        val restartLogPath = appPathProvider.resolve("restart.log", AppFileType.LOG)
        runCatching {
            val bundlePath = resolveMacAppBundlePath(appPathProvider.pasteAppPath)
            require(bundlePath.toFile().isDirectory) { "macOS app bundle does not exist: $bundlePath" }
            val command = macRestartHelperCommand(pid, bundlePath)
            logger.info { "Restarting app bundle: $bundlePath after pid $pid exits" }
            val process =
                ProcessBuilder(command)
                    .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                    .redirectOutput(restartLogPath.toFile())
                    .redirectErrorStream(true)
                    .start()
            logger.info { "restart helper pid: ${process.pid()} active: ${process.isAlive}" }
            exitApplication()
        }.onFailure { e ->
            logger.error(e) { "Failed to restart app" }
        }
    }
}

class WindowsAppRestartService(
    private val appPathProvider: AppPathProvider,
) : AppRestartService {

    companion object {
        private const val SCRIPT = "start.bat"
    }

    private val logger: KLogger = KotlinLogging.logger {}

    override fun restart(exitApplication: () -> Unit) {
        val pid = ProcessHandle.current().pid()
        val appPath = appPathProvider.pasteAppJarPath
        val restartLogPath = appPathProvider.resolve("restart.log", AppFileType.LOG)
        val scriptPath = appPath.resolve("bin").resolve(SCRIPT)
        // Path to the application's executable file, passed to the restart script
        val exeFilePath = windowsLauncherPath(appPathProvider.pasteAppPath)

        logger.info { "Restarting app script: $scriptPath\n$exeFilePath\nwith args: $pid" }
        val command =
            listOf(
                "cmd",
                "/c",
                scriptPath.toString(),
                exeFilePath.toString(),
                pid.toString(),
            )
        runCatching {
            require(scriptPath.toFile().isFile && exeFilePath.toFile().isFile) {
                "Windows restart helper or launcher is missing"
            }
            val process =
                ProcessBuilder(command)
                    .redirectOutput(restartLogPath.toFile())
                    .redirectErrorStream(true)
                    .start()
            logger.info { "restart process pid: ${process.pid()} active: ${process.isAlive}" }
            exitApplication()
        }.onFailure { e ->
            logger.error(e) { "Failed to restart app" }
        }
    }
}

class LinuxAppRestartService(
    private val appPathProvider: AppPathProvider,
) : AppRestartService {

    companion object {
        private const val SCRIPT = "start.sh"
    }

    private val logger: KLogger = KotlinLogging.logger {}

    override fun restart(exitApplication: () -> Unit) {
        val pid = ProcessHandle.current().pid()
        val appPath = appPathProvider.pasteAppPath
        val restartLogPath = appPathProvider.resolve("restart.log", AppFileType.LOG)
        val resourceHelper = appPathProvider.pasteAppJarPath.resolve("bin").resolve(SCRIPT)
        val scriptPath =
            if (resourceHelper.toFile().isFile) resourceHelper else appPath.resolve("bin").resolve(SCRIPT)
        val launcher =
            resolveLinuxAutoStartLauncherPath(appPath, System.getenv("APPIMAGE"), System.getenv("APPDIR"))
        logger.info { "Restarting app script: $scriptPath\nwith args: $pid" }
        val command =
            listOf(
                "bash",
                scriptPath.toString(),
                pid.toString(),
                launcher.toString(),
            )
        runCatching {
            require(launcher != null && launcher.toFile().isFile && scriptPath.toFile().isFile) {
                "Linux restart helper or stable launcher is missing"
            }
            val process =
                ProcessBuilder(command)
                    .redirectOutput(restartLogPath.toFile())
                    .redirectErrorStream(true)
                    .start()
            logger.info { "restart process pid: ${process.pid()} active: ${process.isAlive}" }
            exitApplication()
        }.onFailure { e ->
            logger.error(e) { "Failed to restart app" }
        }
    }
}
