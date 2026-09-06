package com.destroyedteam.nemessixpaste.paste

interface PasteImportParamFactory<T> {

    fun createPasteImportParam(importPath: T): PasteImportParam
}
