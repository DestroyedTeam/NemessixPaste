package com.destroyedteam.nemessixpaste.path

import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals

class PackagedRuntimeLibraryPathTest {

    @Test
    fun `Windows native libraries follow the bundled JVM not app resources`() {
        assertEquals(
            "C:/Program Files/NemessixPaste/runtime/bin".toPath(),
            resolveWindowsRuntimeLibraryPath("C:/Program Files/NemessixPaste/runtime"),
        )
    }

    @Test
    fun `Linux native libraries follow the bundled JVM not app resources`() {
        assertEquals(
            "/opt/nemessixpaste/lib/runtime/lib".toPath(),
            resolveLinuxRuntimeLibraryPath("/opt/nemessixpaste/lib/runtime"),
        )
    }

    @Test
    fun `Compose resources resolve to the install root on each platform`() {
        assertEquals(
            "C:/Program Files/NemessixPaste".toPath(),
            resolveWindowsPackagedAppRoot("C:/Program Files/NemessixPaste/app/resources".toPath()),
        )
        assertEquals(
            "/opt/nemessixpaste".toPath(),
            resolveLinuxPackagedAppRoot("/opt/nemessixpaste/lib/app/resources".toPath()),
        )
    }

    @Test
    fun `Conveyor resource layouts retain their prior root mapping`() {
        assertEquals("/opt/app".toPath(), resolveWindowsPackagedAppRoot("/opt/app/lib".toPath()))
        assertEquals("/opt/app".toPath(), resolveLinuxPackagedAppRoot("/opt/app/lib/app".toPath()))
    }
}
