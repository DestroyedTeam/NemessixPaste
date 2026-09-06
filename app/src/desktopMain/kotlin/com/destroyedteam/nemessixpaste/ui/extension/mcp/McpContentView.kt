package com.destroyedteam.nemessixpaste.ui.extension.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Code
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.mcp.DesktopMcpServer
import com.destroyedteam.nemessixpaste.mcp.McpServer
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.Counter
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.settings.SettingListActionItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingListItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingListSwitchItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingSectionCard
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

@Composable
fun McpContentView() {
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val mcpServer = koinInject<McpServer>()
    val notificationManager = koinInject<NotificationManager>()
    val themeExt = LocalThemeExtState.current

    val config by configManager.config.collectAsState()
    val scope = rememberCoroutineScope()

    val displayPort =
        if (config.mcpServerPort > 0) {
            config.mcpServerPort
        } else {
            DesktopMcpServer.DEFAULT_PORT
        }

    val mcpCommand = "claude mcp add nemessixpaste --transport sse http://localhost:$displayPort/"

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            SettingSectionCard {
                SettingListSwitchItem(
                    title = "mcp_server",
                    icon =
                        IconData(
                            imageVector = MaterialSymbols.Rounded.Code,
                            iconColor = themeExt.indigoIconColor,
                        ),
                    checked = config.enableMcpServer,
                ) { enabled ->
                    configManager.updateConfig("enableMcpServer", enabled)
                    scope.launch {
                        if (enabled) {
                            mcpServer.restart(displayPort)
                        } else {
                            mcpServer.stop()
                        }
                    }
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "mcp_server_port",
                    icon =
                        IconData(
                            imageVector = MaterialSymbols.Rounded.Code,
                            iconColor = themeExt.indigoIconColor,
                        ),
                    trailingContent = {
                        Counter(
                            defaultValue = displayPort.toLong(),
                            rule = { it in 1024..65535 },
                        ) { newPort ->
                            configManager.updateConfig("mcpServerPort", newPort.toInt())
                            if (config.enableMcpServer) {
                                scope.launch {
                                    mcpServer.restart(newPort.toInt())
                                }
                            }
                        }
                    },
                )
            }
        }

        item {
            SettingSectionCard {
                SettingListItem(
                    title = "mcp_claude_config_hint",
                    subtitleContent = {
                        SelectionContainer {
                            Text(
                                mcpCommand,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    },
                    trailingContent = null,
                )
                SettingListActionItem(title = "mcp_copy_config", semanticId = "control.mcp.095") {
                    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
                    clipboard.setContents(StringSelection(mcpCommand), null)
                    notificationManager.sendNotification(
                        title = { it.getText("mcp_config_copied") },
                        messageType = MessageType.Success,
                    )
                }
            }
        }
    }
}
