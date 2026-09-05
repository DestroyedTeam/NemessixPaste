package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Auto_awesome
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.composables.icons.materialsymbols.rounded.Extension
import com.composables.icons.materialsymbols.rounded.Feedback
import com.composables.icons.materialsymbols.rounded.Info
import com.composables.icons.materialsymbols.rounded.Keyboard
import com.composables.icons.materialsymbols.rounded.Language
import com.composables.icons.materialsymbols.rounded.Mail
import com.composables.icons.materialsymbols.rounded.Refresh
import com.composables.icons.materialsymbols.rounded.Rocket_launch
import com.composables.icons.materialsymbols.rounded.Settings
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.AppUrls
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.ui.ChangeLog
import com.destroyedteam.nemessixpaste.ui.CliTool
import com.destroyedteam.nemessixpaste.ui.Extension
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.MCP
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.OCR
import com.destroyedteam.nemessixpaste.ui.SourceControl
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun GeneralSettingsPane(target: String) {
    val configManager = koinInject<DesktopConfigManager>()
    val themeExt = LocalThemeExtState.current
    val config by configManager.config.collectAsState()

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.general.$target"),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            SettingSectionCard {
                LanguageSettingItemView()
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListSwitchItem(
                    title = "launch_at_startup",
                    icon = IconData(MaterialSymbols.Rounded.Rocket_launch, themeExt.roseIconColor),
                    semanticId = "settings.row.launch_at_startup",
                    checked = config.enableAutoStartUp,
                    onCheckedChange = { configManager.updateConfig("enableAutoStartUp", it) },
                )
            }
        }
    }
}

@Composable
internal fun ClipboardSettingsPane(target: String) {
    val platform = koinInject<Platform>()
    PasteboardSettingsContentView(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.clipboard.$target"),
        afterListeningContent = { AccessibilityPermissionRow(target) },
        extContent = { DesktopPasteboardSettingsContentView(platform) },
    )
}

@Composable
private fun AccessibilityPermissionRow(target: String) {
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val copywriter = koinInject<GlobalCopywriter>()
    val globalListener = koinInject<GlobalListener>()
    val platform = koinInject<Platform>()
    val uiSupport = koinInject<UISupport>()
    val scope = rememberCoroutineScope()
    val savedEnabled = remember { getSystemProperty().get("globalListener", "false").toBoolean() }

    var truth by remember {
        mutableStateOf(
            AccessibilityRuntimeTruth(
                savedEnabled = savedEnabled,
                osGranted = !platform.isMacos() || appLaunchState.accessibilityPermissions,
                hookRegistered = globalListener.isRegistered(),
            ),
        )
    }
    var pending by remember { mutableStateOf(false) }
    var recoveryRunning by remember { mutableStateOf(false) }
    val observationCoordinator = remember { SettingsLatestSingleFlight() }

    suspend fun observe(recoverHook: Boolean) {
        if (recoverHook) recoveryRunning = true
        val observed =
            observationCoordinator.run {
                val osGranted =
                    withContext(ioDispatcher) {
                        !platform.isMacos() || MacAppUtils.checkAccessibilityPermissions()
                    }
                if (platform.isMacos()) appLaunchState.accessibilityPermissions = osGranted

                val hookRegistered =
                    withContext(ioDispatcher) {
                        if (savedEnabled && osGranted && recoverHook && !globalListener.isRegistered()) {
                            globalListener.stop()
                            globalListener.start()
                        }
                        globalListener.isRegistered()
                    }
                AccessibilityRuntimeTruth(
                    savedEnabled = savedEnabled,
                    osGranted = osGranted,
                    hookRegistered = hookRegistered,
                )
            }
        observed?.let {
            truth = it
            pending = pending && !it.effective
            recoveryRunning = false
        }
    }

    LaunchedEffect(platform, savedEnabled) {
        while (true) {
            observe(recoverHook = pending)
            delay(1_500)
        }
    }

    val warning = !truth.effective
    val recoveryFocusModifier =
        if (truth.effective || !truth.savedEnabled) {
            Modifier.settingsFocusTarget("settings.recovery.accessibility").focusable()
        } else {
            Modifier
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    if (warning) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.42f)
                    } else {
                        Color.Transparent
                    },
                ).padding(horizontal = 16.dp, vertical = 12.dp)
                .then(recoveryFocusModifier)
                .testTag("nemessix.settings.recovery.$target")
                .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = copywriter.getText("settings_accessibility_permission"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = copywriter.getText("settings_accessibility_permission_desc"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            when {
                truth.needsOsPermission -> {
                    Button(
                        modifier = Modifier.settingsFocusTarget("settings.recovery.accessibility"),
                        onClick = {
                            pending = true
                            uiSupport.jumpPrivacyAccessibility()
                        },
                    ) {
                        Text(copywriter.getText("settings_open_system_settings"))
                    }
                }
                recoveryRunning -> CircularProgressIndicator(modifier = Modifier.heightIn(max = 24.dp))
                truth.needsHookRecovery -> {
                    Button(
                        modifier = Modifier.settingsFocusTarget("settings.recovery.accessibility"),
                        onClick = { scope.launch { observe(recoverHook = true) } },
                    ) {
                        Text(copywriter.getText("settings_restart_shortcut_listener"))
                    }
                }
                pending -> {
                    OutlinedButton(
                        modifier = Modifier.settingsFocusTarget("settings.recovery.accessibility"),
                        onClick = { scope.launch { observe(recoverHook = true) } },
                    ) {
                        Text(copywriter.getText("settings_recheck_permission"))
                    }
                }
            }
        }

        Text(
            text =
                copywriter.getText(
                    "settings_accessibility_truth",
                    copywriter.getText(if (truth.savedEnabled) "settings_state_on" else "settings_state_off"),
                    copywriter.getText(
                        if (truth.osGranted) "settings_permission_granted" else "settings_permission_missing",
                    ),
                    copywriter.getText(if (truth.hookRegistered) "settings_hook_active" else "settings_hook_inactive"),
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        if (pending && !truth.effective) {
            Text(
                text = copywriter.getText("settings_permission_pending_desc"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
internal fun SyncNetworkSettingsPane(target: String) {
    DesktopNetworkSettingsContentView(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.sync-network.$target"),
        leadingContent = { SyncRuntimeStatusCard(target) },
    )
}

@Composable
private fun SyncRuntimeStatusCard(target: String) {
    val copywriter = koinInject<GlobalCopywriter>()
    val syncManager = koinInject<SyncManager>()
    val runtimeInfos by syncManager.realTimeSyncRuntimeInfos.collectAsState()
    val scope = rememberCoroutineScope()
    var retrying by remember { mutableStateOf(false) }
    val connectedCount = runtimeInfos.count { it.connectState == SyncState.CONNECTED }
    val offlineIds = runtimeInfos.filter { it.connectState != SyncState.CONNECTED }.map { it.appInstanceId }

    SettingSectionCard(
        modifier =
            Modifier
                .testTag("nemessix.settings.recovery.sync.$target")
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(copywriter.getText("settings_sync_status"), style = MaterialTheme.typography.bodyMedium)
                Text(
                    text =
                        when {
                            runtimeInfos.isEmpty() -> copywriter.getText("settings_no_paired_devices")
                            offlineIds.isEmpty() -> copywriter.getText("settings_sync_connected", connectedCount)
                            else -> copywriter.getText("settings_sync_offline", connectedCount, offlineIds.size)
                        },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (offlineIds.isNotEmpty()) {
                OutlinedButton(
                    modifier = Modifier.testTag("nemessix.settings.retry.$target"),
                    enabled = !retrying,
                    onClick = {
                        retrying = true
                        syncManager.refresh(offlineIds) {
                            scope.launch { retrying = false }
                        }
                    },
                ) {
                    if (retrying) {
                        CircularProgressIndicator(modifier = Modifier.heightIn(max = 20.dp))
                    } else {
                        Text(copywriter.getText("settings_retry_connection"))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PrivacyStorageSettingsPane(target: String) {
    val storagePathManager = koinInject<StoragePathManager>()
    StorageSettingsContentView(
        storagePathManager = storagePathManager,
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.privacy-storage.$target"),
        target = target,
    )
}

@Composable
internal fun IntegrationsSettingsPane(target: String) {
    val navigationManager = koinInject<NavigationManager>()
    val themeExt = LocalThemeExtState.current

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.integrations.$target"),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            SettingSectionCard {
                SettingListItem(
                    title = "extension",
                    semanticId = "settings.row.extension",
                    icon = IconData(MaterialSymbols.Rounded.Extension, themeExt.purpleIconColor),
                    onClick = { navigationManager.navigate(Extension) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "command_line",
                    subtitle = "install_cli_tool_desc",
                    semanticId = "settings.row.command_line",
                    icon = IconData(MaterialSymbols.Rounded.Keyboard, themeExt.blueIconColor),
                    onClick = { navigationManager.navigate(CliTool) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "mcp_settings",
                    subtitle = "mcp_settings_desc",
                    semanticId = "settings.row.mcp_settings",
                    icon = IconData(MaterialSymbols.Rounded.Extension, themeExt.greenIconColor),
                    onClick = { navigationManager.navigate(MCP) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "ocr_settings",
                    semanticId = "settings.row.ocr_settings",
                    icon = IconData(MaterialSymbols.Rounded.Content_paste, themeExt.amberIconColor),
                    onClick = { navigationManager.navigate(OCR) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "source_control_settings",
                    subtitle = "source_control_settings_desc",
                    semanticId = "settings.row.source_control_settings",
                    icon = IconData(MaterialSymbols.Rounded.Settings, themeExt.cyanIconColor),
                    onClick = { navigationManager.navigate(SourceControl) },
                )
            }
        }
    }
}

@Composable
internal fun AboutUpdateSettingsPane(target: String) {
    val appInfo = koinInject<AppInfo>()
    val appUpdateService = koinInject<AppUpdateService>()
    val appUrls = koinInject<AppUrls>()
    val navigationManager = koinInject<NavigationManager>()
    val uiSupport = koinInject<UISupport>()
    val themeExt = LocalThemeExtState.current

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.about-update.$target"),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            SettingSectionCard {
                SettingListItem(
                    title = "app_version",
                    semanticId = "settings.row.app_version",
                    icon = IconData(MaterialSymbols.Rounded.Info, themeExt.blueIconColor),
                    trailingContent = { Text(appInfo.displayVersion()) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "check_for_updates",
                    semanticId = "settings.row.check_for_updates",
                    icon = IconData(MaterialSymbols.Rounded.Refresh, themeExt.greenIconColor),
                    onClick = appUpdateService::tryTriggerUpdate,
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "change_log",
                    subtitle = "change_log_desc",
                    semanticId = "settings.row.change_log",
                    icon = IconData(MaterialSymbols.Rounded.Auto_awesome, themeExt.purpleIconColor),
                    onClick = { navigationManager.navigate(ChangeLog) },
                )
            }
        }
        item {
            SettingSectionCard {
                SettingListItem(
                    title = "official_website",
                    subtitle = "official_website_desc",
                    semanticId = "settings.row.official_website",
                    icon = IconData(MaterialSymbols.Rounded.Language, themeExt.blueIconColor),
                    onClick = { uiSupport.openUrlInBrowser(appUrls.homeUrl) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "feedback",
                    subtitle = "feedback_desc",
                    semanticId = "settings.row.feedback",
                    icon = IconData(MaterialSymbols.Rounded.Feedback, themeExt.amberIconColor),
                    onClick = { uiSupport.openUrlInBrowser(appUrls.issueTrackerUrl) },
                )
                HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "contact_us",
                    subtitle = "contact_us_desc",
                    semanticId = "settings.row.contact_us",
                    icon = IconData(MaterialSymbols.Rounded.Mail, themeExt.cyanIconColor),
                    onClick = { uiSupport.openEmailClient(appUrls.supportEmail) },
                )
            }
        }
    }
}
