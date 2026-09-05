-keep class org.cef.** { *; }
-keep class kotlinx.coroutines.swing.SwingDispatcherFactory

# JNA resolves these macOS native entry points and callback signatures at
# runtime. Renaming either side breaks release builds without a compile error.
-keep interface com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi { *; }
-keep interface com.destroyedteam.nemessixpaste.platform.macos.api.MenuCallback { *; }
-keep interface com.destroyedteam.nemessixpaste.platform.macos.api.LeftClickCallback { *; }

# Windows and Linux still use ComposeNativeTray; retain its JNI/JNA-facing
# symbols when the desktop release is minimized and obfuscated.
-keep class dev.nucleusframework.composenativetray.** { *; }
-keep interface dev.nucleusframework.composenativetray.** { *; }
