package com.destroyedteam.nemessixpaste.platform.windows

import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Wtsapi32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

internal enum class WindowsSessionState {
    INTERACTIVE,
    LOCKED,
    DISCONNECTED,
    UNKNOWN,
}

/** Read the process's session, not the console session (which may belong to another user). */
internal fun queryWindowsSessionState(): WindowsSessionState {
    val sessionId = IntByReference()
    if (!Kernel32.INSTANCE.ProcessIdToSessionId(Kernel32.INSTANCE.GetCurrentProcessId(), sessionId)) {
        return WindowsSessionState.UNKNOWN
    }
    return queryWindowsSessionState(sessionId.value)
}

internal fun queryWindowsSessionState(sessionId: Int): WindowsSessionState {
    val buffer = PointerByReference()
    val bytes = IntByReference()
    val wts = Wtsapi32.INSTANCE
    try {
        if (!wts.WTSQuerySessionInformation(Wtsapi32.WTS_CURRENT_SERVER_HANDLE, sessionId, 25, buffer, bytes)) {
            return WindowsSessionState.UNKNOWN
        }
        return decodeWindowsSessionState(buffer.value, bytes.value, sessionId)
    } finally {
        buffer.value?.let(wts::WTSFreeMemory)
    }
}

internal fun decodeWindowsSessionState(
    buffer: Pointer?,
    bytes: Int,
    expectedSessionId: Int,
): WindowsSessionState {
    if (buffer == null || bytes < WindowsSessionInfo().size()) return WindowsSessionState.UNKNOWN
    val info = WindowsSessionInfo(buffer)
    info.read()
    if (info.level != 1 || info.data.sessionId != expectedSessionId) return WindowsSessionState.UNKNOWN
    return when {
        info.data.sessionState != 0 -> WindowsSessionState.DISCONNECTED // WTSActive
        info.data.sessionFlags == 0 -> WindowsSessionState.LOCKED
        info.data.sessionFlags == 1 -> WindowsSessionState.INTERACTIVE
        else -> WindowsSessionState.UNKNOWN
    }
}

// WTSINFOEXW / WTSINFOEX_LEVEL1_W, Windows 10+. MSVC alignment also matters on x86.
// Explicit UTF-16 arrays keep the native layout testable on hosts with 4-byte wchar_t.
@Structure.FieldOrder("level", "data")
internal class WindowsSessionInfo(
    pointer: Pointer? = null,
) : Structure(pointer, ALIGN_MSVC) {
    @JvmField var level: Int = 0

    @JvmField var data: WindowsSessionDetails = WindowsSessionDetails()
}

@Structure.FieldOrder(
    "sessionId",
    "sessionState",
    "sessionFlags",
    "winStationName",
    "userName",
    "domainName",
    "logonTime",
    "connectTime",
    "disconnectTime",
    "lastInputTime",
    "currentTime",
    "incomingBytes",
    "outgoingBytes",
    "incomingFrames",
    "outgoingFrames",
    "incomingCompressedBytes",
    "outgoingCompressedBytes",
)
internal class WindowsSessionDetails : Structure(ALIGN_MSVC) {
    @JvmField var sessionId: Int = 0

    @JvmField var sessionState: Int = 0

    @JvmField var sessionFlags: Int = -1

    @JvmField var winStationName: ShortArray = ShortArray(33)

    @JvmField var userName: ShortArray = ShortArray(21)

    @JvmField var domainName: ShortArray = ShortArray(18)

    @JvmField var logonTime: Long = 0

    @JvmField var connectTime: Long = 0

    @JvmField var disconnectTime: Long = 0

    @JvmField var lastInputTime: Long = 0

    @JvmField var currentTime: Long = 0

    @JvmField var incomingBytes: Int = 0

    @JvmField var outgoingBytes: Int = 0

    @JvmField var incomingFrames: Int = 0

    @JvmField var outgoingFrames: Int = 0

    @JvmField var incomingCompressedBytes: Int = 0

    @JvmField var outgoingCompressedBytes: Int = 0
}
