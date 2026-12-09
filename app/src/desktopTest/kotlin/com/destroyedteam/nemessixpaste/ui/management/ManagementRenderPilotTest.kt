package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Diagnostic vertical slice, NOT a formal capture authority or an installed-app screenshot.
 * No ManagementWorkspace/DevicePane, Koin, app bootstrap, clipboard, hooks, or network is invoked.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ManagementRenderPilotTest {
    @Test
    fun renderSyntheticDeviceSlicesWithActualComposeComponents() {
        val repo =
            generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
                .first { File(it, "app/src/desktopMain").isDirectory }
        val output = File(repo, ".ui-os/management-extension/runtime-pilot-r4").apply { mkdirs() }
        val captures = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val sourcePaths =
            listOf(
                "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/ui/management/ManagementWorkspace.kt",
                "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/ui/management/ManagementPrimitives.kt",
                "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/ui/management/ManagementTheme.kt",
                "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/ui/management/ManagementIcons.kt",
                "app/src/desktopTest/kotlin/com/destroyedteam/nemessixpaste/ui/management/ManagementRenderPilotTest.kt",
            )
        for (dark in listOf(false, true)) {
            for (empty in listOf(false, true)) {
                val name =
                    "diagnostic-macos-devices-${if (empty) "empty" else "ready"}-" +
                        if (dark) "dark" else "light"
                var png: ByteArray? = null
                SwingUtilities.invokeAndWait {
                    val scene =
                        ImageComposeScene(width = 1100, height = 708, density = Density(1f, 1f)) {
                            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                                ManagementTheme("macos") { SyntheticDeviceSlice(empty) }
                            }
                        }
                    try {
                        // Settle initial composition/layout without advancing any app service.
                        scene.render(0L).close()
                        val image = scene.render(16_666_667L)
                        try {
                            val encoded = assertNotNull(image.encodeToData(EncodedImageFormat.PNG))
                            try {
                                png = encoded.bytes
                            } finally {
                                encoded.close()
                            }
                        } finally {
                            image.close()
                        }
                    } finally {
                        scene.close()
                    }
                }
                val bytes = assertNotNull(png)
                val file = File(output, "$name.png").apply { writeBytes(bytes) }
                val actual = assertNotNull(ImageIO.read(file))
                assertEquals(1100, actual.width)
                assertEquals(708, actual.height)
                assertTrue(bytes.size > 1000)
                captures +=
                    buildJsonObject {
                        put("path", file.name)
                        put("sha256", sha256(bytes))
                        put("widthPixels", actual.width)
                        put("heightPixels", actual.height)
                        put("density", 1.0)
                        put("fontScale", 1.0)
                        put("theme", if (dark) "dark" else "light")
                        put("state", if (empty) "empty" else "ready")
                    }
            }
        }
        val report =
            buildJsonObject {
                put("kind", "diagnostic-actual-compose-offscreen-synthetic-vertical-slice")
                put("formalCaptureAuthority", false)
                put("nativeWindowCapture", false)
                put("appServicesStarted", false)
                put("fixture", "Fixed fictional Pilot Mac / Pilot Windows PC; no user data")
                put(
                    "renderer",
                    "Actual androidx.compose.ui.ImageComposeScene / Skia from resolved desktop dependencies",
                )
                put("os", System.getProperty("os.name"))
                put("osVersion", System.getProperty("os.version"))
                put("arch", System.getProperty("os.arch"))
                put("javaVersion", System.getProperty("java.version"))
                put("fontProfile", "MaterialTheme default Typography / Compose FontFamily.Default; platform resolution")
                put("fontBinaryOrPerGlyphParityVerified", false)
                put("coordinateSpace", "1100x708 application client area; excludes native52px macOS titlebar")
                put(
                    "limitations",
                    "Production Sidebar/SearchField/Header/CardRow/Action/Icon/Theme; " +
                        "synthetic content assembly, not service-bound DevicePane or full-shell fidelity",
                )
                put("captures", buildJsonArray { captures.forEach { add(it) } })
                put(
                    "sources",
                    buildJsonArray {
                        sourcePaths.forEach { path ->
                            add(
                                buildJsonObject {
                                    put("path", path)
                                    put("sha256", sha256(File(repo, path).readBytes()))
                                },
                            )
                        }
                    },
                )
            }
        File(output, "diagnostic-manifest.json").writeText(
            Json {
                prettyPrint = true
            }.encodeToString(
                kotlinx.serialization.json.JsonObject
                    .serializer(),
                report,
            ),
        )
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

@Composable
private fun SyntheticDeviceSlice(empty: Boolean) {
    val palette = LocalManagementPalette.current
    Row(Modifier.fillMaxSize().background(palette.window)) {
        ManagementSidebar(
            selected = ManagementDestination.DEVICES,
            text = { pilotLabels[it] ?: it },
            onSelect = {},
            modifier = Modifier.width(272.dp),
            search = {
                ManagementSearchField(
                    value = TextFieldValue(),
                    requester = remember { FocusRequester() },
                    placeholder = "搜索管理页面",
                    onChange = {},
                    onKey = { false },
                )
            },
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ManagementPageHeader("设备", "查看已配对设备，管理本机与其他设备的连接。") {
                    ManagementAction("devices.add", "配对设备", primary = true) {}
                }
                Spacer(Modifier.height(12.dp))
            }
            item { ManagementCardRow("devices.current", "Pilot Mac", "macOS · 当前设备", "本机 ›", "devices", {}) }
            item {
                Spacer(Modifier.height(18.dp))
                Text("已配对设备", color = palette.secondary, fontSize = 13.sp)
            }
            if (empty) {
                item {
                    ManagementCardRow("devices.empty", "还没有配对设备", "先在另一台设备打开 NemessixPaste，再开始配对。", icon = "devices")
                }
                item { ManagementAction("devices.start-pairing", "开始配对", primary = true) {} }
            } else {
                item { ManagementCardRow("devices.pc", "Pilot Windows PC", "Windows · 局域网连接", "已连接 ›", "devices", {}) }
            }
            item {
                Spacer(Modifier.height(18.dp))
                Text("附近设备", color = palette.secondary, fontSize = 13.sp)
            }
            item {
                ManagementCardRow("devices.nearby", "没有发现新的设备", "请在另一台设备打开 NemessixPaste，并连接同一局域网。", icon = "sync")
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ManagementAction("devices.manual", "手动添加设备") {}
                    Spacer(Modifier.width(10.dp))
                    ManagementAction("devices.refresh", "刷新") {}
                }
            }
            item {
                Spacer(Modifier.height(18.dp))
                Text("设备配对建立信任关系；实际同步状态在设备详情中单独显示。", color = palette.secondary, fontSize = 13.sp)
            }
        }
    }
}

private val pilotLabels =
    mapOf(
        "management_connections" to "连接",
        "management_preferences" to "偏好设置",
        "management_more" to "更多",
        "devices" to "设备",
        "management_sync_devices" to "同步与设备",
        "management_pairing" to "配对",
        "settings_category_sync_network" to "同步与网络",
        "settings_category_general" to "通用",
        "settings_category_appearance" to "外观",
        "settings_category_clipboard" to "剪贴板",
        "settings_category_keyboard_accessibility" to "键盘与无障碍",
        "settings_category_privacy_storage" to "隐私与存储",
        "settings_category_integrations" to "集成",
        "management_about" to "关于 NemessixPaste",
    )
