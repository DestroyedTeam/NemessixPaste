package com.destroyedteam.nemessixpaste.app

import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowsAppStartUpServiceTest {

    @Test
    fun `quotes the executable path stored in the Run registry key`() {
        assertEquals(
            "\"C:\\Program Files\\NemessixPaste\\bin\\NemessixPaste.exe\" --minimize",
            windowsRunRegistryValue(
                "C:\\Program Files\\NemessixPaste\\bin\\NemessixPaste.exe".toPath(),
            ),
        )
    }

    @Test
    fun `removes legacy and fork-owned Run registry values`() {
        val valueNames = windowsRunRegistryValueNamesToRemove()

        assertEquals(
            listOf("CrossPaste", "NemessixPaste"),
            valueNames,
        )
        assertTrue(valueNames.map(String::lowercase).distinct().size == valueNames.size)
    }
}
