package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi.Companion.getString

object MacDeviceUtils {

    fun getComputerName(): String? = getString(MacosApi.INSTANCE.getComputerName())

    fun getHardwareUUID(): String? = getString(MacosApi.INSTANCE.getHardwareUUID())
}
