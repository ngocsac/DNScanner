package com.example.docscan.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.docscan.engine.ScanImageHelper
import com.example.docscan.model.PdfHighlightColor
import com.example.docscan.model.PdfHighlightStroke
import com.example.docscan.model.PdfStrokePoint
import com.example.docscan.model.RecentPdfItem
import com.example.docscan.ui.theme.StatusFailed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReaderScreen(
    item: RecentPdfItem,
    highlights: List<PdfHighlightStroke>,
    isBusy: Boolean,
    busyMessage: String?,
    onBack: () -> Unit,
    onAddHighlight: (PdfHighlightStroke) -> Unit,
    onUndoHighlight: () -> Unit,
    onClearHighlights: () -> Unit,
    onBurnHighlightsToPdf: () -> Unit,
    onOpenPageManager: () -> Unit,
    onQuickRotateCurrentPage: (pageIndex: Int) -> Unit,
    onQuickCropCurrentPage: (pageIndex: Int) -> Unit,
    onShare: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit
) {
    var pageCount by remember(item.filePath) { mutableIntStateOf(0) }
    var loadError by remember(item.filePath) { mutableStateOf<String?>(null) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showClearHighlights by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }

    var highlightMode by remember { mutableStateOf(false) }
    var selectedColor by remember { mutableStateOf(PdfHighlightColor.YELLOW) }
    var selectedWidthNorm by remember { mutableFloatStateOf(0.026f) }

    val listState = rememberLazyListState()
    val currentPageIndex by remember {
        derivedStateOf { listState.firstVisibleItemIndex.coerceAtLeast(0) }
    }

    val renderMutex = remember(item.filePath) { Mutex() }
    var pfd by remember(item.filePath) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var renderer by remember(item.filePath) { mutableStateOf<PdfRenderer?>(null) }

    LaunchedEffect(item.filePath) {
        withContext(Dispatchers.IO) {
            runCatching {
                val f = File(item.filePath)
                if (!f.exists() || f.length() <= 0L) {
                    throw IllegalStateException("Không tìm thấy tệp PDF.")
                }
                val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(fd)
                pfd = fd
                renderer = r
                pageCount = r.pageCount
                loadError = null
            }.onFailure { err ->
                loadError = err.message ?: "Không mở được PDF."
            }
        }
    }

    DisposableEffect(item.filePath) {
        onDispose {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            renderer = null
            pfd = null
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surface)
                    .windowInsetsPadding(WindowInsets.statusBars)
            ) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.testTag("reader_back_button")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (pageCount > 0) {
                                    "Trang ${currentPageIndex + 1}/$pageCount • ${ScanImageHelper.formatFileSize(item.fileSizeBytes)}"
                                } else {
                                    ScanImageHelper.formatFileSize(item.fileSizeBytes)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { highlightMode = !highlightMode },
                            modifier = Modifier.testTag("reader_highlight_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.BorderColor,
                                contentDescription = stringResource(R.string.cd_highlight),
                                tint = if (highlightMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onOpenPageManager,
                            modifier = Modifier.testTag("reader_page_manager_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.GridView,
                                contentDescription = stringResource(R.string.cd_manage_pages),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.testTag("reader_more_button")
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Tùy chọn PDF")
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Quản lý / Tách / Ghép trang") },
                                    leadingIcon = { Icon(Icons.Outlined.GridView, null) },
                                    onClick = { menuExpanded = false; onOpenPageManager() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Cắt trang ${currentPageIndex + 1}") },
                                    leadingIcon = { Icon(Icons.Outlined.Crop, null) },
                                    onClick = { menuExpanded = false; onQuickCropCurrentPage(currentPageIndex) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Xoay trang ${currentPageIndex + 1} (90°)") },
                                    leadingIcon = { Icon(Icons.Outlined.RotateRight, null) },
                                    onClick = { menuExpanded = false; onQuickRotateCurrentPage(currentPageIndex) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Tách PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.CallSplit, null) },
                                    onClick = { menuExpanded = false; onOpenPageManager() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Ghép PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.MergeType, null) },
                                    onClick = { menuExpanded = false; onOpenPageManager() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Đổi tên") },
                                    leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                    onClick = { menuExpanded = false; showRename = true }
                                )
                                DropdownMenuItem(
                                    text = { Text("Chia sẻ PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                    onClick = { menuExpanded = false; onShare() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Xóa PDF", color = StatusFailed) },
                                    leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = StatusFailed) },
                                    onClick = { menuExpanded = false; showDelete = true }
                                )
                            }
                        }
                    }
                )

                // Highlight toolbar
                AnimatedVisibility(visible = highlightMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PdfHighlightColor.entries.forEach { hlColor ->
                                val active = selectedColor == hlColor
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .size(48.dp)
                                        .clickable { selectedColor = hlColor },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(if (active) 28.dp else 22.dp)
                                            .clip(CircleShape)
                                            .background(Color(hlColor.argb))
                                            .border(
                                                width = if (active) 2.5.dp else 1.dp,
                                                color = if (active) MaterialTheme.colorScheme.onSurface else Color.Black.copy(alpha = 0.25f),
                                                shape = CircleShape
                                            )
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val widths = listOf(0.018f to 10.dp, 0.028f to 15.dp, 0.042f to 20.dp)
                            widths.forEach { (norm, dotDp) ->
                                val active = kotlin.math.abs(selectedWidthNorm - norm) < 0.004f
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .size(48.dp)
                                        .clickable { selectedWidthNorm = norm },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(dotDp)
                                            .clip(CircleShape)
                                            .background(
                                                if (active) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                            )
                                    )
                                }
                            }
                            IconButton(
                                onClick = onUndoHighlight,
                                enabled = highlights.isNotEmpty(),
                                modifier = Modifier.testTag("reader_undo_highlight")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = stringResource(R.string.cd_undo))
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (highlights.isNotEmpty() || highlightMode) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (highlights.isNotEmpty()) {
                            TextButton(
                                onClick = { showClearHighlights = true },
                                enabled = !isBusy
                            ) {
                                Text("Xóa tô sáng (${highlights.size})", color = StatusFailed)
                            }
                            Spacer(Modifier.weight(1f))
                            Button(
                                onClick = onBurnHighlightsToPdf,
                                enabled = !isBusy,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("reader_save_highlights_button")
                            ) {
                                Icon(Icons.Outlined.Save, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Lưu vào PDF")
                            }
                        } else {
                            Text(
                                text = "Chế độ tô sáng: kéo tay trực tiếp lên trang PDF để đánh dấu.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .then(if (highlights.isEmpty() && !highlightMode) Modifier.navigationBarsPadding() else Modifier),
            contentAlignment = Alignment.Center
        ) {
            when {
                loadError != null -> Text(
                    text = loadError ?: "",
                    color = StatusFailed,
                    modifier = Modifier.padding(24.dp)
                )
                pageCount == 0 || renderer == null -> CircularProgressIndicator()
                else -> {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = !highlightMode,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(count = pageCount, key = { it }) { pageIdx ->
                            val pageStrokes = remember(highlights, pageIdx) {
                                highlights.filter { it.pageIndex == pageIdx }
                            }
                            PdfRenderedPageCard(
                                pageIndex = pageIdx,
                                totalPages = pageCount,
                                renderer = renderer,
                                mutex = renderMutex,
                                strokes = pageStrokes,
                                highlightMode = highlightMode,
                                activeColorArgb = selectedColor.argb,
                                activeWidthNorm = selectedWidthNorm,
                                onAddStroke = onAddHighlight
                            )
                        }
                    }
                }
            }

            if (isBusy) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Card(shape = RoundedCornerShape(18.dp)) {
                        Row(
                            modifier = Modifier.padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            Text(busyMessage ?: "Đang xử lý PDF…", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
    }

    if (showRename) {
        var text by remember(item.title) { mutableStateOf(item.title) }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Đổi tên PDF") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { showRename = false; onRename(text) }) { Text("Lưu") }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text("Hủy") }
            }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Xóa tài liệu PDF?") },
            text = { Text("Tệp \"${item.title}\" sẽ bị xóa vĩnh viễn.") },
            confirmButton = {
                TextButton(onClick = { showDelete = false; onDelete() }) {
                    Text("Xóa", color = StatusFailed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) { Text("Hủy") }
            }
        )
    }

    if (showClearHighlights) {
        AlertDialog(
            onDismissRequest = { showClearHighlights = false },
            title = { Text("Xóa tất cả nét tô sáng?") },
            text = { Text("Các nét tô sáng chưa lưu vào tệp PDF sẽ bị xóa bỏ.") },
            confirmButton = {
                TextButton(onClick = { showClearHighlights = false; onClearHighlights() }) {
                    Text("Xóa", color = StatusFailed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHighlights = false }) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun PdfRenderedPageCard(
    pageIndex: Int,
    totalPages: Int,
    renderer: PdfRenderer?,
    mutex: Mutex,
    strokes: List<PdfHighlightStroke>,
    highlightMode: Boolean,
    activeColorArgb: Long,
    activeWidthNorm: Float,
    onAddStroke: (PdfHighlightStroke) -> Unit
) {
    var bitmap by remember(pageIndex, renderer) { mutableStateOf<Bitmap?>(null) }
    var aspect by remember(pageIndex, renderer) { mutableStateOf(0.707f) }
    var zoom by remember(pageIndex) { mutableFloatStateOf(1f) }
    var pan by remember(pageIndex) { mutableStateOf(Offset.Zero) }
    var activePoints by remember { mutableStateOf<List<PdfStrokePoint>>(emptyList()) }

    LaunchedEffect(pageIndex, renderer) {
        val r = renderer ?: return@LaunchedEffect
        val rendered = withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    r.openPage(pageIndex).use { page ->
                        val w = page.width.coerceAtLeast(1)
                        val h = page.height.coerceAtLeast(1)
                        aspect = w.toFloat() / h.toFloat()
                        val targetW = 1080
                        val targetH = (targetW / aspect).toInt().coerceIn(200, 1800)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }.getOrNull()
            }
        }
        bitmap = rendered
    }

    DisposableEffect(pageIndex, renderer) {
        onDispose {
            val b = bitmap
            bitmap = null
            if (b != null && !b.isRecycled) b.recycle()
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect.coerceIn(0.45f, 2.2f))
                .background(Color.White)
                .then(
                    if (!highlightMode) {
                        Modifier
                            .pointerInput(pageIndex) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (zoom > 1.15f) {
                                            zoom = 1f
                                            pan = Offset.Zero
                                        } else {
                                            zoom = 2.0f
                                        }
                                    }
                                )
                            }
                            .pointerInput(pageIndex, zoom) {
                                if (zoom > 1.02f) {
                                    detectTransformGestures { _, panChange, zoomChange, _ ->
                                        val nextZoom = (zoom * zoomChange).coerceIn(1f, 3.5f)
                                        zoom = nextZoom
                                        if (nextZoom <= 1.02f) {
                                            pan = Offset.Zero
                                        } else {
                                            val maxX = size.width * (nextZoom - 1f) * 0.5f
                                            val maxY = size.height * (nextZoom - 1f) * 0.5f
                                            pan = Offset(
                                                x = (pan.x + panChange.x).coerceIn(-maxX, maxX),
                                                y = (pan.y + panChange.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                    }
                                }
                            }
                    } else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = pan.x
                        translationY = pan.y
                    }
            ) {
                val bmp = bitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Trang ${pageIndex + 1}/$totalPages",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                // Highlight drawing + rendering canvas
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (highlightMode) {
                                Modifier.pointerInput(pageIndex, activeColorArgb, activeWidthNorm) {
                                    detectDragGestures(
                                        onDragStart = { start ->
                                            val nx = (start.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (start.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            activePoints = listOf(PdfStrokePoint(nx, ny))
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            activePoints = activePoints + PdfStrokePoint(nx, ny)
                                        },
                                        onDragEnd = {
                                            if (activePoints.isNotEmpty()) {
                                                onAddStroke(
                                                    PdfHighlightStroke(
                                                        pageIndex = pageIndex,
                                                        colorArgb = activeColorArgb,
                                                        widthNorm = activeWidthNorm,
                                                        points = activePoints
                                                    )
                                                )
                                            }
                                            activePoints = emptyList()
                                        },
                                        onDragCancel = { activePoints = emptyList() }
                                    )
                                }
                            } else Modifier
                        )
                ) {
                    val baseDim = minOf(size.width, size.height)
                    fun drawSingleStroke(pts: List<PdfStrokePoint>, colorArgb: Long, widthNorm: Float) {
                        if (pts.isEmpty()) return
                        val strokePx = (widthNorm * baseDim).coerceAtLeast(8f)
                        val hlColor = Color(colorArgb).copy(alpha = 0.48f)
                        if (pts.size == 1) {
                            drawCircle(
                                color = hlColor,
                                radius = strokePx * 0.5f,
                                center = Offset(pts[0].x * size.width, pts[0].y * size.height),
                                blendMode = BlendMode.Multiply
                            )
                        } else {
                            val path = Path().apply {
                                moveTo(pts[0].x * size.width, pts[0].y * size.height)
                                for (i in 1 until pts.size) {
                                    val prev = pts[i - 1]
                                    val cur = pts[i]
                                    val midX = (prev.x + cur.x) * 0.5f * size.width
                                    val midY = (prev.y + cur.y) * 0.5f * size.height
                                    quadraticTo(prev.x * size.width, prev.y * size.height, midX, midY)
                                }
                                val last = pts.last()
                                lineTo(last.x * size.width, last.y * size.height)
                            }
                            drawPath(
                                path = path,
                                color = hlColor,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                blendMode = BlendMode.Multiply
                            )
                        }
                    }

                    strokes.forEach { s -> drawSingleStroke(s.points, s.colorArgb, s.widthNorm) }
                    if (activePoints.isNotEmpty()) {
                        drawSingleStroke(activePoints, activeColorArgb, activeWidthNorm)
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
            ) {
                Text(
                    text = if (zoom > 1.05f) "${pageIndex + 1}/$totalPages • ${(zoom * 100).toInt()}%" else "${pageIndex + 1}/$totalPages",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}
