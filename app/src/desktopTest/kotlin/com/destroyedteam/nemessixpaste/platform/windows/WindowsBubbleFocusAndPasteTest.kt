package com.destroyedteam.nemessixpaste.platform.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.BubbleWindowShell
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangOptionsState
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangPanel
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.NemessixPasteColor
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class WindowsBubbleFocusAndPasteTest {
    private val mainTitle = "NemessixPaste"
    private val searchTitle = "NemessixPaste Search"
    private val bubbleTitle = "NemessixPaste Editor"
    private val permissionHudTitle = "NemessixPaste Permission Guide"

    @Test
    fun `isIgnoredNemessixWindowTitle excludes all four NemessixPaste surfaces and retains external apps`() {
        val ignoredTitles =
            listOf(
                "NemessixPaste",
                "NemessixPaste Search",
                "NemessixPaste Editor",
                "NemessixPaste Permission Guide",
                "  NemessixPaste Editor  ",
            )
        for (title in ignoredTitles) {
            assertTrue(
                isIgnoredNemessixWindowTitle(
                    title = title,
                    mainWindowTitle = mainTitle,
                    searchWindowTitle = searchTitle,
                    bubbleWindowTitle = bubbleTitle,
                    permissionGuideHudTitle = permissionHudTitle,
                ),
                "Expected NemessixPaste surface '$title' to be excluded from lastWinAppInfo",
            )
        }

        val externalTitles =
            listOf(
                "Notepad",
                "Microsoft Edge",
                "WeChat",
                "Visual Studio Code",
                "",
                "   ",
            )
        for (title in externalTitles) {
            assertFalse(
                isIgnoredNemessixWindowTitle(
                    title = title,
                    mainWindowTitle = mainTitle,
                    searchWindowTitle = searchTitle,
                    bubbleWindowTitle = bubbleTitle,
                    permissionGuideHudTitle = permissionHudTitle,
                ),
                "Expected external window title '$title' not to be excluded",
            )
        }
    }

    @Test
    fun `updateWindowsNoActivateExStyle sets and clears only WS_EX_NOACTIVATE while preserving other flags`() {
        val wsExTopmost = 0x00000008
        val wsExLayered = 0x00080000
        val baseStyle = WS_EX_TOOLWINDOW or wsExTopmost or wsExLayered

        val passiveStyle = updateWindowsNoActivateExStyle(baseStyle, noActivate = true)
        assertEquals(baseStyle or WS_EX_NOACTIVATE, passiveStyle)
        assertTrue((passiveStyle and WS_EX_NOACTIVATE) != 0)
        assertTrue((passiveStyle and WS_EX_TOOLWINDOW) != 0)
        assertEquals(wsExTopmost or wsExLayered, passiveStyle and (wsExTopmost or wsExLayered))
        assertEquals(passiveStyle, updateWindowsNoActivateExStyle(passiveStyle, noActivate = true))

        val interactiveStyle = updateWindowsNoActivateExStyle(passiveStyle, noActivate = false)
        assertEquals(baseStyle, interactiveStyle)
        assertEquals(0, interactiveStyle and WS_EX_NOACTIVATE)
        assertTrue((interactiveStyle and WS_EX_TOOLWINDOW) != 0)
        assertEquals(wsExTopmost or wsExLayered, interactiveStyle and (wsExTopmost or wsExLayered))
        assertEquals(baseStyle, updateWindowsNoActivateExStyle(baseStyle, noActivate = false))
    }

    @Test
    fun `hideWindowsAndRestoreTarget hides bubble before search deduplicates handles and propagates result`() {
        val bubbleHwnd = HWND(Pointer.createConstant(0x1010L))
        val duplicateBubbleHwnd = HWND(Pointer.createConstant(0x1010L))
        val searchHwnd = HWND(Pointer.createConstant(0x2020L))
        val zeroHwnd = HWND()
        val targetHwnd = HWND(Pointer.createConstant(0x3030L))

        val steps = mutableListOf<String>()
        val restored =
            hideWindowsAndRestoreTarget(
                windowsToHide = listOf(null, zeroHwnd, bubbleHwnd, duplicateBubbleHwnd, searchHwnd),
                previousHwnd = targetHwnd,
                hideWindow = { hwnd ->
                    steps += "hide:${Pointer.nativeValue(hwnd.pointer)}"
                },
                restoreTarget = { hwnd ->
                    steps += "restore:${hwnd?.pointer?.let(Pointer::nativeValue)}"
                    true
                },
            )
        assertTrue(restored)
        assertEquals(
            listOf(
                "hide:${0x1010L}",
                "hide:${0x2020L}",
                "restore:${0x3030L}",
            ),
            steps,
        )

        val failedSteps = mutableListOf<String>()
        val failedRestore =
            hideWindowsAndRestoreTarget(
                windowsToHide = listOf(bubbleHwnd, searchHwnd),
                previousHwnd = null,
                hideWindow = { hwnd ->
                    failedSteps += "hide:${Pointer.nativeValue(hwnd.pointer)}"
                },
                restoreTarget = { hwnd ->
                    failedSteps += "restore:${hwnd?.pointer?.let(Pointer::nativeValue)}"
                    false
                },
            )
        assertFalse(failedRestore)
        assertEquals(
            listOf(
                "hide:${0x1010L}",
                "hide:${0x2020L}",
                "restore:null",
            ),
            failedSteps,
        )
    }

    @Test
    fun `BubbleWindowShell on Windows 200 percent HiDPI renders inner content on the very first frame`() {
        val cw = copywriterFor("en")
        val markerColor = Color(0xFFE11D48)
        for (dark in listOf(false, true)) {
            val theme = ThemeState.createThemeState(NemessixPasteColor, false, dark, false)
            var visibleState by mutableStateOf(true)
            var generationState by mutableStateOf(1L)
            val opts = BigBangOptionsState()
            val scene =
                edt {
                    ImageComposeScene(width = 1152, height = 736, density = Density(2f)) {
                        CompositionLocalProvider(
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(dark),
                            LocalSearchShelfReducedMotion provides false,
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                BubbleWindowShell(
                                    visible = visibleState,
                                    pasteId = 42L,
                                    loading = false,
                                    hasData = true,
                                    typeLabel = "Text",
                                    cardPositionNumber = 1,
                                    activeTab = BubbleWindowTab.BIG_BANG,
                                    onActiveTabChange = {},
                                    canBigBang = true,
                                    canInspect = false,
                                    canEdit = true,
                                    subItemCount = 0,
                                    copywriter = cw,
                                    bigBangOptionsState = opts,
                                    bigBangOptionsExpanded = false,
                                    onBigBangOptionsExpandedChange = {},
                                    onEscape = {},
                                    beaconFraction = 0.5f,
                                    isMac = false,
                                    isWindows = true,
                                    reducedMotion = false,
                                    showGeneration = generationState,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .background(markerColor),
                                    )
                                }
                            }
                        }
                    }
                }
            try {
                val initialCenterRgb =
                    edt {
                        val firstFrame = scene.render(0L)
                        try {
                            readCenterRgb(firstFrame)
                        } finally {
                            firstFrame.close()
                        }
                    }
                assertFullOpacityMarkerRgb(
                    rgb = initialCenterRgb,
                    message =
                        "Windows 200% HiDPI frame 0 (dark=$dark) must render inner content immediately",
                )

                // Simulate hiding on a non-bubble card and re-showing on a new card without advancing 120 ms.
                edt {
                    visibleState = false
                    Snapshot.sendApplyNotifications()
                    scene.render(20_000_000L).close()
                    visibleState = true
                    generationState++
                    Snapshot.sendApplyNotifications()
                }
                val reshowFirstFrameRgb =
                    edt {
                        val reshowFrame = scene.render(21_000_000L)
                        try {
                            readCenterRgb(reshowFrame)
                        } finally {
                            reshowFrame.close()
                        }
                    }
                assertFullOpacityMarkerRgb(
                    rgb = reshowFirstFrameRgb,
                    message =
                        "Windows 200% HiDPI re-show frame 0 (dark=$dark) must not snap inner content to alpha=0f",
                )
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun `BigBangPanel opened passively acquires focus on user click and handles Enter and Ctrl+C`() {
        val sample = "Windows passive bubble paste 2026"
        val cw = copywriterFor("en")
        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        var copiedText: String? = null
        val pastedEvents = mutableListOf<Pair<String, Boolean>>()
        var interactCount = 0
        var triggerState by mutableStateOf(0)

        val unfocusedWindowInfo =
            object : WindowInfo {
                override val isWindowFocused: Boolean = false
            }

        val scene =
            edt {
                ImageComposeScene(width = 1032, height = 580, density = Density(2f)) {
                    CompositionLocalProvider(
                        LocalWindowInfo provides unfocusedWindowInfo,
                        LocalThemeState provides theme,
                        LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    ) {
                        MaterialTheme(colorScheme = theme.colorScheme) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = AppUIColors.searchCardBackground,
                            ) {
                                Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                                    BigBangPanel(
                                        sourceText = sample,
                                        copywriter = cw,
                                        isMac = false,
                                        requestInitialFocus = false,
                                        focusRequestTrigger = triggerState,
                                        onUserInteract = {
                                            interactCount++
                                            triggerState++
                                        },
                                        onPaste = { pastedEvents += it to false },
                                        onPasteWithSelectionState = { text, hasSelection ->
                                            pastedEvents += text to hasSelection
                                        },
                                        onCopy = { copiedText = it },
                                        onSaveAsClip = {},
                                        onOpenUrl = {},
                                        onClose = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        try {
            await(scene) { findByTag(scene, "bigbang_paste_btn") != null }
            edt {
                scene.render(System.nanoTime()).close()
                // Before user interaction, passive auto-bubble must not steal focus or handle Enter.
                scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            }
            assertEquals(0, interactCount)
            assertTrue(pastedEvents.isEmpty(), "Passive BigBangPanel must not consume Enter before user interaction")

            edt {
                val clickPos = Offset(120f, 200f)
                scene.sendPointerEvent(PointerEventType.Press, clickPos)
                scene.sendPointerEvent(PointerEventType.Release, clickPos)
                Snapshot.sendApplyNotifications()
                scene.render(System.nanoTime()).close()
                assertTrue(
                    scene.sendKeyEvent(
                        KeyEvent(
                            Key.C,
                            KeyEventType.KeyDown,
                            isCtrlPressed = true,
                        ),
                    ),
                )
                assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
            }
            assertTrue(interactCount >= 1, "Clicking passive BigBangPanel must notify onUserInteract")
            assertEquals(sample, copiedText)
            assertEquals(listOf(sample to false), pastedEvents)
        } finally {
            edt { scene.close() }
        }
    }

    @Test
    fun `BigBangPanel opened passively acquires focus when focusRequestTrigger increments`() {
        val sample = "Header interaction focus trigger"
        val cw = copywriterFor("en")
        val theme = ThemeState.createThemeState(NemessixPasteColor, false, false, false)
        val pastedEvents = mutableListOf<Pair<String, Boolean>>()
        var triggerState by mutableStateOf(0)

        val unfocusedWindowInfo =
            object : WindowInfo {
                override val isWindowFocused: Boolean = false
            }

        val scene =
            edt {
                ImageComposeScene(width = 516, height = 290, density = Density(1f)) {
                    CompositionLocalProvider(
                        LocalWindowInfo provides unfocusedWindowInfo,
                        LocalThemeState provides theme,
                        LocalThemeExtState provides ThemeExt.buildThemeExt(false),
                    ) {
                        MaterialTheme(colorScheme = theme.colorScheme) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = AppUIColors.searchCardBackground,
                            ) {
                                Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                                    BigBangPanel(
                                        sourceText = sample,
                                        copywriter = cw,
                                        isMac = false,
                                        requestInitialFocus = false,
                                        focusRequestTrigger = triggerState,
                                        onPaste = { pastedEvents += it to false },
                                        onPasteWithSelectionState = { text, hasSelection ->
                                            pastedEvents += text to hasSelection
                                        },
                                        onCopy = {},
                                        onSaveAsClip = {},
                                        onOpenUrl = {},
                                        onClose = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        try {
            await(scene) { findByTag(scene, "bigbang_paste_btn") != null }
            edt {
                triggerState = 1
                Snapshot.sendApplyNotifications()
                scene.render(System.nanoTime()).close()
                assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
            }
            assertEquals(listOf(sample to false), pastedEvents)
        } finally {
            edt { scene.close() }
        }
    }

    private fun readCenterRgb(image: Image): Int =
        Bitmap().use { bitmap ->
            bitmap.allocPixels(image.imageInfo)
            image.readPixels(bitmap)
            bitmap.getColor(image.width / 2, image.height / 2) and 0x00FFFFFF
        }

    private fun assertFullOpacityMarkerRgb(
        rgb: Int,
        message: String,
    ) {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        assertTrue(
            r in 0xDF..0xE3 && g in 0x1B..0x1F && b in 0x46..0x4A,
            "$message (actual rgb=0x${rgb.toString(16).padStart(6, '0')})",
        )
    }

    private fun copywriterFor(lang: String): GlobalCopywriter {
        val catalog = DesktopCopywriter(lang)
        return mockk {
            every { getText(any()) } answers { catalog.getText(firstArg()) }
        }
    }

    private fun <T> edt(block: () -> T): T {
        var result: T? = null
        var error: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            }
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun await(
        scene: ImageComposeScene,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 4_000_000_000L
        while (System.nanoTime() < deadline) {
            val matched =
                edt {
                    Snapshot.sendApplyNotifications()
                    scene.render(System.nanoTime()).close()
                    predicate()
                }
            if (matched) return
            Thread.sleep(16)
        }
        error("Timed out awaiting Compose scene condition")
    }

    private fun allNodes(scene: ImageComposeScene): List<SemanticsNode> {
        val out = mutableListOf<SemanticsNode>()

        fun visit(node: SemanticsNode) {
            out.add(node)
            node.children.forEach(::visit)
        }
        scene.semanticsOwners.forEach { owner -> visit(owner.unmergedRootSemanticsNode) }
        return out
    }

    private fun findByTag(
        scene: ImageComposeScene,
        tag: String,
    ): SemanticsNode? = allNodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
}
