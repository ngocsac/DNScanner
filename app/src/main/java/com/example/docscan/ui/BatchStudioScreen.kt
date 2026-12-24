package com.example.docscan.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.docscan.engine.PdfNameFormatter
import com.example.docscan.model.BatchPage
import com.example.docscan.model.BatchPageStatus
import com.example.docscan.model.BatchSessionMetadata
import com.example.docscan.model.ScanFilterMode
import com.example.docscan.ui.theme.StatusFailed
import com.example.docscan.ui.theme.StatusFailedBg
import com.example.docscan.ui.theme.StatusProcessed
import com.example.docscan.ui.theme.StatusProcessedBg
import com.example.docscan.ui.theme.StatusProcessing
import com.example.docscan.ui.theme.StatusProcessingBg
import com.example.docscan.ui.theme.StatusReview
import com.example.docscan.ui.theme.StatusReviewBg
import com.example.docscan.viewmodel.ExportUiState
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Tonality
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.example.docscan.model.CoordinateMapper
import com.example.docscan.ui.theme.CyanGlow
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchStudioScreen(
    session: BatchSessionMetadata?,
    selectedPageIds: Set<String>,
    isMultiSelectMode: Boolean,
    exportState: ExportUiState,
    canUndoDelete: Boolean,
    defaultForceA4: Boolean = true,
    defaultAutoFlatten: Boolean = true,
    defaultFilter: ScanFilterMode = ScanFilterMode.SHARP_DOC,
    onToggleForceA4: () -> Unit = {},
    onToggleAutoFlatten: () -> Unit = {},
    onBack: () -> Unit,
    onAddFromGallery: () -> Unit,
    onAddFromCamera: () -> Unit,
    onToggleMultiSelect: () -> Unit,
    onToggleSelectPage: (String) -> Unit,
    onSelectAll: () -> Unit,
    onOpenCrop: (String) -> Unit,
    onRotatePage: (String) -> Unit,
    onMovePage: (String, Int) -> Unit,
    onRetryPage: (String) -> Unit,
    onRetryAllFailed: () -> Unit,
    onConfirmRawPage: (String) -> Unit,
    onConfirmAllReview: () -> Unit,
    onDeletePages: (Set<String>) -> Unit,
    onUndoDelete: () -> Unit,
    onApplyBatchFilter: (ScanFilterMode) -> Unit,
    onCancelSession: () -> Unit,
    onExportPdf: (String) -> Unit,
    onClearExportError: () -> Unit
) {
    val pages = remember(session?.pages) {
        session?.pages?.sortedBy { it.orderIndex } ?: emptyList()
    }
    val readyCount = pages.count { it.isReadyForExport }
    val failedCount = pages.count { it.status == BatchPageStatus.FAILED }
    val reviewCount = pages.count { it.status == BatchPageStatus.NEEDS_REVIEW && !it.userConfirmedRaw }
    val busyCount = pages.count {
        it.status == BatchPageStatus.RECEIVING ||
            it.status == BatchPageStatus.QUEUED ||
            it.status == BatchPageStatus.PROCESSING
    }
    val progressFrac = if (pages.isEmpty()) 0f else readyCount.toFloat() / pages.size

    var showMoreMenu by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showCancelDialog by remember { mutableStateOf(false) }
    var showExportGuardDialog by remember { mutableStateOf(false) }
    var showQuadOverlayOnCards by remember { mutableStateOf(false) }
    var pendingDeleteIds by remember { mutableStateOf<Set<String>?>(null) }
    var pdfTitleInput by remember(session?.sessionId) {
        mutableStateOf(session?.defaultPdfName?.ifBlank { PdfNameFormatter.generateDefaultName() }
            ?: PdfNameFormatter.generateDefaultName())
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                navigationIcon = {
                    IconButton(
                        onClick = if (isMultiSelectMode) onToggleMultiSelect else onBack,
                        modifier = Modifier.testTag("batch_back_button")
                    ) {
                        Icon(
                            imageVector = if (isMultiSelectMode) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = if (isMultiSelectMode) "Đã chọn ${selectedPageIds.size} trang" else "Batch Studio",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!isMultiSelectMode) {
                            Text(
                                text = "${pages.size} trang • $readyCount sẵn sàng",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    if (isMultiSelectMode) {
                        IconButton(onClick = onSelectAll) {
                            Icon(Icons.Rounded.CheckBox, contentDescription = "Chọn tất cả")
                        }
                        IconButton(
                            onClick = { showFilterDialog = true },
                            enabled = selectedPageIds.isNotEmpty()
                        ) {
                            Icon(Icons.Outlined.AutoFixHigh, contentDescription = "Bộ lọc hàng loạt")
                        }
                        IconButton(
                            onClick = { pendingDeleteIds = selectedPageIds },
                            enabled = selectedPageIds.isNotEmpty()
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Xóa trang đã chọn", tint = StatusFailed)
                        }
                    } else {
                        IconButton(onClick = { showFilterDialog = true }, enabled = pages.isNotEmpty()) {
                            Icon(Icons.Outlined.AutoFixHigh, contentDescription = "Áp dụng bộ lọc")
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Tùy chọn lô ảnh")
                            }
                            DropdownMenu(
                                expanded = showMoreMenu,
                                onDismissRequest = { showMoreMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Chọn nhiều trang") },
                                    leadingIcon = { Icon(Icons.Rounded.CheckBoxOutlineBlank, null) },
                                    onClick = { showMoreMenu = false; onToggleMultiSelect() }
                                )
                                if (failedCount > 0) {
                                    DropdownMenuItem(
                                        text = { Text("Thử lại tất cả ảnh lỗi ($failedCount)") },
                                        leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                        onClick = { showMoreMenu = false; onRetryAllFailed() }
                                    )
                                }
                                if (reviewCount > 0) {
                                    DropdownMenuItem(
                                        text = { Text("Xác nhận dùng ảnh gốc ($reviewCount)") },
                                        leadingIcon = { Icon(Icons.Outlined.CheckCircle, null) },
                                        onClick = { showMoreMenu = false; onConfirmAllReview() }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Hủy toàn bộ phiên", color = StatusFailed) },
                                    leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = StatusFailed) },
                                    onClick = { showMoreMenu = false; showCancelDialog = true }
                                )
                            }
                        }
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AnimatedVisibility(visible = canUndoDelete) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.inverseSurface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Vừa xóa trang trong phiên",
                                    color = MaterialTheme.colorScheme.inverseOnSurface,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                TextButton(onClick = onUndoDelete) {
                                    Text("HOÀN TÁC", color = MaterialTheme.colorScheme.inversePrimary)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onAddFromGallery,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("batch_add_gallery_button"),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp)
                        ) {
                            Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = "Thêm ảnh", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Ảnh", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onAddFromCamera,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("batch_add_camera_button"),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp)
                        ) {
                            Icon(Icons.Outlined.AddAPhoto, contentDescription = "Chụp thêm", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Chụp", maxLines = 1)
                        }
                        Button(
                            onClick = {
                                if (pages.isEmpty()) return@Button
                                if (busyCount > 0 || failedCount > 0 || reviewCount > 0) {
                                    showExportGuardDialog = true
                                } else {
                                    showExportDialog = true
                                }
                            },
                            enabled = pages.isNotEmpty() && !exportState.isExporting,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_export_pdf_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Xuất PDF (${pages.size})", maxLines = 1)
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Overall Background Processing Progress Header
            if (pages.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when {
                                    busyCount > 0 -> "Đang xử lý nền ($busyCount trang còn lại)…"
                                    failedCount > 0 -> "Có $failedCount trang bị lỗi — các trang khác an toàn"
                                    reviewCount > 0 -> "Có $reviewCount trang cần xem lại mép giấy"
                                    else -> "Tất cả ${pages.size} trang đã sẵn sàng xuất PDF"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = when {
                                    failedCount > 0 -> StatusFailed
                                    reviewCount > 0 -> StatusReview
                                    busyCount > 0 -> StatusProcessing
                                    else -> StatusProcessed
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "$readyCount/${pages.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progressFrac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(99.dp)),
                            color = if (failedCount > 0) StatusFailed else MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )

                        // Quick action chips when needed
                        if (failedCount > 0 || reviewCount > 0) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (failedCount > 0) {
                                    FilterChip(
                                        selected = false,
                                        onClick = onRetryAllFailed,
                                        label = { Text("Thử lại $failedCount lỗi") },
                                        leadingIcon = { Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(16.dp)) }
                                    )
                                }
                                if (reviewCount > 0) {
                                    FilterChip(
                                        selected = false,
                                        onClick = onConfirmAllReview,
                                        label = { Text("Giữ nguyên $reviewCount ảnh") },
                                        leadingIcon = { Icon(Icons.Outlined.CheckCircle, null, modifier = Modifier.size(16.dp)) }
                                    )
                                }
                            }
                        }

                        // Memento Read-style horizontal quick-preset & 6-filter strip
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = showQuadOverlayOnCards,
                                onClick = { showQuadOverlayOnCards = !showQuadOverlayOnCards },
                                label = { Text("Khung góc") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                modifier = Modifier.testTag("batch_toggle_quad_overlay")
                            )
                            FilterChip(
                                selected = defaultForceA4,
                                onClick = onToggleForceA4,
                                label = { Text("Chuẩn A4") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                modifier = Modifier.testTag("batch_preset_a4")
                            )
                            FilterChip(
                                selected = defaultAutoFlatten,
                                onClick = onToggleAutoFlatten,
                                label = { Text("Khử bóng") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Tonality, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                modifier = Modifier.testTag("batch_preset_flatten")
                            )
                            ScanFilterMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = defaultFilter == mode,
                                    onClick = { onApplyBatchFilter(mode) },
                                    label = { Text(mode.labelVi) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ),
                                    modifier = Modifier.testTag("batch_filter_${mode.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            if (pages.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Icon(
                            Icons.Outlined.AddPhotoAlternate,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("Chưa có trang nào", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Chọn nhiều ảnh từ thư viện hoặc chụp bằng camera để bắt đầu xử lý nền.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { idx, page ->
                        BatchPageCard(
                            index = idx,
                            total = pages.size,
                            page = page,
                            isMultiSelectMode = isMultiSelectMode,
                            isSelected = page.id in selectedPageIds,
                            showQuadOverlay = showQuadOverlayOnCards,
                            onTap = {
                                if (isMultiSelectMode) onToggleSelectPage(page.id)
                                else onOpenCrop(page.id)
                            },
                            onLongPressSelect = { onToggleSelectPage(page.id) },
                            onRotate = { onRotatePage(page.id) },
                            onMoveLeft = { onMovePage(page.id, -1) },
                            onMoveRight = { onMovePage(page.id, 1) },
                            onDelete = { pendingDeleteIds = setOf(page.id) },
                            onRetry = { onRetryPage(page.id) },
                            onConfirmRaw = { onConfirmRawPage(page.id) }
                        )
                    }
                }
            }
        }
    }

    // Export Progress Overlay Dialog
    if (exportState.isExporting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Đang xuất & xác minh PDF") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(exportState.step.labelVi, style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(
                        progress = { exportState.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(99.dp))
                    )
                    Text(
                        "Ảnh gốc được giữ an toàn cho tới khi PDF chính thức được xác minh hoàn tất.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {}
        )
    }

    // Export Error Dialog
    exportState.error?.let { err ->
        AlertDialog(
            onDismissRequest = onClearExportError,
            icon = { Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = StatusFailed) },
            title = { Text("Không thể xuất PDF") },
            text = {
                Text("$err\n\nToàn bộ ảnh gốc và ảnh đã xử lý của bạn vẫn được giữ nguyên an toàn.")
            },
            confirmButton = {
                TextButton(onClick = onClearExportError) { Text("Đã hiểu") }
            }
        )
    }

    // Export Guard Dialog when busy/failed/review pages remain
    if (showExportGuardDialog) {
        AlertDialog(
            onDismissRequest = { showExportGuardDialog = false },
            icon = { Icon(Icons.Rounded.Warning, contentDescription = null, tint = StatusReview) },
            title = { Text("Chưa đủ điều kiện xuất PDF") },
            text = {
                val reasons = buildList {
                    if (busyCount > 0) add("• $busyCount trang vẫn đang xử lý nền.")
                    if (failedCount > 0) add("• $failedCount trang bị lỗi (cần thử lại hoặc xóa).")
                    if (reviewCount > 0) add("• $reviewCount trang chưa tự nhận diện rõ mép giấy (cần chỉnh 4 góc hoặc xác nhận giữ nguyên ảnh gốc).")
                }.joinToString("\n")
                Text("$reasons\n\nDocScan không âm thầm bỏ qua trang lỗi để bảo vệ tài liệu của bạn.")
            },
            confirmButton = {
                if (failedCount > 0) {
                    TextButton(onClick = { showExportGuardDialog = false; onRetryAllFailed() }) {
                        Text("Thử lại ảnh lỗi")
                    }
                } else if (reviewCount > 0 && busyCount == 0) {
                    TextButton(
                        onClick = {
                            showExportGuardDialog = false
                            onConfirmAllReview()
                        }
                    ) {
                        Text("Xác nhận giữ ảnh gốc")
                    }
                } else {
                    TextButton(onClick = { showExportGuardDialog = false }) { Text("Đợi xử lý xong") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportGuardDialog = false }) { Text("Đóng") }
            }
        )
    }

    // Export Title Dialog
    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("Xuất tệp PDF") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Gồm ${pages.size} trang theo đúng thứ tự hiển thị. Ghi theo luồng JPEG trực tiếp để tiết kiệm RAM.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pdfTitleInput,
                        onValueChange = { pdfTitleInput = it },
                        label = { Text("Tên tệp PDF") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_pdf_title_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExportDialog = false
                        onExportPdf(pdfTitleInput)
                    },
                    modifier = Modifier.testTag("confirm_export_pdf_button")
                ) {
                    Text("Xuất ngay")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) { Text("Hủy") }
            }
        )
    }

    // Batch Filter Dialog
    if (showFilterDialog) {
        AlertDialog(
            onDismissRequest = { showFilterDialog = false },
            title = {
                Text(
                    if (selectedPageIds.isNotEmpty()) "Áp dụng bộ lọc (${selectedPageIds.size} trang)"
                    else "Áp dụng bộ lọc cho toàn bộ lô"
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScanFilterMode.entries.forEach { mode ->
                        OutlinedButton(
                            onClick = {
                                showFilterDialog = false
                                onApplyBatchFilter(mode)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(mode.labelVi)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showFilterDialog = false }) { Text("Đóng") }
            }
        )
    }

    // Confirm Delete Pages
    pendingDeleteIds?.let { ids ->
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = null },
            title = { Text("Xóa ${ids.size} trang?") },
            text = { Text("Bạn có thể bấm Hoàn tác ngay sau khi xóa.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeletePages(ids)
                        pendingDeleteIds = null
                    }
                ) { Text("Xóa", color = StatusFailed) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = null }) { Text("Hủy") }
            }
        )
    }

    // Confirm Cancel Session
    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("Hủy toàn bộ phiên quét?") },
            text = { Text("Tất cả ${pages.size} trang trong phiên này sẽ bị xóa vĩnh viễn.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelDialog = false
                        onCancelSession()
                    }
                ) { Text("Hủy phiên", color = StatusFailed) }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) { Text("Giữ lại") }
            }
        )
    }
}

@Composable
private fun BatchPageCard(
    index: Int,
    total: Int,
    page: BatchPage,
    isMultiSelectMode: Boolean,
    isSelected: Boolean,
    showQuadOverlay: Boolean,
    onTap: () -> Unit,
    onLongPressSelect: () -> Unit,
    onRotate: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
    onConfirmRaw: () -> Unit
) {
    val ctx = LocalContext.current
    val (statusColor, statusBg) = when {
        page.status == BatchPageStatus.PROCESSED -> StatusProcessed to StatusProcessedBg
        page.status == BatchPageStatus.NEEDS_REVIEW && page.userConfirmedRaw -> StatusProcessed to StatusProcessedBg
        page.status == BatchPageStatus.NEEDS_REVIEW -> StatusReview to StatusReviewBg
        page.status == BatchPageStatus.FAILED -> StatusFailed to StatusFailedBg
        else -> StatusProcessing to StatusProcessingBg
    }
    val statusLabel = if (page.status == BatchPageStatus.NEEDS_REVIEW && page.userConfirmedRaw) {
        "Giữ ảnh gốc"
    } else {
        page.status.labelVi
    }

    val borderStroke = when {
        isSelected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        page.status == BatchPageStatus.FAILED -> BorderStroke(1.5.dp, StatusFailed)
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    // Show raw photo + exact Fit-aligned quad polygon when user enables "Khung góc" OR when page needs corner review
    val useRawWithQuad = (showQuadOverlay || (page.status == BatchPageStatus.NEEDS_REVIEW && !page.userConfirmedRaw)) &&
        page.quad != null && page.rawPath.isNotBlank() && File(page.rawPath).exists()

    val previewFile = remember(useRawWithQuad, page.rawPath, page.displayPath, page.revision) {
        if (useRawWithQuad) File(page.rawPath)
        else page.displayPath?.let { File(it) }?.takeIf { it.exists() }
    }
    var rawIntrinsicSize by remember(previewFile?.absolutePath, page.rotationDegrees) {
        mutableStateOf<Pair<Int, Int>?>(null)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap)
            .testTag("batch_page_card_${index + 1}"),
        shape = RoundedCornerShape(16.dp),
        border = borderStroke,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column {
            // Thumbnail Preview (uses ContentScale.Fit so quad polygons align 1:1 with raw image aspect ratio)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (previewFile != null && previewFile.exists()) {
                    AsyncImage(
                        model = ImageRequest.Builder(ctx)
                            .data(previewFile)
                            .crossfade(true)
                            .size(480)
                            .build(),
                        contentDescription = "Trang ${index + 1}",
                        contentScale = ContentScale.Fit,
                        onSuccess = { state ->
                            if (useRawWithQuad && rawIntrinsicSize == null) {
                                val d = state.result.drawable
                                if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                                    rawIntrinsicSize = d.intrinsicWidth to d.intrinsicHeight
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Detected document quad polygon overlay (1:1 Fit-aligned!)
                val quad = page.quad
                val dims = rawIntrinsicSize
                if (useRawWithQuad && quad != null && dims != null && dims.first > 0 && dims.second > 0) {
                    val quadColor = if (page.quadAutoDetected) StatusProcessed else CyanGlow
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val pts = CoordinateMapper.toFitCenterQuad(quad, dims.first, dims.second, size.width, size.height)
                        if (pts.size == 4) {
                            val path = Path().apply {
                                moveTo(pts[0].first, pts[0].second)
                                lineTo(pts[1].first, pts[1].second)
                                lineTo(pts[2].first, pts[2].second)
                                lineTo(pts[3].first, pts[3].second)
                                close()
                            }
                            drawPath(path, color = quadColor.copy(alpha = 0.16f))
                            drawPath(path, color = quadColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                            pts.forEach { (px, py) ->
                                drawCircle(Color.White, radius = 3.5.dp.toPx(), center = Offset(px, py))
                                drawCircle(quadColor, radius = 3.5.dp.toPx(), center = Offset(px, py), style = Stroke(width = 1.5.dp.toPx()))
                            }
                        }
                    }
                }

                // Page Number Badge
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Black.copy(alpha = 0.68f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                // Selection Indicator
                if (isMultiSelectMode) {
                    Surface(
                        shape = CircleShape,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.45f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(26.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isSelected) {
                                Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = statusBg.copy(alpha = 0.94f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = statusColor,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            maxLines = 1
                        )
                    }
                }

                // Processing Overlay
                if (page.status == BatchPageStatus.RECEIVING ||
                    page.status == BatchPageStatus.QUEUED ||
                    page.status == BatchPageStatus.PROCESSING
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            color = Color.White,
                            strokeWidth = 3.dp
                        )
                    }
                }

                // Error Overlay with Retry
                if (page.status == BatchPageStatus.FAILED) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(StatusFailed.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Outlined.ErrorOutline, null, tint = StatusFailed, modifier = Modifier.size(20.dp))
                                Text(
                                    text = page.errorMessage ?: "Ảnh lỗi",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StatusFailed,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(onClick = onRetry) {
                                    Text("Thử lại")
                                }
                            }
                        }
                    }
                }

                // Needs Review Confirm Raw Pill
                if (page.status == BatchPageStatus.NEEDS_REVIEW && !page.userConfirmedRaw) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StatusReviewBg,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(8.dp)
                            .clickable(onClick = onConfirmRaw)
                    ) {
                        Text(
                            text = "Dùng ảnh gốc",
                            style = MaterialTheme.typography.labelMedium,
                            color = StatusReview,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Compact Card Actions Row (all touch targets 48dp safe)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onMoveLeft,
                    enabled = index > 0
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Chuyển lên trước",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onRotate) {
                    Icon(
                        Icons.AutoMirrored.Rounded.RotateRight,
                        contentDescription = stringResource(R.string.cd_rotate_right),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onTap) {
                    Icon(
                        Icons.Outlined.Crop,
                        contentDescription = "Chỉnh 4 góc",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onMoveRight,
                    enabled = index < total - 1
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Chuyển ra sau",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_delete_page),
                        tint = StatusFailed,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
