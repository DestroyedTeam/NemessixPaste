package com.destroyedteam.nemessixpaste.app

interface AppLockState {

    val acquiredLock: Boolean

    val firstLaunch: Boolean
}
