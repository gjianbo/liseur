package com.chmouel.liseur.data.markdown

import androidx.room.withTransaction
import com.chmouel.liseur.data.markdown.MdImporter.Companion.chapterId
import com.chmouel.liseur.data.markdown.MdImporter.Companion.contained
import com.chmouel.liseur.data.markdown.MdImporter.Companion.sha256
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_SOURCE_BYTES = 1024L * 1024

/** Registers the rendered chapters and assets of a staged Markdown bundle. */
internal class MdBundleImport(
    private val mDb: MdDatabase,
    private val mBridge: MdShelfBridge,
    private val knownBundleSha: suspend (String) -> String?,
) {
    suspend fun store(
        staging: File,
        manifest: BundleManifest,
        archivedBookId: String?,
        reservedIds: Set<String>,
        bundleSha: String?,
        onCommitted: () -> Unit,
    ): MdImporter.Result.Ok {
        val sourceDir = File(staging, MdBundle.SOURCE_DIR)
        val sourceRoot = bookRootOf(sourceDir) ?: error("The bundle has no source tree")
        val books = mDb.books().list()
        val sourceMatches = books.filter {
            manifest.fingerprint.isNotBlank() && it.sourceFingerprint == manifest.fingerprint && it.bookId !in reservedIds
        }
        val bookId = if (archivedBookId == null) {
            requireNotNull(bundleSha)
            val exact = books.firstOrNull { it.bundleSha256 == bundleSha }
                ?: sourceMatches.firstOrNull { knownBundleSha(it.bookId).equals(bundleSha, ignoreCase = true) }
            if (exact != null) {
                mBridge.register(exact)
                return MdImporter.Result.Ok(exact.bookId, exact.chapterCount, alreadyPresent = true, bundleSha256 = bundleSha)
            }
            // Only an unbound, manually imported copy may adopt a new bundle
            // by source tree. An already published edition keeps its book ID.
            val local = sourceMatches.singleOrNull()?.takeIf {
                it.source != MdSource.SERVER.name && it.bundleSha256 == null && knownBundleSha(it.bookId).isNullOrBlank()
            }
            local?.bookId ?: sha256("bundle:$bundleSha").take(16)
        } else {
            val local = mDb.books().get(archivedBookId) ?: sourceMatches.singleOrNull()
            if (local != null) return matchExisting(local, archivedBookId, manifest)
            archivedBookId
        }

        val existing = mDb.books().get(bookId)
        val htmlDir = File(staging, MdBundle.HTML_DIR)
        val assetDir = File(staging, MdBundle.ASSETS_DIR)
        val idByPath = manifest.chapters.associate { chapter ->
            chapter.path to (chapter.archivedId?.takeIf { archivedBookId != null } ?: chapterId(bookId, chapter.path))
        }
        val chapters = readChapters(manifest, sourceRoot, htmlDir, bookId, idByPath)
        val assets = readAssets(manifest, assetDir, bookId)
        val cover = manifest.cover?.let { contained(assetDir, it)?.takeIf(File::isFile) }
        val book = MdBook(
            bookId = bookId,
            title = manifest.title.ifBlank { "Untitled" },
            author = manifest.author,
            source = MdSource.SERVER.name,
            sourceUrl = null,
            rootPath = staging.absolutePath,
            coverPath = cover?.absolutePath,
            chapterCount = chapters.size,
            importedAt = existing?.importedAt ?: System.currentTimeMillis(),
            sourceFingerprint = manifest.fingerprint,
            bundleSha256 = bundleSha,
        )
        File(staging, MdBundle.MANIFEST).delete()
        htmlDir.deleteRecursively()
        require(sourceRoot.renameTo(File(staging, "src"))) { "The source tree could not be stored" }
        if (sourceRoot != sourceDir) sourceDir.deleteRecursively()

        withContext(NonCancellable) {
            mDb.withTransaction {
                if (archivedBookId == null) {
                    mDb.books().upsert(book)
                    mDb.chapters().deleteBook(bookId)
                    mDb.assets().deleteBook(bookId)
                    mDb.chapters().upsertAll(chapters)
                } else {
                    mDb.books().insert(book)
                    mDb.chapters().insertAll(chapters)
                }
                mDb.assets().upsertAll(assets)
            }
            onCommitted()
            mBridge.register(book)
        }
        val oldRoot = existing?.rootPath?.let { File(it).canonicalFile }
        if (oldRoot != null && oldRoot != staging && oldRoot.parentFile == staging.parentFile?.canonicalFile) {
            oldRoot.deleteRecursively()
        }
        return MdImporter.Result.Ok(bookId, chapters.size, bundleSha256 = bundleSha)
    }

    private suspend fun matchExisting(
        local: MdBook,
        archivedBookId: String,
        manifest: BundleManifest,
    ): MdImporter.Result.Ok {
        val localByPath = mDb.chapters().list(local.bookId).associateBy { it.ident }
        val aliases = buildMap {
            for (chapter in manifest.chapters) {
                val target = localByPath[chapter.path]?.chapterId ?: continue
                val oldId = chapter.archivedId ?: chapterId(archivedBookId, chapter.path)
                put(oldId, target)
            }
        }
        mBridge.register(local)
        return MdImporter.Result.Ok(local.bookId, localByPath.size, alreadyPresent = true, chapterAliases = aliases)
    }

    private suspend fun readChapters(
        manifest: BundleManifest,
        sourceRoot: File,
        htmlDir: File,
        bookId: String,
        idByPath: Map<String, String>,
    ): List<MdChapter> {
        val parents = mutableMapOf<Int, String>()
        return manifest.chapters.sortedBy { it.order }.map { chapter ->
            currentCoroutineContext().ensureActive()
            val markdown = contained(sourceRoot, chapter.path)?.takeIf(File::isFile)
                ?: error("The bundle names ${chapter.path}, which is missing")
            val html = contained(htmlDir, chapter.html)?.takeIf(File::isFile)
                ?: error("The bundle names ${chapter.html}, which is missing")
            require(markdown.length() <= MAX_SOURCE_BYTES) { "Chapter is too large: ${chapter.path}" }
            val id = idByPath.getValue(chapter.path)
            parents.keys.removeAll { it >= chapter.level }
            val parent = parents.maxByOrNull { it.key }?.value
            parents[chapter.level] = id
            MdChapter(
                chapterId = id,
                bookId = bookId,
                parentId = parent,
                orderSort = chapter.order,
                ident = chapter.path,
                title = chapter.title.ifBlank { chapter.path },
                level = chapter.level,
                markdown = markdown.readText(),
                html = MdBundle.restoreLinks(html.readText(), idByPath),
                anchor = id,
            )
        }
    }

    private fun readAssets(manifest: BundleManifest, assetDir: File, bookId: String): List<MdAsset> =
        manifest.assets.mapNotNull { asset ->
            val file = contained(assetDir, asset.path)?.takeIf(File::isFile) ?: return@mapNotNull null
            MdAsset(bookId = bookId, relPath = asset.path, filePath = file.absolutePath, type = "image")
        }
}
