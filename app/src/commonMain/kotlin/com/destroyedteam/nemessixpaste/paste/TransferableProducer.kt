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

    /**
     * Target-aware projection using the foreground application name to apply conflict-free
     * P1-P6 Paste Profiles (e.g., avoiding single-image bitmap + CF_HDROP double-upload in
     * Discord/Slack/Chrome, or projecting macOS flat-RTFD to RTF `\pict` for WPS/Word/Windows).
     */
    suspend fun produceForTarget(
        pasteData: PasteData,
        localOnly: Boolean,
        primary: Boolean,
        targetAppName: String?,
        windowTitle: String? = null,
    ): PasteTransferable? = produce(pasteData, localOnly, primary)
}
