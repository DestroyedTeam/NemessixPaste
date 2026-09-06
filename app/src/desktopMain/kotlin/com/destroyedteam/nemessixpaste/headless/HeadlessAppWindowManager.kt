package com.destroyedteam.nemessixpaste.headless

import com.destroyedteam.nemessixpaste.app.AppWindowManager

class HeadlessAppWindowManager : AppWindowManager() {

    override suspend fun toPaste() {
        // No-op in headless mode
    }
}
