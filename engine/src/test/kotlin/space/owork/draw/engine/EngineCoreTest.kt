package space.owork.draw.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class EngineCoreTest {

    @Test
    fun `ulids are strictly monotonic within same millisecond`() {
        val ids = (1..200).map { Ulid.next(1_760_000_000_000L) }
        assertEquals(200, ids.toSet().size)
        for (i in 1 until ids.size) {
            assertTrue("Expected ${ids[i - 1]} < ${ids[i]}", ids[i - 1] < ids[i])
        }
    }

    @Test
    fun `viewport camera screenToWorld and worldToScreen roundtrip with zoom and rotation`() {
        val cam = ViewportCamera(offsetX = 412.5f, offsetY = 288.25f, zoom = 2.4f, rotationRad = (PI / 6.0).toFloat())
        val original = WorldPoint(123.4f, -567.8f)
        val screen = cam.worldToScreen(original.x, original.y)
        val back = cam.screenToWorld(screen.x, screen.y)
        assertEquals(original.x, back.x, 1e-3f)
        assertEquals(original.y, back.y, 1e-3f)
    }

    @Test
    fun `command stack supports add, erase, undo, and redo with incremental deltas`() {
        var doc = Document.createNew("Test Sketch", CanvasMode.Infinite, nowMs = 1000L)
        val layerId = doc.primaryStrokeLayer().id
        val stack = CommandStack()

        val s1 = Stroke(
            id = Ulid.next(1001L),
            brush = BrushSpec.defaultFor(ToolType.PEN),
            points = listOf(StrokePoint(0f, 0f), StrokePoint(100f, 100f)),
        )
        val (d1, delta1) = stack.execute(doc, DocumentCommand.AddStroke(layerId, s1), nowMs = 1001L)
        doc = d1
        assertEquals(1, doc.visibleStrokes().size)
        assertEquals(listOf(s1), delta1.addedStrokes)

        val (d2, delta2) = stack.execute(doc, DocumentCommand.EraseStrokes(layerId, listOf(s1.id)), nowMs = 1002L)
        doc = d2
        assertEquals(0, doc.visibleStrokes().size)
        assertEquals(listOf(s1.id), delta2.addedTombstones)

        val (d3, _) = stack.undo(doc, nowMs = 1003L)!!
        doc = d3
        assertEquals(1, doc.visibleStrokes().size)

        val (d4, _) = stack.undo(doc, nowMs = 1004L)!!
        doc = d4
        assertEquals(0, doc.visibleStrokes().size)
        assertFalse(stack.canUndo)
        assertTrue(stack.canRedo)

        val (d5, _) = stack.redo(doc, nowMs = 1005L)!!
        doc = d5
        assertEquals(1, doc.visibleStrokes().size)
    }

    @Test
    fun `stroke chunks are deterministic and roll over cleanly`() {
        val strokes = (1..520).map { i ->
            Stroke(
                id = Ulid.next(2000L + i),
                brush = BrushSpec.defaultFor(ToolType.PENCIL),
                points = listOf(StrokePoint(i.toFloat(), i * 0.5f, pressure = 0.65f)),
            )
        }
        val chunksA = DocumentCodec.encodeStrokeChunks(strokes)
        val chunksB = DocumentCodec.encodeStrokeChunks(strokes.reversed())
        assertEquals(listOf("c_0001.jsonl", "c_0002.jsonl"), chunksA.keys.toList())
        assertTrue(chunksA["c_0001.jsonl"]!!.contentEquals(chunksB["c_0001.jsonl"]!!))
        assertTrue(chunksA["c_0002.jsonl"]!!.contentEquals(chunksB["c_0002.jsonl"]!!))

        val decoded = DocumentCodec.decodeStrokeChunks(chunksA)
        assertEquals(520, decoded.size)
        assertEquals(strokes.first().id, decoded.first().id)
        assertEquals(strokes.last().id, decoded.last().id)
    }

    @Test
    fun `semantic 3-way merge unions strokes and respects tombstones without conflicts`() {
        val sBase = Stroke(id = Ulid.next(3000L), brush = BrushSpec.defaultFor(ToolType.PEN), points = listOf(StrokePoint(0f, 0f)))
        val sOurs = Stroke(id = Ulid.next(3001L), brush = BrushSpec.defaultFor(ToolType.PEN), points = listOf(StrokePoint(10f, 10f)))
        val sTheirs = Stroke(id = Ulid.next(3002L), brush = BrushSpec.defaultFor(ToolType.MARKER), points = listOf(StrokePoint(20f, 20f)))

        val base = Layer.StrokeLayer(id = "L1", strokes = listOf(sBase))
        val ours = base.copy(strokes = listOf(sBase, sOurs), tombstones = setOf(sBase.id))
        val theirs = base.copy(strokes = listOf(sBase, sTheirs))

        val merged = LayerMerger.mergeStrokeLayer(base, ours, theirs)
        assertEquals(setOf(sOurs.id, sTheirs.id), merged.activeStrokes.map { it.id }.toSet())
        assertTrue(sBase.id in merged.tombstones)
    }

    @Test
    fun `preview generator produces valid svg and github markdown`() {
        var doc = Document.createNew("Concept Sheet", CanvasPresets.defaultPresets.first().toCanvasMode(), nowMs = 5000L)
        val layerId = doc.primaryStrokeLayer().id
        val stroke = Stroke(
            id = Ulid.next(5001L),
            brush = BrushSpec.defaultFor(ToolType.PEN, 0xFF2F66D0.toInt()),
            points = listOf(StrokePoint(10f, 10f), StrokePoint(50f, 30f), StrokePoint(90f, 20f)),
        )
        doc = DocumentCommand.AddStroke(layerId, stroke).apply(doc, 5001L).first

        val svg = DocumentPreviewGenerator.generateSvg(doc).decodeToString()
        assertTrue(svg.startsWith("<svg "))
        assertTrue(svg.contains("clip-path=\"url(#artboard)\""))
        assertTrue(svg.contains("#2F66D0"))

        val readme = DocumentPreviewGenerator.generateDocumentReadme(doc).decodeToString()
        assertTrue(readme.contains("![Concept Sheet](./preview.svg)"))
        assertTrue(readme.contains("2560 × 1600 px"))

        val rootMd = DocumentPreviewGenerator.generateWorkspaceReadme(listOf(doc.meta)).decodeToString()
        assertNotEquals("", rootMd)
        assertTrue(rootMd.contains("./docs/${doc.id}/README.md"))
        assertTrue(rootMd.contains("./docs/${doc.id}/preview.svg"))
    }

    @Test
    fun `stroke smoother trims endpoint lift hook and rounds sharp corner`() {
        val raw = listOf(
            StrokePoint(0f, 0f, pressure = 0.2f),
            StrokePoint(50f, 0f, pressure = 0.6f),
            StrokePoint(50f, 50f, pressure = 0.7f),
            StrokePoint(49f, 48.5f, pressure = 0.1f), // tiny liftoff reversal hook
        )
        val refined = StrokeSmoother.refine(raw, StrokeSmoothingLevel.MEDIUM, roundTurnsAndEnds = true)
        assertTrue(refined.size > raw.size)
        // Liftoff hook trimmed -> endpoint stays near (50, 50)
        assertEquals(50f, refined.last().x, 1e-2f)
        assertEquals(50f, refined.last().y, 1e-2f)
        // Sharp corner at (50, 0) was rounded inward
        assertTrue(refined.none { it.x == 50f && it.y == 0f })
    }

    @Test
    fun `stroke smoother always returns detached copy even for short strokes and smoothing off`() {
        val dot = ArrayList(listOf(StrokePoint(10f, 20f)))
        val refinedDot = StrokeSmoother.refine(dot, StrokeSmoothingLevel.LOW, roundTurnsAndEnds = true)
        dot.clear()
        assertEquals(1, refinedDot.size)
        assertEquals(10f, refinedDot[0].x, 1e-4f)

        val tick = ArrayList(listOf(StrokePoint(0f, 0f), StrokePoint(12f, 15f)))
        val refinedTick = StrokeSmoother.refine(tick, StrokeSmoothingLevel.HIGH, roundTurnsAndEnds = true)
        tick.clear()
        assertEquals(2, refinedTick.size)

        val rawPath = ArrayList(
            listOf(
                StrokePoint(0f, 0f),
                StrokePoint(20f, 0f),
                StrokePoint(40f, 10f),
                StrokePoint(60f, 20f),
            ),
        )
        val refinedOff = StrokeSmoother.refine(rawPath, StrokeSmoothingLevel.OFF, roundTurnsAndEnds = false)
        rawPath.clear()
        assertEquals(4, refinedOff.size)

        // 4-point stroke with a start hook trimmed to 3 points
        val hookBuf = ArrayList(
            listOf(
                StrokePoint(1f, 1f),
                StrokePoint(0f, 0f),
                StrokePoint(20f, 0f),
                StrokePoint(40f, 0f),
            ),
        )
        val refinedHook = StrokeSmoother.refine(hookBuf, StrokeSmoothingLevel.LOW, roundTurnsAndEnds = true)
        hookBuf.clear()
        assertTrue(refinedHook.size >= 3)
        assertEquals(0f, refinedHook.first().x, 1e-4f)
        assertEquals(40f, refinedHook.last().x, 1e-4f)
    }

    @Test
    fun `bucket fill fills enclosed square and rejects open infinite background`() {
        var doc = Document.createNew("Fill Test", CanvasMode.Infinite, nowMs = 6000L)
        val layerId = doc.primaryStrokeLayer().id
        val pen = BrushSpec.defaultFor(ToolType.PEN, 0xFF181A1F.toInt())
        val square = Stroke(
            brush = pen,
            points = listOf(
                StrokePoint(0f, 0f),
                StrokePoint(200f, 0f),
                StrokePoint(200f, 200f),
                StrokePoint(0f, 200f),
                StrokePoint(0f, 0f),
            ),
        )
        doc = DocumentCommand.AddStroke(layerId, square).apply(doc, 6001L).first

        // Inside closed square -> succeeds
        val fillBrush = BrushSpec.defaultFor(ToolType.FILL, 0xFF2F66D0.toInt())
        val insideRes = BucketFillEngine.floodFill(doc, 100f, 100f, fillBrush)
        assertTrue("Expected Success, got $insideRes", insideRes is BucketFillResult.Success)
        val fillStroke = (insideRes as BucketFillResult.Success).stroke
        assertEquals(ToolType.FILL, fillStroke.brush.tool)
        assertTrue(fillStroke.hitTest(100f, 100f, 2f))
        assertFalse(fillStroke.hitTest(250f, 250f, 2f))

        // Outside square on infinite canvas -> returns OpenRegion (caller fills infinite canvas bg)
        val outsideRes = BucketFillEngine.floodFill(doc, 250f, 250f, fillBrush)
        assertTrue("Expected OpenRegion, got $outsideRes", outsideRes is BucketFillResult.OpenRegion)
    }

    @Test
    fun `bucket fill stays watertight on 3-line diagonal triangle at 150 percent zoom`() {
        var doc = Document.createNew("Triangle Fill", CanvasMode.Infinite, nowMs = 7000L)
        val layerId = doc.primaryStrokeLayer().id
        val lineBrush = BrushSpec.defaultFor(ToolType.LINE, 0xFF181A1F.toInt()) // 5.5px
        val pA = StrokePoint(-480f, 0f)
        val pB = StrokePoint(624f, -288f)
        val pC = StrokePoint(336f, 240f)
        for ((s, e) in listOf(pA to pB, pB to pC, pC to pA)) {
            doc = DocumentCommand.AddStroke(layerId, Stroke(brush = lineBrush, points = listOf(s, e))).apply(doc).first
        }
        val visibleViewport = WorldRect(-850f, -530f, 850f, 530f) // ~1700 world px (150% zoom on 2560px)
        val fillBrush = BrushSpec.defaultFor(ToolType.FILL, 0xFF2F66D0.toInt())
        val res = BucketFillEngine.floodFill(doc, 150f, 0f, fillBrush, visibleWorldBounds = visibleViewport)
        assertTrue("Expected Success inside diagonal triangle, got $res", res is BucketFillResult.Success)
        val filled = (res as BucketFillResult.Success).stroke
        assertTrue(filled.hitTest(150f, 0f, 1f))
        assertFalse(filled.hitTest(-600f, -300f, 1f))
    }

    @Test
    fun `bucket fill reaches exact 60-degree isometric corner with zero gap even beside adjacent fills`() {
        var doc = Document.createNew("Iso Corner", CanvasMode.Infinite, nowMs = 8000L)
        val layerId = doc.primaryStrokeLayer().id
        val whiteLine = BrushSpec.defaultFor(ToolType.LINE, 0xFFF7F7F5.toInt()) // 5.5px
        // Isometric rhombus: top=(144, -249.42), right=(192, -221.70), bottom=(144, -193.99), left=(96, -221.70)
        val top = StrokePoint(144f, -249.42f)
        val right = StrokePoint(192f, -221.70f)
        val bottom = StrokePoint(144f, -193.99f)
        val left = StrokePoint(96f, -221.70f)
        for ((s, e) in listOf(top to right, right to bottom, bottom to left, left to top)) {
            doc = DocumentCommand.AddStroke(layerId, Stroke(brush = whiteLine, points = listOf(s, e))).apply(doc).first
        }
        // Add an existing overlapping adjacent fill right next to the top corner to prove it cannot carve holes
        val adjacentFill = Stroke(
            brush = BrushSpec.defaultFor(ToolType.FILL, 0xFFD93848.toInt()),
            points = listOf(StrokePoint(120f, -270f), StrokePoint(165f, -246f)),
        )
        doc = DocumentCommand.AddStroke(layerId, adjacentFill).apply(doc).first

        val viewport = WorldRect(40f, -300f, 240f, -150f)
        val yellow = BrushSpec.defaultFor(ToolType.FILL, 0xFFE3A72F.toInt())
        val res = BucketFillEngine.floodFill(doc, 144f, -221.7f, yellow, visibleWorldBounds = viewport)
        assertTrue("Expected Success, got $res", res is BucketFillResult.Success)
        val fillStroke = (res as BucketFillResult.Success).stroke
        // Even 1px inside the sharp 60° top corner (deep under the 5.5px white lines!) must be solidly filled
        assertTrue("Corner at (144, -248.4) must be solidly filled", fillStroke.hitTest(144f, -248.4f, 0f))
        assertTrue("Center must be filled", fillStroke.hitTest(144f, -221.7f, 0f))
        assertFalse("Outside rhombus must not bleed", fillStroke.hitTest(144f, -253f, 0f))
    }

    @Test
    fun `grid snapper hits exact square and isometric 3-way intersections`() {
        val squareBg = CanvasBackground(pattern = BackgroundPattern.SQUARE_GRID, spacingPx = 40f)
        val sq = GridSnapper.snapWorld(102f, -58f, squareBg)
        assertEquals(120f, sq.x, 1e-4f)
        assertEquals(-40f, sq.y, 1e-4f)

        val isoBg = CanvasBackground(pattern = BackgroundPattern.ISOMETRIC, spacingPx = 48f)
        val iso = GridSnapper.snapWorld(75f, 115f, isoBg)
        val s = 48f
        // All 3 isometric shader dot products must be exact integer multiples of spacing s
        val k1 = iso.x / s
        val k2 = (0.5f * iso.x + 0.8660254f * iso.y) / s
        val k3 = (-0.5f * iso.x + 0.8660254f * iso.y) / s
        assertEquals(kotlin.math.round(k1), k1, 1e-3f)
        assertEquals(kotlin.math.round(k2), k2, 1e-3f)
        assertEquals(kotlin.math.round(k3), k3, 1e-3f)
    }

    @Test
    fun `partial eraser splits straight line cleanly with exact interpolated endpoints`() {
        val line = Stroke(
            id = Ulid.next(9000L),
            brush = BrushSpec.defaultFor(ToolType.LINE), // 5.5px
            points = listOf(
                StrokePoint(0f, 0f, pressure = 0.2f),
                StrokePoint(200f, 0f, pressure = 1.0f),
            ),
        )
        // Erase a 20px-radius disc centered at (100, 0)
        val result = PartialEraser.eraseCapsule(line, 100f, 0f, 100f, 0f, eraserRadius = 20f)
        assertTrue("Expected stroke to be split", result != null && result.size == 2)
        val left = result!![0]
        val right = result[1]
        assertNotEquals(line.id, left.id)
        assertNotEquals(line.id, right.id)
        assertNotEquals(left.id, right.id)
        assertEquals(0f, left.points.first().x, 1e-3f)
        assertTrue("Left fragment should end before 80", left.points.last().x < 80f && left.points.last().x > 75f)
        assertTrue("Right fragment should start after 120", right.points.first().x > 120f && right.points.first().x < 125f)
        assertEquals(200f, right.points.last().x, 1e-3f)
        // Pressure is smoothly interpolated at the cut boundary
        assertTrue(left.points.last().pressure > 0.4f && left.points.last().pressure < 0.6f)
        assertTrue(right.points.first().pressure > 0.6f && right.points.first().pressure < 0.8f)
    }

    @Test
    fun `partial eraser sweeps fast capsule across perpendicular stroke without skipping`() {
        val vertical = Stroke(
            id = Ulid.next(9100L),
            brush = BrushSpec.defaultFor(ToolType.PEN),
            points = listOf(StrokePoint(100f, 0f), StrokePoint(100f, 200f)),
        )
        // Neither capsule endpoint (0, 100) nor (200, 100) is near x=100, yet the swept capsule crosses it!
        assertTrue(vertical.hitTestCapsule(0f, 100f, 200f, 100f, eraserRadius = 10f))
        val fragments = PartialEraser.eraseCapsule(vertical, 0f, 100f, 200f, 100f, eraserRadius = 10f)
        assertTrue("Expected 2 fragments from fast cross-swipe", fragments != null && fragments.size == 2)
        assertEquals(0f, fragments!![0].points.first().y, 1e-3f)
        assertTrue(fragments[0].points.last().y < 90f)
        assertTrue(fragments[1].points.first().y > 110f)
        assertEquals(200f, fragments[1].points.last().y, 1e-3f)
    }

    @Test
    fun `partial eraser returns null when untouched and empty list when fully erased`() {
        val stroke = Stroke(
            id = Ulid.next(9200L),
            brush = BrushSpec.defaultFor(ToolType.PEN),
            points = listOf(StrokePoint(0f, 0f), StrokePoint(20f, 0f)),
        )
        assertEquals(null, PartialEraser.eraseCapsule(stroke, 100f, 100f, 120f, 120f, eraserRadius = 15f))
        val wiped = PartialEraser.eraseCapsule(stroke, 10f, 0f, 10f, 0f, eraserRadius = 30f)
        assertEquals(emptyList<Stroke>(), wiped)
    }

    @Test
    fun `partial eraser carves hole out of bucket fill stroke while keeping outer fill intact`() {
        val fill = Stroke(
            id = Ulid.next(9300L),
            brush = BrushSpec.defaultFor(ToolType.FILL, 0xFF2F66D0.toInt()),
            points = listOf(StrokePoint(0f, 0f), StrokePoint(200f, 200f)),
            bounds = WorldRect(0f, 0f, 200f, 200f),
        )
        val carved = PartialEraser.eraseCapsule(fill, 100f, 100f, 100f, 100f, eraserRadius = 25f)
        assertTrue("Expected single carved fill stroke", carved != null && carved.size == 1)
        val remaining = carved!![0]
        assertEquals(ToolType.FILL, remaining.brush.tool)
        assertFalse("Center hole must be erased", remaining.hitTest(100f, 100f, eraserRadius = 0f))
        assertTrue("Outer corners must remain filled", remaining.hitTest(10f, 10f, eraserRadius = 0f))
        assertTrue("Opposite corner must remain filled", remaining.hitTest(190f, 190f, eraserRadius = 0f))

        // Erasing the entire fill returns emptyList
        val wiped = PartialEraser.eraseCapsule(fill, 100f, 100f, 100f, 100f, eraserRadius = 200f)
        assertEquals(emptyList<Stroke>(), wiped)
    }

    @Test
    fun `replace strokes command supports undo, redo, and persistence roundtrip`() {
        var doc = Document.createNew("Partial Erase Undo", CanvasMode.Infinite, nowMs = 9400L)
        val layerId = doc.primaryStrokeLayer().id
        val stack = CommandStack()

        val orig = Stroke(
            id = Ulid.next(9401L),
            brush = BrushSpec.defaultFor(ToolType.LINE),
            points = listOf(StrokePoint(0f, 0f), StrokePoint(200f, 0f)),
        )
        doc = stack.execute(doc, DocumentCommand.AddStroke(layerId, orig), nowMs = 9401L).first
        val parts = PartialEraser.eraseCapsule(orig, 100f, 0f, 100f, 0f, eraserRadius = 15f)!!
        assertEquals(2, parts.size)

        val (afterCut, cutDelta) = stack.execute(
            doc,
            DocumentCommand.ReplaceStrokes(layerId, listOf(orig.id), parts),
            nowMs = 9402L,
        )
        doc = afterCut
        assertEquals(parts.map { it.id }.toSet(), doc.visibleStrokes().map { it.id }.toSet())
        assertEquals(listOf(orig.id), cutDelta.addedTombstones)
        assertEquals(parts.map { it.id }, cutDelta.addedStrokes.map { it.id })

        // Persist and restore undo stack
        val encoded = DocumentCodec.encodeUndoStack(doc.undoStack)
        val restoredStack = CommandStack().apply { restore(DocumentCodec.decodeUndoStack(encoded)) }

        doc = restoredStack.undo(doc, nowMs = 9403L)!!.first
        assertEquals(listOf(orig.id), doc.visibleStrokes().map { it.id })

        doc = restoredStack.redo(doc, nowMs = 9404L)!!.first
        assertEquals(parts.map { it.id }.toSet(), doc.visibleStrokes().map { it.id }.toSet())
    }

    @Test
    fun `svg generator omits paper rect when transparent background is requested`() {
        var doc = Document.createNew("Transparent SVG", CanvasMode.Fixed(800, 600), nowMs = 9500L)
        val stroke = Stroke(
            id = Ulid.next(9501L),
            brush = BrushSpec.defaultFor(ToolType.PEN, 0xFFD93848.toInt()),
            points = listOf(StrokePoint(10f, 10f), StrokePoint(100f, 100f)),
        )
        doc = doc.updateStrokeLayer(doc.primaryStrokeLayer().id) { it.copy(strokes = listOf(stroke)) }

        val opaqueSvg = DocumentPreviewGenerator.generateSvg(doc, AppTheme.LIGHT, transparentBackground = false).decodeToString()
        val transparentSvg = DocumentPreviewGenerator.generateSvg(doc, AppTheme.LIGHT, transparentBackground = true).decodeToString()

        assertTrue(opaqueSvg.contains("fill=\"#FAF8F5\""))
        assertFalse(transparentSvg.contains("fill=\"#FAF8F5\""))
        assertTrue(transparentSvg.contains("stroke=\"#D93848\""))
    }

    @Test
    fun `color sampler composites paper, fills, and translucent strokes in render order`() {
        var doc = Document.createNew("Sampler", CanvasMode.Infinite, nowMs = 9600L)
        val layerId = doc.primaryStrokeLayer().id
        val paper = doc.meta.background.resolvePaperArgb(AppTheme.LIGHT)

        // Empty spot returns paper color
        assertEquals(paper, ColorSampler.sampleColor(doc, 0f, 0f, AppTheme.LIGHT))

        // Add opaque fill behind an opaque stroke and a 50% translucent stroke on top
        val fill = Stroke(
            id = Ulid.next(9601L),
            brush = BrushSpec.defaultFor(ToolType.FILL, 0xFF0000FF.toInt()),
            points = listOf(StrokePoint(0f, 0f), StrokePoint(100f, 100f)),
            bounds = WorldRect(0f, 0f, 100f, 100f),
        )
        val redPen = Stroke(
            id = Ulid.next(9602L),
            brush = BrushSpec.defaultFor(ToolType.PEN, 0xFFFF0000.toInt()).copy(sizeWorldPx = 20f, opacity = 1f),
            points = listOf(StrokePoint(10f, 50f), StrokePoint(90f, 50f)),
        )
        val halfWhite = Stroke(
            id = Ulid.next(9603L),
            brush = BrushSpec.defaultFor(ToolType.MARKER, 0xFFFFFFFF.toInt()).copy(sizeWorldPx = 20f, opacity = 0.5f),
            points = listOf(StrokePoint(50f, 10f), StrokePoint(50f, 90f)),
        )
        doc = doc.updateStrokeLayer(layerId) { it.copy(strokes = listOf(fill, redPen, halfWhite)) }

        // Inside fill only -> blue
        assertEquals(0xFF0000FF.toInt(), ColorSampler.sampleColor(doc, 10f, 10f, AppTheme.LIGHT))
        // On red stroke over blue fill -> red
        assertEquals(0xFFFF0000.toInt(), ColorSampler.sampleColor(doc, 20f, 50f, AppTheme.LIGHT))
        // Intersection of red stroke + 50% white marker -> pink (~#FF8080)
        val blended = ColorSampler.sampleColor(doc, 50f, 50f, AppTheme.LIGHT)
        val r = (blended ushr 16) and 0xFF
        val g = (blended ushr 8) and 0xFF
        val b = blended and 0xFF
        assertEquals(255, r)
        assertTrue("Expected ~128 green, got $g", g in 126..130)
        assertTrue("Expected ~128 blue, got $b", b in 126..130)
    }

    @Test
    fun `legacy app settings json decodes with defaults for new v02 fields`() {
        val legacyJson = """{"appTheme":"black","stylusOnlyDefault":true}"""
        val decoded = DocumentCodec.compactJson.decodeFromString<AppSettings>(legacyJson)
        assertEquals(AppTheme.BLACK, decoded.appTheme)
        assertTrue(decoded.stylusOnlyDefault)
        assertEquals(StylusButtonAction.ERASER, decoded.stylusButtonAction)
        assertTrue(decoded.multiFingerTapGestures)
        assertTrue(decoded.longPressEyedropper)
        assertFalse(decoded.leftHandedUi)
    }

    @Test
    fun `pdf vertical layout centers mixed page sizes and roundtrips through document codec`() {
        val pdfSource = PdfSourceInfo.buildVerticalLayout(
            originalFileName = "lecture_notes.pdf",
            pageSizesPt = listOf(
                595f to 842f, // A4 portrait -> 1190 x 1684 world px at 144 DPI
                842f to 595f, // A4 landscape -> 1684 x 1190 world px at 144 DPI
            ),
            worldDpi = 144,
            pageGapWorld = 48f,
        )
        assertEquals(2, pdfSource.pageCount)
        val p0 = pdfSource.pageAt(0)!!
        val p1 = pdfSource.pageAt(1)!!
        assertEquals(1190f, p0.width, 1e-2f)
        assertEquals(1684f, p0.height, 1e-2f)
        assertEquals(1684f, p1.width, 1e-2f)
        assertEquals(1190f, p1.height, 1e-2f)
        // Narrower portrait page is horizontally centered relative to the wider landscape page
        assertEquals((1684f - 1190f) * 0.5f, p0.left, 1e-2f)
        assertEquals(0f, p1.left, 1e-2f)
        assertEquals(1684f + 48f, p1.top, 1e-2f)
        assertEquals(0, pdfSource.pageIndexAtY(500f))
        assertEquals(1, pdfSource.pageIndexAtY(p1.top + 100f))
        assertEquals(p0, pdfSource.pageContaining(p0.left + 50f, 50f))
        assertEquals(null, pdfSource.pageContaining(p0.left + 50f, p0.bottom + 10f))

        val doc = Document.createNew(
            title = "Lecture Notes",
            canvasMode = CanvasMode.Pdf(pdfSource),
            background = CanvasBackground(pattern = BackgroundPattern.BLANK),
            nowMs = 9700L,
        )
        val encoded = DocumentCodec.encodeDocumentMeta(doc.meta)
        val decoded = DocumentCodec.decodeDocumentMeta(encoded)
        assertEquals(doc.meta, decoded)

        val readme = DocumentPreviewGenerator.generateDocumentReadme(doc).decodeToString()
        assertTrue(readme.contains("PDF Document (2 pages"))
        assertTrue(readme.contains("lecture_notes.pdf"))
        val svg = DocumentPreviewGenerator.generateSvg(doc).decodeToString()
        assertTrue(svg.startsWith("<svg "))
        assertTrue(svg.contains("fill=\"#FFFFFF\""))
    }

    @Test
    fun `color sampler and bucket fill respect pdf page rects`() {
        val pdfSource = PdfSourceInfo.buildVerticalLayout(
            originalFileName = "sheet.pdf",
            pageSizesPt = listOf(400f to 300f), // 800 x 600 world px
        )
        var doc = Document.createNew(
            title = "Sheet",
            canvasMode = CanvasMode.Pdf(pdfSource),
            background = CanvasBackground(pattern = BackgroundPattern.BLANK),
            nowMs = 9800L,
        )
        // Inside PDF page -> white paper even in Dark app theme
        assertEquals(0xFFFFFFFF.toInt(), ColorSampler.sampleColor(doc, 100f, 100f, AppTheme.DARK))
        // Outside PDF page -> surround color
        assertEquals(
            doc.meta.background.resolveSurroundArgb(AppTheme.DARK),
            ColorSampler.sampleColor(doc, -100f, 100f, AppTheme.DARK),
        )

        // Bucket fill outside page returns OutsideCanvas
        val fillBrush = BrushSpec.defaultFor(ToolType.FILL, 0xFF2F66D0.toInt())
        assertEquals(BucketFillResult.OutsideCanvas, BucketFillEngine.floodFill(doc, -50f, 50f, fillBrush))

        // Bucket fill inside drawn box on page succeeds
        val layerId = doc.primaryStrokeLayer().id
        val box = Stroke(
            brush = BrushSpec.defaultFor(ToolType.PEN),
            points = listOf(
                StrokePoint(50f, 50f),
                StrokePoint(250f, 50f),
                StrokePoint(250f, 250f),
                StrokePoint(50f, 250f),
                StrokePoint(50f, 50f),
            ),
        )
        doc = DocumentCommand.AddStroke(layerId, box).apply(doc, 9801L).first
        val res = BucketFillEngine.floodFill(doc, 150f, 150f, fillBrush)
        assertTrue("Expected Success inside box on PDF page, got $res", res is BucketFillResult.Success)
    }
}
