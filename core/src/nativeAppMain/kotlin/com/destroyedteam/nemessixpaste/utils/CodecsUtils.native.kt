package com.destroyedteam.nemessixpaste.utils

actual fun getCodecsUtils(): CodecsUtils = NativeCoreCodecsUtils

object NativeCoreCodecsUtils : CodecsUtils
