package space.owork.draw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.CropLandscape
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import space.owork.draw.AppUiState
import space.owork.draw.R
import space.owork.draw.engine.AppTheme
import space.owork.draw.engine.CanvasMode
import space.owork.draw.storage.DocumentSummary
import space.owork.draw.ui.theme.LocalGlass
import space.owork.draw.ui.theme.glassSurface
import java.text.DateFormat
import java.util.Date

@Composable
fun WorkspaceScreen(
    state: AppUiState,
    onOpenSettings: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onCreateDocument: (String, CanvasMode) -> Unit,
    onImportPdf: () -> Unit,
    onRequestPdfThumbnail: (documentId: String, assetName: String) -> Unit,
    onDeleteDocument: (String) -> Unit,
) {
    val res = LocalResources.current
    val p = LocalGlass.current
    var showNewDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<DocumentSummary?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 28.dp, vertical = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "Drawspace",
                        color = p.text,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.7).sp,
                    )
                    Text(
                        text = res.getQuantityString(R.plurals.sketches, state.documents.size, state.documents.size),
                        color = p.secondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassButton(
                        label = res.getString(R.string.import_pdf),
                        icon = Icons.Outlined.PictureAsPdf,
                        onClick = onImportPdf,
                    )
                    GlassButton(
                        label = res.getString(R.string.quick_infinite),
                        icon = Icons.Outlined.AllInclusive,
                        onClick = { onCreateDocument(res.getString(R.string.unnamed_sketch), CanvasMode.Infinite) },
                    )
                    GlassButton(
                        label = res.getString(R.string.new_sketch),
                        icon = Icons.Outlined.Add,
                        primary = true,
                        onClick = { showNewDialog = true },
                    )
                    GlassIconButton(
                        icon = Icons.Outlined.Settings,
                        contentDescription = res.getString(R.string.settings),
                        size = 40.dp,
                        onClick = onOpenSettings,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            if (state.documents.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = res.getString(R.string.workspace_empty_description),
                            color = p.secondary,
                            fontSize = 15.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassButton(
                                label = res.getString(R.string.quick_infinite_canvas),
                                icon = Icons.Outlined.AllInclusive,
                                primary = true,
                                onClick = { onCreateDocument(res.getString(R.string.unnamed_sketch), CanvasMode.Infinite) },
                            )
                            GlassButton(
                                label = res.getString(R.string.choose_fixed_size),
                                icon = Icons.Outlined.CropLandscape,
                                onClick = { showNewDialog = true },
                            )
                            GlassButton(
                                label = res.getString(R.string.import_pdf_dialog),
                                icon = Icons.Outlined.PictureAsPdf,
                                onClick = onImportPdf,
                            )
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 256.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(state.documents, key = { it.meta.id }) { summary ->
                        val pdfMode = summary.meta.canvasMode as? CanvasMode.Pdf
                        if (pdfMode != null) {
                            LaunchedEffect(summary.meta.id) {
                                onRequestPdfThumbnail(summary.meta.id, pdfMode.source.assetName)
                            }
                        }
                        DocumentCard(
                            summary = summary,
                            appTheme = state.appTheme,
                            pdfCoverBitmap = state.pdfThumbnails[summary.meta.id],
                            onClick = { onOpenDocument(summary.meta.id) },
                            onDelete = { pendingDelete = summary },
                        )
                    }
                }
            }
        }
    }

    if (showNewDialog) {
        NewSketchDialog(
            onDismiss = { showNewDialog = false },
            onCreate = { title, mode ->
                showNewDialog = false
                onCreateDocument(title, mode)
            },
        )
    }

    pendingDelete?.let { doc ->
        GlassConfirmModal(
            title = res.getString(R.string.delete_document, doc.meta.title),
            message = res.getString(R.string.delete_sketch_message),
            confirmLabel = res.getString(R.string.action_delete),
            destructive = true,
            onConfirm = {
                pendingDelete = null
                onDeleteDocument(doc.meta.id)
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun DocumentCard(
    summary: DocumentSummary,
    appTheme: AppTheme,
    pdfCoverBitmap: ImageBitmap?,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val res = LocalResources.current
    val p = LocalGlass.current
    val modeLabel = when (val mode = summary.meta.canvasMode) {
        CanvasMode.Infinite -> res.getString(R.string.action_infinite)
        is CanvasMode.Fixed -> "${mode.widthPx} × ${mode.heightPx}"
        is CanvasMode.Pdf -> {
            val n = mode.source.pageCount
            res.getQuantityString(R.plurals.pdf_pages, n, n)
        }
    }
    val dateText = remember(summary.meta.updatedAtMs) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(summary.meta.updatedAtMs))
    }
    val cardShape = RoundedCornerShape(18.dp)

    Column(
        modifier = Modifier
            .shadow(elevation = if (p.isDark) 16.dp else 6.dp, shape = cardShape, clip = false)
            .glassSurface(cardShape, p, fill = p.elevated, bordered = true)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(156.dp),
            contentAlignment = Alignment.BottomStart,
        ) {
            DocumentThumbnailCanvas(
                summary = summary,
                appTheme = appTheme,
                pdfCoverBitmap = pdfCoverBitmap,
                showPattern = false,
                modifier = Modifier.fillMaxSize(),
            )

            Row(
                modifier = Modifier
                    .padding(10.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = when (summary.meta.canvasMode) {
                        CanvasMode.Infinite -> Icons.Outlined.AllInclusive
                        is CanvasMode.Fixed -> Icons.Outlined.CropLandscape
                        is CanvasMode.Pdf -> Icons.Outlined.PictureAsPdf
                    },
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = modeLabel,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 11.dp, end = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.meta.title,
                    color = p.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.15).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = res.getString(R.string.stroke_summary, summary.strokeCount, dateText),
                    color = p.secondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            GlassIconButton(
                icon = Icons.Outlined.DeleteOutline,
                contentDescription = res.getString(R.string.delete_sketch),
                size = 34.dp,
                subtle = true,
                onClick = onDelete,
            )
        }
    }
}
