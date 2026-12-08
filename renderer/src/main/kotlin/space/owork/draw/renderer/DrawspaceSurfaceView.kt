package space.owork.draw.renderer

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.graphics.lowlatency.BufferInfo
import androidx.graphics.lowlatency.GLFrontBufferedRenderer
import androidx.graphics.opengl.egl.EGLManager
import space.owork.draw.engine.AntiAliasingMode
import space.owork.draw.engine.AppSettings
import space.owork.draw.engine.AppTheme
import space.owork.draw.engine.BrushSpec
import space.owork.draw.engine.CameraLocks
import space.owork.draw.engine.CanvasBackground
import space.owork.draw.engine.CanvasMode
import space.owork.draw.engine.ColorSampler
import space.owork.draw.engine.Document
import space.owork.draw.engine.EraserMode
import space.owork.draw.engine.PartialEraser
import space.owork.draw.engine.Stroke
import space.owork.draw.engine.StrokePoint
import space.owork.draw.engine.StrokeSmoothingLevel
import space.owork.draw.engine.StylusButtonAction
import space.owork.draw.engine.ViewportCamera
import space.owork.draw.engine.WorldPoint
import space.owork.draw.engine.WorldRect
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Low-latency OpenGL ES 3.0 drawing surface built on Jetpack `GLFrontBufferedRenderer`.
 *
 * Active wet strokes render directly into the hardware front buffer (with motion prediction),
 * and committed strokes + backdrop render into the multi-buffered layer with GPU VBO caching.
 */
class DrawspaceSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs) {

    interface Listener {
        fun onStrokeCommitted(stroke: Stroke)
        fun onStrokesErased(removedStrokeIds: List<String>, replacementStrokes: List<Stroke>)
        fun onBucketFillRequested(worldX: Float, worldY: Float, brush: BrushSpec, visibleWorldBounds: WorldRect?)
        fun onCameraChanged(camera: ViewportCamera)
        fun onPdfPageChanged(pageIndex: Int) {}
        fun onTwoFingerTapUndo() {}
        fun onThreeFingerTapRedo() {}
        fun onFourFingerTapZen() {}
        fun onStylusButtonUndo() {}
        fun onEyedropperUpdate(screenX: Float, screenY: Float, colorArgb: Int) {}
        fun onEyedropperFinished(commit: Boolean) {}
    }

    private data class SceneSnapshot(
        val document: Document? = null,
        val pendingStrokes: List<Stroke> = emptyList(),
        val activePartialStrokes: List<Stroke> = emptyList(),
        val pendingErasedIds: Set<String> = emptySet(),
    )

    private val sceneRef = AtomicReference(SceneSnapshot())
    private val pdfFileRef = AtomicReference<Pair<String, File>?>(null)
    private val pdfSessionRef = AtomicReference<PdfPageSession?>(null)
    private var lastReportedPdfPageIndex = -1
    private val cameraRef = AtomicReference(ViewportCamera())
    private val cameraLocksRef = AtomicReference(CameraLocks())
    private val brushRef = AtomicReference(BrushSpec.defaultFor(space.owork.draw.engine.ToolType.PEN))
    private val eraserBrushRef = AtomicReference(BrushSpec.defaultFor(space.owork.draw.engine.ToolType.ERASER))
    private val eraserModeRef = AtomicReference(EraserMode.STROKE)
    private val stylusButtonActionRef = AtomicReference(StylusButtonAction.ERASER)
    private val themeRef = AtomicReference(AppTheme.DARK)
    private val aaModeRef = AtomicReference(AntiAliasingMode.HIGH)
    private val smoothingRef = AtomicReference(StrokeSmoothingLevel.LOW)
    @Volatile
    private var roundTurnsAndEndsEnabled = true
    @Volatile
    private var pressureEraserEnabled = true
    @Volatile
    private var pressureEraserThresholdValue = AppSettings.DEFAULT_PRESSURE_ERASER_THRESHOLD
    @Volatile
    private var multiFingerTapGesturesEnabled = true
    @Volatile
    private var longPressEyedropperEnabled = true
    @Volatile
    private var snapLineAnglesEnabled = false
    @Volatile
    private var snapLineToGridEnabled = false
    @Volatile
    private var hidePatternEnabled = false
    @Volatile
    private var allowFingerDraw = true
    @Volatile
    private var listener: Listener? = null

    private val erasedInGesture = LinkedHashSet<String>()
    private val partialWorkingStrokes = LinkedHashMap<String, Stroke>()
    private var gestureCandidates: List<Stroke>? = null
    private var gestureEraserMode: EraserMode? = null
    private var hasInitializedCameraForDocId: String? = null

    private val glEngine = DrawspaceGlEngine()
    private val liveMesh = IncrementalLiveMesh()
    private val eraserCursorRef = AtomicReference<CanvasCursor?>(null)
    private val multiBufferRenderPending = AtomicBoolean(false)
    private var hasFrontBufferStroke = false
    private val density = resources.displayMetrics.density
    private var frontBufferedRenderer: GLFrontBufferedRenderer<Unit>? = null

    private val rendererCallback = object : GLFrontBufferedRenderer.Callback<Unit> {
        override fun onDrawFrontBufferedLayer(
            eglManager: EGLManager,
            width: Int,
            height: Int,
            bufferInfo: BufferInfo,
            transform: FloatArray,
            param: Unit,
        ) {
            val doc = sceneRef.get().document ?: return
            glEngine.drawLiveMesh(
                bufferWidth = bufferInfo.width,
                bufferHeight = bufferInfo.height,
                bufferTransform = transform,
                camera = cameraRef.get(),
                docBounds = if (doc.meta.canvasMode is CanvasMode.Pdf) null else doc.meta.canvasMode.bounds,
                liveMesh = liveMesh,
                antiAliasing = aaModeRef.get(),
            )
        }

        override fun onDrawMultiBufferedLayer(
            eglManager: EGLManager,
            width: Int,
            height: Int,
            bufferInfo: BufferInfo,
            transform: FloatArray,
            params: Collection<Unit>,
        ) {
            multiBufferRenderPending.set(false)
            val snap = sceneRef.get()
            val doc = snap.document ?: return
            val camera = cameraRef.get()
            val pending = snap.pendingStrokes
            val partial = snap.activePartialStrokes
            val combinedPending = when {
                partial.isEmpty() -> pending
                pending.isEmpty() -> partial
                else -> pending + partial
            }
            glEngine.drawFullScene(
                logicalWidth = width,
                logicalHeight = height,
                bufferWidth = bufferInfo.width,
                bufferHeight = bufferInfo.height,
                destFrameBufferId = bufferInfo.frameBufferId,
                bufferTransform = transform,
                document = doc,
                pdfSession = pdfSessionRef.get(),
                pendingStrokes = combinedPending,
                pendingErasedIds = snap.pendingErasedIds,
                camera = camera,
                appTheme = themeRef.get(),
                antiAliasing = aaModeRef.get(),
                hidePattern = hidePatternEnabled,
            )
            // Draw the eraser cursor in the same multi-buffered pass as the erased strokes so
            // it never blinks when the multi-buffered layer commits or tears on the front buffer.
            val cursor = eraserCursorRef.get() ?: return
            glEngine.drawEraserCursor(
                bufferWidth = bufferInfo.width,
                bufferHeight = bufferInfo.height,
                bufferTransform = transform,
                camera = camera,
                centerWorldX = cursor.worldX,
                centerWorldY = cursor.worldY,
                radiusWorld = cursor.radiusWorld,
                density = density,
            )
        }
    }

    private val inputRouter = StylusInputRouter(
        hostView = this,
        callbacks = object : StylusInputRouter.Callbacks {
            override fun currentCamera(): ViewportCamera = cameraRef.get()
            override fun currentCameraLocks(): CameraLocks = cameraLocksRef.get()
            override fun currentBrush(): BrushSpec = brushRef.get()
            override fun currentEraserBrush(): BrushSpec = eraserBrushRef.get()
            override fun currentSmoothing(): StrokeSmoothingLevel = smoothingRef.get()
            override fun roundTurnsAndEnds(): Boolean = roundTurnsAndEndsEnabled
            override fun pressureEraser(): Boolean = pressureEraserEnabled
            override fun pressureEraserThreshold(): Float = pressureEraserThresholdValue
            override fun stylusButtonAction(): StylusButtonAction = stylusButtonActionRef.get()
            override fun multiFingerTapGestures(): Boolean = multiFingerTapGesturesEnabled
            override fun longPressEyedropper(): Boolean = longPressEyedropperEnabled
            override fun snapLineAngles(): Boolean = snapLineAnglesEnabled
            override fun snapLineToGrid(): Boolean = snapLineToGridEnabled
            override fun currentBackground(): CanvasBackground = sceneRef.get().document?.meta?.background ?: CanvasBackground()
            override fun allowFingerDrawing(): Boolean = allowFingerDraw

            override fun onActiveStrokeUpdated(
                brush: BrushSpec,
                points: List<StrokePoint>,
                predictedPoints: List<StrokePoint>,
            ) {
                liveMesh.update(
                    brush = brush,
                    points = points,
                    predictedPoints = predictedPoints,
                    zoom = cameraRef.get().zoom,
                )
                hasFrontBufferStroke = true
                frontBufferedRenderer?.renderFrontBufferedLayer(Unit)
            }

            override fun onActiveStrokeCommitted(stroke: Stroke) {
                // Keep liveMesh intact until commit() atomically swaps the multi-buffered layer and
                // hides the front buffer; resetting it early lets a trailing front-buffer frame clear
                // the wet stroke to transparent before commit() finishes (causing a 1-frame flash).
                sceneRef.updateAndGet { it.copy(pendingStrokes = it.pendingStrokes + stroke) }
                listener?.onStrokeCommitted(stroke)
                val renderer = frontBufferedRenderer
                if (hasFrontBufferStroke && renderer != null) {
                    hasFrontBufferStroke = false
                    multiBufferRenderPending.set(true)
                    renderer.commit()
                } else {
                    hasFrontBufferStroke = false
                    requestFullRedraw()
                }
            }

            override fun onActiveStrokeCanceled() {
                hasFrontBufferStroke = false
                liveMesh.reset()
                frontBufferedRenderer?.cancel()
            }

            override fun onEraseSamples(points: List<WorldPoint>, eraserRadiusWorld: Float) {
                if (points.isEmpty()) return
                val tip = points.last()
                eraserCursorRef.set(CanvasCursor(tip.x, tip.y, eraserRadiusWorld))

                val snap = sceneRef.get()
                val doc = snap.document ?: return
                val mode = gestureEraserMode ?: eraserModeRef.get().also { gestureEraserMode = it }
                val candidates = gestureCandidates ?: run {
                    val visible = doc.visibleStrokes()
                    val pending = snap.pendingStrokes
                    val list = if (pending.isEmpty()) {
                        visible
                    } else {
                        val seen = HashSet<String>(visible.size + pending.size)
                        val combined = ArrayList<Stroke>(visible.size + pending.size)
                        for (s in visible) {
                            if (seen.add(s.id)) combined.add(s)
                        }
                        for (s in pending) {
                            if (seen.add(s.id)) combined.add(s)
                        }
                        combined
                    }
                    gestureCandidates = list
                    list
                }

                val segmentCount = if (points.size == 1) 1 else points.lastIndex
                var changed = false

                for (segIdx in 0 until segmentCount) {
                    val p0 = points[segIdx]
                    val p1 = if (points.size == 1) p0 else points[segIdx + 1]

                    if (mode == EraserMode.STROKE) {
                        for (s in candidates) {
                            if (s.id !in erasedInGesture &&
                                s.hitTestCapsule(p0.x, p0.y, p1.x, p1.y, eraserRadiusWorld)
                            ) {
                                erasedInGesture.add(s.id)
                                changed = true
                            }
                        }
                    } else {
                        // First carve any fragments already created earlier in this gesture
                        if (partialWorkingStrokes.isNotEmpty()) {
                            val existingFragments = partialWorkingStrokes.entries.toList()
                            for ((fragId, frag) in existingFragments) {
                                val carved = PartialEraser.eraseCapsule(
                                    frag,
                                    p0.x,
                                    p0.y,
                                    p1.x,
                                    p1.y,
                                    eraserRadiusWorld,
                                )
                                if (carved != null) {
                                    partialWorkingStrokes.remove(fragId)
                                    for (nextFrag in carved) {
                                        partialWorkingStrokes[nextFrag.id] = nextFrag
                                    }
                                    changed = true
                                }
                            }
                        }
                        // Then carve any untouched original strokes
                        for (s in candidates) {
                            if (s.id in erasedInGesture) continue
                            val carved = PartialEraser.eraseCapsule(
                                s,
                                p0.x,
                                p0.y,
                                p1.x,
                                p1.y,
                                eraserRadiusWorld,
                            )
                            if (carved != null) {
                                erasedInGesture.add(s.id)
                                for (frag in carved) {
                                    partialWorkingStrokes[frag.id] = frag
                                }
                                changed = true
                            }
                        }
                    }
                }

                if (changed) {
                    // Show erased/carved result immediately on GPU, then emit 1 single undoable batch on lift.
                    val gestureSnapshot = erasedInGesture.toSet()
                    val partialSnapshot = if (mode == EraserMode.PARTIAL) partialWorkingStrokes.values.toList() else null
                    sceneRef.updateAndGet { snap ->
                        snap.copy(
                            pendingErasedIds = snap.pendingErasedIds + gestureSnapshot,
                            activePartialStrokes = partialSnapshot ?: snap.activePartialStrokes,
                        )
                    }
                }
                // Coalesced multi-buffered redraw updates the cursor ring and carved strokes in lockstep.
                requestFullRedraw()
            }

            override fun onEraseFinished() {
                val hadCursor = eraserCursorRef.getAndSet(null) != null
                gestureEraserMode = null
                gestureCandidates = null
                if (erasedInGesture.isNotEmpty()) {
                    val removedIds = erasedInGesture.toList()
                    val replacements = partialWorkingStrokes.values.toList()
                    erasedInGesture.clear()
                    partialWorkingStrokes.clear()
                    sceneRef.updateAndGet { snap ->
                        snap.copy(
                            pendingStrokes = if (replacements.isEmpty()) snap.pendingStrokes else snap.pendingStrokes + replacements,
                            activePartialStrokes = emptyList(),
                        )
                    }
                    listener?.onStrokesErased(removedIds, replacements)
                } else {
                    partialWorkingStrokes.clear()
                    sceneRef.updateAndGet { snap ->
                        if (snap.activePartialStrokes.isEmpty()) snap else snap.copy(activePartialStrokes = emptyList())
                    }
                }
                if (hadCursor) {
                    requestFullRedraw()
                }
            }

            override fun onBucketFillTap(worldX: Float, worldY: Float, brush: BrushSpec) {
                val visible = if (width > 0 && height > 0) {
                    cameraRef.get().visibleWorldBounds(width.toFloat(), height.toFloat())
                } else {
                    null
                }
                listener?.onBucketFillRequested(worldX, worldY, brush, visible)
            }

            override fun onCameraGesture(newCamera: ViewportCamera) {
                cameraRef.set(newCamera)
                listener?.onCameraChanged(newCamera)
                reportCurrentPdfPage(newCamera)
                requestFullRedraw()
            }

            override fun onTwoFingerTapUndo() {
                listener?.onTwoFingerTapUndo()
            }

            override fun onThreeFingerTapRedo() {
                listener?.onThreeFingerTapRedo()
            }

            override fun onFourFingerTapZen() {
                listener?.onFourFingerTapZen()
            }

            override fun onStylusButtonUndo() {
                listener?.onStylusButtonUndo()
            }

            override fun onEyedropperSample(screenX: Float, screenY: Float, worldX: Float, worldY: Float) {
                val doc = sceneRef.get().document ?: return
                val zoom = cameraRef.get().zoom.coerceAtLeast(0.25f)
                val color = ColorSampler.sampleColor(
                    document = doc,
                    worldX = worldX,
                    worldY = worldY,
                    appTheme = themeRef.get(),
                    extraRadiusWorld = 3.5f / zoom,
                )
                listener?.onEyedropperUpdate(screenX, screenY, color)
            }

            override fun onEyedropperFinished(commit: Boolean) {
                listener?.onEyedropperFinished(commit)
            }
        },
    )

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setDocument(document: Document) {
        val prevSnap = sceneRef.get()
        val current = prevSnap.document
        if (current === document) return

        val isNewDoc = current?.id != document.id
        val nextSnap: SceneSnapshot
        if (isNewDoc) {
            erasedInGesture.clear()
            partialWorkingStrokes.clear()
            gestureCandidates = null
            gestureEraserMode = null
            lastReportedPdfPageIndex = -1
            if (document.meta.canvasMode !is CanvasMode.Pdf) {
                pdfFileRef.set(null)
                pdfSessionRef.getAndSet(null)?.close()
            }
            nextSnap = SceneSnapshot(document = document)
            sceneRef.set(nextSnap)
        } else {
            val committedIds = document.primaryStrokeLayer().strokes.mapTo(HashSet()) { it.id }
            val tombstones = document.primaryStrokeLayer().tombstones
            val clearErased = erasedInGesture.isEmpty()
            nextSnap = sceneRef.updateAndGet { snap ->
                val nextPending = if (snap.pendingStrokes.isEmpty()) {
                    snap.pendingStrokes
                } else {
                    snap.pendingStrokes.filterNot { it.id in committedIds }
                }
                val nextErased = if (snap.pendingErasedIds.isEmpty() || !clearErased) {
                    snap.pendingErasedIds
                } else {
                    snap.pendingErasedIds.filterNotTo(HashSet()) { it in tombstones }
                }
                snap.copy(
                    document = document,
                    pendingStrokes = nextPending,
                    pendingErasedIds = nextErased,
                )
            }
        }
        if (isNewDoc && width > 0 && height > 0) {
            fitDocumentToViewport(document)
        }

        // Skip redundant multi-buffered redraw when Compose is merely catching up to strokes/erasures
        // that commit() or onEraseSamples() already rendered via pendingStrokes/pendingErasedIds.
        val needsRedraw = isNewDoc || !sceneMatchesPendingSnapshot(prevSnap, nextSnap)
        if (needsRedraw) {
            requestFullRedraw()
        }
    }

    private fun sceneMatchesPendingSnapshot(
        prevSnap: SceneSnapshot,
        nextSnap: SceneSnapshot,
    ): Boolean {
        val previousDoc = prevSnap.document ?: return false
        val nextDoc = nextSnap.document ?: return false
        if (previousDoc.meta.canvasMode != nextDoc.meta.canvasMode) return false
        if (previousDoc.meta.background != nextDoc.meta.background) return false
        if (prevSnap.activePartialStrokes.isNotEmpty() || nextSnap.activePartialStrokes.isNotEmpty()) return false

        val prevVisible = previousDoc.visibleStrokes()
        val prevIds = HashSet<String>(prevVisible.size + prevSnap.pendingStrokes.size)
        for (s in prevVisible) {
            if (s.id !in prevSnap.pendingErasedIds) prevIds.add(s.id)
        }
        for (s in prevSnap.pendingStrokes) {
            if (s.id !in prevSnap.pendingErasedIds) prevIds.add(s.id)
        }

        val nextVisible = nextDoc.visibleStrokes()
        val nextIds = HashSet<String>(nextVisible.size + nextSnap.pendingStrokes.size)
        for (s in nextVisible) {
            if (s.id !in nextSnap.pendingErasedIds) nextIds.add(s.id)
        }
        for (s in nextSnap.pendingStrokes) {
            if (s.id !in nextSnap.pendingErasedIds) nextIds.add(s.id)
        }
        return prevIds == nextIds
    }

    fun setPdfFile(documentId: String, file: File?) {
        if (file == null || !file.isFile) {
            pdfFileRef.set(null)
            pdfSessionRef.getAndSet(null)?.close()
            return
        }
        val currentBinding = pdfFileRef.get()
        val currentSession = pdfSessionRef.get()
        if (currentBinding != null &&
            currentBinding.first == documentId &&
            currentBinding.second.absolutePath == file.absolutePath &&
            currentSession != null
        ) {
            return
        }
        pdfFileRef.set(documentId to file)
        val nextSession = PdfPageSession(documentId, file) { requestFullRedraw() }
        pdfSessionRef.getAndSet(nextSession)?.close()
        requestFullRedraw()
    }

    fun jumpToPdfPage(pageIndex: Int) {
        val doc = sceneRef.get().document ?: return
        val pdfMode = doc.meta.canvasMode as? CanvasMode.Pdf ?: return
        val page = pdfMode.source.pageAt(pageIndex) ?: return
        if (width <= 0 || height <= 0) return
        val cam = ViewportCamera.fitBounds(page.bounds, width.toFloat(), height.toFloat(), paddingPx = 88f)
        cameraRef.set(cam)
        listener?.onCameraChanged(cam)
        lastReportedPdfPageIndex = page.pageIndex
        listener?.onPdfPageChanged(page.pageIndex)
        requestFullRedraw()
    }

    fun setBrush(brush: BrushSpec) {
        brushRef.set(brush)
    }

    /** Eraser used by the stylus eraser end and the press-and-hold pressure eraser. */
    fun setEraserBrush(brush: BrushSpec) {
        eraserBrushRef.set(brush)
    }

    fun setEraserMode(mode: EraserMode) {
        eraserModeRef.set(mode)
    }

    fun setAppTheme(theme: AppTheme) {
        val prev = themeRef.getAndSet(theme)
        if (prev != theme) {
            requestFullRedraw()
        }
    }

    fun setAntiAliasing(mode: AntiAliasingMode) {
        val prev = aaModeRef.getAndSet(mode)
        if (prev != mode) {
            requestFullRedraw()
        }
    }

    fun setStrokeSmoothing(level: StrokeSmoothingLevel) {
        smoothingRef.set(level)
    }

    fun setRoundTurnsAndEnds(enabled: Boolean) {
        roundTurnsAndEndsEnabled = enabled
    }

    fun setPressureEraser(enabled: Boolean, threshold: Float) {
        pressureEraserEnabled = enabled
        pressureEraserThresholdValue = threshold
    }

    fun setStylusButtonAction(action: StylusButtonAction) {
        stylusButtonActionRef.set(action)
    }

    fun setMultiFingerTapGestures(enabled: Boolean) {
        multiFingerTapGesturesEnabled = enabled
    }

    fun setLongPressEyedropper(enabled: Boolean) {
        longPressEyedropperEnabled = enabled
    }

    fun setSnapLineAngles(enabled: Boolean) {
        snapLineAnglesEnabled = enabled
    }

    fun setSnapLineToGrid(enabled: Boolean) {
        snapLineToGridEnabled = enabled
    }

    fun setHidePattern(hidden: Boolean) {
        if (hidePatternEnabled != hidden) {
            hidePatternEnabled = hidden
            requestFullRedraw()
        }
    }

    fun setAllowFingerDrawing(enabled: Boolean) {
        allowFingerDraw = enabled
    }

    fun setCameraLocks(locks: CameraLocks) {
        cameraLocksRef.set(locks)
    }

    fun resetRotation() {
        val current = cameraRef.get()
        if (current.rotationRad == 0f || width <= 0 || height <= 0) return
        val next = current.applyTransform(
            pivotScreenX = width * 0.5f,
            pivotScreenY = height * 0.5f,
            panDeltaX = 0f,
            panDeltaY = 0f,
            zoomFactor = 1f,
            rotationDeltaRad = -current.rotationRad,
        )
        cameraRef.set(next)
        listener?.onCameraChanged(next)
        requestFullRedraw()
    }

    fun fitToView() {
        val doc = sceneRef.get().document ?: return
        if (width <= 0 || height <= 0) return
        val pdfMode = doc.meta.canvasMode as? CanvasMode.Pdf
        if (pdfMode != null) {
            val center = cameraRef.get().screenToWorld(width * 0.5f, height * 0.5f)
            val pageIdx = pdfMode.source.pageIndexAtY(center.y)
            jumpToPdfPage(pageIdx)
            return
        }
        fitDocumentToViewport(doc)
        requestFullRedraw()
    }

    fun requestFullRedraw() {
        val renderer = frontBufferedRenderer ?: return
        if (multiBufferRenderPending.compareAndSet(false, true)) {
            renderer.renderMultiBufferedLayer(emptyList())
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val doc = sceneRef.get().document
        if (doc != null && w > 0 && h > 0) {
            if (hasInitializedCameraForDocId != doc.id) {
                fitDocumentToViewport(doc)
            }
            requestFullRedraw()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        multiBufferRenderPending.set(false)
        hasFrontBufferStroke = false
        if (pdfSessionRef.get() == null) {
            pdfFileRef.get()?.let { (docId, file) ->
                if (file.isFile) {
                    pdfSessionRef.set(PdfPageSession(docId, file) { requestFullRedraw() })
                }
            }
        }
        frontBufferedRenderer = GLFrontBufferedRenderer(this, rendererCallback)
        if (sceneRef.get().document != null) {
            requestFullRedraw()
        }
    }

    override fun onDetachedFromWindow() {
        multiBufferRenderPending.set(false)
        hasFrontBufferStroke = false
        pdfSessionRef.getAndSet(null)?.close()
        val renderer = frontBufferedRenderer
        frontBufferedRenderer = null
        renderer?.execute {
            glEngine.release()
        }
        renderer?.release(cancelPending = false)
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = inputRouter.onTouchEvent(event)

    override fun onHoverEvent(event: MotionEvent): Boolean =
        inputRouter.onHoverEvent(event) || super.onHoverEvent(event)

    private fun fitDocumentToViewport(doc: Document) {
        hasInitializedCameraForDocId = doc.id
        val pdfMode = doc.meta.canvasMode as? CanvasMode.Pdf
        val bounds = if (pdfMode != null) {
            pdfMode.source.firstPageBounds()
        } else {
            doc.contentBounds()
        }
        val cam = if (bounds != null && !bounds.isEmpty) {
            ViewportCamera.fitBounds(bounds, width.toFloat(), height.toFloat(), paddingPx = 88f)
        } else {
            ViewportCamera.centeredOnOrigin(width.toFloat(), height.toFloat(), zoom = 1f)
        }
        cameraRef.set(cam)
        listener?.onCameraChanged(cam)
        reportCurrentPdfPage(cam)
    }

    private fun reportCurrentPdfPage(camera: ViewportCamera) {
        val doc = sceneRef.get().document ?: return
        val pdfMode = doc.meta.canvasMode as? CanvasMode.Pdf ?: return
        if (width <= 0 || height <= 0) return
        val centerWorld = camera.screenToWorld(width * 0.5f, height * 0.5f)
        val pageIdx = pdfMode.source.pageIndexAtY(centerWorld.y)
        if (pageIdx != lastReportedPdfPageIndex) {
            lastReportedPdfPageIndex = pageIdx
            listener?.onPdfPageChanged(pageIdx)
        }
    }
}

private class CanvasCursor(val worldX: Float, val worldY: Float, val radiusWorld: Float)
