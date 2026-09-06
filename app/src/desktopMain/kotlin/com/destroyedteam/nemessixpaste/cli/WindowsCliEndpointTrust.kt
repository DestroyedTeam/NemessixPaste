package com.destroyedteam.nemessixpaste.cli

import com.sun.jna.platform.win32.Advapi32Util
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.UserPrincipal

/** Windows profile ownership is not the session identity: profiles may belong to SYSTEM. */
internal fun trustedWindowsCliPath(
    path: Path,
    requirePrivate: Boolean,
): Boolean {
    if (Files.isSymbolicLink(path)) return false
    val lookup = path.fileSystem.userPrincipalLookupService
    val currentUser = lookup.lookupPrincipalByName(Advapi32Util.getUserName())
    // These privileged identities can already administer the current process.
    // Resolve well-known SIDs rather than English names on localized Windows.
    val trusted =
        setOf(
            currentUser,
            lookup.lookupPrincipalByName(Advapi32Util.getAccountBySid("S-1-5-18").fqn),
            lookup.lookupPrincipalByName(Advapi32Util.getAccountBySid("S-1-5-32-544").fqn),
        )
    val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java, NOFOLLOW_LINKS) ?: return false
    return trustedWindowsCliAcl(view.owner, view.acl, trusted, requirePrivate)
}

/** Conservative DACL validation: do not depend on ALLOW/DENY ordering to excuse broad grants. */
internal fun trustedWindowsCliAcl(
    owner: UserPrincipal,
    acl: List<AclEntry>,
    trusted: Set<UserPrincipal>,
    requirePrivate: Boolean,
): Boolean {
    if (owner !in trusted || acl.isEmpty()) return false
    val mutableAccess =
        setOf(
            AclEntryPermission.WRITE_DATA,
            AclEntryPermission.APPEND_DATA,
            AclEntryPermission.WRITE_NAMED_ATTRS,
            AclEntryPermission.WRITE_ATTRIBUTES,
            AclEntryPermission.DELETE,
            AclEntryPermission.DELETE_CHILD,
            AclEntryPermission.WRITE_ACL,
            AclEntryPermission.WRITE_OWNER,
        )
    val forbidden =
        if (requirePrivate) {
            mutableAccess +
                setOf(AclEntryPermission.READ_DATA, AclEntryPermission.READ_NAMED_ATTRS, AclEntryPermission.EXECUTE)
        } else {
            mutableAccess
        }
    return acl.none { entry ->
        entry.type() == AclEntryType.ALLOW &&
            AclEntryFlag.INHERIT_ONLY !in entry.flags() &&
            entry.principal() !in trusted &&
            entry.permissions().any { it in forbidden }
    }
}
