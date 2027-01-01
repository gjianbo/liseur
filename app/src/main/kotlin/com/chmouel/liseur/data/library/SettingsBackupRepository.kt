package com.chmouel.liseur.data.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.remote.AccountBackup
import com.chmouel.liseur.data.remote.UnreadableCredentialException
import com.chmouel.liseur.data.settings.AppSettingsRepository
import com.chmouel.liseur.data.settings.APP_BACKUP_TYPES
import com.chmouel.liseur.data.settings.AutoScrollPreference
import com.chmouel.liseur.data.settings.BackupValueType
import com.chmouel.liseur.data.settings.BrightnessOverride
import com.chmouel.liseur.data.settings.ImportResult as FontImportResult
import com.chmouel.liseur.data.settings.READER_BACKUP_TYPES
import com.chmouel.liseur.data.settings.ReaderPreferencesRepository
import com.chmouel.liseur.data.settings.ServerSettings
import com.chmouel.liseur.data.settings.TapSideWidth
import com.chmouel.liseur.data.settings.TapZones
import com.chmouel.liseur.data.settings.TypographyRange
import com.chmouel.liseur.data.settings.UserFontImport
import com.chmouel.liseur.data.settings.UserFontRepository
import com.chmouel.liseur.data.settings.VolumeKeyMode
import com.chmouel.liseur.data.settings.applyBackupJson
import com.chmouel.liseur.data.settings.fonts.UserFont
import com.chmouel.liseur.data.settings.validateBackupJson
import com.chmouel.liseur.domain.BackedUpBookFile
import com.chmouel.liseur.domain.BackedUpBookSessions
import com.chmouel.liseur.domain.BackedUpMdPosition
import com.chmouel.liseur.domain.BackedUpReadingPosition
import com.chmouel.liseur.domain.BackedUpTranslation
import com.chmouel.liseur.domain.BackupContents
import com.chmouel.liseur.domain.BookFileKind
import com.chmouel.liseur.domain.BookRestorePlan
import com.chmouel.liseur.domain.CompanionBackupContents
import com.chmouel.liseur.domain.DictionaryUrl
import com.chmouel.liseur.domain.LibraryFilters
import com.chmouel.liseur.domain.decodeAnnotationBackup
import com.chmouel.liseur.domain.decodeBookBackup
import com.chmouel.liseur.domain.decodeCompanionBackup
import com.chmouel.liseur.domain.decodeMdPositionBackup
import com.chmouel.liseur.domain.decodeReadingPositionBackup
import com.chmouel.liseur.domain.decodeSessionBackup
import com.chmouel.liseur.domain.decodeTranslationBackup
import com.chmouel.liseur.domain.encodeBookBackup
import com.chmouel.liseur.domain.encodeMdPositionBackup
import com.chmouel.liseur.data.markdown.MdBackupRepository
import com.chmouel.liseur.data.markdown.MdBackupTooLarge
import com.chmouel.liseur.data.markdown.MdRestoreOutcome
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.reader.annotations.HighlightTint
import com.chmouel.liseur.data.remote.ServerKind
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SettingsBackupFailure {
    FILE_ACCESS,
    INVALID_ARCHIVE,
    UNSUPPORTED_VERSION,
    TOO_LARGE,
    STORAGE,
    RESTORE,
    PASSWORD,
    /** A saved account credential can no longer be read on this device. */
    UNREADABLE_CREDENTIAL,
}

data class SettingsBackupProgress(
    val phase: Phase,
    val done: Long,
    val total: Long?,
) {
    enum class Phase {
        HASHING_BOOKS,
        WRITING,
        READING,
        IMPORTING_BOOKS,
    }
}

internal data class BookArchiveLimits(
    val maxBookBytes: Long = SettingsBackupRepository.MAX_BOOK_BYTES,
    val maxBooksTotalBytes: Long = SettingsBackupRepository.MAX_BOOKS_TOTAL_BYTES,
    /**
     * How many book files an archive may hold.
     *
     * The write side passes this to both prepares and the read side prices every
     * `books/` entry against it, so one value bounds the whole archive. A knob
     * rather than a constant read in three places, so a test can make the count
     * bind without writing two thousand books.
     */
    val maxBookFiles: Int = SettingsBackupRepository.MAX_BOOK_FILES,
    val usableSpace: (File) -> Long = { it.usableSpace },
)

data class SettingsBackupPreview(
    val settingCount: Int,
    val fontCount: Int,
    val annotationCount: Int = 0,
    val annotationBookCount: Int = 0,
    val matchedAnnotationBooks: Int = 0,
    val positionCount: Int = 0,
    val companionRecapCount: Int = 0,
    val includesConnections: Boolean = false,
    val translationBookCount: Int = 0,
    val bookCount: Int = 0,
    val booksInLibrary: Int = 0,
    val booksToImport: Int = 0,
    val bookImportBytes: Long = 0,
    val sessionCount: Int = 0,
    val metadataBookCount: Int = 0,
    /** Markdown books in the archive, and how many of them this device lacks. */
    val mdBookCount: Int = 0,
    val mdBooksToImport: Int = 0,
    /** Library catalogs the archive lists, with or without their passwords. */
    val catalogCount: Int = 0,
    val hasListedMainLibrary: Boolean = false,
)

sealed interface SettingsBackupInspection {
    data class Ready(val preview: SettingsBackupPreview, val archiveId: String) : SettingsBackupInspection
    data class Failed(val failure: SettingsBackupFailure) : SettingsBackupInspection
}

sealed interface SettingsBackupExportResult {
    data class Exported(
        val fonts: Int,
        val annotations: Int = 0,
        val liseurSyncNeedsPairing: Boolean = false,
        val translationBooks: Int = 0,
        val translationBooksSkipped: Int = 0,
        val books: Int = 0,
        val booksSkipped: Int = 0,
        val sessions: Int = 0,
        val bookBytes: Long = 0,
        val mdBooks: Int = 0,
        /** Catalogs whose saved password this device could not read, so they are not in the archive. */
        val catalogsSkipped: Int = 0,
    ) : SettingsBackupExportResult
    data class Failed(val failure: SettingsBackupFailure) : SettingsBackupExportResult
}

/** A prepared archive waiting in app-private cache; book bytes join it only at save time. */
data class PreparedExport(
    val file: File,
    val fonts: Int,
    val annotations: Int = 0,
    val liseurSyncNeedsPairing: Boolean = false,
    val translationBooks: Int = 0,
    val translationBooksSkipped: Int = 0,
    val books: Int = 0,
    val booksSkipped: Int = 0,
    val sessions: Int = 0,
    val bookBytes: Long = 0,
    val mdBooks: Int = 0,
    val catalogsSkipped: Int = 0,
)

sealed interface SettingsBackupPreparation {
    data class Prepared(val export: PreparedExport) : SettingsBackupPreparation
    data class Failed(val failure: SettingsBackupFailure) : SettingsBackupPreparation
}

sealed interface SettingsBackupRestoreResult {
    data class Restored(
        val fontsImported: Int,
        val fontsAlreadyPresent: Int,
        val fontFailures: Int,
        val annotationsAdded: Int = 0,
        val annotationsAlreadyPresent: Int = 0,
        val positionsRestored: Int = 0,
        val companionRecapsAdded: Int = 0,
        val liseurSyncNeedsPairing: Boolean = false,
        val translationBooks: Int = 0,
        val translationBooksSkipped: Int = 0,
        val booksImported: Int = 0,
        val booksAlreadyPresent: Int = 0,
        val bookFailures: Int = 0,
        val sessionsAdded: Int = 0,
        val sessionsAlreadyPresent: Int = 0,
        val mdBooksImported: Int = 0,
        val mdBooksAlreadyPresent: Int = 0,
        val mdBookFailures: Int = 0,
        /** Catalogs from the archive's plain list that this device did not hold. */
        val catalogsRestored: Int = 0,
        val catalogsRestoreSkipped: Int = 0,
        val annotationsSkipped: Int = 0,
        val mainLibraryNeedsSignIn: Boolean = false,
    ) : SettingsBackupRestoreResult

    data class Failed(val failure: SettingsBackupFailure) : SettingsBackupRestoreResult
    data class PartiallyRestored(val liseurSyncNeedsPairing: Boolean = false) : SettingsBackupRestoreResult
}

/** Versioned archive for reading data, settings, fonts, and optional encrypted connections. */
class SettingsBackupRepository internal constructor(
    private val context: Context,
    private val appSettings: AppSettingsRepository,
    private val readerPreferences: ReaderPreferencesRepository,
    private val userFonts: UserFontRepository,
    private val annotations: AnnotationBackupRepository,
    private val positions: ReadingPositionBackupRepository,
    private val companion: CompanionBackupRepository,
    /** Writes the app settings of an archive; the app also ends what used a server the archive replaces. */
    private val restoreAppSettings: suspend (JSONObject) -> Unit = { appSettings.restoreBackupValues(it) },
    private val exportConnections: suspend () -> JSONObject = { error("Connection backup unavailable") },
    private val prepareConnectionRestore: (JSONObject, JSONObject) -> (suspend () -> Unit) = { _, _ -> error("Connection restore unavailable") },
    private val translations: TranslationBackupRepository? = null,
    private val sessions: ReadingSessionBackupRepository? = null,
    private val books: BookBackupRepository? = null,
    private val metadataOverrides: BookMetadataOverrideBackupRepository? = null,
    /**
     * Markdown books, which have no file to copy: their content is a bundle
     * this repository writes and reads back through the reader's own importer.
     */
    private val markdown: MdBackupRepository? = null,
    /**
     * The saved catalogs, named and addressed but with no secret.
     *
     * They ride in `settings.json`, which every version of this archive reads
     * and every version ignores unknown keys of, so an archive made here still
     * restores its settings elsewhere and an archive without them still reads.
     */
    private val exportListedCatalogs: suspend () -> JSONArray? = { null },
    /** Puts those catalogs back, when the archive carried no passwords. */
    private val restoreListedCatalogs: suspend (JSONArray) -> CatalogRestoreResult = { CatalogRestoreResult() },
    private val mExportListedMainLibrary: suspend () -> JSONObject? = { null },
    private val mRestoreListedMainLibrary: suspend (RemoteServer) -> Boolean = { false },
    /**
     * Whether the account this device now holds still needs a liseur-sync
     * pairing, or null when that cannot be answered (no database wired in).
     *
     * The archive is not the last word on it: a restore that brings no device
     * token keeps the pairing this phone already has, so the summary has to
     * report what the device is left holding rather than what the file said.
     */
    private val mAccountNeedsPairing: (suspend () -> Boolean?)? = null,
    internal val bookLimits: BookArchiveLimits = BookArchiveLimits(),
) {
    constructor(
        context: Context,
        appSettings: AppSettingsRepository,
        readerPreferences: ReaderPreferencesRepository,
        userFonts: UserFontRepository,
        annotations: AnnotationBackupRepository,
        positions: ReadingPositionBackupRepository,
        companion: CompanionBackupRepository,
        restoreAppSettings: suspend (JSONObject) -> Unit = { appSettings.restoreBackupValues(it) },
        exportConnections: suspend () -> JSONObject = { error("Connection backup unavailable") },
        prepareConnectionRestore: (JSONObject, JSONObject) -> (suspend () -> Unit) = { _, _ -> error("Connection restore unavailable") },
        translations: TranslationBackupRepository? = null,
        sessions: ReadingSessionBackupRepository? = null,
        books: BookBackupRepository? = null,
        metadataOverrides: BookMetadataOverrideBackupRepository? = null,
        markdown: MdBackupRepository? = null,
        exportListedCatalogs: suspend () -> JSONArray? = { null },
        restoreListedCatalogs: suspend (JSONArray) -> CatalogRestoreResult = { CatalogRestoreResult() },
        exportListedMainLibrary: suspend () -> JSONObject? = { null },
        restoreListedMainLibrary: suspend (RemoteServer) -> Boolean = { false },
        accountNeedsPairing: (suspend () -> Boolean?)? = null,
    ) : this(
        context = context,
        appSettings = appSettings,
        readerPreferences = readerPreferences,
        userFonts = userFonts,
        annotations = annotations,
        positions = positions,
        companion = companion,
        restoreAppSettings = restoreAppSettings,
        exportConnections = exportConnections,
        prepareConnectionRestore = prepareConnectionRestore,
        translations = translations,
        sessions = sessions,
        books = books,
        metadataOverrides = metadataOverrides,
        markdown = markdown,
        exportListedCatalogs = exportListedCatalogs,
        restoreListedCatalogs = restoreListedCatalogs,
        mExportListedMainLibrary = exportListedMainLibrary,
        mRestoreListedMainLibrary = restoreListedMainLibrary,
        mAccountNeedsPairing = accountNeedsPairing,
        bookLimits = BookArchiveLimits(),
    )
    private val operationMutex = Mutex()

    suspend fun bookCandidates(): List<BookBackupCandidate> =
        (books?.candidates() ?: emptyList()).filterNot { MdShelfBridge.isMarkdownUrl(it.url) || com.chmouel.liseur.data.pdf.PdfShelfBridge.isPdfUrl(it.url) } +
            (markdown?.candidates() ?: emptyList())

    suspend fun exportTo(
        target: Uri,
        password: CharArray? = null,
        includeTranslations: Boolean = true,
        includeSessions: Boolean = false,
        bookUrls: Set<String> = emptySet(),
        onProgress: (SettingsBackupProgress) -> Unit = {},
    ): SettingsBackupExportResult = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            when (val preparation = prepareExportLocked(password, includeTranslations, includeSessions, bookUrls, onProgress)) {
                is SettingsBackupPreparation.Failed ->
                    SettingsBackupExportResult.Failed(preparation.failure)
                is SettingsBackupPreparation.Prepared -> try {
                    writePreparedExportLocked(preparation.export, target, onProgress)
                } finally {
                    preparation.export.file.delete()
                }
            }
        }
    }

    /** Builds the archive in cache so the document picker never creates an empty destination. */
    suspend fun prepareExport(
        password: CharArray? = null,
        includeTranslations: Boolean = true,
        includeSessions: Boolean = false,
        bookUrls: Set<String> = emptySet(),
        onProgress: (SettingsBackupProgress) -> Unit = {},
    ): SettingsBackupPreparation {
        var prepared: PreparedExport? = null
        try {
            return withContext(Dispatchers.IO) {
                operationMutex.withLock {
                    prepareExportLocked(password, includeTranslations, includeSessions, bookUrls, onProgress).also {
                        if (it is SettingsBackupPreparation.Prepared) prepared = it.export
                    }
                }
            }
        } catch (e: CancellationException) {
            // A caller cancelled during the handoff never learns of the archive, so it goes now.
            prepared?.let { discardPreparedExport(it) }
            throw e
        }
    }

    /** Copies a prepared archive to the user's document, removing it when the copy fails. */
    suspend fun writeExport(
        prepared: PreparedExport,
        target: Uri,
        onProgress: (SettingsBackupProgress) -> Unit = {},
    ): SettingsBackupExportResult {
        var started = false
        try {
            return withContext(Dispatchers.IO) {
                operationMutex.withLock {
                    started = true
                    try {
                        writePreparedExportLocked(prepared, target, onProgress)
                    } finally {
                        prepared.file.delete()
                    }
                }
            }
        } catch (e: CancellationException) {
            if (!started) discardExport(target)
            throw e
        }
    }

    /** Resolves a prepared archive name kept across recreation, refusing any file this app did not generate. */
    fun preparedExportFile(name: String): File? =
        name.takeIf { PREPARED_EXPORT_FILE.matches(it) }?.let { File(context.cacheDir, it) }

    /** Deletes a prepared archive the picker never consumed; safe to call twice. */
    suspend fun discardPreparedExport(prepared: PreparedExport) {
        withContext(NonCancellable + Dispatchers.IO) { prepared.file.delete() }
    }

    private suspend fun prepareExportLocked(
        password: CharArray?,
        includeTranslations: Boolean,
        includeSessions: Boolean,
        bookUrls: Set<String>,
        onProgress: (SettingsBackupProgress) -> Unit,
    ): SettingsBackupPreparation {
        sweepStaleExports()
        var completed = false
        var archiveFile: File? = null
        var annotationFile: File? = null
        var positionFile: File? = null
        var companionFile: File? = null
        var translationFile: File? = null
        var sessionFile: File? = null
        var booksIndexFile: File? = null
        var mdPositionsFile: File? = null
        try {
            val settings = JSONObject()
                .put("app", appSettings.backupValues())
                .put("reader", readerPreferences.backupValues())
            if (password != null && !settings.getJSONObject("app").has(ServerSettings.SERVERS_NAME)) {
                settings.getJSONObject("app").put(ServerSettings.SERVERS_NAME, "[]")
            }
            canonicalizeBackupSettings(settings)
            // After canonicalising, so nothing here can be mistaken for a
            // setting the app reads back: this is the shelf's own list.
            val listedCatalogs = exportListedCatalogs()
            listedCatalogs?.let { settings.put(CATALOGS_KEY, it) }
            mExportListedMainLibrary()?.let { settings.put(MAIN_LIBRARY_KEY, it) }
            var catalogsSkipped = 0
            var liseurSyncNeedsPairing = false
            val connectionBytes = password?.let {
                val payload = try {
                    exportConnections()
                } catch (e: UnreadableCredentialException) {
                    throw BackupFailureException(SettingsBackupFailure.UNREADABLE_CREDENTIAL)
                }
                ConnectionBackupRepository.validate(payload, settings.getJSONObject("app"))
                // A device token travels with the archive now, so only an
                // account that leaves without one still needs pairing.
                liseurSyncNeedsPairing = needsLiseurSyncPairing(payload.optJSONObject("account"))
                // Counted here because the number only exists inside the
                // encrypted payload, and the reader is told about it in the
                // export result rather than having to open the archive.
                catalogsSkipped = payload.optInt("catalogsSkipped")
                val plaintext = payload.toString().toByteArray(Charsets.UTF_8)
                try { BackupEncryption.encrypt(plaintext, it) } finally { plaintext.fill(0) }
            }
            val settingsBytes = settings.toString().toByteArray(Charsets.UTF_8)
            if (settingsBytes.size > MAX_SETTINGS_BYTES) {
                return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
            }

            val stagedAnnotations = File.createTempFile("annotations-export-", ".json", context.cacheDir)
            annotationFile = stagedAnnotations
            val annotationCount = try {
                annotations.writeContents(stagedAnnotations, MAX_ANNOTATIONS_BYTES)
            } catch (e: AnnotationBackupTooLarge) {
                throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
            }
            val annotationMetadata = hashFile(ANNOTATIONS_PATH, stagedAnnotations)

            val stagedPositions = File.createTempFile("positions-export-", ".json", context.cacheDir)
            positionFile = stagedPositions
            try {
                positions.writeContents(stagedPositions, MAX_READING_DATA_BYTES - annotationMetadata.size)
            } catch (e: ReadingPositionBackupTooLarge) {
                throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
            }
            val positionMetadata = hashFile(POSITIONS_PATH, stagedPositions)

            val stagedCompanion = File.createTempFile("companion-export-", ".json", context.cacheDir)
            companionFile = stagedCompanion
            companion.writeContents(stagedCompanion, MAX_COMPANION_BYTES)
            val companionMetadata = hashFile(COMPANION_PATH, stagedCompanion)

            var translationResult = TranslationBackupResult()
            val translationMetadata = if (includeTranslations && translations != null) {
                val staged = File.createTempFile("translations-export-", ".json", context.cacheDir)
                translationFile = staged
                translationResult = translations.writeContents(staged, TranslationBackupRepository.MAX_BYTES)
                hashFile(TRANSLATIONS_PATH, staged)
            } else null

            var sessionCount = 0
            val sessionMetadata = if (includeSessions && sessions != null) {
                val staged = File.createTempFile("sessions-export-", ".json", context.cacheDir)
                sessionFile = staged
                sessionCount = try {
                    sessions.writeContents(staged, MAX_SESSIONS_BYTES)
                } catch (e: ReadingSessionBackupTooLarge) {
                    throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                }
                hashFile(SESSIONS_PATH, staged)
            } else null

            val mdUrls = bookUrls.filterTo(linkedSetOf()) { MdShelfBridge.isMarkdownUrl(it) }
            val pdfUrls = bookUrls.filterTo(linkedSetOf()) { com.chmouel.liseur.data.pdf.PdfShelfBridge.isPdfUrl(it) }
            val epubUrls = bookUrls - mdUrls - pdfUrls

            var preparedBooks = PreparedBooksResult()
            if (epubUrls.isNotEmpty() && books != null) {
                preparedBooks = try {
                    books.prepareContents(
                        selectedUrls = epubUrls,
                        file = null,
                        maxIndexBytes = MAX_BOOK_INDEX_BYTES,
                        maxBookBytes = bookLimits.maxBookBytes,
                        maxBooksTotalBytes = bookLimits.maxBooksTotalBytes,
                        maxBookFiles = bookLimits.maxBookFiles,
                    ) { done, total ->
                        onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.HASHING_BOOKS, done, total))
                    }
                } catch (e: BookBackupTooLarge) {
                    throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                }
            }

            // Both kinds spend one budget: a restore prices every books.json
            // entry against a single limit, so two prepares each taking the
            // whole of it would write an archive it then refuses to read.
            val mdBytesLeft = (bookLimits.maxBooksTotalBytes - preparedBooks.bookBytes).coerceAtLeast(0L)
            val mdFilesLeft = (bookLimits.maxBookFiles - preparedBooks.entries.size).coerceAtLeast(0)

            var preparedMdBooks = PreparedBooksResult()
            if (mdUrls.isNotEmpty() && markdown != null) {
                preparedMdBooks = try {
                    markdown.prepareContents(
                        selectedUrls = mdUrls,
                        maxBookBytes = bookLimits.maxBookBytes,
                        maxBooksTotalBytes = mdBytesLeft,
                        maxBookFiles = mdFilesLeft,
                    ) { done, total ->
                        onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.HASHING_BOOKS, done, total))
                    }
                } catch (e: MdBackupTooLarge) {
                    throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                }
            }

            // One index for both kinds: a restore reads it before it knows which
            // entry holds what, and two files would be two chances to disagree.
            val bookRecords = preparedBooks.records + preparedMdBooks.records
            val booksIndexMetadata = if (bookRecords.isNotEmpty()) {
                val staged = File.createTempFile("books-export-", ".json", context.cacheDir)
                booksIndexFile = staged
                val index = encodeBookBackup(bookRecords)
                if (index.size > MAX_BOOK_INDEX_BYTES) {
                    throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                }
                staged.writeBytes(index)
                hashFile(BOOKS_PATH, staged)
            } else null

            val mdPositions = markdown?.exportPositions().orEmpty()
            val mdPositionsMetadata = if (mdPositions.isNotEmpty()) {
                val staged = File.createTempFile("md-positions-export-", ".json", context.cacheDir)
                mdPositionsFile = staged
                staged.writeBytes(encodeMdPositionBackup(mdPositions))
                if (staged.length() > MAX_MD_POSITIONS_BYTES) {
                    throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                }
                hashFile(MD_POSITIONS_PATH, staged)
            } else null

            val fonts = userFonts.backupFonts()
            if (fonts.size > MAX_FONT_FILES) {
                return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
            }

            val preparedMetadataOverrides = metadataOverrides?.exportOverrides()
            if (preparedMetadataOverrides != null &&
                preparedMetadataOverrides.jsonBytes.size > BookMetadataOverrideBackupRepository.MAX_JSON_BYTES
            ) {
                // Restore refuses an entry this size, so writing one would
                // make a backup this very app cannot read back.
                return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
            }
            val metadataOverridesMetadata = preparedMetadataOverrides?.let {
                EntryMetadata(METADATA_OVERRIDES_PATH, it.jsonBytes.size.toLong(), sha256(it.jsonBytes))
            }
            val metadataCoverMetadata = ArrayList<EntryMetadata>()

            val listed = ArrayList<EntryMetadata>(fonts.size + preparedBooks.entries.size + 10)
            listed += EntryMetadata(SETTINGS_PATH, settingsBytes.size.toLong(), sha256(settingsBytes))
            listed += annotationMetadata
            listed += positionMetadata
            listed += companionMetadata
            translationMetadata?.let { listed += it }
            connectionBytes?.let { listed += EntryMetadata(CONNECTIONS_PATH, it.size.toLong(), sha256(it)) }
            sessionMetadata?.let { listed += it }
            booksIndexMetadata?.let { listed += it }
            mdPositionsMetadata?.let { listed += it }
            metadataOverridesMetadata?.let { listed += it }

            var totalBytes = settingsBytes.size.toLong() +
                annotationMetadata.size +
                positionMetadata.size +
                companionMetadata.size +
                (connectionBytes?.size ?: 0) +
                (translationMetadata?.size ?: 0) +
                (sessionMetadata?.size ?: 0) +
                (booksIndexMetadata?.size ?: 0) +
                (mdPositionsMetadata?.size ?: 0) +
                (metadataOverridesMetadata?.size ?: 0)

            preparedMetadataOverrides?.covers?.forEach { cover ->
                currentCoroutineContext().ensureActive()
                val meta = hashFile(cover.path, cover.file)
                totalBytes += meta.size
                if (meta.size > BookMetadataOverrideBackupRepository.MAX_COVER_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                    return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
                }
                metadataCoverMetadata += meta
                listed += meta
            }

            val fontMetadata = ArrayList<EntryMetadata>(fonts.size)
            val fontNames = fonts.associate { "fonts/${it.fileName}" to it.displayName }
            for (font in fonts) {
                currentCoroutineContext().ensureActive()
                val path = "fonts/${font.fileName}"
                if (!safePath(path)) {
                    return SettingsBackupPreparation.Failed(
                        SettingsBackupFailure.INVALID_ARCHIVE,
                    )
                }
                val metadata = hashFile(path, font.file)
                totalBytes += metadata.size
                if (totalBytes > MAX_TOTAL_BYTES) {
                    return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
                }
                fontMetadata += metadata
                listed += metadata
            }

            for (bookEntry in preparedBooks.entries) {
                listed += EntryMetadata(bookEntry.path, bookEntry.size, bookEntry.sha256)
            }
            for (bookEntry in preparedMdBooks.entries) {
                listed += EntryMetadata(bookEntry.path, bookEntry.size, bookEntry.sha256)
            }
            if (listed.size + 1 > MAX_ARCHIVE_ENTRIES || metadataCoverMetadata.size > MAX_METADATA_COVER_FILES) {
                return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
            }

            val manifest = JSONObject()
                .put("format", FORMAT)
                .put("application", "liseur")
                .put(
                    "entries",
                    JSONArray().also { entries ->
                        listed.forEach { entry ->
                            val value = JSONObject()
                                .put("path", entry.path)
                                .put("size", entry.size)
                                .put("sha256", entry.sha256)
                            fontNames[entry.path]?.let { value.put("displayName", it) }
                            entries.put(value)
                        }
                    },
                )
            val manifestBytes = manifest.toString().toByteArray(Charsets.UTF_8)
            totalBytes += manifestBytes.size
            if (manifestBytes.size > MAX_MANIFEST_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                return SettingsBackupPreparation.Failed(SettingsBackupFailure.TOO_LARGE)
            }

            val archive = File.createTempFile("settings-export-", ".zip", context.cacheDir)
            archiveFile = archive
            ZipOutputStream(archive.outputStream()).use { zip ->
                writeEntry(zip, MANIFEST_PATH, manifestBytes)
                writeEntry(zip, SETTINGS_PATH, settingsBytes)
                writeFileEntry(zip, ANNOTATIONS_PATH, stagedAnnotations)
                writeFileEntry(zip, POSITIONS_PATH, stagedPositions)
                writeFileEntry(zip, COMPANION_PATH, stagedCompanion)
                translationFile?.let { writeFileEntry(zip, TRANSLATIONS_PATH, it) }
                connectionBytes?.let { writeEntry(zip, CONNECTIONS_PATH, it) }
                sessionFile?.let { writeFileEntry(zip, SESSIONS_PATH, it) }
                if (booksIndexMetadata != null && booksIndexFile != null) {
                    writeFileEntry(zip, BOOKS_PATH, booksIndexFile)
                }
                mdPositionsFile?.let { writeFileEntry(zip, MD_POSITIONS_PATH, it) }
                preparedMetadataOverrides?.let { overridesBackup ->
                    writeEntry(zip, METADATA_OVERRIDES_PATH, overridesBackup.jsonBytes)
                    overridesBackup.covers.zip(metadataCoverMetadata).forEach { (cover, expected) ->
                        currentCoroutineContext().ensureActive()
                        val actual = writeFileEntry(zip, expected.path, cover.file)
                        if (actual != expected) {
                            throw BackupFailureException(SettingsBackupFailure.FILE_ACCESS)
                        }
                    }
                }
                fonts.zip(fontMetadata).forEach { (font, expected) ->
                    currentCoroutineContext().ensureActive()
                    val actual = writeFileEntry(zip, expected.path, font.file)
                    if (actual != expected) {
                        throw BackupFailureException(SettingsBackupFailure.FILE_ACCESS)
                    }
                }
            }
            completed = true
            return SettingsBackupPreparation.Prepared(
                PreparedExport(
                    file = archive,
                    fonts = fonts.size,
                    annotations = annotationCount,
                    liseurSyncNeedsPairing = liseurSyncNeedsPairing,
                    translationBooks = translationResult.books,
                    translationBooksSkipped = translationResult.skipped,
                    books = preparedBooks.books,
                    booksSkipped = preparedBooks.skipped + preparedMdBooks.skipped,
                    sessions = sessionCount,
                    bookBytes = preparedBooks.bookBytes,
                    mdBooks = preparedMdBooks.books,
                    catalogsSkipped = catalogsSkipped,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupFailureException) {
            e.cause?.let { Log.w(TAG, "Settings export failed", it) }
            return SettingsBackupPreparation.Failed(e.failure)
        } catch (e: IOException) {
            Log.w(TAG, "Could not write the prepared settings backup", e)
            return SettingsBackupPreparation.Failed(SettingsBackupFailure.STORAGE)
        } catch (e: Exception) {
            Log.w(TAG, "Settings export failed", e)
            return SettingsBackupPreparation.Failed(SettingsBackupFailure.FILE_ACCESS)
        } finally {
            annotationFile?.delete()
            positionFile?.delete()
            companionFile?.delete()
            translationFile?.delete()
            sessionFile?.delete()
            booksIndexFile?.delete()
            mdPositionsFile?.delete()
            if (!completed) archiveFile?.delete()
        }
    }

    private suspend fun writePreparedExportLocked(
        prepared: PreparedExport,
        target: Uri,
        onProgress: (SettingsBackupProgress) -> Unit,
    ): SettingsBackupExportResult {
        val discardOnFailure = context.contentResolver.isEmptyDocument(target)
        var completed = false
        try {
            val booksJsonText = readBooksJsonFromPreparedZip(prepared.file)
            val output = context.contentResolver.openOutputStream(target, "wt")
                ?: return SettingsBackupExportResult.Failed(SettingsBackupFailure.FILE_ACCESS)
            if (booksJsonText == null) {
                val totalBytes = prepared.file.length().takeIf { it > 0 }
                var writtenBytes = 0L
                output.use { sink ->
                    prepared.file.inputStream().use { source ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                            writtenBytes += count
                            onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.WRITING, writtenBytes, totalBytes))
                        }
                    }
                }
                completed = true
                return SettingsBackupExportResult.Exported(
                    fonts = prepared.fonts,
                    annotations = prepared.annotations,
                    liseurSyncNeedsPairing = prepared.liseurSyncNeedsPairing,
                    translationBooks = prepared.translationBooks,
                    translationBooksSkipped = prepared.translationBooksSkipped,
                    books = prepared.books,
                    booksSkipped = prepared.booksSkipped,
                    sessions = prepared.sessions,
                    bookBytes = prepared.bookBytes,
                    mdBooks = prepared.mdBooks,
                    catalogsSkipped = prepared.catalogsSkipped,
                )
            } else {
                val records = decodeBookBackup(booksJsonText)
                val epubRecords = records.filter { it.kind == BookFileKind.EPUB }
                val mdRecords = records.filter { it.kind == BookFileKind.MARKDOWN }
                val distinctBookBytes = records
                    .distinctBy { "${it.sha256}|${it.kind.label}" }
                    .sumOf { it.size }
                val totalExpectedBytes = prepared.file.length() + distinctBookBytes
                var writtenBytes = 0L
                onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.WRITING, 0L, totalExpectedBytes))
                ZipOutputStream(output.buffered()).use { zip ->
                    ZipInputStream(prepared.file.inputStream().buffered()).use { sourceZip ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val entry = sourceZip.nextEntry ?: break
                            zip.putNextEntry(ZipEntry(entry.name))
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = sourceZip.read(buffer)
                                if (count < 0) break
                                zip.write(buffer, 0, count)
                                writtenBytes += count
                                onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.WRITING, writtenBytes, totalExpectedBytes))
                            }
                            zip.closeEntry()
                            sourceZip.closeEntry()
                        }
                    }
                    zip.setLevel(Deflater.NO_COMPRESSION)
                    if (epubRecords.isNotEmpty()) {
                        val bookBackup = books
                            ?: return SettingsBackupExportResult.Failed(SettingsBackupFailure.FILE_ACCESS)
                        bookBackup.streamBooksToZip(epubRecords, zip) { delta ->
                            writtenBytes += delta
                            onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.WRITING, writtenBytes, totalExpectedBytes))
                        }
                    }
                    if (mdRecords.isNotEmpty()) {
                        val markdownBackup = markdown
                            ?: return SettingsBackupExportResult.Failed(SettingsBackupFailure.FILE_ACCESS)
                        markdownBackup.streamBooksToZip(mdRecords, zip) { delta ->
                            writtenBytes += delta
                            onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.WRITING, writtenBytes, totalExpectedBytes))
                        }
                    }
                }
                completed = true
                return SettingsBackupExportResult.Exported(
                    fonts = prepared.fonts,
                    annotations = prepared.annotations,
                    liseurSyncNeedsPairing = prepared.liseurSyncNeedsPairing,
                    translationBooks = prepared.translationBooks,
                    translationBooksSkipped = prepared.translationBooksSkipped,
                    books = epubRecords.size,
                    booksSkipped = prepared.booksSkipped,
                    sessions = prepared.sessions,
                    bookBytes = distinctBookBytes,
                    mdBooks = mdRecords.size,
                    catalogsSkipped = prepared.catalogsSkipped,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Settings export failed", e)
            return SettingsBackupExportResult.Failed(SettingsBackupFailure.FILE_ACCESS)
        } finally {
            if (!completed && discardOnFailure) deleteIncompleteExport(target)
        }
    }

    private fun readBooksJsonFromPreparedZip(file: File): String? {
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (entry.name == BOOKS_PATH) {
                    val bytes = zip.readBytes()
                    if (bytes.size > MAX_BOOK_INDEX_BYTES) throw IOException("Prepared books.json exceeds limit")
                    return bytes.toString(Charsets.UTF_8)
                }
                zip.closeEntry()
            }
        }
    }

    suspend fun discardExport(target: Uri) = withContext(NonCancellable + Dispatchers.IO) {
        if (context.contentResolver.isEmptyDocument(target)) deleteIncompleteExport(target)
    }

    private suspend fun deleteIncompleteExport(target: Uri) = withContext(NonCancellable + Dispatchers.IO) {
        runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, target)
        }.onFailure { Log.w(TAG, "Could not remove incomplete backup", it) }
        Unit
    }

    suspend fun inspect(
        source: Uri,
        onProgress: (SettingsBackupProgress) -> Unit = {},
    ): SettingsBackupInspection = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            sweepStaleStaging()
            when (val result = readArchive(source, onProgress)) {
                is ArchiveResult.Error -> SettingsBackupInspection.Failed(result.failure)
                is ArchiveResult.Valid -> {
                    var retained = false
                    try {
                        val settings = decodeSettings(result.entries.getValue(SETTINGS_PATH).file)
                        validateSettings(settings)
                        val bookFiles = decodeBooks(result.entries)
                        val bookPlan = if (bookFiles.isEmpty()) {
                            BookRestorePlan(emptyMap(), emptyList())
                        } else {
                            planRestoreBooks(bookFiles)
                        }
                        val previewAliases = buildMap {
                            putAll(bookPlan.matched)
                            for (missing in bookPlan.missing) {
                                put(missing.bookId, missing.bookId)
                            }
                        }
                        val annotationPreview = annotations.previewContents(decodeAnnotations(result.entries), previewAliases)
                        val positionContents = decodePositions(result.entries)
                        val mdPositions = decodeMdPositions(result.entries)
                        val companionContents = decodeCompanion(result.entries)
                        val translationContents = decodeTranslations(result.entries)
                        val sessionContents = decodeSessions(result.entries)
                        result.entries[CONNECTIONS_PATH]?.let {
                            BackupEncryption.validate(readStagedBytes(it.file, BackupEncryption.MAX_BYTES))
                        }
                        val index = JSONObject().put(
                            "entries",
                            JSONArray().also { values ->
                                result.entries.forEach { (path, entry) ->
                                    val value = JSONObject().put("path", path).put("file", entry.file.name)
                                    entry.displayName?.let { value.put("displayName", it) }
                                    values.put(value)
                                }
                            },
                        )
                        try {
                            File(result.stagingDirectory, INDEX_PATH).writeText(index.toString())
                        } catch (e: IOException) {
                            throw BackupFailureException(SettingsBackupFailure.STORAGE, e)
                        }
                        val distinctMissingStaged = bookPlan.missing
                            .distinctBy { "${it.sha256}|${it.kind.label}" }
                            .filter { it.entryPath in result.entries }
                        val markdownBooks = bookFiles.filter { it.kind == BookFileKind.MARKDOWN }
                        val markdownToImport = bookPlan.missing.count { it.kind == BookFileKind.MARKDOWN }
                        retained = true
                        SettingsBackupInspection.Ready(
                            SettingsBackupPreview(
                                settingCount = countKnownSettings(settings),
                                fontCount = result.entries.keys.count { it.startsWith("fonts/") },
                                annotationCount = annotationPreview.marks,
                                annotationBookCount = annotationPreview.books,
                                matchedAnnotationBooks = annotationPreview.matchedBooks,
                                // Both kinds of place are places: the archive only
                                // carries a Markdown one as a chapter plus an anchor.
                                positionCount = positionContents.size + mdPositions.size,
                                companionRecapCount = companionContents.recaps.size,
                                includesConnections = CONNECTIONS_PATH in result.entries,
                                translationBookCount = translationContents.size,
                                bookCount = bookFiles.count { it.kind == BookFileKind.EPUB },
                                booksInLibrary = bookFiles.count {
                                    it.kind == BookFileKind.EPUB && it.bookId in bookPlan.matched
                                },
                                booksToImport = distinctMissingStaged.count { it.kind == BookFileKind.EPUB },
                                bookImportBytes = distinctMissingStaged
                                    .filter { it.kind == BookFileKind.EPUB }
                                    .sumOf { it.size },
                                sessionCount = sessionContents.sumOf { it.sessions.size },
                                mdBookCount = markdownBooks.size,
                                mdBooksToImport = markdownToImport,
                                // The plain list, which every archive carries: the
                                // encrypted copy needs the password, and a preview
                                // is read before anyone types one.
                                catalogCount = settings.optJSONArray(CATALOGS_KEY)?.length() ?: 0,
                                hasListedMainLibrary = settings.has(MAIN_LIBRARY_KEY),
                                metadataBookCount = result.entries[METADATA_OVERRIDES_PATH]?.let { entry ->
                                    runCatching {
                                        val bytes = readStagedBytes(
                                            entry.file,
                                            BookMetadataOverrideBackupRepository.MAX_JSON_BYTES,
                                        )
                                        val root = JSONObject(bytes.toString(Charsets.UTF_8))
                                        if (root.optString("application") == "liseur") {
                                            root.optJSONArray("overrides")?.length() ?: 0
                                        } else {
                                            0
                                        }
                                    }.getOrDefault(0)
                                } ?: 0,
                            ),
                            result.stagingDirectory.name.removePrefix(PROCESS_STAGING_PREFIX),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: BackupFailureException) {
                        SettingsBackupInspection.Failed(e.failure)
                    } catch (e: IOException) {
                        Log.w(TAG, "Could not save settings backup inspection", e)
                        SettingsBackupInspection.Failed(SettingsBackupFailure.STORAGE)
                    } catch (e: Exception) {
                        SettingsBackupInspection.Failed(SettingsBackupFailure.INVALID_ARCHIVE)
                    } finally {
                        if (!retained) removeStaging(result.stagingDirectory)
                    }
                }
            }
        }
    }

    suspend fun restore(
        archiveId: String,
        password: CharArray? = null,
        onProgress: (SettingsBackupProgress) -> Unit = {},
    ): SettingsBackupRestoreResult = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val archive = readStagedArchive(archiveId)
                ?: return@withContext SettingsBackupRestoreResult.Failed(SettingsBackupFailure.INVALID_ARCHIVE)
            var retainForRetry = false
            try {
                val settings = try {
                    decodeSettings(archive.entries.getValue(SETTINGS_PATH).file).also(::validateSettings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                } catch (e: Exception) {
                    return@withContext SettingsBackupRestoreResult.Failed(SettingsBackupFailure.INVALID_ARCHIVE)
                }

                val annotationContents = try {
                    decodeAnnotations(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                val positionContents = try {
                    decodePositions(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                val companionContents = try {
                    decodeCompanion(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                val translationContents = try {
                    decodeTranslations(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                val sessionContents = try {
                    decodeSessions(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                val bookContents = try {
                    decodeBooks(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                // A Markdown place is meaningless without its chapter, so it is
                // read here and applied only after the books are back.
                val mdPositionContents = try {
                    decodeMdPositions(archive.entries)
                } catch (e: BackupFailureException) {
                    return@withContext SettingsBackupRestoreResult.Failed(e.failure)
                }

                val connections = archive.entries[CONNECTIONS_PATH]?.let { entry ->
                    val plaintext = try {
                        if (password == null) throw IllegalArgumentException("Password required")
                        BackupEncryption.decrypt(readStagedBytes(entry.file, BackupEncryption.MAX_BYTES), password)
                    } catch (e: Exception) {
                        retainForRetry = true
                        return@withContext SettingsBackupRestoreResult.Failed(SettingsBackupFailure.PASSWORD)
                    }
                    try {
                        JSONObject(plaintext.toString(Charsets.UTF_8)).also {
                            ConnectionBackupRepository.validate(it, settings.getJSONObject("app"))
                        }
                    } catch (e: Exception) {
                        return@withContext SettingsBackupRestoreResult.Failed(SettingsBackupFailure.INVALID_ARCHIVE)
                    } finally { plaintext.fill(0) }
                }
                var liseurSyncNeedsPairing = needsLiseurSyncPairing(connections?.optJSONObject("account"))

                val applyConnections = try {
                    connections?.let { prepareConnectionRestore(it, settings.getJSONObject("app")) }
                } catch (e: Exception) {
                    return@withContext SettingsBackupRestoreResult.Failed(SettingsBackupFailure.RESTORE)
                }
                // The catalogs the archive lists without passwords. Applied
                // after the encrypted payload rather than instead of it, so a
                // catalog that came back with its password keeps it: the row is
                // already there under its id and this list leaves it alone.
                val listedCatalogs = settings.optJSONArray(CATALOGS_KEY)
                var appSettingsRestored = false
                try {
                    // Once a connection restore begins, any failure may follow durable writes.
                    if (applyConnections != null) {
                        appSettingsRestored = true
                        applyConnections()
                    } else {
                        restoreAppSettings(settings.getJSONObject("app"))
                    }
                    appSettingsRestored = true
                    readerPreferences.restoreBackupValues(settings.getJSONObject("reader"))
                    if (connections != null) {
                        val actual = try {
                            mAccountNeedsPairing?.invoke()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not read the restored pairing state", e)
                            null
                        }
                        if (actual != null) liseurSyncNeedsPairing = actual
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Settings restore failed", e)
                    return@withContext if (appSettingsRestored) {
                        SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                    } else {
                        SettingsBackupRestoreResult.Failed(SettingsBackupFailure.RESTORE)
                    }
                }

                // The list fills in what the encrypted payload could not carry:
                // it is applied after the payload, so a catalog that came back
                // with its password is already on the shelf under its id and is
                // left as it is, while one whose credential this archive could
                // not read still comes back as a share to sign into.
                var catalogs = CatalogRestoreResult()
                try {
                    catalogs = listedCatalogs?.let { restoreListedCatalogs(it) } ?: CatalogRestoreResult()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not restore the listed catalogs", e)
                }
                var mainLibraryNeedsSignIn = false
                try {
                    val profile = settings.optJSONObject(MAIN_LIBRARY_KEY)?.let(AccountBackup::decodeListedMain)
                    mainLibraryNeedsSignIn = profile != null && mRestoreListedMainLibrary(profile)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not restore the library profile", e)
                }

                var imported = 0
                var present = 0
                var failures = 0
                try {
                    val fontImports = archive.entries
                        .filterKeys { it.startsWith("fonts/") }
                        .map { (path, entry) ->
                            currentCoroutineContext().ensureActive()
                            val name = path.removePrefix("fonts/")
                            val pickedName = entry.displayName?.let {
                                "$it.${name.substringAfterLast('.', "")}"
                            } ?: name
                            UserFontImport(Uri.fromFile(entry.file), pickedName)
                        }
                    userFonts.importAll(fontImports).forEach { result ->
                        when (result) {
                            is FontImportResult.Imported -> imported++
                            is FontImportResult.AlreadyPresent -> present++
                            else -> failures++
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Font restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val bookOutcome = try {
                    if (bookContents.isEmpty()) {
                        BookRestoreOutcome()
                    } else if (books != null) {
                        val stagedBookFiles = archive.entries
                            .filterKeys { it.startsWith("books/") }
                            .mapValues { (_, entry) -> entry.file }
                        books.restore(bookContents, stagedBookFiles) { done, total ->
                            onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.IMPORTING_BOOKS, done, total))
                        }
                    } else {
                        BookRestoreOutcome(failures = bookContents.count { it.kind == BookFileKind.EPUB })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Book restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val markdownContents = bookContents.filter { it.kind == BookFileKind.MARKDOWN }
                val markdownOutcome = try {
                    if (markdownContents.isEmpty()) {
                        MdRestoreOutcome()
                    } else if (markdown != null) {
                        val stagedBundles = archive.entries
                            .filterKeys { it.startsWith("books/") }
                            .mapValues { (_, entry) -> entry.file }
                        markdown.restore(markdownContents, stagedBundles)
                    } else {
                        MdRestoreOutcome(failures = markdownContents.size)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Markdown book restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val aliases = bookOutcome.aliases + markdownOutcome.aliases

                try {
                    val overridesEntry = archive.entries[METADATA_OVERRIDES_PATH]
                    if (overridesEntry != null && metadataOverrides != null) {
                        val overridesBytes = readStagedBytes(
                            overridesEntry.file,
                            BookMetadataOverrideBackupRepository.MAX_JSON_BYTES,
                        )
                        val stagedCovers = archive.entries
                            .filterKeys { it.startsWith("metadata_covers/") }
                            .mapValues { (_, entry) -> entry.file }
                        metadataOverrides.restore(overridesBytes, stagedCovers, aliases)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Metadata override restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val annotationResult = try {
                    annotations.importContents(annotationContents, aliases, chapterAliases = markdownOutcome.chapterAliases)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Annotation restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val restoredPositions = try {
                    positions.restore(positionContents, aliases)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Reading position restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                // Apply the Markdown shelf projection from the exact position after restoring shelf status.
                val mdPositionsRestored = try {
                    markdown?.restorePositions(mdPositionContents, aliases, chapterAliases = markdownOutcome.chapterAliases)
                        ?: 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Log.w(TAG, "Could not restore Markdown positions", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not restore Markdown positions", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val sessionResult = try {
                    if (sessionContents.isEmpty()) {
                        SessionRestoreResult()
                    } else {
                        sessions?.restore(sessionContents, aliases) ?: SessionRestoreResult()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Reading session restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val companionRecapsAdded = try {
                    if (companionContents.isEmpty()) 0 else companion.restore(companionContents, aliases)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Companion restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                val translationResult = try {
                    if (translationContents.isEmpty()) TranslationBackupResult()
                    else translations?.restore(translationContents, aliases) ?: TranslationBackupResult(0, translationContents.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Translation restore stopped after settings were restored", e)
                    return@withContext SettingsBackupRestoreResult.PartiallyRestored(liseurSyncNeedsPairing)
                }

                SettingsBackupRestoreResult.Restored(
                    fontsImported = imported,
                    fontsAlreadyPresent = present,
                    fontFailures = failures,
                    annotationsAdded = annotationResult.added,
                    annotationsAlreadyPresent = annotationResult.alreadyHere,
                    positionsRestored = restoredPositions + mdPositionsRestored,
                    companionRecapsAdded = companionRecapsAdded,
                    liseurSyncNeedsPairing = liseurSyncNeedsPairing,
                    translationBooks = translationResult.books,
                    translationBooksSkipped = translationResult.skipped,
                    booksImported = bookOutcome.imported,
                    booksAlreadyPresent = bookOutcome.alreadyPresent,
                    bookFailures = bookOutcome.failures,
                    sessionsAdded = sessionResult.added,
                    sessionsAlreadyPresent = sessionResult.alreadyPresent,
                    mdBooksImported = markdownOutcome.imported,
                    mdBooksAlreadyPresent = markdownOutcome.alreadyPresent,
                    mdBookFailures = markdownOutcome.failures,
                    catalogsRestored = catalogs.restored,
                    catalogsRestoreSkipped = catalogs.skipped,
                    annotationsSkipped = annotationResult.skipped,
                    mainLibraryNeedsSignIn = mainLibraryNeedsSignIn,
                )
            } finally {
                if (!retainForRetry) removeStaging(archive.stagingDirectory)
            }
        }
    }

    suspend fun discardInspection(archiveId: String?) = withContext(Dispatchers.IO) {
        if (archiveId == null || !ARCHIVE_ID.matches(archiveId)) return@withContext
        operationMutex.withLock { removeStaging(stagingDirectory(archiveId)) }
    }

    suspend fun discardProcessInspections() = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            context.cacheDir.listFiles()
                ?.filter {
                    it.isDirectory && it.name.startsWith(PROCESS_STAGING_PREFIX) &&
                        STAGING_DIRECTORY.matches(it.name)
                }
                ?.forEach(::removeStaging)
            sweepStaleExports()
        }
    }

    private fun readStagedArchive(archiveId: String): ArchiveResult.Valid? {
        if (!ARCHIVE_ID.matches(archiveId)) return null
        val directory = stagingDirectory(archiveId)
        val index = try {
            JSONObject(File(directory, INDEX_PATH).readText())
        } catch (e: Exception) {
            Log.w(TAG, "Could not read inspected backup", e)
            return null
        }
        val listed = index.optJSONArray("entries") ?: return null
        val entries = linkedMapOf<String, StagedEntry>()
        for (position in 0 until listed.length()) {
            val item = listed.optJSONObject(position) ?: return null
            val path = item.optString("path")
            val fileName = item.optString("file")
            if (!safePath(path) || path == MANIFEST_PATH || !fileName.matches(ENTRY_FILE)) return null
            val displayName = item.opt("displayName") as? String
            if (
                (item.has("displayName") && displayName == null) ||
                (displayName != null &&
                    (!path.startsWith("fonts/") ||
                        com.chmouel.liseur.data.settings.fonts.FontNames.sanitize(displayName) != displayName))
            ) {
                return null
            }
            val file = File(directory, fileName)
            if (!file.isFile) return null
            entries[path] = StagedEntry(file, file.length(), "", displayName)
        }
        if (
            SETTINGS_PATH !in entries ||
            entries.keys.any {
                it !in setOf(
                    SETTINGS_PATH,
                    ANNOTATIONS_PATH,
                    POSITIONS_PATH,
                    COMPANION_PATH,
                    CONNECTIONS_PATH,
                    TRANSLATIONS_PATH,
                    SESSIONS_PATH,
                    BOOKS_PATH,
                    MD_POSITIONS_PATH,
                    METADATA_OVERRIDES_PATH,
                ) &&
                    !it.startsWith("fonts/") &&
                    !BOOK_ENTRY_PATH.matches(it) &&
                    !MD_BOOK_ENTRY_PATH.matches(it) &&
                    !METADATA_COVER_ENTRY_PATH.matches(it)
            }
        ) {
            return null
        }
        return ArchiveResult.Valid(directory, entries)
    }

    private suspend fun readArchive(
        source: Uri,
        onProgress: (SettingsBackupProgress) -> Unit,
    ): ArchiveResult {
        val staging = try {
            File(context.cacheDir, "$PROCESS_STAGING_PREFIX${UUID.randomUUID()}").also {
                if (!it.mkdirs()) throw IOException("Could not create staging directory")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Could not prepare backup staging", e)
            return ArchiveResult.Error(SettingsBackupFailure.STORAGE)
        }
        var keepStaging = false
        return try {
            val input = try {
                context.contentResolver.openInputStream(source)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Could not open settings backup", e)
                return ArchiveResult.Error(SettingsBackupFailure.FILE_ACCESS)
            } ?: return ArchiveResult.Error(SettingsBackupFailure.FILE_ACCESS)

            val buffered = input.buffered()
            val firstByte = try {
                buffered.mark(1)
                buffered.read().also { buffered.reset() }
            } catch (e: Exception) {
                buffered.close()
                throw e
            }
            if (firstByte != 'P'.code) {
                // Old annotation-only JSON backups use the same preview and restore flow.
                val annotationEntry = buffered.use {
                    stageEntry(it, File(staging, "entry-0"), MAX_ANNOTATIONS_BYTES)
                }
                val settingsFile = try {
                    File(staging, "entry-1").apply {
                        writeText(JSONObject().put("app", JSONObject()).put("reader", JSONObject()).toString())
                    }
                } catch (e: IOException) {
                    throw BackupFailureException(SettingsBackupFailure.STORAGE, e)
                }
                keepStaging = true
                return ArchiveResult.Valid(
                    staging,
                    mapOf(
                        ANNOTATIONS_PATH to annotationEntry,
                        SETTINGS_PATH to StagedEntry(settingsFile, settingsFile.length(), ""),
                    ),
                )
            }

            val entries = linkedMapOf<String, StagedEntry>()
            val hashedOnlyEntries = linkedMapOf<String, StagedEntry>()
            var totalBytes = 0L
            var readingDataBytes = 0L
            var bookBytes = 0L
            var totalReadProgressBytes = 0L
            var cachedBooksPlan: Pair<Map<String, List<BackedUpBookFile>>, Set<String>>? = null

            ZipInputStream(buffered).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    if (entries.size + hashedOnlyEntries.size >= MAX_ARCHIVE_ENTRIES) {
                        return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
                    }
                    val path = entry.name
                    val isBookEntry = path.startsWith("books/")
                    val isKnownNonBook = path in setOf(
                        MANIFEST_PATH,
                        SETTINGS_PATH,
                        ANNOTATIONS_PATH,
                        POSITIONS_PATH,
                        MD_POSITIONS_PATH,
                        COMPANION_PATH,
                        CONNECTIONS_PATH,
                        TRANSLATIONS_PATH,
                        SESSIONS_PATH,
                        BOOKS_PATH,
                        METADATA_OVERRIDES_PATH,
                    ) || path.startsWith("fonts/") || METADATA_COVER_ENTRY_PATH.matches(path)
                    if (
                        entry.isDirectory ||
                        !safePath(path) ||
                        (!isKnownNonBook && !BOOK_ENTRY_PATH.matches(path) && !MD_BOOK_ENTRY_PATH.matches(path)) ||
                        path in entries ||
                        path in hashedOnlyEntries
                    ) {
                        return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    }

                    if (isBookEntry) {
                        if (BOOKS_PATH !in entries) {
                            return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                        }
                        val (recordsBySha, missingShas) = cachedBooksPlan ?: run {
                            val decoded = decodeBooks(entries)
                            val plan = planRestoreBooks(decoded)
                            // A digest and a kind together name one entry: the
                            // same bytes can be an EPUB and a Markdown bundle.
                            val grouped = decoded.groupBy { "${it.sha256}|${it.kind.label}" }
                            val missing = plan.missing.mapTo(mutableSetOf()) { "${it.sha256}|${it.kind.label}" }
                            (grouped to missing).also { cachedBooksPlan = it }
                        }
                        val kind = if (MD_BOOK_ENTRY_PATH.matches(path)) BookFileKind.MARKDOWN else BookFileKind.EPUB
                        val sha = path.removePrefix("books/").substringBeforeLast('.')
                        val key = "$sha|${kind.label}"
                        val recordsForSha = recordsBySha[key]
                            ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                        val declaredSizes = recordsForSha.map { it.size }.distinct()
                        if (declaredSizes.size != 1) {
                            return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                        }
                        val declaredSize = declaredSizes.single()
                        val sizeLimit = minOf(bookLimits.maxBookBytes, bookLimits.maxBooksTotalBytes - bookBytes)
                        if (sizeLimit < 0 || declaredSize > sizeLimit) {
                            return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
                        }
                        if (key in missingShas) {
                            if (bookLimits.usableSpace(staging) - declaredSize < CACHE_HEADROOM_BYTES) {
                                return ArchiveResult.Error(SettingsBackupFailure.STORAGE)
                            }
                            // Read no further than the declared size, so a book understating
                            // its size cannot exhaust the headroom this check just saved.
                            val staged = try {
                                stageEntry(
                                    input = zip,
                                    file = File(staging, "entry-${entries.size}"),
                                    sizeLimit = declaredSize,
                                ) { delta ->
                                    totalReadProgressBytes += delta
                                    onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.READING, totalReadProgressBytes, null))
                                }
                            } catch (e: BackupFailureException) {
                                if (e.failure == SettingsBackupFailure.TOO_LARGE) {
                                    return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                                }
                                throw e
                            }
                            if (staged.size != declaredSize) {
                                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                            }
                            bookBytes += staged.size
                            entries[path] = staged
                        } else {
                            val hashed = try {
                                hashEntry(
                                    input = zip,
                                    sizeLimit = declaredSize,
                                ) { delta ->
                                    totalReadProgressBytes += delta
                                    onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.READING, totalReadProgressBytes, null))
                                }
                            } catch (e: BackupFailureException) {
                                if (e.failure == SettingsBackupFailure.TOO_LARGE) {
                                    return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                                }
                                throw e
                            }
                            if (hashed.size != declaredSize) {
                                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                            }
                            bookBytes += hashed.size
                            hashedOnlyEntries[path] = hashed
                        }
                    } else {
                        val sizeLimit = minOf(entryLimit(path), MAX_TOTAL_BYTES - totalBytes)
                        val staged = stageEntry(
                            input = zip,
                            file = File(staging, "entry-${entries.size}"),
                            sizeLimit = sizeLimit,
                        ) { delta ->
                            totalReadProgressBytes += delta
                            onProgress(SettingsBackupProgress(SettingsBackupProgress.Phase.READING, totalReadProgressBytes, null))
                        }
                        if (path == ANNOTATIONS_PATH || path == POSITIONS_PATH) {
                            readingDataBytes += staged.size
                            if (readingDataBytes > MAX_READING_DATA_BYTES) {
                                return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
                            }
                        }
                        totalBytes += staged.size
                        entries[path] = staged
                    }
                    zip.closeEntry()
                }
            }

            val allSeenEntries = entries + hashedOnlyEntries

            val manifestEntry = entries[MANIFEST_PATH]
                ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            val settingsEntry = entries[SETTINGS_PATH]
                ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            if (manifestEntry.size > MAX_MANIFEST_BYTES || settingsEntry.size > MAX_SETTINGS_BYTES) {
                return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
            }
            if (entries.keys.count { it.startsWith("fonts/") } > MAX_FONT_FILES) {
                return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
            }
            if (entries.keys.count { METADATA_COVER_ENTRY_PATH.matches(it) } > MAX_METADATA_COVER_FILES) {
                return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
            }
            val bookEntryPaths = allSeenEntries.keys.filter { it.startsWith("books/") }
            if (bookEntryPaths.size > bookLimits.maxBookFiles) {
                return ArchiveResult.Error(SettingsBackupFailure.TOO_LARGE)
            }

            val manifest = try {
                JSONObject(readStagedBytes(manifestEntry.file, MAX_MANIFEST_BYTES).toString(Charsets.UTF_8))
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupFailureException) {
                return ArchiveResult.Error(e.failure)
            } catch (e: Exception) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if (manifest.opt("application") != "liseur") {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if (manifest.opt("format") !in setOf(1, 2, 3, 4, 5, 6, 7, FORMAT)) {
                return ArchiveResult.Error(SettingsBackupFailure.UNSUPPORTED_VERSION)
            }
            val formatVersion = manifest.optInt("format")
            if ((formatVersion >= 2) != (ANNOTATIONS_PATH in entries)) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if ((formatVersion >= 3) != (POSITIONS_PATH in entries)) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if ((formatVersion >= 4) != (COMPANION_PATH in entries)) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if (formatVersion < 5 && CONNECTIONS_PATH in entries) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if (formatVersion < 6 && TRANSLATIONS_PATH in entries) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if (formatVersion < 7 && (SESSIONS_PATH in entries || BOOKS_PATH in entries || bookEntryPaths.isNotEmpty())) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            val markdownEntryPaths = bookEntryPaths.filter { MD_BOOK_ENTRY_PATH.matches(it) }
            if (formatVersion < 8 && (MD_POSITIONS_PATH in entries || markdownEntryPaths.isNotEmpty())) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if ((BOOKS_PATH in entries) != bookEntryPaths.isNotEmpty()) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            if (BOOKS_PATH in entries) {
                val decodedBooks = decodeBooks(entries)
                val expectedBookPaths = decodedBooks.mapTo(mutableSetOf()) { it.entryPath }
                if (expectedBookPaths.isEmpty() || expectedBookPaths != bookEntryPaths.toSet()) {
                    return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                }
                for (record in decodedBooks) {
                    val bookEntry = allSeenEntries[record.entryPath]
                        ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    if (record.size != bookEntry.size) {
                        return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    }
                }
            }

            val listed = manifest.optJSONArray("entries")
                ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            val expected = mutableMapOf<String, ExpectedEntry>()
            for (index in 0 until listed.length()) {
                val item = listed.optJSONObject(index)
                    ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                val path = item.opt("path") as? String
                    ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                val limit = entryLimit(path)
                val size = (item.opt("size") as? Number)?.toDouble()?.let { rawSize ->
                    if (
                        rawSize.isFinite() &&
                        rawSize % 1.0 == 0.0 &&
                        rawSize in 0.0..limit.toDouble()
                    ) {
                        rawSize.toLong()
                    } else {
                        -1L
                    }
                } ?: -1L
                val digest = item.opt("sha256") as? String
                    ?: return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                val displayName = item.opt("displayName") as? String
                if (
                    (item.has("displayName") && displayName == null) ||
                    (displayName != null &&
                        (!path.startsWith("fonts/") ||
                            com.chmouel.liseur.data.settings.fonts.FontNames.sanitize(displayName) != displayName))
                ) {
                    return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                }
                if (
                    !safePath(path) ||
                    path == MANIFEST_PATH ||
                    size !in 0..limit ||
                    !SHA256.matches(digest) ||
                    expected.put(path, ExpectedEntry(size, digest, displayName)) != null
                ) {
                    return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                }
            }
            if (expected.keys != allSeenEntries.keys - MANIFEST_PATH) {
                return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
            }
            expected.forEach { (path, check) ->
                val entry = allSeenEntries.getValue(path)
                if (entry.size != check.size || entry.sha256 != check.sha256) {
                    return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                }
                if (path.startsWith("fonts/")) {
                    val name = path.removePrefix("fonts/")
                    val digest = name.substringBefore('.')
                    val extension = name.substringAfter('.', "")
                    if (UserFont.fileNameFor(digest, extension) != name || digest != entry.sha256) {
                        return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    }
                }
                if (path.startsWith("books/")) {
                    val extension = when {
                        BOOK_ENTRY_PATH.matches(path) -> BookFileKind.EPUB.extension
                        MD_BOOK_ENTRY_PATH.matches(path) -> BookFileKind.MARKDOWN.extension
                        else -> return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    }
                    if (path.removePrefix("books/") != "${entry.sha256}.$extension") {
                        return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    }
                }
                if (path.startsWith("metadata_covers/")) {
                    val expectedName = "${entry.sha256}.jpg"
                    if (
                        !METADATA_COVER_ENTRY_PATH.matches(path) ||
                        path.removePrefix("metadata_covers/") != expectedName
                    ) {
                        return ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
                    }
                }
            }
            keepStaging = true
            ArchiveResult.Valid(
                staging,
                (entries - MANIFEST_PATH).mapValues { (path, entry) ->
                    entry.copy(displayName = expected.getValue(path).displayName)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupFailureException) {
            e.cause?.let { Log.w(TAG, "Could not stage settings backup", it) }
            ArchiveResult.Error(e.failure)
        } catch (e: Exception) {
            Log.w(TAG, "Settings backup is damaged or unreadable", e)
            ArchiveResult.Error(SettingsBackupFailure.INVALID_ARCHIVE)
        } finally {
            if (!keepStaging) removeStaging(staging)
        }
    }

    private suspend fun stageEntry(
        input: InputStream,
        file: File,
        sizeLimit: Long,
        onBytes: (Long) -> Unit = {},
    ): StagedEntry {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            file.outputStream().buffered().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = try {
                        input.read(buffer)
                    } catch (e: IOException) {
                        throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
                    }
                    if (count < 0) break
                    size += count
                    if (size > sizeLimit) throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                    try {
                        output.write(buffer, 0, count)
                    } catch (e: IOException) {
                        throw BackupFailureException(SettingsBackupFailure.STORAGE, e)
                    }
                    digest.update(buffer, 0, count)
                    onBytes(count.toLong())
                }
            }
        } catch (e: BackupFailureException) {
            throw e
        } catch (e: IOException) {
            throw BackupFailureException(SettingsBackupFailure.STORAGE, e)
        }
        return StagedEntry(file, size, digest.hexDigest())
    }

    private suspend fun hashEntry(
        input: InputStream,
        sizeLimit: Long,
        onBytes: (Long) -> Unit = {},
    ): StagedEntry {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = try {
                input.read(buffer)
            } catch (e: IOException) {
                throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
            }
            if (count < 0) break
            size += count
            if (size > sizeLimit) throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
            digest.update(buffer, 0, count)
            onBytes(count.toLong())
        }
        return StagedEntry(File(""), size, digest.hexDigest())
    }

    private fun decodeBooks(entries: Map<String, StagedEntry>): List<BackedUpBookFile> {
        val entry = entries[BOOKS_PATH] ?: return emptyList()
        val text = readStagedBytes(entry.file, MAX_BOOK_INDEX_BYTES).toString(Charsets.UTF_8)
        return try {
            decodeBookBackup(text)
        } catch (e: Exception) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }
    }

    private fun decodeSessions(entries: Map<String, StagedEntry>): List<BackedUpBookSessions> {
        val entry = entries[SESSIONS_PATH] ?: return emptyList()
        if (!entry.file.isFile || entry.file.length() > MAX_SESSIONS_BYTES) {
            throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
        }
        return try {
            entry.file.reader(Charsets.UTF_8).buffered().use(::decodeSessionBackup)
        } catch (e: Exception) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }
    }

    private fun decodeTranslations(entries: Map<String, StagedEntry>): List<BackedUpTranslation> {
        val entry = entries[TRANSLATIONS_PATH] ?: return emptyList()
        if (!entry.file.isFile || entry.file.length() > TranslationBackupRepository.MAX_BYTES) {
            throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
        }
        return try {
            entry.file.reader(Charsets.UTF_8).buffered().use(::decodeTranslationBackup)
        } catch (e: Exception) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }
    }

    /**
     * The restore plan for both kinds of book record.
     *
     * [BookBackupRepository.planRestore] only answers for EPUBs — a Markdown
     * record stands for a bundle its importer reads — so the Markdown side is
     * asked separately. With no repository to ask, every record is one this
     * device is missing: an unknown book is not a present one.
     */
    private suspend fun planRestoreBooks(bookFiles: List<BackedUpBookFile>): BookRestorePlan {
        val epubPlan = books?.planRestore(bookFiles)
            ?: BookRestorePlan(emptyMap(), bookFiles.filter { it.kind == BookFileKind.EPUB })
        val markdownPlan = markdown?.planRestore(bookFiles)
            ?: BookRestorePlan(emptyMap(), bookFiles.filter { it.kind == BookFileKind.MARKDOWN })
        return BookRestorePlan(epubPlan.matched + markdownPlan.matched, epubPlan.missing + markdownPlan.missing)
    }

    private fun decodeMdPositions(entries: Map<String, StagedEntry>): List<BackedUpMdPosition> {
        val entry = entries[MD_POSITIONS_PATH] ?: return emptyList()
        return try {
            decodeMdPositionBackup(readStagedBytes(entry.file, MAX_MD_POSITIONS_BYTES).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }
    }

    private fun decodeCompanion(entries: Map<String, StagedEntry>): CompanionBackupContents {
        val entry = entries[COMPANION_PATH] ?: return CompanionBackupContents()
        val text = readStagedBytes(entry.file, MAX_COMPANION_BYTES).toString(Charsets.UTF_8)
        return try {
            decodeCompanionBackup(text)
        } catch (e: Exception) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }
    }

    private fun decodePositions(entries: Map<String, StagedEntry>): List<BackedUpReadingPosition> {
        val entry = entries[POSITIONS_PATH] ?: return emptyList()
        return try {
            decodeReadingPositionBackup(readStagedBytes(entry.file, MAX_POSITIONS_BYTES).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }
    }

    private fun decodeAnnotations(entries: Map<String, StagedEntry>): BackupContents.Readable {
        val entry = entries[ANNOTATIONS_PATH] ?: return BackupContents.Readable(emptyList())
        val text = readStagedBytes(entry.file, MAX_ANNOTATIONS_BYTES).toString(Charsets.UTF_8)
        return when (val contents = decodeAnnotationBackup(text)) {
            is BackupContents.Readable -> contents
            is BackupContents.Unreadable -> throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE)
        }
    }

    private fun decodeSettings(file: File): JSONObject =
        try {
            JSONObject(readStagedBytes(file, MAX_SETTINGS_BYTES).toString(Charsets.UTF_8))
        } catch (e: JSONException) {
            throw BackupFailureException(SettingsBackupFailure.INVALID_ARCHIVE, e)
        }

    private fun readStagedBytes(file: File, limit: Long): ByteArray {
        if (!file.isFile || file.length() > limit) {
            throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
        }
        return try {
            file.readBytes()
        } catch (e: IOException) {
            throw BackupFailureException(SettingsBackupFailure.STORAGE, e)
        }
    }

    private fun validateSettings(settings: JSONObject) {
        if (settings.has(MAIN_LIBRARY_KEY)) {
            requireNotNull(settings.optJSONObject(MAIN_LIBRARY_KEY)?.let(AccountBackup::decodeListedMain))
        }
        if (settings.has(CATALOGS_KEY)) requireNotNull(settings.optJSONArray(CATALOGS_KEY))
        val app = settings.optJSONObject("app")
            ?: throw IllegalArgumentException("Missing app settings")
        val reader = settings.optJSONObject("reader")
            ?: throw IllegalArgumentException("Missing reader settings")
        app.validateBackupJson(APP_BACKUP_TYPES)
        reader.validateBackupJson(READER_BACKUP_TYPES)
        ServerSettings.validateBackup(app)
        if (app.has("library_filters")) {
            val filters = app.getString("library_filters")
            if (LibraryFilters(options = LibraryFilters.parse(filters)).serialise() != filters) {
                throw IllegalArgumentException("Invalid library filters")
            }
        }
        if (app.has("dictionary_base_url")) {
            val baseUrl = app.getString("dictionary_base_url")
            if (DictionaryUrl.normalise(baseUrl) != baseUrl) {
                throw IllegalArgumentException("Invalid dictionary base URL")
            }
        }
        validateIds(app, mapOf(
            "theme_mode" to setOf("system", "light", "dark"),
            "volume_keys_mode" to VolumeKeyMode.entries.map { it.id }.toSet(),
            "tap_zones" to TapZones.entries.map { it.id }.toSet(),
            "edge_brightness" to com.chmouel.liseur.data.settings.EdgeBrightness.entries.map { it.id }.toSet(),
            "reader_orientation" to com.chmouel.liseur.data.settings.ReaderOrientation.entries.map { it.id }.toSet(),
            "library_sort" to setOf("recent", "title", "author", "added", "series"),
            "eink_mode" to setOf("auto", "on", "off"),
            "definition_target" to setOf("built_in", "external_app"),
            "upload_policy" to setOf("ask", "always", "never"),
            "stats_range" to com.chmouel.liseur.domain.StatsRange.entries.map { it.id }.toSet(),
            "highlight_tint_default" to HighlightTint.entries.map { it.name }.toSet(),
        ))
        if (app.has("tap_side_width") && app.getInt("tap_side_width") !in TapSideWidth.STOPS) {
            throw IllegalArgumentException("Unsupported setting value: tap_side_width")
        }
        if (app.has("highlight_tints_offered")) {
            val allowedTints = HighlightTint.entries.map { it.name }.toSet()
            val offered = app.getJSONArray("highlight_tints_offered")
            for (index in 0 until offered.length()) {
                if (offered.getString(index) !in allowedTints) {
                    throw IllegalArgumentException("Invalid offered highlight tint")
                }
            }
        }
        validateIds(reader, mapOf(
            "font" to com.chmouel.liseur.data.settings.ReaderFont.entries.map { it.id }.toSet(),
            "light_theme" to com.chmouel.liseur.data.settings.ReaderTheme.Preset.lightPresets.map { it.id }.toSet(),
            "dark_theme" to com.chmouel.liseur.data.settings.ReaderTheme.Preset.darkPresets.map { it.id }.toSet(),
            "page_turn_style" to com.chmouel.liseur.data.settings.PageTurnStyle.entries.map { it.id }.toSet(),
            "footer_mode" to com.chmouel.liseur.data.settings.FooterMode.entries.map { it.id }.toSet(),
            "footer_left" to com.chmouel.liseur.data.settings.FooterField.entries.map { it.id }.toSet(),
            "footer_right" to com.chmouel.liseur.data.settings.FooterField.entries.map { it.id }.toSet(),
            "column_mode" to com.chmouel.liseur.data.settings.ColumnMode.entries.map { it.id }.toSet(),
            "text_align" to com.chmouel.liseur.data.settings.ReaderTextAlign.entries.map { it.id }.toSet(),
            "font_weight" to com.chmouel.liseur.data.settings.ReaderFontWeight.entries.map { it.id }.toSet(),
        ))
        if (reader.has("theme")) {
            val theme = reader.getString("theme")
            if (com.chmouel.liseur.data.settings.ReaderThemeChoice.fromId(theme).id != theme) {
                throw IllegalArgumentException("Unsupported setting value: theme")
            }
        }
        if (
            reader.has("custom_theme") &&
            com.chmouel.liseur.data.settings.ReaderTheme.Custom.parsePair(reader.getString("custom_theme")) == null
        ) {
            throw IllegalArgumentException("Unsupported setting value: custom_theme")
        }
        if (reader.has("custom_accent")) {
            val rawAccent = reader.getString("custom_accent")
            val parsed = com.chmouel.liseur.data.settings.parseHexColor(rawAccent)
            val canonical = parsed?.let { com.chmouel.liseur.data.settings.formatHex(it).removePrefix("#") }
            if (canonical == null || canonical != rawAccent) {
                throw IllegalArgumentException("Unsupported setting value: custom_accent")
            }
        }
        for (key in listOf("dark_brightness", "night_brightness")) {
            if (reader.has(key) && !BrightnessOverride.isValidStoredBrightness(reader.getString(key))) {
                throw IllegalArgumentException("Unsupported setting value: $key")
            }
        }
        validateReaderNumbers(reader)
    }

    private fun canonicalizeBackupSettings(settings: JSONObject) {
        val sections = listOf("app", "reader")
        sections.forEach { section ->
            val values = settings.getJSONObject(section)
            values.keys().asSequence().toList().forEach { key ->
                val app = if (section == "app") JSONObject().put(key, values.get(key)) else JSONObject()
                val reader = if (section == "reader") JSONObject().put(key, values.get(key)) else JSONObject()
                try {
                    validateSettings(JSONObject().put("app", app).put("reader", reader))
                } catch (e: IllegalArgumentException) {
                    values.remove(key)
                    Log.w(TAG, "Skipping invalid stored backup setting: $section.$key")
                }
            }
        }
        validateSettings(settings)
    }

    private fun countKnownSettings(settings: JSONObject): Int {
        fun JSONObject.countKeys(known: Map<String, BackupValueType>): Int {
            val keys = keys()
            var count = 0
            while (keys.hasNext()) {
                if (keys.next() in known) count++
            }
            return count
        }

        return settings.getJSONObject("app").countKeys(APP_BACKUP_TYPES) +
            settings.getJSONObject("reader").countKeys(READER_BACKUP_TYPES)
    }

    private fun validateReaderNumbers(reader: JSONObject) {
        validateRange(reader, "font_size", TypographyRange.FONT_SIZE)
        validateRange(reader, "line_height", TypographyRange.LINE_HEIGHT)
        validateRange(reader, "page_margins", TypographyRange.PAGE_MARGINS)
        validateRange(reader, "top_margin", TypographyRange.VERTICAL_MARGINS)
        validateRange(reader, "bottom_margin", TypographyRange.VERTICAL_MARGINS)
        validateRange(reader, "letter_spacing", TypographyRange.LETTER_SPACING)
        validateRange(reader, "word_spacing", TypographyRange.WORD_SPACING)
        validateRange(reader, "paragraph_spacing", TypographyRange.PARAGRAPH_SPACING)

        if (reader.has("brightness")) {
            val brightness = reader.getDouble("brightness")
            if (brightness !in 0.0..1.0) throw IllegalArgumentException("Invalid brightness")
        }
        if (reader.has("auto_scroll_speed")) {
            val speed = reader.getDouble("auto_scroll_speed")
            if (
                speed !in AutoScrollPreference.MIN_STEP.toDouble()..AutoScrollPreference.MAX_STEP.toDouble() ||
                abs(speed - speed.roundToInt()) > NUMBER_EPSILON
            ) {
                throw IllegalArgumentException("Invalid auto-scroll speed")
            }
        }
        for (key in listOf("night_start_minutes", "night_end_minutes")) {
            if (reader.has(key)) {
                val minutes = reader.getDouble(key)
                if (minutes !in 0.0..1439.0 || abs(minutes - minutes.roundToInt()) > NUMBER_EPSILON) {
                    throw IllegalArgumentException("Invalid $key")
                }
            }
        }
    }

    private fun validateRange(json: JSONObject, key: String, range: TypographyRange) {
        if (!json.has(key)) return
        val value = json.getDouble(key)
        val sanitized = range.sanitize(value)
        if (sanitized == null || abs(sanitized - value) > NUMBER_EPSILON) {
            throw IllegalArgumentException("Invalid numeric setting: $key")
        }
    }

    private fun validateIds(json: JSONObject, allowed: Map<String, Set<String>>) {
        allowed.forEach { (key, values) ->
            val value = json.optString(key)
            val validImportedFont = key == "font" && UserFont.digestOf(value) != null
            val validCustomTheme =
                key == "theme" && com.chmouel.liseur.data.settings.ReaderTheme.Custom.fromId(value) != null
            if (json.has(key) && value !in values && !validImportedFont && !validCustomTheme) {
                throw IllegalArgumentException("Unsupported setting value: $key")
            }
        }
    }

    private suspend fun hashFile(path: String, file: File): EntryMetadata {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                if (size > entryLimit(path)) throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                digest.update(buffer, 0, count)
            }
        }
        return EntryMetadata(path, size, digest.hexDigest())
    }

    private suspend fun writeFileEntry(
        zip: ZipOutputStream,
        path: String,
        file: File,
    ): EntryMetadata {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        zip.putNextEntry(ZipEntry(path))
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                if (size > entryLimit(path)) throw BackupFailureException(SettingsBackupFailure.TOO_LARGE)
                zip.write(buffer, 0, count)
                digest.update(buffer, 0, count)
            }
        }
        zip.closeEntry()
        return EntryMetadata(path, size, digest.hexDigest())
    }

    private fun removeStaging(directory: File) {
        if (directory.exists() && !directory.deleteRecursively()) {
            Log.w(TAG, "Could not remove temporary backup data")
        }
    }

    private fun stagingDirectory(archiveId: String): File =
        File(context.cacheDir, "$PROCESS_STAGING_PREFIX$archiveId")

    /** Deletes cache files a killed process left behind, never one a live picker still waits on. */
    private fun sweepStaleExports() {
        val cutoff = System.currentTimeMillis() - STALE_EXPORT_AGE_MS
        context.cacheDir.listFiles()
            ?.filter { it.isFile && EXPORT_TEMP_FILE.matches(it.name) && it.lastModified() < cutoff }
            ?.forEach { file ->
                if (!file.delete()) Log.w(TAG, "Could not remove a stale export staging file")
            }
    }

    private fun sweepStaleStaging() {
        val currentPrefix = PROCESS_STAGING_PREFIX
        context.cacheDir.listFiles()
            ?.filter {
                it.isDirectory && it.name.startsWith(STAGING_PREFIX) &&
                    !it.name.startsWith(currentPrefix)
            }
            ?.forEach(::removeStaging)
    }

    private fun MessageDigest.hexDigest(): String =
        digest().joinToString("") { "%02x".format(it) }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun writeEntry(zip: ZipOutputStream, path: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun entryLimit(path: String): Long = when {
        path.startsWith("books/") -> bookLimits.maxBookBytes
        path.startsWith("metadata_covers/") -> BookMetadataOverrideBackupRepository.MAX_COVER_BYTES
        path == MANIFEST_PATH -> MAX_MANIFEST_BYTES
        path == SETTINGS_PATH -> MAX_SETTINGS_BYTES
        path == ANNOTATIONS_PATH -> MAX_ANNOTATIONS_BYTES
        path == POSITIONS_PATH -> MAX_POSITIONS_BYTES
        path == COMPANION_PATH -> MAX_COMPANION_BYTES
        path == CONNECTIONS_PATH -> BackupEncryption.MAX_BYTES
        path == METADATA_OVERRIDES_PATH -> BookMetadataOverrideBackupRepository.MAX_JSON_BYTES
        path == SESSIONS_PATH -> MAX_SESSIONS_BYTES
        path == MD_POSITIONS_PATH -> MAX_MD_POSITIONS_BYTES
        path == BOOKS_PATH -> MAX_BOOK_INDEX_BYTES
        path == TRANSLATIONS_PATH -> TranslationBackupRepository.MAX_BYTES
        else -> MAX_ENTRY_BYTES
    }

    private data class EntryMetadata(val path: String, val size: Long, val sha256: String)
    private data class ExpectedEntry(val size: Long, val sha256: String, val displayName: String?)
    private data class StagedEntry(
        val file: File,
        val size: Long,
        val sha256: String,
        val displayName: String? = null,
    )

    private sealed interface ArchiveResult {
        data class Valid(
            val stagingDirectory: File,
            val entries: Map<String, StagedEntry>,
        ) : ArchiveResult

        data class Error(val failure: SettingsBackupFailure) : ArchiveResult
    }

    private class BackupFailureException(
        val failure: SettingsBackupFailure,
        cause: Throwable? = null,
    ) : Exception(cause)

    companion object {
        private const val TAG = "SettingsBackup"
        private const val STAGING_PREFIX = "settings-backup-"
        private val PROCESS_STAGING_ID = UUID.randomUUID().toString()
        private val PROCESS_STAGING_PREFIX = "$STAGING_PREFIX$PROCESS_STAGING_ID-"
        private val STAGING_DIRECTORY =
            Regex("${Regex.escape(PROCESS_STAGING_PREFIX)}[0-9a-f-]{36}")
        private const val INDEX_PATH = "inspection.json"
        private val ARCHIVE_ID = Regex("[0-9a-f-]{36}")
        private val ENTRY_FILE = Regex("entry-[0-9]+")
        internal const val FORMAT = 8
        private const val MANIFEST_PATH = "manifest.json"
        private const val SETTINGS_PATH = "settings.json"
        private const val ANNOTATIONS_PATH = "annotations.json"
        private const val POSITIONS_PATH = "positions.json"
        private const val CONNECTIONS_PATH = "connections.enc.json"
        private const val COMPANION_PATH = "companion.json"
        private const val TRANSLATIONS_PATH = "translations.json"
        private const val SESSIONS_PATH = "sessions.json"
        private const val BOOKS_PATH = "books.json"
        /** Markdown places; see `BackedUpMdPosition`. Absent from every archive before format 8. */
        /**
         * The shelf's catalogs inside `settings.json`, without their secrets.
         *
         * A top-level key rather than an archive entry of its own: the entry
         * list is versioned, so a new file would make every older build refuse
         * the archive, while an unknown key of `settings.json` is ignored by
         * every build — this one restores the list, an older one simply does
         * without it.
         */
        private const val CATALOGS_KEY = "catalogs"
        private const val MAIN_LIBRARY_KEY = "mainLibrary"
        private const val MD_POSITIONS_PATH = "md_positions.json"
        private const val METADATA_OVERRIDES_PATH = "metadata_overrides.json"
        private val METADATA_COVER_ENTRY_PATH = Regex("metadata_covers/[0-9a-f]{64}\\.jpg")
        // JSON trees expand well beyond their file size during inspection and restore.
        private const val MAX_READING_DATA_BYTES = 4L * 1024 * 1024
        private const val MAX_POSITIONS_BYTES = MAX_READING_DATA_BYTES
        private const val MAX_MD_POSITIONS_BYTES = MAX_READING_DATA_BYTES
        private const val MAX_ANNOTATIONS_BYTES = MAX_READING_DATA_BYTES
        private const val MAX_COMPANION_BYTES = 16L * 1024 * 1024
        internal const val MAX_SESSIONS_BYTES = 16L * 1024 * 1024
        internal const val MAX_BOOK_INDEX_BYTES = 2L * 1024 * 1024
        internal const val MAX_BOOK_BYTES = 512L * 1024 * 1024
        internal const val MAX_BOOK_FILES = 2_000
        internal const val MAX_BOOKS_TOTAL_BYTES = 3L * 1024 * 1024 * 1024
        internal const val CACHE_HEADROOM_BYTES = 128L * 1024 * 1024
        private const val MAX_SETTINGS_BYTES = 1024L * 1024
        private const val MAX_MANIFEST_BYTES = 1024L * 1024
        private const val MAX_FONT_FILES = UserFontRepository.MAX_FONTS
        private const val MAX_ENTRY_BYTES = UserFontRepository.MAX_BYTES
        private const val MAX_METADATA_COVER_FILES = 2_048
        internal const val MAX_ARCHIVE_ENTRIES = MAX_FONT_FILES + MAX_METADATA_COVER_FILES + 11 + MAX_BOOK_FILES
        internal const val MAX_TOTAL_BYTES =
            MAX_FONT_FILES * MAX_ENTRY_BYTES +
                MAX_SETTINGS_BYTES +
                MAX_MANIFEST_BYTES +
                MAX_ANNOTATIONS_BYTES +
                MAX_POSITIONS_BYTES +
                MAX_MD_POSITIONS_BYTES +
                MAX_COMPANION_BYTES +
                BackupEncryption.MAX_BYTES +
                TranslationBackupRepository.MAX_BYTES +
                MAX_SESSIONS_BYTES +
                MAX_BOOK_INDEX_BYTES
        private const val BUFFER_SIZE = 32 * 1024
        // A picker left open in another window or during doze can stay unanswered for
        // hours, so only a day-old staging file counts as one no live picker waits on.
        private const val STALE_EXPORT_AGE_MS = 24L * 60 * 60 * 1000
        private val EXPORT_TEMP_FILE =
            Regex("(settings|annotations|positions|md-positions|companion|translations|sessions|books)-export-[0-9]+\\.[a-z]+")
        private val PREPARED_EXPORT_FILE = Regex("settings-export-[0-9]+\\.zip")
        private const val NUMBER_EPSILON = 0.000001
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val BOOK_ENTRY_PATH = Regex("books/[0-9a-f]{64}\\.epub")
        /** A Markdown book's bundle: the archive the reader's importer reads back. */
        private val MD_BOOK_ENTRY_PATH = Regex("books/[0-9a-f]{64}\\.mdz")

        private fun safePath(path: String) = path.isNotBlank() && !path.startsWith('/') &&
            '\\' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}


/** Whether a backup account carries a liseur-sync account without a device token to sign in with. */
private fun needsLiseurSyncPairing(account: JSONObject?): Boolean =
    account?.optString("kind") == ServerKind.LISEUR_SYNC.name &&
        (account.opt("liseurToken") as? String).isNullOrEmpty()
