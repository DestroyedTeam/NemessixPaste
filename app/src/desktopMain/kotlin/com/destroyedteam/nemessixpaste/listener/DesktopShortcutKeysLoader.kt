package com.destroyedteam.nemessixpaste.listener

import androidx.compose.ui.util.fastAll
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.DesktopResourceUtils
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import okio.Path
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Properties
import kotlin.collections.iterator

class DesktopShortcutKeysLoader(
    private val platform: Platform,
    private val shortcutKeysAction: ShortcutKeysAction,
) : ShortcutKeysLoader {
    private val keyboardKeys = getDesktopKeyboardKeys(platform)

    private val comparator = keyboardKeys.getComparator()

    private val map: Map<Int, KeyboardKeyDefine> =
        keyboardKeys.allKeys

    @Suppress("UNCHECKED_CAST")
    override fun load(platformName: String): ShortcutKeysCore {
        val properties = DesktopResourceUtils.loadProperties("shortcut_keys/$platformName.properties")
        val keys = loadKeys(properties)
        val consumer: EventConsumer<Any> = toConsumer(keys) as EventConsumer<Any>
        return ShortcutKeysCore(consumer, keys)
    }

    @Suppress("UNCHECKED_CAST")
    override fun load(path: Path): ShortcutKeysCore {
        val properties = Properties()
        InputStreamReader(path.toFile().inputStream(), StandardCharsets.UTF_8).use { inputStreamReader ->
            properties.load(inputStreamReader)
        }
        val keys = loadKeys(properties)
        val consumer: EventConsumer<Any> = toConsumer(keys) as EventConsumer<Any>
        return ShortcutKeysCore(consumer, keys)
    }

    private fun toConsumer(keys: LinkedHashMap<String, List<KeyboardKey>>): EventConsumer<NativeKeyEvent> {
        val keyboardKeySet: Set<KeyboardKey> = keys.values.flatten().toSet()

        val matchMap: Map<Int, (NativeKeyEvent) -> Boolean> =
            keyboardKeySet.associate { info ->
                info.code to { event ->
                    (
                        map[info.code]?.match?.let { match ->
                            match(event)
                        } == true
                    )
                }
            }

        // The system paste keystroke (e.g. Cmd+V / Ctrl+V) is reserved: NemessixPaste
        // simulates it to perform a paste, and that simulated keystroke is seen again
        // by the global listener. If any other action is bound to the same combination
        // (stale config or a hand-edited properties file), firing it would re-simulate
        // the paste and loop forever (issue #4500). Always protect both the configured
        // paste chord AND the platform default system paste chord (even when `paste=` is
        // empty/unconfigured) so `show_search` can never silently hijack system paste.
        val pasteKeys: List<KeyboardKey> = keys[DesktopShortcutKeys.PASTE] ?: emptyList()
        val defaultSystemPasteKeys: List<KeyboardKey> =
            listOf(
                if (platform.isMacos()) keyboardKeys.COMMAND else keyboardKeys.CTRL,
                keyboardKeys.V,
            )
        val reservedConflictKeys: Set<String> =
            keys
                .filter { (name, combo) ->
                    name != DesktopShortcutKeys.PASTE &&
                        (
                            (pasteKeys.isNotEmpty() && combo.sameShortcutAs(pasteKeys)) ||
                                combo.sameShortcutAs(defaultSystemPasteKeys)
                        )
                }.keys

        return EventConsumer { event ->
            for (entry in keys) {
                entry.value
                    .toList()
                    .fastAll { info ->
                        val eventCheck = matchMap[info.code] ?: { false }
                        eventCheck(event)
                    }.let { match ->
                        if (match) {
                            if (entry.key in reservedConflictKeys) {
                                return@EventConsumer false
                            }
                            shortcutKeysAction.action(entry.key, event)
                            // SHOW_SEARCH is an exclusive global hotkey.  Without
                            // native suppression, Shift/Ctrl+Cmd+V also falls through
                            // to the foreground application's Cmd+V handler after the
                            // shelf opens.  PASTE is deliberately not exclusive: it is
                            // the system paste combination used by our paste injector.
                            return@EventConsumer entry.key == DesktopShortcutKeys.SHOW_SEARCH
                        }
                    }
            }
            false
        }
    }

    private fun loadKeys(properties: Properties): LinkedHashMap<String, List<KeyboardKey>> =
        properties
            .map { it.key.toString() to parseKeys(it.value.toString()) }
            .filter { it.second.isNotEmpty() }
            .sortedByDescending { it.second.size }
            .toMap(LinkedHashMap())

    private fun parseKeys(define: String): List<KeyboardKey> =
        define
            .split("+")
            .filter { it != "" }
            .mapNotNull {
                runCatching {
                    val code = it.toInt()
                    map[code]
                }.getOrNull()
            }.sortedWith(comparator)
}
