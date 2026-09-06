package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import com.destroyedteam.nemessixpaste.app.generated.resources.application_icon
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject

@Composable
actual fun NemessixPasteLogoView(
    size: Dp,
    color: Color,
    modifier: Modifier,
    enableDebugToggle: Boolean,
) {
    val configManager = koinInject<DesktopConfigManager>()

    val config by configManager.config.collectAsState()

    // Tap state management
    var tapCount by remember { mutableStateOf(0) }
    var firstTapTime by remember { mutableLongStateOf(0L) }

    Box(
        modifier =
            modifier
                .size(size)
                .then(
                    if (enableDebugToggle) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null, // Hidden feature, no ripple effect
                        ) {
                            val currentTime = getDateUtils().nowEpochMilliseconds()
                            // Check if the 5-second window has expired
                            if (currentTime - firstTapTime > 5000) {
                                tapCount = 1
                                firstTapTime = currentTime
                            } else {
                                tapCount++
                            }

                            if (tapCount >= 5) {
                                configManager.updateConfig("enableDebugMode", !config.enableDebugMode)
                                // Reset state after triggering
                                tapCount = 0
                                firstTapTime = 0L
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
    ) {
        Image(
            modifier = Modifier.fillMaxSize(),
            painter = painterResource(Res.drawable.application_icon),
            contentDescription = "NemessixPaste Logo",
        )
    }
}
