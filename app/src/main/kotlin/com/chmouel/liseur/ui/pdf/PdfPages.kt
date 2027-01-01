// FORK: the same text APIs ship under a different renderer on updated Android 12–14 devices.
package com.chmouel.liseur.ui.pdf

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.graphics.pdf.content.PdfPageGotoLinkContent
import android.graphics.pdf.content.PdfPageLinkContent
import android.graphics.pdf.content.PdfPageTextContent
import android.graphics.pdf.models.PageMatchBounds
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import java.io.Closeable

internal fun pdfTextSupported(api: Int, extension: Int): Boolean =
    api >= 35 || (api >= 31 && extension >= 13)

internal fun supportsPdfSearch(): Boolean {
    val api = Build.VERSION.SDK_INT
    if (api >= 35) return true
    val extension = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)
    } else {
        0
    }
    return pdfTextSupported(api, extension)
}

internal interface PdfPages : Closeable {
    val pageCount: Int
    fun openPage(index: Int): PdfPage

    companion object {
        fun open(fd: ParcelFileDescriptor): PdfPages =
            if (Build.VERSION.SDK_INT >= 31 && Build.VERSION.SDK_INT < 35 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13) {
                ExtensionPages(PdfRendererPreV(fd))
            } else {
                PlatformPages(PdfRenderer(fd))
            }
    }
}

internal interface PdfPage : Closeable {
    val width: Int
    val height: Int
    fun render(bitmap: Bitmap, clip: Rect?, matrix: Matrix)

    // Only called behind supportsPdfSearch(). Earlier platforms render without a text layer.
    val textContents: List<PdfPageTextContent>
    val gotoLinks: List<PdfPageGotoLinkContent>
    val linkContents: List<PdfPageLinkContent>
    fun searchText(query: String): List<PageMatchBounds>
    fun selectContent(start: SelectionBoundary, stop: SelectionBoundary): PageSelection?
}

private class PlatformPages(private val renderer: PdfRenderer) : PdfPages {
    override val pageCount get() = renderer.pageCount
    override fun close() = renderer.close()
    override fun openPage(index: Int): PdfPage = Page(renderer.openPage(index))

    private class Page(val page: PdfRenderer.Page) : PdfPage {
        override val width get() = page.width
        override val height get() = page.height
        override fun close() = page.close()
        override fun render(bitmap: Bitmap, clip: Rect?, matrix: Matrix) =
            page.render(bitmap, clip, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

        @get:RequiresApi(35) override val textContents get() = page.textContents
        @get:RequiresApi(35) override val gotoLinks get() = page.gotoLinks
        @get:RequiresApi(35) override val linkContents get() = page.linkContents
        @RequiresApi(35) override fun searchText(query: String) = page.searchText(query)
        @RequiresApi(35) override fun selectContent(start: SelectionBoundary, stop: SelectionBoundary) =
            page.selectContent(start, stop)
    }
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private class ExtensionPages(private val renderer: PdfRendererPreV) : PdfPages {
    override val pageCount get() = renderer.pageCount
    override fun close() = renderer.close()
    override fun openPage(index: Int): PdfPage = Page(renderer.openPage(index))

    private class Page(val page: PdfRendererPreV.Page) : PdfPage {
        override val width get() = page.width
        override val height get() = page.height
        override fun close() = page.close()
        override fun render(bitmap: Bitmap, clip: Rect?, matrix: Matrix) =
            page.render(bitmap, clip, matrix, RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build())

        override val textContents get() = page.textContents
        override val gotoLinks get() = page.gotoLinks
        override val linkContents get() = page.linkContents
        override fun searchText(query: String) = page.searchText(query)
        override fun selectContent(start: SelectionBoundary, stop: SelectionBoundary) = page.selectContent(start, stop)
    }
}
