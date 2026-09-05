package com.destroyedteam.nemessixpaste.config

interface SimpleConfigFactory {

    fun createConfig(configName: String): SimpleConfig
}
