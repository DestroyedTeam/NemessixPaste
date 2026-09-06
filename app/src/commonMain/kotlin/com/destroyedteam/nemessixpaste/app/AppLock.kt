package com.destroyedteam.nemessixpaste.app

interface AppLock {

    fun acquireLock(): AppLockState

    fun releaseLock()

    fun resetFirstLaunchFlag()
}
