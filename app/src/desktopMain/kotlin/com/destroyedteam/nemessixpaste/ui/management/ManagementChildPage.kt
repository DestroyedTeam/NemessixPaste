package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.runtime.Composable
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.*
import org.koin.compose.koinInject

/** Named ownership also applies when a menu or recovery intent opens a child directly. */
internal enum class ManagementChildDestination(
    val route: Route,
    val titleKey: String,
    val parent: ManagementDestination,
) {
    CLI(CliTool, "command_line", ManagementDestination.INTEGRATIONS),
    MCP_SETTINGS(MCP, "management_child_mcp", ManagementDestination.INTEGRATIONS),
    OCR_SETTINGS(OCR, "management_child_ocr", ManagementDestination.INTEGRATIONS),
    SOURCE_CONTROL(SourceControl, "management_child_source_control", ManagementDestination.INTEGRATIONS),
    IMPORT(Import, "management_child_import", ManagementDestination.STORAGE),
    EXPORT(Export, "management_child_export", ManagementDestination.STORAGE),
    CHANGE_LOG(ChangeLog, "change_log", ManagementDestination.ABOUT),
    LICENSES(Licenses, "management_child_licenses", ManagementDestination.ABOUT),
    SHARE(Share, "share", ManagementDestination.ABOUT),
    SERVER_PLAN(ServerPlan, "management_child_server_plan", ManagementDestination.PAIRING),
    ;

    companion object {
        fun forRoute(name: String?): ManagementChildDestination? = entries.firstOrNull { it.route.name == name }
    }
}

@Composable
internal fun ManagementChildPage(
    child: ManagementChildDestination,
    content: @Composable () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val navigation = koinInject<NavigationManager>()
    ManagementSettingsPage(
        controlSurface =
            when (child) {
                ManagementChildDestination.CLI -> "cli"
                ManagementChildDestination.MCP_SETTINGS -> "mcp"
                ManagementChildDestination.OCR_SETTINGS -> "ocr"
                ManagementChildDestination.SOURCE_CONTROL -> "source-control"
                ManagementChildDestination.CHANGE_LOG -> "changelog"
                else -> child.route.name.replace('_', '-')
            },
        title = copywriter.getText(child.titleKey),
        subtitle = copywriter.getText("management_settings_description"),
        group = copywriter.getText("management_preferences"),
        backLabel = copywriter.getText("management_back"),
        onBack = { navigation.navigateAndClearStack(child.parent.route()) },
        content = content,
    )
}
