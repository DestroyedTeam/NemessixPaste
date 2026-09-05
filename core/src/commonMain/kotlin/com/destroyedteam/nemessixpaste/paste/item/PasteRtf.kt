package com.destroyedteam.nemessixpaste.paste.item

interface PasteRtf : PasteCoordinateBinder {

    val rtf: String

    fun getBackgroundColor(): Int
}
