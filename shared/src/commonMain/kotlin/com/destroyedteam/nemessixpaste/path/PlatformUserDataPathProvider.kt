package com.destroyedteam.nemessixpaste.path

import okio.Path

interface PlatformUserDataPathProvider {

    companion object {
        /** Default data-directory name for the NemessixPaste product identity. */
        const val USER_DATA_DIR_NAME = ".nemessixpaste"

        /** Previous upstream directory name, read only by the desktop migration path. */
        const val LEGACY_UPSTREAM_DIR_NAME = ".crosspaste"
    }

    fun getUserDefaultStoragePath(): Path
}
