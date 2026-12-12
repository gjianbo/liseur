package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class MdLinkDownloaderTest {

    @Test
    fun acceptsHttpsZipLink() {
        val url = validatedZipUrl(" https://github.com/owner/repo/archive/refs/heads/main.zip ")

        assertEquals("github.com", url.host)
        assertEquals("/owner/repo/archive/refs/heads/main.zip", url.encodedPath)
    }

    @Test
    fun rejectsPlainHttp() {
        assertRejected("http://github.com/owner/repo/archive/main.zip")
    }

    @Test
    fun rejectsTextThatIsNotAUrl() {
        assertRejected("not a link")
    }

    private fun assertRejected(value: String) {
        try {
            validatedZipUrl(value)
            fail("Expected an invalid URL error")
        } catch (_: IllegalArgumentException) {
        }
    }
}
