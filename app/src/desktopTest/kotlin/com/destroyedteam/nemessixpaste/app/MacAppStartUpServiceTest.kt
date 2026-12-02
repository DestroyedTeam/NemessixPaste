package com.destroyedteam.nemessixpaste.app

import okio.Path.Companion.toPath
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacAppStartUpServiceTest {

    @Test
    fun `launcher path supports Compose bundle layout`() {
        val contents = "/Applications/NemessixPaste.app/Contents".toPath()

        assertEquals(
            "/Applications/NemessixPaste.app/Contents/MacOS/NemessixPaste".toPath(),
            resolveMacLauncherPath(contents),
        )
    }

    @Test
    fun `launcher path supports Conveyor bundle layout`() {
        val bundle = "/Applications/NemessixPaste.app".toPath()

        assertEquals(
            "/Applications/NemessixPaste.app/Contents/MacOS/NemessixPaste".toPath(),
            resolveMacLauncherPath(bundle),
        )
    }

    @Test
    fun `launch agent contains the resolved executable and NemessixPaste bundle id`() {
        val plist =
            macLaunchAgentPlist(
                bundleID = "com.destroyedteam.nemessixpaste",
                launcherPath =
                    "/Applications/NemessixPaste.app/Contents/MacOS/NemessixPaste".toPath(),
            )

        assertTrue(plist.contains("<string>com.destroyedteam.nemessixpaste</string>"))
        assertTrue(
            plist.contains(
                "<string>/Applications/NemessixPaste.app/Contents/MacOS/NemessixPaste</string>",
            ),
        )
        assertFalse(plist.contains("Contents/Contents"))
    }

    @Test
    fun `launch agent escapes dynamic values and remains parseable XML`() {
        val bundleID = "com.destroyedteam.nemessixpaste&<test>\"'"
        val launcherPath = "/Applications/Nemessix & <Test> \"Quoted\" 'App'.app/Contents/MacOS/NemessixPaste"
        val plist = macLaunchAgentPlist(bundleID, launcherPath.toPath())

        assertTrue(plist.contains("&amp;"))
        assertTrue(plist.contains("&lt;"))
        assertTrue(plist.contains("&gt;"))
        assertTrue(plist.contains("&quot;"))
        assertTrue(plist.contains("&apos;"))

        val documentBuilderFactory = DocumentBuilderFactory.newInstance()
        documentBuilderFactory.setFeature(
            "http://apache.org/xml/features/nonvalidating/load-external-dtd",
            false,
        )
        documentBuilderFactory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        documentBuilderFactory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        val document =
            documentBuilderFactory
                .newDocumentBuilder()
                .parse(InputSource(StringReader(plist)))
        val stringNodes = document.getElementsByTagName("string")

        assertEquals(bundleID, stringNodes.item(0).textContent)
        assertEquals(launcherPath, stringNodes.item(1).textContent)
    }
}
