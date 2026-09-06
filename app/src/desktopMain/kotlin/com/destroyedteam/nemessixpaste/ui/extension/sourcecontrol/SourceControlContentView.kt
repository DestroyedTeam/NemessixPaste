package com.destroyedteam.nemessixpaste.ui.extension.sourcecontrol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopSourceExclusionService
import com.destroyedteam.nemessixpaste.ui.base.AppSourceIcon
import com.destroyedteam.nemessixpaste.ui.management.ManagementPreferenceSwitch
import com.destroyedteam.nemessixpaste.ui.settings.LocalManagementPreferenceRows
import com.destroyedteam.nemessixpaste.ui.settings.SettingSectionCard
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun SourceControlContentView() {
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteDao = koinInject<PasteDao>()
    val sourceExclusionService = koinInject<DesktopSourceExclusionService>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()

    val config by configManager.config.collectAsState()

    val exclusions =
        remember(config.sourceExclusions) {
            sourceExclusionService.getExclusions()
        }

    var allSources by remember { mutableStateOf<List<String>?>(null) }

    var loadFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(exclusions, retry) {
        loadFailed = false
        try {
            allSources =
                withContext(ioDispatcher) {
                    coroutineScope {
                        val dbDeferred = async { pasteDao.getDistinctSources() }
                        val runningDeferred = async { appWindowManager.getRunningAppNames() }
                        (dbDeferred.await() + runningDeferred.await() + exclusions).distinct().sorted()
                    }
                }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    if (loadFailed) {
        Column(Modifier.testTag("management.sources.error")) {
            Text(copywriter.getText("management_sources_failed"))
            TextButton(onClick = { retry++ }, modifier = Modifier.testTag("management.sources.retry")) {
                Text(copywriter.getText("retry"))
            }
        }
        return
    }

    when (val sources = allSources) {
        null -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        }
        else -> {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().testTag("management.source-list"),
                verticalArrangement = Arrangement.spacedBy(tiny),
            ) {
                if (sources.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(medium),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = copywriter.getText("no_source_found"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    item {
                        SettingSectionCard {
                            sources.forEachIndexed { index, source ->
                                val isEnabled = source !in exclusions
                                SourceControlItem(
                                    source = source,
                                    isEnabled = isEnabled,
                                    onToggle = { enabled ->
                                        if (enabled) {
                                            sourceExclusionService.removeExclusion(source)
                                        } else {
                                            sourceExclusionService.addExclusion(source)
                                        }
                                    },
                                )
                                if (index < sources.lastIndex) {
                                    SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceControlItem(
    source: String,
    isEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    if (LocalManagementPreferenceRows.current) {
        val copywriter = koinInject<GlobalCopywriter>()
        ManagementPreferenceSwitch(
            id = "source-control.$source",
            label = source,
            checked = isEnabled,
            stateLabel = copywriter.getText(if (isEnabled) "settings_state_on" else "settings_state_off"),
            onChange = onToggle,
        )
        return
    }
    val appInfo = koinInject<AppInfo>()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = medium, vertical = tiny),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(medium),
    ) {
        AppSourceIcon(
            source = source,
            appInstanceId = appInfo.appInstanceId,
            size = xxxLarge,
        )
        Text(
            text = source,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(
            modifier = Modifier.scale(0.7f),
            checked = isEnabled,
            onCheckedChange = onToggle,
        )
    }
}
