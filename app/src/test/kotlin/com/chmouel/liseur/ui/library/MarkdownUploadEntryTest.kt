package com.chmouel.liseur.ui.library

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.RemoteServerDao
import com.chmouel.liseur.data.liseursync.LiseurSyncUploadClient
import com.chmouel.liseur.data.remote.BookUploader
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteRouter
import com.chmouel.liseur.data.remote.RemoteUploadTarget
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.remote.ServerUploadResult
import com.chmouel.liseur.data.settings.UploadPolicy
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Markdown shelf record goes up as a gitbook bundle, not as an EPUB.
 *
 * Only liseur-sync validates one. Offering the action against a server
 * that takes EPUBs sends bytes it refuses, and a refusal is recorded
 * against the book, so the book then stops being volunteered anywhere —
 * the reader loses the feature by having accepted it once.
 */
class MarkdownUploadEntryTest {

    @Test
    fun `a Markdown book is offered where the server reads a bundle`() {
        assertTrue(canUploadBook(markdown(), canUploadEpub = true, canUploadBundle = true, uploading = false, uploadHeld = false))
    }

    /** liseur-sync reads a bundle; calibre-web and Komga do not. */
    @Test
    fun `a Markdown book is not offered to a server that takes EPUBs`() {
        assertFalse(canUploadBook(markdown(), canUploadEpub = true, canUploadBundle = false, uploading = false, uploadHeld = false))
        assertFalse(canUploadBook(markdown(), canUploadEpub = false, canUploadBundle = false, uploading = false, uploadHeld = false))
    }

    /** An EPUB book is unaffected: the bundle answer is not its question. */
    @Test
    fun `an EPUB book still follows the EPUB answer`() {
        assertTrue(canUploadBook(epub(), canUploadEpub = true, canUploadBundle = false, uploading = false, uploadHeld = false))
        assertFalse(canUploadBook(epub(), canUploadEpub = false, canUploadBundle = true, uploading = false, uploadHeld = false))
    }

    @Test
    fun `a book already on its way is not offered twice`() {
        assertFalse(canUploadBook(markdown(), canUploadEpub = true, canUploadBundle = true, uploading = true, uploadHeld = false))
        assertFalse(canUploadBook(markdown(), canUploadEpub = true, canUploadBundle = true, uploading = false, uploadHeld = true))
    }

    /** A book the server already has is not ours to send. */
    @Test
    fun `a linked book is not offered`() {
        val linked = markdown().copy(remoteUuid = "42")
        assertFalse(canUploadBook(linked, canUploadEpub = true, canUploadBundle = true, uploading = false, uploadHeld = false))
    }

    /**
     * The same answer decides what is volunteered on the way in, under
     * both policies — otherwise a destination that would refuse the book
     * is asked about it anyway, and says no in the worst possible way.
     */
    @Test
    fun `a Markdown book is not volunteered to a destination that would refuse it`() {
        for (policy in listOf(UploadPolicy.ASK, UploadPolicy.ALWAYS)) {
            assertEquals(
                UploadDecision.NOTHING,
                uploadOnOpen(
                    markdown(),
                    policy,
                    canUpload = true,
                    alreadyAnswered = false,
                    bundlesAccepted = false,
                ),
            )
        }
        assertEquals(
            UploadDecision.SEND,
            uploadOnOpen(
                markdown(),
                UploadPolicy.ALWAYS,
                canUpload = true,
                alreadyAnswered = false,
                bundlesAccepted = true,
            ),
        )
    }

    @Test
    fun `the shelf offer filters a Markdown book the same way`() {
        val books = listOf(epub(), markdown())
        assertEquals(
            listOf(epub().url),
            books.awaitingUpload(canUpload = true, bundlesAccepted = false).map { it.url },
        )
        assertEquals(
            books.map { it.url },
            books.awaitingUpload(canUpload = true, bundlesAccepted = true).map { it.url },
        )
        assertEquals(
            listOf(epub().url),
            booksToSendUp(books, UploadPolicy.ALWAYS, true, bundlesAccepted = false).map { it.url },
        )
    }

    /** B-1: the three pure cases of the capability question. */
    @Test
    fun `canUploadBundlesTo answers from the uploader capability, not the kind`() {
        val liseur = server(ServerKind.LISEUR_SYNC, canUpload = true)
        assertTrue(
            canUploadBundlesTo(liseur, router(ServerKind.LISEUR_SYNC to uploader(acceptsBundles = true))),
        )
        assertFalse(
            canUploadBundlesTo(
                server(ServerKind.CALIBRE, canUpload = true),
                router(ServerKind.CALIBRE to uploader(acceptsBundles = false)),
            ),
        )
        assertFalse(canUploadBundlesTo(liseur, router()))
    }

    /** B-2: the action state's canUpload follows the same three answers. */
    @Test
    fun `a Markdown book's action state follows the three bundle answers and never shares a file`() {
        val cases = listOf(
            server(ServerKind.LISEUR_SYNC, canUpload = true) to
                router(ServerKind.LISEUR_SYNC to uploader(acceptsBundles = true)),
            server(ServerKind.CALIBRE, canUpload = true) to
                router(ServerKind.CALIBRE to uploader(acceptsBundles = false)),
            server(ServerKind.LISEUR_SYNC, canUpload = true) to router(),
        )
        val answers = cases.map { (server, router) ->
            bookActionUploadState(
                book = markdown(),
                canUploadEpub = canUploadTo(server, router),
                canUploadBundle = canUploadBundlesTo(server, router),
                uploading = false,
                uploadHeld = false,
            ).canUpload
        }
        assertEquals(listOf(true, false, false), answers)
        cases.forEach { (server, router) ->
            assertFalse(
                bookActionUploadState(
                    book = markdown(),
                    canUploadEpub = canUploadTo(server, router),
                    canUploadBundle = canUploadBundlesTo(server, router),
                    uploading = false,
                    uploadHeld = false,
                ).hasShareableFile,
            )
        }
    }

    /** B-1's capability bit: opt-in, and only liseur-sync opts in. */
    @Test
    fun `acceptsBundles is false by default and liseur-sync sets it true`() {
        assertFalse(BundleBlindUploader().acceptsBundles)
        assertTrue(LiseurSyncUploadClient().acceptsBundles)
    }

    private fun epub() = Book(
        url = "file:///sd/a.epub",
        title = "A Book",
        author = null,
        coverPath = null,
        source = null,
        addedAt = 0,
        lastOpenedAt = null,
        sizeBytes = 1_000,
    )

    private fun markdown() = Book(
        url = "md:7",
        title = "A Markdown Book",
        author = null,
        coverPath = null,
        source = "github",
        addedAt = 0,
        lastOpenedAt = null,
        sizeBytes = 1_000,
    )

    private fun server(kind: ServerKind, canUpload: Boolean = true) = RemoteServer(
        kind = kind,
        baseUrl = "https://example.invalid",
        username = null,
        passwordCipher = null,
        apiKeyCipher = null,
        accountId = null,
        userId = null,
        koboTokenCipher = null,
        canDownload = true,
        canUpload = canUpload,
        addedAt = 0,
        catalogSyncedAt = null,
        positionSyncedAt = null,
        syncToken = null,
    )

    private fun router(vararg uploaders: Pair<ServerKind, BookUploader>): RemoteRouter {
        val dao = Proxy.newProxyInstance(
            RemoteServerDao::class.java.classLoader, arrayOf(RemoteServerDao::class.java),
        ) { _, _, _ -> error("not asked") } as RemoteServerDao
        return RemoteRouter(
            serverDao = dao,
            catalogs = emptyMap(),
            files = emptyMap(),
            positions = emptyMap(),
            uploaders = uploaders.toMap(),
        )
    }

    private fun uploader(acceptsBundles: Boolean) = FakeUploader(acceptsBundles)

    private class FakeUploader(override val acceptsBundles: Boolean) : BookUploader {
        override suspend fun targets(
            baseUrl: String,
            credentials: RemoteCredentials,
        ): List<RemoteUploadTarget> = emptyList()

        override suspend fun upload(
            baseUrl: String,
            credentials: RemoteCredentials,
            folderId: String,
            file: File,
            filename: String,
            bookUrl: String,
            sha256: String,
            accountKey: String,
        ): ServerUploadResult = ServerUploadResult.Failed("not used")
    }

    /** A BookUploader that does not override acceptsBundles: the interface default. */
    private class BundleBlindUploader : BookUploader {
        override suspend fun targets(
            baseUrl: String,
            credentials: RemoteCredentials,
        ): List<RemoteUploadTarget> = emptyList()

        override suspend fun upload(
            baseUrl: String,
            credentials: RemoteCredentials,
            folderId: String,
            file: File,
            filename: String,
            bookUrl: String,
            sha256: String,
            accountKey: String,
        ): ServerUploadResult = ServerUploadResult.Failed("not used")
    }
}
