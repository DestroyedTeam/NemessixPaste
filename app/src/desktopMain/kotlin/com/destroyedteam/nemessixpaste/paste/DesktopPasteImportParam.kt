package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.utils.getFileUtils
import okio.BufferedSource
import okio.Path
import okio.buffer

class DesktopPasteImportParam(
    private val importPath: Path,
) : PasteImportParam() {

    private val fileUtils = getFileUtils()

    override fun importBufferedSource(): BufferedSource? = fileUtils.fileSystem.source(importPath).buffer()
}
