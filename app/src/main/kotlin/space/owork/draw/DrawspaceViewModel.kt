package space.owork.draw

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import space.owork.draw.engine.AppSettings
import space.owork.draw.engine.AppTheme
import space.owork.draw.engine.BackgroundPattern
import space.owork.draw.engine.BrushSpec
import space.owork.draw.engine.BucketFillEngine
import space.owork.draw.engine.BucketFillResult
import space.owork.draw.engine.CameraLocks
import space.owork.draw.engine.CanvasBackground
import space.owork.draw.engine.CanvasLockMode
import space.owork.draw.engine.CanvasMode
import space.owork.draw.engine.ColorPalette
import space.owork.draw.engine.ColorSwatch
import space.owork.draw.engine.CommandStack
import space.owork.draw.engine.Document
import space.owork.draw.engine.DocumentCodec
import space.owork.draw.engine.DocumentCommand
import space.owork.draw.engine.DocumentDelta
import space.owork.draw.engine.EraserMode
import space.owork.draw.engine.Stroke
import space.owork.draw.engine.ToolType
import space.owork.draw.engine.ViewportCamera
import space.owork.draw.engine.WorldRect
import space.owork.draw.renderer.PdfFileTools
import space.owork.draw.storage.CheckpointInfo
import space.owork.draw.storage.DocumentSummary
import space.owork.draw.storage.GitWorkspaceStore
import space.owork.draw.storage.VariationInfo
import space.owork.draw.storage.WorkspaceStore
import java.io.File

data class AppUiState(
    val isLoading: Boolean = true,
    val isImportingPdf: Boolean = false,
    val showSettings: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val documents: List<DocumentSummary> = emptyList(),
    val variations: List<VariationInfo> = emptyList(),
    val activeDocument: Document? = null,
    val activePdfFile: File? = null,
    val currentPdfPageIndex: Int = 0,
    val pdfThumbnails: Map<String, ImageBitmap> = emptyMap(),
    val activeTool: ToolType = ToolType.PEN,
    val activeColorArgb: Int = DEFAULT_DARK_INK,
    val toolBrushes: Map<ToolType, BrushSpec> = defaultToolBrushes(),
    val palette: ColorPalette = ColorPalette(),
    val allowFingerDrawing: Boolean = true,
    val snapLineAngles: Boolean = false,
    val snapLineToGrid: Boolean = false,
    val hidePatternTemporarily: Boolean = false,
    val lockMode: CanvasLockMode = CanvasLockMode.UNLOCKED,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val cameraZoom: Float = 1f,
    val cameraRotationRad: Float = 0f,
    val history: List<CheckpointInfo> = emptyList(),
    val historyPreviews: Map<String, DocumentSummary> = emptyMap(),
    val zenMode: Boolean = false,
    val saveStatus: String = "Saved",
    val pendingShare: SharePayload? = null,
    val snackbarMessage: String? = null,
) {
    val appTheme: AppTheme get() = settings.appTheme
    val effectiveCameraLocks: CameraLocks get() = lockMode.toCameraLocks(lockPan = settings.lockPan)

    val activeBrush: BrushSpec
        get() {
            val base = toolBrushes[activeTool] ?: BrushSpec.defaultFor(activeTool)
            return if (activeTool == ToolType.ERASER) base else base.copy(colorArgb = activeColorArgb)
        }

    /** The user's eraser settings, used for the stylus eraser end and press-and-hold erasing. */
    val eraserBrush: BrushSpec
        get() = toolBrushes[ToolType.ERASER] ?: BrushSpec.defaultFor(ToolType.ERASER)

    val eraserMode: EraserMode get() = settings.eraserMode

    companion object {
        const val DEFAULT_LIGHT_INK: Int = 0xFF181A1F.toInt()
        const val DEFAULT_DARK_INK: Int = 0xFFF7F7F5.toInt()

        fun defaultToolBrushes(): Map<ToolType, BrushSpec> =
            ToolType.entries.associateWith { BrushSpec.defaultFor(it) }
    }
}

class DrawspaceViewModel(application: Application) : AndroidViewModel(application) {
    private val res get() = getApplication<Application>().resources
    private val prefs = application.getSharedPreferences("drawspace_prefs", Context.MODE_PRIVATE)
    private val workspaceDir = File(application.filesDir, "workspaces/default")
    private val exportDir = File(application.filesDir, "exports")
    private val importStagingDir = File(application.cacheDir, "pdf_import_staging")
    private val store: WorkspaceStore = GitWorkspaceStore(workspaceDir)

    private val commandStack = CommandStack()
    private val pendingDeltas = ArrayList<DocumentDelta>()
    private val inFlightPreviewIds = HashSet<String>()
    private val inFlightPdfThumbnailIds = HashSet<String>()
    private val sessionDocuments = HashMap<String, Document>()
    private val resolvedPdfFiles = HashMap<String, File>()
    private var strokesSinceCheckpoint = 0
    private var hasDirtyBackground = false
    private var walFlushJob: Job? = null
    private var idleCheckpointJob: Job? = null
    private var backgroundSaveJob: Job? = null

    private val initialSettings = loadSavedSettings()
    private val _uiState = MutableStateFlow(
        AppUiState(
            saveStatus = res.getString(R.string.saved),
            settings = initialSettings,
            allowFingerDrawing = !initialSettings.stylusOnlyDefault,
            lockMode = initialSettings.defaultLockMode,
            activeColorArgb = if (initialSettings.appTheme == AppTheme.LIGHT) {
                AppUiState.DEFAULT_LIGHT_INK
            } else {
                AppUiState.DEFAULT_DARK_INK
            },
        ),
    )
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    private val initJob: Job = viewModelScope.launch {
        store.initialize()
        val savedPalette = store.loadWorkspacePalette()
        _uiState.update { it.copy(palette = savedPalette) }
        refreshWorkspace()
        _uiState.update { it.copy(isLoading = false) }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettings = false) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        _uiState.update { state ->
            val prev = state.settings
            val next = transform(prev)
            saveSettings(next)

            val nextAllowFinger = if (next.stylusOnlyDefault != prev.stylusOnlyDefault) {
                !next.stylusOnlyDefault
            } else {
                state.allowFingerDrawing
            }
            val nextLockMode = if (next.defaultLockMode != prev.defaultLockMode) {
                next.defaultLockMode
            } else {
                state.lockMode
            }
            val nextInk = adaptInkColor(state.activeColorArgb, state.activeDocument, next.appTheme)

            state.copy(
                settings = next,
                allowFingerDrawing = nextAllowFinger,
                lockMode = nextLockMode,
                activeColorArgb = nextInk,
            )
        }
    }

    fun createAndOpenDocument(title: String, mode: CanvasMode) {
        val s = _uiState.value.settings
        val bg = CanvasBackground(
            canvasTheme = null,
            pattern = s.defaultPattern,
            spacingPx = s.defaultPatternSpacingPx,
        )
        // Enter canvas immediately (0ms) and persist creation commit asynchronously.
        val doc = Document.createNew(title = title.trim().ifEmpty { res.getString(R.string.unnamed_sketch) }, canvasMode = mode, background = bg)
        sessionDocuments[doc.id] = doc
        commandStack.clear()
        strokesSinceCheckpoint = 0
        openDocumentSync(doc)

        viewModelScope.launch {
            store.checkpoint(doc, label = res.getString(R.string.create_sketch, doc.title), isNamedSnapshot = true)
            refreshWorkspace()
            val history = store.listHistory(doc.id)
            _uiState.update { st -> if (st.activeDocument?.id == doc.id) st.copy(history = history) else st }
        }
    }

    fun importPdfFromUri(uri: Uri) {
        if (_uiState.value.isImportingPdf) return
        viewModelScope.launch {
            initJob.join()
            if (_uiState.value.activeDocument != null) {
                checkpointIfDirty(label = null, isNamed = false)
            }
            _uiState.update { it.copy(isImportingPdf = true, showSettings = false) }
            runCatching {
                val staged = withContext(Dispatchers.IO) {
                    PdfImportHelper.stagePdfFromUri(getApplication(), uri, importStagingDir)
                }
                try {
                    val doc = store.importPdfDocument(
                        title = staged.title,
                        pdfFile = staged.stagedFile,
                        pdfSource = staged.sourceInfo,
                        background = CanvasBackground(
                            canvasTheme = null,
                            pattern = BackgroundPattern.BLANK,
                        ),
                    )
                    val assetFile = store.resolveDocumentAsset(doc.id, staged.sourceInfo.assetName)
                    doc to assetFile
                } finally {
                    staged.stagedFile.delete()
                }
            }.onSuccess { (doc, assetFile) ->
                if (assetFile != null) {
                    resolvedPdfFiles[doc.id] = assetFile
                }
                sessionDocuments[doc.id] = doc
                strokesSinceCheckpoint = 0
                refreshWorkspace()
                openDocumentSync(doc, preloadedPdfFile = assetFile)
                val pageCount = (doc.canvasMode as? CanvasMode.Pdf)?.source?.pageCount ?: 1
                _uiState.update {
                    it.copy(
                        isImportingPdf = false,
                        snackbarMessage = res.getQuantityString(R.plurals.imported_pdf, pageCount, pageCount, doc.title),
                    )
                }
            }.onFailure { err ->
                val msg = when (err) {
                    is SecurityException -> res.getString(R.string.pdf_password_unsupported)
                    else -> res.getString(R.string.pdf_import_failed, err.message ?: res.getString(R.string.unreadable_file))
                }
                _uiState.update { it.copy(isImportingPdf = false, snackbarMessage = msg) }
            }
        }
    }

    fun requestPdfThumbnail(documentId: String, assetName: String) {
        if (documentId in _uiState.value.pdfThumbnails || !inFlightPdfThumbnailIds.add(documentId)) return
        viewModelScope.launch {
            try {
                val file = resolvedPdfFiles[documentId]?.takeIf { it.isFile }
                    ?: store.resolveDocumentAsset(documentId, assetName)?.also { resolvedPdfFiles[documentId] = it }
                if (file != null) {
                    val imageBitmap = withContext(Dispatchers.IO) {
                        PdfFileTools.renderPageBitmap(file, pageIndex = 0, maxDimensionPx = 480)?.asImageBitmap()
                    }
                    if (imageBitmap != null) {
                        _uiState.update { state ->
                            state.copy(pdfThumbnails = state.pdfThumbnails + (documentId to imageBitmap))
                        }
                    }
                }
            } catch (_: Throwable) {
                // Non-fatal: card gracefully falls back to white page silhouette.
            } finally {
                inFlightPdfThumbnailIds.remove(documentId)
            }
        }
    }

    fun onPdfPageChanged(pageIndex: Int) {
        if (_uiState.value.currentPdfPageIndex == pageIndex) return
        _uiState.update { it.copy(currentPdfPageIndex = pageIndex) }
    }

    fun openDocument(documentId: String) {
        // Fast path: if already in memory this session, enter CanvasScreen synchronously on this frame!
        sessionDocuments[documentId]?.let { cached ->
            strokesSinceCheckpoint = 0
            openDocumentSync(cached)
            return
        }
        viewModelScope.launch {
            val doc = store.loadDocument(documentId)
            sessionDocuments[doc.id] = doc
            strokesSinceCheckpoint = 0
            openDocumentSync(doc)
        }
    }

    fun renameActiveDocument(newTitle: String) {
        viewModelScope.launch {
            val doc = _uiState.value.activeDocument ?: return@launch
            val cleaned = newTitle.trim().ifEmpty { res.getString(R.string.unnamed_sketch) }
            if (cleaned == doc.title) return@launch
            val renamed = doc.copy(meta = doc.meta.copy(title = cleaned, updatedAtMs = System.currentTimeMillis()))
            sessionDocuments[renamed.id] = renamed
            _uiState.update { it.copy(activeDocument = renamed, saveStatus = res.getString(R.string.saving)) }
            store.checkpoint(renamed, label = res.getString(R.string.renamed, cleaned), isNamedSnapshot = false)
            val history = store.listHistory(renamed.id)
            _uiState.update { it.copy(history = history, saveStatus = res.getString(R.string.saved)) }
        }
    }

    fun closeDocumentToWorkspace() {
        val closingDoc = _uiState.value.activeDocument
        val needsCheckpoint = strokesSinceCheckpoint > 0 || pendingDeltas.isNotEmpty() || hasDirtyBackground
        walFlushJob?.cancel()
        idleCheckpointJob?.cancel()
        backgroundSaveJob?.cancel()
        pendingDeltas.clear()
        strokesSinceCheckpoint = 0
        hasDirtyBackground = false
        commandStack.clear()
        inFlightPreviewIds.clear()

        // Immediately update the workspace gallery card and return to Workspace with zero UI wait.
        _uiState.update { state ->
            val updatedDocs = if (closingDoc != null) {
                val visible = closingDoc.visibleStrokes()
                val freshSummary = DocumentSummary(
                    meta = closingDoc.meta,
                    strokeCount = visible.size,
                    hasUncommittedChanges = false,
                    previewStrokes = visible,
                    contentBounds = closingDoc.contentBounds(),
                )
                (listOf(freshSummary) + state.documents.filterNot { it.meta.id == closingDoc.id })
                    .sortedByDescending { it.meta.updatedAtMs }
            } else {
                state.documents
            }
            state.copy(
                activeDocument = null,
                activePdfFile = null,
                currentPdfPageIndex = 0,
                documents = updatedDocs,
                zenMode = false,
                canUndo = false,
                canRedo = false,
                history = emptyList(),
                historyPreviews = emptyMap(),
            )
        }

        // Persist the checkpoint safely on our serialized Git background queue.
        if (closingDoc != null && needsCheckpoint) {
            viewModelScope.launch {
                store.checkpoint(closingDoc, label = null, isNamedSnapshot = false)
            }
        }
    }

    fun deleteDocument(documentId: String) {
        sessionDocuments.remove(documentId)
        resolvedPdfFiles.remove(documentId)
        _uiState.update { state ->
            state.copy(
                documents = state.documents.filterNot { it.meta.id == documentId },
                pdfThumbnails = state.pdfThumbnails - documentId,
            )
        }
        viewModelScope.launch {
            store.deleteDocument(documentId)
        }
    }

    fun updateCanvasBackground(transform: (CanvasBackground) -> CanvasBackground) {
        val doc = _uiState.value.activeDocument ?: return
        val nextBg = transform(doc.meta.background)
        val appTheme = _uiState.value.appTheme
        val updated = doc.copy(
            meta = doc.meta.copy(
                background = nextBg,
                backgroundArgb = nextBg.resolvePaperArgb(appTheme),
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
        sessionDocuments[updated.id] = updated
        _uiState.update { state ->
            state.copy(
                activeDocument = updated,
                activeColorArgb = adaptInkColor(state.activeColorArgb, updated, appTheme),
                hidePatternTemporarily = if (nextBg.pattern != doc.meta.background.pattern) false else state.hidePatternTemporarily,
                saveStatus = res.getString(R.string.autosaving),
            )
        }
        hasDirtyBackground = true
        backgroundSaveJob?.cancel()
        backgroundSaveJob = viewModelScope.launch {
            delay(800L)
            val latest = _uiState.value.activeDocument ?: return@launch
            hasDirtyBackground = false
            store.checkpoint(latest, label = res.getString(R.string.updated_canvas_background), isNamedSnapshot = false)
            val history = store.listHistory(latest.id)
            _uiState.update { it.copy(history = history, saveStatus = res.getString(R.string.saved)) }
        }
    }

    fun selectTool(tool: ToolType) {
        _uiState.update { it.copy(activeTool = tool) }
    }

    fun setEraserMode(mode: EraserMode) {
        _uiState.update { state ->
            if (state.settings.eraserMode == mode) return@update state
            val updatedSettings = state.settings.copy(eraserMode = mode)
            saveSettings(updatedSettings)
            state.copy(settings = updatedSettings)
        }
    }

    fun selectColor(argb: Int) {
        _uiState.update { state ->
            val nextTool = if (state.activeTool == ToolType.ERASER) ToolType.PEN else state.activeTool
            state.copy(activeColorArgb = argb, activeTool = nextTool)
        }
    }

    fun addColorToPalette(argb: Int) {
        val current = _uiState.value.palette
        if (current.swatches.any { it.argb == argb }) {
            _uiState.update { it.copy(snackbarMessage = res.getString(R.string.color_already_in_palette)) }
            return
        }
        val hex = "#%06X".format(argb and 0xFFFFFF)
        val updated = current.copy(swatches = current.swatches + ColorSwatch(hex, argb))
        persistPalette(updated)
    }

    fun removeSwatchAt(index: Int) {
        val current = _uiState.value.palette
        if (current.swatches.size <= 1 || index !in current.swatches.indices) return
        val updated = current.copy(swatches = current.swatches.filterIndexed { i, _ -> i != index })
        persistPalette(updated)
    }

    fun resetPaletteToDefaults() {
        persistPalette(ColorPalette())
    }

    private fun persistPalette(palette: ColorPalette) {
        _uiState.update { it.copy(palette = palette) }
        viewModelScope.launch {
            store.saveWorkspacePalette(palette)
        }
    }

    fun updateBrushSize(sizeWorldPx: Float) {
        _uiState.update { state ->
            val current = state.toolBrushes[state.activeTool] ?: BrushSpec.defaultFor(state.activeTool)
            val updated = state.toolBrushes + (state.activeTool to current.copy(sizeWorldPx = sizeWorldPx))
            state.copy(toolBrushes = updated)
        }
    }

    fun updateBrushOpacity(opacity: Float) {
        _uiState.update { state ->
            val current = state.toolBrushes[state.activeTool] ?: BrushSpec.defaultFor(state.activeTool)
            val updated = state.toolBrushes + (state.activeTool to current.copy(opacity = opacity))
            state.copy(toolBrushes = updated)
        }
    }

    fun toggleFingerDrawing() {
        _uiState.update { it.copy(allowFingerDrawing = !it.allowFingerDrawing) }
    }

    fun toggleSnapLineAngles() {
        _uiState.update { state ->
            val next = !state.snapLineAngles
            state.copy(snapLineAngles = next, snapLineToGrid = if (next) false else state.snapLineToGrid)
        }
    }

    fun toggleSnapLineToGrid() {
        _uiState.update { state ->
            val next = !state.snapLineToGrid
            state.copy(snapLineToGrid = next, snapLineAngles = if (next) false else state.snapLineAngles)
        }
    }

    fun toggleHidePatternTemporarily() {
        _uiState.update { it.copy(hidePatternTemporarily = !it.hidePatternTemporarily) }
    }

    fun cycleLockMode() {
        _uiState.update { state ->
            val nextMode = state.lockMode.next()
            val updatedSettings = state.settings.copy(defaultLockMode = nextMode)
            saveSettings(updatedSettings)
            state.copy(
                lockMode = nextMode,
                settings = updatedSettings,
                snackbarMessage = res.getString(R.string.canvas_mode, res.labelFor(nextMode)),
            )
        }
    }

    fun onCameraChanged(camera: ViewportCamera) {
        val current = _uiState.value
        val prevZoomPct = kotlin.math.round(current.cameraZoom * 100f).toInt()
        val nextZoomPct = kotlin.math.round(camera.zoom * 100f).toInt()
        val prevRotated = kotlin.math.abs(current.cameraRotationRad) > 0.02f
        val nextRotated = kotlin.math.abs(camera.rotationRad) > 0.02f
        // Avoid triggering Compose recompositions at 90Hz during pure pan when HUD indicators haven't changed.
        if (prevZoomPct == nextZoomPct && prevRotated == nextRotated) return
        _uiState.update { it.copy(cameraZoom = camera.zoom, cameraRotationRad = camera.rotationRad) }
    }

    fun onStrokeCommitted(stroke: Stroke) {
        val doc = _uiState.value.activeDocument ?: return
        val layerId = doc.primaryStrokeLayer().id
        val (nextDoc, delta) = commandStack.execute(doc, DocumentCommand.AddStroke(layerId, stroke))
        applyMutation(nextDoc, delta)
    }

    fun onStrokesErased(removedStrokeIds: List<String>, replacementStrokes: List<Stroke> = emptyList()) {
        if (removedStrokeIds.isEmpty() && replacementStrokes.isEmpty()) return
        val doc = _uiState.value.activeDocument ?: return
        val layerId = doc.primaryStrokeLayer().id
        val command = if (replacementStrokes.isEmpty()) {
            DocumentCommand.EraseStrokes(layerId, removedStrokeIds)
        } else {
            DocumentCommand.ReplaceStrokes(
                layerId = layerId,
                removedStrokeIds = removedStrokeIds,
                addedStrokes = replacementStrokes,
            )
        }
        val (nextDoc, delta) = commandStack.execute(doc, command)
        applyMutation(nextDoc, delta)
    }

    fun onBucketFillRequested(
        worldX: Float,
        worldY: Float,
        brush: BrushSpec,
        visibleWorldBounds: WorldRect?,
    ) {
        val docSnapshot = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                BucketFillEngine.floodFill(
                    document = docSnapshot,
                    worldX = worldX,
                    worldY = worldY,
                    fillBrush = brush,
                    visibleWorldBounds = visibleWorldBounds,
                )
            }
            when (result) {
                is BucketFillResult.Success -> {
                    val latest = _uiState.value.activeDocument ?: return@launch
                    if (latest.id != docSnapshot.id) return@launch
                    val layerId = latest.primaryStrokeLayer().id
                    val (nextDoc, delta) = commandStack.execute(latest, DocumentCommand.AddStroke(layerId, result.stroke))
                    applyMutation(nextDoc, delta)
                }

                BucketFillResult.OpenRegion -> {
                    // On an infinite canvas, tapping an open background fills the entire canvas background (undoable!).
                    val latest = _uiState.value.activeDocument ?: return@launch
                    if (latest.id != docSnapshot.id) return@launch
                    val prevPaper = latest.meta.background.customPaperColorArgb
                    val cmd = DocumentCommand.SetPaperColor(
                        previousCustomPaperArgb = prevPaper,
                        newCustomPaperArgb = brush.colorArgb,
                    )
                    val (nextDoc, delta) = commandStack.execute(latest, cmd)
                    hasDirtyBackground = true
                    applyMutation(nextDoc, delta)
                }

                BucketFillResult.AlreadyFilled,
                BucketFillResult.OutsideCanvas -> Unit
            }
        }
    }

    fun undo() {
        val doc = _uiState.value.activeDocument ?: return
        val result = commandStack.undo(doc) ?: return
        applyMutation(result.first, result.second)
    }

    fun redo() {
        val doc = _uiState.value.activeDocument ?: return
        val result = commandStack.redo(doc) ?: return
        applyMutation(result.first, result.second)
    }

    fun loadCheckpointPreview(checkpointId: String) {
        val docId = _uiState.value.activeDocument?.id ?: return
        if (checkpointId in _uiState.value.historyPreviews || !inFlightPreviewIds.add(checkpointId)) return
        viewModelScope.launch {
            runCatching {
                val snapDoc = store.loadDocumentAtCheckpoint(docId, checkpointId)
                val visible = snapDoc.visibleStrokes()
                DocumentSummary(
                    meta = snapDoc.meta,
                    strokeCount = visible.size,
                    hasUncommittedChanges = false,
                    previewStrokes = visible,
                    contentBounds = snapDoc.contentBounds(),
                )
            }.onSuccess { summary ->
                _uiState.update { state ->
                    if (state.activeDocument?.id != docId) state
                    else state.copy(historyPreviews = state.historyPreviews + (checkpointId to summary))
                }
            }
            inFlightPreviewIds.remove(checkpointId)
        }
    }

    fun saveNamedSnapshot(label: String) {
        viewModelScope.launch {
            val doc = _uiState.value.activeDocument ?: return@launch
            walFlushJob?.cancel()
            idleCheckpointJob?.cancel()
            pendingDeltas.clear()
            strokesSinceCheckpoint = 0
            _uiState.update { it.copy(saveStatus = res.getString(R.string.saving_snapshot)) }
            store.checkpoint(doc, label = label.ifBlank { res.getString(R.string.snapshot) }, isNamedSnapshot = true)
            val history = store.listHistory(doc.id)
            _uiState.update {
                it.copy(
                    history = history,
                    saveStatus = res.getString(R.string.snapshot_saved),
                    snackbarMessage = res.getString(R.string.saved_snapshot, label),
                )
            }
        }
    }

    fun restoreCheckpoint(checkpoint: CheckpointInfo) {
        viewModelScope.launch {
            val currentDoc = _uiState.value.activeDocument ?: return@launch
            val restored = store.loadDocumentAtCheckpoint(currentDoc.id, checkpoint.id)
            sessionDocuments[restored.id] = restored
            commandStack.restore(restored.undoStack)
            pendingDeltas.clear()
            strokesSinceCheckpoint = 0
            store.checkpoint(restored, label = res.getString(R.string.restore_checkpoint, checkpoint.label), isNamedSnapshot = false)
            val history = store.listHistory(restored.id)
            _uiState.update {
                it.copy(
                    activeDocument = restored,
                    canUndo = commandStack.canUndo,
                    canRedo = commandStack.canRedo,
                    history = history,
                    saveStatus = res.getString(R.string.restored),
                    snackbarMessage = res.getString(R.string.restored_name, checkpoint.label),
                )
            }
        }
    }

    fun createVariation(name: String) {
        viewModelScope.launch {
            checkpointIfDirty(label = null, isNamed = false)
            runCatching { store.createVariation(name, switchToIt = true) }
                .onSuccess { v ->
                    refreshWorkspace()
                    _uiState.update { it.copy(snackbarMessage = res.getString(R.string.switched_variation, v.name)) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(snackbarMessage = err.message ?: res.getString(R.string.could_not_create_variation)) }
                }
        }
    }

    fun switchVariation(name: String) {
        viewModelScope.launch {
            checkpointIfDirty(label = null, isNamed = false)
            store.switchVariation(name)
            refreshWorkspace()
            _uiState.update { it.copy(snackbarMessage = res.getString(R.string.variation, name)) }
        }
    }

    fun toggleZenMode() {
        _uiState.update { it.copy(zenMode = !it.zenMode) }
    }

    fun exitZenMode() {
        _uiState.update { if (it.zenMode) it.copy(zenMode = false) else it }
    }

    fun suggestedSvgFilename(): String {
        val doc = _uiState.value.activeDocument ?: return "drawspace_sketch.svg"
        return "${ExportHelper.safeFileStem(doc)}.svg"
    }

    fun suggestedPdfFilename(): String {
        val doc = _uiState.value.activeDocument ?: return "drawspace_annotated.pdf"
        return "${ExportHelper.safeFileStem(doc)}_annotated.pdf"
    }

    fun saveActiveDocumentPngToPhotos(transparentBackground: Boolean) {
        viewModelScope.launch {
            val state = _uiState.value
            val doc = state.activeDocument ?: return@launch
            val theme = state.appTheme
            val pdfFile = resolveActivePdfFileOrNull(doc, state.activePdfFile)
            val pageIndex = if (doc.canvasMode is CanvasMode.Pdf) state.currentPdfPageIndex else null
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportHelper.savePngToPhotos(
                        context = getApplication(),
                        document = doc,
                        theme = theme,
                        transparentBackground = transparentBackground,
                        pdfFile = pdfFile,
                        pdfPageIndex = pageIndex,
                    )
                }
            }.onSuccess { name ->
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.saved_path, name)) }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.png_save_failed, err.message ?: res.getString(R.string.unknown_error))) }
            }
        }
    }

    fun shareActiveDocumentPng(transparentBackground: Boolean) {
        viewModelScope.launch {
            val state = _uiState.value
            val doc = state.activeDocument ?: return@launch
            val theme = state.appTheme
            val pdfFile = resolveActivePdfFileOrNull(doc, state.activePdfFile)
            val pageIndex = if (doc.canvasMode is CanvasMode.Pdf) state.currentPdfPageIndex else null
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportHelper.prepareSharePng(
                        context = getApplication(),
                        exportDir = exportDir,
                        document = doc,
                        theme = theme,
                        transparentBackground = transparentBackground,
                        pdfFile = pdfFile,
                        pdfPageIndex = pageIndex,
                    )
                }
            }.onSuccess { payload ->
                _uiState.update { it.copy(pendingShare = payload) }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.png_share_failed, err.message ?: res.getString(R.string.unknown_error))) }
            }
        }
    }

    fun shareActiveDocumentPdf() {
        viewModelScope.launch {
            val state = _uiState.value
            val doc = state.activeDocument ?: return@launch
            val pdfFile = resolveActivePdfFileOrNull(doc, state.activePdfFile)
            if (pdfFile == null) {
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.source_pdf_file_is_unavailable)) }
                return@launch
            }
            _uiState.update { it.copy(saveStatus = res.getString(R.string.exporting_pdf)) }
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportHelper.prepareShareAnnotatedPdf(
                        context = getApplication(),
                        exportDir = exportDir,
                        document = doc,
                        sourcePdfFile = pdfFile,
                    )
                }
            }.onSuccess { payload ->
                _uiState.update { it.copy(pendingShare = payload, saveStatus = res.getString(R.string.saved)) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        saveStatus = res.getString(R.string.saved),
                        snackbarMessage = res.getString(R.string.pdf_share_failed, err.message ?: res.getString(R.string.unknown_error)),
                    )
                }
            }
        }
    }

    fun exportActiveDocumentPdfToUri(uri: Uri) {
        viewModelScope.launch {
            val state = _uiState.value
            val doc = state.activeDocument ?: return@launch
            val pdfFile = resolveActivePdfFileOrNull(doc, state.activePdfFile)
            if (pdfFile == null) {
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.source_pdf_file_is_unavailable)) }
                return@launch
            }
            _uiState.update { it.copy(saveStatus = res.getString(R.string.exporting_pdf)) }
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportHelper.writeAnnotatedPdfToUri(
                        context = getApplication(),
                        uri = uri,
                        document = doc,
                        sourcePdfFile = pdfFile,
                    )
                }
            }.onSuccess {
                _uiState.update { it.copy(saveStatus = res.getString(R.string.saved), snackbarMessage = res.getString(R.string.saved_annotated_pdf)) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        saveStatus = res.getString(R.string.saved),
                        snackbarMessage = res.getString(R.string.pdf_export_failed, err.message ?: res.getString(R.string.unknown_error)),
                    )
                }
            }
        }
    }

    private suspend fun resolveActivePdfFileOrNull(doc: Document, current: File?): File? {
        val pdfMode = doc.canvasMode as? CanvasMode.Pdf ?: return null
        if (current != null && current.isFile) return current
        resolvedPdfFiles[doc.id]?.takeIf { it.isFile }?.let { return it }
        return store.resolveDocumentAsset(doc.id, pdfMode.source.assetName)?.also {
            resolvedPdfFiles[doc.id] = it
        }
    }

    fun shareActiveDocumentSvg(transparentBackground: Boolean) {
        viewModelScope.launch {
            val doc = _uiState.value.activeDocument ?: return@launch
            val theme = _uiState.value.appTheme
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportHelper.prepareShareSvg(
                        context = getApplication(),
                        exportDir = exportDir,
                        document = doc,
                        theme = theme,
                        transparentBackground = transparentBackground,
                    )
                }
            }.onSuccess { payload ->
                _uiState.update { it.copy(pendingShare = payload) }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.svg_share_failed, err.message ?: res.getString(R.string.unknown_error))) }
            }
        }
    }

    fun exportActiveDocumentSvgToUri(uri: Uri, transparentBackground: Boolean) {
        viewModelScope.launch {
            val doc = _uiState.value.activeDocument ?: return@launch
            val theme = _uiState.value.appTheme
            runCatching {
                withContext(Dispatchers.IO) {
                    ExportHelper.writeSvgToUri(
                        context = getApplication(),
                        uri = uri,
                        document = doc,
                        theme = theme,
                        transparentBackground = transparentBackground,
                    )
                }
            }.onSuccess {
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.saved_svg_vector)) }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = res.getString(R.string.svg_save_failed, err.message ?: res.getString(R.string.unknown_error))) }
            }
        }
    }

    fun consumePendingShare() {
        _uiState.update { it.copy(pendingShare = null) }
    }

    fun onAppBackgrounded() {
        viewModelScope.launch {
            checkpointIfDirty(label = null, isNamed = false)
        }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    override fun onCleared() {
        store.close()
        super.onCleared()
    }

    private fun openDocumentSync(doc: Document, preloadedPdfFile: File? = null) {
        sessionDocuments[doc.id] = doc
        commandStack.restore(doc.undoStack)
        inFlightPreviewIds.clear()
        val pdfMode = doc.canvasMode as? CanvasMode.Pdf
        val cachedPdfFile = if (pdfMode != null) {
            preloadedPdfFile ?: resolvedPdfFiles[doc.id]?.takeIf { it.isFile }
        } else {
            null
        }
        // Transition to canvas immediately without blocking on RevWalk history traversal.
        _uiState.update { state ->
            state.copy(
                activeDocument = doc,
                activePdfFile = cachedPdfFile,
                currentPdfPageIndex = 0,
                zenMode = false,
                allowFingerDrawing = !state.settings.stylusOnlyDefault,
                hidePatternTemporarily = false,
                lockMode = state.settings.defaultLockMode,
                activeColorArgb = adaptInkColor(state.activeColorArgb, doc, state.appTheme),
                canUndo = commandStack.canUndo,
                canRedo = commandStack.canRedo,
                history = emptyList(),
                historyPreviews = emptyMap(),
                saveStatus = res.getString(R.string.saved),
            )
        }
        val docId = doc.id
        if (pdfMode != null) {
            if (cachedPdfFile == null) {
                viewModelScope.launch {
                    val file = store.resolveDocumentAsset(docId, pdfMode.source.assetName)
                    if (file != null) {
                        resolvedPdfFiles[docId] = file
                        _uiState.update { state ->
                            if (state.activeDocument?.id == docId) state.copy(activePdfFile = file) else state
                        }
                    }
                }
            }
            requestPdfThumbnail(docId, pdfMode.source.assetName)
        }
        viewModelScope.launch {
            val history = store.listHistory(docId)
            _uiState.update { state ->
                if (state.activeDocument?.id == docId) state.copy(history = history) else state
            }
        }
    }

    private fun applyMutation(nextDoc: Document, delta: DocumentDelta) {
        sessionDocuments[nextDoc.id] = nextDoc
        pendingDeltas.add(delta)
        strokesSinceCheckpoint++
        _uiState.update {
            it.copy(
                activeDocument = nextDoc,
                canUndo = commandStack.canUndo,
                canRedo = commandStack.canRedo,
                saveStatus = res.getString(R.string.autosaving),
            )
        }

        walFlushJob?.cancel()
        walFlushJob = viewModelScope.launch {
            delay(1_200L)
            flushPendingWal(nextDoc.id)
        }

        idleCheckpointJob?.cancel()
        if (strokesSinceCheckpoint >= 40) {
            viewModelScope.launch { checkpointIfDirty(label = null, isNamed = false) }
        } else {
            idleCheckpointJob = viewModelScope.launch {
                delay(25_000L)
                checkpointIfDirty(label = null, isNamed = false)
            }
        }
    }

    private suspend fun flushPendingWal(docId: String) {
        val batch = ArrayList(pendingDeltas)
        pendingDeltas.clear()
        if (batch.isNotEmpty()) {
            store.flushDeltas(docId, batch)
        }
        _uiState.update { it.copy(saveStatus = res.getString(R.string.saved)) }
    }

    private suspend fun checkpointIfDirty(label: String?, isNamed: Boolean) {
        val doc = _uiState.value.activeDocument ?: return
        if (strokesSinceCheckpoint == 0 && pendingDeltas.isEmpty() && !hasDirtyBackground && !isNamed) return
        walFlushJob?.cancel()
        idleCheckpointJob?.cancel()
        backgroundSaveJob?.cancel()
        pendingDeltas.clear()
        strokesSinceCheckpoint = 0
        hasDirtyBackground = false
        store.checkpoint(doc, label = label, isNamedSnapshot = isNamed)
        val history = store.listHistory(doc.id)
        _uiState.update { it.copy(history = history, saveStatus = res.getString(R.string.checkpointed)) }
    }

    private suspend fun refreshWorkspace() {
        val docs = store.listDocuments()
        val variations = store.listVariations()
        _uiState.update { it.copy(documents = docs, variations = variations) }
    }

    private fun adaptInkColor(currentInk: Int, doc: Document?, appTheme: AppTheme): Int {
        // PDF pages are always white paper regardless of app surround theme, so adapt default white ink to dark ink.
        val paperIsDark = if (doc?.canvasMode is CanvasMode.Pdf) {
            false
        } else {
            doc?.meta?.background?.resolvePaperArgb(appTheme)
                ?.let { CanvasBackground.isColorDark(it) }
                ?: (appTheme != AppTheme.LIGHT)
        }
        return when {
            paperIsDark && currentInk == AppUiState.DEFAULT_LIGHT_INK -> AppUiState.DEFAULT_DARK_INK
            !paperIsDark && currentInk == AppUiState.DEFAULT_DARK_INK -> AppUiState.DEFAULT_LIGHT_INK
            else -> currentInk
        }
    }

    private fun loadSavedSettings(): AppSettings {
        val json = prefs.getString(KEY_SETTINGS_JSON, null)
        if (json != null) {
            runCatching { DocumentCodec.compactJson.decodeFromString<AppSettings>(json) }
                .onSuccess { return it }
        }
        // Migrate legacy app_theme key if present
        val legacyTheme = prefs.getString("app_theme", null)
            ?.let { runCatching { AppTheme.valueOf(it) }.getOrNull() }
            ?: AppTheme.DARK
        return AppSettings(appTheme = legacyTheme)
    }

    private fun saveSettings(settings: AppSettings) {
        val encoded = DocumentCodec.compactJson.encodeToString(settings)
        prefs.edit().putString(KEY_SETTINGS_JSON, encoded).apply()
    }

    companion object {
        private const val KEY_SETTINGS_JSON = "app_settings_v1"
    }
}
