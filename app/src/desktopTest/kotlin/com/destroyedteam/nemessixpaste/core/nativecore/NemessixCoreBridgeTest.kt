package com.destroyedteam.nemessixpaste.core.nativecore

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NemessixCoreBridgeTest {

    private val tinyPng =
        Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )

    @Test
    fun `loads shared Rust core and exercises Big Bang, extraction, IM XML, Composite, and P1-P6 planning`() {
        assertTrue(NemessixCoreBridge.isAvailable, "nemessix_core native library must be staged on test classpath")
        assertEquals("0.2.0", NemessixCoreBridge.version().getOrThrow())

        // 1. Big Bang tokenization + rejoin
        val sample = "验证码：518290，查看 https://github.com/DestroyedTeam/NemessixPaste 的 getPasteItem 函数"
        val bb = NemessixCoreBridge.tokenizeBigBang(sample).getOrThrow()
        assertTrue(bb.tokens.any { it.text == "518290" && it.entityKind == EntityKind.OTP_CODE })
        assertTrue(
            bb.tokens.any {
                it.text == "https://github.com/DestroyedTeam/NemessixPaste" &&
                    it.entityKind == EntityKind.URL
            },
        )
        assertTrue(bb.tokens.any { it.text == "getPasteItem" && it.entityKind == EntityKind.CODE_IDENTIFIER })

        val otpIdx = bb.tokens.indexOfFirst { it.text == "518290" }
        val urlIdx = bb.tokens.indexOfFirst { it.text == "https://github.com/DestroyedTeam/NemessixPaste" }
        val rejoined =
            NemessixCoreBridge
                .rejoinTokens(
                    sample,
                    bb.tokens,
                    listOf(otpIdx, urlIdx),
                    RejoinMode.NEWLINE,
                ).getOrThrow()
        assertEquals("518290\nhttps://github.com/DestroyedTeam/NemessixPaste", rejoined)

        // 2. FTS search tokens preserve structured spans & emit camelCase parts
        val searchTokens = NemessixCoreBridge.buildSearchTokens(sample).getOrThrow()
        assertTrue(searchTokens.contains("518290"))
        assertTrue(searchTokens.contains("getPasteItem"))
        assertTrue(searchTokens.contains("Paste"))

        // 3. Composite projection -> flat-RTFD & RTF \pict & HTML -> round-trip extraction
        val pngB64 = Base64.getEncoder().encodeToString(tinyPng)
        val doc =
            CompositeDocument(
                blocks =
                    listOf(
                        CompositeBlock.Text(text = "图文混排测试："),
                        CompositeBlock.Image(
                            assetId = "i1",
                            fileName = "demo.png",
                            mimeType = "image/png",
                            width = 1,
                            height = 1,
                        ),
                        CompositeBlock.Link(url = "https://example.com", title = "Example"),
                    ),
            )
        val projected =
            NemessixCoreBridge
                .projectComposite(
                    ProjectCompositeRequest(
                        document = doc,
                        assetBytesBase64 = mapOf("i1" to pngB64),
                        includeFlatRtfd = true,
                        includeRtfPict = true,
                        includeHtmlInline = true,
                        includeMarkdown = true,
                    ),
                ).getOrThrow()
        val flatRtfdB64 = assertNotNull(projected.flatRtfdBase64)
        val rtfPictStr = assertNotNull(projected.rtfPict)
        val htmlInlineStr = assertNotNull(projected.htmlInline)

        val rtfdExtracted = NemessixCoreBridge.extractFlatRtfdBase64(flatRtfdB64).getOrThrow()
        assertEquals(1, rtfdExtracted.attachments.size)
        assertEquals(pngB64, rtfdExtracted.attachments[0].dataBase64)

        val rtfPics = NemessixCoreBridge.extractRtfPictures(rtfPictStr.toByteArray()).getOrThrow()
        assertEquals(1, rtfPics.size)
        assertEquals("png", rtfPics[0].extension)

        val htmlAssets = NemessixCoreBridge.extractHtmlAssets(htmlInlineStr).getOrThrow()
        assertTrue(htmlAssets.any { it.source == HtmlAssetSource.DATA_URI })
        assertTrue(htmlAssets.any { it.source == HtmlAssetSource.HYPERLINK && it.remoteUrl == "https://example.com" })

        // 4. WeChat RichEdit XML round-trip
        val xml =
            NemessixCoreBridge
                .emitImRichEditXml(
                    ImRichDocument(
                        dialect = ImXmlDialect.WE_CHAT,
                        elements =
                            listOf(
                                ImRichElement.Text("发张图"),
                                ImRichElement.Image("C:\\Temp\\shot.png"),
                            ),
                    ),
                ).getOrThrow()
        val parsedXml = NemessixCoreBridge.parseImRichEdit(xml.toByteArray()).getOrThrow()
        assertEquals(ImXmlDialect.WE_CHAT, parsedXml.dialect)
        assertEquals(2, parsedXml.elements.size)
        assertEquals(ImRichElement.Text("发张图"), parsedXml.elements[0])
        assertEquals(ImRichElement.Image("C:\\Temp\\shot.png"), parsedXml.elements[1])

        // 5. P1-P6 Paste Profile planning (single image into Discord = P2 bitmap only, no file list!)
        val plan =
            NemessixCoreBridge
                .planPaste(
                    PastePlanRequest(
                        os = TargetOs.MACOS,
                        appName = "Discord",
                        content =
                            CompositeContentSummary(
                                hasText = false,
                                imageCount = 1,
                                fileCount = 0,
                                linkCount = 0,
                                totalBlocks = 1,
                            ),
                    ),
                ).getOrThrow()
        assertEquals(PasteProfile.P2_SINGLE_IMAGE_BITMAP, plan.profile)
        assertTrue(plan.emitBitmapImage)
        assertFalse(plan.emitFileList)
    }
}
