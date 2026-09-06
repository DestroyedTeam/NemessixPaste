package com.destroyedteam.nemessixpaste.paste

import okio.BufferedSource

abstract class PasteImportParam {

    abstract fun importBufferedSource(): BufferedSource?
}
