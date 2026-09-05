package com.destroyedteam.nemessixpaste.dto.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import kotlinx.serialization.Serializable

@Serializable
data class SyncPasteCollection(
    val pasteItems: List<PasteItem>,
)
