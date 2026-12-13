package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Dock
import com.composables.icons.materialsymbols.rounded.Height
import com.destroyedteam.nemessixpaste.app.DesktopAppSize
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.MAX_SEARCH_WINDOW_HEIGHT
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.MIN_SEARCH_WINDOW_HEIGHT
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

@Composable
fun AppearanceSettingsContentView(modifier: Modifier = Modifier) {
    val appSize = koinInject<DesktopAppSize>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val configManager = koinInject<DesktopConfigManager>()
    val platform = koinInject<Platform>()
    val themeExt = LocalThemeExtState.current

    val config by configManager.config.collectAsState()

    // Incremented on every slider movement; drives the show + auto-hide of the
    // live search window preview
    var previewTick by remember { mutableIntStateOf(0) }

    fun hideSearchWindowPreview() {
        appWindowManager.hideSearchWindowPreview()
    }

    // Auto-hide the preview window 3s after the last slider movement
    LaunchedEffect(previewTick) {
        if (previewTick > 0) {
            delay(3.seconds)
            hideSearchWindowPreview()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Leaving the page dismisses the preview and any un-persisted height
            hideSearchWindowPreview()
            appSize.clearSearchWindowHeightPreview()
            appWindowManager.refreshSearchWindowState()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = rememberSettingsLazyListState(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            SettingSectionCard {
                ThemeSettingItem()
                SettingsDivider(modifier = Modifier.padding(start = xxxxLarge))
                FontSettingItemView()
            }
        }

        item {
            SectionHeader("search_window", topPadding = medium)
        }

        item {
            SettingSectionCard {
                val clampedHeight =
                    config.searchWindowHeight.coerceIn(
                        MIN_SEARCH_WINDOW_HEIGHT,
                        MAX_SEARCH_WINDOW_HEIGHT,
                    )
                var sliderHeight by remember(clampedHeight) { mutableFloatStateOf(clampedHeight.toFloat()) }

                SettingListItem(
                    title = "search_window_height",
                    icon = IconData(MaterialSymbols.Rounded.Height, themeExt.blueIconColor),
                    trailingContent = {
                        SearchWindowHeightSlider(
                            value = sliderHeight,
                            onValueChange = { newHeight ->
                                sliderHeight = newHeight
                                appSize.previewSearchWindowHeight(newHeight.roundToInt())
                                appWindowManager.showSearchWindowPreview()
                                previewTick++
                            },
                            onValueChangeFinished = {
                                configManager.updateConfig("searchWindowHeight", sliderHeight.roundToInt())
                            },
                        )
                    },
                )
            }
        }

        if (platform.isMacos()) {
            item {
                SectionHeader("dock", topPadding = medium)
            }

            item {
                SettingSectionCard {
                    SettingListSwitchItem(
                        title = "show_dock_icon",
                        subtitle = "show_dock_icon_description",
                        icon = IconData(MaterialSymbols.Rounded.Dock, themeExt.cyanIconColor),
                        checked = config.showDockIcon,
                        onCheckedChange = { showDockIcon ->
                            configManager.updateConfig("showDockIcon", showDockIcon)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SearchWindowHeightSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Measure the number first, including the user's font scale. The track gets the remainder.
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = MIN_SEARCH_WINDOW_HEIGHT.toFloat()..MAX_SEARCH_WINDOW_HEIGHT.toFloat(),
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(tiny))
        Text(
            text = value.roundToInt().toString(),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.widthIn(min = xxLarge).width(IntrinsicSize.Max),
        )
    }
}
