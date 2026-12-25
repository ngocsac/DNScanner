package com.example.docscan.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.docscan.model.PdfPageEdit
import com.example.docscan.model.PdfPageRangeParser
import com.example.docscan.model.RecentPdfItem
import com.example.docscan.ui.theme.CyanGlow
import com.example.docscan.ui.theme.StatusFailed
import com.example.docscan.ui.theme.StatusProcessed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfPageManagerScreen(
    sourceItem: RecentPdfItem,
    pages: List<PdfPageEdit>,
    libraryPdfs: List<RecentPdfItem>,
    isBusy: Boolean,
    busyMessage: String?,
    busyProgress: Float,
    hasUnsavedChanges: Boolean,
    onBack: () -> Unit,
    onMovePage: (fromIndex: Int, toIndex: Int) -> Unit,
    onRotatePage: (pageId: String) -> Unit,
    onCropPage: (PdfPageEdit) -> Unit,
    onDeletePage: (pageId: String) -> Unit,
    onSaveChanges: (outputTitle: String, overwriteOriginal: Boolean) -> Unit,
    onSplitSelected: (pageIds: List<String>, outputTitle: String) -> Unit,
    onSplitByRange: (expression: String, outputTitle: String) -> Unit,
    onSplitEveryPage: () -> Unit,
    onMergeWithLibrary: (selectedPdfIds: List<String>, outputTitle: String) -> Unit,
    onPickExternalPdfsToMerge: () -> Unit
) {
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showSplitDialog by remember { mutableStateOf(false) }
    var showMergeDialog by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }

    val renderMutex = remember { Mutex() }
    val rendererCache = remember { mutableMapOf<String, Pair<ParcelFileDescriptor, PdfRenderer>>() }

    DisposableEffect(Unit) {
        onDispose {
            rendererCache.values.forEach { (fd, r) ->
                runCatching { r.close() }
                runCatching { fd.close() }
            }
            rendererCache.clear()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("pdf_mgr_back")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "Quản lý trang PDF",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${pages.size} trang • ${sourceItem.title}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSplitDialog = true },
                        modifier = Modifier.testTag("pdf_mgr_split_button")
                    ) {
                        Icon(Icons.Outlined.CallSplit, contentDescription = stringResource(R.string.cd_split_pdf))
                    }
                    IconButton(
                        onClick = { showMergeDialog = true },
                        modifier = Modifier.testTag("pdf_mgr_merge_button")
                    ) {
                        Icon(Icons.Outlined.MergeType, contentDescription = stringResource(R.string.cd_merge_pdf))
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                shadowElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedIds.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Đã chọn ${selectedIds.size}/${pages.size} trang",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(onClick = { selectedIds = emptySet() }) {
                                Text("Bỏ chọn")
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { showSplitDialog = true },
                            enabled = !isBusy && pages.isNotEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pdf_mgr_bottom_split"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Outlined.CallSplit, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (selectedIds.isNotEmpty()) "Tách (${selectedIds.size})" else "Tách", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = { showMergeDialog = true },
                            enabled = !isBusy,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pdf_mgr_bottom_merge"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Outlined.MergeType, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Ghép", maxLines = 1)
                        }
                        Button(
                            onClick = { showSaveDialog = true },
                            enabled = !isBusy && pages.isNotEmpty(),
                            modifier = Modifier
                                .weight(1.25f)
                                .height(48.dp)
                                .testTag("pdf_mgr_save_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Outlined.Save, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (hasUnsavedChanges) "Lưu PDF*" else "Lưu PDF", maxLines = 1)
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
        ) {
            if (pages.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang tải danh sách trang PDF…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                        val isSelected = page.id in selectedIds
                        PdfPageEditCard(
                            index = index,
                            total = pages.size,
                            page = page,
                            isSelected = isSelected,
                            mutex = renderMutex,
                            rendererCache = rendererCache,
                            onToggleSelect = {
                                selectedIds = if (isSelected) selectedIds - page.id else selectedIds + page.id
                            },
                            onMoveLeft = { if (index > 0) onMovePage(index, index - 1) },
                            onMoveRight = { if (index < pages.lastIndex) onMovePage(index, index + 1) },
                            onRotate = { onRotatePage(page.id) },
                            onCrop = { onCropPage(page) },
                            onDelete = { onDeletePage(page.id) }
                        )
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
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(24.dp)
                                .width(250.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = busyMessage ?: "Đang xử lý PDF…",
                                style = MaterialTheme.typography.titleSmall
                            )
                            if (busyProgress > 0f) {
                                LinearProgressIndicator(
                                    progress = { busyProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSplitDialog) {
        PdfSplitDialog(
            sourceTitle = sourceItem.title,
            totalPages = pages.size,
            selectedCount = selectedIds.size,
            onDismiss = { showSplitDialog = false },
            onSplitSelected = { title ->
                val orderedSelectedIds = pages.filter { it.id in selectedIds }.map { it.id }
                showSplitDialog = false
                onSplitSelected(orderedSelectedIds, title)
            },
            onSplitRange = { expr, title ->
                showSplitDialog = false
                onSplitByRange(expr, title)
            },
            onSplitEveryPage = {
                showSplitDialog = false
                onSplitEveryPage()
            }
        )
    }

    if (showMergeDialog) {
        PdfMergeDialog(
            currentPdfId = sourceItem.id,
            sourceTitle = sourceItem.title,
            libraryPdfs = libraryPdfs,
            onDismiss = { showMergeDialog = false },
            onPickExternal = {
                showMergeDialog = false
                onPickExternalPdfsToMerge()
            },
            onMergeSelected = { ids, title ->
                showMergeDialog = false
                onMergeWithLibrary(ids, title)
            }
        )
    }

    if (showSaveDialog) {
        PdfSaveDialog(
            defaultTitle = if (hasUnsavedChanges) "${sourceItem.title}_sua" else sourceItem.title,
            sourceTitle = sourceItem.title,
            onDismiss = { showSaveDialog = false },
            onSave = { title, overwrite ->
                showSaveDialog = false
                onSaveChanges(title, overwrite)
            }
        )
    }
}

@Composable
private fun PdfPageEditCard(
    index: Int,
    total: Int,
    page: PdfPageEdit,
    isSelected: Boolean,
    mutex: Mutex,
    rendererCache: MutableMap<String, Pair<ParcelFileDescriptor, PdfRenderer>>,
    onToggleSelect: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onRotate: () -> Unit,
    onCrop: () -> Unit,
    onDelete: () -> Unit
) {
    var thumb by remember(page.id, page.sourcePdfPath, page.sourcePageIndex, page.rotationDegrees) {
        mutableStateOf<Bitmap?>(null)
    }

    LaunchedEffect(page.id, page.sourcePdfPath, page.sourcePageIndex, page.rotationDegrees) {
        val rendered = withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val file = File(page.sourcePdfPath)
                    if (!file.exists()) return@runCatching null
                    val (_, renderer) = rendererCache.getOrPut(page.sourcePdfPath) {
                        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        fd to PdfRenderer(fd)
                    }
                    if (page.sourcePageIndex !in 0 until renderer.pageCount) return@runCatching null
                    val raw = renderer.openPage(page.sourcePageIndex).use { p ->
                        val sw = p.width.coerceAtLeast(1)
                        val sh = p.height.coerceAtLeast(1)
                        val scale = 420f / maxOf(sw, sh).toFloat()
                        val w = (sw * scale).toInt().coerceIn(80, 460)
                        val h = (sh * scale).toInt().coerceIn(80, 460)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(android.graphics.Color.WHITE)
                            p.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                    val rot = ((page.rotationDegrees % 360) + 360) % 360
                    if (rot != 0) {
                        val m = Matrix().apply { postRotate(rot.toFloat()) }
                        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                        if (rotated !== raw) raw.recycle()
                        rotated
                    } else raw
                }.getOrNull()
            }
        }
        thumb = rendered
    }

    DisposableEffect(page.id, page.rotationDegrees) {
        onDispose {
            val b = thumb
            thumb = null
            if (b != null && !b.isRecycled) b.recycle()
        }
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onToggleSelect),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Trang ${index + 1}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp)
                    )
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }

                // Page index badge
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Text(
                        text = "${index + 1}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }

                // Selection toggle (48dp touch target)
                IconButton(
                    onClick = onToggleSelect,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .testTag("pdf_mgr_select_${index}")
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = "Chọn trang ${index + 1}",
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.DarkGray,
                        modifier = Modifier
                            .size(22.dp)
                            .background(Color.White.copy(alpha = 0.85f), CircleShape)
                    )
                }

                // Status tags (cropped / rotated / highlighted)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (page.cropQuad != null) {
                        MiniBadge("Đã cắt", StatusProcessed)
                    }
                    if (page.rotationDegrees % 360 != 0) {
                        MiniBadge("${page.rotationDegrees}°", CyanGlow)
                    }
                    if (page.hasHighlights) {
                        MiniBadge("Tô sáng", Color(0xFFF59E0B))
                    }
                }
            }

            // Reorder + rotate + crop + delete action row (48dp touch targets preserved)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onMoveLeft,
                    enabled = index > 0,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("pdf_mgr_left_$index")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_move_page_up),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onMoveRight,
                    enabled = index < total - 1,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("pdf_mgr_right_$index")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = stringResource(R.string.cd_move_page_down),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onRotate,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("pdf_mgr_rotate_$index")
                ) {
                    Icon(
                        Icons.Outlined.RotateRight,
                        contentDescription = stringResource(R.string.cd_rotate_right),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onCrop,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("pdf_mgr_crop_$index")
                ) {
                    Icon(
                        Icons.Outlined.Crop,
                        contentDescription = stringResource(R.string.cd_crop_page),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onDelete,
                    enabled = total > 1,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("pdf_mgr_delete_$index")
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_delete_page),
                        tint = if (total > 1) StatusFailed else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniBadge(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.9f)
    ) {
        Text(
            text = text,
            color = Color.Black,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PdfSplitDialog(
    sourceTitle: String,
    totalPages: Int,
    selectedCount: Int,
    onDismiss: () -> Unit,
    onSplitSelected: (String) -> Unit,
    onSplitRange: (String, String) -> Unit,
    onSplitEveryPage: () -> Unit
) {
    var rangeText by remember { mutableStateOf("1-${minOf(2, totalPages)}") }
    var outTitle by remember { mutableStateOf("${sourceTitle}_tach") }
    val rangeError = remember(rangeText, totalPages) {
        PdfPageRangeParser.parse(rangeText, totalPages).exceptionOrNull()?.message
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tách PDF ($totalPages trang)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = outTitle,
                    onValueChange = { outTitle = it },
                    label = { Text("Tên tệp PDF tách") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (selectedCount > 0) {
                    Button(
                        onClick = { onSplitSelected(outTitle) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text("Xuất $selectedCount trang đã chọn")
                    }
                }
                OutlinedTextField(
                    value = rangeText,
                    onValueChange = { rangeText = it },
                    label = { Text("Nhập khoảng trang (vd: 1-3, 5)") },
                    isError = rangeError != null,
                    supportingText = {
                        if (rangeError != null) Text(rangeError)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FilledTonalButton(
                    onClick = { onSplitRange(rangeText, outTitle) },
                    enabled = rangeError == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Tách theo khoảng trang")
                }
                OutlinedButton(
                    onClick = onSplitEveryPage,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Tách mỗi trang thành 1 tệp PDF")
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}

@Composable
private fun PdfMergeDialog(
    currentPdfId: String,
    sourceTitle: String,
    libraryPdfs: List<RecentPdfItem>,
    onDismiss: () -> Unit,
    onPickExternal: () -> Unit,
    onMergeSelected: (List<String>, String) -> Unit
) {
    val others = remember(libraryPdfs, currentPdfId) {
        libraryPdfs.filter { it.id != currentPdfId }
    }
    var checkedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var mergedTitle by remember { mutableStateOf("${sourceTitle}_ghep") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ghép thêm PDF") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = mergedTitle,
                    onValueChange = { mergedTitle = it },
                    label = { Text("Tên PDF sau khi ghép") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = onPickExternal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Outlined.FolderOpen, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Chọn PDF từ điện thoại để nối thêm")
                }
                if (others.isNotEmpty()) {
                    Text("Hoặc chọn PDF có sẵn trong thư viện:", style = MaterialTheme.typography.labelMedium)
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                    ) {
                        items(others, key = { it.id }) { item ->
                            val checked = item.id in checkedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        checkedIds = if (checked) checkedIds - item.id else checkedIds + item.id
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on ->
                                        checkedIds = if (on) checkedIds + item.id else checkedIds - item.id
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${item.pageCount} trang",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "Chưa có PDF nào khác trong thư viện. Bạn có thể chọn trực tiếp từ bộ nhớ điện thoại ở nút trên.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onMergeSelected(checkedIds.toList(), mergedTitle) },
                enabled = checkedIds.isNotEmpty()
            ) {
                Text("Ghép (${checkedIds.size + 1})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}

@Composable
private fun PdfSaveDialog(
    defaultTitle: String,
    sourceTitle: String,
    onDismiss: () -> Unit,
    onSave: (title: String, overwriteOriginal: Boolean) -> Unit
) {
    var title by remember { mutableStateOf(defaultTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lưu thay đổi PDF") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Mọi chỉnh sửa (cắt, xoay, di chuyển trang, tô sáng) sẽ được xuất ra PDF mới và xác minh toàn vẹn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Tên tài liệu") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onSave(title, false) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Lưu bản mới (giữ nguyên bản gốc)")
                }
                OutlinedButton(
                    onClick = { onSave(sourceTitle, true) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Ghi đè \"$sourceTitle\"")
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}
