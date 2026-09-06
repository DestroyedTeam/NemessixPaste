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
}
