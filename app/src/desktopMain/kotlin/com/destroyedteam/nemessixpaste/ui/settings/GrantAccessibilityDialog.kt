package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Approval
import com.composables.icons.materialsymbols.rounded.Check
import com.composables.icons.materialsymbols.rounded.Desktop_windows
import com.composables.icons.materialsymbols.rounded.Info
import com.composables.icons.materialsymbols.rounded.Keyboard
import com.destroyedteam.nemessixpaste.app.AppRestartService
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.macos.MacosPermissionGuide
import com.destroyedteam.nemessixpaste.platform.macos.MacosPermissionSnapshot
import com.destroyedteam.nemessixpaste.ui.LocalExitApplication
import com.destroyedteam.nemessixpaste.ui.base.DialogActionButton
import com.destroyedteam.nemessixpaste.ui.base.DialogButtonType
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xLarge
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun GrantAccessibilityDialog(cancelAction: () -> Unit) {
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val appRestartService = koinInject<AppRestartService>()
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val uiSupport = koinInject<UISupport>()

    val exitApplication = LocalExitApplication.current

    var snapshot by remember {
        mutableStateOf(
            MacosPermissionSnapshot(
                appControlGranted = appLaunchState.accessibilityPermissions,
                inputMonitoringGranted = appLaunchState.inputMonitoringPermissions,
                isSystemProtectionOverrideEra = MacosPermissionGuide.isSystemProtectionOverrideEra(),
            ),
        )
    }
    var userOpenedSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            val current = MacosPermissionGuide.readLiveSnapshot()
            snapshot = current
            appLaunchState.accessibilityPermissions = current.appControlGranted
            appLaunchState.inputMonitoringPermissions = current.inputMonitoringGranted
            if (current.allGranted) {
                break
            }
            delay(1_200.milliseconds)
        }
    }

    GrantAccessibilityDialogContent(
        snapshot = snapshot,
        userOpenedSettings = userOpenedSettings,
        getText = { key -> copywriter.getText(key) },
        onOpenAppControl = {
            userOpenedSettings = true
            uiSupport.jumpPrivacyAccessibility()
        },
        onOpenInputMonitoring = {
            userOpenedSettings = true
            uiSupport.jumpPrivacyInputMonitoring()
        },
        onRevealAppInFinder = {
            uiSupport.revealAppInFinder()
        },
        onRestart = {
            configManager.updateConfig("showGrantAccessibility", false)
            appRestartService.restart {
                exitApplication(ExitMode.RESTART)
            }
        },
        onCancel = cancelAction,
    )
}

@Composable
internal fun GrantAccessibilityDialogContent(
    snapshot: MacosPermissionSnapshot,
    userOpenedSettings: Boolean,
    getText: (String) -> String,
    onOpenAppControl: () -> Unit,
    onOpenInputMonitoring: () -> Unit,
    onRevealAppInFinder: () -> Unit,
    onRestart: () -> Unit,
    onCancel: () -> Unit,
) {
    val is273 = snapshot.isSystemProtectionOverrideEra
    val dialogTitle =
        if (is273) {
            getText("macos_permission_guide_title_273")
        } else {
            getText("accessibility_permission_title")
        }
    val dialogSubtitle =
        if (is273) {
            getText("macos_permission_guide_subtitle_273")
        } else {
            getText("macos_permission_guide_subtitle_legacy")
        }
    val step1Title =
        if (is273) {
            getText("macos_permission_step1_title_273")
        } else {
            getText("macos_permission_step1_title_legacy")
        }
    val step1Desc =
        if (is273) {
            getText("macos_permission_step1_desc_273")
        } else {
            getText("macos_permission_step1_desc_legacy")
        }
    val step1Action =
        if (is273) {
            getText("macos_permission_open_override_btn")
        } else {
            getText("macos_permission_open_accessibility_btn")
        }
    val step2Title = getText("macos_permission_step2_title")
    val step2Desc = getText("macos_permission_step2_desc")
    val step2Action = getText("macos_permission_open_input_monitoring_btn")

    AlertDialog(
        modifier = Modifier.width(560.dp).testTag("macos_permission_guide_dialog"),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        onDismissRequest = {},
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth(),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Approval,
                    contentDescription = null,
                    modifier = Modifier.size(xLarge),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(medium))
                Text(
                    text = dialogTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                if (is273) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        modifier = Modifier.testTag("macos_permission_273_badge"),
                    ) {
                        Text(
                            text = "macOS 27.3+",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = dialogSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = MaterialTheme.typography.bodySmall.lineHeight * 1.18f,
                )

                PermissionStepCard(
                    stepNumber = 1,
                    title = step1Title,
                    description = step1Desc,
                    granted = snapshot.appControlGranted,
                    grantedLabel = getText("settings_permission_granted"),
                    missingLabel = getText("settings_permission_missing"),
                    actionLabel = step1Action,
                    icon = MaterialSymbols.Rounded.Desktop_windows,
                    buttonTestTag = "macos_permission_step1_btn",
                    onAction = onOpenAppControl,
                )

                PermissionStepCard(
                    stepNumber = 2,
                    title = step2Title,
                    description = step2Desc,
                    granted = snapshot.inputMonitoringGranted,
                    grantedLabel = getText("settings_permission_granted"),
                    missingLabel = getText("settings_permission_missing"),
                    actionLabel = step2Action,
                    icon = MaterialSymbols.Rounded.Keyboard,
                    buttonTestTag = "macos_permission_step2_btn",
                    onAction = onOpenInputMonitoring,
                )

                // Upgrade / stale-CDHash recovery strip modeled after modern macOS 27.3 onboarding
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth().testTag("macos_permission_upgrade_strip"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Info,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = getText("macos_permission_upgrade_tip"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = MaterialTheme.typography.bodySmall.lineHeight * 1.15f,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = onRevealAppInFinder,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier =
                                Modifier
                                    .heightIn(min = 30.dp)
                                    .testTag("macos_permission_reveal_app_btn"),
                        ) {
                            Text(
                                text = getText("macos_permission_reveal_app_btn"),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(small), verticalAlignment = Alignment.CenterVertically) {
                if (userOpenedSettings && !snapshot.allGranted) {
                    OutlinedButton(
                        onClick = onRestart,
                        modifier = Modifier.testTag("macos_permission_restart_secondary_btn"),
                    ) {
                        Text(getText("restart"))
                    }
                }
                when {
                    snapshot.allGranted -> {
                        Box(modifier = Modifier.testTag("macos_permission_restart_btn")) {
                            DialogActionButton(
                                text = getText("restart"),
                                type = DialogButtonType.FILLED,
                            ) {
                                onRestart()
                            }
                        }
                    }
                    !snapshot.appControlGranted -> {
                        Box(modifier = Modifier.testTag("macos_permission_primary_btn")) {
                            DialogActionButton(
                                text = step1Action,
                                type = DialogButtonType.FILLED,
                            ) {
                                onOpenAppControl()
                            }
                        }
                    }
                    else -> {
                        Box(modifier = Modifier.testTag("macos_permission_primary_btn")) {
                            DialogActionButton(
                                text = step2Action,
                                type = DialogButtonType.FILLED,
                            ) {
                                onOpenInputMonitoring()
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(getText("cancel"))
            }
        },
    )
}

private val PermissionGrantedAccent = Color(0xFF16A34A)

@Composable
private fun PermissionStepCard(
    stepNumber: Int,
    title: String,
    description: String,
    granted: Boolean,
    grantedLabel: String,
    missingLabel: String,
    actionLabel: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    buttonTestTag: String,
    onAction: () -> Unit,
) {
    val containerColor =
        if (granted) {
            PermissionGrantedAccent.copy(alpha = 0.08f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val borderColor =
        if (granted) {
            PermissionGrantedAccent.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(
                                if (granted) {
                                    PermissionGrantedAccent.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (granted) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = PermissionGrantedAccent,
                        )
                    } else {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = "$stepNumber. $title",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color =
                        if (granted) {
                            PermissionGrantedAccent.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f)
                        },
                ) {
                    Text(
                        text = if (granted) grantedLabel else missingLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color =
                            if (granted) {
                                PermissionGrantedAccent
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = MaterialTheme.typography.bodySmall.lineHeight * 1.15f,
            )

            if (!granted) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = onAction,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 30.dp).testTag(buttonTestTag),
                    ) {
                        Text(text = actionLabel, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
