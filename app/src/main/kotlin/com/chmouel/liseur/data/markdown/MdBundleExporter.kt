package com.chmouel.liseur.data.markdown

import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Turns a book already in `mdbooks.db` into the archive a server accepts.
 *
 * The work is done from what was committed at import: the chapter HTML in the
 * database, the source tree on disk and the assets already renamed. Rendering
 * again here would be a second renderer, and every anchor recorded against the
 * old markup would point at the wrong block.
 */
class MdBundleExporter(
    private val storage: File,
    private val bookDao: MdBookDao,
    private val chapterDao: MdChapterDao,
    private val assetDao: MdAssetDao,
) {

    sealed class Result {
        data class Ok(val output: MdBundleOutput) : Result()
        data class Fail(val reason: String) : Result()
    }

    /**
     * Writes the bundle for [bookId] and reports its digest.
     *
     * The file is left in `filesDir/md/bundles/<bookId>.zip` because an
     * upload may be retried after a lost response, and a retry has to send the
     * same bytes or the server mints a second catalog record for the same
     * book.
     */
    suspend fun export(bookId: String): Result = export(bookId, isSettingsBackup = false)

    internal suspend fun exportForBackup(bookId: String): Result = export(bookId, isSettingsBackup = true)

    /** A caller-owned upload archive also lets sync prove an older publication's edition. */
    internal suspend fun writeUploadSnapshot(stored: MdBook, target: File): Result = withContext(Dispatchers.IO) {
        val chapters = chapterDao.list(stored.bookId)
        if (chapters.isEmpty()) return@withContext Result.Fail("the book has no chapters")
        val sourceRoot = bookRootOf(File(stored.rootPath, "src"))
            ?: return@withContext Result.Fail("the source tree is gone")
        try {
            val book = if (stored.sourceFingerprint == null) {
                stored.copy(sourceFingerprint = MdBundle.sourceFingerprint(sourceRoot))
            } else {
                stored
            }
            writeBundle(book, chapters, sourceRoot, target, isSettingsBackup = false)
            val output = MdBundleOutput(target, MdBundle.archiveDigest(target), target.length(), chapters.size)
            if (bookDao.get(book.bookId) == stored) Result.Ok(output)
            else Result.Fail("the book changed while it was being exported")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.i(TAG, "the upload bundle could not be written", error)
            Result.Fail(error.message ?: "the bundle could not be written")
        }
    }

    private suspend fun writeBundle(
        book: MdBook,
        chapters: List<MdChapter>,
        sourceRoot: File,
        target: File,
        isSettingsBackup: Boolean,
    ) {
        MdBundleWriter.write(
            MdBundleWriter.Input(
                book = book,
                chapters = chapters,
                assets = assetDao.list(book.bookId),
                sourceRoot = sourceRoot,
                cover = book.coverPath?.let(::File)?.takeIf { it.isFile },
                isSettingsBackup = isSettingsBackup,
            ),
            target,
        )
    }

    private suspend fun export(bookId: String, isSettingsBackup: Boolean): Result = withContext(Dispatchers.IO) {
        val stored = bookDao.get(bookId) ?: return@withContext Result.Fail("not imported")
        val chapters = chapterDao.list(bookId)
        if (chapters.isEmpty()) return@withContext Result.Fail("the book has no chapters")
        val sourceRoot = bookRootOf(File(stored.rootPath, "src"))
            ?: return@withContext Result.Fail("the source tree is gone")

        // A book imported before the column existed carries no fingerprint;
        // take it now, from the tree that is already on disk, and keep it.
        val book = if (stored.sourceFingerprint == null) {
            val computed = try {
                MdBundle.sourceFingerprint(sourceRoot)
            } catch (error: Exception) {
                Log.i(TAG, "the source tree could not be read", error)
                return@withContext Result.Fail("the source tree could not be read")
            }
            stored.copy(sourceFingerprint = computed).also { bookDao.upsert(it) }
        } else {
            stored
        }

        val name = if (isSettingsBackup) "$bookId.backup" else bookId
        val target = File(storage.apply { mkdirs() }, "$name.zip")
        val temporary = File(storage, "$name.export")
        try {
            writeBundle(book, chapters, sourceRoot, temporary, isSettingsBackup)
            if (target.exists() && !target.delete()) {
                return@withContext Result.Fail("the previous bundle could not be replaced")
            }
            if (!temporary.renameTo(target)) {
                return@withContext Result.Fail("the bundle could not be moved into place")
            }
        } catch (error: Exception) {
            Log.i(TAG, "the bundle could not be written", error)
            return@withContext Result.Fail(error.message ?: "the bundle could not be written")
        } finally {
            // A rename that succeeded took the file with it; one that failed
            // left a half-written archive beside the real one, and the next
            // export would find it and try to reuse it.
            if (temporary.exists()) temporary.delete()
        }

        Result.Ok(
            MdBundleOutput(
                file = target,
                sha256 = MdBundle.archiveDigest(target),
                bytes = target.length(),
                chapters = chapters.size,
            ),
        )
    }

    private companion object {
        const val TAG = "MdBundleExporter"
    }
}

/**
 * The archive itself, with nothing of Android in it.
 *
 * Kept apart from [MdBundleExporter] so a test can build a bundle from files in
 * a temporary directory and compare bytes, which is the only way to know that
 * two exports of one snapshot are the same file — the property the upload's
 * digest depends on.
 */
internal object MdBundleWriter {

    data class Input(
        val book: MdBook,
        val chapters: List<MdChapter>,
        val assets: List<MdAsset>,
        /** The book root: where its chapters and SUMMARY.md (if any) start. */
        val sourceRoot: File,
        val cover: File?,
        val isSettingsBackup: Boolean = false,
    )

    /**
     * Writes one reproducible archive.
     *
     * Reproducible means: the entries are in a fixed order, every entry carries
     * the same DOS timestamp, nothing variable (a comment, an extra field, a
     * per-file modification time) is recorded, and the compression level is
     * pinned. Two exports of the same snapshot are then the same bytes, which
     * is what makes the server's digest an idempotency key rather than a
     * coincidence.
     */
    fun write(input: Input, target: File) {
        val chapters = input.chapters.sortedBy { it.ident }
        val idToIdent = input.chapters.associate { it.chapterId to it.ident }

        // Assets keep the content-derived names the chapter HTML already uses.
        // A cover outside that set is added under one name of its own, so it is
        // in the archive and in the manifest's asset list — the server checks
        // that the cover it is told about is there.
        val assetFiles = LinkedHashMap<String, File>()
        for (asset in input.assets.sortedBy { it.relPath }) {
            val file = File(asset.filePath)
            if (file.isFile) assetFiles[MdBundle.assetNameOf(asset)] = file
        }
        val coverName = when {
            input.cover == null -> null
            input.cover.name in assetFiles -> input.cover.name
            else -> {
                val extension = input.cover.extension.lowercase()
                val name = if (extension.isBlank()) "cover" else "cover.$extension"
                assetFiles[name] = input.cover
                name
            }
        }
        val assets = assetFiles.map { (name, file) ->
            BundleAsset(path = name, type = mediaTypeOf(file))
        }

        val manifest = MdBundle.manifestJson(input.book, input.chapters, assets, coverName, input.isSettingsBackup)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)

            // The manifest leads so a reader that streams the archive knows
            // what it has before the chapters arrive.
            zip.putNextEntry(entry(MdBundle.MANIFEST))
            zip.write(manifest)
            zip.closeEntry()

            val files = sourceFiles(input.sourceRoot)
            for (file in files) {
                zip.putNextEntry(entry("${MdBundle.SOURCE_DIR}/${relativeTo(input.sourceRoot, file)}"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            // The server accepts a bundle only when its source carries a
            // SUMMARY.md. A book imported from an ordinary Markdown folder
            // never had one, so the archive gets a written one derived from
            // the manifest's chapters. It is never put on the device's own
            // tree: that tree's fingerprint has to stay the one the imported
            // folder produced.
            if (files.none { relativeTo(input.sourceRoot, it) == MdBundle.SUMMARY }) {
                zip.putNextEntry(entry("${MdBundle.SOURCE_DIR}/${MdBundle.SUMMARY}"))
                zip.write(MdBundle.synthesizeSummary(input.chapters).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            for (chapter in chapters) {
                val html = MdBundle.rewriteLinks(chapter.html, idToIdent)
                zip.putNextEntry(entry("${MdBundle.HTML_DIR}/${MdBundle.htmlPathOf(chapter.ident)}"))
                zip.write(html.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            for ((name, file) in assetFiles.toSortedMap()) {
                zip.putNextEntry(entry("${MdBundle.ASSETS_DIR}/$name"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** The tree, in a fixed order, so the archive does not depend on readdir. */
    private fun sourceFiles(root: File): List<File> =
        root.walkTopDown().filter { it.isFile }
            .sortedBy { relativeTo(root, it) }
            .toList()

    private fun relativeTo(root: File, file: File): String =
        file.relativeTo(root).invariantSeparatorsPath

    private fun entry(name: String): ZipEntry = ZipEntry(name).apply {
        time = MdBundle.FIXED_TIME
        // No comment and no extra field: both are bytes that would differ
        // between two exports of the same book.
        comment = null
        extra = null
    }

    /**
     * The media type recorded for an asset. It is informational — the server
     * decides what to serve from the extension — so an unknown one is honest
     * rather than a guess.
     */
    private fun mediaTypeOf(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        else -> "application/octet-stream"
    }
}
