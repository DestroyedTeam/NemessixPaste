package com.destroyedteam.nemessixpaste.paste.item

import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultPasteItemReaderTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val reader = DefaultPasteItemReader()

    @Test
    fun `file and image summaries strip both POSIX and Windows relative path prefixes`() {
        val files =
            FilesPasteItem(
                identifiers = listOf("public.file-url"),
                count = 3,
                hash = "files-hash",
                size = 24,
                fileInfoTreeMap =
                    mapOf(
                        "Linux文件 #1.txt" to SingleFileInfoTree(8, "h1"),
                        "2026_12_01 _Report_.pdf" to SingleFileInfoTree(8, "h2"),
                        "linux-project" to SingleFileInfoTree(8, "h3"),
                    ),
                relativePathList =
                    listOf(
                        "75d337eefe1b\\2026-12-02\\21\\Linux文件 #1.txt",
                        "75d337eefe1b/2026-12-02/21/2026_12_01 _Report_.pdf",
                        "75d337eefe1b\\2026-12-02\\22\\linux-project\\",
                    ),
            )
        assertEquals(
            "Linux文件 #1.txt, 2026_12_01 _Report_.pdf, linux-project",
            reader.getText(files),
        )
        assertEquals(
            "Linux文件 #1.txt, 2026_12_01 _Report_.pdf, linux-project",
            reader.getSummary(files),
        )

        val images =
            ImagesPasteItem(
                identifiers = listOf("public.png"),
                count = 2,
                hash = "images-hash",
                size = 16,
                fileInfoTreeMap =
                    mapOf(
                        "win_img_01.png" to SingleFileInfoTree(8, "i1"),
                        "win_img_02_中文.png" to SingleFileInfoTree(8, "i2"),
                    ),
                relativePathList =
                    listOf(
                        "np-win-qa\\2026-12-02\\12\\win_img_01.png",
                        "np-win-qa/2026-12-02\\12\\win_img_02_中文.png/",
                    ),
            )
        assertEquals(
            "win_img_01.png, win_img_02_中文.png",
            reader.getText(images),
        )
        assertEquals(
            "win_img_01.png, win_img_02_中文.png",
            reader.getSummary(images),
        )
    }
}
