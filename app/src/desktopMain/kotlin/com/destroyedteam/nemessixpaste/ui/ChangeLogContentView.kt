package com.destroyedteam.nemessixpaste.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.ChangelogEntry
import com.destroyedteam.nemessixpaste.app.ChangelogService
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.UpdateState
import com.destroyedteam.nemessixpaste.app.WindowsUpdateChannel
import com.destroyedteam.nemessixpaste.app.WindowsZipUpdater
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small3X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny2X
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun ChangeLogContentView() {
    val changelogService = koinInject<ChangelogService>()
    val appUpdateService = koinInject<AppUpdateService>()
    val windowsZipUpdater = koinInject<WindowsZipUpdater>()
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()

    val currentVersion by appUpdateService.currentVersion.collectAsState()

    var entries by remember { mutableStateOf<List<ChangelogEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(changelogService, retry) {
        loading = true
        try {
            entries = withContext(Dispatchers.IO) { changelogService.loadEntries() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            entries = emptyList()
        } finally {
            loading = false
        }
    }

    // Mark the changelog as seen when the screen is opened, clearing the menu badge.
    // Skip the write when nothing changed so reopening the page doesn't re-persist config.
    LaunchedEffect(currentVersion) {
        val current = currentVersion.toString()
        if (configManager.config.value.lastSeenChangelogVersion != current) {
            withContext(Dispatchers.IO) { configManager.updateConfig("lastSeenChangelogVersion", current) }
        }
    }

    if (loading || entries.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(medium),
        ) {
            UpdateAvailableBanner(appUpdateService, windowsZipUpdater, copywriter)
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = copywriter.getText(if (loading) "management_loading" else "change_log_desc"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (loading) {
                        LinearProgressIndicator(Modifier.testTag("changelog.loading"))
                    } else {
                        TextButton(onClick = { retry++ }, modifier = Modifier.testTag("changelog.reload")) {
                            Text(copywriter.getText("retry"))
                        }
                    }
                }
            }
        }
        return
    }

    var showAll by remember { mutableStateOf(false) }

    val primaryEntry =
        entries.firstOrNull { it.version == currentVersion.toString() } ?: entries.first()
    val restEntries = entries.filter { it !== primaryEntry }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(medium),
    ) {
        UpdateAvailableBanner(appUpdateService, windowsZipUpdater, copywriter)

        ChangelogEntryView(primaryEntry)

        if (showAll) {
            restEntries.forEach { entry ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChangelogEntryView(entry)
            }
        }

        if (restEntries.isNotEmpty()) {
            TextButton(onClick = { showAll = !showAll }, modifier = Modifier.testTag("control.changelog.130")) {
                Text(
                    text =
                        copywriter.getText(
                            if (showAll) "changelog_show_less" else "changelog_view_full",
                        ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/**
 * Portable-zip self-update banner. Only rendered for the [WindowsUpdateChannel.PORTABLE_ZIP]
 * channel; other channels update through the Store or Conveyor and show nothing here.
 */
@Composable
private fun UpdateAvailableBanner(
    appUpdateService: AppUpdateService,
    windowsZipUpdater: WindowsZipUpdater,
    copywriter: GlobalCopywriter,
) {
    if (windowsZipUpdater.channel != WindowsUpdateChannel.PORTABLE_ZIP) return

    val hasNewVersion by remember { appUpdateService.existNewVersion() }
        .collectAsState(initial = false)
    val lastVersion by appUpdateService.lastVersion.collectAsState()
    val updateState by windowsZipUpdater.updateState.collectAsState()

    // Show when a newer version exists, or while an update is already in flight.
    if (!hasNewVersion && updateState is UpdateState.Idle) return

    val exitApplication = LocalExitApplication.current
    val versionSuffix = lastVersion?.let { " v$it" } ?: ""

    Surface(
        modifier = Modifier.fillMaxWidth().testTag("control.changelog.134"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(medium),
            verticalArrangement = Arrangement.spacedBy(small),
        ) {
            Text(
                text = copywriter.getText("update_available") + versionSuffix,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )

            when (val state = updateState) {
                is UpdateState.Idle -> {
                    Button(
                        onClick = { windowsZipUpdater.startDownload() },
                        modifier = Modifier.testTag("control.changelog.131"),
                    ) {
                        Text(copywriter.getText("update_download"))
                    }
                }
                is UpdateState.Checking ->
                    UpdateProgressRow(copywriter.getText("update_checking"))
                is UpdateState.Downloading -> {
                    val percent = state.percent
                    UpdateStatusText(
                        copywriter.getText("update_downloading") +
                            if (percent >= 0) " $percent%" else "",
                    )
                    if (percent >= 0) {
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is UpdateState.Verifying ->
                    UpdateProgressRow(copywriter.getText("update_verifying"))
                is UpdateState.Extracting ->
                    UpdateProgressRow(copywriter.getText("update_extracting"))
                is UpdateState.ReadyToApply -> {
                    UpdateStatusText(copywriter.getText("update_ready"))
                    Button(
                        modifier = Modifier.testTag("control.changelog.132"),
                        onClick = {
                            windowsZipUpdater.applyUpdate { exitApplication(ExitMode.EXIT) }
                        },
                    ) {
                        Text(copywriter.getText("update_restart_now"))
                    }
                }
                is UpdateState.Applying ->
                    UpdateProgressRow(copywriter.getText("update_restarting"))
                is UpdateState.Failed -> {
                    Text(
                        text = copywriter.getText(state.reasonKey),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Button(
                        onClick = { windowsZipUpdater.startDownload() },
                        modifier = Modifier.testTag("control.changelog.133"),
                    ) {
                        Text(copywriter.getText("update_retry"))
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateStatusText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    )
}

@Composable
private fun UpdateProgressRow(text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(tiny)) {
        UpdateStatusText(text)
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ChangelogEntryView(entry: ChangelogEntry) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(small),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(tiny),
        ) {
            Text(
                text = "v${entry.version}",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = entry.date,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = tiny2X),
            )
        }

        entry.body.forEach { line ->
            ChangelogLine(line)
        }
    }
}

@Composable
private fun ChangelogLine(line: String) {
    val linkColor = MaterialTheme.colorScheme.primary
    when {
        line.isBlank() -> {
            Spacer(modifier = Modifier.height(tiny))
        }
        line.startsWith("## ") -> {
            Text(
                text = parseInline(line.removePrefix("## ").trim(), linkColor),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        line.startsWith("- ") -> {
            Row(horizontalArrangement = Arrangement.spacedBy(tiny)) {
                Text(
                    text = "•",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = parseInline(line.removePrefix("- ").trim(), linkColor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        else -> {
            Text(
                text = parseInline(line.trim(), linkColor),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = small3X),
            )
        }
    }
}

/**
 * Renders the small markdown subset used in the bundled changelog: `**bold**` spans,
 * plus bare http(s) URLs as clickable links.
 */
private fun parseInline(
    text: String,
    linkColor: Color,
): AnnotatedString =
    buildAnnotatedString {
        var index = 0
        while (index < text.length) {
            val start = text.indexOf("**", index)
            if (start < 0) {
                appendLinkified(text.substring(index), linkColor)
                break
            }
            appendLinkified(text.substring(index, start), linkColor)
            val end = text.indexOf("**", start + 2)
            if (end < 0) {
                appendLinkified(text.substring(start), linkColor)
                break
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                append(text.substring(start + 2, end))
            }
            index = end + 2
        }
    }

private val urlRegex = Regex("""https?://\S+""")

/** Appends [text], turning bare http(s) URLs into clickable, link-styled spans. */
private fun androidx.compose.ui.text.AnnotatedString.Builder.appendLinkified(
    text: String,
    linkColor: Color,
) {
    var index = 0
    for (match in urlRegex.findAll(text)) {
        append(text.substring(index, match.range.first))
        // Trailing punctuation after a URL belongs to the sentence, not the link.
        val url = match.value.trimEnd('.', ',', ';', ':', ')', ']', '。', ',', ')')
        withLink(
            LinkAnnotation.Url(
                url,
                TextLinkStyles(
                    style =
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                ),
            ),
        ) {
            append(url)
        }
        append(match.value.substring(url.length))
        index = match.range.last + 1
    }
    append(text.substring(index))
}
