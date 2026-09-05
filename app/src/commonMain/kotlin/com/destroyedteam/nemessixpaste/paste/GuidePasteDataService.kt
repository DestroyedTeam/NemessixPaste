package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppLaunchState
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

abstract class GuidePasteDataService(
    private val appInfo: AppInfo,
    private val appLaunchState: AppLaunchState,
    private val copywriter: GlobalCopywriter,
    private val pasteDao: PasteDao,
    private val pasteItemReader: PasteItemReader,
    private val searchContentService: SearchContentService,
) {

    companion object {
        const val NEMESSIXPASTE_GUIDE = "NemessixPaste Guide"
        const val LEGACY_UPSTREAM_GUIDE = "CrossPaste Guide"
        const val NEMESSIXPASTE_GITHUB_URL = "https://github.com/DestroyedTeam/NemessixPaste"
    }

    private val codecsUtils = getCodecsUtils()

    abstract val guideKey: String

    fun isFirstLaunch(): Boolean = appLaunchState.firstLaunch

    suspend fun saveData() {
        for (i in 5 downTo 0) {
            val pasteData = getGuidePasteData(i)
            pasteDao.createPasteData(pasteData)
        }
    }

    private fun buildJson(index: Int): JsonObject =
        buildJsonObject {
            put("guideIndex", index)
        }

    private fun getGuideIndexFromJson(jsonObject: JsonObject): Int? = jsonObject["guideIndex"]?.jsonPrimitive?.int

    suspend fun updateData() {
        val pasteDataList =
            listOf(NEMESSIXPASTE_GUIDE, LEGACY_UPSTREAM_GUIDE)
                .flatMap { pasteDao.searchBySource(it) }
        if (pasteDataList.isNotEmpty()) {
            pasteDataList.forEach { pasteData ->
                pasteData.pasteAppearItem?.let { pasteItem ->
                    val oldSize = pasteItem.size
                    pasteItem.extraInfo?.let { extraInfo ->
                        getGuideIndexFromJson(extraInfo)?.let { index ->
                            val newPasteItem = getGuidePasteItem(index)
                            pasteDao.updatePasteAppearItemIfUnchanged(
                                expectedPasteData = pasteData,
                                pasteItem = newPasteItem,
                                pasteSearchContent =
                                    searchContentService.createSearchContent(
                                        pasteData.source,
                                        pasteItemReader.getSearchContent(newPasteItem),
                                    ),
                                addedSize = newPasteItem.size - oldSize,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun getGuidePasteItem(index: Int): PasteItem {
        val extraInfo = buildJson(index)

        return if (index == 5) {
            createUrlPasteItem(
                url = NEMESSIXPASTE_GITHUB_URL,
                extraInfo = extraInfo,
            )
        } else {
            val text = copywriter.getText("$guideKey$index").replace("\\n", "\n")
            createTextPasteItem(
                text = text,
                extraInfo = extraInfo,
            )
        }
    }

    private fun getGuidePasteData(index: Int): PasteData =
        if (index == 5) {
            val githubUrl = NEMESSIXPASTE_GITHUB_URL
            val githubUrlBytes = githubUrl.encodeToByteArray()
            val githubUrlHash = codecsUtils.hash(githubUrlBytes)
            val githubUrlSize = githubUrlBytes.size.toLong()
            PasteData(
                appInstanceId = appInfo.appInstanceId,
                favorite = false,
                pasteAppearItem = getGuidePasteItem(index),
                pasteCollection = PasteCollection(listOf()),
                pasteType = PasteType.URL_TYPE.type,
                source = NEMESSIXPASTE_GUIDE,
                size = githubUrlSize,
                hash = githubUrlHash,
                pasteState = PasteState.LOADED,
            )
        } else {
            val text = copywriter.getText("$guideKey$index").replace("\\n", "\n")
            val byteArray = text.encodeToByteArray()
            val size = byteArray.size.toLong()
            val hash = codecsUtils.hash(byteArray)

            PasteData(
                appInstanceId = appInfo.appInstanceId,
                favorite = false,
                pasteAppearItem = getGuidePasteItem(index),
                pasteCollection = PasteCollection(listOf()),
                pasteType = PasteType.TEXT_TYPE.type,
                source = NEMESSIXPASTE_GUIDE,
                size = size,
                hash = hash,
                pasteState = PasteState.LOADED,
            )
        }

    fun initData() =
        runBlocking {
            if (isFirstLaunch()) {
                if (pasteDao.getSize(allOrTagged = true) == 0L) {
                    saveData()
                }
            }
        }
}
