package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManagementConnectionCopyTest {
    @Test
    fun desktopPairingExplainsWhoStartsTheRequestAndWherePinAppears() {
        val en = DesktopCopywriter("en")
        val zh = DesktopCopywriter("zh")
        assertTrue(en.getText("management_pairing_scan").contains("no scanning needed"))
        assertTrue(en.getText("management_pairing_token_description").contains("Connect and verify"))
        assertTrue(en.getText("management_pairing_token_description").contains("after its request arrives"))
        assertTrue(en.getText("pairing_v3_not_accepting").contains("click Start pairing"))
        assertTrue(zh.getText("management_pairing_scan").contains("无需扫码"))
        assertTrue(zh.getText("management_pairing_token_description").contains("请求到达后"))
        assertTrue(zh.getText("pairing_v3_not_accepting").contains("开始配对"))
    }

    @Test
    fun connectionPanesContainNoHardcodedChineseAndAllCopyKeysExist() {
        val root =
            generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
                .first { File(it, "app/src/desktopMain").isDirectory }
        val en = DesktopCopywriter("en")
        val zh = DesktopCopywriter("zh")
        for (name in listOf(
            "ManagementDevicePane",
            "ManagementPairingPane",
            "ManagementAddDeviceDialog",
            "ManagementNetworkAdvancedDialog",
        )) {
            val source =
                File(root, "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/ui/management/$name.kt")
                    .readText()
            assertFalse(Regex("\\p{IsHan}").containsMatchIn(source), "$name must use the language catalog")
            val keys =
                Regex("\"((?:management_|sync_status_|add_device_|network_advanced_)[a-z0-9_]+)\"")
                    .findAll(source)
                    .map { it.groupValues[1] }
                    .toSet()
            if (name != "ManagementPairingPane") {
                assertTrue(keys.isNotEmpty(), "$name must reference catalog keys")
            }
            for (key in keys) {
                for (writer in listOf(en, zh)) {
                    assertTrue(key in writer.getKeys(), "${writer.language()}: $key")
                    val text = writer.getText(key, "17", "8")
                    assertTrue(text.isNotBlank(), key)
                    assertFalse(text.contains("%s"), key)
                }
                assertFalse(Regex("\\p{IsHan}").containsMatchIn(en.getText(key, "17", "8")), key)
            }
        }
    }

    @Test
    fun dynamicCopyFormatsValuesWithoutChangingIdentityOrTimeMeaning() {
        val en = DesktopCopywriter("en")
        assertEquals(
            "Accepting for 17 seconds · Token refresh in 8 seconds",
            en.getText("management_pairing_countdown", 17, 8),
        )
        assertEquals("Show offline devices (2)", en.getText("management_devices_show_offline", 2))
        assertEquals("Device key fingerprint ·  0A:BC  ", en.getText("management_pairing_fingerprint", " 0A:BC  "))
    }
}
