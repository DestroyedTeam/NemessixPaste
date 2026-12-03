package com.destroyedteam.nemessixpaste.platform.macos

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.PermissionGuideStep
import com.destroyedteam.nemessixpaste.ui.settings.AccessibilityRuntimeTruth
import com.destroyedteam.nemessixpaste.ui.settings.GrantAccessibilityDialogContent
import com.destroyedteam.nemessixpaste.ui.settings.PERMISSION_GUIDE_HUD_SIZE
import com.destroyedteam.nemessixpaste.ui.settings.PermissionGuideHudContent
import com.destroyedteam.nemessixpaste.ui.settings.computePermissionGuideHudPosition
import com.destroyedteam.nemessixpaste.ui.settings.resolveEffectivePermissionGuideStep
import com.destroyedteam.nemessixpaste.ui.shouldShowAccessibilityRecoveryOnStartup
import org.jetbrains.skia.EncodedImageFormat
import java.awt.Rectangle
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
            "macos_permission_hud_title",
            "macos_permission_hud_pill_step1_273",
            "macos_permission_hud_pill_step1_legacy",
            "macos_permission_hud_pill_step2",
            "macos_permission_hud_step1_273_a",
            "macos_permission_hud_step1_273_b",
            "macos_permission_hud_step1_273_c",
            "macos_permission_hud_step1_legacy_a",
            "macos_permission_hud_step1_legacy_b",
            "macos_permission_hud_step1_legacy_c",
            "macos_permission_hud_step2_a",
            "macos_permission_hud_step2_b",
            "macos_permission_hud_step2_c",
            "macos_permission_hud_status_listening",
            "macos_permission_hud_status_step1_done",
            "macos_permission_hud_status_ready",
            "macos_permission_hud_ready_title",
            "macos_permission_hud_ready_desc",
            "macos_permission_hud_reopen_btn",
            "macos_permission_hud_next_input_monitoring_btn",
            "macos_permission_hud_restart_apply_btn",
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

    @Test
    fun `parses System Settings window bounds and anchors floating HUD directly beneath it`() {
        assertEquals(MacScreenRect(360, 120, 715, 580), parseMacScreenRect("360,120,715,580"))
        assertEquals(MacScreenRect(-1200, 80, 715, 560), parseMacScreenRect(" -1200,80,715,560 "))
        assertNull(parseMacScreenRect(null))
        assertNull(parseMacScreenRect(""))
        assertNull(parseMacScreenRect("10,20,0,500"))
        assertNull(parseMacScreenRect("10,20,700"))

        val usable = Rectangle(0, 38, 1800, 1080)
        // Normal case: System Settings sits mid-screen, HUD docks horizontally centered 12dp below it.
        val docked =
            computePermissionGuideHudPosition(
                hudSize = PERMISSION_GUIDE_HUD_SIZE,
                usableBounds = usable,
                systemSettingsBounds = MacScreenRect(542, 140, 716, 560),
            ) as WindowPosition.Absolute
        assertEquals(542.dp, docked.x)
        assertEquals(712.dp, docked.y)

        // Tall System Settings touching the bottom: HUD clamps cleanly inside usable bounds above Dock.
        val clampedBottom =
            computePermissionGuideHudPosition(
                hudSize = PERMISSION_GUIDE_HUD_SIZE,
                usableBounds = usable,
                systemSettingsBounds = MacScreenRect(542, 300, 716, 780),
            ) as WindowPosition.Absolute
        assertEquals((38 + 1080 - 216 - 16).dp, clampedBottom.y)

        // Edge clamp on narrow left-side placement.
        val clampedLeft =
            computePermissionGuideHudPosition(
                hudSize = PERMISSION_GUIDE_HUD_SIZE,
                usableBounds = usable,
                systemSettingsBounds = MacScreenRect(0, 140, 500, 520),
            ) as WindowPosition.Absolute
        assertEquals(16.dp, clampedLeft.x)

        // Fallback when System Settings is not visible yet: bottom-center of usable display.
        val fallback =
            computePermissionGuideHudPosition(
                hudSize = PERMISSION_GUIDE_HUD_SIZE,
                usableBounds = usable,
                systemSettingsBounds = null,
            ) as WindowPosition.Absolute
        assertEquals(((1800 - 716) / 2).dp, fallback.x)
        assertEquals((38 + 1080 - 216 - 28).dp, fallback.y)
    }

    @Test
    fun `floating companion HUD auto-advances from Step 1 to Step 2 and triggers live actions`() {
        val step1Missing =
            MacosPermissionSnapshot(
                appControlGranted = false,
                inputMonitoringGranted = false,
                isSystemProtectionOverrideEra = true,
            )
        val step1Granted =
            MacosPermissionSnapshot(
                appControlGranted = true,
                inputMonitoringGranted = false,
                isSystemProtectionOverrideEra = true,
            )
        val bothGranted =
            MacosPermissionSnapshot(
                appControlGranted = true,
                inputMonitoringGranted = true,
                isSystemProtectionOverrideEra = true,
            )

        assertEquals(
            PermissionGuideStep.APP_CONTROL,
            resolveEffectivePermissionGuideStep(PermissionGuideStep.APP_CONTROL, step1Missing),
        )
        assertEquals(
            PermissionGuideStep.INPUT_MONITORING,
            resolveEffectivePermissionGuideStep(PermissionGuideStep.APP_CONTROL, step1Granted),
        )
        assertEquals(
            PermissionGuideStep.APP_CONTROL,
            resolveEffectivePermissionGuideStep(
                PermissionGuideStep.INPUT_MONITORING,
                step1Missing.copy(inputMonitoringGranted = true),
            ),
        )

        val zhProps = loadLocaleProperties("zh")

        // Verify Step 1 HUD actions and zero-clipping bounds.
        var step2Clicks = 0
        var reopenClicks = 0
        var revealClicks = 0
        var dismissClicks = 0
        val scene1 =
            ImageComposeScene(
                width = (PERMISSION_GUIDE_HUD_SIZE.width.value * 2).toInt(),
                height = (PERMISSION_GUIDE_HUD_SIZE.height.value * 2).toInt(),
                density = Density(2f),
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    PermissionGuideHudContent(
                        snapshot = step1Missing,
                        focusedStep = PermissionGuideStep.APP_CONTROL,
                        openedInputMonitoring = false,
                        isDark = true,
                        getText = { key -> zhProps.getProperty(key) ?: key },
                        onSelectStep1 = {},
                        onSelectStep2 = { step2Clicks++ },
                        onReopenActivePane = { reopenClicks++ },
                        onRevealAppInFinder = { revealClicks++ },
                        onRestart = {},
                        onDismiss = { dismissClicks++ },
                    )
                }
            }
        try {
            scene1.render()
            val root = requireNotNull(findByTag(scene1, "macos_permission_hud_root"))
            val primaryBtn = requireNotNull(findByTag(scene1, "macos_permission_hud_primary_btn"))
            val reopenBtn = requireNotNull(findByTag(scene1, "macos_permission_hud_reopen_btn"))
            val revealBtn = requireNotNull(findByTag(scene1, "macos_permission_hud_reveal_btn"))
            val closeBtn = requireNotNull(findByTag(scene1, "macos_permission_hud_close_btn"))
            assertNotNull(findByTag(scene1, "macos_permission_hud_microsteps"))
            assertTrue(
                primaryBtn.boundsInRoot.bottom <= root.boundsInRoot.bottom + 1f &&
                    primaryBtn.boundsInRoot.right <= root.boundsInRoot.right + 1f,
                "Primary HUD button clipped: primary=${primaryBtn.boundsInRoot}, root=${root.boundsInRoot}",
            )
            click(primaryBtn)
            click(reopenBtn)
            click(revealBtn)
            click(closeBtn)
            assertEquals(1, step2Clicks)
            assertEquals(1, reopenClicks)
            assertEquals(1, revealClicks)
            assertEquals(1, dismissClicks)
        } finally {
            scene1.close()
        }

        // Verify Step 2 (after opening Input Monitoring) promotes Restart to Apply, and allGranted shows ready banner.
        var restartClicks = 0
        val scene2 =
            ImageComposeScene(
                width = (PERMISSION_GUIDE_HUD_SIZE.width.value * 2).toInt(),
                height = (PERMISSION_GUIDE_HUD_SIZE.height.value * 2).toInt(),
                density = Density(2f),
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    PermissionGuideHudContent(
                        snapshot = step1Granted,
                        focusedStep = PermissionGuideStep.INPUT_MONITORING,
                        openedInputMonitoring = true,
                        isDark = true,
                        getText = { key -> zhProps.getProperty(key) ?: key },
                        onSelectStep1 = {},
                        onSelectStep2 = {},
                        onReopenActivePane = {},
                        onRevealAppInFinder = {},
                        onRestart = { restartClicks++ },
                        onDismiss = {},
                    )
                }
            }
        try {
            scene2.render()
            click(requireNotNull(findByTag(scene2, "macos_permission_hud_primary_btn")))
            assertEquals(1, restartClicks)
        } finally {
            scene2.close()
        }

        var readyRestartClicks = 0
        val sceneReady =
            ImageComposeScene(
                width = (PERMISSION_GUIDE_HUD_SIZE.width.value * 2).toInt(),
                height = (PERMISSION_GUIDE_HUD_SIZE.height.value * 2).toInt(),
                density = Density(2f),
            ) {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    PermissionGuideHudContent(
                        snapshot = bothGranted,
                        focusedStep = PermissionGuideStep.INPUT_MONITORING,
                        openedInputMonitoring = true,
                        isDark = false,
                        getText = { key -> zhProps.getProperty(key) ?: key },
                        onSelectStep1 = {},
                        onSelectStep2 = {},
                        onReopenActivePane = {},
                        onRevealAppInFinder = {},
                        onRestart = { readyRestartClicks++ },
                        onDismiss = {},
                    )
                }
            }
        try {
            sceneReady.render()
            assertNotNull(findByTag(sceneReady, "macos_permission_hud_ready_banner"))
            click(requireNotNull(findByTag(sceneReady, "macos_permission_hud_primary_btn")))
            assertEquals(1, readyRestartClicks)
        } finally {
            sceneReady.close()
        }
    }

    @Test
    fun `renders live floating companion HUD anchored beneath macOS 27_3 System Settings proofs`() {
        val outDir = File("build/reports/vnext-ui").apply { mkdirs() }
        val zhProps = loadLocaleProperties("zh")
        val enProps = loadLocaleProperties("en")

        data class HudProofCase(
            val fileName: String,
            val props: Properties,
            val isDark: Boolean,
            val snapshot: MacosPermissionSnapshot,
            val focusedStep: PermissionGuideStep,
            val openedInputMonitoring: Boolean,
            val mockPaneTitle: String,
            val mockPaneSubtitle: String,
        )

        val cases =
            listOf(
                HudProofCase(
                    fileName = "macos-27-3-live-hud-step1-zh-dark.png",
                    props = zhProps,
                    isDark = true,
                    snapshot = MacosPermissionSnapshot(false, false, true),
                    focusedStep = PermissionGuideStep.APP_CONTROL,
                    openedInputMonitoring = false,
                    mockPaneTitle = "System & App Protection Override",
                    mockPaneSubtitle =
                        "Apps that override system and app protections can fully control your Mac and apps.",
                ),
                HudProofCase(
                    fileName = "macos-27-3-live-hud-step2-zh-dark.png",
                    props = zhProps,
                    isDark = true,
                    snapshot = MacosPermissionSnapshot(true, false, true),
                    focusedStep = PermissionGuideStep.INPUT_MONITORING,
                    openedInputMonitoring = true,
                    mockPaneTitle = "输入监控",
                    mockPaneSubtitle = "即使正在使用其他应用程序，也允许下面的应用程序监控键盘输入。",
                ),
                HudProofCase(
                    fileName = "macos-27-3-live-hud-en-light.png",
                    props = enProps,
                    isDark = false,
                    snapshot = MacosPermissionSnapshot(true, false, true),
                    focusedStep = PermissionGuideStep.INPUT_MONITORING,
                    openedInputMonitoring = false,
                    mockPaneTitle = "System & App Protection Override",
                    mockPaneSubtitle = "NemessixPaste — Control your entire Mac and all apps",
                ),
            )

        for (c in cases) {
            val scene =
                ImageComposeScene(width = 1560, height = 1120, density = Density(2f)) {
                    MaterialTheme(colorScheme = if (c.isDark) darkColorScheme() else lightColorScheme()) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .background(if (c.isDark) Color(0xFF0E131D) else Color(0xFFE6ECF5)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                MockSystemSettingsCard(
                                    isDark = c.isDark,
                                    paneTitle = c.mockPaneTitle,
                                    paneSubtitle = c.mockPaneSubtitle,
                                    step1Granted = c.snapshot.appControlGranted,
                                )
                                Box(
                                    modifier =
                                        Modifier
                                            .width(PERMISSION_GUIDE_HUD_SIZE.width)
                                            .height(PERMISSION_GUIDE_HUD_SIZE.height),
                                ) {
                                    PermissionGuideHudContent(
                                        snapshot = c.snapshot,
                                        focusedStep = c.focusedStep,
                                        openedInputMonitoring = c.openedInputMonitoring,
                                        isDark = c.isDark,
                                        getText = { key -> c.props.getProperty(key) ?: key },
                                        onSelectStep1 = {},
                                        onSelectStep2 = {},
                                        onReopenActivePane = {},
                                        onRevealAppInFinder = {},
                                        onRestart = {},
                                        onDismiss = {},
                                    )
                                }
                            }
                        }
                    }
                }
            scene.render(0L)
            val bytes = scene.render(600_000_000L).encodeToData(EncodedImageFormat.PNG)?.bytes
            val root = requireNotNull(findByTag(scene, "macos_permission_hud_root"))
            val primaryBtn = requireNotNull(findByTag(scene, "macos_permission_hud_primary_btn"))
            val closeBtn = requireNotNull(findByTag(scene, "macos_permission_hud_close_btn"))
            val pill2 = requireNotNull(findByTag(scene, "macos_permission_hud_pill_2"))
            assertTrue(
                primaryBtn.boundsInRoot.bottom <= root.boundsInRoot.bottom + 1f &&
                    primaryBtn.boundsInRoot.right <= root.boundsInRoot.right + 1f,
                "HUD primary button clipped in ${c.fileName}",
            )
            assertTrue(
                closeBtn.boundsInRoot.right <= root.boundsInRoot.right + 1f &&
                    closeBtn.boundsInRoot.width >= 20f,
                "HUD close button clipped in ${c.fileName}: close=${closeBtn.boundsInRoot}, root=${root.boundsInRoot}",
            )
            assertTrue(
                pill2.boundsInRoot.right <= closeBtn.boundsInRoot.left + 1f,
                "HUD pill 2 collided with close button in ${c.fileName}",
            )
            scene.close()
            assertTrue(bytes != null && bytes.size > 6_000, "Expected rendered PNG for ${c.fileName}")
            File(outDir, c.fileName).writeBytes(bytes)
        }
    }

    @Composable
    private fun MockSystemSettingsCard(
        isDark: Boolean,
        paneTitle: String,
        paneSubtitle: String,
        step1Granted: Boolean,
    ) {
        val bg = if (isDark) Color(0xFF1F242E) else Color(0xFFF8FAFC)
        val sidebar = if (isDark) Color(0xFF191D26) else Color(0xFFEEF2F7)
        val border = if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.10f)
        val titleColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
        val muted = if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = bg,
            border = BorderStroke(1.dp, border),
            modifier = Modifier.width(716.dp).height(268.dp),
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier =
                        Modifier
                            .width(196.dp)
                            .fillMaxSize()
                            .background(sidebar)
                            .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFFF5F57)))
                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFFEBC2E)))
                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF28C840)))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("System Settings", style = MaterialTheme.typography.labelMedium, color = muted)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Privacy & Security",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                    Text("Desktop & Dock", style = MaterialTheme.typography.bodySmall, color = muted)
                    Text("Keyboard", style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Column(
                    modifier = Modifier.weight(1f).fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = paneTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = titleColor,
                    )
                    Text(
                        text = paneSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isDark) Color.White.copy(alpha = 0.05f) else Color.White,
                        border = BorderStroke(1.dp, border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "NemessixPaste",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = titleColor,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (step1Granted) "Allowed" else "Not Allowed",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (step1Granted) Color(0xFF16A34A) else muted,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFE2E8F0),
                        ) {
                            Text(
                                " + ",
                                color = titleColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFE2E8F0),
                        ) {
                            Text(
                                " − ",
                                color = titleColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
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
