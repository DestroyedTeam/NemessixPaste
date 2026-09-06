package com.destroyedteam.nemessixpaste.utils

import com.destroyedteam.nemessixpaste.app.AppEnv
import com.destroyedteam.nemessixpaste.app.AppEnv.BETA
import com.destroyedteam.nemessixpaste.app.AppEnv.DEVELOPMENT
import com.destroyedteam.nemessixpaste.app.AppEnv.PRODUCTION
import com.destroyedteam.nemessixpaste.app.AppEnv.TEST

expect fun getAppEnvUtils(): AppEnvUtils

interface AppEnvUtils {

    fun getCurrentAppEnv(): AppEnv

    fun isProduction(): Boolean {
        val appEnv = getCurrentAppEnv()
        return appEnv == PRODUCTION || appEnv == BETA
    }

    // use in mobile app
    fun isBeta(): Boolean = getCurrentAppEnv() == BETA

    fun isDevelopment(): Boolean = getCurrentAppEnv() == DEVELOPMENT

    fun isTest(): Boolean = getCurrentAppEnv() == TEST
}
