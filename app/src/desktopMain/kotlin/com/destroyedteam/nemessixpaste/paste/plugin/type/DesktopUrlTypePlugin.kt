package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors.URL_FLAVOR
import com.destroyedteam.nemessixpaste.paste.PasteTransferable
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.platform.Platform
import java.awt.datatransfer.DataFlavor
import java.net.MalformedURLException
import java.net.URL

class DesktopUrlTypePlugin(
    private val platform: Platform,
) : UrlTypePlugin {

    companion object {
        const val URL = "application/x-java-url"
    }

    override fun getPasteType(): PasteType = PasteType.URL_TYPE

    override fun getIdentifiers(): List<String> = listOf(URL)

    override fun createPrePasteItem(
        itemIndex: Int,
        identifier: String,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        createUrlPasteItem(
            identifiers = listOf(identifier),
            url = "",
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
        val urlString =
            when (transferData) {
                is String -> transferData
                is URL -> transferData.toString()
                else -> return
            }
        val update: (PasteItem) -> PasteItem = { pasteItem ->
            createUrlPasteItem(
                identifiers = pasteItem.identifiers,
                url = urlString,
                extraInfo = pasteItem.extraInfo,
            )
        }
        pasteCollector.updateCollectItem(itemIndex, this::class, update)
    }

    override fun collectError(
        error: Throwable,
        pasteId: Long,
        itemIndex: Int,
        pasteCollector: PasteCollector,
    ) {
        if (!platform.isWindows() || error !is MalformedURLException) {
            super.collectError(error, pasteId, itemIndex, pasteCollector)
        }
    }

    override suspend fun buildTransferable(
        pasteItem: PasteItem,
        mixedCategory: Boolean,
        map: MutableMap<PasteDataFlavor, Any>,
    ) {
        pasteItem as UrlPasteItem
        // Plain text fields (including many chat clients) do not accept Java URL data.
        // Preserve an explicit captured text flavor when one already exists.
        map.putIfAbsent(DataFlavor.stringFlavor.toPasteDataFlavor(), pasteItem.url)
        @Suppress("DEPRECATION")
        val nativeUrl = runCatching { URL(pasteItem.url) }.getOrNull()
        nativeUrl?.let { map[URL_FLAVOR.toPasteDataFlavor()] = it }
    }
}
