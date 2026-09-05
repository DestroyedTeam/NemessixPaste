package com.destroyedteam.nemessixpaste.ui

import androidx.compose.runtime.Composable
import com.destroyedteam.nemessixpaste.ui.management.LocalManagementTarget
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategory
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategoryDetail

/** Compatibility entry; never mount the retired standalone About layout. */
@Composable
fun AboutContentView() {
    SettingsCategoryDetail(LocalManagementTarget.current, SettingsCategory.ABOUT_UPDATE)
}
