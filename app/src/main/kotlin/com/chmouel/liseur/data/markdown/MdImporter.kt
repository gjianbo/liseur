package com.chmouel.liseur.data.markdown

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.chmouel.liseur.data.db.BookDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Imports GitBook ZIPs. The old revision stays readable until the database commits the new one. */
class MdImporter(
    private val context: Context,
    bookDao: BookDao,
    private val db: MdDatabase,
) {
    private val bridge = MdShelfBridge(bookDao)
    private val importLock = Mutex()
    private val storage get() = File(context.filesDir, "md/books")
    private data class SummaryItem(val level: Int, val title: String, val target: String)

    companion object {
        private val SUMMARY_ITEM = Regex("""^(\s*)[*+-]\s+\[([^\]]*)\]\(([^)]+)\)""")
        private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "svg", "webp", "bmp")
        private val SKIP_DIRS = setOf(".git", ".github", "tests", "tools", "node_modules")
        private const val MAX_FILES = 10_000
        private const val MAX_SOURCE_BYTES = 1024L * 1024
        private const val MAX_CHAPTER_BYTES = 1536L * 1024
        private const val MAX_BOOK_TEXT_BYTES = 48L * 1024 * 1024
        private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
        private const val MAX_EXPANDED_BYTES = 256L * 1024 * 1024

        fun sha256(text: String): String = hash(text.toByteArray(Charsets.UTF_8))
        private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

        /**
         * The image a book uses as its cover.
         *
         * An image the book ships at its root is the cover: that is where a
         * GitBook puts one, and it is the only image whose position says it was
         * meant as one. Chapter illustrations live in per-chapter folders and
         * are ordered by filename, so picking the first of those put a diagram
         * from chapter 3 on the shelf. Fall back to the same filename order over
         * the whole tree for books that ship no root image.
         */
        internal fun firstCoverImage(relativePaths: List<String>): String? {
            val images = relativePaths.filter { it.substringAfterLast('.').lowercase() in IMAGE_EXT }
            val ordered = images.sortedWith(
                compareBy<String> { it.substringAfterLast('/').lowercase() }.thenBy { it },
            )
            return ordered.firstOrNull { '/' !in it } ?: ordered.firstOrNull()
        }

        internal fun contained(root: File, relative: String): File? {
            if (relative.isBlank() || relative.startsWith('/') || '\\' in relative || '\u0000' in relative) return null
            val base = root.canonicalFile
            val candidate = File(base, relative).canonicalFile
            return candidate.takeIf { it.path.startsWith(base.path + File.separator) }
        }

        /**
         * [file]'s path under [root], measured against a canonical base.
         *
         * Android exposes an app's files under two names, `/data/user/0/<pkg>` and
         * `/data/data/<pkg>`, and [contained] hands back canonical files. Measuring
         * those against a root kept in the other spelling made `relativeTo` fall
         * back to a `../` chain that embedded the import's temporary directory:
         * chapter ids then changed on every re-import (orphaning notes, bookmarks
         * and progress) and every relative image or link failed to resolve.
         *
         * Canonicalizing both sides here is what keeps a chapter's identity a
         * function of its path in the book rather than of where it was unzipped.
         * Throws rather than returning a path that leaves the book, so a future
         * mismatch fails the import loudly instead of writing broken ids.
         */
        internal fun relativePath(root: File, file: File): String {
            val path = file.canonicalFile.relativeTo(root.canonicalFile).invariantSeparatorsPath
            require(path != ".." && !path.startsWith("../")) { "Path escapes the book root: $path" }
            return path
        }

        /** The stored tree path [ident] ends with, preferring the longest match. */
        internal fun matchPath(ident: String, paths: Collection<String>): String? =
            paths.filter { ident == it || ident.endsWith("/$it") }.maxByOrNull { it.length }
    }

    sealed class Result {
        data class Ok(val bookId: String, val chapters: Int) : Result()
        data class Fail(val reason: String) : Result()
    }

    /**
     * Takes a removed book's content apart: its rows, its files, its shelf row.
     *
     * Called from the reader's own delete action, and again through
     * `BookRemoval.onBooksForgotten` for the routes that can reach a Markdown
     * url — clearing an account, for one. The shelf's own delete never gets
     * here: it asks for an openable file, and a Markdown book has none.
     *
     * Rows go before files, so a failure leaves a book nobody can reach rather
     * than one that is listed and cannot be opened: the next reconcile prunes
     * the former. Only a directory inside our own storage is removed, because
     * `rootPath` is data and data can be wrong.
     */
    suspend fun forgetBooks(urls: List<String>) {
        val ids = urls.mapNotNull { url ->
            url.takeIf { MdShelfBridge.isMarkdownUrl(it) }?.removePrefix(MdShelfBridge.URL_PREFIX)
        }
        if (ids.isEmpty()) return
        importLock.withLock {
            val root = storage.canonicalFile
            for (id in ids) {
                db.books().get(id)?.rootPath?.let { path ->
                    val directory = File(path).canonicalFile
                    if (directory.path.startsWith(root.path + File.separator)) directory.deleteRecursively()
                }
                db.books().delete(id)
                // The shelf row too, so the book leaves the library in the same
                // breath. Idempotent: BookRemoval may already have deleted it.
                bridge.unregister(id)
                // And the narration's package (ADR 86): a cached publication of
                // a deleted book is a story that could still be started.
                MdPublication(context).forget(id)
            }
        }
    }

    suspend fun reconcileShelf() = importLock.withLock {
        repairLocked()
        val books = db.books().list()
        bridge.reconcile(books)
        val referenced = books.mapTo(mutableSetOf()) { File(it.rootPath).canonicalFile }
        storage.listFiles()?.filter { it.name.startsWith("import-") && it.canonicalFile !in referenced }
            ?.forEach(File::deleteRecursively)
    }

    /**
     * Re-keys books imported while chapter paths were measured against a
     * non-canonical root.
     *
     * Those books stored `../` chains that embedded their temporary import
     * directory, so every re-import minted new chapter ids and orphaned the notes,
     * bookmarks and progress pointing at the old ones. Repair re-imports such a
     * book from the tree already on disk, keeps its id, moves its marks onto the
     * ids a correct import produces, and re-renders its chapters, which also
     * restores the images and cross-chapter links that import had dropped.
     *
     * Idempotent: a book whose paths are already relative is left untouched.
     */
    private suspend fun repairLocked(): Int {
        var repaired = 0
        for (book in db.books().list()) {
            val chapters = db.chapters().list(book.bookId)
            if (chapters.none { it.ident.startsWith("..") }) continue
            if (repairBook(book, chapters)) repaired++
        }
        return repaired
    }

    private suspend fun repairBook(book: MdBook, chapters: List<MdChapter>): Boolean {
        val source = File(File(book.rootPath).canonicalFile, "src")
        val root = bookRoot(source) ?: return false
        val paths = root.walkTopDown().filter { it.isFile }.map { relativePath(root, it) }.toList()
        val remap = chapters.mapNotNull { chapter ->
            matchPath(chapter.ident, paths)?.let { chapter.chapterId to chapterId(book.bookId, it) }
        }.toMap()
        if (remap.isEmpty()) return false
        val copy = runCatching { Files.createTempDirectory(storage.toPath(), "import-").toFile() }
            .getOrNull() ?: return false
        var committed = false
        try {
            val tree = File(copy, "src")
            source.copyRecursively(tree)
            val copyRoot = bookRoot(tree) ?: return false
            prepare(copy, copyRoot, book.title, book.sourceUrl, book.bookId, remap) { committed = true }
            reattachOrphans(book.bookId)
            return true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return false
        } finally {
            if (!committed) copy.deleteRecursively()
        }
    }

    /**
     * Points marks a previous import already orphaned at the chapter they named.
     *
     * Their chapter id is gone for good, but the note and the ribbon kept the
     * chapter title they were made in. Only a title that matches exactly one
     * chapter is trusted; anything ambiguous is left alone rather than guessed.
     */
    private suspend fun reattachOrphans(bookId: String) {
        val chapters = db.chapters().list(bookId)
        val ids = chapters.mapTo(mutableSetOf()) { it.chapterId }
        val byTitle = chapters.groupBy { it.title }
            .mapNotNull { (title, group) -> group.singleOrNull()?.let { title to it.chapterId } }
            .toMap()
        db.notes().list(bookId).filter { it.chapterId !in ids }.forEach { note ->
            note.chapter?.let(byTitle::get)?.let { db.notes().repoint(note.noteId, it) }
        }
        db.bookmarks().list(bookId).filter { it.chapterId !in ids }.forEach { bookmark ->
            bookmark.chapter?.let(byTitle::get)
                ?.let { db.bookmarks().rekey(bookId, bookmark.chapterId, it) }
        }
        // Progress stores no title, so an orphan cannot be placed. Drop it rather
        // than keep a row the reader cannot open; the next page turn writes one.
        db.progress().get(bookId)
            ?.takeIf { it.chapterId !in ids }
            ?.let { db.progress().clear(bookId) }
    }

    /** Rebuilds saved HTML made by the first renderer from the original source tree. */
    internal suspend fun refreshLegacy(book: MdBook): MdBook = withContext(Dispatchers.IO) {
        importLock.withLock {
            val current = db.books().get(book.bookId) ?: return@withLock book
            val directory = File(current.rootPath).canonicalFile
            if (directory.parentFile != storage.canonicalFile || directory.name.startsWith("import-")) {
                return@withLock current
            }
            val source = File(directory, "src")
            if (!File(source, "SUMMARY.md").isFile) return@withLock current
            val copy = runCatching { Files.createTempDirectory(storage.toPath(), "import-").toFile() }
                .getOrNull() ?: return@withLock current
            var committed = false
            try {
                val root = File(copy, "src")
                source.copyRecursively(root)
                prepare(copy, root, current.title, current.sourceUrl, current.bookId) { committed = true }
                db.books().get(book.bookId) ?: current
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                current
            } finally {
                if (!committed) copy.deleteRecursively()
            }
        }
    }

    suspend fun importDocument(uri: Uri): Result = importArchive(null) {
        context.contentResolver.openInputStream(uri) ?: error("Could not open ZIP")
    }

    suspend fun importZip(zipFile: File, title: String? = null, sourceUrl: String? = null): Result =
        importArchive(sourceUrl, title, zipFile::inputStream)

    private suspend fun importArchive(sourceUrl: String?, title: String? = null, open: () -> InputStream): Result =
        withContext(Dispatchers.IO) {
            importLock.withLock {
                val staging = try {
                    storage.mkdirs()
                    Files.createTempDirectory(storage.toPath(), "import-").toFile()
                } catch (error: java.io.IOException) {
                    return@withLock Result.Fail(error.message ?: "Could not prepare ZIP import")
                }
                var committed = false
                try {
                    val src = File(staging, "src").apply { mkdir() }
                    open().use { unzip(it, src) }
                    val root = bookRoot(src) ?: error("SUMMARY.md not found")
                    val result = prepare(staging, root, title, sourceUrl) { committed = true }
                    result
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.Fail(error.message ?: "Could not import ZIP")
                } finally {
                    if (!committed) staging.deleteRecursively()
                }
            }
        }

    private suspend fun unzip(input: InputStream, dest: File) {
        val coroutine = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        var entries = 0
        var total = 0L
        val visited = mutableSetOf<File>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                coroutine.ensureActive()
                val entry = zip.nextEntry ?: break
                require(++entries <= MAX_FILES) { "Too many ZIP entries" }
                val name = entry.name.trimEnd('/')
                val parts = name.split('/')
                require(parts.size <= 48 && parts.none { it.isEmpty() || it == ".." || it == "." }) {
                    "Invalid ZIP path"
                }
                val file = requireNotNull(contained(dest, name)) { "Invalid ZIP path" }
                if (entry.isDirectory) {
                    require(entry.size <= 0 && zip.read() == -1) { "Invalid ZIP directory" }
                    continue
                }
                require(visited.add(file)) { "Duplicate ZIP entry" }
                val discard = parts.dropLast(1).any { it in SKIP_DIRS }
                if (!discard) file.parentFile?.mkdirs()
                val output = if (discard) null else file.outputStream().buffered()
                output.use { sink ->
                    var size = 0L
                    while (true) {
                        coroutine.ensureActive()
                        val count = zip.read(buffer)
                        if (count < 0) break
                        size += count
                        total += count
                        require(size <= MAX_ENTRY_BYTES && total <= MAX_EXPANDED_BYTES) { "Expanded ZIP is too large" }
                        sink?.write(buffer, 0, count)
                    }
                }
            }
        }
    }

    private fun bookRoot(src: File): File? {
        if (File(src, "SUMMARY.md").isFile) return src
        return src.listFiles()?.filter { it.isDirectory && File(it, "SUMMARY.md").isFile }?.singleOrNull()
    }

    private suspend fun prepare(
        staging: File,
        rootDir: File,
        titleHint: String?,
        sourceUrl: String?,
        forcedId: String? = null,
        remap: Map<String, String> = emptyMap(),
        committed: () -> Unit,
    ): Result.Ok {
        // Canonical once, here: `contained` returns canonical files, so every
        // relative path below has to be measured against the same base.
        val root = rootDir.canonicalFile
        val summaryFile = File(root, "SUMMARY.md")
        require(summaryFile.length() <= MAX_SOURCE_BYTES) { "SUMMARY.md is too large" }
        val items = parseSummary(summaryFile.readText())
        val chaptersOnDisk = items.mapNotNull { item ->
            val file = contained(root, item.target)
            file?.takeIf { it.isFile }?.let { item to it }
        }
        require(chaptersOnDisk.isNotEmpty()) { "No readable chapters in SUMMARY.md" }
        val title = titleHint ?: items.first().title
        val fingerprint = fingerprint(root)
        val source = sourceUrl?.toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")?.fragment(null)?.build()
        val sourceKey = source?.toString()
        val legacyId = sha256(sourceUrl ?: title).take(16)
        val legacy = db.books().get(legacyId)?.takeIf { previous ->
            previous.sourceUrl == sourceUrl && (sourceUrl != null || legacyMatches(previous, chaptersOnDisk))
        }
        val bookId = forcedId ?: legacy?.bookId ?: sha256(sourceKey ?: fingerprint).take(16)
        val old = db.books().get(bookId)
        val byPath = chaptersOnDisk.associate { (_, file) ->
            val path = relativePath(root, file)
            path to chapterId(bookId, path)
        }
        val assets = linkedMapOf<String, MdAsset>()
        val assetDir = File(staging, "assets").apply { mkdirs() }
        val parents = mutableMapOf<Int, String>()
        var bookTextBytes = 0L
        val chapters = chaptersOnDisk.distinctBy { it.second }.mapIndexed { order, (item, file) ->
            currentCoroutineContext().ensureActive()
            require(file.length() <= MAX_SOURCE_BYTES) { "Chapter is too large: ${item.target}" }
            val path = relativePath(root, file)
            val id = byPath.getValue(path)
            val markdown = file.readText()
            val html = MdHtml.render(
                markdown,
                link = { target ->
                    when {
                        target.startsWith('#') || MdHtml.isExternal(target) -> target
                        else -> resolveReference(root, file.parentFile!!, target)?.let { resolved ->
                            byPath[relativePath(root, resolved)]?.let { targetId ->
                                val fragment = target.substringAfter('#', "")
                                "md://$targetId" + if (fragment.isBlank()) "" else "#$fragment"
                            }
                        }
                    }
                },
                image = { target ->
                    resolveReference(root, file.parentFile!!, target)
                        ?.takeIf { it.isFile && it.extension.lowercase() in IMAGE_EXT }
                        ?.let { image ->
                            val rel = relativePath(root, image)
                            val name = sha256(rel) + "." + image.extension.lowercase()
                            assets.getOrPut(rel) {
                                val dest = File(assetDir, name)
                                image.copyTo(dest)
                                MdAsset(bookId = bookId, relPath = rel, filePath = dest.absolutePath, type = "image")
                            }
                            name
                        }
                },
            )
            // Keep both TEXT fields together below Android's SQLite cursor row limit.
            val chapterBytes = file.length() + html.toByteArray(Charsets.UTF_8).size
            require(chapterBytes <= MAX_CHAPTER_BYTES) { "Rendered chapter is too large: ${item.target}" }
            bookTextBytes += chapterBytes
            require(bookTextBytes <= MAX_BOOK_TEXT_BYTES) { "Rendered book is too large" }
            parents.keys.removeAll { it >= item.level }
            val parent = parents.maxByOrNull { it.key }?.value
            parents[item.level] = id
            MdChapter(id, bookId, parent, order, path, item.title, item.level, markdown, html, id)
        }
        val metadata = File(root, "book.json").takeIf { it.isFile && it.length() < 128_000 }
            ?.let { runCatching { org.json.JSONObject(it.readText()) }.getOrNull() }
        val cover = firstCoverImage(root.walkTopDown().filter { it.isFile }.map {
            it.relativeTo(root).invariantSeparatorsPath
        }.toList())?.let { File(root, it).absolutePath }
        val book = MdBook(
            bookId, metadata?.optString("title")?.takeIf { titleHint == null && it.isNotBlank() } ?: title,
            metadata?.optString("author")?.takeIf(String::isNotBlank) ?: old?.author.orEmpty(), if (source?.host in setOf("github.com", "codeload.github.com"))
                MdSource.GITHUB.name else MdSource.ZIP.name,
            sourceKey, staging.absolutePath, cover, chapters.size, old?.importedAt ?: System.currentTimeMillis(),
        )
        // Once the transaction starts, retain its files even if the picker is closed.
        // A process death between databases is repaired by reconcileShelf().
        withContext(NonCancellable) {
            db.withTransaction {
                // Repair path: move this book's marks onto the ids the import is
                // about to write, in the same transaction that writes them.
                remap.forEach { (from, to) ->
                    if (from == to) return@forEach
                    db.notes().rekey(bookId, from, to)
                    db.bookmarks().rekey(bookId, from, to)
                    db.progress().rekey(bookId, from, to)
                }
                db.books().upsert(book)
                db.chapters().deleteBook(bookId)
                db.assets().deleteBook(bookId)
                db.chapters().upsertAll(chapters)
                db.assets().upsertAll(assets.values.toList())
            }
            committed()
            bridge.register(book)
        }
        old?.rootPath?.let { path ->
            val oldRoot = File(path).canonicalFile
            if (oldRoot != staging && oldRoot.parentFile == storage.canonicalFile) oldRoot.deleteRecursively()
        }
        return Result.Ok(bookId, chapters.size)
    }

    private suspend fun legacyMatches(previous: MdBook, chapters: List<Pair<SummaryItem, File>>): Boolean {
        val stored = db.chapters().list(previous.bookId)
        if (stored.size != chapters.size) return false
        return stored.zip(chapters).all { (old, next) ->
            val (item, file) = next
            old.ident == item.target && file.length() <= MAX_SOURCE_BYTES && old.markdown == file.readText()
        }
    }

    private suspend fun fingerprint(root: File): String {
        val coroutine = currentCoroutineContext()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        for (file in root.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(root).path }) {
            digest.update(file.relativeTo(root).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(file.length().toString().toByteArray(Charsets.US_ASCII))
            digest.update(0)
            file.inputStream().use { input ->
                while (true) {
                    coroutine.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
        }
        return digest.digest().hex()
    }

    private fun resolveReference(root: File, directory: File, target: String): File? {
        val clean = target.substringBefore('#').substringBefore('?')
        val decoded = runCatching { Uri.decode(clean) }.getOrNull() ?: return null
        val prefix = relativePath(root, directory)
        if (decoded.startsWith('/') || ':' in decoded) return null
        return contained(root, if (prefix.isEmpty()) decoded else "$prefix/$decoded")
    }

    private fun parseSummary(text: String): List<SummaryItem> {
        val items = text.lineSequence().mapNotNull { line ->
            val match = SUMMARY_ITEM.find(line) ?: return@mapNotNull null
            val target = match.groupValues[3].trim().removeSurrounding("<", ">").substringBefore('#').substringBefore('?')
            val path = Uri.decode(target)
            if (path.isBlank() || ':' in path || path.startsWith('/')) return@mapNotNull null
            SummaryItem(match.groupValues[1].length, match.groupValues[2], path)
        }.toList()
        val levels = items.map { it.level }.distinct().sorted()
        return items.map { it.copy(level = levels.binarySearch(it.level)) }
    }

    private fun chapterId(bookId: String, path: String): String = "c_" + sha256(bookId + path).take(12)
}
