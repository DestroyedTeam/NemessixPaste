package com.destroyedteam.nemessixpaste.i18n

import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.task.SqlTaskDao
import com.destroyedteam.nemessixpaste.i18n.DesktopGlobalCopywriter.Companion.EMPTY_STRING
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.EN
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.LANGUAGE_LIST
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.task.TaskExecutor
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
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
        val languageList = LANGUAGE_LIST
        val copywriterMap: Map<String, Copywriter> =
            languageList.associateWith { language ->
                DesktopCopywriter(language)
            }

        val enCopywriter = copywriterMap[EN]

        assertTrue(enCopywriter != null, "English copywriter should not be null")

        val enKeys = enCopywriter.getKeys()

        copywriterMap.filter { (key, _) -> key != EN }.forEach { (key, copywriter) ->
            val keys = copywriter.getKeys()

            assertTrue(
                enKeys.containsAll(keys),
                "All keys in $key should be a subset of English keys. Missing keys: ${keys - enKeys.joinToString(",")}",
            )

            keys.forEach {
                // Exercise formatted entries with enough values for multi-field accessibility
                // templates; String.format intentionally ignores surplus arguments.
                assertTrue { copywriter.getText(it, "", "", "", "") != EMPTY_STRING }
            }
        }
    }
}
