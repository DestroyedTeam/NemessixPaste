package com.destroyedteam.nemessixpaste.utils

import com.destroyedteam.nemessixpaste.platform.Platform
import okio.Path

expect fun getPlatformUtils(): PlatformUtils

interface PlatformUtils {

    val platform: Platform

    fun getSystemDownloadDir(): Path
}
