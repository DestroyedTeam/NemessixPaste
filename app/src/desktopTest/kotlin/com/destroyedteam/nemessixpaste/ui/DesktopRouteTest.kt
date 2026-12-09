package com.destroyedteam.nemessixpaste.ui

import androidx.navigation.NavDestinationBuilder
import androidx.navigation.compose.ComposeNavigator
import com.destroyedteam.nemessixpaste.ui.management.ManagementChildDestination
import com.destroyedteam.nemessixpaste.ui.management.ManagementDestination
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopRouteTest {
    @Test
    fun `native typed child destinations retain their management sidebar parent`() {
        // Testing route.name alone missed the native NavDestination -> name bridge.
        ManagementChildDestination.entries.forEach { child ->
            val destination = NavDestinationBuilder(ComposeNavigator(), child.route::class, emptyMap()).build()
            assertEquals(child.route.name, getRouteName(destination), child.name)
            assertEquals(child.parent, ManagementDestination.forRoute(getRouteName(destination)), child.name)
        }
        val licenses = NavDestinationBuilder(ComposeNavigator(), Licenses::class, emptyMap()).build()
        val serverPlan = NavDestinationBuilder(ComposeNavigator(), ServerPlan::class, emptyMap()).build()
        assertEquals(About.NAME, getRootRouteName(licenses))
        assertEquals(Devices.NAME, getRootRouteName(serverPlan))
    }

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
        assertEquals(ManagementDestination.DEVICES, ManagementDestination.forRoute(PairingCode.NAME))
        assertEquals(ManagementDestination.DEVICES, ManagementDestination.forRoute(NetworkSettings.NAME))
        assertEquals(
            ManagementDestination.DEVICES,
            ManagementDestination.forRoute("management_settings", SettingsCategory.SYNC_NETWORK.stableId),
        )
        assertEquals(1, ManagementDestination.entries.count { it.group == 0 })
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
