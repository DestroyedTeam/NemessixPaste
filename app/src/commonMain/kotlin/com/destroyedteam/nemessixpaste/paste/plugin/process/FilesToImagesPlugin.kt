package com.destroyedteam.nemessixpaste.paste.plugin.process

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.clear
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.utils.extension
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.isDirectory

class FilesToImagesPlugin(
    private val userDataPathProvider: UserDataPathProvider,
) : PasteProcessPlugin {

    private val fileUtils = getFileUtils()

    private val fileBasePath = userDataPathProvider.resolve(appFileType = AppFileType.FILE)
    private val imageBasePath = userDataPathProvider.resolve(appFileType = AppFileType.IMAGE)

    override fun process(
        pasteCoordinate: PasteCoordinate,
        pasteItems: List<PasteItem>,
        source: String?,
    ): List<PasteItem> =
        pasteItems.map { pasteAppearItem ->
            if (pasteAppearItem is FilesPasteItem) {
                val paths = pasteAppearItem.getFilePaths(userDataPathProvider)
                if (paths.isNotEmpty() &&
                    paths.all { !it.isDirectory && fileUtils.canPreviewImage(it.extension) }
                ) {
                    val basePath = pasteAppearItem.basePath
                    if (basePath == null) {
                        pasteAppearItem.relativePathList.map {
                            val srcPath =
                                userDataPathProvider.resolve(
                                    fileBasePath,
                                    it,
                                    autoCreate = false,
                                    isFile = true,
                                )
                            val destPath =
                                userDataPathProvider.resolve(
                                    imageBasePath,
                                    it,
                                    autoCreate = true,
                                    isFile = true,
                                )
                            if (fileUtils.moveFile(srcPath, destPath).isFailure) {
                                throw IllegalStateException("Failed to move file from $srcPath to $destPath")
                            }
                        }
                    }
                    val identifiers = pasteAppearItem.identifiers
                    val relativePathList = pasteAppearItem.relativePathList
                    val fileInfoTreeMap = pasteAppearItem.fileInfoTreeMap
                    pasteAppearItem.clear(
                        clearResource = false,
                        userDataPathProvider = userDataPathProvider,
                    )
                    createImagesPasteItem(
                        identifiers = identifiers,
                        basePath = basePath,
                        relativePathList = relativePathList,
                        fileInfoTreeMap = fileInfoTreeMap,
                        extraInfo = pasteAppearItem.extraInfo,
                    )
                } else {
                    pasteAppearItem
                }
            } else {
                pasteAppearItem
            }
        }
}
