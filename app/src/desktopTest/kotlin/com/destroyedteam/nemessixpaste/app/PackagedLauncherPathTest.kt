package com.destroyedteam.nemessixpaste.app

import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class PackagedLauncherPathTest {

    @Test
    fun `Windows prefers the actual Compose launcher over a guessed bin directory`() {
        val root = Files.createTempDirectory("preview with spaces").toOkioPath()
        try {
            val launcher = root.resolve("NemessixPaste.exe")
            launcher.toFile().writeText("fixture")
            assertEquals(launcher, windowsLauncherPath(root))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `Linux uses the case sensitive Compose launcher when present`() {
        val root = Files.createTempDirectory("preview with spaces").toOkioPath()
        try {
            val launcher = root.resolve("bin/NemessixPaste")
            launcher.toFile().parentFile.mkdirs()
            launcher.toFile().writeText("fixture")
            assertEquals(launcher, linuxLauncherPath(root))
            assertEquals(launcher, resolveLinuxAutoStartLauncherPath(root, null))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `legacy Conveyor launcher layout remains the fallback`() {
        val root = "/nonexistent/nemessixpaste-fixture".toPath()
        assertEquals(root.resolve("bin/NemessixPaste.exe"), windowsLauncherPath(root))
        assertEquals(root.resolve("bin/nemessixpaste"), linuxLauncherPath(root))
    }
}
