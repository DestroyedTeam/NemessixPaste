package com.destroyedteam.nemessixpaste.platform.macos

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.destroyedteam.nemessixpaste.ui.settings.AccessibilityRuntimeTruth
import com.destroyedteam.nemessixpaste.ui.settings.GrantAccessibilityDialogContent
import com.destroyedteam.nemessixpaste.ui.shouldShowAccessibilityRecoveryOnStartup
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class MacosPermissionGuideTest {

    private val allLocales = listOf("en", "zh", "zh_hant", "de", "fr", "es", "pt", "ja", "ko", "fa")

    private val requiredKeys =
        listOf(
            "macos_permission_guide_title_273",
            "macos_permission_guide_subtitle_273",
            "macos_permission_guide_subtitle_legacy",
            "macos_permission_step1_title_273",
            "macos_permission_step1_desc_273",
            "macos_permission_step1_title_legacy",
            "macos_permission_step1_desc_legacy",
            "macos_permission_step2_title",
            "macos_permission_step2_desc",
            "macos_permission_open_override_btn",
            "macos_permission_open_accessibility_btn",
            "macos_permission_open_input_monitoring_btn",
            "macos_permission_upgrade_tip",
            "macos_permission_reveal_app_btn",
            "macos_permission_guided_setup_btn",
            "settings_accessibility_permission_273",
            "settings_accessibility_permission_desc_273",
            "settings_accessibility_truth_macos_273",
            "settings_accessibility_truth_macos",
        )

    private fun loadLocaleProperties(locale: String): Properties {
        val stream =
            requireNotNull(this::class.java.classLoader.getResourceAsStream("i18n/$locale.properties")) {
                "Missing i18n/$locale.properties"
            }
        return Properties().apply {
            InputStreamReader(stream, StandardCharsets.UTF_8).use { load(it) }
        }
    }

    @Test
    fun `detects macOS 27_3 System and App Protection Override era accurately`() {
        for (legacy in listOf("13.6", "14.7.1", "15.4", "26.2", "27.0", "27.2", "27.2.9", "", "invalid")) {
            assertFalse(
                MacosPermissionGuide.isSystemProtectionOverrideEra(legacy),
                "Expected legacy accessibility flow for os.version=$legacy",
            )
        }
        for (modern in listOf("27.3", "27.3.0", "27.3.1", "27.4", "28.0", "28.1.2")) {
            assertTrue(
                MacosPermissionGuide.isSystemProtectionOverrideEra(modern),
                "Expected macOS 27.3+ System & App Protection Override flow for os.version=$modern",
            )
        }
    }

    @Test
    fun `official macOS privacy deep-link URIs target System Override and Input Monitoring`() {
        assertEquals(
            "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_Accessibility",
            MacosPermissionGuide.PRIVACY_ACCESSIBILITY_URI,
        )
        assertEquals(
            "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_ListenEvent",
            MacosPermissionGuide.PRIVACY_INPUT_MONITORING_URI,
        )
    }

    @Test
    fun `runtime truth and startup recovery account for both App Control and Input Monitoring`() {
        val missingInputMonitoring =
            AccessibilityRuntimeTruth(
                savedEnabled = true,
                osGranted = true,
                hookRegistered = true,
                inputMonitoringGranted = false,
            )
        assertFalse(missingInputMonitoring.effective)
        assertTrue(missingInputMonitoring.needsOsPermission)
        assertFalse(missingInputMonitoring.needsHookRecovery)

        val bothGrantedHookInactive =
            AccessibilityRuntimeTruth(
                savedEnabled = true,
                osGranted = true,
                hookRegistered = false,
                inputMonitoringGranted = true,
            )
        assertFalse(bothGrantedHookInactive.effective)
        assertFalse(bothGrantedHookInactive.needsOsPermission)
        assertTrue(bothGrantedHookInactive.needsHookRecovery)

        assertTrue(
            shouldShowAccessibilityRecoveryOnStartup(
                isMacos = true,
                firstLaunch = false,
                accessibilityPermissions = true,
                inputMonitoringPermissions = false,
            ),
        )
        assertFalse(
            shouldShowAccessibilityRecoveryOnStartup(
                isMacos = true,
                firstLaunch = false,
                accessibilityPermissions = true,
                inputMonitoringPermissions = true,
            ),
        )
    }

    @Test
    fun `all 10 locales define non-blank macOS 27_3 permission guide keys`() {
        for (locale in allLocales) {
            val props = loadLocaleProperties(locale)
            for (key in requiredKeys) {
                val value = props.getProperty(key)
                assertTrue(
                    !value.isNullOrBlank(),
                    "Locale '$locale' missing or blank key '$key'",
                )
            }
        }
    }

    @Test
    fun `GrantAccessibilityDialogContent guides macOS 27_3 two-step flow and triggers callbacks`() {
        val zhProps = loadLocaleProperties("zh")
        var openedOverride = 0
        var openedInputMonitoring = 0
        var revealedApp = 0
        var restarted = 0
        val snapshot =
            MacosPermissionSnapshot(
                appControlGranted = false,
                inputMonitoringGranted = false,
                isSystemProtectionOverrideEra = true,
            )

        val scene =
            ImageComposeScene(width = 1360, height = 1400, density = Density(2f)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    GrantAccessibilityDialogContent(
                        snapshot = snapshot,
                        userOpenedSettings = false,
                        getText = { key -> zhProps.getProperty(key) ?: key },
                        onOpenAppControl = { openedOverride++ },
                        onOpenInputMonitoring = { openedInputMonitoring++ },
                        onRevealAppInFinder = { revealedApp++ },
                        onRestart = { restarted++ },
                        onCancel = {},
                    )
                }
            }
        try {
            scene.render()
            val dialogNode = requireNotNull(findByTag(scene, "macos_permission_guide_dialog"))
            assertNotNull(findByTag(scene, "macos_permission_273_badge"))
            val step1Btn = requireNotNull(findByTag(scene, "macos_permission_step1_btn"))
            val step2Btn = requireNotNull(findByTag(scene, "macos_permission_step2_btn"))
            val revealBtn = requireNotNull(findByTag(scene, "macos_permission_reveal_app_btn"))
            assertTrue(
                revealBtn.boundsInRoot.bottom <= dialogNode.boundsInRoot.bottom + 1f,
                "Reveal App button clipped below dialog bottom: " +
                    "revealBottom=${revealBtn.boundsInRoot.bottom}, dialogBottom=${dialogNode.boundsInRoot.bottom}",
            )
            click(step1Btn)
            click(step2Btn)
            click(revealBtn)

            assertEquals(1, openedOverride)
            assertEquals(1, openedInputMonitoring)
            assertEquals(1, revealedApp)
            assertEquals(0, restarted)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `renders macOS 27_3 guided permission dialog visual proofs in dark and light themes`() {
        val outDir = File("build/reports/vnext-ui").apply { mkdirs() }
        val zhProps = loadLocaleProperties("zh")
        val enProps = loadLocaleProperties("en")

        val scenarios =
            listOf(
                Triple("macos-27-3-permission-guide-zh-dark.png", zhProps, true),
                Triple("macos-27-3-permission-guide-en-light.png", enProps, false),
            )
        for ((fileName, props, isDark) in scenarios) {
            val scene =
                ImageComposeScene(width = 1360, height = 1400, density = Density(2f)) {
                    MaterialTheme(colorScheme = if (isDark) darkColorScheme() else lightColorScheme()) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .background(if (isDark) Color(0xFF141821) else Color(0xFFF1F5F9)),
                        ) {
                            GrantAccessibilityDialogContent(
                                snapshot =
                                    MacosPermissionSnapshot(
                                        appControlGranted = !isDark,
                                        inputMonitoringGranted = false,
                                        isSystemProtectionOverrideEra = true,
                                    ),
                                userOpenedSettings = !isDark,
                                getText = { key -> props.getProperty(key) ?: key },
                                onOpenAppControl = {},
                                onOpenInputMonitoring = {},
                                onRevealAppInFinder = {},
                                onRestart = {},
                                onCancel = {},
                            )
                        }
                    }
                }
            scene.render(0L)
            val bytes = scene.render(600_000_000L).encodeToData(EncodedImageFormat.PNG)?.bytes
            val dialogNode = requireNotNull(findByTag(scene, "macos_permission_guide_dialog"))
            val revealBtn = requireNotNull(findByTag(scene, "macos_permission_reveal_app_btn"))
            assertTrue(
                revealBtn.boundsInRoot.bottom <= dialogNode.boundsInRoot.bottom + 1f,
                "Reveal App button clipped in $fileName: " +
                    "revealBottom=${revealBtn.boundsInRoot.bottom}, dialogBottom=${dialogNode.boundsInRoot.bottom}",
            )
            scene.close()
            assertTrue(bytes != null && bytes.size > 4_000, "Expected rendered PNG for $fileName")
            File(outDir, fileName).writeBytes(bytes)
        }
    }

    private fun findByTag(
        scene: ImageComposeScene,
        tag: String,
    ): SemanticsNode? {
        fun search(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
            for (child in node.children) {
                search(child)?.let { return it }
            }
            return null
        }
        for (owner in scene.semanticsOwners) {
            search(owner.unmergedRootSemanticsNode)?.let { return it }
        }
        return null
    }

    private fun click(node: SemanticsNode) {
        val action =
            generateSequence(node) { it.parent }
                .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) }
        assertNotNull(action, "Node has no clickable ancestor")
        action.action?.invoke()
    }
}
