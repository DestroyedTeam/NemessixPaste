package com.destroyedteam.nemessixpaste.paste.item

interface PasteUrl {
    val url: String

    fun getTitle(): String?
}
