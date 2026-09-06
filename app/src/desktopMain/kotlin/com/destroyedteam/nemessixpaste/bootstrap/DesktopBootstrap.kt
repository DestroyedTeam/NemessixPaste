package com.destroyedteam.nemessixpaste.bootstrap

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.config.migrateAppInstanceIdIfNeeded
import com.destroyedteam.nemessixpaste.net.LanBypassProxySelector
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.ui.AwtExceptionHandler
import io.github.oshai.kotlinlogging.KLogger
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import kotlin.io.path.name

internal const val JNATIVEHOOK_LIBRARY_PATH_PROPERTY = "jnativehook.lib.path"
internal const val JNATIVEHOOK_SESSION_DIRECTORY_PREFIX = "session-"
internal const val JNATIVEHOOK_SESSION_OWNER_FILE = ".owner-pid"

private val JNATIVEHOOK_STALE_SESSION_AGE: Duration = Duration.ofDays(7)

private val PRIVATE_DIRECTORY_PERMISSIONS: Set<PosixFilePermission> =
    PosixFilePermissions.fromString("rwx------")

private val PRIVATE_FILE_PERMISSIONS: Set<PosixFilePermission> =
    PosixFilePermissions.fromString("rw-------")

private fun java.nio.file.Path.supportsPosixPermissions(): Boolean =
    fileSystem.supportedFileAttributeViews().contains("posix")

private fun hardenDirectory(directory: java.nio.file.Path) {
    if (directory.supportsPosixPermissions()) {
        Files.setPosixFilePermissions(directory, PRIVATE_DIRECTORY_PERMISSIONS)
    }
}

private fun createPrivateSessionDirectory(baseDirectory: java.nio.file.Path): java.nio.file.Path =
    if (baseDirectory.supportsPosixPermissions()) {
        Files.createTempDirectory(
            baseDirectory,
            JNATIVEHOOK_SESSION_DIRECTORY_PREFIX,
            PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY_PERMISSIONS),
        )
    } else {
        Files.createTempDirectory(baseDirectory, JNATIVEHOOK_SESSION_DIRECTORY_PREFIX)
    }

private fun writeSessionOwner(sessionDirectory: java.nio.file.Path) {
    val ownerFile = sessionDirectory.resolve(JNATIVEHOOK_SESSION_OWNER_FILE)
    val owner = ProcessHandle.current().pid().toString()
    Files.writeString(ownerFile, owner, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    if (sessionDirectory.supportsPosixPermissions()) {
        Files.setPosixFilePermissions(ownerFile, PRIVATE_FILE_PERMISSIONS)
    }
}

private fun isOwnedByRunningProcess(sessionDirectory: java.nio.file.Path): Boolean {
    val ownerFile = sessionDirectory.resolve(JNATIVEHOOK_SESSION_OWNER_FILE)
    if (!Files.isRegularFile(ownerFile, LinkOption.NOFOLLOW_LINKS)) {
        return false
    }
    val ownerPid = runCatching { Files.readString(ownerFile).trim().toLong() }.getOrNull() ?: return false
    return runCatching { ProcessHandle.of(ownerPid).map { it.isAlive }.orElse(false) }.getOrDefault(false)
}

private fun deleteDirectoryWithoutFollowingLinks(directory: java.nio.file.Path) {
    Files.walkFileTree(
        directory,
        object : SimpleFileVisitor<java.nio.file.Path>() {
            override fun visitFile(
                file: java.nio.file.Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(
                file: java.nio.file.Path,
                exc: IOException,
            ): FileVisitResult = throw exc

            override fun postVisitDirectory(
                dir: java.nio.file.Path,
                exc: IOException?,
            ): FileVisitResult {
                exc?.let { throw it }
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        },
    )
}

internal fun cleanupStaleJNativeHookSessionDirectories(
    baseDirectory: java.nio.file.Path,
    now: Instant = Instant.now(),
    staleAfter: Duration = JNATIVEHOOK_STALE_SESSION_AGE,
): Int {
    if (!Files.isDirectory(baseDirectory, LinkOption.NOFOLLOW_LINKS)) {
        return 0
    }
    val staleBefore = now.minus(staleAfter)
    var deletedCount = 0
    Files.newDirectoryStream(baseDirectory).use { entries ->
        entries.forEach { entry ->
            if (
                entry.name.startsWith(JNATIVEHOOK_SESSION_DIRECTORY_PREFIX) &&
                Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) &&
                Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(staleBefore) &&
                !isOwnedByRunningProcess(entry)
            ) {
                runCatching { deleteDirectoryWithoutFollowingLinks(entry) }
                    .onSuccess { deletedCount++ }
            }
        }
    }
    return deletedCount
}

internal fun configureJNativeHookLibraryPath(pasteUserPath: Path): Path {
    val baseDirectory = pasteUserPath.resolve("cache/jnativehook").toNioPath()
    Files.createDirectories(baseDirectory)
    require(!Files.isSymbolicLink(baseDirectory)) {
        "Refusing to use a symbolic link as the JNativeHook library directory: $baseDirectory"
    }
    hardenDirectory(baseDirectory)
    cleanupStaleJNativeHookSessionDirectories(baseDirectory)

    val sessionDirectory = createPrivateSessionDirectory(baseDirectory)
    writeSessionOwner(sessionDirectory)
    val nativeLibraryPath = sessionDirectory.toString()
    System.setProperty(JNATIVEHOOK_LIBRARY_PATH_PROPERTY, nativeLibraryPath)
    return sessionDirectory.toOkioPath()
}

/**
 * Orchestrates process-wide bootstrap steps for the desktop entrypoint.
 *
 * Bootstrap is split into two phases by timing constraint. Each step lives
 * in the phase whose preconditions match its requirements; the doc on each
 * phase records what must NOT yet have happened by the time it runs. Add
 * new steps to whichever phase fits, alongside a comment naming the
 * subsystem that forces the phase choice.
 */
object DesktopBootstrap {

    /**
     * Phase 1 — runs during `NemessixPaste` companion-object init, before any
     * further class loading triggered by `main()`. Anything that must
     * complete before Compose / skiko / AWT classes get touched belongs
     * here.
     */
    fun preClassLoad(
        appPathProvider: AppPathProvider,
        metadataFilePersist: OneFilePersist,
        configFilePersist: OneFilePersist,
    ) {
        // skiko / compose / sun.java2d / sun.awt overrides — must precede
        // the first reference to any Compose or AWT class.
        JvmSystemPropertiesOverride.apply(
            FilePersist.createOneFilePersist(
                appPathProvider.resolve(JvmSystemPropertiesOverride.FILE_NAME, AppFileType.USER),
            ),
        )
        // JNativeHook otherwise extracts its dylib beside its packaged JAR,
        // mutating the signed app bundle the first time the global hook loads.
        // Configure its writable directory before any GlobalScreen reference.
        configureJNativeHookLibraryPath(appPathProvider.pasteUserPath)
        // Legacy appInstanceId migration touches config files only; must
        // run before AppMetadataRepository / DesktopConfigManager read them.
        migrateAppInstanceIdIfNeeded(metadataFilePersist, configFilePersist)
    }

    /**
     * Phase 2 — runs first thing in `main()`, before `initModule()` /
     * `startApplication()` / the Compose `application { }` launch. All
     * JVM-wide hooks that must precede any HttpClient request, AWT
     * EventQueue initialisation, or worker thread spawn belong here.
     */
    fun preStart(logger: KLogger) {
        // Wrap the JVM ProxySelector so Ktor CIO bypasses the user's system
        // proxy for LAN sync — must run before any HttpClient construction.
        LanBypassProxySelector.install()
        // Route AWT EDT exceptions through our handler — must precede AWT
        // EventQueue init (Toolkit.getDefaultToolkit() / Compose application).
        System.setProperty("sun.awt.exception.handler", AwtExceptionHandler::class.java.name)
        // Catch-all for threads that don't set their own handler. Order-
        // agnostic, but kept here so all process-wide hooks live together.
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            logger.error(throwable) { "Uncaught exception in thread: $thread" }
        }
    }
}
