package space.owork.draw.renderer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import space.owork.draw.engine.CanvasMode
import space.owork.draw.engine.Document
import space.owork.draw.engine.PdfSourceInfo
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Exports an annotated [CanvasMode.Pdf] document into a multi-page PDF using Android's native
 * [PdfDocument] (vector annotation ink drawn directly on top of high-DPI rendered source pages).
 */
object DocumentPdfExporter {

    private const val MAX_RENDER_DIM_PX = 2400

    fun exportAnnotatedPdf(
        document: Document,
        sourcePdfFile: File,
        outputFile: File,
    ): File {
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            exportAnnotatedPdfToStream(document, sourcePdfFile, fos)
        }
        return outputFile
    }

    fun exportAnnotatedPdfToStream(
        document: Document,
        sourcePdfFile: File,
        outputStream: OutputStream,
    ) {
        val pdfMode = document.meta.canvasMode as? CanvasMode.Pdf
            ?: error("Document '${document.title}' is not a PDF document")
        val source = pdfMode.source
        require(sourcePdfFile.isFile && sourcePdfFile.length() > 0L) {
            "Source PDF file is missing"
        }

        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val outPdf = PdfDocument()
        val pfd = ParcelFileDescriptor.open(sourcePdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { renderer ->
                val worldToPtScale = PdfSourceInfo.POINTS_PER_INCH / source.worldDpi.toFloat()

                for (pageSpec in source.pages) {
                    val pageWidthPt = pageSpec.widthPt.roundToInt().coerceAtLeast(1)
                    val pageHeightPt = pageSpec.heightPt.roundToInt().coerceAtLeast(1)
                    val pageInfo = PdfDocument.PageInfo.Builder(
                        pageWidthPt,
                        pageHeightPt,
                        pageSpec.pageIndex + 1,
                    ).create()
                    val outPage = outPdf.startPage(pageInfo)
                    try {
                        val canvas = outPage.canvas
                        canvas.drawColor(Color.WHITE)

                        // Render the original PDF page at crisp print resolution and recycle immediately.
                        if (pageSpec.pageIndex in 0 until renderer.pageCount) {
                            renderer.openPage(pageSpec.pageIndex).use { srcPage ->
                                val longestPt = max(pageSpec.widthPt, pageSpec.heightPt).coerceAtLeast(1f)
                                val renderScale = min(3f, MAX_RENDER_DIM_PX.toFloat() / longestPt)
                                val bmpW = (pageSpec.widthPt * renderScale).roundToInt().coerceIn(64, MAX_RENDER_DIM_PX)
                                val bmpH = (pageSpec.heightPt * renderScale).roundToInt().coerceIn(64, MAX_RENDER_DIM_PX)
                                val pageBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                try {
                                    pageBmp.eraseColor(Color.WHITE)
                                    srcPage.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    canvas.drawBitmap(
                                        pageBmp,
                                        null,
                                        RectF(0f, 0f, pageSpec.widthPt, pageSpec.heightPt),
                                        bitmapPaint,
                                    )
                                } finally {
                                    pageBmp.recycle()
                                }
                            }
                        }

                        // Draw all annotations intersecting this page as crisp native vector paths.
                        canvas.save()
                        canvas.clipRect(0f, 0f, pageSpec.widthPt, pageSpec.heightPt)
                        canvas.scale(worldToPtScale, worldToPtScale)
                        canvas.translate(-pageSpec.left, -pageSpec.top)
                        DocumentPngExporter.drawDocumentStrokes(
                            canvas = canvas,
                            document = document,
                            clipBounds = pageSpec.bounds,
                        )
                        canvas.restore()
                    } finally {
                        outPdf.finishPage(outPage)
                    }
                }
            }
            outPdf.writeTo(outputStream)
            outputStream.flush()
        } finally {
            outPdf.close()
            pfd.close()
        }
    }
}
