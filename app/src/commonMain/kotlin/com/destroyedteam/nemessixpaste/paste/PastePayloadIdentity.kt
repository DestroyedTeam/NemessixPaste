package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer

/**
 * A primary hash is only an index, not proof that two clipboard payloads match.
 * Keep all captured representations, whitespace and unknown metadata significant.
 * Storage coordinates are not content; generated names of a single owned image
 * are likewise incidental. File names and reference paths remain significant.
 *
 * Asynchronous OpenGraph title enrichment on a URL item and the per-copy `mtime`
 * timestamp stamped inside Apple's flat-RTFD v3 attribute table are derived/ephemeral
 * metadata rather than clipboard content differences, so both are normalized for
 * identity comparison while the stored payload bytes remain untouched.
 *
 * Resource checks run on the release service's IO dispatcher, outside SQLite
 * transactions. Work/memory are bounded per release, not per candidate. Missing,
 * shared, changed, symlinked or over-budget resources keep the new capture; they
 * must never cause us to delete the only usable copy.
 */
internal class PastePayloadIdentity(
    private val paths: UserDataPathProvider,
) {
    private val fs = getFileUtils().fileSystem
    private val codecsUtils = getCodecsUtils()
    private var remainingBytes = 64L * 1024 * 1024
    private var remainingNodes = 2048

    fun matches(
        kept: PasteData,
        captured: List<PasteItem>,
    ): Boolean =
        runCatching {
            if (kept.pasteState != PasteState.LOADED || captured.isEmpty()) return false
            if (kept.pasteType != captured.first().getPasteType().type ||
                kept.hash != captured.first().hash
            ) {
                return false
            }
            val old = kept.getPasteAppearItems().sortedBy { it.getPasteType().type }
            val new = captured.sortedBy { it.getPasteType().type }
            if (old.size != new.size ||
                old.sumOf(::normalizedItemSize) != new.sumOf(::normalizedItemSize) ||
                old.map(::shape) != new.map(::shape)
            ) {
                return false
            }

            val oldResources =
                old
                    .filterIsInstance<PasteFiles>()
                    .flatMap { it.getFilePaths(paths) }
                    .map { fs.canonicalize(it) }
            val disposableResources =
                new
                    .filterIsInstance<PasteFiles>()
                    .filter { !it.isRefFiles() }
                    .flatMap { it.getFilePaths(paths) }
                    .map { fs.canonicalize(it) }
            if (disposableResources.any { disposable -> oldResources.any { overlaps(disposable, it) } }) {
                return false
            }
            old.zip(new).all { (a, b) ->
                if (a is PasteFiles && b is PasteFiles) resourcesMatch(a, b) else true
            }
        }.getOrDefault(false)

    private fun normalizedItemSize(item: PasteItem): Long =
        when (item) {
            is UrlPasteItem ->
                item.url
                    .encodeToByteArray()
                    .size
                    .toLong()
            else -> item.size
        }

    private fun shape(item: PasteItem): JsonObject {
        val fields =
            getJsonUtils()
                .JSON
                .parseToJsonElement(item.toStoredJson())
                .jsonObject
                .toMutableMap()
        fields.remove("identifiers") // Transport flavor names, not payload bytes.
        if (item is UrlPasteItem) {
            // OpenGraph rendering enriches extraInfo.title and adds its UTF-8 byte count to
            // UrlPasteItem.size asynchronously after initial release. Ignore only that derived
            // title so re-copying the exact same URL reuses the enriched record.
            fields["size"] =
                JsonPrimitive(
                    item.url
                        .encodeToByteArray()
                        .size
                        .toLong(),
                )
            val extra = fields["extraInfo"]?.jsonObject?.toMutableMap()
            if (extra != null && extra.remove(PasteItemProperties.TITLE) != null) {
                if (extra.isEmpty()) {
                    fields.remove("extraInfo")
                } else {
                    fields["extraInfo"] = JsonObject(extra)
                }
            }
        }
        if (item is RtfPasteItem) {
            val extra = fields["extraInfo"]?.jsonObject?.toMutableMap()
            val encoded = extra?.get(RAW_RTFD_BASE64_V1)?.jsonPrimitive?.contentOrNull
            if (encoded != null) {
                val raw = runCatching { codecsUtils.base64Decode(encoded) }.getOrNull()
                val normalized =
                    raw
                        ?.takeIf { it.size.toLong() == item.size && codecsUtils.hash(it) == item.hash }
                        ?.let(::normalizeFlatRtfdV3ForIdentity)
                if (normalized != null) {
                    val normalizedHash = codecsUtils.hash(normalized)
                    fields["hash"] = JsonPrimitive(normalizedHash)
                    extra[RAW_RTFD_BASE64_V1] = JsonPrimitive(normalizedHash)
                    fields["extraInfo"] = JsonObject(extra)
                }
            }
        }
        if (item is PasteFiles && !item.isRefFiles()) {
            require(item.relativePathList.size == item.fileInfoTreeMap.size)
            val names =
                item.relativePathList.map { relative ->
                    val path = relative.toPath()
                    require(!path.isAbsolute && ".." !in path.segments)
                    require(path.name in item.fileInfoTreeMap)
                    path.name
                }
            require(names.toSet().size == names.size)
            fields.remove("basePath")
            val singleImage =
                item is ImagesPasteItem &&
                    item.count == 1L &&
                    item.fileInfoTreeMap.size == 1 &&
                    item.fileInfoTreeMap.values.single() is SingleFileInfoTree
            if (singleImage) {
                fields["relativePathList"] = JsonArray(listOf(JsonPrimitive("image")))
                fields["fileInfoTreeMap"] =
                    JsonObject(
                        mapOf(
                            "image" to
                                fields
                                    .getValue("fileInfoTreeMap")
                                    .jsonObject.values
                                    .single(),
                        ),
                    )
            } else {
                fields["relativePathList"] = JsonArray(names.map(::JsonPrimitive))
            }
        }
        return JsonObject(fields)
    }

    private fun resourcesMatch(
        old: PasteFiles,
        new: PasteFiles,
    ): Boolean {
        val a = old.getFilePaths(paths)
        val b = new.getFilePaths(paths)
        return a.size == b.size &&
            a.zip(b).all { (left, right) ->
                val tree = old.fileInfoTreeMap[left.name] ?: return false
                compareTree(left, right, tree, 0)
            }
    }

    private fun compareTree(
        a: Path,
        b: Path,
        tree: FileInfoTree,
        depth: Int,
    ): Boolean {
        if (depth > 32 || --remainingNodes < 0) return false
        val beforeA = fs.metadata(a)
        val beforeB = fs.metadata(b)
        if (beforeA.symlinkTarget != null || beforeB.symlinkTarget != null) return false
        return when (tree) {
            is SingleFileInfoTree -> {
                if (!beforeA.isRegularFile ||
                    !beforeB.isRegularFile ||
                    tree.size < 0 ||
                    beforeA.size != tree.size ||
                    beforeB.size != tree.size ||
                    tree.size > remainingBytes
                ) {
                    return false
                }
                remainingBytes -= tree.size
                val equal =
                    fs.source(a).buffer().use { left ->
                        fs.source(b).buffer().use { right ->
                            var remaining = tree.size
                            while (remaining > 0) {
                                val chunk = minOf(remaining, 32L * 1024)
                                if (left.readByteString(chunk) != right.readByteString(chunk)) return false
                                remaining -= chunk
                            }
                            left.exhausted() && right.exhausted()
                        }
                    }
                equal && stable(beforeA, fs.metadata(a)) && stable(beforeB, fs.metadata(b))
            }
            is DirFileInfoTree -> {
                if (!beforeA.isDirectory || !beforeB.isDirectory) return false
                val children = tree.iterator().asSequence().toList()
                if (children.any { (name, _) ->
                        name.isEmpty() ||
                            name == "." ||
                            name == ".." ||
                            name.toPath().segments.size != 1
                    }
                ) {
                    return false
                }
                val names = children.map { it.first }.sorted()
                if (fs.list(a).map { it.name }.sorted() != names ||
                    fs.list(b).map { it.name }.sorted() != names
                ) {
                    return false
                }
                children.all { (name, child) -> compareTree(a.resolve(name), b.resolve(name), child, depth + 1) } &&
                    stable(beforeA, fs.metadata(a)) &&
                    stable(beforeB, fs.metadata(b))
            }
        }
    }

    private fun stable(
        before: okio.FileMetadata,
        after: okio.FileMetadata,
    ): Boolean =
        before.size == after.size &&
            before.lastModifiedAtMillis == after.lastModifiedAtMillis &&
            before.createdAtMillis == after.createdAtMillis &&
            before.isRegularFile == after.isRegularFile &&
            before.isDirectory == after.isDirectory &&
            after.symlinkTarget == null

    private fun overlaps(
        a: Path,
        b: Path,
    ): Boolean =
        a == b ||
            a.toString().startsWith(b.toString().trimEnd('/', '\\') + Path.DIRECTORY_SEPARATOR) ||
            b.toString().startsWith(a.toString().trimEnd('/', '\\') + Path.DIRECTORY_SEPARATOR)

    private companion object {
        const val RAW_RTFD_BASE64_V1 = "rawRtfdBase64V1"
    }
}

/**
 * Strictly parses an Apple NSFileWrapper flat-RTFD v3 archive and zeroes only the 4-byte Unix
 * `mtime` field in each entry of the `"."` attribute section. Every filename, file payload byte
 * (`TXT.rtf` and any embedded attachments), and POSIX mode remains verbatim. Returns `null` on
 * any unrecognized or malformed layout so identity comparison fails closed to exact raw bytes.
 */
internal fun normalizeFlatRtfdV3ForIdentity(raw: ByteArray): ByteArray? {
    if (raw.size < 16) return null
    if (raw[0] != 'r'.code.toByte() ||
        raw[1] != 't'.code.toByte() ||
        raw[2] != 'f'.code.toByte() ||
        raw[3] != 'd'.code.toByte()
    ) {
        return null
    }
    if (readInt32LE(raw, 4) != 0 || readInt32LE(raw, 8) != 3) return null
    val entryCount = readInt32LE(raw, 12)
    if (entryCount !in 1..4096) return null

    var pos = 16
    val names = ArrayList<String>(entryCount)
    repeat(entryCount) {
        if (pos + 4 > raw.size) return null
        val nameLen = readInt32LE(raw, pos)
        pos += 4
        if (nameLen !in 1..4096 || pos + nameLen > raw.size) return null
        names.add(raw.decodeToString(pos, pos + nameLen))
        pos += nameLen
    }

    val lengths = IntArray(entryCount)
    var totalPayload = 0L
    for (i in 0 until entryCount) {
        if (pos + 4 > raw.size) return null
        val len = readInt32LE(raw, pos)
        pos += 4
        if (len < 0) return null
        lengths[i] = len
        totalPayload += len.toLong()
    }
    if (pos.toLong() + totalPayload != raw.size.toLong()) return null

    val normalized = raw.copyOf()
    var parsedAttrSection = false
    for (i in 0 until entryCount) {
        val sectionStart = pos
        val sectionLen = lengths[i]
        val sectionEnd = sectionStart + sectionLen
        if (names[i] == ".") {
            if (sectionLen < 12) return null
            val header = readInt32LE(raw, sectionStart)
            val payloadLen = readInt32LE(raw, sectionStart + 4)
            if (header != 1 || payloadLen != sectionLen - 8) return null
            val attrCount = readInt32LE(raw, sectionStart + 8)
            if (attrCount !in 0..4096) return null
            var p = sectionStart + 12
            repeat(attrCount) {
                if (p + 4 > sectionEnd) return null
                val nLen = readInt32LE(raw, p)
                p += 4
                if (nLen !in 0..4096 || p + nLen + 4 > sectionEnd) return null
                p += nLen
                val aLen = readInt32LE(raw, p)
                p += 4
                if (aLen < 4 || p + aLen > sectionEnd) return null
                normalized[p] = 0
                normalized[p + 1] = 0
                normalized[p + 2] = 0
                normalized[p + 3] = 0
                p += aLen
            }
            if (p != sectionEnd) return null
            parsedAttrSection = true
        }
        pos = sectionEnd
    }
    return if (parsedAttrSection) normalized else null
}

private fun readInt32LE(
    bytes: ByteArray,
    offset: Int,
): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)
