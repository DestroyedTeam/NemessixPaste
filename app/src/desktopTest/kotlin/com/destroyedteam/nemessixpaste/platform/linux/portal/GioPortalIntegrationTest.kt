package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.test.IntegrationTest
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertTrue

@IntegrationTest
@EnabledOnOs(OS.LINUX)
@EnabledIfEnvironmentVariable(named = "DBUS_SESSION_BUS_ADDRESS", matches = ".+")
class GioPortalIntegrationTest {
    @Test
    fun `native keyboard-only session can select devices without authorizing or injecting input`() =
        runBlocking {
            withTimeout(15_000) {
                GioSessionBus().use { bus ->
                    bus.registerHostApp(PORTAL_APP_ID).await()
                    val remote = "org.freedesktop.portal.RemoteDesktop"
                    val version = bus.call("org.freedesktop.DBus.Properties", "Get", "('$remote', 'version')").await()
                    assertTrue((version.single() as Number).toInt() >= 1)
                    val sessionToken = "np_keyboard_test_" + UUID.randomUUID().toString().replace("-", "")
                    val created =
                        bus
                            .request(remote, "CreateSession") { token ->
                                "({'handle_token': <${variantString(
                                    token,
                                )}>, 'session_handle_token': <${variantString(sessionToken)}>},)"
                            }.await()
                    val session = created["session_handle"] as String
                    assertTrue(session.startsWith(GioSessionBus.ROOT + "/session/"))
                    bus
                        .request(remote, "SelectDevices") { token ->
                            "(objectpath ${variantString(
                                session,
                            )}, {'handle_token': <${variantString(token)}>, 'types': <uint32 1>})"
                        }.await()
                    // Deliberately do not call Start/Notify: this test has no user consent and sends no input.
                    bus.call("org.freedesktop.portal.Session", "Close", "()", session).await()
                    Unit
                }
            }
        }

    @Test
    fun `native GIO receives version and asynchronous session response before clean shutdown`() =
        runBlocking {
            withTimeout(15_000) {
                GioSessionBus().use { bus ->
                    bus.registerHostApp(PORTAL_APP_ID).await()
                    assertTrue(bus.uniqueName.startsWith(":"))
                    val version =
                        bus
                            .call(
                                "org.freedesktop.DBus.Properties",
                                "Get",
                                "('org.freedesktop.portal.GlobalShortcuts', 'version')",
                            ).await()
                    assertTrue((version.single() as Number).toInt() >= 1)
                    val sessionToken = "np_test_" + UUID.randomUUID().toString().replace("-", "")
                    val response =
                        bus
                            .request(GioSessionBus.SHORTCUTS, "CreateSession") { token ->
                                "({'handle_token': <${variantString(
                                    token,
                                )}>, 'session_handle_token': <${variantString(sessionToken)}>},)"
                            }.await()
                    val session = response["session_handle"] as String
                    assertTrue(session.startsWith(GioSessionBus.ROOT + "/session/"))
                    bus.call("org.freedesktop.portal.Session", "Close", "()", session).await()
                    Unit
                }
            }
        }
}
