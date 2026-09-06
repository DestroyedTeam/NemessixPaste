package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi.Companion.getString

object MacosKeychainHelper {

    fun getPassword(
        service: String,
        account: String,
    ): String? = getString(MacosApi.INSTANCE.getPassword(service, account))

    fun setPassword(
        service: String,
        account: String,
        password: String,
    ): Boolean = MacosApi.INSTANCE.setPassword(service, account, password)

    fun updatePassword(
        service: String,
        account: String,
        password: String,
    ): Boolean = MacosApi.INSTANCE.updatePassword(service, account, password)

    fun deletePassword(
        service: String,
        account: String,
    ): Boolean = MacosApi.INSTANCE.deletePassword(service, account)
}
