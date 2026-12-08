package space.owork.draw.renderer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure Android PDFium helpers for inspecting page dimensions and rendering thumbnails
 * using Android's built-in [PdfRenderer] (API 21+, zero third-party native binaries).
 */
object PdfFileTools {

    /**
     * Opens [pdfFile] with [PdfRenderer] and returns each page's `(widthPt, heightPt)` in 72pt PostScript units.
     * Throws [SecurityException] for password-protected PDFs or [IllegalArgumentException] for empty/invalid files.
     */
    fun inspectPageSizesPt(pdfFile: File): List<Pair<Float, Float>> {
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount
                require(count > 0) { "PDF contains no pages" }
                val sizes = ArrayList<Pair<Float, Float>>(count)
                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        sizes.add(page.width.toFloat() to page.height.toFloat())
                    }
                }
                return sizes
            }
        } finally {
            pfd.close()
        }
    }

    /**
     * Renders a single page of [pdfFile] onto an opaque white [Bitmap] fit within [maxDimensionPx].
     */
    fun renderPageBitmap(
        pdfFile: File,
        pageIndex: Int = 0,
        maxDimensionPx: Int = 480,
    ): Bitmap? {
        if (!pdfFile.isFile || pdfFile.length() <= 0L) return null
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { renderer ->
                if (pageIndex !in 0 until renderer.pageCount) return null
                renderer.openPage(pageIndex).use { page ->
                    val wPt = page.width.coerceAtLeast(1)
                    val hPt = page.height.coerceAtLeast(1)
                    val scale = maxDimensionPx.toFloat() / max(wPt, hPt).toFloat()
                    val outW = (wPt * scale).roundToInt().coerceIn(32, maxDimensionPx)
                    val outH = (hPt * scale).roundToInt().coerceIn(32, maxDimensionPx)
                    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        } finally {
            pfd.close()
        }
    }
}

internal class ReadyPdfPageBitmap(
    val pageIndex: Int,
    val bucketIndex: Int,
    val bitmap: Bitmap,
)

/**
 * Asynchronous single-threaded [PdfRenderer] worker feeding the OpenGL ES 3.0 renderer.
 *
 * - Never blocks the UI or GL threads.
 * - Coalesces rapid zoom/pan requests per page so only the latest resolution bucket renders.
 * - Transfers ownership of rendered [Bitmap]s to the GL thread via [pollReadyBitmaps] so they are
 *   uploaded and recycled immediately without retaining duplicate CPU+GPU memory.
 */
internal class PdfPageSession(
    val documentId: String,
    val pdfFile: File,
    private val onPageReady: () -> Unit,
) : AutoCloseable {

    private data class PageRequest(
        val pageIndex: Int,
        val widthPx: Int,
        val heightPx: Int,
        val bucketIndex: Int,
        val priority: Int, // 0 = visible on screen, 1 = adjacent prefetch
    )

    private val closed = AtomicBoolean(false)
    private val workerScheduled = AtomicBoolean(false)
    private val requestLock = Any()
    private val pendingRequests = LinkedHashMap<Int, PageRequest>()
    private val inFlightBuckets = ConcurrentHashMap<Int, Int>()
    private val readyBitmaps = ConcurrentHashMap<Int, ReadyPdfPageBitmap>()

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DrawspacePdfRenderer").apply { isDaemon = true }
    }

    // Only accessed on the single executor thread.
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var openFailed = false

    fun requestPage(
        pageIndex: Int,
        widthPx: Int,
        heightPx: Int,
        bucketIndex: Int,
        priority: Int,
    ) {
        if (closed.get() || widthPx <= 0 || heightPx <= 0) return

        // Skip if an equal-or-better bitmap is already waiting to be uploaded or in flight.
        readyBitmaps[pageIndex]?.let { ready ->
            if (ready.bucketIndex >= bucketIndex) return
        }
        inFlightBuckets[pageIndex]?.let { inflight ->
            if (inflight >= bucketIndex) return
        }

        synchronized(requestLock) {
            val existing = pendingRequests[pageIndex]
            if (existing != null && existing.bucketIndex >= bucketIndex && existing.priority <= priority) {
                return
            }
            pendingRequests[pageIndex] = PageRequest(
                pageIndex = pageIndex,
                widthPx = widthPx,
                heightPx = heightPx,
                bucketIndex = bucketIndex,
                priority = priority,
            )
        }
        scheduleDrain()
    }

    /**
     * Called on the GL thread to claim all newly rendered bitmaps for texture upload.
     * Caller owns the returned [Bitmap]s and must recycle them after uploading to GL.
     */
    fun pollReadyBitmaps(): List<ReadyPdfPageBitmap> {
        if (readyBitmaps.isEmpty()) return emptyList()
        val result = ArrayList<ReadyPdfPageBitmap>(readyBitmaps.size)
        val it = readyBitmaps.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val removed = readyBitmaps.remove(entry.key)
            if (removed != null) {
                result.add(removed)
            }
        }
        return result
    }

    private fun scheduleDrain() {
        if (closed.get()) return
        if (workerScheduled.compareAndSet(false, true)) {
            runCatching {
                executor.execute { drainLoop() }
            }.onFailure {
                workerScheduled.set(false)
            }
        }
    }

    private fun drainLoop() {
        try {
            while (!closed.get()) {
                val req = nextRequest() ?: break
                inFlightBuckets[req.pageIndex] = req.bucketIndex
                try {
                    val bmp = renderSinglePage(req)
                    if (bmp != null) {
                        if (closed.get()) {
                            bmp.recycle()
                        } else {
                            val prev = readyBitmaps.put(
                                req.pageIndex,
                                ReadyPdfPageBitmap(req.pageIndex, req.bucketIndex, bmp),
                            )
                            prev?.bitmap?.recycle()
                            onPageReady()
                        }
                    }
                } finally {
                    inFlightBuckets.remove(req.pageIndex, req.bucketIndex)
                }
            }
        } finally {
            workerScheduled.set(false)
            val hasMore = synchronized(requestLock) { pendingRequests.isNotEmpty() }
            if (hasMore && !closed.get()) {
                scheduleDrain()
            }
        }
    }

    private fun nextRequest(): PageRequest? = synchronized(requestLock) {
        if (pendingRequests.isEmpty()) return null
        // Always render on-screen pages (priority 0) before prefetch pages (priority 1).
        var chosenKey: Int? = null
        var chosen: PageRequest? = null
        for ((k, v) in pendingRequests) {
            if (chosen == null || v.priority < chosen.priority) {
                chosenKey = k
                chosen = v
                if (v.priority == 0) break
            }
        }
        if (chosenKey != null) pendingRequests.remove(chosenKey)
        chosen
    }

    private fun renderSinglePage(req: PageRequest): Bitmap? {
        val pdfRenderer = ensureRendererOpen() ?: return null
        if (req.pageIndex !in 0 until pdfRenderer.pageCount) return null
        return runCatching {
            pdfRenderer.openPage(req.pageIndex).use { page ->
                val bitmap = Bitmap.createBitmap(req.widthPx, req.heightPx, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }.getOrNull()
    }

    private fun ensureRendererOpen(): PdfRenderer? {
        if (openFailed || closed.get()) return null
        renderer?.let { return it }
        return runCatching {
            val descriptor = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val pdfRenderer = PdfRenderer(descriptor)
            pfd = descriptor
            renderer = pdfRenderer
            pdfRenderer
        }.onFailure {
            openFailed = true
        }.getOrNull()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(requestLock) { pendingRequests.clear() }
        val leftover = pollReadyBitmaps()
        for (item in leftover) {
            item.bitmap.recycle()
        }
        runCatching {
            executor.execute {
                runCatching { renderer?.close() }
                runCatching { pfd?.close() }
                renderer = null
                pfd = null
            }
            executor.shutdown()
        }
    }
}
