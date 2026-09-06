package com.destroyedteam.nemessixpaste.listener

interface GlobalListener {

    fun isRegistered(): Boolean

    fun start()

    fun stop()
}
