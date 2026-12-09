package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.utils.getFileUtils

class DesktopAppControl(
    private val configManager: CommonConfigManager,
) : AppControl {

    private val fileUtils = getFileUtils()

    override fun isEncryptionEnabled(): Boolean = true

    override fun isDeviceConnectionEnabled(deviceCount: Int): Boolean = true

    override fun isSyncControlEnabled(notify: Boolean): Boolean = true

    override suspend fun isSendEnabled(): Boolean = configManager.getCurrentConfig().enableSync

    override suspend fun isReceiveEnabled(): Boolean = configManager.getCurrentConfig().enableSync

    override suspend fun completeSendOperation() {
        // do nothing
    }

    override suspend fun completeReceiveOperation() {
        // do nothing
    }

    override fun isFileSizeSyncEnabled(size: Long): Boolean =
        !configManager.getCurrentConfig().enabledSyncFileSizeLimit ||
            fileUtils.bytesSize(configManager.getCurrentConfig().maxSyncFileSize) > size

    override fun isCreateTagEnabled(): Boolean = true

    override fun isPinTagEnabled(): Boolean = true
}
