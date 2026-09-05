package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Desktop_windows
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import org.koin.compose.koinInject

@Composable
fun WindowsPasteboardSettingsContentView() {
    val configManager = koinInject<DesktopConfigManager>()
    val themeExt = LocalThemeExtState.current

    val config by configManager.config.collectAsState()

    HorizontalDivider(modifier = Modifier.padding(start = xxxxLarge))

    SettingListSwitchItem(
        title = "legacy_software_compatibility",
        icon = IconData(MaterialSymbols.Rounded.Desktop_windows, themeExt.indigoIconColor),
        checked = config.legacySoftwareCompatibility,
    ) { newLegacySoftwareCompatibility ->
        configManager.updateConfig(
            "legacySoftwareCompatibility",
            newLegacySoftwareCompatibility,
        )
    }
}
