package com.destroyedteam.nemessixpaste.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.huge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.mediumRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge

class Clipboard(
    private val notificationManager: NotificationManager,
    private val pasteboardService: PasteboardService,
) : AppSharePlatform {
    override val platformName: String = "Clipboard"

    @Composable
    override fun ButtonPlatform() {
        Box(
            modifier =
                Modifier
                    .size(huge)
                    .background(
                        Color(0xFFF1F3F4),
                        mediumRoundedCornerShape,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Content_paste,
                contentDescription = "clipboard",
                modifier = Modifier.size(xxLarge),
                tint = Color(0xFF5F6368),
            )
        }
    }

    override suspend fun action(appShareService: AppShareService) {
        pasteboardService.tryWritePasteboard(
            pasteItem = createTextPasteItem(text = appShareService.getShareText()),
            localOnly = true,
        )
        notificationManager.sendNotification(
            title = { it.getText("copy_successful") },
            messageType = MessageType.Success,
        )
    }
}
