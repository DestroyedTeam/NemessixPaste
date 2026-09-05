package com.destroyedteam.nemessixpaste.share

import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.ui.base.UISupport

class DesktopAppShareService(
    private val copywriter: GlobalCopywriter,
    notificationManager: NotificationManager,
    pasteboardService: PasteboardService,
    private val uiSupport: UISupport,
) : AppShareService {
    override val appSharePlatformList: List<AppSharePlatform> =
        listOf(
            X(uiSupport),
            Weibo(uiSupport),
            Facebook(notificationManager, pasteboardService, uiSupport),
            Reddit(uiSupport),
            LinkedIn(notificationManager, pasteboardService, uiSupport),
            Telegram(uiSupport),
            Mail(notificationManager, pasteboardService, uiSupport),
            Clipboard(notificationManager, pasteboardService),
        )
    override val shareContentKey: String = "share_content"

    override val shareTitleKey: String = "share_title"

    override fun getShareText(): String =
        "${copywriter.getText(shareContentKey)}\n${uiSupport.getNemessixPasteWebUrl("download")}"

    override fun getShareTitle(): String = copywriter.getText(shareTitleKey)

    override fun getShareContent(): String = copywriter.getText(shareContentKey)

    override fun getShareUrl(): String = uiSupport.getNemessixPasteWebUrl("download")
}
