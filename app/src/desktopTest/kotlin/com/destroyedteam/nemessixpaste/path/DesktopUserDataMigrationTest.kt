package com.destroyedteam.nemessixpaste.path

import okio.Path.Companion.toOkioPath
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopUserDataMigrationTest {

    @Test
    fun `copies legacy history and retains the source for rollback`() {
        val home = Files.createTempDirectory("nemessixpaste-migration")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(legacy.resolve("nested"))
        legacy.resolve("nested/history.db").writeText("clipboard history")

        val resolved =
            resolveNemessixPasteUserDataDirectory(
                destination.toOkioPath(),
                listOf(legacy.toOkioPath()),
            )

        assertEquals(destination, resolved.toNioPath())
        assertEquals("clipboard history", destination.resolve("nested/history.db").readText())
        assertEquals("clipboard history", legacy.resolve("nested/history.db").readText())
    }

    @Test
    fun `completed migration is idempotent while the retained legacy source still exists`() {
        val home = Files.createTempDirectory("nemessixpaste-idempotent-migration")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(legacy)
        legacy.resolve("history.db").writeText("clipboard history")

        repeat(2) {
            val resolved =
                resolveNemessixPasteUserDataDirectory(
                    destination.toOkioPath(),
                    listOf(legacy.toOkioPath()),
                )
            assertEquals(destination, resolved.toNioPath())
        }

        assertEquals("clipboard history", destination.resolve("history.db").readText())
        assertEquals("clipboard history", legacy.resolve("history.db").readText())
    }

    @Test
    fun `fails closed when both user-data directories contain data`() {
        val home = Files.createTempDirectory("nemessixpaste-existing")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(legacy)
        Files.createDirectories(destination)
        legacy.resolve("history.db").writeText("legacy")
        destination.resolve("history.db").writeText("current")

        assertFailsWith<IOException> {
            resolveNemessixPasteUserDataDirectory(
                destination.toOkioPath(),
                listOf(legacy.toOkioPath()),
            )
        }

        assertEquals("current", destination.resolve("history.db").readText())
        assertEquals("legacy", legacy.resolve("history.db").readText())
    }

    @Test
    fun `does not trust an invalid migration marker in a conflicting destination`() {
        val home = Files.createTempDirectory("nemessixpaste-invalid-marker")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(legacy)
        Files.createDirectories(destination)
        legacy.resolve("history.db").writeText("legacy")
        destination.resolve("history.db").writeText("current")
        destination.resolve(".nemessixpaste-migration-v1").writeText("untrusted")

        assertFailsWith<IOException> {
            resolveNemessixPasteUserDataDirectory(
                destination.toOkioPath(),
                listOf(legacy.toOkioPath()),
            )
        }

        assertEquals("current", destination.resolve("history.db").readText())
        assertEquals("legacy", legacy.resolve("history.db").readText())
    }

    @Test
    fun `replaces an empty bootstrap destination with the legacy history`() {
        val home = Files.createTempDirectory("nemessixpaste-empty-destination")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(legacy)
        Files.createDirectories(destination)
        legacy.resolve("history.db").writeText("legacy")

        resolveNemessixPasteUserDataDirectory(
            destination.toOkioPath(),
            listOf(legacy.toOkioPath()),
        )

        assertEquals("legacy", destination.resolve("history.db").readText())
        assertEquals("legacy", legacy.resolve("history.db").readText())
    }

    @Test
    fun `creates a fresh destination when no legacy directory exists`() {
        val home = Files.createTempDirectory("nemessixpaste-fresh")
        val destination = home.resolve("NemessixPaste")

        resolveNemessixPasteUserDataDirectory(
            destination.toOkioPath(),
            listOf(home.resolve("CrossPaste").toOkioPath()),
        )

        assertTrue(Files.isDirectory(destination))
    }

    @Test
    fun `refuses migration while the legacy application lock is held`() {
        val home = Files.createTempDirectory("nemessixpaste-live-legacy")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        Files.createDirectories(legacy)
        legacy.resolve("history.db").writeText("live history")

        FileChannel
            .open(legacy.resolve("app.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            .use { channel ->
                channel.lock().use {
                    assertFailsWith<IOException> {
                        resolveNemessixPasteUserDataDirectory(
                            destination.toOkioPath(),
                            listOf(legacy.toOkioPath()),
                        )
                    }
                }
            }

        assertFalse(Files.exists(destination))
        assertEquals("live history", legacy.resolve("history.db").readText())
    }

    @Test
    fun `refuses a symbolic-link legacy directory instead of starting empty`() {
        val home = Files.createTempDirectory("nemessixpaste-symlink-legacy")
        val external = Files.createTempDirectory("nemessixpaste-external-legacy")
        val legacy = home.resolve("CrossPaste")
        val destination = home.resolve("NemessixPaste")
        external.resolve("history.db").writeText("external history")
        Files.createSymbolicLink(legacy, external)

        assertFailsWith<IOException> {
            resolveNemessixPasteUserDataDirectory(
                destination.toOkioPath(),
                listOf(legacy.toOkioPath()),
            )
        }

        assertFalse(Files.exists(destination))
        assertEquals("external history", external.resolve("history.db").readText())
    }
}
