package com.destroyedteam.nemessixpaste.platform.linux.portal

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PortalAppIdentityTest {
    @TempDir lateinit var root: Path

    @Test
    fun `portable identity is visible in system settings stable and quotes its executable`() {
        val file = root.resolve("applications/$PORTAL_APP_ID.desktop")
        writePortalDesktopEntry(file, "/opt/Test App/NemessixPaste")
        val original = Files.readString(file)
        assertContains(original, "Name=NemessixPaste")
        assertContains(original, "NoDisplay=false")
        assertContains(original, "Exec=\"/opt/Test App/NemessixPaste\"")
        writePortalDesktopEntry(file, "/opt/Test App/NemessixPaste")
        assertEquals(original, Files.readString(file))
        writePortalDesktopEntry(file, "/opt/New/NemessixPaste")
        assertContains(Files.readString(file), "Exec=\"/opt/New/NemessixPaste\"")
    }

    @Test
    fun `user maintained identity is not overwritten`() {
        val file = root.resolve("custom.desktop")
        Files.writeString(file, "[Desktop Entry]\nName=Custom\n")
        writePortalDesktopEntry(file, "/opt/NemessixPaste")
        assertEquals("[Desktop Entry]\nName=Custom\n", Files.readString(file))
    }

    @Test
    fun `control characters cannot inject desktop fields`() {
        assertFailsWith<IllegalArgumentException> {
            writePortalDesktopEntry(root.resolve("bad.desktop"), "/opt/App\nExec=bad")
        }
    }
}
