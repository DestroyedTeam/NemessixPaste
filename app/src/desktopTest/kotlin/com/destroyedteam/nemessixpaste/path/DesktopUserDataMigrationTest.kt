package com.destroyedteam.nemessixpaste.path

import okio.Path.Companion.toOkioPath
import java.io.IOException
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopUserDataMigrationTest {

    @Test
    fun `creates standalone NemessixPaste directory without touching sibling directories`() {
        val home = Files.createTempDirectory("nemessixpaste-standalone-dir")
        val sibling = home.resolve("OtherApp")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(sibling)
        sibling.resolve("history.db").writeText("untouched")

        val resolved = ensureNemessixPasteUserDataDirectory(destination.toOkioPath())

        assertEquals(destination, resolved.toNioPath())
        assertTrue(Files.isDirectory(destination))
        assertEquals("untouched", sibling.resolve("history.db").readText())
    }

    @Test
    fun `preserves an existing NemessixPaste directory idempotently`() {
        val home = Files.createTempDirectory("nemessixpaste-existing-dir")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(destination)
        destination.resolve("nemessixpaste.db").writeText("current")

        val resolved = ensureNemessixPasteUserDataDirectory(destination.toOkioPath())

        assertEquals(destination, resolved.toNioPath())
        assertEquals("current", destination.resolve("nemessixpaste.db").readText())
    }

    @Test
    fun `refuses a symbolic-link user-data destination`() {
        val home = Files.createTempDirectory("nemessixpaste-symlink-dir")
        val external = Files.createTempDirectory("nemessixpaste-external-target")
        val destination = home.resolve("NemessixPaste")
        Files.createSymbolicLink(destination, external)

        assertFailsWith<IOException> {
            ensureNemessixPasteUserDataDirectory(destination.toOkioPath())
        }
    }

    @Test
    fun `refuses a regular file at the user-data destination`() {
        val home = Files.createTempDirectory("nemessixpaste-file-dir")
        val destination = home.resolve("NemessixPaste")
        destination.writeText("not a directory")

        assertFailsWith<IOException> {
            ensureNemessixPasteUserDataDirectory(destination.toOkioPath())
        }
    }
}
