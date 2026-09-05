package com.destroyedteam.nemessixpaste.config

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.presist.FilePersist

class DesktopSimpleConfigFactory(
    private val appPathProvider: AppPathProvider,
) : SimpleConfigFactory {

    override fun createConfig(configName: String): SimpleConfig {
        val oneFilePersist =
            FilePersist.createOneFilePersist(
                appPathProvider.resolve(configName, AppFileType.USER),
            )
        return DesktopSimpleConfig(oneFilePersist)
    }
}
