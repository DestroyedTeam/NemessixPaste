package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import com.destroyedteam.nemessixpaste.app.generated.resources.application_icon
import com.destroyedteam.nemessixpaste.ui.theme.contrastFixture
import kotlinx.coroutines.runBlocking
import org.w3c.dom.Element
import java.security.MessageDigest
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/** Asset/geometry checks only; native rasterization is verified with the Windows candidate. */
class RecallBrandMarkTest {
    @Test
    fun `brand image is 28dp centered inside the unchanged 32dp identity slot`() {
        assertEquals(32.dp, recallBrandSlotSize)
        assertEquals(28.dp, recallBrandImageSize)
        assertEquals(2.dp, (recallBrandSlotSize - recallBrandImageSize) / 2f)
    }

    @Test
    fun `raster and contrast renderers share the named image semantics without focus or actions`() {
        val semantics = SemanticsConfiguration().apply { recallBrandImageSemantics() }
        assertEquals(Role.Image, semantics[SemanticsProperties.Role])
        assertEquals(listOf(AppName), semantics[SemanticsProperties.ContentDescription])
        assertEquals("NemessixPaste", AppName)
        assertFalse(RECALL_BRAND_FOCUSABLE)
        assertFalse(semantics.contains(SemanticsProperties.Focused))
        assertFalse(semantics.contains(SemanticsActions.OnClick))
        assertFalse(semantics.contains(SemanticsActions.OnLongClick))
    }

    @Test
    fun `normal header uses the same approved Tile N PNG as launcher and About`() =
        runBlocking {
            assertSame(Res.drawable.application_icon, recallBrandImageResource)
            val bytes = Res.readBytes("drawable/application_icon.png")
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals("6efe78e4980e9fb790d9ab9f3ac3aed86be42dca1c8c468942fb6dd23f965696", hash)
            val image = assertNotNull(ImageIO.read(bytes.inputStream()))
            assertEquals(0, image.getRGB(image.width / 2, image.height / 2) ushr 24, "N remains negative space")
        }

    @Test
    fun `code native tile bounds match the frozen template exactly`() {
        val document = templateDocument()
        val svg = document.documentElement
        assertEquals("0 0 20 20", svg.getAttribute("viewBox"))
        assertEquals(svg.getAttribute("width").toFloat(), RecallTileNGeometry.viewport)
        assertEquals(svg.getAttribute("height").toFloat(), RecallTileNGeometry.viewport)
        val tile = document.getElementsByTagName("rect").item(1) as Element
        assertEquals(tile.getAttribute("x").toFloat(), RecallTileNGeometry.tileInset)
        assertEquals(tile.getAttribute("y").toFloat(), RecallTileNGeometry.tileInset)
        assertEquals(tile.getAttribute("width").toFloat(), RecallTileNGeometry.tileSize)
        assertEquals(tile.getAttribute("height").toFloat(), RecallTileNGeometry.tileSize)
        assertEquals(tile.getAttribute("rx").toFloat(), RecallTileNGeometry.tileRadius)
    }

    @Test
    fun `N cutout path transform width round caps and joins match the template`() {
        val path = templateDocument().getElementsByTagName("path").item(0) as Element
        assertEquals("M4.25 15.75V4.25L15.75 15.75V4.25", path.getAttribute("d"))
        assertEquals(
            listOf(Offset(4.25f, 15.75f), Offset(4.25f, 4.25f), Offset(15.75f, 15.75f), Offset(15.75f, 4.25f)),
            RecallTileNGeometry.sourcePoints,
        )
        assertEquals("translate(2.8 2.8) scale(.72)", path.getAttribute("transform"))
        assertEquals(2.8f, RecallTileNGeometry.cutoutTranslation)
        assertEquals(0.72f, RecallTileNGeometry.cutoutScale)
        assertEquals(path.getAttribute("stroke-width").toFloat(), RecallTileNGeometry.sourceStrokeWidth)
        assertEquals("round", path.getAttribute("stroke-linecap"))
        assertEquals("round", path.getAttribute("stroke-linejoin"))
        assertEquals(StrokeCap.Round, RecallTileNGeometry.cutoutCap)
        assertEquals(StrokeJoin.Round, RecallTileNGeometry.cutoutJoin)
        assertEquals(2.088f, RecallTileNGeometry.cutoutStrokeWidth, 0.00001f)
        assertEquals(5.86f, RecallTileNGeometry.cutoutPoints[0].x, 0.00001f)
        assertEquals(14.14f, RecallTileNGeometry.cutoutPoints[0].y, 0.00001f)
    }

    @Test
    fun `high contrast keeps the N open using actual foreground and background roles`() {
        val dark = contrastFixture()
        assertEquals(RecallBrandColors(dark.windowText, dark.window), recallBrandColors(dark))
        val custom = dark.copy(window = Color(0xFFEEDDBB), windowText = Color(0xFF102030))
        assertEquals(RecallBrandColors(custom.windowText, custom.window), recallBrandColors(custom))
    }

    private fun templateDocument() =
        assertNotNull(javaClass.classLoader.getResourceAsStream("branding/tray/tile-n-template.svg")).use { input ->
            DocumentBuilderFactory
                .newInstance()
                .apply {
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                }.newDocumentBuilder()
                .parse(input)
        }
}
