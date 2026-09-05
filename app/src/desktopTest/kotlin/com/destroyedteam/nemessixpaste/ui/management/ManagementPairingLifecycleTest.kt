package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManagementPairingLifecycleTest {
    private val until = MutableStateFlow(0L)
    private val locked = MutableStateFlow(false)
    private val controller =
        mockk<PairingV3UiController>(relaxed = true) {
            every { acceptanceOpenUntil } returns until
            every { acceptanceLocked } returns locked
        }
    private val tokens = mockk<AppTokenApi>(relaxed = true)
    private val lifecycle = ManagementPairingLifecycle(controller, tokens)

    @Test
    fun compositionAndTicksNeverOpenOrRenewAdmission() {
        lifecycle.synchronize(true, 100)
        lifecycle.synchronize(true, 200)
        verify(exactly = 0) { controller.openAcceptanceWindow() }
        verify(exactly = 0) { controller.renewAcceptanceWindow() }
        verify(exactly = 0) { tokens.startRefresh(any()) }
    }

    @Test
    fun explicitVisibleGestureIsRequiredAndLockCannotBeResetByStart() {
        assertFalse(lifecycle.start(false))
        locked.value = true
        assertFalse(lifecycle.start(true))
        verify(exactly = 0) { controller.openAcceptanceWindow() }
        locked.value = false
        assertTrue(lifecycle.start(true))
        verify(exactly = 1) { controller.openAcceptanceWindow() }
    }

    @Test
    fun deadlineReleasesExactlyOwnLegacyRefreshLeaseWithoutRenewal() {
        until.value = 300_000
        lifecycle.synchronize(true, 1)
        lifecycle.synchronize(true, 299_999)
        verify(exactly = 1) { tokens.startRefresh(showToken = false) }
        lifecycle.synchronize(true, 300_000)
        lifecycle.synchronize(true, 300_100)
        lifecycle.close()
        verify(exactly = 1) { tokens.stopRefresh(hideToken = false) }
        verify(exactly = 0) { controller.renewAcceptanceWindow() }
    }

    @Test
    fun hideAndDisposeCloseAdmissionNotIndependentSessions() {
        until.value = 300_000
        lifecycle.synchronize(true, 1)
        lifecycle.synchronize(false, 2)
        lifecycle.close()
        verify(exactly = 2) { controller.closeAcceptanceWindow() }
        verify(exactly = 1) { tokens.stopRefresh(hideToken = false) }
        coVerify(exactly = 0) { controller.cancel(any()) }
        coVerify(exactly = 0) { controller.reject(any()) }
        coVerify(exactly = 0) { controller.dismiss(any()) }
        verify(exactly = 0) { controller.cancelDetached(any()) }
    }

    @Test
    fun onlyExplicitVisibleRecoveryCanRequestLocalReopen() {
        locked.value = true
        assertFalse(lifecycle.reopen(false))
        verify(exactly = 0) { controller.openAcceptanceWindow() }
        assertTrue(lifecycle.reopen(true))
        verify(exactly = 1) { controller.openAcceptanceWindow() }
    }

    @Test
    fun stopPreservesLockAndDoesNotAllowRestart() {
        locked.value = true
        lifecycle.close()
        assertTrue(locked.value)
        assertFalse(lifecycle.start(true))
        verify(exactly = 0) { controller.openAcceptanceWindow() }
    }
}
