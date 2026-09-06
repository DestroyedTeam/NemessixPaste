package com.destroyedteam.nemessixpaste.app

import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinuxAppStartUpServiceTest {

    @Test
    fun `uses the packaged lowercase GUI launcher`() {
        val launcherPath = linuxLauncherPath("/usr/lib/nemessixpaste".toPath())

        assertEquals(
            "/usr/lib/nemessixpaste/bin/nemessixpaste".toPath(),
            launcherPath,
        )
        assertEquals(
            "Exec=\"/usr/lib/nemessixpaste/bin/nemessixpaste\" --minimize",
            linuxAutoStartDesktopEntry("NemessixPaste", launcherPath)
                .orEmpty()
                .lineSequence()
                .first { it.startsWith("Exec=") },
        )
    }

    @Test
    fun `uses the original AppImage rather than its temporary mount launcher`() {
        assertEquals(
            "/home/adam/Portable Apps/NemessixPaste.AppImage".toPath(),
            resolveLinuxAutoStartLauncherPath(
                appPath = "/tmp/.mount_Nemessix/usr".toPath(),
                appImageEnv = "/home/adam/Portable Apps/NemessixPaste.AppImage",
                appDirEnv = "/tmp/.mount_Nemessix",
            ),
        )
    }

    @Test
    fun `normal packages use their packaged launcher`() {
        assertEquals(
            "/opt/nemessix paste/bin/nemessixpaste".toPath(),
            resolveLinuxAutoStartLauncherPath(
                appPath = "/opt/nemessix paste".toPath(),
                appImageEnv = null,
                appDirEnv = null,
            ),
        )
    }

    @Test
    fun `fails closed when AppImage path is missing or not absolute`() {
        assertNull(
            resolveLinuxAutoStartLauncherPath(
                appPath = "/tmp/.mount_Nemessix/usr".toPath(),
                appImageEnv = null,
                appDirEnv = "/tmp/.mount_Nemessix",
            ),
        )
        assertNull(
            resolveLinuxAutoStartLauncherPath(
                appPath = "/tmp/.mount_Nemessix/usr".toPath(),
                appImageEnv = "",
                appDirEnv = "/tmp/.mount_Nemessix",
            ),
        )
        assertNull(
            resolveLinuxAutoStartLauncherPath(
                appPath = "/tmp/.mount_Nemessix/usr".toPath(),
                appImageEnv = "../NemessixPaste.AppImage",
                appDirEnv = "/tmp/.mount_Nemessix",
            ),
        )
    }

    @Test
    fun `quotes spaces quotes backslashes and field-code characters`() {
        val rawArgument =
            buildString {
                append("/home/adam/Nemessix ")
                append('\\')
                append('"')
                append('$')
                append('`')
                append("100%.AppImage")
            }
        val expected =
            buildString {
                append('"')
                append("/home/adam/Nemessix ")
                repeat(4) { append('\\') }
                repeat(2) { append('\\') }
                append('"')
                repeat(2) { append('\\') }
                append('$')
                repeat(2) { append('\\') }
                append('`')
                append("100%%.AppImage")
                append('"')
            }

        assertEquals(expected, linuxDesktopExecArgument(rawArgument))
    }

    @Test
    fun `rejects characters that cannot be represented safely as an Exec executable`() {
        assertNull(linuxDesktopExecArgument("/tmp/Nemessix=Paste.AppImage"))
        assertNull(linuxDesktopExecArgument("/tmp/Nemessix\nPaste.AppImage"))
    }

    @Test
    fun `removes legacy and fork-owned desktop files`() {
        assertEquals(
            listOf("crosspaste.desktop", "nemessixpaste.desktop"),
            linuxAutostartDesktopFileNamesToRemove(),
        )
    }
}
