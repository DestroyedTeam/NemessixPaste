package com.crosspaste.platform.macos

import com.crosspaste.platform.macos.api.MacosApi
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlin.test.Test
import kotlin.test.assertEquals

@EnabledOnOs(OS.MAC)
class MacosWindowFocusApiTest {

    @Test
    fun `owned window focus ABI rejects a missing handle`() {
        // This exercises only the dylib/JNA boundary. A null handle returns before
        // touching NSApplication, so the test never opens or focuses a real window.
        assertEquals(0, MacosApi.INSTANCE.bringWindowToFront(null, 0))
    }
}
