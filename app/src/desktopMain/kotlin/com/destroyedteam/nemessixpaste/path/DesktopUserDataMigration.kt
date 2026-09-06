package com.destroyedteam.nemessixpaste.path

import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

private val userDataMigrationLogger = KotlinLogging.logger("NemessixPasteUserDataMigration")
private const val MIGRATION_MARKER_FILE = ".nemessixpaste-migration-v1"
private const val MIGRATION_MARKER_CONTENT = "copied-from-crosspaste-v1\n"

/**
 * Resolves the branded user-data directory without losing an existing NemessixPaste history.
 *
 * The legacy directory is copied through a private temporary sibling and then published with a
 * rename. The legacy source is deliberately retained until the migrated app has completed its
 * database and Keychain checks, so an unsuccessful first launch never strands the old identity.
 * An empty destination is treated as an interrupted bootstrap and replaced; two non-empty trees
 * are an explicit conflict and fail closed instead of silently hiding the clipboard history.
 */
internal fun resolveNemessixPasteUserDataDirectory(
    destination: Path,
    legacyCandidates: List<Path>,
): Path =
    synchronized(UserDataMigrationLock) {
        val destinationNio = destination.toNioPath()
        if (isCompletedMigrationDestination(destinationNio)) {
            return@synchronized destination
        }
        val legacySymlink =
            legacyCandidates.firstOrNull { candidate ->
                readAttributesOrNull(candidate.toNioPath())?.isSymbolicLink == true
            }
        if (legacySymlink != null) {
            throw IOException(
                "Legacy CrossPaste user data is a symbolic link: $legacySymlink; " +
                    "refusing to follow it automatically",
            )
        }
        val legacy =
            legacyCandidates.firstOrNull { candidate ->
                readAttributesOrNull(candidate.toNioPath())?.isDirectory == true
            }

        if (legacy == null) {
            ensureUsableDestination(destinationNio)
            return@synchronized destination
        }

        withLegacyDirectoryLock(legacy.toNioPath()) {
            prepareDestinationForMigration(destinationNio)
            copyLegacyDirectory(legacy.toNioPath(), destinationNio)
        }
        destination
    }

private object UserDataMigrationLock

private fun readAttributesOrNull(path: java.nio.file.Path): BasicFileAttributes? =
    runCatching {
        Files.readAttributes(path, BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    }.getOrNull()

/**
 * Prevents a running legacy CrossPaste process from changing its SQLite/WAL files while
 * they are moved or copied. The legacy application owns the same `app.lock`; if it is
 * active, migration fails closed and leaves both the source and destination untouched.
 */
private inline fun <T> withLegacyDirectoryLock(
    legacy: java.nio.file.Path,
    block: () -> T,
): T {
    val lockPath = legacy.resolve("app.lock")
    FileChannel
        .open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        .use { channel ->
            val lock =
                try {
                    channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    null
                }
            if (lock == null) {
                throw IOException(
                    "Legacy CrossPaste user data is in use; stop CrossPaste before migrating $legacy",
                )
            }
            lock.use { return block() }
        }
}

private fun ensureUsableDestination(destination: java.nio.file.Path) {
    val attributes = readAttributesOrNull(destination)
    when {
        attributes == null -> Files.createDirectories(destination)
        !attributes.isDirectory -> throw IOException("User-data destination is not a directory: $destination")
    }
}

private fun isCompletedMigrationDestination(destination: java.nio.file.Path): Boolean {
    val destinationAttributes = readAttributesOrNull(destination) ?: return false
    if (!destinationAttributes.isDirectory) return false

    val marker = destination.resolve(MIGRATION_MARKER_FILE)
    val markerAttributes = readAttributesOrNull(marker) ?: return false
    if (!markerAttributes.isRegularFile) return false
    return runCatching { Files.readString(marker) == MIGRATION_MARKER_CONTENT }.getOrDefault(false)
}

private fun prepareDestinationForMigration(destination: java.nio.file.Path) {
    val attributes = readAttributesOrNull(destination) ?: return
    if (!attributes.isDirectory) {
        throw IOException("User-data destination is not a directory: $destination")
    }
    val isEmpty = Files.newDirectoryStream(destination).use { entries -> !entries.iterator().hasNext() }
    if (!isEmpty) {
        throw IOException(
            "Both legacy CrossPaste and NemessixPaste user-data directories contain data; " +
                "refusing to choose or merge them automatically",
        )
    }
    Files.delete(destination)
}

private fun copyLegacyDirectory(
    legacy: java.nio.file.Path,
    destination: java.nio.file.Path,
) {
    Files.createDirectories(destination.parent)
    val staging =
        destination.resolveSibling(
            ".${destination.fileName}.migrating-${ProcessHandle.current().pid()}-${UUID.randomUUID()}",
        )
    try {
        copyDirectoryTree(legacy, staging)
        Files.writeString(
            staging.resolve(MIGRATION_MARKER_FILE),
            MIGRATION_MARKER_CONTENT,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
        try {
            Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(staging, destination)
        }
        userDataMigrationLogger.info {
            "Copied legacy user data from $legacy to $destination; retained the source for rollback"
        }
    } catch (e: Exception) {
        deleteTreeQuietly(staging)
        throw IOException("Failed to migrate legacy user data from $legacy to $destination", e)
    }
}

private fun copyDirectoryTree(
    source: java.nio.file.Path,
    destination: java.nio.file.Path,
) {
    Files.walkFileTree(
        source,
        object : SimpleFileVisitor<java.nio.file.Path>() {
            override fun preVisitDirectory(
                dir: java.nio.file.Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                val relative = source.relativize(dir)
                Files.createDirectories(destination.resolve(relative))
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(
                file: java.nio.file.Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                val target = destination.resolve(source.relativize(file))
                if (attrs.isSymbolicLink) {
                    Files.createSymbolicLink(target, Files.readSymbolicLink(file))
                } else {
                    Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES)
                }
                return FileVisitResult.CONTINUE
            }
        },
    )
}

private fun deleteTreeQuietly(path: java.nio.file.Path) {
    if (Files.notExists(path)) return
    runCatching {
        Files.walk(path).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }
}
