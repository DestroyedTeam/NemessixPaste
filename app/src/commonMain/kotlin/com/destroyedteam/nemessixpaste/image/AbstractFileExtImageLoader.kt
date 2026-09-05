package com.destroyedteam.nemessixpaste.image

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.utils.ConcurrentLoader
import com.destroyedteam.nemessixpaste.utils.StripedMutex
import com.destroyedteam.nemessixpaste.utils.extension
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path

abstract class AbstractFileExtImageLoader(
    private val userDataPathProvider: UserDataPathProvider,
) : ConcurrentLoader<Path, Path>,
    FileExtImageLoader {

    private val logger = KotlinLogging.logger {}

    private val fileUtils = getFileUtils()

    override val mutex = StripedMutex()

    override fun resolve(
        key: String,
        value: Path,
    ): Path = userDataPathProvider.resolve("$key.png", AppFileType.FILE_EXT_ICON)

    override fun exist(result: Path): Boolean = fileUtils.existFile(result)

    override fun loggerWarning(
        value: Path,
        e: Throwable,
    ) {
        logger.warn { "Failed to load icon for file extension: $value" }
    }

    override fun convertToKey(value: Path): String = value.extension
}
