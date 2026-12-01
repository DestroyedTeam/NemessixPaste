package com.destroyedteam.nemessixpaste.paste

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable

/**
 * The original native URL is authoritative, even when text is an anchor title or
 * another URL. Do not HTML-unescape, percent-decode, trim, or rewrite old history.
 * Only the internal URL representation changes; HTML/text/files remain untouched.
 */
class MacosUrlTransferable(
    private val delegate: Transferable,
    private val nativeUrl: String,
) : Transferable {
    private val flavors =
        delegate.transferDataFlavors.filterNot { it.isMimeTypeEqual("application/x-java-url") } + NATIVE_URL

    override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.toTypedArray()

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in flavors

    override fun getTransferData(flavor: DataFlavor): Any =
        if (flavor == NATIVE_URL) nativeUrl else delegate.getTransferData(flavor)

    companion object {
        val NATIVE_URL: DataFlavor =
            DataFlavor("application/x-java-url;class=java.lang.String", "application/x-java-url")
    }
}
