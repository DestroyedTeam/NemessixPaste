package com.destroyedteam.nemessixpaste.cli.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import okio.FileSystem
import okio.Path
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.DWORDVar
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.ERROR_LOCK_VIOLATION
import platform.windows.ERROR_SHARING_VIOLATION
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.GENERIC_WRITE
import platform.windows.GetExitCodeProcess
import platform.windows.GetLastError
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.LOCKFILE_EXCLUSIVE_LOCK
import platform.windows.LOCKFILE_FAIL_IMMEDIATELY
import platform.windows.LockFileEx
import platform.windows.OPEN_EXISTING
import platform.windows.OVERLAPPED
import platform.windows.OpenProcess
import platform.windows.PROCESS_QUERY_LIMITED_INFORMATION
import platform.windows.STILL_ACTIVE
import platform.windows.UnlockFileEx

@OptIn(ExperimentalForeignApi::class)
internal fun isProcessAlive(pid: Long): Boolean {
    if (pid <= 0) return false
    val handle =
        OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION.toUInt(), 0, pid.toUInt())
            // ACCESS_DENIED still proves a live process owns this pid
            ?: return GetLastError() == ERROR_ACCESS_DENIED.toUInt()
    try {
        memScoped {
            val exitCode = alloc<DWORDVar>()
            if (GetExitCodeProcess(handle, exitCode.ptr) == 0) {
                // We could open the handle, so assume it is alive
                return true
            }
            // A process that really exited with code 259 (STILL_ACTIVE) is
            // misread as alive — a known Windows API ambiguity we accept
            return exitCode.value == STILL_ACTIVE
        }
    } finally {
        CloseHandle(handle)
    }
}

/**
 * Probes whether another process currently holds an exclusive file lock on
 * [lockPath] (`app.lock`). Never creates the file if it does not exist.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun isAppLockHeld(lockPath: Path): Boolean {
    if (!FileSystem.SYSTEM.exists(lockPath)) return false
    val handle =
        CreateFileW(
            lockPath.toString(),
            GENERIC_WRITE.toUInt(),
            (FILE_SHARE_READ or FILE_SHARE_WRITE).toUInt(),
            null,
            OPEN_EXISTING.toUInt(),
            FILE_ATTRIBUTE_NORMAL.toUInt(),
            null,
        )
    if (handle == null || handle == INVALID_HANDLE_VALUE) {
        val err = GetLastError()
        return err == ERROR_SHARING_VIOLATION.toUInt() || err == ERROR_LOCK_VIOLATION.toUInt()
    }
    try {
        memScoped {
            val overlapped = alloc<OVERLAPPED>()
            overlapped.Offset = 0u
            overlapped.OffsetHigh = 0u
            overlapped.hEvent = null
            val flags = (LOCKFILE_EXCLUSIVE_LOCK or LOCKFILE_FAIL_IMMEDIATELY).toUInt()
            if (LockFileEx(handle, flags, 0u, 1u, 0u, overlapped.ptr) == 0) {
                return GetLastError() == ERROR_LOCK_VIOLATION.toUInt()
            }
            UnlockFileEx(handle, 0u, 1u, 0u, overlapped.ptr)
            return false
        }
    } finally {
        CloseHandle(handle)
    }
}
