package com.destroyedteam.nemessixpaste.db.paste

import com.destroyedteam.nemessixpaste.paste.PasteTag
import kotlinx.coroutines.flow.Flow

interface QueryPasteTag {

    fun getAllTagsFlow(): Flow<List<PasteTag>>
}
