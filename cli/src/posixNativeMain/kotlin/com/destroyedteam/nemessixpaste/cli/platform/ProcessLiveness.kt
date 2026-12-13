package com.destroyedteam.nemessixpaste.cli.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import okio.FileSystem
import okio.Path
import platform.posix.ESRCH
import platform.posix.F_GETLK
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.O_RDWR
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.flock
import platform.posix.kill
import platform.posix.open

/**
 * Signal 0 performs error checking only, without delivering a signal.
 * EPERM (not allowed to signal) still proves the process exists; only
 * ESRCH means the pid is gone.
 */
internal fun isProcessAlive(pid: Long): Boolean {
    if (pid <= 0) return false
    if (kill(pid.toInt(), 0) == 0) return true
    return errno != ESRCH
}

/**
 * Probes whether another process currently holds a conflicting POSIX record
 * lock on [lockPath] (`app.lock`) using non-intrusive `F_GETLK`. Never
 * creates the file if it does not exist.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun isAppLockHeld(lockPath: Path): Boolean {
    if (!FileSystem.SYSTEM.exists(lockPath)) return false
    val fd = open(lockPath.toString(), O_RDWR)
    if (fd < 0) return false
    try {
        memScoped {
            val lock = alloc<flock>()
            lock.l_type = F_WRLCK.toShort()
            lock.l_whence = SEEK_SET.toShort()
            lock.l_start = 0L
            lock.l_len = 0L
            return fcntl(fd, F_GETLK, lock.ptr) == 0 && lock.l_type != F_UNLCK.toShort()
        }
    } finally {
        close(fd)
    }
}
