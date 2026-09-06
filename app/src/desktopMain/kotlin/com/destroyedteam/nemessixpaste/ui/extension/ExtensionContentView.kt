package com.destroyedteam.nemessixpaste.ui.extension

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Block
import com.composables.icons.materialsymbols.rounded.Code
import com.composables.icons.materialsymbols.rounded.Document_scanner
import com.composables.icons.materialsymbols.rounded.Terminal
import com.destroyedteam.nemessixpaste.ui.CliTool
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.MCP
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.OCR
import com.destroyedteam.nemessixpaste.ui.SourceControl
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.settings.SettingListItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingSectionCard
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import org.koin.compose.koinInject

@Composable
fun ExtensionContentView() {
    val navigateManager = koinInject<NavigationManager>()
    val themeExt = LocalThemeExtState.current

    var isProxyExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            ProxySection(
                isExpanded = isProxyExpanded,
                onToggle = { isProxyExpanded = !isProxyExpanded },
            )
        }

        item {
            SectionHeader("extension", topPadding = medium)
        }

        item {
            SettingSectionCard {
                SettingListItem(
                    title = "mcp_settings",
                    subtitle = "mcp_settings_desc",
                    icon =
                        IconData(
                            imageVector = MaterialSymbols.Rounded.Code,
                            iconColor = themeExt.indigoIconColor,
                        ),
                    onClick = {
                        navigateManager.navigate(MCP)
                    },
                )
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "ocr_settings",
                    subtitle = "language_module_settings",
                    icon =
                        IconData(
                            imageVector = MaterialSymbols.Rounded.Document_scanner,
                            iconColor = themeExt.violetIconColor,
                        ),
                    onClick = {
                        navigateManager.navigate(OCR)
                    },
                )
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "source_control_settings",
                    subtitle = "source_control_settings_desc",
                    icon =
                        IconData(
                            imageVector = MaterialSymbols.Rounded.Block,
                            iconColor = themeExt.redIconColor,
                        ),
                    onClick = {
                        navigateManager.navigate(SourceControl)
                    },
                )
                // Terminal command page (D6 PATH integration, revised
                // 2026-08-21): shown on every platform — the sub-page adapts
                // (macOS install/repair, elsewhere status + availability)
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "command_line",
                    subtitle = "install_cli_tool_desc",
                    icon =
                        IconData(
                            imageVector = MaterialSymbols.Rounded.Terminal,
                            iconColor = themeExt.greenIconColor,
                        ),
                    onClick = {
                        navigateManager.navigate(CliTool)
                    },
                )
            }
        }
    }
}
