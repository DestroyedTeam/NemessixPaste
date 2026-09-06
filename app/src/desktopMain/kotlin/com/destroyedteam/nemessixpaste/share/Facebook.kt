package com.destroyedteam.nemessixpaste.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.composables.icons.fontawesome.FontAwesome
import com.composables.icons.fontawesome.brands.Facebook
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.huge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.mediumRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import kotlin.time.Duration.Companion.milliseconds

class Facebook(
    private val notificationManager: NotificationManager,
    private val pasteboardService: PasteboardService,
    private val uiSupport: UISupport,
) : AppSharePlatform {
    override val platformName: String = "Facebook"

    @Composable
    override fun ButtonPlatform() {
        Box(
            modifier =
                Modifier
                    .size(huge)
                    .background(
                        Color(0xFFE7F3FF),
                        mediumRoundedCornerShape,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = FontAwesome.Brands.Facebook,
                contentDescription = "facebook",
                modifier = Modifier.size(xxLarge),
                tint = Color(0xFF1877F2),
            )
        }
    }

    override suspend fun action(appShareService: AppShareService) {
        pasteboardService.tryWritePasteboard(
            pasteItem = createTextPasteItem(text = appShareService.getShareText()),
            localOnly = true,
        )
        val appUrl = appShareService.getShareUrl()
        val encodedUrl =
            withContext(ioDispatcher) {
                URLEncoder.encode(appUrl, "UTF-8")
            }
        val facebookUrl = "https://www.facebook.com/sharer/sharer.php?u=$encodedUrl"
        notificationManager.sendNotification(
            title = { it.getText("copy_successful") },
            messageType = MessageType.Success,
        )
        delay(2000.milliseconds)
        uiSupport.openUrlInBrowser(facebookUrl)
    }
}
