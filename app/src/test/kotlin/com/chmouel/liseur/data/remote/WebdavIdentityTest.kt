package com.chmouel.liseur.data.remote

import com.chmouel.liseur.data.db.RemoteServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * What makes two WebDAV connections the same account.
 *
 * The share is not the account. A NAS that publishes two logins — one
 * for the household, one for the children — shows different books to
 * each, so the two are separate shelves with separate downloads, and
 * keying either on the address alone would have the second save land on
 * top of the first and take its books with it.
 */
class WebdavIdentityTest {

    private fun share(username: String, id: Long = 2L, path: String? = "https://nas.local:5005/dav") = RemoteServer(
        id = id,
        kind = ServerKind.WEBDAV,
        baseUrl = "https://nas.local:5005/dav",
        catalogUrl = path,
        username = username,
        passwordCipher = null,
        apiKeyCipher = null,
        accountId = null,
        userId = null,
        koboTokenCipher = null,
        canDownload = true,
        addedAt = id,
        catalogSyncedAt = null,
        positionSyncedAt = null,
        syncToken = null,
    )

    @Test
    fun `one address with two logins is two accounts`() {
        val alice = share("alice", id = 2L)
        val bob = share("bob", id = 3L)

        assertNotEquals(alice.accountKey, bob.accountKey)
        assertEquals(setOf(2L), sameAccount(alice, listOf(alice, bob)))
        assertEquals(setOf(3L), sameAccount(bob, listOf(alice, bob)))
    }

    @Test
    fun `one login to two start folders is one account`() {
        // Where the shelf begins is the reader's choice, not a different
        // person: moving it must keep every book already downloaded.
        val books = share("alice", id = 2L, path = "https://nas.local:5005/dav/电子书")
        val comics = share("alice", id = 3L, path = "https://nas.local:5005/dav/漫画")

        assertEquals(books.accountKey, comics.accountKey)
    }

    @Test
    fun `covers taken from one login are not the other login's`() {
        // Same row id and same stamp, so the login in the account key is
        // the only thing that can make these two scopes differ.
        val alice = share("alice", id = 2L)
        val bob = share("bob", id = 2L)
        assertEquals(alice.id, bob.id)
        assertEquals(alice.addedAt, bob.addedAt)
        assertNotEquals(browseCoverScope(alice), browseCoverScope(bob))
    }
}
