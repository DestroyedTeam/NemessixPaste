package com.destroyedteam.nemessixpaste.utils

import com.destroyedteam.nemessixpaste.app.AppEnv
import kotlin.test.Test
import kotlin.test.assertTrue

class AppEnvUtilsTest {

    @Test
    fun testGetAppEnv() {
        assertTrue { getAppEnvUtils().getCurrentAppEnv() == AppEnv.TEST }
    }
}
