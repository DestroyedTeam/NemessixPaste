package com.destroyedteam.nemessixpaste.image

import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.utils.Loader
import okio.Path

interface VideoThumbnailLoader : Loader<PasteFileCoordinate, Path> {

    fun getThumbnailPath(pasteFileCoordinate: PasteFileCoordinate): Path
}
