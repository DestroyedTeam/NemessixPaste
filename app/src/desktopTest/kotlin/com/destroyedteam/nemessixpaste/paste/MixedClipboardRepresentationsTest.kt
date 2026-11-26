package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MixedClipboardRepresentationsTest {
    @Test
    fun `mixed image and file representations merge without losing files or text`() =
        runTest {
            val first = File("/tmp/nemessix image 中文.png")
            val second = File("/tmp/nemessix report.txt")
            val exactText = " \tcode\r\n\u00a0tail  "
            val fileFlavor = DataFlavor.javaFileListFlavor.toPasteDataFlavor()

            fun plugin(files: List<File>): PasteTypePlugin {
                val p = mockk<PasteTypePlugin>()
                coEvery { p.buildTransferable(any(), any(), any()) } answers {
                    thirdArg<MutableMap<PasteDataFlavor, Any>>()[fileFlavor] = files
                    thirdArg<MutableMap<PasteDataFlavor, Any>>()[
                        PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR
                            .toPasteDataFlavor(),
                    ] =
                        "copy\n".byteInputStream()
                }
                return p
            }
            val transfer =
                DesktopWriteTransferableBuilder()
                    .add(DataFlavor.stringFlavor.toPasteDataFlavor(), exactText)
                    .add(plugin(listOf(first)), mockk<PasteItem>(), true)
                    .add(plugin(listOf(second, first)), mockk<PasteItem>(), true)
                    .build()
            assertEquals(listOf(second, first), transfer.getTransferData(DataFlavor.javaFileListFlavor))
            assertEquals(exactText, transfer.getTransferData(DataFlavor.stringFlavor))
            val uriFlavor = (PasteDataFlavors.URI_LIST_FLAVOR.toPasteDataFlavor() as DesktopPasteDataFlavor).dataFlavor
            val expected =
                listOf(
                    second,
                    first,
                ).joinToString("\r\n", postfix = "\r\n") { it.toPath().toUri().toASCIIString() }
            repeat(2) {
                assertEquals(
                    expected,
                    assertIs<InputStream>(transfer.getTransferData(uriFlavor)).use {
                        it.readBytes().decodeToString()
                    },
                )
            }
        }
}
