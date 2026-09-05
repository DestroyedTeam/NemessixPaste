package com.destroyedteam.nemessixpaste.paste.item

import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.PasteItem.Companion.getExtraInfoFromJson
import com.destroyedteam.nemessixpaste.paste.item.PasteItem.Companion.parseStoredIdentifiers
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties.BACKGROUND
import com.destroyedteam.nemessixpaste.serializer.RtfPasteItemSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

@Serializable(with = RtfPasteItemSerializer::class)
class RtfPasteItem(
    override val identifiers: List<String>,
    override val hash: String,
    override val rtf: String,
    override val size: Long,
    override val extraInfo: JsonObject? = null,
) : PasteItem,
    PasteRtf {

    constructor(jsonObject: JsonObject) : this(
        identifiers = parseStoredIdentifiers(jsonObject["identifiers"]!!.jsonPrimitive.content),
        hash = jsonObject["hash"]!!.jsonPrimitive.content,
        size = jsonObject["size"]!!.jsonPrimitive.long,
        rtf = jsonObject["rtf"]!!.jsonPrimitive.content,
        extraInfo = getExtraInfoFromJson(jsonObject),
    )

    override fun getBackgroundColor(): Int =
        extraInfo?.let { json ->
            runCatching {
                json[BACKGROUND]?.jsonPrimitive?.int
            }.getOrNull()
        } ?: 0

    override fun bind(pasteCoordinate: PasteCoordinate): RtfPasteItem = this

    override fun copy(extraInfo: JsonObject?): RtfPasteItem =
        RtfPasteItem(
            identifiers = identifiers,
            hash = hash,
            rtf = rtf,
            size = size,
            extraInfo = extraInfo,
        )

    override fun getPasteType(): PasteType = PasteType.RTF_TYPE

    override fun isValid(): Boolean =
        hash.isNotEmpty() &&
            size > 0 &&
            rtf.isNotEmpty()

    override fun toStoredJson(): String =
        buildJsonObject {
            put("type", getPasteType().type)
            put("identifiers", identifiers.joinToString(","))
            put("hash", hash)
            put("size", size)
            put("rtf", rtf)
            extraInfo?.let { put("extraInfo", it) }
        }.toString()
}
