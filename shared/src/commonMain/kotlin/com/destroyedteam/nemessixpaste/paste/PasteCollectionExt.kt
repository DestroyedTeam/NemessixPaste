package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.bindItem
import com.destroyedteam.nemessixpaste.paste.item.clear
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider

fun PasteCollection.clear(
    clearResource: Boolean = true,
    userDataPathProvider: UserDataPathProvider,
) {
    pasteItems.forEach {
        it.clear(clearResource, userDataPathProvider)
    }
}

fun PasteCollection.bindItems(
    pasteCoordinate: PasteCoordinate,
    syncToDownload: Boolean = false,
): PasteCollection =
    PasteCollection(
        pasteItems.map {
            it.bindItem(pasteCoordinate, syncToDownload)
        },
    )
