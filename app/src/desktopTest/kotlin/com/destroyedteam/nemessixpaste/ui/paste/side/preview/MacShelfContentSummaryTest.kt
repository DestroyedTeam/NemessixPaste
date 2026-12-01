package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.ui.paste.side.boundedSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MacShelfContentSummaryTest {
    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    @Test
    fun fileFirstDuplicateIsUpgradedToImageWithoutChangingOrderOrPayload() {
        val data =
            MacShelfTestFixtures.history(
                createTextPasteItem(text = "  body\n\t"),
                MacShelfTestFixtures.files("root/same.png", "root/report.pdf"),
                MacShelfTestFixtures.image("root/same.png"),
            )
        val original = data.toStoredJson()
        val summary = summarizeMacShelfContent(data)
        assertEquals(2, summary.knownAttachmentCount)
        assertEquals(listOf("same.png", "report.pdf"), summary.attachments.map { it.name })
        assertEquals(listOf(MacShelfFileKind.IMAGE, MacShelfFileKind.PDF), summary.attachments.map { it.kind })
        assertEquals(original, data.toStoredJson())
    }

    @Test
    fun basenameTreeLookupDoesNotCountDirectoryDescendantsOrTrustThePdfSuffix() {
        val directory = DirFileInfoTree(mapOf("child.pdf" to SingleFileInfoTree(8, "nested")), 8, "folder")
        val files = MacShelfTestFixtures.files("app/2026/57/bundle.pdf", trees = mapOf("bundle.pdf" to directory))
        val summary = summarizeMacShelfContent(MacShelfTestFixtures.history(files, createTextPasteItem(text = "body")))
        assertEquals(listOf(MacShelfFileKind.FOLDER), summary.attachments.map { it.kind })
        assertEquals(1, summary.knownAttachmentCount)
        assertTrue(summary.isFileCountComplete)
    }

    @Test
    fun incompletePathsTreesAndEmptyFileMetadataAreExplicitlyUnknown() {
        for (files in listOf(
            MacShelfTestFixtures.files(),
            MacShelfTestFixtures.files("", "/", ".", ".."),
            MacShelfTestFixtures.files("root/report.pdf", trees = emptyMap()),
            MacShelfTestFixtures.files(
                "root/report.pdf",
                trees = mapOf("missing.txt" to SingleFileInfoTree(8, "orphan")),
            ),
            MacShelfTestFixtures.files("report.pdf", basePath = ""),
        )) {
            val data = MacShelfTestFixtures.history(createTextPasteItem(text = "body"), files)
            val original = data.toStoredJson()
            val summary = summarizeMacShelfContent(data)
            assertTrue(summary.hasUnknownFileRepresentations)
            assertFalse(summary.isFileCountComplete)
            assertTrue(shouldUseMacShelfContentPreview("macos", summary))
            assertEquals(original, data.toStoredJson())
        }
    }

    @Test
    fun structuredIdentityIsNotHashNameOrAmbiguousConcatenation() {
        val summary =
            summarizeMacShelfContent(
                MacShelfTestFixtures.history(
                    createTextPasteItem(text = "body"),
                    MacShelfTestFixtures.files("c/report.pdf", basePath = "ab"),
                    MacShelfTestFixtures.files("bc/report.pdf", basePath = "a"),
                    MacShelfTestFixtures.files("c/report.pdf", basePath = "other"),
                ),
            )
        assertEquals(3, summary.knownAttachmentCount)
        assertEquals(1, summary.remainingAttachmentCount)
        assertEquals(listOf("report.pdf", "report.pdf"), summary.attachments.map { it.name })
    }

    @Test
    fun textHtmlAndRtfAreOneBodyWithFormatMarkersNotThreeAttachments() {
        val plain = createTextPasteItem(text = "  body\n\t")
        val data =
            MacShelfTestFixtures.history(
                createHtmlPasteItem(html = "<p>body</p>"),
                createRtfPasteItem(rtf = "{\\rtf1 body}"),
                plain,
            )
        val original = data.toStoredJson()
        val summary = summarizeMacShelfContent(data)
        assertSame(plain, summary.textBody)
        assertEquals(setOf("TEXT", "HTML", "RTF"), summary.textFormats.toSet())
        assertEquals(0, summary.knownAttachmentCount)
        assertTrue(summary.attachments.isEmpty())
        assertFalse(summary.hasUnknownRichAttachments)
        assertTrue(shouldUseMacShelfContentPreview("macos", summary))
        assertEquals(original, data.toStoredJson())
    }

    @Test
    fun rawRtfdCannotTurnAnEmptyProjectionIntoAZeroAttachmentClaim() {
        val rtf =
            createRtfPasteItem(
                rtf = "{\\rtf1 body}",
                extraInfo = buildJsonObject { put("rawRtfdBase64V1", "b3BhcXVl") },
            )
        val data = MacShelfTestFixtures.history(rtf)
        val original = data.toStoredJson()
        val summary = summarizeMacShelfContent(data)
        assertTrue(summary.hasUnknownRichAttachments)
        assertFalse(summary.isFileCountComplete)
        assertEquals(listOf("RTFD"), summary.textFormats)
        assertEquals(0, summary.knownAttachmentCount)
        assertEquals(original, data.toStoredJson())
    }

    @Test
    fun macOnlyGuardPreservesStandaloneImageFileColorAndUrlPreviews() {
        val rich =
            summarizeMacShelfContent(
                MacShelfTestFixtures.history(
                    createTextPasteItem(text = "body"),
                    MacShelfTestFixtures.files("report.pdf"),
                ),
            )
        assertTrue(shouldUseMacShelfContentPreview("macos", rich))
        for (target in listOf(
            "windows",
            "linux-generic",
            "linux",
            "MACOS",
            "",
        )) {
            assertFalse(shouldUseMacShelfContentPreview(target, rich))
        }
        val standalone =
            listOf(
                MacShelfTestFixtures.image("screen.png"),
                MacShelfTestFixtures.files("report.pdf"),
                createColorPasteItem(color = 0xFF00FF00.toInt()),
                createUrlPasteItem(url = "https://example.invalid/?literal=%26amp%3B"),
            )
        for (item in standalone) {
            assertFalse(
                shouldUseMacShelfContentPreview("macos", summarizeMacShelfContent(MacShelfTestFixtures.history(item))),
            )
        }
    }

    @Test
    fun displayNamesAreBasenamesAndControlsNeverChangeTheStructuredPayload() {
        val path = "root/private/folder/name\twith\ncontrols.pdf"
        val data = MacShelfTestFixtures.history(createTextPasteItem(text = "body"), MacShelfTestFixtures.files(path))
        val original = data.toStoredJson()
        assertEquals("name with controls.pdf", summarizeMacShelfContent(data).attachments.single().name)
        assertEquals("name.pdf", macShelfDisplayBasename("C:\\private\\name.pdf"))
        assertEquals(original, data.toStoredJson())
    }

    @Test
    fun plainPreviewIsBoundedWithoutNormalizationOrAReaderCall() =
        runTest {
            val plain = createTextPasteItem(text = " \t\n" + "x".repeat(5000))
            val summary =
                summarizeMacShelfContent(MacShelfTestFixtures.history(plain, MacShelfTestFixtures.files("report.pdf")))
            val reader = mockk<PasteItemReader>()
            val preview = loadMacShelfTextPreview(summary, reader)!!
            assertEquals(5003, preview.charCount)
            assertEquals(plain.text.take(4096), preview.previewText)
            verify(exactly = 0) { reader.getText(any()) }
            assertEquals(5003, plain.text.length)
        }

    @Test
    fun failedRichPreviewIsUnavailableAndCancellationPropagates() =
        runTest {
            val failed =
                summarizeMacShelfContent(
                    MacShelfTestFixtures.history(createRtfPasteItem(rtf = "{\\rtf1 b1-failed-preview}")),
                )
            val reader = mockk<PasteItemReader>()
            every { reader.getText(any()) } throws IllegalStateException("fixture unavailable")
            assertEquals("", loadMacShelfTextPreview(failed, reader)?.previewText)
            val cancelled =
                summarizeMacShelfContent(
                    MacShelfTestFixtures.history(createRtfPasteItem(rtf = "{\\rtf1 b1-cancelled-preview}")),
                )
            every { reader.getText(any()) } throws CancellationException("fixture cancelled")
            assertFailsWith<CancellationException> { loadMacShelfTextPreview(cancelled, reader) }
        }

    @Test
    fun compactBodyKeepsExcerptRowsAndDividerInsideItsBounds() {
        for (cardHeight in listOf(170f, 200f, 226f, 340f)) {
            val bodyHeight = calculateSidePasteCardLayout(cardHeight).previewHeightDp
            val layout = macShelfContentBodyLayout(bodyHeight, 2)
            assertTrue(layout.visibleFiles in 0..2)
            assertTrue(layout.excerptHeight >= 18f)
            assertTrue(
                layout.verticalInset * 2 + layout.excerptHeight + 23 + layout.visibleFiles * 19 <= bodyHeight + 0.01f,
            )
        }
        val reference = macShelfContentBodyLayout(118f, 2)
        assertEquals(MacShelfContentBodyLayout(9f, 36f, 2), reference)
    }

    @Test
    fun longUnicodeNamesRetainKnownTotalTypesAndRemainderInBoundedSpeech() {
        val name = "x".repeat(31) + "😀" + "long".repeat(20)
        val summary =
            summarizeMacShelfContent(
                MacShelfTestFixtures.history(
                    createTextPasteItem(text = "body"),
                    MacShelfTestFixtures.files("$name.pdf"),
                    MacShelfTestFixtures.image("$name.png"),
                    MacShelfTestFixtures.files("third.txt"),
                ),
            )
        val speech = boundedSidePasteAccessiblePreview(macShelfAccessibleSummary(summary, 2, DesktopCopywriter("en")))
        assertTrue(speech.contains("3 total, 2 shown, 1 more"))
        assertTrue(speech.contains("PDF"))
        assertTrue(speech.contains("Image"))
        assertTrue(speech.contains("…"))
        assertFalse(speech.contains('\uD83D'))
        assertTrue(speech.length <= 240)
    }

    @Test
    fun urlPrimaryWithAnActuallyCapturedBodyAndKnownFilesUsesTheExistingAggregateState() {
        val url = createUrlPasteItem(url = "https://example.invalid/?literal=%26amp%3B")
        val plain = createTextPasteItem(text = "Actually captured body")
        val data = MacShelfTestFixtures.history(url, plain, MacShelfTestFixtures.files("report.pdf"))
        val original = data.toStoredJson()
        val summary = summarizeMacShelfContent(data)
        assertTrue(shouldUseMacShelfContentPreview("macos", summary))
        assertSame(plain, summary.textBody)
        assertEquals(listOf("TEXT"), summary.textFormats)
        assertFalse(shouldUseMacShelfContentPreview("windows", summary))
        assertFalse(shouldUseMacShelfContentPreview("linux-generic", summary))
        assertEquals(original, data.toStoredJson())
    }

    @Test
    fun standaloneUrlOrUrlFilesWithoutAnExistingBodyDoNotInventTextOrLinkProvenance() {
        val url = createUrlPasteItem(url = "https://example.invalid/?literal=%26amp%3B")
        for (data in listOf(
            MacShelfTestFixtures.history(url),
            MacShelfTestFixtures.history(url, MacShelfTestFixtures.files("report.pdf")),
        )) {
            val summary = summarizeMacShelfContent(data)
            assertFalse(summary.hasTextBody)
            assertTrue(summary.textFormats.isEmpty())
            assertFalse(shouldUseMacShelfContentPreview("macos", summary))
        }
    }
}

internal object MacShelfTestFixtures {
    fun history(
        primary: PasteItem,
        vararg alternatives: PasteItem,
    ): PasteData =
        PasteData(
            id = 57,
            appInstanceId = "mac-b1-test",
            pasteAppearItem = primary,
            pasteCollection = PasteCollection(alternatives.toList()),
            pasteType = primary.getPasteType().type,
            size = primary.size,
            hash = primary.hash,
            pasteState = PasteState.LOADED,
        )

    fun files(
        vararg paths: String,
        basePath: String? = null,
        trees: Map<String, FileInfoTree>? = null,
    ): FilesPasteItem =
        FilesPasteItem(
            identifiers = listOf("application/x-java-file-list"),
            count = paths.size.toLong(),
            hash = "same-content-hash",
            size = 8,
            basePath = basePath,
            relativePathList = paths.toList(),
            fileInfoTreeMap =
                trees ?: paths.associate { it.substringAfterLast('/') to SingleFileInfoTree(8, "same-file-hash") },
        )

    fun image(path: String): ImagesPasteItem =
        ImagesPasteItem(
            identifiers = listOf("image/png"),
            count = 1,
            hash = "image-$path",
            size = 8,
            basePath = null,
            relativePathList = listOf(path),
            fileInfoTreeMap =
                mapOf(
                    path.substringAfterLast('/') to SingleFileInfoTree(8, "same-file-hash"),
                ),
        )
}
