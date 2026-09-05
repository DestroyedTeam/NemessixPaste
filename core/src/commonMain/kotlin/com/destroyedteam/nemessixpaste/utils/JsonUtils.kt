package com.destroyedteam.nemessixpaste.utils

import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.item.ColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.serializer.Base64ByteArraySerializer
import com.destroyedteam.nemessixpaste.serializer.HtmlPasteItemSerializer
import com.destroyedteam.nemessixpaste.serializer.PasteDataSerializer
import com.destroyedteam.nemessixpaste.serializer.RtfPasteItemSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.SerializersModuleBuilder
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

expect fun getJsonUtils(): JsonUtils

interface JsonUtils {

    val JSON: Json

    fun createJSON(): Json =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            serializersModule =
                SerializersModule {
                    contextual(ByteArray::class, Base64ByteArraySerializer())
                    contextual(PasteData::class, PasteDataSerializer())

                    polymorphic(PasteItem::class) {
                        subclass(ColorPasteItem::class)
                        subclass(FilesPasteItem::class)
                        subclass(HtmlPasteItem::class, HtmlPasteItemSerializer())
                        subclass(ImagesPasteItem::class)
                        subclass(RtfPasteItem::class, RtfPasteItemSerializer())
                        subclass(TextPasteItem::class)
                        subclass(UrlPasteItem::class)
                    }

                    polymorphic(FileInfoTree::class) {
                        subclass(SingleFileInfoTree::class)
                        subclass(DirFileInfoTree::class)
                    }

                    extSerializerModule()
                }
        }

    fun SerializersModuleBuilder.extSerializerModule() {}
}
