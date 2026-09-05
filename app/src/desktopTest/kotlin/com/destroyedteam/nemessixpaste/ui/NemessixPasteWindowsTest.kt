package com.destroyedteam.nemessixpaste.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NemessixPasteWindowsTest {

    @Test
    fun firstInstallTargetsUnifiedGeneralSettingsRatherThanLegacyDevicesRoot() {
        assertEquals(
            com.destroyedteam.nemessixpaste.ui.management
                .ManagementSettings("general"),
            firstLaunchManagementRoute(),
        )
    }

    @Test
    fun firstLaunch_showsMainWindowBeforeMarkingLaunchCompleted() {
        val actions = mutableListOf<String>()

        handleFirstLaunch(
            firstLaunch = true,
            firstLaunchCompleted = false,
            showMainWindow = { actions += "show" },
            markFirstLaunchCompleted = { actions += "complete" },
        )

        assertEquals(listOf("show", "complete"), actions)
    }

    @Test
    fun nonFirstLaunch_keepsMainWindowHidden() {
        val actions = mutableListOf<String>()

        handleFirstLaunch(
            firstLaunch = false,
            firstLaunchCompleted = false,
            showMainWindow = { actions += "show" },
            markFirstLaunchCompleted = { actions += "complete" },
        )

        assertEquals(emptyList(), actions)
    }

    @Test
    fun completedFirstLaunch_doesNotShowMainWindowAgain() {
        val actions = mutableListOf<String>()

        handleFirstLaunch(
            firstLaunch = true,
            firstLaunchCompleted = true,
            showMainWindow = { actions += "show" },
            markFirstLaunchCompleted = { actions += "complete" },
        )

        assertEquals(emptyList(), actions)
    }

    @Test
    fun renamedMacBundle_exposesPermissionRecoveryWhenShortcutPermissionIsMissing() {
        assertTrue(
            shouldShowAccessibilityRecoveryOnStartup(
                isMacos = true,
                firstLaunch = false,
                accessibilityPermissions = false,
            ),
        )
    }

    @Test
    fun startupFallback_doesNotOverrideNormalLaunchPaths() {
        assertFalse(
            shouldShowAccessibilityRecoveryOnStartup(true, firstLaunch = true, accessibilityPermissions = false),
        )
        assertFalse(
            shouldShowAccessibilityRecoveryOnStartup(true, firstLaunch = false, accessibilityPermissions = true),
        )
        assertFalse(
            shouldShowAccessibilityRecoveryOnStartup(false, firstLaunch = false, accessibilityPermissions = false),
        )
    }
}
