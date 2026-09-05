package com.destroyedteam.nemessixpaste.paste

interface PasteDataFlavor

interface PasteTransferable {

    fun getTransferData(pasteDataFlavor: PasteDataFlavor): Any
}
