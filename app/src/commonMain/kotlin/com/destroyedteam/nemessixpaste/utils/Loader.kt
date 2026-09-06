package com.destroyedteam.nemessixpaste.utils

interface Loader<T, R> {

    suspend fun load(value: T): R?
}
