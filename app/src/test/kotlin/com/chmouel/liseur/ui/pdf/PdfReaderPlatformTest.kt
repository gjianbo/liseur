package com.chmouel.liseur.ui.pdf

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.pdf.looksLikePdf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PdfReaderPlatformTest {
    @Test
    @Config(sdk = [35])
    fun openingAndReadingTheSignatureBothLeaveTheCallingThread() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val uri = Uri.parse("content://test/document")
        val caller = Thread.currentThread()
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            check(Thread.currentThread() !== caller)
            object : java.io.ByteArrayInputStream("%PDF-1.4".toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    check(Thread.currentThread() !== caller)
                    return super.read(buffer, offset, minOf(length, 2))
                }
            }
        }
        assertTrue(looksLikePdf(app, uri))
    }

    @Test
    @Config(sdk = [28])
    fun oldAndroidHidesSearch() {
        assertFalse(supportsPdfSearch())
    }

    @Test
    @Config(sdk = [35])
    fun android15EnablesSearch() {
        assertTrue(supportsPdfSearch())
    }
}
