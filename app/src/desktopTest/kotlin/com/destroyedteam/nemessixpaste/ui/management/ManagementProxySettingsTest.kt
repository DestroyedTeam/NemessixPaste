package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import io.mockk.every
import io.mockk.mockk
import okio.Path.Companion.toOkioPath
import java.io.IOException
import java.nio.file.Files
import kotlin.test.*

class ManagementProxySettingsTest {
    @Test
    fun directModePersistsEvenWithAnUnusedInvalidManualDraft() {
        val directory = Files.createTempDirectory("management-proxy-test").toFile()
        try {
            val path = directory.resolve("config.json").toOkioPath()
            val manager = DesktopConfigManager(OneFilePersist(path), DesktopLocaleUtils)
            assertTrue(saveManagementProxy(manager, ManagementProxyDraft(true, "SOCKS", "127.0.0.1", "7890")))
            val direct = ManagementProxyDraft(false, "SOCKS", "", "")
            assertTrue(saveManagementProxy(manager, direct))
            val reloaded = DesktopConfigManager(OneFilePersist(path), DesktopLocaleUtils)
            assertEquals(direct, ManagementProxyDraft.from(reloaded.config.value))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun failedPersistenceReportsFailureAndKeepsTheOriginalConfiguration() {
        val persistence = mockk<OneFilePersist>()
        every { persistence.read(DesktopAppConfig::class) } returns null
        every { persistence.save(any()) } throws IOException("synthetic write failure")
        val manager = DesktopConfigManager(persistence, DesktopLocaleUtils)
        val before = manager.config.value
        assertFalse(saveManagementProxy(manager, ManagementProxyDraft(true, "HTTP", "localhost", "7890")))
        assertEquals(before, manager.config.value)
    }

    @Test
    fun manualDraftValidationRetainsSupportedProtocolsAndPortBounds() {
        for (protocol in listOf("HTTP", "SOCKS")) {
            for (port in listOf("0", "7890", "65535")) {
                assertTrue(ManagementProxyDraft(true, protocol, "127.0.0.1", port).valid)
            }
        }
        for (port in listOf("", "-1", "65536", "not-a-port")) {
            assertFalse(ManagementProxyDraft(true, "HTTP", "localhost", port).valid)
        }
        assertFalse(ManagementProxyDraft(true, "HTTP", "  ", "7890").valid)
        assertFalse(ManagementProxyDraft(true, "FTP", "localhost", "7890").valid)
    }
}
