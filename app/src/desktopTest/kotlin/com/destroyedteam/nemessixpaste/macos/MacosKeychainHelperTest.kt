package com.destroyedteam.nemessixpaste.macos

import com.destroyedteam.nemessixpaste.platform.macos.MacosKeychainHelper
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacosKeychainHelperTest {

    @Test
    fun testKeychain() {
        val platform = getPlatformUtils().platform
        assumeTrue(platform.isMacos(), "Test requires macOS")

        val service = "com.destroyedteam.nemessixpaste.test"
        MacosKeychainHelper.setPassword(service, "test", "test")
        var password = MacosKeychainHelper.getPassword(service, "test")
        assertEquals("test", password)
        MacosKeychainHelper.updatePassword(service, "test", "test1")
        password = MacosKeychainHelper.getPassword(service, "test")
        assertEquals("test1", password)
        assertTrue(MacosKeychainHelper.deletePassword(service, "test"))
        val password1 = MacosKeychainHelper.getPassword(service, "test")
        assertEquals(null, password1)
    }
}
