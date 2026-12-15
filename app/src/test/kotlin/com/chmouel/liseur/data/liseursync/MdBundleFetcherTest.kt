package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.remote.RemoteCredentials
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Three outcomes, three answers: import it, stop asking, or try again.
 *
 * The distinction is the whole reason this is not a boolean — a book behind a
 * flaky connection must not be given up on, and a book the server says is gone
 * must not be retried forever.
 */
class MdBundleFetcherTest {

    private fun serve(response: MockResponse): MockWebServer =
        MockWebServer().apply {
            enqueue(response)
            start()
        }

    private fun baseUrl(server: MockWebServer): String =
        server.url("/").toString().trimEnd('/')

    @Test
    fun `a body is written where the importer can read it`() = runBlocking {
        val server = serve(MockResponse(code = 200, body = "zip bytes"))
        val file = File.createTempFile("bundle", ".zip")
        try {
            val outcome = MdBundleFetcher().fetch(
                baseUrl(server), RemoteCredentials.Anonymous, "b1", file,
            )
            assertTrue("outcome = $outcome", outcome is MdBundleFetcher.Outcome.Fetched)
            assertEquals("zip bytes", file.readText())
            assertEquals(
                "/v1/books/b1/download",
                server.takeRequest(5, TimeUnit.SECONDS)?.url?.encodedPath,
            )
        } finally {
            file.delete()
            server.close()
        }
    }

    @Test
    fun `a refusal is not a retry`() = runBlocking {
        val server = serve(MockResponse(code = 404))
        val file = File.createTempFile("bundle", ".zip")
        try {
            val outcome = MdBundleFetcher().fetch(
                baseUrl(server), RemoteCredentials.Anonymous, "b1", file,
            )
            assertEquals(MdBundleFetcher.Outcome.Refused(404), outcome)
        } finally {
            file.delete()
            server.close()
        }
    }

    @Test
    fun `an empty body is a refusal rather than an empty book`() = runBlocking {
        val server = serve(MockResponse(code = 200, body = ""))
        val file = File.createTempFile("bundle", ".zip")
        try {
            val outcome = MdBundleFetcher().fetch(
                baseUrl(server), RemoteCredentials.Anonymous, "b1", file,
            )
            assertTrue("outcome = $outcome", outcome is MdBundleFetcher.Outcome.Refused)
        } finally {
            file.delete()
            server.close()
        }
    }

    @Test
    fun `a server that is not there is unreachable`() = runBlocking {
        val server = MockWebServer().apply { start() }
        val url = baseUrl(server)
        server.close()
        val file = File.createTempFile("bundle", ".zip")
        try {
            val outcome = MdBundleFetcher().fetch(
                url, RemoteCredentials.Anonymous, "b1", file,
            )
            assertTrue("outcome = $outcome", outcome is MdBundleFetcher.Outcome.Unreachable)
        } finally {
            file.delete()
        }
    }
}
