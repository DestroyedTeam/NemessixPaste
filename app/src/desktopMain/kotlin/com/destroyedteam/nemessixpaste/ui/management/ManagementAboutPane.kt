package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.AppUrls
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.*
import com.destroyedteam.nemessixpaste.ui.base.NemessixPasteLogoView
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.settings.rememberSettingsLazyListState
import org.koin.compose.koinInject

internal const val ManagementSourceUrl = "https://github.com/DestroyedTeam/NemessixPaste"

/** The legacy About route and the searchable About category now share all capabilities. */
@Composable
internal fun ManagementAboutPane(target: String) {
    val info = koinInject<AppInfo>()
    val updates = koinInject<AppUpdateService>()
    val urls = koinInject<AppUrls>()
    val navigation = koinInject<NavigationManager>()
    val support = koinInject<UISupport>()
    val copywriter = koinInject<GlobalCopywriter>()
    val configManager = koinInject<DesktopConfigManager>()
    val config by configManager.config.collectAsState()
    val palette = LocalManagementPalette.current

    LazyColumn(
        Modifier.fillMaxSize().testTag("nemessix.settings.group.about-update.$target"),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Preserve the existing search registry's first group at lazy item zero.
        item("version-and-update") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ManagementPreferenceRow(
                    "control.about-update.116",
                    copywriter.getText("app_version"),
                    focusId = "settings.row.app_version",
                ) { ManagementPreferenceValue(info.displayVersion()) }
                ManagementPreferenceRow(
                    "control.about-update.117",
                    copywriter.getText("check_for_updates"),
                    focusId = "settings.row.check_for_updates",
                    onClick = updates::tryTriggerUpdate,
                ) {
                    ManagementPreferenceValue(copywriter.getText("check_for_updates"))
                }
                ManagementPreferenceRow(
                    "control.about-update.118",
                    copywriter.getText("change_log"),
                    focusId = "settings.row.change_log",
                    onClick = { navigation.navigate(ChangeLog) },
                ) {
                    ManagementPreferenceValue("›")
                }
            }
        }
        item("support") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ManagementPreferenceRow(
                    "control.about-update.119",
                    copywriter.getText("official_website"),
                    focusId = "settings.row.official_website",
                    onClick = { support.openUrlInBrowser(urls.homeUrl) },
                ) {
                    ManagementPreferenceValue("›")
                }
                ManagementPreferenceRow(
                    "control.about-update.120",
                    copywriter.getText("feedback"),
                    focusId = "settings.row.feedback",
                    onClick = { support.openUrlInBrowser(urls.issueTrackerUrl) },
                ) {
                    ManagementPreferenceValue("›")
                }
                ManagementPreferenceRow(
                    "control.about-update.121",
                    copywriter.getText("contact_us"),
                    focusId = "settings.row.contact_us",
                    onClick = { support.openEmailClient(urls.supportEmail) },
                ) {
                    ManagementPreferenceValue("›")
                }
            }
        }
        // D4 preserves the original resource links, including the tutorial and legal/source entry.
        item("resources") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ManagementPreferenceRow(
                    "control.about.122",
                    copywriter.getText("official_website"),
                    onClick = { support.openNemessixPasteWebInBrowser() },
                ) { ManagementPreferenceValue("›") }
                ManagementPreferenceRow(
                    "control.about.123",
                    copywriter.getText("newbie_tutorial"),
                    onClick = { support.openNemessixPasteWebInBrowser("tutorial/pasteboard") },
                ) { ManagementPreferenceValue("›") }
                ManagementPreferenceRow(
                    "control.about.124",
                    copywriter.getText("change_log"),
                    onClick = { navigation.navigate(ChangeLog) },
                ) { ManagementPreferenceValue("›") }
                ManagementPreferenceRow(
                    "control.about.125",
                    copywriter.getText("feedback"),
                    onClick = { support.openUrlInBrowser(urls.issueTrackerUrl) },
                ) { ManagementPreferenceValue("›") }
                ManagementPreferenceRow(
                    "control.about.126",
                    copywriter.getText("contact_us"),
                    onClick = { support.openEmailClient(urls.supportEmail) },
                ) { ManagementPreferenceValue("›") }
                ManagementPreferenceRow(
                    "control.licenses.129",
                    copywriter.getText("management_child_licenses"),
                    onClick = { navigation.navigate(Licenses) },
                ) { ManagementPreferenceValue("›") }
                ManagementPreferenceRow(
                    "control.about.127",
                    copywriter.getText("management_source"),
                    onClick = { support.openUrlInBrowser(ManagementSourceUrl) },
                ) { ManagementPreferenceValue("DestroyedTeam ›") }
            }
        }
        item("brand-and-attribution") {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NemessixPasteLogoView(
                    40.dp,
                    palette.action,
                    modifier = Modifier.testTag("control.about.128"),
                    enableDebugToggle = true,
                )
                Text(
                    if (config.enableDebugMode) "$AppName [Debug]" else AppName,
                    color = palette.text,
                    fontSize = 13.sp,
                )
                Text(
                    "© DestroyedTeam · Based on CrossPaste · AGPL-3.0 · © 2024 Compile Future",
                    color = palette.secondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}
