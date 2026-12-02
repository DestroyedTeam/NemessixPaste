package com.destroyedteam.nemessixpaste.paste.plugin.process

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.clear
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider

class MultiImagesPlugin(
    private val userDataPathProvider: UserDataPathProvider,
) : PasteProcessPlugin {

    override fun process(
        pasteCoordinate: PasteCoordinate,
        pasteItems: List<PasteItem>,
        source: String?,
    ): List<PasteItem> =
        if (pasteItems.size <= 1) {
            pasteItems
        } else {
            val allMemoryImages =
                pasteItems.map { it as ImagesPasteItem }.all {
                    it.identifiers.all { identifier -> identifier.startsWith("image") }
                }

            if (allMemoryImages) {
                // Prefer lossless native image/png representations over AWT's
                // re-encoded image/x-java-image copy (which can be larger while
                // stripping PNG metadata chunks).
                val losslessPngItems =
                    pasteItems.filter { item ->
                        item.identifiers.any { it.equals("image/png", ignoreCase = true) }
                    }
                val candidates = losslessPngItems.ifEmpty { pasteItems }
                val maxSizeImagePasteItem =
                    candidates.maxBy { it.size } as ImagesPasteItem

                pasteItems
                    .filter { it != maxSizeImagePasteItem }
                    .forEach {
                        it.clear(
                            clearResource = true,
                            userDataPathProvider = userDataPathProvider,
                        )
                    }

                listOf(maxSizeImagePasteItem)
            } else {
                val relativePathList =
                    pasteItems.map { it as ImagesPasteItem }.flatMap { it.relativePathList }
                val fileInfoMap =
                    pasteItems
                        .map { it as ImagesPasteItem }
                        .flatMap { it.fileInfoTreeMap.entries }
                        .associate { it.key to it.value }
                pasteItems.forEach {
                    it.clear(
                        clearResource = false,
                        userDataPathProvider = userDataPathProvider,
                    )
                }
                createImagesPasteItem(
                    identifiers = pasteItems.flatMap { it.identifiers },
                    relativePathList = relativePathList,
                    fileInfoTreeMap = fileInfoMap,
                ).let { listOf(it) }
            }
        }
}
