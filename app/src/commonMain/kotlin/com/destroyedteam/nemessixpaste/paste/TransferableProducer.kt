package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteItem

interface TransferableProducer {

    suspend fun produce(
        pasteItem: PasteItem,
        localOnly: Boolean,
    ): PasteTransferable?

    suspend fun produce(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
    ): PasteTransferable?
}
