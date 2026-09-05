package com.destroyedteam.nemessixpaste.ui.settings

import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.LANGUAGE_LIST
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsWorkspaceModelTest {

    @Test
    fun `information architecture has eight unique stable categories`() {
        assertEquals(8, SettingsCategory.entries.size)
        assertEquals(
            SettingsCategory.entries.size,
            SettingsCategory.entries
                .map(SettingsCategory::stableId)
                .distinct()
                .size,
        )
    }

    @Test
    fun `route and presentation identity reset directed category without tracking in-window selection`() {
        val shortcutPresentation =
            SettingsPresentationIdentity(
                directedCategory = SettingsCategory.KEYBOARD_ACCESSIBILITY,
                presentationId = 41L,
            )

        assertEquals(shortcutPresentation, shortcutPresentation.copy())
        assertNotEquals(
            shortcutPresentation,
            shortcutPresentation.copy(directedCategory = SettingsCategory.CLIPBOARD),
        )
        assertNotEquals(shortcutPresentation, shortcutPresentation.copy(presentationId = 42L))
    }

    @Test
    fun `registry ids and focus targets are stable and every category is searchable`() {
        assertEquals(
            SettingsRegistry.entries.size,
            SettingsRegistry.entries
                .map(SettingsRegistryEntry::stableId)
                .distinct()
                .size,
        )
        assertTrue(SettingsRegistry.entries.all { it.focusTarget.isNotBlank() })
        assertTrue(SettingsRegistry.entries.all { it.contentItemIndex >= 0 })
        assertEquals(
            SettingsCategory.entries.toSet(),
            SettingsRegistry.entries.map(SettingsRegistryEntry::category).toSet(),
        )
    }

    @Test
    fun `late network and storage search entries map to their rendered lazy items`() {
        val byId = SettingsRegistry.entries.associateBy(SettingsRegistryEntry::stableId)

        assertEquals(SettingsCategory.SYNC_NETWORK, byId.getValue("network.blacklist").category)
        assertEquals(6, byId.getValue("network.blacklist").contentItemIndex)
        assertEquals(5, byId.getValue("network.sync-color").contentItemIndex)
        assertEquals(SettingsCategory.PRIVACY_STORAGE, byId.getValue("storage.clear-history").category)
        assertEquals(1, byId.getValue("storage.clear-history").contentItemIndex)
        assertEquals(5, byId.getValue("storage.cleanup-percentage").contentItemIndex)
    }

    @Test
    fun `permission search resolves exact clipboard recovery action`() {
        val result = SettingsRegistry.search("permission") { key -> key }

        assertTrue(result.isNotEmpty())
        assertEquals("clipboard.permission", result.first().entry.stableId)
        assertEquals("settings.recovery.accessibility", result.first().entry.focusTarget)
    }

    @Test
    fun `search is tokenized normalized and blank-safe`() {
        val translations =
            mapOf(
                "settings_category_sync_network" to "Sync & Network",
                "allow_discovery_by_new_devices" to "Allow discovery by new devices",
            )
        val result = SettingsRegistry.search("network discovery") { translations[it] ?: it }

        assertTrue(result.any { it.entry.stableId == "network.discovery" })
        assertTrue(SettingsRegistry.search("  ") { it }.isEmpty())
    }

    @Test
    fun `search only exposes entries with a rendered runtime target`() {
        val linuxWithCleanupDisabled =
            SettingsRuntimeAvailability(
                isMacos = false,
                isWindows = false,
                expirationCleanupEnabled = false,
                thresholdCleanupEnabled = false,
            )

        assertTrue(
            SettingsRegistry.search("dock", linuxWithCleanupDisabled) { it }.isEmpty(),
        )
        assertTrue(
            SettingsRegistry.search("legacy", linuxWithCleanupDisabled) { it }.isEmpty(),
        )
        assertTrue(
            SettingsRegistry.search("image retention", linuxWithCleanupDisabled) { it }.isEmpty(),
        )
        assertTrue(
            SettingsRegistry.search("maximum storage", linuxWithCleanupDisabled) { it }.isEmpty(),
        )

        val macWithCleanupEnabled =
            linuxWithCleanupDisabled.copy(
                isMacos = true,
                expirationCleanupEnabled = true,
                thresholdCleanupEnabled = true,
            )
        assertEquals(
            "appearance.dock-icon",
            SettingsRegistry
                .search("dock", macWithCleanupEnabled) { it }
                .single()
                .entry.stableId,
        )
        assertTrue(SettingsRegistry.search("image retention", macWithCleanupEnabled) { it }.isNotEmpty())
        assertTrue(SettingsRegistry.search("maximum storage", macWithCleanupEnabled) { it }.isNotEmpty())

        val windows = linuxWithCleanupDisabled.copy(isWindows = true)
        assertEquals(
            "clipboard.legacy",
            SettingsRegistry
                .search("legacy", windows) { it }
                .single()
                .entry.stableId,
        )
    }

    @Test
    fun `accessibility effective state requires saved os and hook truth`() {
        assertTrue(AccessibilityRuntimeTruth(true, true, true).effective)
        assertFalse(AccessibilityRuntimeTruth(false, true, true).effective)
        assertFalse(AccessibilityRuntimeTruth(true, false, true).effective)
        assertFalse(AccessibilityRuntimeTruth(true, true, false).effective)

        assertTrue(AccessibilityRuntimeTruth(true, false, false).needsOsPermission)
        assertTrue(AccessibilityRuntimeTruth(true, true, false).needsHookRecovery)
        assertFalse(AccessibilityRuntimeTruth(true, false, false).needsHookRecovery)
    }

    @Test
    fun `permission observations are serialized and only latest result publishes`() =
        runTest {
            val coordinator = SettingsLatestSingleFlight()
            val releaseFirst = CompletableDeferred<Unit>()
            var activeBlocks = 0
            var maximumActiveBlocks = 0

            val first =
                async(start = CoroutineStart.UNDISPATCHED) {
                    coordinator.run {
                        activeBlocks += 1
                        maximumActiveBlocks = maxOf(maximumActiveBlocks, activeBlocks)
                        releaseFirst.await()
                        activeBlocks -= 1
                        "stale"
                    }
                }
            val second =
                async(start = CoroutineStart.UNDISPATCHED) {
                    coordinator.run {
                        activeBlocks += 1
                        maximumActiveBlocks = maxOf(maximumActiveBlocks, activeBlocks)
                        activeBlocks -= 1
                        "latest"
                    }
                }

            releaseFirst.complete(Unit)

            assertNull(first.await())
            assertEquals("latest", second.await())
            assertEquals(1, maximumActiveBlocks)
        }

    @Test
    fun `workspace and shelf contract strings exist in every locale`() {
        val requiredKeys =
            setOf(
                "clear_search",
                "filters",
                "clipboard_selection_status",
                "settings_search_placeholder",
                "settings_accessibility_truth",
                "settings_permission_pending_desc",
                "settings_sync_offline",
                "settings_clear_history_scope",
                "settings_clear_history_scope_changed",
                "settings_clear_history_count_loading",
                "settings_clear_history_count_failed",
                "settings_clear_history_count_retry",
                "settings_clear_history_confirm",
            ) +
                SettingsCategory.entries.flatMap { listOf(it.titleKey, it.descriptionKey) }

        LANGUAGE_LIST.forEach { language ->
            val copywriter = DesktopCopywriter(language)
            val missing = requiredKeys - copywriter.getKeys()
            assertTrue(missing.isEmpty(), "$language is missing $missing")
        }
    }
}
