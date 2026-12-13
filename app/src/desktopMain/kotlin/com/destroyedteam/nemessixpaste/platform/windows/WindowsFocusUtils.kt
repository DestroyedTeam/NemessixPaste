package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.ULONG_PTR
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinDef.DWORD
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.WORD
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.WinUser.GUITHREADINFO
import com.sun.jna.platform.win32.WinUser.INPUT
import com.sun.jna.platform.win32.WinUser.SW_HIDE
import com.sun.jna.platform.win32.WinUser.SW_RESTORE
import com.sun.jna.ptr.IntByReference
import io.github.oshai.kotlinlogging.KotlinLogging

object WindowsFocusUtils {

    private val logger = KotlinLogging.logger {}

    private val user32: User32 by lazy { User32.INSTANCE }

    private val hwndTopmost = HWND(Pointer.createConstant(-1L))
    private val hwndNoTopmost = HWND(Pointer.createConstant(-2L))

    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOMOVE = 0x0002
    private const val SWP_SHOWWINDOW = 0x0040

    @Synchronized
    fun bringToFront(
        prevThreadId: Int?,
        searchWindow: HWND?,
        onForegroundConfirmed: (() -> Unit)? = null,
    ): Boolean {
        val handle = searchWindow?.takeIf { user32.IsWindow(it) } ?: return false
        val targetIdentity = windowIdentity(handle) ?: return false
        val callerThreadId = Kernel32.INSTANCE.GetCurrentThreadId()
        val callerProcessId = Kernel32.INSTANCE.GetCurrentProcessId()
        val before = foregroundFocusObservation(callerProcessId)
        val candidate =
            windowsFocusedChildThreadCandidate(callerThreadId, callerProcessId, targetIdentity.threadId, before)
        val after =
            if (candidate != null) {
                // Only a cross-thread focus child needs a second observation; no polling/retry loop.
                foregroundFocusObservation(callerProcessId)
            } else {
                null
            }
        val foregroundWindow = user32.GetForegroundWindow()
        val foregroundIdentity = windowIdentity(foregroundWindow)
        val foregroundThreadId =
            if (foregroundWindow == null) prevThreadId ?: 0 else foregroundIdentity?.threadId ?: 0
        val attachmentTargets =
            windowsForegroundInputTargets(
                callerThreadId,
                callerProcessId,
                targetIdentity.threadId,
                foregroundThreadId,
                before,
                after,
                foregroundIdentity,
            )
        logger.info {
            "Native input route callerTid=$callerThreadId target=$targetIdentity " +
                "foreground=$foregroundIdentity focusBefore=${before?.focus} focusAfter=${after?.focus} " +
                "attachmentTids=$attachmentTargets"
        }
        // AWT's EDT is not the native AWT-Windows message thread. Attaching only
        // the two window owners leaves the caller outside both input queues.
        return withWindowsInputAttachment(
            callerThreadId = callerThreadId,
            targetThreadIds = attachmentTargets,
            attach = { caller, target, attach ->
                Kernel32.INSTANCE.SetLastError(0)
                val result = user32.AttachThreadInput(DWORD(caller.toLong()), DWORD(target.toLong()), attach)
                // Capture on the calling thread immediately, never inside a deferred logger lambda.
                val lastError = Kernel32.INSTANCE.GetLastError()
                val diagnostic =
                    "AttachThreadInput callerTid=$caller targetTid=$target attach=$attach " +
                        "result=$result lastError=$lastError lastErrorApplicable=${!result}"
                if (result) logger.info { diagnostic } else logger.warn { diagnostic }
                result
            },
        ) {
            val foregroundBeforeActivation = user32.GetForegroundWindow()
            var usedFallbackNudge = false
            val confirmed =
                activateWindowsForeground(
                    targetStillValid = {
                        val valid = windowIdentity(handle) == targetIdentity
                        if (!valid) {
                            logger.warn { "Native foreground target changed before activation: $targetIdentity" }
                        }
                        valid
                    },
                    tryDirectActivate = { attemptNativeForegroundActivation(handle) },
                    allowSetForeground = {
                        runCatching { user32.AllowSetForegroundWindow(User32.ASFW_ANY) }
                    },
                    tryNudgeActivate = {
                        usedFallbackNudge = true
                        withForegroundLockBypassKey(
                            isKeyAlreadyDown = { (user32.GetAsyncKeyState(User32.VK_RMENU).toInt() and 0x8000) != 0 },
                            pressKey = { sendSingleKeyInput(User32.VK_RMENU, User32.KEYEVENTF_EXTENDEDKEY) },
                            releaseKey = {
                                sendSingleKeyInput(
                                    User32.VK_RMENU,
                                    User32.KEYEVENTF_EXTENDEDKEY or User32.KEYEVENTF_KEYUP,
                                )
                            },
                            action = { attemptNativeForegroundActivation(handle) },
                        )
                    },
                    focusNativeWindow = {
                        runCatching { user32.SetFocus(handle) }
                    },
                    onForegroundConfirmed = onForegroundConfirmed,
                )
            val foregroundAfterActivation = user32.GetForegroundWindow()
            logger.info {
                "Native foreground confirmed=$confirmed fallbackNudge=$usedFallbackNudge target=$handle " +
                    "before=$foregroundBeforeActivation after=$foregroundAfterActivation"
            }
            confirmed
        }
    }

    private fun attemptNativeForegroundActivation(handle: HWND): Boolean {
        val previouslyVisible =
            user32.ShowWindow(handle, if (user32.IsIconic(handle)) SW_RESTORE else WinUser.SW_SHOW)
        bumpWindowZOrder(handle)
        val broughtToTop = user32.BringWindowToTop(handle)
        val foregroundSet = user32.SetForegroundWindow(handle)
        val confirmed = foregroundSet && user32.GetForegroundWindow() == handle
        if (!confirmed) {
            logger.debug {
                "Native foreground attempt incomplete target=$handle " +
                    "showPreviouslyVisible=$previouslyVisible bringToTopResult=$broughtToTop " +
                    "setForegroundResult=$foregroundSet currentForeground=${user32.GetForegroundWindow()}"
            }
        }
        return confirmed
    }

    private fun bumpWindowZOrder(handle: HWND) {
        val exStyle = user32.GetWindowLong(handle, WinUser.GWL_EXSTYLE)
        val flags = SWP_NOMOVE or SWP_NOSIZE or SWP_SHOWWINDOW
        if ((exStyle and User32.WS_EX_TOPMOST) != 0) {
            user32.SetWindowPos(handle, hwndTopmost, 0, 0, 0, 0, flags)
        } else {
            user32.SetWindowPos(handle, hwndTopmost, 0, 0, 0, 0, flags)
            user32.SetWindowPos(handle, hwndNoTopmost, 0, 0, 0, 0, flags)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun sendSingleKeyInput(
        virtualKey: Int,
        flags: Int,
    ): Boolean {
        val inputs: Array<INPUT> = INPUT().toArray(1) as Array<INPUT>
        inputs[0].type = DWORD(INPUT.INPUT_KEYBOARD.toLong())
        inputs[0].input.setType("ki")
        inputs[0].input.ki.wVk = WORD(virtualKey.toLong())
        inputs[0].input.ki.wScan = WORD(0)
        inputs[0].input.ki.dwFlags = DWORD(flags.toLong())
        inputs[0].input.ki.time = DWORD(0)
        inputs[0].input.ki.dwExtraInfo = ULONG_PTR(0)
        return user32.SendInput(DWORD(1L), inputs, inputs[0].size()).toInt() == 1
    }

    /**
     * Emits a balanced unassigned virtual key (`0xFF`) down/up pair on Windows whenever a
     * `Win+...` or `Alt+...` global shortcut is swallowed inside `WH_KEYBOARD_LL`.
     *
     * Without this mask key, Windows Shell observes a lone `Win` or `Alt` press-and-release after
     * the primary key is consumed and opens the Start Menu or activates the previous window's menu
     * bar right as `SearchWindow` appears, stealing foreground focus. Because `0xFF` is neither a
     * modifier nor a character key and is enqueued as a paired down+up batch, it cannot stick any
     * modifier key.
     */
    @Suppress("UNCHECKED_CAST")
    fun sendMenuMaskKey() {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) {
            return
        }
        runCatching {
            val inputs: Array<INPUT> = INPUT().toArray(2) as Array<INPUT>
            for (i in 0..1) {
                inputs[i].type = DWORD(INPUT.INPUT_KEYBOARD.toLong())
                inputs[i].input.setType("ki")
                inputs[i].input.ki.wVk = WORD(User32.VK_MENU_MASK.toLong())
                inputs[i].input.ki.wScan = WORD(0)
                inputs[i].input.ki.time = DWORD(0)
                inputs[i].input.ki.dwExtraInfo = ULONG_PTR(0)
            }
            inputs[0].input.ki.dwFlags = DWORD(0L)
            inputs[1].input.ki.dwFlags = DWORD(User32.KEYEVENTF_KEYUP.toLong())
            val sent = user32.SendInput(DWORD(2L), inputs, inputs[0].size()).toInt()
            logger.debug { "Dispatched Windows menu mask key (vk=0xFF, sent=$sent/2)" }
        }.onFailure { e ->
            logger.warn(e) { "Failed to dispatch Windows menu mask key" }
        }
    }

    private fun windowIdentity(window: HWND?): WindowsInputWindowIdentity? {
        if (window == null || windowValue(window) == 0L || !user32.IsWindow(window)) return null
        val processId = IntByReference()
        val threadId = user32.GetWindowThreadProcessId(window, processId)
        return WindowsInputWindowIdentity(windowValue(window), threadId, processId.value).takeIf { it.isValid }
    }

    private fun foregroundFocusObservation(callerProcessId: Int): WindowsForegroundFocusObservation? {
        val foreground = windowIdentity(user32.GetForegroundWindow()) ?: return null
        if (foreground.processId == callerProcessId) return null
        val gui = GUITHREADINFO().apply { cbSize = size() }
        if (!user32.GetGUIThreadInfo(foreground.threadId, gui)) {
            val lastError = Kernel32.INSTANCE.GetLastError()
            logger.warn { "GetGUIThreadInfo foregroundTid=${foreground.threadId} failed lastError=$lastError" }
            return null
        }
        val focus = windowIdentity(gui.hwndFocus)
        return WindowsForegroundFocusObservation(
            foreground = foreground,
            activeWindow = windowValue(gui.hwndActive),
            focus = focus,
            focusRoot = if (focus == null) 0 else windowValue(user32.GetAncestor(gui.hwndFocus, WinUser.GA_ROOT)),
            focusRootOwner =
                if (focus ==
                    null
                ) {
                    0
                } else {
                    windowValue(user32.GetAncestor(gui.hwndFocus, WinUser.GA_ROOTOWNER))
                },
            // GUI_INMENUMODE | GUI_SYSTEMMENUMODE | GUI_POPUPMENUMODE; caret blinking is irrelevant.
            hasMenu = windowValue(gui.hwndMenuOwner) != 0L || (gui.flags and 0x1C) != 0,
        )
    }

    private fun windowValue(window: HWND?): Long = window?.pointer?.let(Pointer::nativeValue) ?: 0L

    fun backToBack(
        backWindow: HWND?,
        previousHwnd: HWND?,
        auxiliaryWindows: List<HWND?> = emptyList(),
    ): Boolean =
        hideWindowsAndRestoreTarget(
            windowsToHide = auxiliaryWindows + backWindow,
            previousHwnd = previousHwnd,
            hideWindow = { hwnd -> user32.ShowWindow(hwnd, SW_HIDE) },
            restoreTarget = { targetHwnd -> bringToFront(null, targetHwnd) },
        )

    fun bringToBackAndPaste(
        backWindow: HWND?,
        previousHwnd: HWND?,
        keyCodes: List<Int>,
        auxiliaryWindows: List<HWND?> = emptyList(),
    ) {
        if (backToBack(backWindow, previousHwnd, auxiliaryWindows)) paste(keyCodes)
    }

    @Suppress("UNCHECKED_CAST")
    fun paste(keyCodes: List<Int>): Boolean {
        if (keyCodes.isEmpty()) {
            return false
        }

        val inputs: Array<INPUT> = INPUT().toArray(keyCodes.size) as Array<INPUT>

        for (i in keyCodes.indices) {
            inputs[i].type = DWORD(INPUT.INPUT_KEYBOARD.toLong())
            inputs[i].input.setType(
                "ki",
            )

            // Because setting INPUT_INPUT_KEYBOARD is not enough:
            // https://groups.google.com/d/msg/jna-users/NDBGwC1VZbU/cjYCQ1CjBwAJ
            inputs[i].input.ki.wScan = WORD(0)
            inputs[i].input.ki.time = DWORD(0)
            inputs[i].input.ki.dwExtraInfo = ULONG_PTR(0)

            inputs[i].input.ki.wVk = WORD(keyCodes[i].toLong())
            inputs[i].input.ki.dwFlags = DWORD(0) // keydown
        }

        val pressed = user32.SendInput(DWORD(inputs.size.toLong()), inputs, inputs[0].size()).toInt()

        // Release chord keys in reverse order (primary key before modifier) so the
        // foreground target never observes a stray primary key-up after Ctrl lifts.
        for (i in keyCodes.indices) {
            inputs[i].input.ki.wVk = WORD(keyCodes[keyCodes.lastIndex - i].toLong())
            inputs[i].input.ki.dwFlags = DWORD(2) // keyup
        }

        // Always release the chord, including partial/failed key-down enqueue.
        val released = user32.SendInput(DWORD(inputs.size.toLong()), inputs, inputs[0].size()).toInt()
        val complete = windowsPasteInputComplete(inputs.size, pressed, released)
        logger.info { "Windows paste native enqueue requested=${inputs.size} pressed=$pressed released=$released" }
        return complete
    }

    fun findPasteWindow(
        windowTitle: String,
        hideFromTaskbar: Boolean = true,
    ): HWND? =
        user32.FindWindow(null, windowTitle)?.also { hwnd ->
            if (hideFromTaskbar) {
                // Keep ephemeral recall/bubble surfaces off the taskbar and Alt+Tab.
                val style =
                    user32.GetWindowLong(
                        hwnd,
                        WinUser.GWL_EXSTYLE,
                    )
                user32.SetWindowLong(
                    hwnd,
                    WinUser.GWL_EXSTYLE,
                    style or 0x00000080,
                )
            }
        }
}

internal fun hideWindowsAndRestoreTarget(
    windowsToHide: List<HWND?>,
    previousHwnd: HWND?,
    hideWindow: (HWND) -> Unit,
    restoreTarget: (HWND?) -> Boolean,
): Boolean {
    val seen = LinkedHashSet<Long>()
    for (hwnd in windowsToHide) {
        if (hwnd == null) continue
        val ptr = hwnd.pointer?.let(Pointer::nativeValue) ?: 0L
        if (ptr != 0L && seen.add(ptr)) {
            hideWindow(hwnd)
        }
    }
    return restoreTarget(previousHwnd)
}

/**
 * Coordinates direct foreground activation with a bounded Foreground Lock fallback nudge.
 *
 * When Windows rejects the initial `SetForegroundWindow` (e.g., background `WH_KEYBOARD_LL` hotkey
 * or elevated foreground window blocking `AttachThreadInput`), grants `AllowSetForegroundWindow`
 * and retries once through [tryNudgeActivate]. Native `SetFocus` and [onForegroundConfirmed] only
 * run once foreground ownership is confirmed for the validated target.
 */
internal fun activateWindowsForeground(
    targetStillValid: () -> Boolean,
    tryDirectActivate: () -> Boolean,
    allowSetForeground: () -> Unit,
    tryNudgeActivate: () -> Boolean,
    focusNativeWindow: () -> Unit,
    onForegroundConfirmed: (() -> Unit)? = null,
): Boolean {
    if (!targetStillValid()) return false
    var confirmed = tryDirectActivate()
    if (!confirmed && targetStillValid()) {
        allowSetForeground()
        confirmed = tryNudgeActivate()
    }
    if (confirmed && targetStillValid()) {
        focusNativeWindow()
        onForegroundConfirmed?.invoke()
    }
    return confirmed
}

/**
 * Presses an extended menu key around [action] only when it is not already physically held, and
 * always emits the paired release in `finally` if press succeeded so modifiers can never stick.
 */
internal inline fun <T> withForegroundLockBypassKey(
    isKeyAlreadyDown: () -> Boolean,
    pressKey: () -> Boolean,
    releaseKey: () -> Unit,
    action: () -> T,
): T {
    val pressed = !isKeyAlreadyDown() && pressKey()
    return try {
        action()
    } finally {
        if (pressed) {
            releaseKey()
        }
    }
}

internal fun resolveValidCachedHwnd(
    cached: HWND?,
    isWindowValid: (HWND) -> Boolean,
    findWindow: () -> HWND?,
): HWND? =
    if (cached != null && isWindowValid(cached)) {
        cached
    } else {
        findWindow()
    }
