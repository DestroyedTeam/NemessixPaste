package com.destroyedteam.nemessixpaste.cli

import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.UserPrincipal
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsCliEndpointTrustTest {
    private val user = UserPrincipal { "user" }
    private val system = UserPrincipal { "system" }
    private val administrators = UserPrincipal { "administrators" }
    private val everyone = UserPrincipal { "everyone" }
    private val trusted = setOf(user, system, administrators)

    private fun allow(
        principal: UserPrincipal,
        vararg permissions: AclEntryPermission,
    ): AclEntry =
        AclEntry
            .newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(principal)
            .setPermissions(*permissions)
            .build()

    @Test
    fun `system owned private paths are accepted without trusting other users`() {
        val acl = trusted.map { allow(it, *AclEntryPermission.entries.toTypedArray()) }
        assertTrue(trustedWindowsCliAcl(system, acl, trusted, requirePrivate = true))
        assertTrue(trustedWindowsCliAcl(administrators, acl, trusted, requirePrivate = true))
        assertFalse(trustedWindowsCliAcl(everyone, acl, trusted, requirePrivate = true))
        assertFalse(trustedWindowsCliAcl(user, emptyList(), trusted, requirePrivate = true))
    }

    @Test
    fun `foreign read access is rejected for endpoint contents`() {
        val acl = listOf(allow(user, AclEntryPermission.READ_DATA), allow(everyone, AclEntryPermission.READ_DATA))
        assertFalse(trustedWindowsCliAcl(user, acl, trusted, requirePrivate = true))
        assertTrue(trustedWindowsCliAcl(user, acl, trusted, requirePrivate = false))
    }

    @Test
    fun `foreign mutations are rejected for endpoint and parent`() {
        for (permission in listOf(
            AclEntryPermission.WRITE_DATA,
            AclEntryPermission.WRITE_ACL,
            AclEntryPermission.DELETE_CHILD,
        )) {
            val acl = listOf(allow(user, AclEntryPermission.READ_DATA), allow(everyone, permission))
            assertFalse(trustedWindowsCliAcl(user, acl, trusted, requirePrivate = true))
            assertFalse(trustedWindowsCliAcl(user, acl, trusted, requirePrivate = false))
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `real user temp file trusts its ACL and rejects added broad read access`() {
        val file = Files.createTempFile("nemessix-acl-", ".test")
        val view = Files.getFileAttributeView(file, AclFileAttributeView::class.java)
        val acl = view.acl
        try {
            assertTrue(trustedWindowsCliPath(file, requirePrivate = true))
            val broad =
                file.fileSystem.userPrincipalLookupService.lookupPrincipalByName(
                    com.sun.jna.platform.win32.Advapi32Util
                        .getAccountBySid("S-1-1-0")
                        .fqn,
                )
            view.acl = acl + allow(broad, AclEntryPermission.READ_DATA)
            assertFalse(trustedWindowsCliPath(file, requirePrivate = true))
        } finally {
            view.acl = acl
            Files.delete(file)
        }
    }
}
