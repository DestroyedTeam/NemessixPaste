package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Auto_delete
import com.composables.icons.materialsymbols.rounded.Docs
import com.composables.icons.materialsymbols.rounded.Hourglass_empty
import com.composables.icons.materialsymbols.rounded.Image
import com.composables.icons.materialsymbols.rounded.Percent
import com.composables.icons.materialsymbols.rounded.Storage
import com.destroyedteam.nemessixpaste.clean.CleanTime
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.Counter
import com.destroyedteam.nemessixpaste.ui.base.FilledDropdown
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import org.koin.compose.koinInject

@Composable
fun StorageSettingsContentView(
    storagePathManager: StoragePathManager? = null,
    modifier: Modifier = Modifier,
    target: String = "linux-generic",
) {
    val configManager = koinInject<CommonConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteDao = koinInject<PasteDao>()
    val themeExt = LocalThemeExtState.current

    val config by configManager.config.collectAsState()

    val storageStatisticsScope = remember { StorageStatisticsScope(pasteDao) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            storageStatisticsScope.StorageStatisticsHeader()
        }

        item {
            storageStatisticsScope.StorageStatisticsContentView(target)
        }

        storagePathManager?.let {
            item {
                it.StoragePathHeader()
            }

            item {
                it.StoragePathContentView()
            }
        }

        item {
            SectionHeader("auto_cleanup_settings", topPadding = medium)
        }

        item {
            SettingSectionCard {
                SettingListSwitchItem(
                    title = "expiration_cleanup",
                    icon = IconData(MaterialSymbols.Rounded.Hourglass_empty, themeExt.amberIconColor),
                    checked = config.enableExpirationCleanup,
                ) {
                    configManager.updateConfig("enableExpirationCleanup", it)
                }
                if (config.enableExpirationCleanup) {
                    SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                    SettingListItem(
                        title = "image_retention_period",
                        icon = IconData(MaterialSymbols.Rounded.Image, themeExt.greenIconColor),
                        trailingContent = {
                            val cleanTimeMenuTexts by remember(copywriter.language()) {
                                mutableStateOf(
                                    CleanTime.entries.map { cleanTime ->
                                        "${cleanTime.quantity} ${copywriter.getText(cleanTime.unit)}"
                                    },
                                )
                            }

                            FilledDropdown(
                                selectedIndex = config.imageCleanTimeIndex,
                                options = cleanTimeMenuTexts,
                                onSelected = { index ->
                                    configManager.updateConfig("imageCleanTimeIndex", index)
                                },
                            )
                        },
                    )
                    SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                    SettingListItem(
                        title = "file_retention_period",
                        icon = IconData(MaterialSymbols.Rounded.Docs, themeExt.purpleIconColor),
                        trailingContent = {
                            val cleanTimeMenuTexts by remember(copywriter.language()) {
                                mutableStateOf(
                                    CleanTime.entries.map { cleanTime ->
                                        "${cleanTime.quantity} ${copywriter.getText(cleanTime.unit)}"
                                    },
                                )
                            }

                            FilledDropdown(
                                selectedIndex = config.fileCleanTimeIndex,
                                options = cleanTimeMenuTexts,
                                onSelected = { index ->
                                    configManager.updateConfig("fileCleanTimeIndex", index)
                                },
                            )
                        },
                    )
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListSwitchItem(
                    title = "threshold_cleanup",
                    icon = IconData(MaterialSymbols.Rounded.Auto_delete, themeExt.redIconColor),
                    checked = config.enableThresholdCleanup,
                ) {
                    configManager.updateConfig("enableThresholdCleanup", it)
                }
                if (config.enableThresholdCleanup) {
                    SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                    SettingListItem(
                        title = "maximum_storage",
                        icon = IconData(MaterialSymbols.Rounded.Storage, themeExt.blueIconColor),
                        trailingContent = {
                            Counter(defaultValue = config.maxStorage, unit = "MB", rule = { it >= 256 }) {
                                configManager.updateConfig("maxStorage", it)
                            }
                        },
                    )
                    SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                    SettingListItem(
                        title = "cleanup_percentage",
                        icon = IconData(MaterialSymbols.Rounded.Percent, themeExt.yellowIconColor),
                        trailingContent = {
                            Counter(
                                defaultValue = config.cleanupPercentage.toLong(),
                                unit = "%",
                                rule = { it in 10..50 },
                            ) {
                                configManager.updateConfig("cleanupPercentage", it.toInt())
                            }
                        },
                    )
                }
            }
        }
    }
}
