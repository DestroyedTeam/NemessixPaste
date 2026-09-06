package com.destroyedteam.nemessixpaste.path

import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals

class MacosAppPathProviderTest {

    @Test
    fun `runtime libraries resolve from packaged java home instead of app resources`() {
        val bundle = "/Applications/NemessixPaste.app"

        assertEquals(
            "$bundle/Contents/runtime/Contents/Home/lib".toPath(),
            resolveMacosRuntimeLibraryPath("$bundle/Contents/runtime/Contents/Home"),
        )
    }
}
