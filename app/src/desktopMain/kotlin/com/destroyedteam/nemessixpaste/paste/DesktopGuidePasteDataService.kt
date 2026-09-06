package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppLaunchState
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader

class DesktopGuidePasteDataService(
    appInfo: AppInfo,
    appLaunchState: AppLaunchState,
    copywriter: GlobalCopywriter,
    pasteDao: PasteDao,
    pasteItemReader: PasteItemReader,
    searchContentService: SearchContentService,
) : GuidePasteDataService(appInfo, appLaunchState, copywriter, pasteDao, pasteItemReader, searchContentService) {

    override val guideKey: String = "desktop_guide_"
}
