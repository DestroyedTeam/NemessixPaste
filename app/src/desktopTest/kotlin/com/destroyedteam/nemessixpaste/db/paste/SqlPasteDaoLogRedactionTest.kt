package com.destroyedteam.nemessixpaste.db.paste

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopTextTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqlPasteDaoLogRedactionTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "redaction-test-instance",
            appVersion = "0.3.4",
            appRevision = "test",
            userName = "testUser",
        )

    private val searchContentService =
        object : SearchContentService {
            override fun createSearchContent(
                source: String?,
                searchContentList: List<String>,
            ): String =
                (listOfNotNull(source?.lowercase()) + searchContentList.map { it.lowercase() })
                    .joinToString(" ")

            override fun createSearchTerms(queryString: String): List<String> =
                queryString.trim().split("\\s+".toRegex()).filter { it.isNotBlank() }
        }

    @Test
    fun `searchPasteData and searchPasteDataFlow never emit raw search terms at any log level`() =
        runTest {
            val driverFactory = TestDriverFactory()
            val database = createDatabase(driverFactory)
            val pasteDao =
                SqlPasteDao(
                    appInfo = appInfo,
                    database = database,
                    pasteItemReader = DefaultPasteItemReader(),
                    searchContentService = searchContentService,
                    taskSubmitter = mockk<TaskSubmitter>(relaxed = true),
                    userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                )

            val secretTermOne = "SuperSecretAuditPassword123!"
            val secretTermTwo = "UltraPrivateToken98765"
            val textItem =
                createTextPasteItem(
                    identifiers = listOf(DesktopTextTypePlugin.TEXT),
                    text = "Vault entry $secretTermOne and $secretTermTwo",
                )
            pasteDao.createPasteData(
                PasteData(
                    appInstanceId = appInfo.appInstanceId,
                    pasteAppearItem = textItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    source = "PasswordVault",
                    size = textItem.size,
                    hash = textItem.hash,
                    pasteState = PasteState.LOADED,
                    createTime = DateUtils.nowEpochMilliseconds(),
                ),
            )

            val daoLogger = LoggerFactory.getLogger(SqlPasteDao::class.java) as Logger
            val previousLevel = daoLogger.level
            val appender = ListAppender<ILoggingEvent>().apply { start() }
            daoLogger.level = Level.TRACE
            daoLogger.addAppender(appender)

            try {
                val directResults =
                    pasteDao.searchPasteData(
                        searchTerms = listOf(secretTermOne, secretTermTwo),
                        local = true,
                        pasteTypeList = listOf(PasteType.TEXT_TYPE.type),
                        sort = true,
                        tag = null,
                        limit = 50,
                    )
                assertEquals(1, directResults.size)

                val emptyResults =
                    pasteDao.searchPasteData(
                        searchTerms = emptyList(),
                        limit = 50,
                    )
                assertEquals(1, emptyResults.size)

                val flowResults =
                    pasteDao
                        .searchPasteDataFlow(
                            searchTerms = listOf(secretTermOne),
                            local = null,
                            pasteTypeList = emptyList(),
                            sort = true,
                            tag = null,
                            limit = 50,
                        ).first()
                assertEquals(1, flowResults.size)

                // Force an error in searchPasteDataFlow to exercise the .catch ERROR logger too.
                driverFactory.closeDriver()
                runCatching {
                    pasteDao
                        .searchPasteDataFlow(
                            searchTerms = listOf(secretTermOne, secretTermTwo),
                            local = true,
                            pasteTypeList = listOf(PasteType.TEXT_TYPE.type),
                            sort = true,
                            tag = 7L,
                            limit = 10,
                        ).first()
                }

                val capturedEvents = appender.list.toList()
                assertTrue(
                    capturedEvents.any {
                        it.level == Level.DEBUG && it.formattedMessage.contains("termCount=2")
                    },
                    "Expected redacted DEBUG metadata log with termCount=2",
                )
                assertTrue(
                    capturedEvents.any { it.level == Level.ERROR },
                    "Expected ERROR event from closed-driver searchPasteDataFlow catch block",
                )

                val forbiddenSubstrings =
                    listOf(
                        secretTermOne,
                        secretTermOne.lowercase(),
                        secretTermTwo,
                        secretTermTwo.lowercase(),
                        "pasteSearchContent:",
                    )
                for (event in capturedEvents) {
                    val rendered = renderFullEvent(event)
                    for (forbidden in forbiddenSubstrings) {
                        assertFalse(
                            rendered.contains(forbidden, ignoreCase = true),
                            "Log event at level ${event.level} leaked '$forbidden': $rendered",
                        )
                    }
                    if (event.level.isGreaterOrEqual(Level.INFO)) {
                        assertFalse(
                            event.formattedMessage.contains("Performing search") ||
                                event.formattedMessage.contains("Creating paste"),
                            "Search query setup/execution logs must be demoted to DEBUG, got ${event.level}: " +
                                event.formattedMessage,
                        )
                    }
                }
            } finally {
                daoLogger.detachAppender(appender)
                appender.stop()
                daoLogger.level = previousLevel
                driverFactory.closeDriver()
            }
        }

    private fun renderFullEvent(event: ILoggingEvent): String =
        buildString {
            append(event.message)
            append('\n')
            append(event.formattedMessage)
            event.argumentArray?.forEach { arg ->
                append('\n')
                append(arg?.toString().orEmpty())
            }
            event.throwableProxy?.let { proxy ->
                append('\n')
                append(ThrowableProxyUtil.asString(proxy))
            }
        }
}
