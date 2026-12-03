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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.macos.MacosPermissionGuide
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun GeneralSettingsPane(target: String) {
    com.destroyedteam.nemessixpaste.ui.management
        .ManagementGeneralPane(target)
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
    val isMacos273 = remember(platform) { platform.isMacos() && MacosPermissionGuide.isSystemProtectionOverrideEra() }

    var truth by remember {
        mutableStateOf(
            AccessibilityRuntimeTruth(
                savedEnabled = savedEnabled,
                osGranted = !platform.isMacos() || appLaunchState.accessibilityPermissions,
                hookRegistered = globalListener.isRegistered(),
                inputMonitoringGranted = !platform.isMacos() || appLaunchState.inputMonitoringPermissions,
            ),
        )
    }
    var pending by remember { mutableStateOf(false) }
    var recoveryRunning by remember { mutableStateOf(false) }
    var showGuideDialog by remember { mutableStateOf(false) }
    val observationCoordinator = remember { SettingsLatestSingleFlight() }

    if (showGuideDialog && platform.isMacos()) {
        GrantAccessibilityDialog {
            showGuideDialog = false
        }
    }

    suspend fun observe(recoverHook: Boolean) {
        if (recoverHook) recoveryRunning = true
        val observed =
            observationCoordinator.run {
                val (osGranted, inputMonitoringGranted) =
                    withContext(ioDispatcher) {
                        if (!platform.isMacos()) {
                            true to true
                        } else {
                            MacAppUtils.checkAccessibilityPermissions() to
                                MacAppUtils.checkInputMonitoringPermissions()
                        }
                    }
                if (platform.isMacos()) {
                    appLaunchState.accessibilityPermissions = osGranted
                    appLaunchState.inputMonitoringPermissions = inputMonitoringGranted
                }

                val hookRegistered =
                    withContext(ioDispatcher) {
                        if (
                            savedEnabled &&
                            osGranted &&
                            inputMonitoringGranted &&
                            recoverHook &&
                            !globalListener.isRegistered()
                        ) {
                            globalListener.stop()
                            globalListener.start()
                        }
                        globalListener.isRegistered()
                    }
                AccessibilityRuntimeTruth(
                    savedEnabled = savedEnabled,
                    osGranted = osGranted,
                    hookRegistered = hookRegistered,
                    inputMonitoringGranted = inputMonitoringGranted,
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
                    text =
                        copywriter.getText(
                            if (isMacos273) {
                                "settings_accessibility_permission_273"
                            } else {
                                "settings_accessibility_permission"
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text =
                        copywriter.getText(
                            if (isMacos273) {
                                "settings_accessibility_permission_desc_273"
                            } else {
                                "settings_accessibility_permission_desc"
                            },
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            when {
                truth.needsOsPermission -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (platform.isMacos()) {
                            OutlinedButton(
                                onClick = { showGuideDialog = true },
                                modifier = Modifier.testTag("nemessix.settings.permission.guide"),
                            ) {
                                Text(copywriter.getText("macos_permission_guided_setup_btn"))
                            }
                        }
                        Button(
                            modifier = Modifier.settingsFocusTarget("settings.recovery.accessibility"),
                            onClick = {
                                pending = true
                                if (platform.isMacos() && truth.osGranted && !truth.inputMonitoringGranted) {
                                    uiSupport.jumpPrivacyInputMonitoring()
                                } else {
                                    uiSupport.jumpPrivacyAccessibility()
                                }
                            },
                        ) {
                            Text(
                                copywriter.getText(
                                    when {
                                        platform.isMacos() && truth.osGranted && !truth.inputMonitoringGranted ->
                                            "macos_permission_open_input_monitoring_btn"
                                        isMacos273 -> "macos_permission_open_override_btn"
                                        else -> "settings_open_system_settings"
                                    },
                                ),
                            )
                        }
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

        if (platform.isMacos() && truth.needsOsPermission && !truth.osGranted && !truth.inputMonitoringGranted) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        pending = true
                        uiSupport.jumpPrivacyInputMonitoring()
                    },
                    modifier = Modifier.testTag("nemessix.settings.permission.input_monitoring"),
                ) {
                    Text(copywriter.getText("macos_permission_open_input_monitoring_btn"))
                }
                OutlinedButton(
                    onClick = { uiSupport.revealAppInFinder() },
                    modifier = Modifier.testTag("nemessix.settings.permission.reveal_app"),
                ) {
                    Text(copywriter.getText("macos_permission_reveal_app_btn"))
                }
            }
        }

        Text(
            text =
                if (platform.isMacos()) {
                    copywriter.getText(
                        if (isMacos273) {
                            "settings_accessibility_truth_macos_273"
                        } else {
                            "settings_accessibility_truth_macos"
                        },
                        copywriter.getText(if (truth.savedEnabled) "settings_state_on" else "settings_state_off"),
                        copywriter.getText(
                            if (truth.osGranted) "settings_permission_granted" else "settings_permission_missing",
                        ),
                        copywriter.getText(
                            if (truth.inputMonitoringGranted) {
                                "settings_permission_granted"
                            } else {
                                "settings_permission_missing"
                            },
                        ),
                        copywriter.getText(
                            if (truth.hookRegistered) "settings_hook_active" else "settings_hook_inactive",
                        ),
                    )
                } else {
                    copywriter.getText(
                        "settings_accessibility_truth",
                        copywriter.getText(if (truth.savedEnabled) "settings_state_on" else "settings_state_off"),
                        copywriter.getText(
                            if (truth.osGranted) "settings_permission_granted" else "settings_permission_missing",
                        ),
                        copywriter.getText(
                            if (truth.hookRegistered) "settings_hook_active" else "settings_hook_inactive",
                        ),
                    )
                },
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
    com.destroyedteam.nemessixpaste.ui.management
        .ManagementIntegrationsPane(target)
}

@Composable
internal fun AboutUpdateSettingsPane(target: String) {
    com.destroyedteam.nemessixpaste.ui.management
        .ManagementAboutPane(target)
}
