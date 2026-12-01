package com.destroyedteam.nemessixpaste.paste

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reflection keeps this exact fixture runnable on the pristine pre-native-overlay baseline. */
class MacFileListNativeRegressionTest {
    @Test
    fun `frozen native file list survives missing AWT files and keeps other representations`() {
        val text = "  keep\tspaces\n🧪 e\u0301  "
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 1, 2)
        val imageFlavor = DataFlavor("image/png;class=java.io.InputStream", "image/png")
        val files = listOf(File("/QA/first file# +.txt"), File("/QA/第二个.txt"))
        val delegate =
            object : Transferable {
                override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.stringFlavor)

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == DataFlavor.stringFlavor

                override fun getTransferData(flavor: DataFlavor?): Any = text
            }
        val constructor =
            Class.forName("com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable").getDeclaredConstructor(
                Transferable::class.java,
                ByteArray::class.java,
                DataFlavor::class.java,
                ByteArray::class.java,
                String::class.java,
                ByteArray::class.java,
                List::class.java,
            )
        val raw = constructor.newInstance(delegate, png, imageFlavor, null, null, null, files) as Transferable
        assertTrue(raw.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
        assertEquals(files, raw.getTransferData(DataFlavor.javaFileListFlavor))
        @Suppress("UNCHECKED_CAST")
        val first = raw.getTransferData(DataFlavor.javaFileListFlavor) as MutableList<File>
        first.clear()
        assertEquals(files, raw.getTransferData(DataFlavor.javaFileListFlavor))
        assertEquals(text, raw.getTransferData(DataFlavor.stringFlavor))
        repeat(2) { assertContentEquals(png, (raw.getTransferData(imageFlavor) as InputStream).readBytes()) }
    }
}
