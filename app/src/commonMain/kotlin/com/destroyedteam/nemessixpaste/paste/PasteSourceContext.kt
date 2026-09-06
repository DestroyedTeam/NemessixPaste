package com.destroyedteam.nemessixpaste.paste

data class PasteSourceContext(
    val source: String?,
    val remote: Boolean,
    val dragAndDrop: Boolean = false,
    val targetAppInstanceIds: Set<String>? = null,
)
