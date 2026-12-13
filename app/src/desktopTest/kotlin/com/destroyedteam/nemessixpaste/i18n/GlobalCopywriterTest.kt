package com.destroyedteam.nemessixpaste.i18n

import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.task.SqlTaskDao
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.EN
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.LANGUAGE_LIST
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.task.TaskExecutor
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlobalCopywriterTest {

    @Test
    fun testDefaultLanguage() {
        val configDirPath = Files.createTempDirectory("configDir").toOkioPath()
        configDirPath.toFile().deleteOnExit()
        val configPath = configDirPath.resolve("appConfig.json")

        @Suppress("UNCHECKED_CAST")
        val configManager =
            DesktopConfigManager(
                OneFilePersist(configPath),
                DesktopLocaleUtils,
            ) as CommonConfigManager

        configManager.updateConfig("language", "")

        val database = createDatabase(TestDriverFactory())

        val taskDao = SqlTaskDao(database)

        val copywriter = DesktopGlobalCopywriter(configManager, lazy { TaskExecutor(listOf(), taskDao) }, taskDao)
        assertEquals(EN, copywriter.language())
    }

    @Test
    fun testI18nKeys() {
        val languages = setOf("en", "zh", "zh_hant", "de", "es", "fa", "fr", "ja", "ko", "pt")
        assertEquals(languages, LANGUAGE_LIST.toSet())

        // Read each bundle directly so fallback and formatting cannot hide missing or malformed translations.
        val bundles =
            languages.associateWith { language ->
                val stream = requireNotNull(javaClass.getResourceAsStream("/i18n/$language.properties"))
                stream.bufferedReader(Charsets.UTF_8).use { reader -> Properties().apply { load(reader) } }
            }
        val english = bundles.getValue(EN)
        val keys = english.stringPropertyNames()
        val placeholder = Regex("""%(?:\d+\$)?[-#+ 0,(<]*\d*(?:\.\d+)?[tT]?[a-zA-Z%]""")
        val jargon = Regex("SyncGroup|L1", RegexOption.IGNORE_CASE)

        fun placeholders(value: String) = placeholder.findAll(value).map { it.value }.toList()

        bundles.forEach { (language, bundle) ->
            val actual = bundle.stringPropertyNames()
            assertEquals(keys, actual, "$language missing ${keys - actual}, extra ${actual - keys}")
            val copywriter = DesktopCopywriter(language)
            keys.forEach { key ->
                val value = bundle.getProperty(key)
                val entry = "$language/$key"
                assertTrue(value.isNotBlank(), "Blank translation for $entry")
                val expected = placeholders(english.getProperty(key))
                assertEquals(expected, placeholders(value), "Format mismatch for $entry")
                if (key.startsWith("syncgroup_upgrade_v2_")) {
                    assertTrue(!jargon.containsMatchIn(value), "Internal terminology in $entry")
                }
                assertTrue(copywriter.getText(key, 1, 2, 3, 4).isNotBlank(), "Blank formatted text for $entry")
            }
        }
    }
}
