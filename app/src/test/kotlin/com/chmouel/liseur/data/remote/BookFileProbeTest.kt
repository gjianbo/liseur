package com.chmouel.liseur.data.remote

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a downloaded file is recognised as a PDF before the PDF reader takes it. */
class BookFileProbeTest {

    @Test
    fun `a file that starts with the PDF signature is a PDF`() {
        val file = Files.createTempFile("probe", ".bin").toFile()
        try {
            file.writeBytes("%PDF-1.7\n1 0 obj".toByteArray())
            assertTrue(isPdf(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `the PDF signature is found within the first kilobyte`() {
        val header = ByteArray(1024) { ' '.code.toByte() }
        "header".toByteArray().copyInto(header)
        "%PDF-1.4".toByteArray().copyInto(header, 900)
        assertTrue(hasPdfSignature(header))
    }

    @Test
    fun `a signature past the kilobyte is not accepted`() {
        val header = ByteArray(1200) { ' '.code.toByte() }
        "%PDF-1.4".toByteArray().copyInto(header, 1100)
        assertFalse(hasPdfSignature(header))
    }

    @Test
    fun `an epub is not a PDF`() {
        val file = Files.createTempFile("probe", ".epub").toFile()
        try {
            file.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00))
            assertFalse(isPdf(file))
        } finally {
            file.delete()
        }
    }
}
