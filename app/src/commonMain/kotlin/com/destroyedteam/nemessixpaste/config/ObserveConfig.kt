package com.destroyedteam.nemessixpaste.config

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Keep these small state projections synchronous with updates (including persistence rollback).
// Each UI owner cancels its own subscription. No global scope retains temporary/test instances.
internal fun <C : AppConfig, T> ConfigManager<C>.observeConfig(
    select: (C) -> T,
    apply: (T) -> Unit,
): Job =
    CoroutineScope(Dispatchers.Unconfined).launch {
        config.map { select(it) }.distinctUntilChanged().collect { apply(it) }
    }
