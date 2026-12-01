package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.presist.FilePersist
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermission

class DesktopPidFileService(
    private val appPathProvider: AppPathProvider,
    private val appExitService: AppExitService,
) {

    private val logger = KotlinLogging.logger {}

    companion object {
        // The Windows native messaging bridge script locates this file via %~dp0,
        // so it must stay in the same directory as the script (pasteUserPath).
        const val PID_FILE_NAME = "nemessixpaste.pid"
    }

    val pidFilePath: Path
        get() = appPathProvider.pasteUserPath.resolve(PID_FILE_NAME)

    fun start() {
        val pid = ProcessHandle.current().pid().toString()
        FilePersist
            .createOneFilePersist(pidFilePath)
            .saveBytes(pid.encodeToByteArray())
        restrictPosixPermissions(pidFilePath.toNioPath())
        appExitService.beforeExitList.add {
            runCatching { pidFilePath.toFile().delete() }
        }
        logger.info { "PID file written: $pidFilePath (pid=$pid)" }
    }

    /**
     * Debian/Ubuntu default to User Private Groups (`umask 0002`), leaving new
     * files/directories group-writable (`0664` / `0775`). Restrict the PID file
     * to owner-only (`0600`) and strip group/world write bits from its parent
     * directory so [com.destroyedteam.nemessixpaste.cli.CliReopenClient]'s strict
     * single-instance trust check succeeds without weakening its boundary.
     */
    private fun restrictPosixPermissions(path: java.nio.file.Path) {
        if (!path.fileSystem.supportedFileAttributeViews().contains("posix")) return
        runCatching {
            if (!Files.isSymbolicLink(path)) {
                Files.setPosixFilePermissions(
                    path,
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            }
            val parent = path.parent
            if (parent != null && Files.isDirectory(parent, NOFOLLOW_LINKS)) {
                val perms = Files.getPosixFilePermissions(parent, NOFOLLOW_LINKS)
                val tightened = perms - PosixFilePermission.GROUP_WRITE - PosixFilePermission.OTHERS_WRITE
                if (tightened != perms) {
                    Files.setPosixFilePermissions(parent, tightened)
                }
            }
        }.onFailure { e ->
            logger.warn(e) { "Failed to tighten POSIX permissions for PID file $path" }
        }
    }
}
