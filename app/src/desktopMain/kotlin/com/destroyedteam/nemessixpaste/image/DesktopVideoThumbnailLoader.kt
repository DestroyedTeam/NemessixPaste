package com.destroyedteam.nemessixpaste.image

import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.windows.IconSize
import com.destroyedteam.nemessixpaste.platform.windows.JIconExtract
import com.destroyedteam.nemessixpaste.utils.LoggerExtension.logExecutionTime
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path
import javax.imageio.ImageIO

class DesktopVideoThumbnailLoader(
    private val platform: Platform,
    userDataPathProvider: UserDataPathProvider,
) : AbstractVideoThumbnailLoader(userDataPathProvider) {

    override val logger = KotlinLogging.logger {}

    override val thumbnailSize = 200

    override suspend fun save(
        key: String,
        value: PasteFileCoordinate,
        result: Path,
    ) {
        when {
            platform.isMacos() -> {
                logExecutionTime(logger, "Create video thumbnail by mac api for file: ${value.filePath}") {
                    MacAppUtils.createVideoThumbnail(
                        value.filePath.toString(),
                        result.toString(),
                    )
                }
            }
            platform.isWindows() -> {
                logExecutionTime(logger, "Create video thumbnail by windows api for file: ${value.filePath}") {
                    val image =
                        JIconExtract.getThumbnailForFile(
                            value.filePath.toString(),
                            IconSize(thumbnailSize, thumbnailSize),
                        ) ?: return@logExecutionTime
                    ImageIO.write(image, "PNG", result.toNioPath().toFile())
                }
            }
            else -> {
                logger.debug {
                    "Video thumbnail generation not supported on ${platform.name}; falling back to file icon for: ${value.filePath}"
                }
            }
        }
    }
}
