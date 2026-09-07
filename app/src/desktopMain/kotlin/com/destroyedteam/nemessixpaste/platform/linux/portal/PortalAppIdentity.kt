package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.app.linuxDesktopExecArgument
import com.destroyedteam.nemessixpaste.app.resolveLinuxAutoStartLauncherPath
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import java.nio.file.Files
import java.nio.file.Path

internal const val PORTAL_APP_ID = "com.destroyedteam.nemessixpaste"
private const val MANAGED_ENTRY = "# NemessixPaste portal identity"

/** Portable packages need a desktop ID too, even when no system installer was used. */
internal fun ensurePortalDesktopEntry(
    paths: AppPathProvider,
    environment: (String) -> String? = System::getenv,
) {
    val launcher =
        resolveLinuxAutoStartLauncherPath(paths.pasteAppPath, environment("APPIMAGE"), environment("APPDIR"))
            ?: error("No stable Linux launcher for desktop portal registration")
    val userData =
        environment("XDG_DATA_HOME")?.takeIf { it.startsWith("/") }
            ?: paths.userHome.resolve(".local/share").toString()
    val systemData = environment("XDG_DATA_DIRS")?.split(':') ?: listOf("/usr/local/share", "/usr/share")
    if (systemData.filter { it.startsWith("/") }.any {
            Files.isRegularFile(Path.of(it, "applications", "$PORTAL_APP_ID.desktop"))
        }
    ) {
        return
    }
    writePortalDesktopEntry(Path.of(userData, "applications", "$PORTAL_APP_ID.desktop"), launcher.toString())
}

internal fun writePortalDesktopEntry(
    destination: Path,
    launcher: String,
) {
    // Never replace a user-maintained desktop file or enable autostart. The entry
    // must be visible: GNOME excludes NoDisplay applications from the settings
    // panel that lets users change/revoke their global shortcut bindings.
    if (Files.exists(destination) && !Files.readString(destination).startsWith(MANAGED_ENTRY)) return
    val argument = requireNotNull(linuxDesktopExecArgument(launcher)) { "Invalid Linux launcher path" }
    val entry =
        """
        $MANAGED_ENTRY
        [Desktop Entry]
        Type=Application
        Name=NemessixPaste
        Exec=$argument
        Icon=nemessixpaste
        NoDisplay=false
        Terminal=false
        Categories=Utility;
        StartupWMClass=NemessixPaste
        """.trimIndent() + "\n"
    if (Files.exists(destination) && Files.readString(destination) == entry) return
    Files.createDirectories(destination.parent)
    Files.writeString(destination, entry)
}
