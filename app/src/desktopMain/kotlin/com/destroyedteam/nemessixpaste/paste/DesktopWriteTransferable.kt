package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable

class DesktopWriteTransferableBuilder {

    private val map: MutableMap<PasteDataFlavor, Any> = LinkedHashMap()

    fun isEmpty(): Boolean = map.isEmpty()

    suspend fun add(
        pasteTypePlugin: PasteTypePlugin,
        pasteItem: PasteItem,
        mixedCategory: Boolean,
    ): DesktopWriteTransferableBuilder {
        pasteTypePlugin.buildTransferable(pasteItem, mixedCategory, map)
        return this
    }

    fun add(
        pasteDataFlavor: PasteDataFlavor,
        value: Any,
    ): DesktopWriteTransferableBuilder {
        map[pasteDataFlavor] = value
        return this
    }

    fun build(): DesktopWriteTransferable =
        DesktopWriteTransferable(
            map
                .mapKeys {
                    (it.key as DesktopPasteDataFlavor).dataFlavor
                }.toMap(LinkedHashMap()),
        )
}

class DesktopWriteTransferable(
    private val map: LinkedHashMap<DataFlavor, Any>,
) : PasteTransferable,
    Transferable {

    private val privateDataProviders = LinkedHashMap<DataFlavor, () -> Any>()

    private var dataFlavors = map.keys.toTypedArray()

    /**
     * Adds process-private transfer data before this object is published to the system clipboard.
     *
     * Windows uses this to put an unguessable ownership nonce in the same AWT clipboard
     * transaction as the user-visible payload. Keeping the same Transferable instance also keeps
     * [AbstractPasteboardService.ownerTransferable] self-write detection intact.
     */
    internal fun putPrivateTransferData(
        dataFlavor: DataFlavor,
        valueProvider: () -> Any,
    ) {
        privateDataProviders[dataFlavor] = valueProvider
        dataFlavors = (map.keys + privateDataProviders.keys).toTypedArray()
    }

    override fun getTransferDataFlavors(): Array<DataFlavor> = dataFlavors

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean =
        map.containsKey(flavor) || privateDataProviders.containsKey(flavor)

    override fun getTransferData(flavor: DataFlavor?): Any =
        privateDataProviders[flavor]?.invoke() ?: map[flavor] ?: NoneTransferData

    override fun getTransferData(pasteDataFlavor: PasteDataFlavor): Any {
        pasteDataFlavor as DesktopPasteDataFlavor
        return map[pasteDataFlavor.dataFlavor] ?: NoneTransferData
    }
}
