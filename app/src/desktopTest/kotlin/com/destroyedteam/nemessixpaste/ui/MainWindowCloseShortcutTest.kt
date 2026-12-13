package com.destroyedteam.nemessixpaste.ui

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import javax.swing.JComponent
import javax.swing.JRootPane
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MainWindowCloseShortcutTest {

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun `handleMainWindowCloseShortcut honors blocking modal guard and exact macOS Cmd+W key-down`() {
        var hideCount = 0

        fun press(
            isMac: Boolean = true,
            type: KeyEventType = KeyEventType.KeyDown,
            key: Key = Key.W,
            meta: Boolean = true,
            shift: Boolean = false,
            alt: Boolean = false,
            ctrl: Boolean = false,
            hasBlockingModal: Boolean? = null,
        ): Boolean {
            val event =
                KeyEvent(
                    key,
                    type,
                    isMetaPressed = meta,
                    isShiftPressed = shift,
                    isAltPressed = alt,
                    isCtrlPressed = ctrl,
                )
            return if (hasBlockingModal == null) {
                handleMainWindowCloseShortcut(isMac, event, { hideCount++ })
            } else {
                handleMainWindowCloseShortcut(
                    isMac = isMac,
                    event = event,
                    hideMainWindow = { hideCount++ },
                    hasBlockingModal = hasBlockingModal,
                )
            }
        }

        assertFalse(press(isMac = false))
        assertFalse(press(type = KeyEventType.KeyUp))
        assertFalse(press(key = Key.Q))
        assertFalse(press(meta = false))
        assertFalse(press(shift = true))
        assertFalse(press(alt = true))
        assertFalse(press(ctrl = true))
        assertFalse(press(hasBlockingModal = true))
        assertEquals(0, hideCount)

        assertTrue(press())
        assertEquals(1, hideCount)

        assertTrue(press(hasBlockingModal = false))
        assertEquals(2, hideCount)
    }

    @Test
    fun `dispatchMacCommandWFromMenu routes Cmd+W to focused window without interfering with modals or dialogs`() {
        var mainHidden = 0
        var searchDismissed = 0

        fun dispatch(
            mainWindowVisible: Boolean,
            mainWindowFocused: Boolean,
            mainWindowHasBlockingModal: Boolean = false,
            searchWindowVisible: Boolean = false,
            searchWindowFocused: Boolean = false,
        ): Boolean =
            dispatchMacCommandWFromMenu(
                mainWindowVisible = mainWindowVisible,
                mainWindowFocused = mainWindowFocused,
                mainWindowHasBlockingModal = mainWindowHasBlockingModal,
                searchWindowVisible = searchWindowVisible,
                searchWindowFocused = searchWindowFocused,
                onHideMainWindow = { mainHidden++ },
                onDismissSearchWindow = { searchDismissed++ },
            )

        // 1. Focused MainWindow without blocking modal hides MainWindow and does not touch SearchWindow.
        assertTrue(
            dispatch(
                mainWindowVisible = true,
                mainWindowFocused = true,
                mainWindowHasBlockingModal = false,
            ),
        )
        assertEquals(1, mainHidden)
        assertEquals(0, searchDismissed)

        // Non-focused SearchWindow preview open while MainWindow holds focus still hides MainWindow.
        assertTrue(
            dispatch(
                mainWindowVisible = true,
                mainWindowFocused = true,
                mainWindowHasBlockingModal = false,
                searchWindowVisible = true,
                searchWindowFocused = false,
            ),
        )
        assertEquals(2, mainHidden)
        assertEquals(0, searchDismissed)

        // 2. Focused MainWindow WITH blocking modal (GrantAccessibilityDialog / InstallCliDialog) does NOT hide.
        assertFalse(
            dispatch(
                mainWindowVisible = true,
                mainWindowFocused = true,
                mainWindowHasBlockingModal = true,
            ),
        )
        assertEquals(2, mainHidden)
        assertEquals(0, searchDismissed)

        // 3. Focused SearchWindow (even while MainWindow is visible behind it) dismisses SearchWindow only.
        assertTrue(
            dispatch(
                mainWindowVisible = true,
                mainWindowFocused = false,
                mainWindowHasBlockingModal = true,
                searchWindowVisible = true,
                searchWindowFocused = true,
            ),
        )
        assertEquals(2, mainHidden)
        assertEquals(1, searchDismissed)

        // 4. Separate child JDialog / auxiliary window focused (neither MainWindow nor SearchWindow focused) -> no-op.
        assertFalse(
            dispatch(
                mainWindowVisible = true,
                mainWindowFocused = false,
                searchWindowVisible = false,
                searchWindowFocused = false,
            ),
        )
        assertEquals(2, mainHidden)
        assertEquals(1, searchDismissed)

        // 5. Hidden windows -> no-op even if stale focus flags were true.
        assertFalse(
            dispatch(
                mainWindowVisible = false,
                mainWindowFocused = true,
                searchWindowVisible = false,
                searchWindowFocused = true,
            ),
        )
        assertEquals(2, mainHidden)
        assertEquals(1, searchDismissed)
    }

    @Test
    fun `installMacMainWindowCloseKeyBinding binds exact Cmd+W on JRootPane guards execution and cleans up`() {
        SwingUtilities.invokeAndWait {
            val rootPane = JRootPane()
            val inputMap = rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            val actionMap = rootPane.actionMap

            val cmdW = KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_W, InputEvent.META_DOWN_MASK)
            val cmdShiftW =
                KeyStroke.getKeyStroke(
                    java.awt.event.KeyEvent.VK_W,
                    InputEvent.META_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK,
                )
            val cmdAltW =
                KeyStroke.getKeyStroke(
                    java.awt.event.KeyEvent.VK_W,
                    InputEvent.META_DOWN_MASK or InputEvent.ALT_DOWN_MASK,
                )
            val cmdCtrlW =
                KeyStroke.getKeyStroke(
                    java.awt.event.KeyEvent.VK_W,
                    InputEvent.META_DOWN_MASK or InputEvent.CTRL_DOWN_MASK,
                )
            val cmdWRelease =
                KeyStroke.getKeyStroke(
                    java.awt.event.KeyEvent.VK_W,
                    InputEvent.META_DOWN_MASK,
                    true,
                )

            var allowHandle = false
            var hideCount = 0
            val dispose =
                installMacMainWindowCloseKeyBinding(
                    rootPane = rootPane,
                    shouldHandle = { allowHandle },
                    onHideMainWindow = { hideCount++ },
                )

            val actionKey = assertNotNull(inputMap.get(cmdW), "Cmd+W must be bound in WHEN_IN_FOCUSED_WINDOW")
            val boundAction = assertNotNull(actionMap.get(actionKey), "Cmd+W action key must map to a Swing Action")

            // Extra modifiers and key-release must NOT be bound.
            assertNull(inputMap.get(cmdShiftW))
            assertNull(inputMap.get(cmdAltW))
            assertNull(inputMap.get(cmdCtrlW))
            assertNull(inputMap.get(cmdWRelease))

            val awtKeyEvent =
                java.awt.event.KeyEvent(
                    rootPane,
                    java.awt.event.KeyEvent.KEY_PRESSED,
                    1_000L,
                    InputEvent.META_DOWN_MASK,
                    java.awt.event.KeyEvent.VK_W,
                    'w',
                )

            // When shouldHandle() == false, neither SwingUtilities.notifyAction nor actionPerformed hides the window.
            assertFalse(
                SwingUtilities.notifyAction(
                    boundAction,
                    cmdW,
                    awtKeyEvent,
                    rootPane,
                    JComponent.WHEN_IN_FOCUSED_WINDOW,
                ),
            )
            boundAction.actionPerformed(ActionEvent(rootPane, ActionEvent.ACTION_PERFORMED, "w"))
            assertEquals(0, hideCount)

            // When shouldHandle() == true, firing the bound Swing Action hides the window.
            allowHandle = true
            assertTrue(
                SwingUtilities.notifyAction(
                    boundAction,
                    cmdW,
                    awtKeyEvent,
                    rootPane,
                    JComponent.WHEN_IN_FOCUSED_WINDOW,
                ),
            )
            assertEquals(1, hideCount)

            boundAction.actionPerformed(ActionEvent(rootPane, ActionEvent.ACTION_PERFORMED, "w"))
            assertEquals(2, hideCount)

            // Disposer removes both InputMap keystroke and ActionMap entry cleanly and is idempotent.
            dispose()
            assertNull(inputMap.get(cmdW))
            assertNull(actionMap.get(actionKey))
            dispose()
            assertNull(inputMap.get(cmdW))
            assertNull(actionMap.get(actionKey))
        }
    }
}
