package com.destroyedteam.nemessixpaste.secure

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform

class DesktopSecureStoreFactory(
    private val appInfo: AppInfo,
    private val appPathProvider: AppPathProvider,
    private val platform: Platform,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
) : SecureStoreFactory {

    override fun createSecureStore(): SecureStore = getSecureStoreFactory().createSecureStore()

    private fun getSecureStoreFactory(): SecureStoreFactory =
        if (platform.isMacos()) {
            MacosSecureStoreFactory(
                appInfo,
                appPathProvider,
                secureKeyPairSerializer,
                secureIO,
            )
        } else if (platform.isWindows()) {
            WindowsSecureStoreFactory(
                appPathProvider,
                secureKeyPairSerializer,
                secureIO,
            )
        } else if (platform.isLinux()) {
            LinuxSecureStoreFactory(
                appPathProvider,
                secureKeyPairSerializer,
                secureIO,
            )
        } else {
            throw IllegalStateException("Unsupported platform: ${platform.name}")
        }
}
