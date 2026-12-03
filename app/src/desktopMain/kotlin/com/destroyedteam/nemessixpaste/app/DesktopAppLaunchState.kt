package com.destroyedteam.nemessixpaste.app

data class DesktopAppLaunchState(
    val pid: Long,
    override val acquiredLock: Boolean,
    override val firstLaunch: Boolean,
    var accessibilityPermissions: Boolean,
    val installFrom: String?,
    var inputMonitoringPermissions: Boolean = true,
) : AppLaunchState

const val MICROSOFT_STORE = "Microsoft Store"
