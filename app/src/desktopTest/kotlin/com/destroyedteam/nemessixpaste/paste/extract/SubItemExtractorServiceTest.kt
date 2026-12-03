package com.destroyedteam.nemessixpaste.paste.extract

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.ProjectCompositeRequest
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.Path.Companion.toOkioPath
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SubItemExtractorServiceTest {

    private val tinyPng =
        Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )
    private val codecs = getCodecsUtils()

    private fun testExtractor(tempRoot: File): SubItemExtractorService {
        val pathProvider = mockk<UserDataPathProvider>(relaxed = true)
        every { pathProvider.resolve(any<String>(), any<AppFileType>()) } answers {
            val name = firstArg<String>()
            val dir = File(tempRoot, "temp").apply { mkdirs() }
            File(dir, name).toOkioPath()
        }
        every { pathProvider.resolve(any<okio.Path>(), any<String>(), any(), any()) } answers {
            firstArg<okio.Path>() / secondArg<String>()
        }
        return SubItemExtractorService(pathProvider)
    }

    @Test
    fun `extracts stacked files and nested directory entries with safe collision-free folder export`() {
        val root = Files.createTempDirectory("nemessix-extract-files").toFile()
        try {
            val srcDir = File(root, "src").apply { mkdirs() }
            val photo = File(srcDir, "shot.png").apply { writeBytes(tinyPng) }
            val folder = File(srcDir, "docs").apply { mkdirs() }
            val nested = File(folder, "notes.txt").apply { writeText("hello nested") }

            val item =
                createFilesPasteItem(
                    basePath = srcDir.absolutePath,
                    relativePathList = listOf("shot.png", "docs"),
                    fileInfoTreeMap =
                        mapOf(
                            "shot.png" to SingleFileInfoTree(photo.length(), codecs.hash(tinyPng)),
                            "docs" to
                                DirFileInfoTree(
                                    tree =
                                        mapOf(
                                            "notes.txt" to
                                                SingleFileInfoTree(
                                                    nested.length(),
                                                    codecs.hash("hello nested".encodeToByteArray()),
                                                ),
                                        ),
                                    size = nested.length(),
                                    hash = "dir-hash",
                                ),
                        ),
                )
            val data =
                PasteData(
                    id = 1L,
                    appInstanceId = "test",
                    pasteAppearItem = item,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.FILE_TYPE.type,
                    size = item.size,
                    hash = item.hash,
                    pasteState = PasteState.LOADED,
                )

            val extractor = testExtractor(root)
            val subItems = extractor.extractAll(data)
            assertEquals(3, subItems.size)
            assertTrue(subItems.any { it.kind == SubItemKind.IMAGE && it.displayName == "shot.png" })
            assertTrue(subItems.any { it.kind == SubItemKind.DIRECTORY && it.displayName == "docs" })
            assertTrue(subItems.any { it.kind == SubItemKind.FILE && it.displayName == "docs/notes.txt" })

            // Export duplicate-named items to folder -> collision dedup creates shot (1).png
            val outDir = File(root, "out").apply { mkdirs() }
            File(outDir, "shot.png").writeBytes(byteArrayOf(1, 2, 3))
            val imageItem = subItems.first { it.displayName == "shot.png" }
            val exported = extractor.exportSubItemsToDirectory(listOf(imageItem), outDir).getOrThrow()
            assertEquals(1, exported.size)
            assertEquals("shot (1).png", exported[0].name)
            assertContentEquals(tinyPng, exported[0].readBytes())

            // Path traversal sanitization
            assertEquals("evil.txt", SubItemExtractorService.sanitizeFileName("../../evil.txt"))

            // Copy individual image sub-item builds standalone ImagesPasteItem
            val copied = extractor.buildPasteItemForSubItems(listOf(imageItem))
            assertIs<ImagesPasteItem>(copied)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `extracts images and text from macOS flat-rtfd and standard RTF pict`() {
        assertTrue(NemessixCoreBridge.isAvailable)
        val root = Files.createTempDirectory("nemessix-extract-rtf").toFile()
        try {
            val pngB64 = Base64.getEncoder().encodeToString(tinyPng)
            val projected =
                NemessixCoreBridge
                    .projectComposite(
                        ProjectCompositeRequest(
                            document =
                                CompositeDocument(
                                    blocks =
                                        listOf(
                                            CompositeBlock.Text("RTF 混排测试"),
                                            CompositeBlock.Image(
                                                assetId = "pic1",
                                                fileName = "diagram.png",
                                                mimeType = "image/png",
                                            ),
                                        ),
                                ),
                            assetBytesBase64 = mapOf("pic1" to pngB64),
                            includeFlatRtfd = true,
                            includeRtfPict = true,
                        ),
                    ).getOrThrow()

            val rtfdBytes = Base64.getDecoder().decode(assertNotNull(projected.flatRtfdBase64))
            val previewRtf = "{\\rtf1\\ansi preview}"
            val rtfdItem =
                createRtfPasteItem(
                    rtf = previewRtf,
                    rawBytes = rtfdBytes,
                    extraInfo =
                        buildJsonObject {
                            put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, projected.flatRtfdBase64)
                            put(
                                DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1,
                                codecs.hash(previewRtf.encodeToByteArray()),
                            )
                        },
                )
            val rtfdData =
                PasteData(
                    id = 2L,
                    appInstanceId = "test",
                    pasteAppearItem = rtfdItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.RTF_TYPE.type,
                    size = rtfdItem.size,
                    hash = rtfdItem.hash,
                    pasteState = PasteState.LOADED,
                )

            val extractor = testExtractor(root)
            val rtfdSubs = extractor.extractAll(rtfdData)
            val extractedImg = rtfdSubs.firstOrNull { it.kind == SubItemKind.IMAGE }
            assertNotNull(extractedImg, "Expected embedded PNG extracted from flat-rtfd")
            val payload = assertIs<SubItemPayload.InMemoryBytes>(extractedImg.payload)
            assertContentEquals(tinyPng, payload.bytes)

            // Save-As primary candidate writes a real .rtfd bundle directory
            val primary = assertNotNull(extractor.primarySaveCandidate(rtfdData))
            val rtfdBundleOut = File(root, "saved.rtfd")
            extractor.writeSubItemTo(primary, rtfdBundleOut).getOrThrow()
            assertTrue(rtfdBundleOut.isDirectory)
            assertTrue(File(rtfdBundleOut, "TXT.rtf").isFile)
            assertTrue(File(rtfdBundleOut, "2_diagram.png").isFile)

            // Extract text for Big Bang from flat-rtfd
            val bigBangText = extractor.extractTextForBigBang(rtfdData)
            assertNotNull(bigBangText)
            assertTrue(bigBangText.contains("RTF"))

            // Standard RTF \pict extraction
            val rtfPict = assertNotNull(projected.rtfPict)
            val rtfItem = createRtfPasteItem(rtf = rtfPict)
            val rtfData = rtfdData.copy(id = 3L, pasteAppearItem = rtfItem, size = rtfItem.size, hash = rtfItem.hash)
            val rtfSubs = extractor.extractAll(rtfData)
            assertTrue(rtfSubs.any { it.kind == SubItemKind.IMAGE && it.sourceLabel == "RTF" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `extracts data URI image, inline SVG, hyperlinks, and plain text from HTML without remote fetch`() {
        assertTrue(NemessixCoreBridge.isAvailable)
        val root = Files.createTempDirectory("nemessix-extract-html").toFile()
        try {
            val pngB64 = Base64.getEncoder().encodeToString(tinyPng)
            val html =
                """
                <div>
                  <p>Check docs <a href="https://example.com/guide">Guide</a></p>
                  <img src="data:image/png;base64,$pngB64" alt="inline-shot" />
                  <svg width="10" height="10"><circle cx="5" cy="5" r="4"/></svg>
                </div>
                """.trimIndent()
            val htmlItem = createHtmlPasteItem(html = html)
            val data =
                PasteData(
                    id = 4L,
                    appInstanceId = "test",
                    pasteAppearItem = htmlItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.HTML_TYPE.type,
                    size = htmlItem.size,
                    hash = htmlItem.hash,
                    pasteState = PasteState.LOADED,
                )

            val extractor = testExtractor(root)
            val subs = extractor.extractAll(data)
            assertTrue(subs.any { it.kind == SubItemKind.IMAGE && it.extension == "png" })
            assertTrue(subs.any { it.kind == SubItemKind.IMAGE && it.extension == "svg" })
            assertTrue(
                subs.any {
                    it.kind == SubItemKind.LINK &&
                        (it.payload as SubItemPayload.RemoteUrl).url == "https://example.com/guide"
                },
            )
            assertTrue(subs.any { it.kind == SubItemKind.TEXT })

            // Building a clipboard PasteItem from selected text + link produces TextPasteItem
            val textOnly = subs.filter { it.kind == SubItemKind.TEXT || it.kind == SubItemKind.LINK }
            val builtText = extractor.buildPasteItemForSubItems(textOnly)
            assertIs<TextPasteItem>(builtText)
            assertTrue(builtText.text.contains("https://example.com/guide"))

            // Building a clipboard PasteItem from mixed image + text stages files into FilesPasteItem
            val mixed = listOf(subs.first { it.extension == "png" }, subs.first { it.kind == SubItemKind.TEXT })
            val builtMixed = extractor.buildPasteItemForSubItems(mixed)
            assertIs<FilesPasteItem>(builtMixed)
            assertEquals(2L, builtMixed.count)
        } finally {
            root.deleteRecursively()
        }
    }
}
