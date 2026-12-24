package com.example.docscan.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.docscan.engine.ScanImageHelper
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
    onBack: () -> Unit,
    onShare: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit
) {
    var pageCount by remember(item.filePath) { mutableIntStateOf(0) }
    var loadError by remember(item.filePath) { mutableStateOf<String?>(null) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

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
            TopAppBar(
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars),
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
                            text = "$pageCount trang • ${ScanImageHelper.formatFileSize(item.fileSizeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showRename = true }) {
                        Icon(Icons.Outlined.Edit, contentDescription = "Đổi tên")
                    }
                    IconButton(onClick = onShare, modifier = Modifier.testTag("reader_share_button")) {
                        Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.cd_share_pdf))
                    }
                    IconButton(onClick = { showDelete = true }) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Xóa PDF", tint = StatusFailed)
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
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
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(count = pageCount, key = { it }) { pageIdx ->
                            PdfRenderedPageCard(
                                pageIndex = pageIdx,
                                totalPages = pageCount,
                                renderer = renderer,
                                mutex = renderMutex
                            )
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
}

@Composable
private fun PdfRenderedPageCard(
    pageIndex: Int,
    totalPages: Int,
    renderer: PdfRenderer?,
    mutex: Mutex
) {
    var bitmap by remember(pageIndex, renderer) { mutableStateOf<Bitmap?>(null) }
    var aspect by remember(pageIndex, renderer) { mutableStateOf(0.707f) }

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
                .background(Color.White),
            contentAlignment = Alignment.Center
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
                CircularProgressIndicator()
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
            ) {
                Text(
                    text = "${pageIndex + 1}/$totalPages",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}
