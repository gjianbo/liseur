package com.chmouel.liseur.data.remote

import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.RemoteServer
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class AccountBackupTest {
    @Test
    fun `transferable credentials survive restore without sync metadata`() {
        fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CredentialCipher.keyForTesting = key()
        try {
            val source = RemoteServer(kind = ServerKind.CALIBRE, baseUrl = "https://books.example",
                username = "reader", passwordCipher = RemoteServer.seal(""),
                apiKeyCipher = RemoteServer.seal("api-key"), accountId = "account", userId = 3,
                koboTokenCipher = RemoteServer.seal("kobo-token"), canDownload = true,
                addedAt = 10, catalogSyncedAt = 20, positionSyncedAt = 30, syncToken = "cursor",
                liseurTokenCipher = RemoteServer.seal("device-token"), liseurAccountId = "user",
                orbitAccessCipher = RemoteServer.seal("access-token"), orbitRefreshCipher = RemoteServer.seal("refresh-token"),
                orbitAccessExpires = 10000, orbitSessionId = 4, syncCursorSeq = 999, annotationCursorSeq = 888)
            val backups = ServerKind.entries.associateWith { AccountBackup.encode(source.copy(kind = it)) }
            CredentialCipher.keyForTesting = key()
            val expected = mapOf(
                ServerKind.CALIBRE to RemoteCredentials.Basic("reader", ""),
                ServerKind.KOMGA to RemoteCredentials.ApiKey("api-key"),
                ServerKind.LISEUR_SYNC to RemoteCredentials.Bearer("device-token"),
                ServerKind.BOOKORBIT to RemoteCredentials.Bearer("access-token"),
                ServerKind.CUSTOM to RemoteCredentials.Basic("reader", ""),
                ServerKind.WEBDAV to RemoteCredentials.Basic("reader", ""),
            )
            backups.forEach { (kind, json) ->
                assertFalse(json.toString().contains("cursor"))
                val restored = AccountBackup.decode(json, CredentialCipher::encrypt)
                assertEquals(expected.getValue(kind), restored.credentials)
                assertEquals("kobo-token", restored.koboToken)
                assertEquals("refresh-token", CredentialCipher.decrypt(restored.orbitRefreshCipher!!))
                assertNotEquals(source.passwordCipher, restored.passwordCipher)
                assertEquals(0L, restored.syncCursorSeq)
                assertEquals(0L, restored.annotationCursorSeq)
            }
        } finally { CredentialCipher.keyForTesting = null }
    }

    @Test
    fun `a liseur sync backup carries the token and the device it was minted for`() {
        fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CredentialCipher.keyForTesting = key()
        try {
            val source = RemoteServer(
                kind = ServerKind.LISEUR_SYNC,
                baseUrl = "https://books.example",
                username = "reader",
                passwordCipher = null,
                apiKeyCipher = null,
                accountId = "source-device",
                userId = null,
                koboTokenCipher = null,
                canDownload = true,
                addedAt = 10,
                catalogSyncedAt = null,
                positionSyncedAt = null,
                syncToken = null,
                liseurTokenCipher = RemoteServer.seal("device-token"),
                liseurAccountId = "stable-user",
            )
            val backup = AccountBackup.encode(source)
            // Both halves, because a token whose device id was left behind
            // signs in as a phone the server has never seen.
            assertEquals("source-device", backup.getString("accountId"))
            assertEquals("device-token", backup.getString("liseurToken"))

            CredentialCipher.keyForTesting = key()
            val restored = AccountBackup.decode(backup, CredentialCipher::encrypt)

            assertEquals("source-device", restored.accountId)
            assertEquals(RemoteCredentials.Bearer("device-token"), restored.credentials)
            assertEquals("stable-user", restored.liseurAccountId)
            assertFalse(restored.needsLiseurSyncPairing)
        } finally { CredentialCipher.keyForTesting = null }
    }

    @Test
    fun `a liseur sync token without a device id still restores`() {
        fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CredentialCipher.keyForTesting = key()
        try {
            // A server that never reported a device id still accepts the
            // token; the archive must not become unreadable over a field the
            // token does not depend on.
            val backup = AccountBackup.encode(
                RemoteServer(
                    kind = ServerKind.LISEUR_SYNC,
                    baseUrl = "https://books.example",
                    username = "reader",
                    passwordCipher = null,
                    apiKeyCipher = null,
                    accountId = null,
                    userId = null,
                    koboTokenCipher = null,
                    canDownload = true,
                    addedAt = 10,
                    catalogSyncedAt = null,
                    positionSyncedAt = null,
                    syncToken = null,
                    liseurTokenCipher = RemoteServer.seal("device-token"),
                    liseurAccountId = "stable-user",
                ),
            )
            CredentialCipher.keyForTesting = key()
            val restored = AccountBackup.decode(backup, CredentialCipher::encrypt)

            assertNull(restored.accountId)
            assertEquals(RemoteCredentials.Bearer("device-token"), restored.credentials)
            assertEquals("stable-user", restored.liseurAccountId)
            assertFalse(restored.needsLiseurSyncPairing)
        } finally { CredentialCipher.keyForTesting = null }
    }

    @Test
    fun `an archive without a token leaves the pairing this device already holds`() {
        fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CredentialCipher.keyForTesting = key()
        try {
            val paired = RemoteServer(
                kind = ServerKind.LISEUR_SYNC,
                baseUrl = "https://books.example",
                username = "reader",
                passwordCipher = null,
                apiKeyCipher = null,
                accountId = "source-device",
                userId = null,
                koboTokenCipher = null,
                canDownload = true,
                addedAt = 10,
                catalogSyncedAt = null,
                positionSyncedAt = null,
                syncToken = null,
                liseurTokenCipher = RemoteServer.seal("device-token"),
                liseurAccountId = "stable-user",
            )
            // What an archive written before the token travelled describes.
            val archived = paired.copy(liseurTokenCipher = null, accountId = null)

            val kept = AccountBackup.keepingPairing(archived, paired)
            assertEquals("device-token", CredentialCipher.decrypt(kept.liseurTokenCipher!!))
            assertEquals("source-device", kept.accountId)

            // Another login on the same server is not this device's pairing.
            val other = AccountBackup.keepingPairing(
                archived.copy(username = "someone-else", liseurAccountId = "other-user"),
                paired,
            )
            assertNull(other.liseurTokenCipher)
            assertNull(other.accountId)
        } finally { CredentialCipher.keyForTesting = null }
    }
}
