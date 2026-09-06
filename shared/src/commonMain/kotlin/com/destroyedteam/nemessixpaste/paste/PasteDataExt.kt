package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.clear
import com.destroyedteam.nemessixpaste.paste.item.clearRenderingFiles
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider

fun PasteData.clear(userDataPathProvider: UserDataPathProvider) {
    (pasteAppearItem as? UrlPasteItem)?.clearRenderingFiles(
        pasteCoordinate = getPasteCoordinate(),
        userDataPathProvider = userDataPathProvider,
    )
    pasteAppearItem?.clear(
        userDataPathProvider = userDataPathProvider,
    )
    pasteCollection.clear(
        userDataPathProvider = userDataPathProvider,
    )
}
