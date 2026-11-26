package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Arrow_left_alt
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.base.PasteIconButton
import com.destroyedteam.nemessixpaste.ui.base.PasteTooltipAreaView
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxLarge
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.contrastAwareAlpha
import org.koin.compose.koinInject

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun ToStartView(toStartAction: () -> Unit) {
    val copywriter = koinInject<GlobalCopywriter>()
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(end = xxLarge, bottom = xxLarge),
        verticalAlignment = Alignment.Bottom,
    ) {
        var transparency by remember { mutableStateOf(0.75f) }

        Spacer(modifier = Modifier.weight(1f))

        PasteTooltipAreaView(
            text = copywriter.getText("scroll_to_top"),
            delayMillis = 1000,
        ) {
            PasteIconButton(
                size = xxxLarge,
                onClick = {
                    toStartAction()
                },
                modifier =
                    Modifier
                        .background(
                            contrastAwareAlpha(
                                AppUIColors.searchChromeBackground,
                                transparency,
                                LocalSystemContrast.current,
                            ),
                            CircleShape,
                        ).onPointerEvent(
                            eventType = PointerEventType.Enter,
                            onEvent = {
                                transparency = 1.0f
                            },
                        ).onPointerEvent(
                            eventType = PointerEventType.Exit,
                            onEvent = {
                                transparency = 0.75f
                            },
                        ),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Arrow_left_alt,
                    contentDescription = "To Start",
                    modifier =
                        Modifier
                            .size(xLarge),
                    // Keep the glyph at full token contrast; only the circular surface softens
                    // while idle so the affordance remains visible in both themes.
                    tint = AppUIColors.searchPrimary,
                )
            }
        }
    }
}
