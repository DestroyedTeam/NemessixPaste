package com.destroyedteam.nemessixpaste.ui.management

import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import com.destroyedteam.nemessixpaste.ui.DesktopScreenProvider
import com.destroyedteam.nemessixpaste.ui.NavigateAndClearStack
import com.destroyedteam.nemessixpaste.ui.PairingCode
import com.destroyedteam.nemessixpaste.ui.Settings
import io.mockk.mockk
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** Exercise the production navigation action, not a second implementation of its route policy. */
class ManagementPairingNavigationTest {
    @Test
    fun `remote reveal retains the mounted pairing entry and its acceptance lifecycle`() =
        onEdt {
            val controller = controller()
            val screens = screens()
            val acceptingEntry = controller.currentBackStackEntry!!

            repeat(3) { screens.navigateAction(NavigateAndClearStack(PairingCode), controller) }

            assertSame(acceptingEntry, controller.currentBackStackEntry)
        }

    @Test
    fun `remote request from another destination still navigates to pairing`() =
        onEdt {
            val controller = controller()
            val screens = screens()
            val oldPairingEntry = controller.currentBackStackEntry!!
            screens.navigateAction(NavigateAndClearStack(Settings), controller)
            screens.navigateAction(NavigateAndClearStack(PairingCode), controller)

            assertNotSame(oldPairingEntry, controller.currentBackStackEntry)
        }

    private fun controller(): NavHostController =
        NavHostController().apply {
            setViewModelStore(ViewModelStore())
            navigatorProvider.addNavigator(ComposeNavigator())
            graph =
                createGraph(startDestination = PairingCode) {
                    composable<PairingCode> {}
                    composable<Settings> {}
                }
        }

    private fun screens(): DesktopScreenProvider =
        DesktopScreenProvider(mockk(), mockk(), mockk(), mockk(), mockk(), mockk())

    private fun onEdt(block: () -> Unit) {
        var result: Result<Unit>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        result!!.getOrThrow()
    }
}
