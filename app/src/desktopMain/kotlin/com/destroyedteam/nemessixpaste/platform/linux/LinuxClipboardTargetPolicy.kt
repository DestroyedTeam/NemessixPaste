package com.destroyedteam.nemessixpaste.platform.linux

import com.destroyedteam.nemessixpaste.paste.LocalOnlyFlavor
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopImageTypePlugin
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Paths

/**
 * Centralizes empirical Linux X11/Wayland clipboard target filtering and image
 * flavor prioritization discovered during Debian 13 GNOME Wayland / XWayland
 * forensic probing:
 *
 * 1. Strict MIME allowlist: reading unknown custom `application/x-...` targets
 *    from Qt6/Wayland owners can stall single-threaded GUI event loops by >25x
 *    and trigger XWayland late `SelectionNotify` cross-contamination bleed.
 *    Crucially, OpenJDK AWT's `ClipboardTransferable` eagerly requests EVERY
 *    advertised X11 target in its constructor, so direct allowlisted X11
 *    capture must bypass `systemClipboard.getContents(null)` whenever possible.
 * 2. Single canonical `image/...` selection: Qt6 explodes a single `QImage` into
 *    12+ image targets (`xpm`, `xbm`, `ppm`, `pgm`, `pbm`, `ico`, `cur`, `bmp`,
 *    `jpg`, `jpeg`, `jfif`, `png`). Only ONE canonical target is selected by
 *    strict priority: `image/png > image/jpeg > image/webp > image/tiff > image/bmp`.
 * 3. Ephemeral XDG Portal token suppression: GNOME Files (Nautilus) advertises
 *    single-use `application/vnd.portal.files` and `application/vnd.portal.filetransfer`
 *    handles that mutate on every read and die on owner exit. They must never be
 *    read, persisted, or replayed.
 * 4. UTF-8 text target priority: Firefox ESR escapes non-ASCII CJK characters
 *    as `\uXXXX` in bare `text/plain`, `STRING`, and `TEXT`, placing real UTF-8
 *    only in `text/plain;charset=utf-8` and `UTF8_STRING`.
 */
object LinuxClipboardTargetPolicy {

    const val PORTAL_FILES_TARGET = "application/vnd.portal.files"
    const val PORTAL_FILE_TRANSFER_TARGET = "application/vnd.portal.filetransfer"
    private const val PORTAL_TARGET_PREFIX = "application/vnd.portal."

    val EPHEMERAL_PORTAL_TARGETS: Set<String> =
        setOf(
            PORTAL_FILES_TARGET,
            PORTAL_FILE_TRANSFER_TARGET,
        )

    /**
     * Strict priority order for selecting a single canonical image MIME type.
     */
    val CANONICAL_IMAGE_PRIORITY: List<String> =
        listOf(
            "image/png",
            "image/jpeg",
            "image/webp",
            "image/tiff",
            "image/bmp",
        )

    /**
     * Strict priority order for selecting a single plain-text X11 target.
     * UTF-8 targets MUST precede bare `text/plain` / `STRING` / `TEXT` so
     * Firefox ESR's `\uXXXX`-escaped ASCII targets are never chosen when UTF-8
     * is available.
     */
    val CANONICAL_PLAIN_TEXT_PRIORITY: List<String> =
        listOf(
            "text/plain;charset=utf-8",
            "utf8_string",
            "text/plain",
            "string",
            "text",
            "text/plain;charset=utf-16",
        )

    val CANONICAL_RTF_PRIORITY: List<String> =
        listOf(
            "text/rtf",
            "application/rtf",
        )

    private val FILE_LIST_BASE_MIMES: Set<String> =
        setOf(
            "text/uri-list",
            "x-special/gnome-copied-files",
            "application/x-java-file-list",
        )

    private val ALLOWED_X11_TEXT_ATOMS: Set<String> =
        setOf(
            "utf8_string",
            "string",
            "text",
        )

    private val ALLOWED_NON_IMAGE_BASE_MIMES: Set<String> =
        setOf(
            "text/plain",
            "text/html",
            "text/rtf",
            "application/rtf",
            "text/uri-list",
            "x-special/gnome-copied-files",
            "application/x-java-file-list",
            "application/x-java-url",
        )

    private val ALLOWED_IMAGE_ATOM_MIMES: Set<String> =
        CANONICAL_IMAGE_PRIORITY.toSet() + "image/jpg"

    private const val JAVA_IMAGE_MIME = "image/x-java-image"
    private const val JAVA_DATAFLAVOR_PREFIX = "java_dataflavor:"

    fun baseMimeType(raw: String): String =
        raw
            .substringBefore(';')
            .trim()
            .lowercase()

    fun normalizedTargetKey(raw: String): String =
        raw
            .trim()
            .lowercase()
            .replace(" ", "")

    fun isEphemeralPortalTarget(targetOrMime: String): Boolean {
        val base = baseMimeType(targetOrMime)
        return base in EPHEMERAL_PORTAL_TARGETS || base.startsWith(PORTAL_TARGET_PREFIX)
    }

    /**
     * OpenJDK's X11 clipboard (`XDataTransferer`) exports unregistered custom
     * `DataFlavor`s with a `JAVA_DATAFLAVOR:` prefix (for example,
     * `JAVA_DATAFLAVOR:application/x-local-only-flavor; class=java.lang.Boolean`).
     * Match both the bare MIME type and OpenJDK's encoded X11 target atom so
     * Linux self-writes marked with [LocalOnlyFlavor] are never re-captured and
     * bounced back across paired peers.
     */
    fun isLocalOnlyTarget(targetOrMime: String): Boolean {
        val trimmed = targetOrMime.trim()
        val unwrapped =
            if (trimmed.lowercase().startsWith(JAVA_DATAFLAVOR_PREFIX)) {
                trimmed.substring(JAVA_DATAFLAVOR_PREFIX.length)
            } else {
                trimmed
            }
        return baseMimeType(unwrapped) == flavorBaseMime(LocalOnlyFlavor)
    }

    fun isFileListTarget(targetOrMime: String): Boolean = baseMimeType(targetOrMime) in FILE_LIST_BASE_MIMES

    fun isAllowedX11Target(targetName: String): Boolean {
        val base = baseMimeType(targetName)
        if (base.isEmpty() || isEphemeralPortalTarget(base)) {
            return false
        }
        return base in ALLOWED_X11_TEXT_ATOMS ||
            base in ALLOWED_NON_IMAGE_BASE_MIMES ||
            base in ALLOWED_IMAGE_ATOM_MIMES
    }

    /**
     * Picks the single highest-priority canonical image MIME and its exact X11
     * target atom name from [targets], or `null` when no canonical image target
     * is present or when file-list targets are present (to avoid capturing file
     * manager thumbnail icons).
     */
    fun selectPreferredImageAtom(targets: Collection<String>): Pair<String, String>? {
        if (targets.isEmpty() || targets.any(::isFileListTarget)) {
            return null
        }
        val firstAtomByBase = LinkedHashMap<String, String>()
        for (target in targets) {
            val base = baseMimeType(target)
            if (base.isNotEmpty() && !firstAtomByBase.containsKey(base)) {
                firstAtomByBase[base] = target
            }
        }
        for (canonical in CANONICAL_IMAGE_PRIORITY) {
            firstAtomByBase[canonical]?.let { return canonical to it }
            if (canonical == "image/jpeg") {
                firstAtomByBase["image/jpg"]?.let { return canonical to it }
            }
        }
        return null
    }

    /**
     * Picks the single highest-priority plain-text X11 target atom from
     * [targets], preferring UTF-8 targets (`text/plain;charset=utf-8`,
     * `UTF8_STRING`) before bare `text/plain` / `STRING` / `TEXT`.
     */
    fun selectPreferredPlainTextAtom(targets: Collection<String>): String? {
        if (targets.isEmpty()) return null
        val byNormalized = LinkedHashMap<String, String>()
        for (target in targets) {
            val key = normalizedTargetKey(target)
            if (key.isNotEmpty() && !byNormalized.containsKey(key)) {
                byNormalized[key] = target
            }
        }
        for (candidate in CANONICAL_PLAIN_TEXT_PRIORITY) {
            byNormalized[candidate]?.let { return it }
        }
        return targets.firstOrNull { baseMimeType(it) == "text/plain" }
    }

    /**
     * Picks the single preferred RTF X11 target (`text/rtf` > `application/rtf`).
     */
    fun selectPreferredRtfAtom(targets: Collection<String>): Pair<String, String>? {
        if (targets.isEmpty()) return null
        for (canonical in CANONICAL_RTF_PRIORITY) {
            val matched = targets.firstOrNull { baseMimeType(it) == canonical }
            if (matched != null) {
                return canonical to matched
            }
        }
        return null
    }

    /**
     * Picks the preferred file-list X11 target (`text/uri-list` > `x-special/gnome-copied-files`).
     */
    fun selectPreferredFileListAtom(targets: Collection<String>): String? {
        if (targets.isEmpty()) return null
        return targets.firstOrNull { baseMimeType(it) == "text/uri-list" }
            ?: targets.firstOrNull { baseMimeType(it) == "x-special/gnome-copied-files" }
    }

    /**
     * Parses RFC 3986 `file://` URIs from `text/uri-list` or
     * `x-special/gnome-copied-files` bytes into concrete local [File] paths.
     */
    fun parseFileListTarget(
        targetName: String,
        bytes: ByteArray,
    ): List<File> {
        val text = bytes.toString(Charsets.UTF_8)
        val isGnomeCopied = baseMimeType(targetName) == "x-special/gnome-copied-files"
        val files = ArrayList<File>()
        for ((index, rawLine) in text.lineSequence().withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (isGnomeCopied && index == 0 && (line.equals("copy", true) || line.equals("cut", true))) {
                continue
            }
            if (!line.startsWith("file://", ignoreCase = true)) continue
            runCatching {
                Paths.get(URI(line)).toFile()
            }.getOrNull()?.let(files::add)
        }
        return files
    }

    /**
     * Deduplicates [rawTargets], strips ephemeral portal tokens and unknown custom
     * targets, and collapses all `image/...` targets to at most one canonical image
     * target according to [CANONICAL_IMAGE_PRIORITY].
     */
    fun filterAllowedTargets(rawTargets: List<String>): List<String> {
        if (rawTargets.isEmpty()) return emptyList()
        val deduped = rawTargets.distinct()
        val winningImageAtom = selectPreferredImageAtom(deduped)?.second
        val result = ArrayList<String>(deduped.size)
        for (target in deduped) {
            if (!isAllowedX11Target(target)) {
                continue
            }
            val base = baseMimeType(target)
            if (base.startsWith("image/")) {
                if (winningImageAtom != null && target == winningImageAtom) {
                    result.add(target)
                }
            } else {
                result.add(target)
            }
        }
        return result
    }

    fun isPureImageSelection(targets: Collection<String>?): Boolean {
        if (targets.isNullOrEmpty()) return false
        val hasCanonicalImage = selectPreferredImageAtom(targets) != null
        if (!hasCanonicalImage) return false
        return targets.none { raw ->
            val base = baseMimeType(raw)
            base in ALLOWED_X11_TEXT_ATOMS ||
                base in ALLOWED_NON_IMAGE_BASE_MIMES ||
                base == "compound_text" ||
                base == "text/richtext"
        }
    }

    fun imageFlavorPresentableName(canonicalMime: String): String =
        when (baseMimeType(canonicalMime)) {
            DesktopImageTypePlugin.IMAGE_PNG -> DesktopImageTypePlugin.IMAGE_PNG
            DesktopImageTypePlugin.IMAGE_JPEG -> DesktopImageTypePlugin.IMAGE_JPEG
            DesktopImageTypePlugin.IMAGE_TIFF -> DesktopImageTypePlugin.IMAGE_TIFF
            else -> DesktopImageTypePlugin.IMAGE
        }

    fun createCanonicalImageInputStreamFlavor(canonicalMime: String): DataFlavor {
        val normalized = baseMimeType(canonicalMime)
        return DataFlavor("$normalized; class=java.io.InputStream", imageFlavorPresentableName(normalized))
    }

    fun flavorBaseMime(flavor: DataFlavor): String = "${flavor.primaryType}/${flavor.subType}".lowercase()

    fun isAllowedNonImageFlavor(flavor: DataFlavor): Boolean {
        val base = flavorBaseMime(flavor)
        if (isEphemeralPortalTarget(base)) {
            return false
        }
        if (flavor == LocalOnlyFlavor || base == flavorBaseMime(LocalOnlyFlavor)) {
            return true
        }
        if (flavor == DataFlavor.stringFlavor ||
            (base == "application/x-java-serialized-object" && flavor.representationClass == String::class.java)
        ) {
            return true
        }
        return base in ALLOWED_NON_IMAGE_BASE_MIMES
    }

    /**
     * Picks the single winning image MIME for an AWT [Transferable]:
     * 1. Returns `null` when file-list flavors are present (file manager copies).
     * 2. Prefers the highest-priority MIME present across [preloadedImageMimes]
     *    and [flavors] in [CANONICAL_IMAGE_PRIORITY] order.
     * 3. Falls back to `image/x-java-image` only when none of the canonical
     *    stream image MIMEs exist.
     */
    fun selectCanonicalImageFlavorMime(
        flavors: Array<DataFlavor>,
        preloadedImageMimes: Set<String> = emptySet(),
    ): String? {
        if (flavors.any { isFileListTarget(flavorBaseMime(it)) }) {
            return null
        }
        val availableMimes = LinkedHashSet<String>()
        preloadedImageMimes.forEach { mime ->
            val base = baseMimeType(mime)
            if (base.startsWith("image/")) {
                availableMimes.add(if (base == "image/jpg") "image/jpeg" else base)
            }
        }
        for (flavor in flavors) {
            val base = flavorBaseMime(flavor)
            if (base.startsWith("image/")) {
                availableMimes.add(if (base == "image/jpg") "image/jpeg" else base)
            }
        }
        for (canonical in CANONICAL_IMAGE_PRIORITY) {
            if (canonical in availableMimes) {
                return canonical
            }
        }
        return if (JAVA_IMAGE_MIME in availableMimes) JAVA_IMAGE_MIME else null
    }

    /**
     * Filters and deduplicates AWT [DataFlavor]s according to the strict Linux
     * allowlist, ephemeral portal exclusion, and single-canonical-image rule.
     */
    fun filterTransferableFlavors(
        delegateFlavors: Array<DataFlavor>,
        preloadedImageMimes: Set<String> = emptySet(),
    ): List<DataFlavor> {
        val winningImageMime = selectCanonicalImageFlavorMime(delegateFlavors, preloadedImageMimes)
        val normalizedPreloaded =
            preloadedImageMimes
                .map { baseMimeType(it) }
                .map { if (it == "image/jpg") "image/jpeg" else it }
                .toSet()

        val result = ArrayList<DataFlavor>(delegateFlavors.size + 1)
        var includedWinningImageStream = false

        for (flavor in delegateFlavors) {
            val base = flavorBaseMime(flavor)
            if (isEphemeralPortalTarget(base)) {
                continue
            }
            if (base.startsWith("image/")) {
                val canonicalBase = if (base == "image/jpg") "image/jpeg" else base
                if (winningImageMime != null && canonicalBase == winningImageMime) {
                    if (result.none { it == flavor }) {
                        result.add(flavor)
                    }
                    if (InputStream::class.java.isAssignableFrom(flavor.representationClass)) {
                        includedWinningImageStream = true
                    }
                }
                continue
            }
            if (isAllowedNonImageFlavor(flavor) && result.none { it == flavor }) {
                result.add(flavor)
            }
        }

        if (winningImageMime != null &&
            winningImageMime in normalizedPreloaded &&
            !includedWinningImageStream
        ) {
            val synthesized = createCanonicalImageInputStreamFlavor(winningImageMime)
            if (result.none { it == synthesized }) {
                result.add(synthesized)
            }
        }
        return result
    }
}
