package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.FilesIndex
import com.destroyedteam.nemessixpaste.presist.buildFilesIndex
import com.destroyedteam.nemessixpaste.sync.FilePullService

interface CacheManager {

    val pasteDao: PasteDao

    val userDataPathProvider: UserDataPathProvider

    suspend fun getFilesIndex(id: Long): FilesIndex?

    fun loadKey(id: Long): FilesIndex? =
        pasteDao.getLoadedPasteDataBlock(id)?.let { pasteData ->
            buildFilesIndex(pasteData, userDataPathProvider, FilePullService.CHUNK_SIZE)
        }
}
