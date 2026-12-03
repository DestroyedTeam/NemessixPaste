package com.destroyedteam.nemessixpaste.ui.settings

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Stable information architecture for the desktop settings workspace.
 *
 * IDs are intentionally independent from translated copy. They are used by
 * settings search, focus restoration and UIOS accessibility/capture locators.
 */
enum class SettingsCategory(
    val stableId: String,
    val titleKey: String,
    val descriptionKey: String,
) {
    GENERAL("general", "settings_category_general", "settings_category_general_desc"),
    APPEARANCE("appearance", "settings_category_appearance", "settings_category_appearance_desc"),
    CLIPBOARD("clipboard", "settings_category_clipboard", "settings_category_clipboard_desc"),
    KEYBOARD_ACCESSIBILITY(
        "keyboard-accessibility",
        "settings_category_keyboard_accessibility",
        "settings_category_keyboard_accessibility_desc",
    ),
    SYNC_NETWORK("sync-network", "settings_category_sync_network", "settings_category_sync_network_desc"),
    PRIVACY_STORAGE(
        "privacy-storage",
        "settings_category_privacy_storage",
        "settings_category_privacy_storage_desc",
    ),
    INTEGRATIONS("integrations", "settings_category_integrations", "settings_category_integrations_desc"),
    ABOUT_UPDATE("about-update", "settings_category_about_update", "settings_category_about_update_desc"),
}

/**
 * A Settings workspace is transient to one directed route presentation. User category changes do
 * not alter this identity, while reopening the window or entering through another settings route
 * creates a new identity and reapplies that route's category.
 */
internal data class SettingsPresentationIdentity(
    val directedCategory: SettingsCategory,
    val presentationId: Long,
)

data class SettingsRegistryEntry(
    val stableId: String,
    val category: SettingsCategory,
    /** Top-level LazyColumn item containing [focusTarget] in this category pane. */
    val contentItemIndex: Int,
    val titleKey: String,
    val subtitleKey: String? = null,
    val focusTarget: String = "settings.row.$titleKey",
    val aliases: Set<String> = emptySet(),
)

data class SettingsSearchResult(
    val entry: SettingsRegistryEntry,
    val title: String,
    val subtitle: String,
    val categoryTitle: String,
)

/**
 * Runtime facts that decide whether a registry entry currently has a rendered, actionable target.
 *
 * Parent switches remain searchable while disabled so search can take the user to the control that
 * enables them. Their conditional children are hidden until the corresponding parent is enabled.
 */
data class SettingsRuntimeAvailability(
    val isMacos: Boolean,
    val isWindows: Boolean,
    val expirationCleanupEnabled: Boolean,
    val thresholdCleanupEnabled: Boolean,
) {
    fun isAvailable(entry: SettingsRegistryEntry): Boolean =
        when (entry.stableId) {
            "appearance.dock-icon" -> isMacos
            "clipboard.legacy" -> isWindows
            "storage.image-retention", "storage.file-retention" -> expirationCleanupEnabled
            "storage.maximum", "storage.cleanup-percentage" -> thresholdCleanupEnabled
            else -> true
        }

    companion object {
        val all =
            SettingsRuntimeAvailability(
                isMacos = true,
                isWindows = true,
                expirationCleanupEnabled = true,
                thresholdCleanupEnabled = true,
            )
    }
}

object SettingsRegistry {
    val entries: List<SettingsRegistryEntry> =
        listOf(
            entry(
                "general.language",
                SettingsCategory.GENERAL,
                "language",
                "current_language",
                aliases = setOf("locale"),
            ),
            entry("general.launch-at-startup", SettingsCategory.GENERAL, "launch_at_startup", aliases = setOf("login")),
            entry("appearance.theme", SettingsCategory.APPEARANCE, "theme", aliases = setOf("light", "dark", "system")),
            entry("appearance.font", SettingsCategory.APPEARANCE, "font", aliases = setOf("typeface", "text")),
            entry(
                "appearance.shelf-height",
                SettingsCategory.APPEARANCE,
                "search_window_height",
                contentItemIndex = 2,
                aliases = setOf("shelf", "clipboard window"),
            ),
            entry(
                "appearance.dock-icon",
                SettingsCategory.APPEARANCE,
                "show_dock_icon",
                "show_dock_icon_description",
                contentItemIndex = 4,
            ),
            entry(
                "clipboard.permission",
                SettingsCategory.CLIPBOARD,
                "settings_accessibility_permission",
                "settings_accessibility_permission_desc",
                focusTarget = "settings.recovery.accessibility",
                aliases = setOf("access", "global shortcut", "hook", "permission"),
            ),
            entry(
                "clipboard.capture",
                SettingsCategory.CLIPBOARD,
                "pasteboard_listening",
                aliases = setOf("history", "monitor"),
            ),
            entry("clipboard.primary-type", SettingsCategory.CLIPBOARD, "paste_primary_type_only"),
            entry("clipboard.skip-prelaunch", SettingsCategory.CLIPBOARD, "skip_pre_launch_pasteboard_content"),
            entry("clipboard.sound", SettingsCategory.CLIPBOARD, "sound_effect"),
            entry("clipboard.url-preview", SettingsCategory.CLIPBOARD, "url_preview", "url_preview_desc"),
            entry("clipboard.backup-limit", SettingsCategory.CLIPBOARD, "max_back_up_file_size"),
            entry(
                "clipboard.non-file-limit",
                SettingsCategory.CLIPBOARD,
                "max_non_file_paste_size",
                "max_non_file_paste_size_desc",
            ),
            entry("clipboard.legacy", SettingsCategory.CLIPBOARD, "legacy_software_compatibility"),
            entry(
                "keyboard.open-shelf",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "show_search",
                contentItemIndex = 3,
                aliases = setOf("shortcut", "hotkey"),
            ),
            entry(
                "keyboard.show-main",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "show_main",
                contentItemIndex = 3,
                aliases = setOf("shortcut", "hotkey"),
            ),
            entry(
                "keyboard.hide-window",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "hide_window",
                contentItemIndex = 3,
                aliases = setOf("shortcut", "hotkey"),
            ),
            entry(
                "keyboard.paste-plain",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "paste_plain_text",
                contentItemIndex = 1,
                aliases = setOf("shortcut"),
            ),
            entry(
                "keyboard.paste-primary",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "paste_primary_type",
                contentItemIndex = 1,
                aliases = setOf("shortcut"),
            ),
            entry(
                "keyboard.paste-local",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "paste_local_last",
                contentItemIndex = 1,
                aliases = setOf("shortcut"),
            ),
            entry(
                "keyboard.paste-remote",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "paste_remote_last",
                contentItemIndex = 1,
                aliases = setOf("shortcut"),
            ),
            entry(
                "keyboard.monitor-toggle",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "toggle_pasteboard_monitoring",
                contentItemIndex = 5,
                aliases = setOf("shortcut"),
            ),
            entry(
                "keyboard.encrypt-toggle",
                SettingsCategory.KEYBOARD_ACCESSIBILITY,
                "toggle_encrypt",
                contentItemIndex = 5,
                aliases = setOf("shortcut"),
            ),
            entry(
                "network.discovery",
                SettingsCategory.SYNC_NETWORK,
                "allow_discovery_by_new_devices",
                contentItemIndex = 1,
                aliases = setOf("local network permission", "lan"),
            ),
            entry("network.port", SettingsCategory.SYNC_NETWORK, "port", contentItemIndex = 1),
            entry("network.encryption", SettingsCategory.SYNC_NETWORK, "encrypted_sync", contentItemIndex = 3),
            entry(
                "network.file-limit-toggle",
                SettingsCategory.SYNC_NETWORK,
                "sync_file_size_limit",
                contentItemIndex = 3,
            ),
            entry("network.max-file-size", SettingsCategory.SYNC_NETWORK, "max_sync_file_size", contentItemIndex = 3),
            entry("network.relay", SettingsCategory.SYNC_NETWORK, "enable_clipboard_relay", contentItemIndex = 3),
            entry("network.sync-text", SettingsCategory.SYNC_NETWORK, "sync_text", contentItemIndex = 5),
            entry("network.sync-url", SettingsCategory.SYNC_NETWORK, "sync_url", contentItemIndex = 5),
            entry("network.sync-html", SettingsCategory.SYNC_NETWORK, "sync_html", contentItemIndex = 5),
            entry("network.sync-rtf", SettingsCategory.SYNC_NETWORK, "sync_rtf", contentItemIndex = 5),
            entry("network.sync-image", SettingsCategory.SYNC_NETWORK, "sync_image", contentItemIndex = 5),
            entry("network.sync-file", SettingsCategory.SYNC_NETWORK, "sync_file", contentItemIndex = 5),
            entry("network.sync-color", SettingsCategory.SYNC_NETWORK, "sync_color", contentItemIndex = 5),
            entry(
                "network.blacklist",
                SettingsCategory.SYNC_NETWORK,
                "blacklist",
                contentItemIndex = 6,
                aliases = setOf("blocked devices"),
            ),
            entry(
                "storage.statistics",
                SettingsCategory.PRIVACY_STORAGE,
                "storage_statistics",
                contentItemIndex = 1,
                aliases = setOf("usage", "size"),
            ),
            entry(
                "storage.directory",
                SettingsCategory.PRIVACY_STORAGE,
                "storage_directory",
                contentItemIndex = 3,
                aliases = setOf("path", "migration"),
            ),
            entry(
                "storage.expiration",
                SettingsCategory.PRIVACY_STORAGE,
                "expiration_cleanup",
                contentItemIndex = 5,
                aliases = setOf("retention"),
            ),
            entry(
                "storage.image-retention",
                SettingsCategory.PRIVACY_STORAGE,
                "image_retention_period",
                contentItemIndex = 5,
            ),
            entry(
                "storage.file-retention",
                SettingsCategory.PRIVACY_STORAGE,
                "file_retention_period",
                contentItemIndex = 5,
            ),
            entry("storage.threshold", SettingsCategory.PRIVACY_STORAGE, "threshold_cleanup", contentItemIndex = 5),
            entry("storage.maximum", SettingsCategory.PRIVACY_STORAGE, "maximum_storage", contentItemIndex = 5),
            entry(
                "storage.cleanup-percentage",
                SettingsCategory.PRIVACY_STORAGE,
                "cleanup_percentage",
                contentItemIndex = 5,
            ),
            entry(
                "storage.clear-history",
                SettingsCategory.PRIVACY_STORAGE,
                "settings_clear_history",
                "settings_clear_history_desc",
                contentItemIndex = 1,
                focusTarget = "settings.clear-history-invoker",
                aliases = setOf("delete", "erase", "untagged"),
            ),
            entry("integration.extensions", SettingsCategory.INTEGRATIONS, "extension", aliases = setOf("plugins")),
            entry(
                "integration.command-line",
                SettingsCategory.INTEGRATIONS,
                "command_line",
                "install_cli_tool_desc",
                aliases = setOf("cli", "terminal"),
            ),
            entry("integration.mcp", SettingsCategory.INTEGRATIONS, "mcp_settings", "mcp_settings_desc"),
            entry("integration.ocr", SettingsCategory.INTEGRATIONS, "ocr_settings"),
            entry(
                "integration.source-control",
                SettingsCategory.INTEGRATIONS,
                "source_control_settings",
                "source_control_settings_desc",
            ),
            entry(
                "about.version",
                SettingsCategory.ABOUT_UPDATE,
                "app_version",
                aliases = setOf("build", "nemessixpaste"),
            ),
            entry("about.check-update", SettingsCategory.ABOUT_UPDATE, "check_for_updates", aliases = setOf("upgrade")),
            entry("about.changelog", SettingsCategory.ABOUT_UPDATE, "change_log", "change_log_desc"),
            entry(
                "about.website",
                SettingsCategory.ABOUT_UPDATE,
                "official_website",
                "official_website_desc",
                contentItemIndex = 1,
            ),
            entry(
                "about.feedback",
                SettingsCategory.ABOUT_UPDATE,
                "feedback",
                "feedback_desc",
                contentItemIndex = 1,
            ),
            entry(
                "about.contact",
                SettingsCategory.ABOUT_UPDATE,
                "contact_us",
                "contact_us_desc",
                contentItemIndex = 1,
            ),
        )

    init {
        check(
            SettingsCategory.entries
                .map { it.stableId }
                .distinct()
                .size == SettingsCategory.entries.size,
        )
        check(entries.map { it.stableId }.distinct().size == entries.size)
    }

    fun search(
        query: String,
        availability: SettingsRuntimeAvailability = SettingsRuntimeAvailability.all,
        text: (String) -> String,
    ): List<SettingsSearchResult> {
        val terms = normalize(query).split(' ').filter(String::isNotBlank)
        if (terms.isEmpty()) return emptyList()

        return entries
            .filter(availability::isAvailable)
            .map { entry ->
                val title = text(entry.titleKey)
                val subtitle = entry.subtitleKey?.let(text).orEmpty()
                val categoryTitle = text(entry.category.titleKey)
                val searchable =
                    normalize(
                        buildString {
                            append(entry.stableId)
                            append(' ')
                            append(title)
                            append(' ')
                            append(subtitle)
                            append(' ')
                            append(categoryTitle)
                            append(' ')
                            append(entry.aliases.joinToString(" "))
                        },
                    )
                val titleNormalized = normalize(title)
                val matches = terms.all(searchable::contains)
                val score =
                    when {
                        !matches -> Int.MAX_VALUE
                        titleNormalized == terms.joinToString(" ") -> 0
                        titleNormalized.startsWith(terms.first()) -> 1
                        terms.any(titleNormalized::contains) -> 2
                        else -> 3
                    }
                Triple(entry, SettingsSearchResult(entry, title, subtitle, categoryTitle), score)
            }.filter { it.third != Int.MAX_VALUE }
            .sortedWith(
                compareBy<Triple<SettingsRegistryEntry, SettingsSearchResult, Int>> {
                    it.third
                }.thenBy { entries.indexOf(it.first) },
            ).map { it.second }
    }

    private fun entry(
        stableId: String,
        category: SettingsCategory,
        titleKey: String,
        subtitleKey: String? = null,
        contentItemIndex: Int = 0,
        focusTarget: String = "settings.row.$titleKey",
        aliases: Set<String> = emptySet(),
    ): SettingsRegistryEntry =
        SettingsRegistryEntry(
            stableId = stableId,
            category = category,
            contentItemIndex = contentItemIndex,
            titleKey = titleKey,
            subtitleKey = subtitleKey,
            focusTarget = focusTarget,
            aliases = aliases,
        )

    private fun normalize(value: String): String =
        value
            .trim()
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
}

data class AccessibilityRuntimeTruth(
    val savedEnabled: Boolean,
    val osGranted: Boolean,
    val hookRegistered: Boolean,
    val inputMonitoringGranted: Boolean = true,
) {
    val allOsPermissionsGranted: Boolean
        get() = osGranted && inputMonitoringGranted

    val effective: Boolean
        get() = savedEnabled && allOsPermissionsGranted && hookRegistered

    val needsOsPermission: Boolean
        get() = savedEnabled && !allOsPermissionsGranted

    val needsHookRecovery: Boolean
        get() = savedEnabled && allOsPermissionsGranted && !hookRegistered
}

/** Serializes permission probes/recovery and suppresses publication from superseded requests. */
internal class SettingsLatestSingleFlight {

    private val mutex = Mutex()
    private val latestGeneration = AtomicLong(0L)

    suspend fun <T> run(block: suspend () -> T): T? {
        val generation = latestGeneration.incrementAndGet()
        return mutex.withLock {
            val value = block()
            value.takeIf { generation == latestGeneration.get() }
        }
    }
}
