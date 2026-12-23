package com.chmouel.liseur.data.markdown

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/**
 * The bundle a Markdown book is uploaded as.
 *
 * This is the other half of `internal/gitbook` on the server (ADR 85): the
 * same four entries, the same field names, and the same rule that the reader
 * is the only renderer. Everything here exists so a book leaves this device in
 * a shape the server can validate without understanding Markdown, and so the
 * HTML a browser is served is the HTML this reader's anchors were recorded
 * against — a second renderer anywhere would move every `cssSelector` with it.
 *
 * The format is versioned as one unit. A server that does not know
 * [VERSION] refuses the archive, which is the only safe answer: a later
 * version may move entries or change what a chapter means, and a guess would
 * catalog a book nothing can open.
 */
internal object MdBundle {

    /** Wire constants; these names are the contract with the server. */
    const val FORMAT = "liseur-gitbook"
    const val VERSION = 1
    const val MANIFEST = "manifest.json"
    const val SOURCE_DIR = "source"
    const val HTML_DIR = "html"
    const val ASSETS_DIR = "assets"
    const val SUMMARY = "SUMMARY.md"
    const val MEDIA_TYPE = "application/vnd.liseur.gitbook+zip"

    suspend fun archiveDigest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val coroutine = currentCoroutineContext()
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutine.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 1980-01-01T00:00:00Z, the earliest timestamp a ZIP can hold.
     *
     * Every entry gets it, so two exports of one snapshot produce the same
     * bytes and the upload's digest keeps working as an idempotency key. Java
     * writes a DOS date from the default time zone, so the field is stable per
     * device rather than per world; that is enough, because a book is uploaded
     * by the device that exported it and another device downloads it.
     */
    const val FIXED_TIME = 315_532_800_000L

    /**
     * The digest of a source tree, over paths and bytes.
     *
     * Two devices that imported the same GitBook compute the same value, which
     * is what lets one adopt a book the other already had instead of minting a
     * second copy. It is deliberately not the archive's digest: repacking a
     * ZIP changes the bytes without changing the book.
     *
     * The one implementation lives here, called by the importer too, because
     * two implementations that drift apart would make "the same source" mean
     * two different things.
     */
    suspend fun sourceFingerprint(root: File): String {
        val coroutine = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        val files = root.walkTopDown().filter { it.isFile }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
        for (file in files) {
            digest.update(
                file.relativeTo(root).invariantSeparatorsPath.toByteArray(Charsets.UTF_8),
            )
            digest.update(0)
            digest.update(file.length().toString().toByteArray(Charsets.US_ASCII))
            digest.update(0)
            file.inputStream().use { input ->
                while (true) {
                    coroutine.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
        }
        return digest.digest().hex()
    }

    /**
     * The manifest, as the server parses it.
     *
     * The JSON is written by hand rather than through `JSONObject`, because a
     * map's iteration order is an implementation detail — Android's preserves
     * insertion, the JVM one under `testImplementation` does not — and the
     * archive's bytes have to be identical on every export of one snapshot.
     * Field order here is therefore part of the format, not an accident of a
     * container.
     */
    fun manifestJson(
        book: MdBook,
        chapters: List<MdChapter>,
        assets: List<BundleAsset>,
        cover: String?,
        isSettingsBackup: Boolean = false,
    ): ByteArray {
        val fields = mutableListOf<String>()
        fields += field("format", FORMAT)
        // Numbers are written bare. The server decodes into an int, and a
        // quoted "1" is a type error there — `optInt` on this side accepts
        // one, which is exactly how a round-trip test can pass while every
        // real upload is refused.
        fields += number("version", VERSION)
        // The reader's renderer is carried so a client can tell whether an
        // anchor it holds was made against this markup. This build has one
        // renderer, so the value names it.
        fields += field("renderer", RENDERER)
        fields += field("source_fingerprint", book.sourceFingerprint ?: "")
        fields += field("title", book.title)
        if (book.author.isNotBlank()) fields += field("author", book.author)
        if (cover != null) fields += field("cover", cover)

        val chapterObjects = chapters.sortedBy { it.orderSort }.joinToString(",") { chapter ->
            val parts = mutableListOf(
                field("path", chapter.ident),
                field("html", htmlPathOf(chapter.ident)),
                field("title", chapter.title),
                number("level", chapter.level),
                number("order", chapter.orderSort),
            )
            if (isSettingsBackup) parts += field("chapter_id", chapter.chapterId)
            parts.joinToString(",", "{", "}")
        }
        fields += "\"chapters\":[$chapterObjects]"

        if (assets.isNotEmpty()) {
            val assetObjects = assets.sortedBy { it.path }.joinToString(",") { asset ->
                listOf(
                    field("path", asset.path),
                    field("type", asset.type),
                ).joinToString(",", "{", "}")
            }
            fields += "\"assets\":[$assetObjects]"
        }

        return "{${fields.joinToString(",")}}".toByteArray(Charsets.UTF_8)
    }

    private fun field(name: String, value: String): String =
        "${JSONObject.quote(name)}:${JSONObject.quote(value)}"

    /** A number, quoted never: the server decodes these into ints. */
    private fun number(name: String, value: Int): String =
        "${JSONObject.quote(name)}:$value"

    /**
     * Where a chapter's HTML lives inside the archive.
     *
     * The source path with `.html` appended, so two chapters cannot collide and
     * a person reading the archive can see which file produced which. The server
     * only ever looks the name up; the shape is ours to choose.
     */
    fun htmlPathOf(ident: String): String = "$ident.html"

    /** The file name an asset is stored under inside the archive. */
    fun assetNameOf(asset: MdAsset): String = File(asset.filePath).name

    /**
     * Points the chapter links at source paths instead of this device's ids.
     *
     * A chapter's HTML carries `md://<chapterId>` for every internal link, and
     * a chapter id is derived from the local book id — so the same book
     * imported on another device has different ones. The archive carries the
     * source path instead, which is the one name both devices agree on, and the
     * importer turns it back into whichever ids it minted.
     *
     * A link that names an id this book no longer has is left alone rather than
     * dropped: it was in the reader's Markdown, and a dead link that still says
     * where it meant to go is better than a sentence with a hole in it.
     */
    fun rewriteLinks(html: String, idToIdent: Map<String, String>): String =
        MD_LINK.replace(html) { match ->
            val ident = idToIdent[match.groupValues[1]] ?: return@replace match.value
            // Encoded, not raw: a source path is a path, and "Chapter 1.md"
            // in an href would be read back as "Chapter" and leave the link
            // pointing at nothing. `#` is encoded for the same reason the
            // fragment separator has to stay unambiguous.
            "md://" + encodePath(ident)
        }

    /**
     * The same rewrite coming back: an imported bundle's links name source
     * paths, and this device's reader needs its own chapter ids.
     *
     * A path the manifest never declared is left alone for the same reason the
     * export leaves a dead id alone — the link was in the author's Markdown, and
     * a broken one still says where it meant to go.
     */
    fun restoreLinks(html: String, identToId: Map<String, String>): String =
        MD_LINK.replace(html) { match ->
            val written = match.groupValues[1]
            // The path is percent-encoded by rewriteLinks, so the dictionary
            // is keyed by the decoded source path. A link nobody encoded —
            // a bundle written before this rule, or a hand-edited one — is
            // looked up as it stands before being given up on.
            val id = identToId[decodePath(written)]
                ?: identToId[written]
                ?: return@replace match.value
            "md://$id"
        }

    /**
     * Percent-encodes a source path for a `md://` link.
     *
     * Only the unreserved set and `/` are left alone, so the result is a path
     * a URL parser agrees with and one this file can read back. Written here
     * rather than taken from `android.net.Uri` because that class is a stub in
     * a JVM unit test, and the round trip this protects is tested there.
     */
    internal fun encodePath(path: String): String {
        val out = StringBuilder(path.length)
        for (byte in path.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val character = value.toChar()
            if (character.isUnreserved() || character == '/') {
                out.append(character)
            } else {
                out.append('%').append(HEX[value shr 4]).append(HEX[value and 0x0F])
            }
        }
        return out.toString()
    }

    /** The inverse of [encodePath]; anything malformed is left as written. */
    internal fun decodePath(text: String): String {
        // An encoded path is pure ASCII, so a link carrying anything else was
        // not written by encodePath and is handed back untouched rather than
        // half-decoded.
        if ('%' !in text) return text
        if (text.any { it.code > 0x7F }) return text
        val out = java.io.ByteArrayOutputStream(text.length)
        var index = 0
        while (index < text.length) {
            val character = text[index]
            if (character == '%' && index + 2 < text.length) {
                val high = Character.digit(text[index + 1], 16)
                val low = Character.digit(text[index + 2], 16)
                if (high >= 0 && low >= 0) {
                    out.write((high shl 4) or low)
                    index += 3
                    continue
                }
            }
            out.write(character.code)
            index++
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun Char.isUnreserved(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
            this == '-' || this == '.' || this == '_' || this == '~'

    private const val HEX = "0123456789ABCDEF"

    /**
     * Reads a bundle's manifest, refusing one this build cannot place.
     *
     * Nothing is inferred. A manifest with no chapters, a repeated source path
     * or a version above [VERSION] is refused rather than guessed at: an import
     * that half-understood an archive would leave a book whose positions and
     * marks point at chapters that are not the ones a server sent.
     */
    fun parseManifest(text: String): BundleManifest {
        val json = JSONObject(text)
        val format = json.optString("format")
        require(format == FORMAT) { "Not a $FORMAT bundle: format was $format" }
        val version = json.optInt("version", 0)
        require(version == VERSION) { "Bundle version $version is not supported" }

        val chapters = mutableListOf<BundleChapter>()
        val array = json.optJSONArray("chapters") ?: error("The manifest has no chapters")
        val seen = mutableSetOf<String>()
        val chapterIds = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val entry = array.getJSONObject(index)
            val path = entry.optString("path")
            val html = entry.optString("html")
            require(path.isNotBlank() && html.isNotBlank()) {
                "Chapter $index has no path"
            }
            require(seen.add(path)) { "Chapter $index repeats $path" }
            val id = if (entry.has("chapter_id")) {
                (entry.opt("chapter_id") as? String)?.takeIf { BUNDLE_ID.matches(it) && chapterIds.add(it) }
                    ?: error("Chapter $index has an invalid or duplicate id")
            } else {
                null
            }
            chapters += BundleChapter(
                path = path,
                html = html,
                title = entry.optString("title"),
                level = entry.optInt("level", 0),
                order = entry.optInt("order", index),
                archivedId = id,
            )
        }
        require(chapters.isNotEmpty()) { "The manifest has no chapters" }

        val assets = mutableListOf<BundleAsset>()
        json.optJSONArray("assets")?.let { declared ->
            for (index in 0 until declared.length()) {
                val entry = declared.getJSONObject(index)
                val path = entry.optString("path")
                if (path.isNotBlank()) {
                    assets += BundleAsset(path = path, type = entry.optString("type"))
                }
            }
        }

        return BundleManifest(
            fingerprint = json.optString("source_fingerprint"),
            title = json.optString("title"),
            author = json.optString("author"),
            cover = json.optString("cover").takeIf { it.isNotBlank() },
            chapters = chapters,
            assets = assets,
        )
    }

    /**
     * A SUMMARY.md for a tree that never had one.
     *
     * The server accepts a bundle only when its source carries SUMMARY.md, so
     * a book imported from an ordinary Markdown folder gets one written into
     * the archive's source tree — never onto the device's own tree, whose
     * fingerprint must keep matching the folder the reader imported. Chapters
     * are listed in reading order, indented by their level, with paths
     * percent-encoded so a space or a Chinese character in a file name stays
     * one link.
     */
    fun synthesizeSummary(chapters: List<MdChapter>): String = buildString {
        append("# Summary\n\n")
        chapters.sortedBy { it.orderSort }.forEach { chapter ->
            val indent = "  ".repeat(chapter.level.coerceAtLeast(0))
            val title = chapter.title.replace("[", "").replace("]", "")
            append(indent).append("* [").append(title).append("](")
                .append(encodePath(chapter.ident)).append(")\n")
        }
    }

    private val MD_LINK = Regex("""md://([^\s"'#)]+)""")
    val BUNDLE_ID = Regex("[A-Za-z0-9_-]{1,128}")

    /** What this build's renderer guarantees; recorded, not interpreted. */
    private const val RENDERER = "flexmark"

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
}

/**
 * One asset, as the manifest names it.
 *
 * The archive stores assets under their content-derived file name, which is
 * also what the chapter HTML references, so the manifest entry and the `src`
 * agree without a rewrite on either side.
 */
internal data class BundleAsset(val path: String, val type: String)

/** One chapter as a bundle's manifest describes it. */
internal data class BundleChapter(
    val path: String,
    val html: String,
    val title: String,
    val level: Int,
    val order: Int,
    val archivedId: String? = null,
)

/**
 * A parsed manifest.
 *
 * The fingerprint is the identity: two devices that imported the same tree
 * compute the same one, which is what lets this device adopt a book it already
 * holds instead of adding a second copy beside it.
 */
internal data class BundleManifest(
    val fingerprint: String,
    val title: String,
    val author: String,
    val cover: String?,
    val chapters: List<BundleChapter>,
    val assets: List<BundleAsset>,
)

/** The reader's own export of a Markdown book. */
data class MdBundleOutput(
    val file: File,
    val sha256: String,
    val bytes: Long,
    val chapters: Int,
)
