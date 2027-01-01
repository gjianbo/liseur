// FORK(gjianbo/liseur): native PDF reader activity.
package com.chmouel.liseur.ui.pdf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.chmouel.liseur.R
import com.chmouel.liseur.container
import com.chmouel.liseur.data.pdf.PdfImportResult
import com.chmouel.liseur.data.pdf.PdfRejectReason

class PdfReaderActivity : ComponentActivity() {
    private val bookId: String by lazy { intent.getStringExtra(EXTRA_BOOK_ID).orEmpty() }

    private val viewModel: PdfReaderViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PdfReaderViewModel(application, bookId, intent.getIntExtra(EXTRA_PAGE, -1).takeIf { it >= 0 }) as T
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PdfReaderScreen(viewModel)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResumed()
    }

    override fun onPause() {
        viewModel.onPaused()
        super.onPause()
    }

    companion object {
        const val EXTRA_BOOK_ID = "pdf_book_id"
        const val EXTRA_PAGE = "pdf_page"

        fun intent(context: Context, bookId: String, page: Int? = null): Intent =
            Intent(context, PdfReaderActivity::class.java).putExtra(EXTRA_BOOK_ID, bookId).apply {
                if (page != null) putExtra(EXTRA_PAGE, page)
            }
    }
}

/**
 * Classifies a picked document and, when it is a PDF, imports it and opens the
 * reader. Returns false for anything else so the existing EPUB/Markdown path
 * continues untouched.
 */
internal suspend fun importPickedPdf(context: Context, uri: Uri): Boolean {
    if (!com.chmouel.liseur.data.pdf.looksLikePdf(context, uri)) return false
    when (val result = context.container.pdfLibrary.import(uri)) {
        is PdfImportResult.Added -> {
            context.startActivity(PdfReaderActivity.intent(context, result.bookId))
        }
        is PdfImportResult.Existing -> {
            context.startActivity(PdfReaderActivity.intent(context, result.bookId))
        }
        is PdfImportResult.Rejected -> {
            val message = when (result.reason) {
                PdfRejectReason.ENCRYPTED -> R.string.pdf_import_encrypted
                PdfRejectReason.CORRUPT -> R.string.pdf_import_corrupt
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
        PdfImportResult.Failed -> {
            Toast.makeText(context, R.string.pdf_import_failed, Toast.LENGTH_LONG).show()
        }
    }
    return true
}
