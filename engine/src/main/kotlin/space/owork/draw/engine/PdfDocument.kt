package space.owork.draw.engine

import kotlinx.serialization.Serializable

/**
 * World-space geometry for a single page inside an imported PDF document.
 * Pages are arranged in a centered vertical stack so panning, zooming, annotating,
 * undo/redo, and Git history work seamlessly in Drawspace's shared world space.
 */
@Serializable
data class PdfPageLayout(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val bounds: WorldRect get() = WorldRect(left, top, right, bottom)
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * Pure-JVM metadata describing an imported PDF backing a [CanvasMode.Pdf] document.
 * The raw PDF bytes live as an immutable asset (`docs/<id>/assets/<assetName>`) in Git storage.
 */
@Serializable
data class PdfSourceInfo(
    val assetName: String = DEFAULT_ASSET_NAME,
    val originalFileName: String = "document.pdf",
    val pages: List<PdfPageLayout> = emptyList(),
    val pageGapWorld: Float = DEFAULT_PAGE_GAP_WORLD,
    val worldDpi: Int = DEFAULT_WORLD_DPI,
) {
    val pageCount: Int get() = pages.size

    fun pageAt(index: Int): PdfPageLayout? = pages.getOrNull(index)

    fun firstPageBounds(): WorldRect? = pages.firstOrNull()?.bounds

    fun totalBounds(): WorldRect? {
        if (pages.isEmpty()) return null
        var acc = pages.first().bounds
        for (i in 1 until pages.size) {
            acc = acc.union(pages[i].bounds)
        }
        return acc
    }

    /**
     * Returns the page containing ([worldX], [worldY]), or null if the point is in the gap/surround.
     */
    fun pageContaining(worldX: Float, worldY: Float): PdfPageLayout? =
        pages.firstOrNull { it.bounds.contains(worldX, worldY) }

    /**
     * Returns the 0-based page index closest to [worldY] along the vertical page stack.
     */
    fun pageIndexAtY(worldY: Float): Int {
        if (pages.isEmpty()) return 0
        val halfGap = pageGapWorld * 0.5f
        for (page in pages) {
            if (worldY <= page.bottom + halfGap) return page.pageIndex
        }
        return pages.last().pageIndex
    }

    companion object {
        const val DEFAULT_ASSET_NAME = "source.pdf"
        const val DEFAULT_WORLD_DPI = 144
        const val POINTS_PER_INCH = 72f
        const val DEFAULT_PAGE_GAP_WORLD = 48f

        /**
         * Builds a horizontally centered vertical stack of [PdfPageLayout]s from raw PDF page
         * dimensions measured in PostScript points (72 pt = 1 inch).
         */
        fun buildVerticalLayout(
            originalFileName: String,
            pageSizesPt: List<Pair<Float, Float>>,
            assetName: String = DEFAULT_ASSET_NAME,
            worldDpi: Int = DEFAULT_WORLD_DPI,
            pageGapWorld: Float = DEFAULT_PAGE_GAP_WORLD,
        ): PdfSourceInfo {
            require(pageSizesPt.isNotEmpty()) { "PDF must have at least one page" }
            require(worldDpi > 0) { "World DPI must be positive" }
            val scale = worldDpi.toFloat() / POINTS_PER_INCH
            val maxWidthWorld = pageSizesPt.maxOf { it.first.coerceAtLeast(1f) * scale }
            val pages = ArrayList<PdfPageLayout>(pageSizesPt.size)
            var cursorY = 0f
            for ((index, size) in pageSizesPt.withIndex()) {
                val widthPt = size.first.coerceAtLeast(1f)
                val heightPt = size.second.coerceAtLeast(1f)
                val widthWorld = widthPt * scale
                val heightWorld = heightPt * scale
                val left = (maxWidthWorld - widthWorld) * 0.5f
                pages.add(
                    PdfPageLayout(
                        pageIndex = index,
                        widthPt = widthPt,
                        heightPt = heightPt,
                        left = left,
                        top = cursorY,
                        right = left + widthWorld,
                        bottom = cursorY + heightWorld,
                    ),
                )
                cursorY += heightWorld + pageGapWorld
            }
            return PdfSourceInfo(
                assetName = assetName,
                originalFileName = originalFileName,
                pages = pages,
                pageGapWorld = pageGapWorld,
                worldDpi = worldDpi,
            )
        }
    }
}
