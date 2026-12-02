package com.destroyedteam.nemessixpaste.path

import okio.Path
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Ensures the standalone NemessixPaste user-data directory exists and is a real directory
 * (never touching or importing another application's data directory).
 */
internal fun ensureNemessixPasteUserDataDirectory(destination: Path): Path =
    synchronized(UserDataDirectoryLock) {
        val destinationNio = destination.toNioPath()
        val attributes =
            runCatching {
                Files.readAttributes(destinationNio, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull()
        when {
            attributes == null -> Files.createDirectories(destinationNio)
            attributes.isSymbolicLink ->
                throw IOException("NemessixPaste user-data path must not be a symbolic link: $destinationNio")
            !attributes.isDirectory ->
                throw IOException("NemessixPaste user-data path exists and is not a directory: $destinationNio")
        }
        destination
    }

private object UserDataDirectoryLock
