package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.path.DesktopPathProvider
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.nio.file.Files
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsAppStartUpServiceTest {

    private class FakeWindowsRunRegistryStore : WindowsRunRegistryStore {
        private val entries = linkedMapOf<String, Pair<String, String>>()

        override fun getValue(name: String): String? = entries[name.lowercase(Locale.ROOT)]?.second

        override fun setValue(
            name: String,
            value: String,
        ) {
            entries[name.lowercase(Locale.ROOT)] = name to value
        }

        override fun deleteValueIfExists(name: String) {
            entries.remove(name.lowercase(Locale.ROOT))
        }

        fun rawEntries(): Map<String, String> = entries.values.toMap()
    }

    private fun createService(
        appDirName: String = "NemessixPaste Acceptance",
        installFrom: String? = null,
        registryStore: FakeWindowsRunRegistryStore = FakeWindowsRunRegistryStore(),
    ): Triple<WindowsAppStartUpService, DesktopConfigManager, FakeWindowsRunRegistryStore> {
        val root = Files.createTempDirectory("windows-startup-test")
        root.toFile().deleteOnExit()
        val appDir = Files.createDirectories(root.resolve(appDirName))
        Files.writeString(appDir.resolve("NemessixPaste.exe"), "")
        val userDir = Files.createDirectories(root.resolve("user"))
        val configManager =
            DesktopConfigManager(
                OneFilePersist(userDir.resolve("appConfig.json").toOkioPath()),
                DesktopLocaleUtils,
            )
        val appPathOkio = appDir.toOkioPath()
        val userPathOkio = userDir.toOkioPath()
        val delegate = DesktopPathProvider(appPathOkio, userPathOkio)
        val pathProvider =
            object : AppPathProvider {
                override val userHome: Path = root.toOkioPath()
                override val pasteAppPath: Path = appPathOkio
                override val pasteAppJarPath: Path = appPathOkio.resolve("app")
                override val pasteAppExePath: Path = appPathOkio
                override val pasteUserPath: Path = userPathOkio

                override fun resolve(
                    fileName: String?,
                    appFileType: AppFileType,
                ): Path = delegate.resolve(fileName, appFileType)
            }
        val launchState =
            DesktopAppLaunchState(
                pid = 4242L,
                acquiredLock = true,
                firstLaunch = false,
                accessibilityPermissions = true,
                installFrom = installFrom,
            )
        val service = WindowsAppStartUpService(launchState, pathProvider, configManager, registryStore)
        return Triple(service, configManager, registryStore)
    }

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
    fun `removes only NemessixPaste Run registry value`() {
        val valueNames = windowsRunRegistryValueNamesToRemove()

        assertEquals(
            listOf("NemessixPaste"),
            valueNames,
        )
    }

    @Test
    fun `followConfig writes exact quoted Run value for paths with spaces without touching other apps`() {
        val store = FakeWindowsRunRegistryStore()
        store.setValue("OtherClipboardApp", "\"C:\\Apps\\OtherClipboardApp.exe\" --minimize")
        val (service, configManager, _) = createService(appDirName = "NemessixPaste Acceptance", registryStore = store)

        service.followConfig()

        assertEquals("\"C:\\Apps\\OtherClipboardApp.exe\" --minimize", store.getValue("OtherClipboardApp"))
        assertTrue(service.isAutoStartUp())
        val actual = store.getValue("NemessixPaste")
        assertTrue(actual != null && actual.startsWith("\"") && actual.endsWith("\" --minimize"))
        assertTrue(actual.contains("NemessixPaste Acceptance"))

        configManager.updateConfig("enableAutoStartUp", false)
        service.followConfig()

        assertFalse(service.isAutoStartUp())
        assertNull(store.getValue("NemessixPaste"))
        assertEquals("\"C:\\Apps\\OtherClipboardApp.exe\" --minimize", store.getValue("OtherClipboardApp"))
    }

    @Test
    fun `microsoft store launch state disables Run registry startup`() {
        val (service, _, store) = createService(installFrom = MICROSOFT_STORE)

        service.makeAutoStartUp()

        assertFalse(service.isAutoStartUp())
        assertTrue(store.rawEntries().isEmpty())
    }
}
