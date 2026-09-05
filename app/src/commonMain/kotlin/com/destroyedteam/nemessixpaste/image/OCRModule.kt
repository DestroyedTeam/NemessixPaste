package com.destroyedteam.nemessixpaste.image

import com.destroyedteam.nemessixpaste.module.ServiceModule
import okio.Path

interface OCRModule : ServiceModule {

    suspend fun addLanguage(language: String)

    suspend fun removeLanguage(language: String)

    suspend fun extractText(path: Path): Result<String>
}
