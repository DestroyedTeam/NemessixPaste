package com.destroyedteam.nemessixpaste.ui.management

/** Stable D4 source-control inventory aliases. Existing settings-search focus IDs are retained. */
internal fun managementControlIds(surface: String): Map<String, String> = managementControlInventory[surface].orEmpty()

private val managementControlInventory =
    mapOf(
        "general" to
            mapOf(
                "settings.row.language" to "control.general.012",
                "settings.row.launch_at_startup" to "control.general.013",
            ),
        "appearance" to
            mapOf(
                "settings.row.theme" to "control.appearance.014",
                "settings.row.font" to "control.appearance.015",
                "settings.row.search_window_height" to "control.appearance.016",
                "settings.row.show_dock_icon" to "control.appearance.017",
            ),
        "clipboard" to
            mapOf(
                "settings.row.pasteboard_listening" to "control.clipboard.018",
                "settings.row.paste_primary_type_only" to "control.clipboard.019",
                "settings.row.skip_pre_launch_pasteboard_content" to "control.clipboard.020",
                "settings.row.sound_effect" to "control.clipboard.021",
                "settings.row.url_preview" to "control.clipboard.022",
                "settings.row.max_back_up_file_size" to "control.clipboard.023",
                "settings.row.max_non_file_paste_size" to "control.clipboard.024",
                "settings.row.legacy_software_compatibility" to "control.clipboard.025",
                "settings.row.settings_accessibility_truth" to "control.clipboard.026",
                "settings.row.settings_open_system_settings" to "control.clipboard.027",
                "settings.row.settings_restart_shortcut_listener" to "control.clipboard.028",
                "settings.row.settings_recheck_permission" to "control.clipboard.029",
            ),
        "keyboard-accessibility" to
            mapOf(
                "settings.row.paste_plain_text" to "control.keyboard-accessibility.030",
                "settings.row.paste_primary_type" to "control.keyboard-accessibility.031",
                "settings.row.paste_local_last" to "control.keyboard-accessibility.032",
                "settings.row.paste_remote_last" to "control.keyboard-accessibility.033",
                "settings.row.show_main" to "control.keyboard-accessibility.034",
                "settings.row.show_search" to "control.keyboard-accessibility.035",
                "settings.row.hide_window" to "control.keyboard-accessibility.036",
                "settings.row.toggle_pasteboard_monitoring" to "control.keyboard-accessibility.037",
                "settings.row.toggle_encrypt" to "control.keyboard-accessibility.038",
                "settings.row.confirm" to "control.keyboard-accessibility.039",
                "settings.row.cancel" to "control.keyboard-accessibility.040",
            ),
        "sync-network" to
            mapOf(
                "settings.row.settings_sync_status" to "control.sync-network.041",
                "settings.row.settings_retry_connection" to "control.sync-network.042",
                "settings.row.allow_discovery_by_new_devices" to "control.sync-network.043",
                "settings.row.port" to "control.sync-network.045",
                "settings.row.encrypted_sync" to "control.sync-network.046",
                "settings.row.sync_file_size_limit" to "control.sync-network.047",
                "settings.row.sync_text" to "control.sync-network.048",
                "settings.row.sync_url" to "control.sync-network.049",
                "settings.row.sync_html" to "control.sync-network.050",
                "settings.row.sync_rtf" to "control.sync-network.051",
                "settings.row.sync_image" to "control.sync-network.052",
                "settings.row.sync_file" to "control.sync-network.053",
                "settings.row.sync_color" to "control.sync-network.054",
                "settings.row.max_sync_file_size" to "control.sync-network.055",
                "settings.row.enable_clipboard_relay" to "control.sync-network.056",
                "settings.row.blacklist" to "control.sync-network.057",
                "settings.row.remove_blacklist" to "control.sync-network.058",
            ),
        "privacy-storage" to
            mapOf(
                "settings.row.storage_statistics" to "control.privacy-storage.059",
                "settings.row.settings_clear_history" to "control.privacy-storage.061",
                "settings.row.cancel" to "control.privacy-storage.069",
                "settings.row.settings_clear_history_count_retry" to "control.privacy-storage.063",
                "settings.row.settings_clear_history_confirm" to "control.privacy-storage.064",
                "settings.row.use_default_storage_path" to "control.privacy-storage.065",
                "settings.row.storage_directory" to "control.privacy-storage.066",
                "settings.row.storage_migration_path" to "control.privacy-storage.067",
                "settings.row.confirm" to "control.privacy-storage.068",
                "settings.row.expiration_cleanup" to "control.privacy-storage.070",
                "settings.row.threshold_cleanup" to "control.privacy-storage.071",
                "settings.row.image_retention_period" to "control.privacy-storage.072",
                "settings.row.file_retention_period" to "control.privacy-storage.073",
                "settings.row.maximum_storage" to "control.privacy-storage.074",
                "settings.row.cleanup_percentage" to "control.privacy-storage.075",
            ),
        "integrations" to
            mapOf(
                "settings.row.extension" to "control.integrations.076",
                "settings.row.command_line" to "control.integrations.077",
                "settings.row.mcp_settings" to "control.integrations.078",
                "settings.row.ocr_settings" to "control.integrations.079",
                "settings.row.source_control_settings" to "control.integrations.080",
            ),
        "extension" to
            mapOf(
                "settings.row.proxy" to "control.extension.081",
                "settings.row.no_proxy" to "control.extension.082",
                "settings.row.manual_proxy_configuration" to "control.extension.083",
                "settings.row.save_proxy_settings" to "control.extension.087",
            ),
        "cli" to
            mapOf(
                "settings.row.command_line" to "control.cli.088",
                "settings.row.install_cli_tool" to "control.cli.089",
                "settings.row.executable_path" to "control.cli.090",
                "settings.row.terminal_availability" to "control.cli.091",
            ),
        "mcp" to
            mapOf(
                "settings.row.mcp_server" to "control.mcp.092",
                "settings.row.mcp_server_port" to "control.mcp.093",
                "settings.row.mcp_claude_config_hint" to "control.mcp.094",
                "settings.row.mcp_copy_config" to "control.mcp.095",
            ),
        "ocr" to
            mapOf(
                "settings.row.language_module_loaded" to "control.ocr.096",
                "settings.row.remove" to "control.ocr.097",
                "settings.row.download" to "control.ocr.098",
                "settings.row.cancel" to "control.ocr.099",
                "settings.row.delete" to "control.ocr.100",
                "settings.row.load" to "control.ocr.101",
                "settings.row.retry" to "control.ocr.102",
            ),
        "import" to
            mapOf(
                "settings.row.browse_files" to "control.import.104",
                "settings.row.import" to "control.import.105",
            ),
        "export" to
            mapOf(
                "settings.row.text" to "control.export.106",
                "settings.row.link" to "control.export.107",
                "settings.row.html" to "control.export.108",
                "settings.row.file" to "control.export.109",
                "settings.row.image" to "control.export.110",
                "settings.row.rtf" to "control.export.111",
                "settings.row.color" to "control.export.112",
                "settings.row.export_tagged_only" to "control.export.113",
                "settings.row.max_back_up_file_size" to "control.export.114",
                "settings.row.export" to "control.export.115",
            ),
        "about-update" to
            mapOf(
                "settings.row.app_version" to "control.about-update.116",
                "settings.row.check_for_updates" to "control.about-update.117",
                "settings.row.change_log" to "control.about-update.118",
                "settings.row.official_website" to "control.about-update.119",
                "settings.row.feedback" to "control.about-update.120",
                "settings.row.contact_us" to "control.about-update.121",
            ),
        "about" to
            mapOf(
                // Shared actions are merged, not rendered twice to satisfy old inventories.
                "settings.row.official_website" to "control.about-update.119",
                "settings.row.newbie_tutorial" to "control.about.123",
                "settings.row.change_log" to "control.about-update.118",
                "settings.row.feedback" to "control.about-update.120",
                "settings.row.contact_us" to "control.about-update.121",
            ),
        "changelog" to
            mapOf(
                "settings.row.changelog_view_full" to "control.changelog.130",
                "settings.row.update_download" to "control.changelog.131",
                "settings.row.update_restart_now" to "control.changelog.132",
                "settings.row.update_retry" to "control.changelog.133",
            ),
        "share" to
            mapOf(
                "settings.row.share_content" to "control.share.135",
            ),
    )
