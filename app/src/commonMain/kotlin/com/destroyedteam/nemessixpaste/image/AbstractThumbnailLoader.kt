package com.destroyedteam.nemessixpaste.image

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.utils.ConcurrentLoader
import com.destroyedteam.nemessixpaste.utils.StripedMutex
import com.destroyedteam.nemessixpaste.utils.fileNameRemoveExtension
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.noOptionParent
import io.github.oshai.kotlinlogging.KLogger
import okio.Path

abstract class AbstractThumbnailLoader(
    private val userDataPathProvider: UserDataPathProvider,
) : ConcurrentLoader<PasteFileCoordinate, Path>,
    ThumbnailLoader {

    abstract val logger: KLogger

    protected val fileUtils = getFileUtils()

    override val mutex = StripedMutex()

    abstract val thumbnailSize: Int

    protected val basePath = userDataPathProvider.resolve(appFileType = AppFileType.IMAGE)

    override fun resolve(
        key: String,
        value: PasteFileCoordinate,
    ): Path = getThumbnailPath(value)

    override fun getThumbnailPath(pasteFileCoordinate: PasteFileCoordinate): Path {
        val relativePath =
            fileUtils.createPasteRelativePath(
                pasteFileCoordinate.toPasteCoordinate(),
                pasteFileCoordinate.filePath.name,
            )

        val thumbnailName = "thumbnail_${pasteFileCoordinate.filePath.fileNameRemoveExtension}.png"

        return userDataPathProvider
            .resolve(basePath, relativePath, autoCreate = true, isFile = true)
            .noOptionParent
            .resolve(thumbnailName)
    }

    override fun getOriginMetaPath(pasteFileCoordinate: PasteFileCoordinate): Path {
        val relativePath =
            fileUtils.createPasteRelativePath(
                pasteFileCoordinate.toPasteCoordinate(),
                pasteFileCoordinate.filePath.name,
            )

        val metaProperties = "meta_${pasteFileCoordinate.filePath.fileNameRemoveExtension}.properties"

        return userDataPathProvider
            .resolve(basePath, relativePath, autoCreate = false, isFile = true)
            .noOptionParent
            .resolve(metaProperties)
    }

    override fun convertToKey(value: PasteFileCoordinate): String = value.toString()

    override fun exist(result: Path): Boolean = fileUtils.existFile(result)

    override fun loggerWarning(
        value: PasteFileCoordinate,
        e: Throwable,
    ) {
        logger.warn { "Failed to create thumbnail for file: $value" }
    }
}
