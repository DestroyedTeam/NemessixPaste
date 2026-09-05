package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import io.github.oshai.kotlinlogging.KotlinLogging

abstract class CurrentPaste {

    protected val logger = KotlinLogging.logger {}

    abstract val pasteDao: PasteDao

    abstract suspend fun setPasteId(
        id: Long,
        updateCreateTime: Boolean = false,
    )

    /** Synchronously publishes the logical clipboard owner alongside the system clipboard write. */
    abstract fun publishPasteId(id: Long)

    abstract fun getPasteId(): Long?

    suspend fun getCurrentPaste(): PasteData? =
        getPasteId()?.let { id ->
            logger.debug { "Getting current paste with id $id" }
            pasteDao.getNoDeletePasteData(id)
        }
}
