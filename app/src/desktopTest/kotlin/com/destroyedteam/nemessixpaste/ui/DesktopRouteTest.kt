package com.destroyedteam.nemessixpaste.ui

import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopRouteTest {

    @Test
    fun `settings root uses the settings workspace shell`() {
        assertTrue(isSettingsWorkspaceRoute(Settings.NAME))
    }

    @Test
    fun `other and missing roots keep the legacy shell`() {
        assertFalse(isSettingsWorkspaceRoute(Devices.NAME))
        assertFalse(isSettingsWorkspaceRoute(null))
    }

    @Test
    fun `every settings route resolves to its workspace category`() {
        assertEquals(SettingsCategory.CLIPBOARD, settingsWorkspaceCategory(Settings.NAME))
        assertEquals(SettingsCategory.APPEARANCE, settingsWorkspaceCategory(AppearanceSettings.NAME))
        assertEquals(SettingsCategory.CLIPBOARD, settingsWorkspaceCategory(PasteboardSettings.NAME))
        assertEquals(SettingsCategory.SYNC_NETWORK, settingsWorkspaceCategory(NetworkSettings.NAME))
        assertEquals(SettingsCategory.PRIVACY_STORAGE, settingsWorkspaceCategory(StorageSettings.NAME))
        assertEquals(SettingsCategory.KEYBOARD_ACCESSIBILITY, settingsWorkspaceCategory(ShortcutKeys.NAME))
        assertNull(settingsWorkspaceCategory(Devices.NAME))
    }
}
