package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.paste.DesktopPasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors.URL_FLAVOR
import com.destroyedteam.nemessixpaste.paste.PasteTransferable
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopFilesTypePlugin.Companion.FILE_LIST_ID
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin.Companion.HTML_ID
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.FileNameNormalizer
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.noOptionParent
import com.fleeksoft.ksoup.Ksoup
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.io.asSource
import kotlinx.io.buffered
import okio.Path.Companion.toOkioPath
import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.image.BufferedImage
import java.awt.image.MultiResolutionImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URI

class DesktopImageTypePlugin(
    private val appInfo: AppInfo,
    private val imageHandler: ImageHandler<BufferedImage>,
    private val platform: Platform,
    private val userDataPathProvider: UserDataPathProvider,
) : ImageTypePlugin {

    companion object {
        const val X_JAVA_IMAGE = "image/x-java-image"
        const val IMAGE_PNG = "image/png"
        const val IMAGE_JPEG = "image/jpeg"
        const val IMAGE_TIFF = "image/tiff"
        const val IMAGE = "image"
    }

    private val logger = KotlinLogging.logger {}

    private val fileUtils = getFileUtils()

    override fun getPasteType(): PasteType = PasteType.IMAGE_TYPE

    override fun getIdentifiers(): List<String> = listOf(X_JAVA_IMAGE, IMAGE_PNG, IMAGE_JPEG, IMAGE_TIFF, IMAGE)

    override fun createPrePasteItem(
        itemIndex: Int,
        identifier: String,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        createImagesPasteItem(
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
        // Legacy AWT images accompanying files are often file icons. A generation-pinned
        // native image from a distinct pasteboard item is not such an icon and must survive.
        val nativeSource = (pasteTransferable as? DesktopReadTransferable)?.transferable as? MacosNativeTransferable
        val frozenImage =
            (dataFlavor as? DesktopPasteDataFlavor)?.dataFlavor?.let { nativeSource?.isFrozenImage(it) } == true
        if (dataFlavorMap.keys.contains(FILE_LIST_ID) && !frozenImage) {
            return
        }

        var image: BufferedImage? = null
        var pngBytes: ByteArray? = null

        if (transferData is Image) {
            image = toBufferedImage(img = transferData)
        } else if (transferData is InputStream) {
            if ((dataFlavor as? DesktopPasteDataFlavor)?.dataFlavor?.isMimeTypeEqual(IMAGE_PNG) == true) {
                pngBytes = transferData.use { it.readBytes() }
                image = imageHandler.readImage(pngBytes.inputStream().asSource().buffered())
            } else {
                image = imageHandler.readImage(transferData.asSource().buffered())
            }
        }

        image?.let {
            var name =
                FileNameNormalizer.normalize(
                    tryGetImageName(dataFlavorMap, pasteTransferable)
                        ?: fileUtils.createRandomFileName(ext = "png"),
                )
            if (pngBytes != null && fileUtils.getImageExtFromFileName(name) != "png") name += ".png"
            val ext =
                fileUtils.getImageExtFromFileName(name) ?: run {
                    name += ".png"
                    "png"
                }
            val coordinate = PasteCoordinate(id = pasteId, appInstanceId = appInfo.appInstanceId)
            val requestedRelativePath =
                fileUtils.createPasteRelativePath(
                    pasteCoordinate = coordinate,
                    fileName = name,
                )
            val requestedPath =
                fileUtils.createPastePath(
                    requestedRelativePath,
                    isFile = true,
                    AppFileType.IMAGE,
                    userDataPathProvider,
                )
            // Browsers offer PNG and Java-image flavors for the same HTML image.
            // Each representation owns its file: otherwise a later write overwrites
            // the earlier one, and MultiImagesPlugin deletes the retained file while
            // discarding the alternate flavor. Collection is sequential per paste id.
            name = fileUtils.resolveNonConflictFileName(requestedPath.noOptionParent, name)
            val relativePath = fileUtils.createPasteRelativePath(coordinate, name)
            val imagePath = requestedPath.noOptionParent / name
            val written =
                if (pngBytes != null) {
                    imagePath.toFile().parentFile.mkdirs()
                    imagePath.toFile().writeBytes(pngBytes)
                    true
                } else {
                    imageHandler.writeImage(image, ext, imagePath)
                }
            if (written) {
                val fileTree = fileUtils.getFileInfoTree(imagePath)

                val update: (PasteItem) -> PasteItem = { pasteItem ->
                    createImagesPasteItem(
                        identifiers = pasteItem.identifiers,
                        relativePathList = listOf(relativePath),
                        fileInfoTreeMap = mapOf(name to fileTree),
                        extraInfo = pasteItem.extraInfo,
                    )
                }
                pasteCollector.updateCollectItem(itemIndex, this::class, update)
            } else {
                logger.warn { "Failed to write image for pasteId=$pasteId itemIndex=$itemIndex path=$imagePath" }
            }
        }
    }

    private fun tryGetImageName(
        dataFlavorMap: Map<String, List<PasteDataFlavor>>,
        pasteTransferable: PasteTransferable,
    ): String? {
        dataFlavorMap[HTML_ID]?.let {
            for (pasteDataFlavor in it) {
                val dataFlavor = (pasteDataFlavor as DesktopPasteDataFlavor).dataFlavor
                if (dataFlavor.representationClass == String::class.java) {
                    (pasteTransferable.getTransferData(pasteDataFlavor) as? String)?.let { imageHtml ->
                        return getImageNameFromHtml(imageHtml)
                    }
                }
            }
        }
        return null
    }

    private fun getImageNameFromHtml(imageHtml: String): String? {
        val doc = Ksoup.parse(imageHtml)

        val imgElement = doc.select("img").first() ?: return null

        val src = imgElement.attr("src")

        return getLastPathSegment(src)
    }

    private fun getLastPathSegment(urlString: String): String? {
        return runCatching {
            val uri = URI(urlString)
            val path = uri.path ?: return@runCatching null

            // Remove trailing slash from the path (if it exists)
            val normalizedPath = path.removeSuffix("/")

            // Handle empty path or root path
            if (normalizedPath.isEmpty() || normalizedPath == "/") {
                return@runCatching null
            }

            // Get the last path segment
            normalizedPath.substringAfterLast('/')
        }.getOrNull()
    }

    private fun toBufferedImage(img: Image): BufferedImage {
        val pixels =
            (img as? MultiResolutionImage)
                ?.resolutionVariants
                ?.filter { it.getWidth(null) > 0 && it.getHeight(null) > 0 }
                ?.maxByOrNull { it.getWidth(null).toLong() * it.getHeight(null) }
                ?: img
        if (pixels is BufferedImage) {
            return pixels
        }

        // Create a buffered image with transparency
        val bufferedImage =
            BufferedImage(
                pixels.getWidth(null),
                pixels.getHeight(null),
                BufferedImage.TYPE_INT_ARGB,
            )

        // Draw the image on to the buffered image
        val bGr = bufferedImage.createGraphics()
        bGr.drawImage(pixels, 0, 0, null)
        bGr.dispose()

        // Return the buffered image
        return bufferedImage
    }

    override suspend fun buildTransferable(
        pasteItem: PasteItem,
        mixedCategory: Boolean,
        map: MutableMap<PasteDataFlavor, Any>,
    ) {
        pasteItem as ImagesPasteItem
        val filePaths = pasteItem.getFilePaths(userDataPathProvider)
        val fileList: List<File> = filePaths.map { it.toFile() }

        if (fileList.size == 1) {
            if ((platform.isMacos() || platform.isLinux()) &&
                fileList[0].extension.equals("png", ignoreCase = true)
            ) {
                map[MacosNativeTransferable.PNG_FLAVOR.toPasteDataFlavor()] = fileList[0].inputStream()
            }
            runCatching {
                val start = System.currentTimeMillis()
                val image: BufferedImage? = imageHandler.readImage(fileList[0].toOkioPath())
                image?.let {
                    map[DataFlavor.imageFlavor.toPasteDataFlavor()] = it
                }
                val end = System.currentTimeMillis()
                logger.debug { "read image ${fileList[0].absolutePath} use time: ${end - start} ms" }
            }.onFailure { e ->
                logger.error(e) { "read image fail" }
            }
        }

        if (platform.isLinux()) {
            // Publish RFC 3986 percent-encoded file:/// URIs as a String flavor before
            // javaFileListFlavor so single and stacked multi-image items emit valid ASCII
            // URIs on X11/Wayland rather than OpenJDK's raw non-ASCII bytes.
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
                fileList.joinToString(separator = "\n") {
                    it.name
                },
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
