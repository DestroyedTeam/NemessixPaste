package com.destroyedteam.nemessixpaste.ui.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tinyRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xLarge

@Composable
fun SyncScope.NearbyDeviceDetailContentView() {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(AppUIColors.appBackground)
                .clip(tinyRoundedCornerShape),
        verticalArrangement = Arrangement.spacedBy(xLarge),
    ) {
        NearbyDeviceDetailHeaderView()
        NearbyDeviceInfoSection()
    }
}
