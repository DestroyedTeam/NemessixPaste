package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.*
import com.destroyedteam.nemessixpaste.ui.settings.rememberSettingsLazyListState
import org.koin.compose.koinInject

internal data class ManagementIntegrationLink(
    val id: String,
    val titleKey: String,
    val route: Route,
)

/** One inventory feeds the actual rows, child return routing, and regression tests. */
internal val managementIntegrationLinks =
    listOf(
        ManagementIntegrationLink("control.integrations.077", "command_line", CliTool),
        ManagementIntegrationLink("control.integrations.078", "mcp_settings", MCP),
        ManagementIntegrationLink("control.integrations.079", "ocr_settings", OCR),
        ManagementIntegrationLink("control.integrations.080", "source_control_settings", SourceControl),
    )

@Composable
internal fun ManagementIntegrationsPane(target: String) {
    val navigationManager = koinInject<NavigationManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.integrations.$target"),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Keep all original integration search focus entries inside lazy item 0.
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                managementIntegrationLinks.forEach { link ->
                    ManagementPreferenceRow(
                        id = link.id,
                        label = copywriter.getText(link.titleKey),
                        focusId = "settings.row.${link.titleKey}",
                        onClick = { navigationManager.navigate(link.route) },
                    ) {
                        ManagementPreferenceValue(copywriter.getText("management_open_child"))
                    }
                }
                ManagementProxySettings()
                Text(
                    copywriter.getText("management_proxy_retained"),
                    Modifier.testTag("proxy.retained"),
                    color = LocalManagementPalette.current.secondary,
                )
            }
        }
    }
}
