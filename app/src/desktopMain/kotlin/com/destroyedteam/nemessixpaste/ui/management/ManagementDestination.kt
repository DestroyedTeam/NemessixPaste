package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.ui.*
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategory
import kotlinx.serialization.Serializable

/** One route identity owns sidebar selection, deep links and settings search. */
@Serializable
data class ManagementSettings(
    val categoryId: String,
    val focusTarget: String? = null,
) : Route {
    override val name: String = "management_settings"
}

enum class ManagementDestination(
    val id: String,
    val titleKey: String,
    val icon: String,
    val group: Int,
) {
    DEVICES("devices", "devices", "devices", 0),
    PAIRING("pairing", "management_pairing", "pairing", 0),
    NETWORK("sync-network", "settings_category_sync_network", "sync", 0),
    GENERAL("general", "settings_category_general", "general", 1),
    APPEARANCE("appearance", "settings_category_appearance", "appearance", 1),
    CLIPBOARD("clipboard", "settings_category_clipboard", "clipboard", 1),
    KEYBOARD("keyboard-accessibility", "settings_category_keyboard_accessibility", "keyboard", 1),
    STORAGE("privacy-storage", "settings_category_privacy_storage", "privacy", 1),
    INTEGRATIONS("integrations", "settings_category_integrations", "integration", 2),
    ABOUT("about", "management_about", "info", 2),
    ;

    fun route(): Route =
        when (this) {
            DEVICES -> Devices
            PAIRING -> PairingCode
            NETWORK -> NetworkSettings
            GENERAL -> Settings
            APPEARANCE -> AppearanceSettings
            CLIPBOARD -> PasteboardSettings
            KEYBOARD -> ShortcutKeys
            STORAGE -> StorageSettings
            INTEGRATIONS -> ManagementSettings(SettingsCategory.INTEGRATIONS.stableId)
            ABOUT -> About
        }

    companion object {
        fun forCategory(category: SettingsCategory): ManagementDestination =
            entries.firstOrNull { it.id == category.stableId } ?: ABOUT

        fun forRoute(
            route: String?,
            categoryId: String? = null,
        ): ManagementDestination =
            if (route == "management_settings") {
                if (categoryId ==
                    SettingsCategory.ABOUT_UPDATE.stableId
                ) {
                    ABOUT
                } else {
                    entries.firstOrNull { it.id == categoryId }
                        ?: GENERAL
                }
            } else {
                when (route) {
                    Devices.NAME, DeviceDetail.NAME, NearbyDeviceDetail.NAME -> DEVICES
                    PairingCode.NAME, ServerPlan.NAME -> PAIRING
                    NetworkSettings.NAME -> NETWORK
                    AppearanceSettings.NAME -> APPEARANCE
                    PasteboardSettings.NAME, Pasteboard.NAME -> CLIPBOARD
                    ShortcutKeys.NAME -> KEYBOARD
                    StorageSettings.NAME, Import.NAME, Export.NAME -> STORAGE
                    Extension.NAME, CliTool.NAME, MCP.NAME, OCR.NAME, SourceControl.NAME -> INTEGRATIONS
                    About.NAME, ChangeLog.NAME, Share.NAME, Licenses.NAME -> ABOUT
                    Settings.NAME -> GENERAL
                    else -> DEVICES
                }
            }
    }
}
