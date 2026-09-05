package com.destroyedteam.nemessixpaste.ui

import com.destroyedteam.nemessixpaste.ui.management.ManagementDestination
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopRouteTest {
    @Test
    fun `all legacy and new routes resolve to the same management navigation model`() {
        val routes =
            listOf(
                Devices,
                DeviceDetail("fixture"),
                NearbyDeviceDetail("fixture"),
                PairingCode,
                Settings,
                AppearanceSettings,
                PasteboardSettings,
                NetworkSettings,
                StorageSettings,
                ShortcutKeys,
                Extension,
                CliTool,
                MCP,
                OCR,
                SourceControl,
                Import,
                Export,
                About,
                ChangeLog,
                Share,
            )
        assertEquals(20, routes.size)
        routes.forEach { route ->
            val destination = ManagementDestination.forRoute(route.name)
            assertEquals(
                destination,
                ManagementDestination.forRoute(
                    destination.route().name,
                    (destination.route() as? com.destroyedteam.nemessixpaste.ui.management.ManagementSettings)
                        ?.categoryId,
                ),
            )
        }
        assertEquals(ManagementDestination.DEVICES, ManagementDestination.forRoute(null))
        assertEquals(ManagementDestination.DEVICES, ManagementDestination.forRoute(DeviceDetail.NAME))
        assertEquals(ManagementDestination.PAIRING, ManagementDestination.forRoute(PairingCode.NAME))
        assertEquals(ManagementDestination.STORAGE, ManagementDestination.forRoute(Import.NAME))
        assertEquals(ManagementDestination.INTEGRATIONS, ManagementDestination.forRoute(OCR.NAME))
        assertEquals(ManagementDestination.ABOUT, ManagementDestination.forRoute(ChangeLog.NAME))
    }

    @Test
    fun `every settings route resolves without a second workspace`() {
        assertEquals(SettingsCategory.GENERAL, settingsWorkspaceCategory(Settings.NAME))
        assertEquals(SettingsCategory.APPEARANCE, settingsWorkspaceCategory(AppearanceSettings.NAME))
        assertEquals(SettingsCategory.CLIPBOARD, settingsWorkspaceCategory(PasteboardSettings.NAME))
        assertEquals(SettingsCategory.SYNC_NETWORK, settingsWorkspaceCategory(NetworkSettings.NAME))
        assertEquals(SettingsCategory.PRIVACY_STORAGE, settingsWorkspaceCategory(StorageSettings.NAME))
        assertEquals(SettingsCategory.KEYBOARD_ACCESSIBILITY, settingsWorkspaceCategory(ShortcutKeys.NAME))
        assertNull(settingsWorkspaceCategory(Devices.NAME))
    }
}
