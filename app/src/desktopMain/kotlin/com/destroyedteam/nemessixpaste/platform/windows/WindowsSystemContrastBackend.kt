package com.destroyedteam.nemessixpaste.platform.windows

import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastBackend
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastPalette
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.W32APIOptions
import io.github.oshai.kotlinlogging.KotlinLogging
import java.lang.ref.Reference
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal fun colorRefToColor(value: Int): Color =
    Color(red = value and 0xFF, green = (value ushr 8) and 0xFF, blue = (value ushr 16) and 0xFF, alpha = 255)

internal fun isWindowsHighContrast(flags: Int): Boolean = flags and 0x0001 != 0

/** Failed delivery must release the latch: otherwise there is no queued message to release it. */
internal fun postWindowsContrastRefresh(
    refreshQueued: AtomicBoolean,
    postMessage: () -> Boolean,
): Result<Boolean> {
    if (!refreshQueued.compareAndSet(false, true)) return Result.success(false)
    return runCatching {
        check(postMessage()) { "Contrast refresh message was not accepted" }
        true
    }.onFailure {
        refreshQueued.set(false)
    }
}

/** Two matching complete reads prevent publishing an enabled bit paired with an in-flight old palette. */
internal fun readStableWindowsContrast(
    readEnabled: () -> Boolean,
    readColor: (Int) -> Int,
): SystemContrastPalette? {
    fun colors() =
        SystemContrastPalette(
            window = colorRefToColor(readColor(5)),
            windowText = colorRefToColor(readColor(8)),
            highlight = colorRefToColor(readColor(13)),
            highlightText = colorRefToColor(readColor(14)),
            buttonFace = colorRefToColor(readColor(15)),
            buttonText = colorRefToColor(readColor(18)),
            grayText = colorRefToColor(readColor(17)),
            hotlight = colorRefToColor(readColor(26)),
        )

    val enabled = readEnabled()
    val first = if (enabled) colors() else null
    check(enabled == readEnabled()) { "Contrast preference changed during snapshot" }
    val second = if (enabled) colors() else null
    check(first == second && enabled == readEnabled()) { "System colors changed during snapshot" }
    return first
}

/** Separate hidden top-level HWND: HWND_MESSAGE does not receive system-setting broadcasts. */
internal class WindowsSystemContrastBackend : SystemContrastBackend {
    private val logger = KotlinLogging.logger {}
    private val closed = AtomicBoolean(false)
    private val ownerThreadId = AtomicInteger(0)
    private val window = AtomicReference<HWND?>(null)
    private val refreshQueued = AtomicBoolean(false)
    private val api = AtomicReference<ContrastUser32?>(null)

    override fun observe(publish: (SystemContrastPalette?) -> Unit) {
        if (closed.get()) return
        // This method runs only on DesktopSystemContrastMonitor's dedicated worker.
        val user32 = Native.load("user32", ContrastUser32::class.java, W32APIOptions.UNICODE_OPTIONS)
        api.set(user32)
        val kernel32 = Kernel32.INSTANCE
        val instance = kernel32.GetModuleHandle(null)
        val className = "NemessixPasteContrast-${UUID.randomUUID()}"
        val retries =
            Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "NemessixPaste-contrast-retry").apply { isDaemon = true }
            }
        var pendingRetry: ScheduledFuture<*>? = null
        var retryCount = 0
        var registered = false

        fun queueRefresh() {
            val hwnd = window.get() ?: return
            if (closed.get()) return
            postWindowsContrastRefresh(refreshQueued) {
                check(user32.PostMessageW(hwnd, WM_REFRESH_CONTRAST, WPARAM(0), LPARAM(0))) {
                    "PostMessageW contrast refresh failed: ${Native.getLastError()}"
                }
                true
            }.onFailure { error ->
                // No read or new polling loop: the last snapshot stays intact and a later event can retry.
                logger.warn(error) { "Cannot queue Windows contrast refresh; retaining previous colors" }
            }
        }

        fun refresh() {
            refreshQueued.set(false)
            if (closed.get()) return
            try {
                val snapshot =
                    readStableWindowsContrast(
                        readEnabled = {
                            val settings = HighContrastSettings()
                            settings.write()
                            check(
                                user32.SystemParametersInfoW(SPI_GETHIGHCONTRAST, settings.size(), settings.pointer, 0),
                            ) {
                                "SPI_GETHIGHCONTRAST failed: ${Native.getLastError()}"
                            }
                            settings.read()
                            isWindowsHighContrast(settings.dwFlags)
                        },
                        readColor = user32::GetSysColor,
                    )
                pendingRetry?.cancel(false)
                retryCount = 0
                publish(snapshot)
            } catch (error: Exception) {
                // A failed read is not "off". Keep the last snapshot and retry only this event, bounded.
                logger.warn(error) { "Cannot read a complete Windows contrast snapshot; retaining previous colors" }
                if (retryCount < RETRY_DELAYS_MS.size && !closed.get()) {
                    pendingRetry?.cancel(false)
                    pendingRetry =
                        retries.schedule(::queueRefresh, RETRY_DELAYS_MS[retryCount++], TimeUnit.MILLISECONDS)
                }
            }
        }

        // Keep this callback strongly reachable until DestroyWindow / UnregisterClass complete.
        val windowProc =
            WinUser.WindowProc { hwnd, message, wParam, lParam ->
                when (message) {
                    WM_SYSCOLORCHANGE, WM_SETTINGCHANGE, WM_THEMECHANGED -> {
                        pendingRetry?.cancel(false)
                        retryCount = 0
                        queueRefresh()
                    }
                    WM_REFRESH_CONTRAST -> refresh()
                    WinUser.WM_CLOSE -> {
                        user32.DestroyWindow(hwnd)
                        return@WindowProc LRESULT(0)
                    }
                    WinUser.WM_DESTROY -> {
                        user32.PostQuitMessage(0)
                        return@WindowProc LRESULT(0)
                    }
                }
                user32.DefWindowProc(hwnd, message, wParam, lParam)
            }
        val windowClass =
            WinUser.WNDCLASSEX().apply {
                cbSize = size()
                hInstance = instance
                lpszClassName = className
                lpfnWndProc = windowProc
            }
        try {
            // Force the message queue to exist before another thread may post WM_QUIT.
            user32.PeekMessage(WinUser.MSG(), null, 0, 0, 0)
            ownerThreadId.set(kernel32.GetCurrentThreadId())
            if (closed.get()) return
            check(user32.RegisterClassEx(windowClass).toInt() != 0) { "Cannot register contrast listener window" }
            registered = true
            val hwnd =
                user32.CreateWindowEx(
                    WS_EX_TOOLWINDOW or WS_EX_NOACTIVATE,
                    className,
                    "NemessixPaste system contrast observer",
                    0,
                    0,
                    0,
                    0,
                    0,
                    null,
                    null,
                    instance,
                    null,
                )
            check(hwnd != null && Pointer.nativeValue(hwnd.pointer) != 0L) { "Cannot create contrast listener window" }
            window.set(hwnd)
            if (closed.get()) return
            refresh()
            val message = WinUser.MSG()
            while (!closed.get()) {
                val status = user32.GetMessage(message, null, 0, 0)
                check(status != -1) { "Contrast listener GetMessage failed" }
                if (status == 0) break
                user32.TranslateMessage(message)
                user32.DispatchMessage(message)
            }
        } finally {
            pendingRetry?.cancel(false)
            retries.shutdownNow()
            val hwnd = window.getAndSet(null)
            if (hwnd != null && user32.IsWindow(hwnd)) user32.DestroyWindow(hwnd)
            if (registered) user32.UnregisterClass(className, instance)
            Reference.reachabilityFence(windowProc)
            Reference.reachabilityFence(windowClass)
            ownerThreadId.set(0)
            api.set(null)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val user32 = api.get() ?: return
        val hwnd = window.get()
        if (hwnd != null) {
            user32.PostMessage(hwnd, WinUser.WM_CLOSE, WPARAM(0), LPARAM(0))
        } else {
            val id = ownerThreadId.get()
            if (id != 0) user32.PostThreadMessage(id, WinUser.WM_QUIT, WPARAM(0), LPARAM(0))
        }
    }

    private companion object {
        const val SPI_GETHIGHCONTRAST = 0x0042
        const val WM_SYSCOLORCHANGE = 0x0015
        const val WM_SETTINGCHANGE = 0x001A
        const val WM_THEMECHANGED = 0x031A
        const val WM_REFRESH_CONTRAST = 0x8000 + 74
        const val WS_EX_TOOLWINDOW = 0x00000080
        const val WS_EX_NOACTIVATE = 0x08000000
        val RETRY_DELAYS_MS = longArrayOf(100, 300, 1000)
    }
}

internal interface ContrastUser32 : User32 {
    // JNA User32.PostMessage discards BOOL; the explicit W binding lets the queue handle failed delivery.
    fun PostMessageW(
        window: HWND,
        message: Int,
        wParam: WPARAM,
        lParam: LPARAM,
    ): Boolean

    fun SystemParametersInfoW(
        action: Int,
        parameter: Int,
        value: Pointer,
        flags: Int,
    ): Boolean

    fun GetSysColor(index: Int): Int
}

@Structure.FieldOrder("cbSize", "dwFlags", "lpszDefaultScheme")
internal class HighContrastSettings : Structure() {
    @JvmField var cbSize: Int = 0

    @JvmField var dwFlags: Int = 0

    @JvmField var lpszDefaultScheme: Pointer? = null

    init {
        cbSize = size()
    }
}
