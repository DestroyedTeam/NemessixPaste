package com.destroyedteam.nemessixpaste.platform.windows.api

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.win32.W32APIOptions

internal interface Kernel32 : com.sun.jna.platform.win32.Kernel32 {
    /**
     * Allocate global memory using 64-bit safe [BaseTSD.SIZE_T].
     * @param uFlags allocation flags
     * @param dwBytes number of bytes
     * @return memory handle
     */
    fun GlobalAlloc(
        uFlags: Int,
        dwBytes: BaseTSD.SIZE_T,
    ): WinNT.HANDLE?

    /**
     * Convenience overload forwarding 32-bit byte counts to the 64-bit [BaseTSD.SIZE_T] ABI.
     */
    fun GlobalAlloc(
        uFlags: Int,
        dwBytes: Int,
    ): WinNT.HANDLE? {
        if (dwBytes < 0) return null
        return GlobalAlloc(uFlags, BaseTSD.SIZE_T(dwBytes.toLong()))
    }

    /**
     * Lock global memory
     * @param hMem memory handle
     * @return memory pointer
     */
    fun GlobalLock(hMem: WinNT.HANDLE): Pointer?

    /**
     * Unlock global memory
     * @param hMem memory handle
     * @return true if successful
     */
    fun GlobalUnlock(hMem: WinNT.HANDLE): Boolean

    /**
     * Free global memory
     * @param hMem memory handle
     * @return null if successful
     */
    fun GlobalFree(hMem: WinNT.HANDLE): WinNT.HANDLE?

    /**
     * Get global memory size using 64-bit safe [BaseTSD.SIZE_T].
     * @param hMem memory handle
     * @return memory size
     */
    fun GlobalSize(hMem: WinNT.HANDLE): BaseTSD.SIZE_T

    /**
     * Retrieve the calling thread's last-error code captured by JNA.
     */
    override fun GetLastError(): Int

    /**
     * Get system default ANSI code page
     * @return code page
     */
    fun GetACP(): Int

    /**
     * Get system default OEM code page
     * @return code page
     */
    fun GetOEMCP(): Int

    companion object {
        val INSTANCE: Kernel32 =
            Native.load("kernel32", Kernel32::class.java, W32APIOptions.DEFAULT_OPTIONS)
    }
}
