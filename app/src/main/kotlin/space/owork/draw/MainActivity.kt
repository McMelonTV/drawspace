package space.owork.draw

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import space.owork.draw.engine.AppTheme
import space.owork.draw.engine.CanvasBackground
import space.owork.draw.ui.CanvasScreen
import space.owork.draw.ui.GlassPill
import space.owork.draw.ui.SettingsScreen
import space.owork.draw.ui.WorkspaceScreen
import space.owork.draw.ui.theme.DrawspaceTheme
import space.owork.draw.ui.theme.LocalGlass

class MainActivity : ComponentActivity() {
    private val viewModel: DrawspaceViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            handleIncomingPdfIntent(intent)
        }

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            val useDarkSystemIcons = remember(state.appTheme, state.activeDocument, state.showSettings) {
                val doc = state.activeDocument
                if (!state.showSettings && doc != null) {
                    val bgArgb = if (doc.canvasMode.bounds != null) {
                        doc.meta.background.resolveSurroundArgb(state.appTheme)
                    } else {
                        doc.meta.background.resolvePaperArgb(state.appTheme)
                    }
                    !CanvasBackground.isColorDark(bgArgb)
                } else {
                    state.appTheme == AppTheme.LIGHT
                }
            }
            val immersiveZen = state.zenMode && state.activeDocument != null && !state.showSettings
            LaunchedEffect(useDarkSystemIcons, immersiveZen) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = useDarkSystemIcons
                controller.isAppearanceLightNavigationBars = useDarkSystemIcons
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (immersiveZen) {
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }

            var pendingSvgTransparent by remember { mutableStateOf(false) }
            val saveSvgLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("image/svg+xml"),
            ) { uri ->
                if (uri != null) {
                    viewModel.exportActiveDocumentSvgToUri(uri, pendingSvgTransparent)
                }
            }
            val openPdfLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) {
                    viewModel.importPdfFromUri(uri)
                }
            }
            val savePdfLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/pdf"),
            ) { uri ->
                if (uri != null) {
                    viewModel.exportActiveDocumentPdfToUri(uri)
                }
            }

            LaunchedEffect(state.pendingShare) {
                val payload = state.pendingShare ?: return@LaunchedEffect
                ExportHelper.launchShareSheet(this@MainActivity, payload)
                viewModel.consumePendingShare()
            }

            DrawspaceTheme(appTheme = state.appTheme) {
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(state.snackbarMessage) {
                    val msg = state.snackbarMessage ?: return@LaunchedEffect
                    snackbarHostState.showSnackbar(msg)
                    viewModel.consumeSnackbar()
                }

                BackHandler(enabled = state.showSettings) {
                    viewModel.closeSettings()
                }
                BackHandler(enabled = state.zenMode && !state.showSettings) {
                    viewModel.exitZenMode()
                }
                BackHandler(enabled = state.activeDocument != null && !state.showSettings && !state.zenMode) {
                    viewModel.closeDocumentToWorkspace()
                }

                Scaffold(
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.padding(
                                bottom = if (state.activeDocument != null && !state.showSettings && !state.zenMode) 78.dp else 16.dp,
                            ),
                        ) { data ->
                            val p = LocalGlass.current
                            GlassPill(shape = CircleShape) {
                                Text(
                                    text = data.visuals.message,
                                    color = p.text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                )
                            }
                        }
                    },
                ) { _ ->
                    Box(Modifier.fillMaxSize()) {
                        when {
                            state.isLoading -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }

                            state.activeDocument != null -> {
                                CanvasScreen(
                                    state = state,
                                    onBack = viewModel::closeDocumentToWorkspace,
                                    onOpenSettings = viewModel::openSettings,
                                    onRename = viewModel::renameActiveDocument,
                                    onSelectTool = viewModel::selectTool,
                                    onSelectEraserMode = viewModel::setEraserMode,
                                    onSelectColor = viewModel::selectColor,
                                    onAddSwatch = viewModel::addColorToPalette,
                                    onRemoveSwatch = viewModel::removeSwatchAt,
                                    onResetPalette = viewModel::resetPaletteToDefaults,
                                    onSizeChange = viewModel::updateBrushSize,
                                    onOpacityChange = viewModel::updateBrushOpacity,
                                    onToggleFingerDrawing = viewModel::toggleFingerDrawing,
                                    onToggleSnapLineAngles = viewModel::toggleSnapLineAngles,
                                    onToggleSnapLineToGrid = viewModel::toggleSnapLineToGrid,
                                    onToggleHidePattern = viewModel::toggleHidePatternTemporarily,
                                    onCycleLockMode = viewModel::cycleLockMode,
                                    onUpdateBackground = viewModel::updateCanvasBackground,
                                    onUndo = viewModel::undo,
                                    onRedo = viewModel::redo,
                                    onStrokeCommitted = viewModel::onStrokeCommitted,
                                    onStrokesErased = viewModel::onStrokesErased,
                                    onBucketFillRequested = viewModel::onBucketFillRequested,
                                    onCameraChanged = viewModel::onCameraChanged,
                                    onPdfPageChanged = viewModel::onPdfPageChanged,
                                    onSaveSnapshot = viewModel::saveNamedSnapshot,
                                    onRestoreCheckpoint = viewModel::restoreCheckpoint,
                                    onRequestCheckpointPreview = viewModel::loadCheckpointPreview,
                                    onToggleZenMode = viewModel::toggleZenMode,
                                    onExitZenMode = viewModel::exitZenMode,
                                    onSavePngToPhotos = viewModel::saveActiveDocumentPngToPhotos,
                                    onSharePng = viewModel::shareActiveDocumentPng,
                                    onSaveSvg = { transparent ->
                                        pendingSvgTransparent = transparent
                                        saveSvgLauncher.launch(viewModel.suggestedSvgFilename())
                                    },
                                    onShareSvg = viewModel::shareActiveDocumentSvg,
                                    onSavePdf = {
                                        savePdfLauncher.launch(viewModel.suggestedPdfFilename())
                                    },
                                    onSharePdf = viewModel::shareActiveDocumentPdf,
                                )
                            }

                            else -> {
                                WorkspaceScreen(
                                    state = state,
                                    onOpenSettings = viewModel::openSettings,
                                    onOpenDocument = viewModel::openDocument,
                                    onCreateDocument = viewModel::createAndOpenDocument,
                                    onImportPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                                    onRequestPdfThumbnail = viewModel::requestPdfThumbnail,
                                    onDeleteDocument = viewModel::deleteDocument,
                                )
                            }
                        }

                        // Overlay Settings on top so CanvasScreen keeps its GL context & VBOs warm underneath!
                        if (state.showSettings) {
                            SettingsScreen(
                                settings = state.settings,
                                onBack = viewModel::closeSettings,
                                onUpdateSettings = viewModel::updateSettings,
                            )
                        }

                        if (state.isImportingPdf) {
                            val p = LocalGlass.current
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.35f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassPill(shape = CircleShape) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = p.text,
                                        )
                                        Text(
                                            text = androidx.compose.ui.res.stringResource(R.string.importing_pdf),
                                            color = p.text,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingPdfIntent(intent)
    }

    override fun onStop() {
        viewModel.onAppBackgrounded()
        super.onStop()
    }

    private fun handleIncomingPdfIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
        if (uri != null) {
            viewModel.importPdfFromUri(uri)
        }
    }
}
