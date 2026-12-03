package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.io.InputStream
import java.io.Reader

class DesktopWriteTransferableBuilder {

    private val map: MutableMap<PasteDataFlavor, Any> = LinkedHashMap()

    fun isEmpty(): Boolean = map.isEmpty()

    suspend fun add(
        pasteTypePlugin: PasteTypePlugin,
        pasteItem: PasteItem,
        mixedCategory: Boolean,
    ): DesktopWriteTransferableBuilder {
        val fileFlavor = DataFlavor.javaFileListFlavor.toPasteDataFlavor()
        val previousFiles = (map[fileFlavor] as? List<*>)?.filterIsInstance<File>().orEmpty()
        pasteTypePlugin.buildTransferable(pasteItem, mixedCategory, map)
        val currentFiles = (map[fileFlavor] as? List<*>)?.filterIsInstance<File>()
        if (currentFiles != null) {
            val files = (currentFiles + previousFiles).distinct()
            map[fileFlavor] = files
            val gnomeFlavor = PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR.toPasteDataFlavor()
            val uriListFlavor = PasteDataFlavors.URI_LIST_FLAVOR.toPasteDataFlavor()
            val uriListStringFlavor = PasteDataFlavors.URI_LIST_STRING_FLAVOR.toPasteDataFlavor()
            val uriListText =
                files.joinToString(separator = "\r\n", postfix = "\r\n") {
                    it.toPath().toUri().toASCIIString()
                }
            if (map.containsKey(uriListStringFlavor) && files.isNotEmpty()) {
                map[uriListStringFlavor] = uriListText
            }
            if (!map.containsKey(uriListStringFlavor) &&
                (mixedCategory || map.containsKey(uriListFlavor)) &&
                files.isNotEmpty()
            ) {
                map[uriListFlavor] = uriListText.byteInputStream()
            }
            if (map.containsKey(gnomeFlavor)) {
                map[gnomeFlavor] =
                    files
                        .joinToString(separator = "\n", prefix = "copy\n") {
                            it.toPath().toUri().toASCIIString()
                        }.byteInputStream()
            }
        }
        return this
    }

    fun add(
        pasteDataFlavor: PasteDataFlavor,
        value: Any,
    ): DesktopWriteTransferableBuilder {
        map[pasteDataFlavor] = value
        return this
    }

    fun remove(pasteDataFlavor: PasteDataFlavor): DesktopWriteTransferableBuilder {
        map.remove(pasteDataFlavor)
        return this
    }

    fun containsFlavor(pasteDataFlavor: PasteDataFlavor): Boolean = map.containsKey(pasteDataFlavor)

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

    // AWT/native consumers may probe a representation before the destination reads it.
    // Never publish the same exhausted stream/reader twice. Freeze on the producer's IO
    // path, close the source, and retain only one reusable backing value per flavor.
    private class RepeatableValue(
        val read: () -> Any,
    )

    init {
        map.replaceAll { _, value ->
            when (value) {
                is InputStream -> {
                    val bytes = value.use { it.readBytes() }
                    RepeatableValue { bytes.inputStream() }
                }
                is Reader -> {
                    val text = value.use { it.readText() }
                    RepeatableValue { text.reader() }
                }
                else -> value
            }
        }
    }

    private fun readValue(value: Any?): Any? = if (value is RepeatableValue) value.read() else value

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

    override fun getTransferDataFlavors(): Array<DataFlavor> = dataFlavors.copyOf()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean =
        map.containsKey(flavor) || privateDataProviders.containsKey(flavor)

    override fun getTransferData(flavor: DataFlavor?): Any =
        privateDataProviders[flavor]?.invoke() ?: readValue(map[flavor]) ?: NoneTransferData

    override fun getTransferData(pasteDataFlavor: PasteDataFlavor): Any {
        pasteDataFlavor as DesktopPasteDataFlavor
        return readValue(map[pasteDataFlavor.dataFlavor]) ?: NoneTransferData
    }
}
