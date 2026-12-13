package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors.URL_FLAVOR
import com.destroyedteam.nemessixpaste.paste.PasteTransferable
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.isBlockedWindowsNetworkPath
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.utils.FileNameNormalizer
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.noOptionParent
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path.Companion.toOkioPath
import java.awt.datatransfer.DataFlavor
import java.io.ByteArrayInputStream
import java.io.File

class DesktopFilesTypePlugin(
    private val appInfo: AppInfo,
    private val configManager: CommonConfigManager,
    private val platform: Platform,
    private val userDataPathProvider: UserDataPathProvider,
) : FilesTypePlugin {

    companion object {

        const val FILE_LIST_ID = "application/x-java-file-list"
    }

    private val logger = KotlinLogging.logger {}

    private val fileUtils = getFileUtils()

    override fun getPasteType(): PasteType = PasteType.FILE_TYPE

    override fun getIdentifiers(): List<String> = listOf(FILE_LIST_ID)

    override fun createPrePasteItem(
        itemIndex: Int,
        identifier: String,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        createFilesPasteItem(
            identifiers = listOf(identifier),
            relativePathList = listOf(),
            fileInfoTreeMap = mapOf(),
        ).let {
            pasteCollector.preCollectItem(itemIndex, this::class, it)
        }
    }

    override suspend fun doLoadRepresentation(
        transferData: Any,
        pasteId: Long,
        itemIndex: Int,
        identity: String,
        dataFlavor: PasteDataFlavor,
        dataFlavorMap: Map<String, List<PasteDataFlavor>>,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        if (transferData is List<*>) {
            val rawFiles = transferData.filterIsInstance<File>()
            val files = rawFiles.filterNot { isBlockedWindowsNetworkPath(it.path) }
            val blockedCount = rawFiles.size - files.size
            if (blockedCount > 0) {
                logger.warn {
                    "Skipping $blockedCount blocked Windows network/UNC file path(s) in DesktopFilesTypePlugin"
                }
            }

            if (files.isEmpty()) {
                return
            }

            val paths = files.map { it.toOkioPath(normalize = true) }

            val parentPath = paths[0].noOptionParent

            val fileInfoTrees = mutableMapOf<String, FileInfoTree>()
            val relativePathList = mutableListOf<String>()

            val maxBackupFileSize =
                fileUtils.bytesSize(
                    configManager.getCurrentConfig().maxBackupFileSize,
                )

            val sumFileSize =
                fileUtils.calculateTotalSizeWithLimit(
                    paths,
                    maxBackupFileSize,
                )

            val copySizeExceeding = maxBackupFileSize < sumFileSize

            val copyFromNemessixPaste =
                files.any {
                    it.startsWith(userDataPathProvider.getUserDataPath().toFile())
                }

            // If the file size exceeds the limit
            // or the file is copied from the cross-paste directory
            // the file will not be copied
            // Instead, record the file path
            val useRefCopyFiles = copySizeExceeding || copyFromNemessixPaste

            for (path in paths) {
                val originFileName = path.name
                val fileName = FileNameNormalizer.normalize(originFileName)

                if (useRefCopyFiles) {
                    relativePathList.add(originFileName)
                    fileInfoTrees[originFileName] = fileUtils.getFileInfoTree(path)
                } else {
                    val relativePath =
                        fileUtils.createPasteRelativePath(
                            pasteCoordinate =
                                PasteCoordinate(
                                    id = pasteId,
                                    appInstanceId = appInfo.appInstanceId,
                                ),
                            fileName = fileName,
                        )
                    relativePathList.add(relativePath)
                    val filePath =
                        fileUtils.createPastePath(
                            relativePath,
                            isFile = true,
                            AppFileType.FILE,
                            userDataPathProvider,
                        )
                    if (fileUtils.copyPath(path, filePath).isSuccess) {
                        fileInfoTrees[fileName] = fileUtils.getFileInfoTree(filePath)
                    } else {
                        throw IllegalStateException("Failed to copy file")
                    }
                }
            }

            val update: (PasteItem) -> PasteItem = { pasteItem ->
                createFilesPasteItem(
                    identifiers = pasteItem.identifiers,
                    basePath = if (useRefCopyFiles) parentPath.toString() else null,
                    relativePathList = relativePathList,
                    fileInfoTreeMap = fileInfoTrees,
                    extraInfo = pasteItem.extraInfo,
                )
            }
            pasteCollector.updateCollectItem(itemIndex, this::class, update)
        }
    }

    override suspend fun buildTransferable(
        pasteItem: PasteItem,
        mixedCategory: Boolean,
        map: MutableMap<PasteDataFlavor, Any>,
    ) {
        pasteItem as FilesPasteItem
        val fileList: List<File> = pasteItem.getFilePaths(userDataPathProvider).map { it.toFile() }
        if (platform.isLinux()) {
            // Publish RFC 3986 percent-encoded file:/// URIs as a String flavor before
            // javaFileListFlavor: OpenJDK's X11 DataTransferer rejects InputStream for
            // text/uri-list but accepts String and emits exact ASCII-encoded UTF-8 URIs.
            val uriList =
                fileList.joinToString(separator = "\r\n", postfix = "\r\n") {
                    it.toPath().toUri().toASCIIString()
                }
            map[PasteDataFlavors.URI_LIST_STRING_FLAVOR.toPasteDataFlavor()] = uriList
        }
        map[DataFlavor.javaFileListFlavor.toPasteDataFlavor()] = fileList
        if (mixedCategory) {
            if (!platform.isLinux()) {
                map[PasteDataFlavors.URI_LIST_FLAVOR.toPasteDataFlavor()] =
                    ByteArrayInputStream(
                        fileList
                            .joinToString(separator = "\r\n", postfix = "\r\n") {
                                it.toPath().toUri().toASCIIString()
                            }.encodeToByteArray(),
                    )
            }
            map.putIfAbsent(
                DataFlavor.stringFlavor.toPasteDataFlavor(),
                fileList.joinToString(separator = "\n") { it.name },
            )

            if (fileList.size == 1) {
                map.putIfAbsent(URL_FLAVOR.toPasteDataFlavor(), fileList[0].toURI().toURL())
            }
        }

        if (platform.isLinux()) {
            val content =
                fileList.joinToString(
                    separator = "\n",
                    prefix = "copy\n",
                ) { it.toPath().toUri().toASCIIString() }
            val inputStream = ByteArrayInputStream(content.encodeToByteArray())
            map[PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR.toPasteDataFlavor()] = inputStream
        }
    }
}
