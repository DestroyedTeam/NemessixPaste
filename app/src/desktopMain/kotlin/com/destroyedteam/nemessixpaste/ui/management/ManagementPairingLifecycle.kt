package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController

/** Owns only this pane's legacy refresh lease, never another peer's verifier lease. */
internal class ManagementPairingLifecycle(
    private val controller: PairingV3UiController,
    private val tokenApi: AppTokenApi,
) {
    private var refreshing = false

    fun start(visible: Boolean): Boolean {
        if (!visible || controller.acceptanceLocked.value) return false
        controller.openAcceptanceWindow()
        return true
    }

    /** Separate, explicit local recovery gesture; never called by opening a route. */
    fun reopen(visible: Boolean): Boolean {
        if (!visible) return false
        controller.openAcceptanceWindow()
        return true
    }

    fun synchronize(
        visible: Boolean,
        now: Long,
    ) {
        if (!visible) {
            close()
            return
        }
        val active = !controller.acceptanceLocked.value && controller.acceptanceOpenUntil.value > now
        if (active && !refreshing) {
            tokenApi.startRefresh(showToken = false)
            refreshing = true
        } else if (!active) {
            releaseRefresh()
        }
    }

    /** Closing admission does not reject, cancel, dismiss or mutate existing sessions. */
    fun close() {
        controller.closeAcceptanceWindow()
        releaseRefresh()
    }

    private fun releaseRefresh() {
        if (refreshing) {
            refreshing = false
            tokenApi.stopRefresh(hideToken = false)
        }
    }
}
