package com.destroyedteam.nemessixpaste.ui.extension

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import com.destroyedteam.nemessixpaste.cli.CliSymlinkService
import com.destroyedteam.nemessixpaste.cli.CliSymlinkState
import com.destroyedteam.nemessixpaste.cli.ShellAvailability
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.settings.SettingListItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingSectionCard
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import org.koin.compose.koinInject

/**
 * Extension sub-page for the terminal command, shown on every platform:
 * a status/action row (install/repair on macOS, installer-managed status
 * elsewhere), where the executable lives, and whether each shell can resolve
 * the command right now.
 */
@Composable
fun CliToolContentView() {
    val cliSymlinkService = koinInject<CliSymlinkService>()
    val copywriter = koinInject<GlobalCopywriter>()

    val symlinkState by cliSymlinkService.state.collectAsState()

    // Re-probe on every visit: the user may just have resolved a CONFLICT
    // (or removed the link) outside the app, and this page is the natural
    // place to notice that without restarting
    LaunchedEffect(Unit) {
        cliSymlinkService.refresh()
    }

    // Re-probed whenever the symlink state changes (e.g. right after install)
    val shellAvailability by
        produceState<List<ShellAvailability>?>(initialValue = null, symlinkState) {
            value = cliSymlinkService.probeShellAvailability()
        }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            SettingSectionCard {
                CliToolSettingItem()
            }
        }

        item {
            SectionHeader("executable_path", topPadding = medium)
        }

        item {
            SettingSectionCard {
                Column(
                    modifier = Modifier.padding(medium),
                ) {
                    // Re-resolved on every refresh, so a CLI built while the
                    // app runs shows up on the next visit to this page
                    val binaryPath by cliSymlinkService.cliBinaryPath.collectAsState()
                    when {
                        binaryPath != null -> {
                            SelectionContainer {
                                Text(
                                    text = binaryPath.toString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        symlinkState == CliSymlinkState.PROBING -> {
                            Text(
                                text = "…",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> {
                            Text(
                                text = copywriter.getText("cli_binary_missing"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }

        item {
            SectionHeader("terminal_availability", topPadding = medium)
        }

        item {
            SettingSectionCard {
                val shells = shellAvailability
                if (shells == null) {
                    ShellRow(shell = "…", statusText = "", available = false)
                } else {
                    shells.forEachIndexed { index, shell ->
                        if (index > 0) {
                            SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                        }
                        ShellRow(
                            shell = shell.shell,
                            statusText =
                                copywriter.getText(
                                    if (shell.available) "available" else "unavailable",
                                ),
                            available = shell.available,
                            resolvedPath = shell.resolvedPath,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShellRow(
    shell: String,
    statusText: String,
    available: Boolean,
    resolvedPath: String? = null,
) {
    SettingListItem(
        titleContent = {
            Column {
                Text(
                    text = shell,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                resolvedPath?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        trailingContent = {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (available) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
            )
        },
    )
}
