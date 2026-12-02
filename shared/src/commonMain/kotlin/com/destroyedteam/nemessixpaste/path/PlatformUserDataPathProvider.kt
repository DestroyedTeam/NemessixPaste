package com.destroyedteam.nemessixpaste.path

import okio.Path

interface PlatformUserDataPathProvider {

    companion object {
        /** Default data-directory name for the NemessixPaste product identity. */
        const val USER_DATA_DIR_NAME = ".nemessixpaste"
    }

    fun getUserDefaultStoragePath(): Path
}
