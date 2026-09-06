package com.destroyedteam.nemessixpaste.app

interface AppRestartService {

    fun restart(exitApplication: () -> Unit)
}
