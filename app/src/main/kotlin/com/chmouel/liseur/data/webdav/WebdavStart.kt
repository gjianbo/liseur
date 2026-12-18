package com.chmouel.liseur.data.webdav

import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where a share's shelf starts, as a reader would type it.
 *
 * The account remembers the whole address — share root plus folder — and
 * the form shows the two halves it was told in, so a reader who fixes a
 * typo in the address does not silently lose the folder they chose.
 *
 * Decoded, because it goes back into a text field: `%E7%94%B5%E5%AD%90`
 * is the same folder as `电子书` and only one of them is readable.
 */
internal fun startPathOf(baseUrl: String, catalogUrl: String?): String {
    if (catalogUrl.isNullOrBlank()) return ""
    val base = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return ""
    val catalog = runCatching { URI(catalogUrl.trim()) }.getOrNull() ?: return ""
    if (!base.host.equals(catalog.host, ignoreCase = true)) return ""
    val basePath = base.path.orEmpty().trimEnd('/')
    val catalogPath = catalog.path.orEmpty().trimEnd('/')
    if (catalogPath == basePath) return ""
    if (basePath.isNotEmpty() && !catalogPath.startsWith("$basePath/")) return ""
    return catalogPath.removePrefix(basePath).trim('/')
}

/**
 * The folder [startPath] names on the share at [root], or null when the
 * path cannot be a folder there at all.
 *
 * A reader types `/电子书` or `电子书/`, and both mean the same one. `..`
 * is refused rather than resolved: a folder above the address that was
 * typed is not what anybody meant.
 */
internal fun startFolderUrl(root: String, startPath: String): HttpUrl? {
    val base = root.toHttpUrlOrNull() ?: return null
    val segments = startPath.split('/')
        .map(String::trim)
        .filter { it.isNotEmpty() && it != "." }
    if (segments.any { it == ".." }) return null
    if (segments.isEmpty()) return base
    return base.newBuilder().apply {
        segments.forEach { addPathSegment(it) }
        addPathSegment("")
    }.build()
}
