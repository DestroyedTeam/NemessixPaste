package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Archive
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.composables.icons.materialsymbols.rounded.Link
import com.composables.icons.materialsymbols.rounded.Music_note
import com.composables.icons.materialsymbols.rounded.Skip_next
import com.composables.icons.materialsymbols.rounded.Stacks
import com.composables.icons.materialsymbols.rounded.Title
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.Counter
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import org.koin.compose.koinInject

@Composable
fun PasteboardSettingsContentView(
    modifier: Modifier = Modifier,
    leadingContent: @Composable (() -> Unit)? = null,
    afterListeningContent: @Composable (() -> Unit)? = null,
    extContent: @Composable () -> Unit = {},
) {
    val configManager = koinInject<CommonConfigManager>()
    val pasteboardService = koinInject<PasteboardService>()
    val themeExt = LocalThemeExtState.current

    val config by configManager.config.collectAsState()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        leadingContent?.let { content ->
            item { content() }
        }
        item {
            SettingSectionCard {
                SettingListSwitchItem(
                    title = "pasteboard_listening",
                    icon = IconData(MaterialSymbols.Rounded.Content_paste, themeExt.blueIconColor),
                    checked = config.enablePasteboardListening,
                ) {
                    pasteboardService.toggle()
                }
                afterListeningContent?.let { content ->
                    SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                    content()
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListSwitchItem(
                    title = "paste_primary_type_only",
                    icon = IconData(MaterialSymbols.Rounded.Stacks, themeExt.amberIconColor),
                    checked = config.pastePrimaryTypeOnly,
                ) { newPastePrimaryTypeOnly ->
                    configManager.updateConfig(
                        "pastePrimaryTypeOnly",
                        newPastePrimaryTypeOnly,
                    )
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListSwitchItem(
                    title = "skip_pre_launch_pasteboard_content",
                    icon = IconData(MaterialSymbols.Rounded.Skip_next, themeExt.purpleIconColor),
                    checked = config.enableSkipPreLaunchPasteboardContent,
                ) { newEnableSkipPreLaunchPasteboardContent ->
                    configManager.updateConfig(
                        "enableSkipPreLaunchPasteboardContent",
                        newEnableSkipPreLaunchPasteboardContent,
                    )
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListSwitchItem(
                    title = "sound_effect",
                    icon = IconData(MaterialSymbols.Rounded.Music_note, themeExt.redIconColor),
                    checked = config.enableSoundEffect,
                ) { enableSoundEffect ->
                    configManager.updateConfig(
                        "enableSoundEffect",
                        enableSoundEffect,
                    )
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListSwitchItem(
                    title = "url_preview",
                    subtitle = "url_preview_desc",
                    icon = IconData(MaterialSymbols.Rounded.Link, themeExt.indigoIconColor),
                    checked = config.enableUrlPreview,
                ) { enableUrlPreview ->
                    configManager.updateConfig(
                        "enableUrlPreview",
                        enableUrlPreview,
                    )
                }
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "max_back_up_file_size",
                    icon = IconData(MaterialSymbols.Rounded.Archive, themeExt.greenIconColor),
                    trailingContent = {
                        Counter(defaultValue = config.maxBackupFileSize, unit = "MB", rule = {
                            it >= 0
                        }) { currentMaxStorage ->
                            configManager.updateConfig("maxBackupFileSize", currentMaxStorage)
                        }
                    },
                )
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                SettingListItem(
                    title = "max_non_file_paste_size",
                    subtitle = "max_non_file_paste_size_desc",
                    icon = IconData(MaterialSymbols.Rounded.Title, themeExt.cyanIconColor),
                    trailingContent = {
                        Counter(defaultValue = config.maxNonFilePasteSize, unit = "MB", rule = {
                            it in 1..64
                        }) { currentMaxNonFilePasteSize ->
                            configManager.updateConfig("maxNonFilePasteSize", currentMaxNonFilePasteSize)
                        }
                    },
                )
                extContent()
            }
        }
    }
}
