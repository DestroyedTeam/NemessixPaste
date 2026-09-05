package com.destroyedteam.nemessixpaste.rendering

import com.destroyedteam.nemessixpaste.paste.PasteData

interface RenderingService<T> {

    suspend fun render(pasteData: PasteData)

    fun start()

    fun stop()

    fun restart() {
        stop()
        start()
    }
}
