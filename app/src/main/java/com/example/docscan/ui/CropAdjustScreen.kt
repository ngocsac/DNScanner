package com.example.docscan.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.docscan.engine.DocumentDetector
import com.example.docscan.engine.PerspectiveWarper
import com.example.docscan.engine.ScanImageHelper
import com.example.docscan.model.BatchPage
import com.example.docscan.model.CoordinateMapper
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import com.example.docscan.model.ScanFilterMode
import com.example.docscan.ui.theme.CyanGlow
import com.example.docscan.ui.theme.SlateNight
import com.example.docscan.ui.theme.StatusProcessed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Upgraded CropAdjustScreen combining DocScan's safety pipeline with Memento Read's precision UX:
 * - 3x3 alignment grid inside the document quad
 * - 4 corner handles + 4 edge-midpoint drag handles
 * - 2.5x magnifying loupe with crosshair positioned away from the finger during corner drag
 * - One-tap "Tự căn góc" (runs 6-strategy YUV+Chroma detector) & "Toàn ảnh"
 * - "Chuẩn A4" & "Khử bóng" toggles
 * - Inline "Xem trước" step displaying warped+filtered output with estimated JPEG-in-PDF KB size & dimensions
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropAdjustScreen(
    page: BatchPage,
    onBack: () -> Unit,
    onApply: (DocumentQuad, ScanFilterMode, Int, Boolean, Boolean) -> Unit,
    titleOverride: String? = null,
    showA4Toggle: Boolean = true,
    showFilterStrip: Boolean = true,
    isIdCardMode: Boolean = false,
    idCardFilterMode: com.example.docscan.engine.IdCardFilterMode = com.example.docscan.engine.IdCardFilterMode.NATURAL_COLOR
) {
    val scope = rememberCoroutineScope()

    var rotation by remember(page.id) { mutableIntStateOf(page.rotationDegrees) }
    var filter by remember(page.id) { mutableStateOf(page.filterMode) }
    var forceA4 by remember(page.id) { mutableStateOf(page.forceA4) }
    var removeShadow by remember(page.id) { mutableStateOf(page.autoFlatten) }
    var quad by remember(page.id) { mutableStateOf(page.quad ?: DocumentQuad.insetDefault(0.04f)) }

    var sourceBitmap by remember(page.id) { mutableStateOf<Bitmap?>(null) }
    var previewBitmap by remember(page.id) { mutableStateOf<Bitmap?>(null) }
    var previewInfo by remember(page.id) { mutableStateOf<String?>(null) }
    var isPreviewMode by remember(page.id) { mutableStateOf(false) }
    var isLoading by remember(page.id) { mutableStateOf(true) }
    var isWorking by remember(page.id) { mutableStateOf(false) }
    var detectionHint by remember(page.id) { mutableStateOf<String?>(null) }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    // 0..3 = corners, 4..7 = edge midpoints (top, right, bottom, left), -1 = none
    var activeHandle by remember { mutableIntStateOf(-1) }
    var dragFingerPos by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(page.rawPath, rotation) {
        isLoading = true
        val old = sourceBitmap
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                ScanImageHelper.decodeSampledUpright(
                    file = File(page.rawPath),
                    maxEdge = 1600,
                    extraRotationDegrees = rotation
                )
            }.getOrNull()
        }
        sourceBitmap = loaded
        isLoading = false
        if (old != null && old !== loaded && !old.isRecycled) old.recycle()
    }

    // Regenerate inline warped+filtered preview when in preview mode
    LaunchedEffect(isPreviewMode, sourceBitmap, quad, filter, forceA4, removeShadow) {
        if (!isPreviewMode) return@LaunchedEffect
        val src = sourceBitmap ?: return@LaunchedEffect
        isWorking = true
        val old = previewBitmap
        val (rendered, label) = withContext(Dispatchers.Default) {
            val out = if (isIdCardMode) {
                PerspectiveWarper.warpAndEnhanceIdCard(
                    source = src,
                    quad = quad,
                    removeShadow = removeShadow,
                    filterMode = idCardFilterMode,
                    maxLongEdge = 1280
                )
            } else {
                PerspectiveWarper.warpAndFilter(
                    source = src,
                    quad = quad,
                    filter = filter,
                    forceA4 = forceA4,
                    removeShadow = removeShadow,
                    maxLongEdge = 1400
                )
            }
            val baos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, if (isIdCardMode) 90 else filter.jpegQuality, baos)
            val kb = (baos.size() / 1024.0).roundToInt().coerceAtLeast(1)
            val fullDims = PerspectiveWarper.computeOutputSize(
                srcWidth = src.width,
                srcHeight = src.height,
                quad = quad,
                normalizeA4 = if (isIdCardMode) false else forceA4
            )
            out to "${fullDims.first}×${fullDims.second} px • ≈ ${kb} KB"
        }
        previewBitmap = rendered
        previewInfo = label
        isWorking = false
        if (old != null && old !== rendered && !old.isRecycled) old.recycle()
    }

    DisposableEffect(page.id) {
        onDispose {
            val s = sourceBitmap
            sourceBitmap = null
            if (s != null && !s.isRecycled) s.recycle()
            val p = previewBitmap
            previewBitmap = null
            if (p != null && !p.isRecycled) p.recycle()
        }
    }

    fun runAutoDetect() {
        val bmp = sourceBitmap ?: return
        if (isWorking) return
        isWorking = true
        isPreviewMode = false
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                DocumentDetector.detectStaticDetailed(bmp)
            }
            if (result.isConfident) {
                quad = result.quad.copy(confidence = result.confidence)
                detectionHint = "Đã tự nhận diện khổ giấy (${(result.confidence * 100).roundToInt()}%)"
            } else {
                detectionHint = "Chưa rõ mép giấy — kéo tay 4 góc để căn chuẩn"
            }
            isWorking = false
        }
    }

    Scaffold(
        containerColor = SlateNight,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SlateNight,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                navigationIcon = {
                    IconButton(onClick = { if (isPreviewMode) isPreviewMode = false else onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                title = {
                    Column {
                        Text(
                            if (isPreviewMode) "Xem trước • ${titleOverride ?: "Trang ${page.orderIndex + 1}"}"
                            else (titleOverride ?: "Chỉnh 4 góc • Trang ${page.orderIndex + 1}")
                        )
                        val subtitle = if (isPreviewMode) previewInfo else detectionHint
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanGlow
                            )
                        }
                    }
                },
                actions = {
                    if (!isPreviewMode) {
                        IconButton(
                            onClick = ::runAutoDetect,
                            enabled = sourceBitmap != null && !isWorking,
                            modifier = Modifier.testTag("crop_auto_detect_button")
                        ) {
                            Icon(Icons.Rounded.AutoFixHigh, contentDescription = "Tự căn góc tài liệu")
                        }
                        IconButton(
                            onClick = {
                                quad = DocumentQuad.fullFrame(1f)
                                detectionHint = "Đã chọn toàn bộ ảnh"
                            },
                            modifier = Modifier.testTag("crop_full_frame_button")
                        ) {
                            Icon(Icons.Rounded.CropFree, contentDescription = "Chọn toàn bộ ảnh")
                        }
                    }
                }
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF101A2B))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 6-filter horizontal selector (hidden in natural-color CCCD mode)
                if (showFilterStrip) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ScanFilterMode.entries.forEach { mode ->
                            FilterChip(
                                selected = filter == mode,
                                onClick = { filter = mode },
                                label = { Text(mode.labelVi) },
                                colors = FilterChipDefaults.filterChipColors(
                                    labelColor = Color.White.copy(alpha = 0.85f),
                                    selectedContainerColor = CyanGlow.copy(alpha = 0.25f),
                                    selectedLabelColor = CyanGlow
                                )
                            )
                        }
                    }
                }

                // Toggles row: Rotate + Chuẩn A4 (optional) + Khử bóng
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = {
                            rotation = (rotation - 90 + 360) % 360
                            quad = CoordinateMapper.rotateQuad(quad, -90)
                        }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.RotateLeft,
                            contentDescription = stringResource(R.string.cd_rotate_left),
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = {
                            rotation = (rotation + 90) % 360
                            quad = CoordinateMapper.rotateQuad(quad, 90)
                        }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.RotateRight,
                            contentDescription = stringResource(R.string.cd_rotate_right),
                            tint = Color.White
                        )
                    }
                    if (showA4Toggle) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Chuẩn A4", color = Color.White, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.width(6.dp))
                            Switch(checked = forceA4, onCheckedChange = { forceA4 = it })
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Khử bóng", color = Color.White, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(6.dp))
                        Switch(checked = removeShadow, onCheckedChange = { removeShadow = it })
                    }
                }

                // Action buttons: Preview <-> Edit, Apply
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { isPreviewMode = !isPreviewMode },
                        enabled = sourceBitmap != null && !isWorking,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("crop_preview_toggle_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Visibility, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isPreviewMode) "Chỉnh lại góc" else "Xem trước")
                    }
                    Button(
                        onClick = { onApply(quad, filter, rotation, forceA4, removeShadow) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("crop_apply_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Check, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Áp dụng")
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .onSizeChanged { containerSize = it },
            contentAlignment = Alignment.Center
        ) {
            val bmp = sourceBitmap
            if (isLoading || bmp == null) {
                CircularProgressIndicator(color = CyanGlow)
            } else if (isPreviewMode) {
                val rendered = previewBitmap
                if (isWorking || rendered == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = CyanGlow)
                        Text("Đang làm phẳng & áp bộ lọc…", color = Color.White.copy(alpha = 0.8f))
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val scale = minOf(size.width / rendered.width, size.height / rendered.height)
                            val drawW = rendered.width * scale
                            val drawH = rendered.height * scale
                            val offX = (size.width - drawW) * 0.5f
                            val offY = (size.height - drawH) * 0.5f
                            drawImage(
                                image = rendered.asImageBitmap(),
                                dstOffset = IntOffset(offX.roundToInt(), offY.roundToInt()),
                                dstSize = IntSize(drawW.roundToInt(), drawH.roundToInt())
                            )
                        }
                        if (!previewInfo.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = Color.Black.copy(alpha = 0.72f),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 12.dp)
                            ) {
                                Text(
                                    text = "$previewInfo • ${filter.labelVi}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StatusProcessed,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(bmp.width, bmp.height, containerSize) {
                            detectDragGestures(
                                onDragStart = { startOffset ->
                                    val viewPts = CoordinateMapper.toFitCenterQuad(
                                        quad, bmp.width, bmp.height,
                                        containerSize.width.toFloat(), containerSize.height.toFloat()
                                    )
                                    if (viewPts.size == 4) {
                                        val cornerHit = viewPts.indices.minByOrNull { idx ->
                                            hypot(startOffset.x - viewPts[idx].first, startOffset.y - viewPts[idx].second)
                                        } ?: -1
                                        val cornerDist = if (cornerHit >= 0) {
                                            hypot(startOffset.x - viewPts[cornerHit].first, startOffset.y - viewPts[cornerHit].second)
                                        } else Float.MAX_VALUE

                                        if (cornerDist <= 115f) {
                                            activeHandle = cornerHit
                                            dragFingerPos = startOffset
                                        } else {
                                            // Check 4 edge midpoints (indices 4..7)
                                            val midpoints = (0..3).map { i ->
                                                val a = viewPts[i]
                                                val b = viewPts[(i + 1) % 4]
                                                ((a.first + b.first) * 0.5f) to ((a.second + b.second) * 0.5f)
                                            }
                                            val edgeHit = midpoints.indices.minByOrNull { i ->
                                                hypot(startOffset.x - midpoints[i].first, startOffset.y - midpoints[i].second)
                                            } ?: -1
                                            val edgeDist = if (edgeHit >= 0) {
                                                hypot(startOffset.x - midpoints[edgeHit].first, startOffset.y - midpoints[edgeHit].second)
                                            } else Float.MAX_VALUE
                                            if (edgeDist <= 96f) {
                                                activeHandle = 4 + edgeHit
                                                dragFingerPos = startOffset
                                            } else {
                                                activeHandle = -1
                                                dragFingerPos = null
                                            }
                                        }
                                    }
                                },
                                onDragEnd = {
                                    activeHandle = -1
                                    dragFingerPos = null
                                },
                                onDragCancel = {
                                    activeHandle = -1
                                    dragFingerPos = null
                                },
                                onDrag = { change, dragAmount ->
                                    if (activeHandle in 0..7) {
                                        change.consume()
                                        dragFingerPos = change.position
                                        if (activeHandle in 0..3) {
                                            val norm = CoordinateMapper.fromFitCenterPoint(
                                                change.position.x,
                                                change.position.y,
                                                bmp.width, bmp.height,
                                                containerSize.width.toFloat(), containerSize.height.toFloat()
                                            )
                                            quad = quad.withCorner(activeHandle, norm)
                                        } else {
                                            val scale = minOf(
                                                containerSize.width.toFloat() / bmp.width,
                                                containerSize.height.toFloat() / bmp.height
                                            ).coerceAtLeast(1e-4f)
                                            val dx = dragAmount.x / (bmp.width * scale)
                                            val dy = dragAmount.y / (bmp.height * scale)
                                            val edgeIdx = activeHandle - 4
                                            val iA = edgeIdx
                                            val iB = (edgeIdx + 1) % 4
                                            val nextA = NormPoint(quad[iA].x + dx, quad[iA].y + dy).coerceInUnit()
                                            val nextB = NormPoint(quad[iB].x + dx, quad[iB].y + dy).coerceInUnit()
                                            quad = quad.withCorner(iA, nextA).withCorner(iB, nextB)
                                        }
                                    }
                                }
                            )
                        }
                ) {
                    val scale = minOf(size.width / bmp.width, size.height / bmp.height)
                    val drawW = bmp.width * scale
                    val drawH = bmp.height * scale
                    val offX = (size.width - drawW) * 0.5f
                    val offY = (size.height - drawH) * 0.5f

                    drawImage(
                        image = bmp.asImageBitmap(),
                        dstOffset = IntOffset(offX.roundToInt(), offY.roundToInt()),
                        dstSize = IntSize(drawW.roundToInt(), drawH.roundToInt())
                    )

                    val pts = CoordinateMapper.toFitCenterQuad(quad, bmp.width, bmp.height, size.width, size.height)
                    if (pts.size == 4) {
                        val polyPts = pts.map { Offset(it.first, it.second) }
                        val path = Path().apply {
                            moveTo(polyPts[0].x, polyPts[0].y)
                            lineTo(polyPts[1].x, polyPts[1].y)
                            lineTo(polyPts[2].x, polyPts[2].y)
                            lineTo(polyPts[3].x, polyPts[3].y)
                            close()
                        }

                        // Quad fill & outer border
                        drawPath(path, color = CyanGlow.copy(alpha = 0.11f))

                        // 3x3 alignment perspective grid
                        for (g in 1..2) {
                            val t = g / 3f
                            val topP = lerpOffset(polyPts[0], polyPts[1], t)
                            val botP = lerpOffset(polyPts[3], polyPts[2], t)
                            val leftP = lerpOffset(polyPts[0], polyPts[3], t)
                            val rightP = lerpOffset(polyPts[1], polyPts[2], t)
                            drawLine(Color.White.copy(alpha = 0.42f), topP, botP, strokeWidth = 1.dp.toPx())
                            drawLine(Color.White.copy(alpha = 0.42f), leftP, rightP, strokeWidth = 1.dp.toPx())
                        }

                        drawPath(path, color = CyanGlow, style = Stroke(width = 3.dp.toPx()))

                        // 4 edge-midpoint pill handles
                        for (i in 0..3) {
                            val mid = lerpOffset(polyPts[i], polyPts[(i + 1) % 4], 0.5f)
                            val isEdgeActive = activeHandle == 4 + i
                            val r = if (isEdgeActive) 9.dp.toPx() else 6.5.dp.toPx()
                            drawCircle(Color.White, radius = r, center = mid)
                            drawCircle(CyanGlow, radius = r, center = mid, style = Stroke(width = 2.dp.toPx()))
                        }

                        // 4 corner handles
                        polyPts.forEachIndexed { idx, center ->
                            val isCornerActive = idx == activeHandle
                            val radius = if (isCornerActive) 16.dp.toPx() else 12.dp.toPx()
                            drawCircle(Color.White, radius = radius, center = center)
                            drawCircle(
                                color = if (isCornerActive) StatusProcessed else CyanGlow,
                                radius = radius,
                                center = center,
                                style = Stroke(width = 3.dp.toPx())
                            )
                        }

                        // 2.5x magnifying loupe with crosshair while dragging a corner
                        if (activeHandle in 0..3) {
                            val cornerNorm = quad[activeHandle]
                            val finger = dragFingerPos ?: polyPts[activeHandle]
                            val loupeRadius = 56.dp.toPx()
                            val margin = 16.dp.toPx()
                            val loupeCenterY = if (finger.y < loupeRadius * 2.6f) {
                                finger.y + loupeRadius + 56.dp.toPx()
                            } else {
                                finger.y - loupeRadius - 56.dp.toPx()
                            }.coerceIn(loupeRadius + margin, size.height - loupeRadius - margin)
                            val loupeCenterX = finger.x.coerceIn(loupeRadius + margin, size.width - loupeRadius - margin)
                            val loupeCenter = Offset(loupeCenterX, loupeCenterY)

                            val srcPxX = cornerNorm.x * bmp.width
                            val srcPxY = cornerNorm.y * bmp.height
                            val zoom = 2.5f
                            val srcHalfW = (loupeRadius / (scale * zoom)).coerceAtLeast(18f)
                            val srcLeft = (srcPxX - srcHalfW).roundToInt().coerceIn(0, (bmp.width - 2).coerceAtLeast(0))
                            val srcTop = (srcPxY - srcHalfW).roundToInt().coerceIn(0, (bmp.height - 2).coerceAtLeast(0))
                            val srcSizeW = (srcHalfW * 2f).roundToInt().coerceAtLeast(2).coerceAtMost(bmp.width - srcLeft)
                            val srcSizeH = (srcHalfW * 2f).roundToInt().coerceAtLeast(2).coerceAtMost(bmp.height - srcTop)

                            val loupePath = Path().apply {
                                addOval(
                                    androidx.compose.ui.geometry.Rect(
                                        loupeCenter.x - loupeRadius,
                                        loupeCenter.y - loupeRadius,
                                        loupeCenter.x + loupeRadius,
                                        loupeCenter.y + loupeRadius
                                    )
                                )
                            }
                            drawCircle(Color.Black, radius = loupeRadius + 3.dp.toPx(), center = loupeCenter)
                            clipPath(loupePath) {
                                drawImage(
                                    image = bmp.asImageBitmap(),
                                    srcOffset = IntOffset(srcLeft, srcTop),
                                    srcSize = IntSize(srcSizeW, srcSizeH),
                                    dstOffset = IntOffset(
                                        (loupeCenter.x - loupeRadius).roundToInt(),
                                        (loupeCenter.y - loupeRadius).roundToInt()
                                    ),
                                    dstSize = IntSize(
                                        (loupeRadius * 2f).roundToInt(),
                                        (loupeRadius * 2f).roundToInt()
                                    )
                                )
                                // Crisp crosshair inside loupe
                                val crossLen = 14.dp.toPx()
                                drawLine(
                                    color = CyanGlow,
                                    start = Offset(loupeCenter.x - crossLen, loupeCenter.y),
                                    end = Offset(loupeCenter.x + crossLen, loupeCenter.y),
                                    strokeWidth = 2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                drawLine(
                                    color = CyanGlow,
                                    start = Offset(loupeCenter.x, loupeCenter.y - crossLen),
                                    end = Offset(loupeCenter.x, loupeCenter.y + crossLen),
                                    strokeWidth = 2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                            drawCircle(Color.White, radius = loupeRadius, center = loupeCenter, style = Stroke(width = 3.dp.toPx()))
                        }
                    }
                }

                if (isWorking) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Black.copy(alpha = 0.72f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = CyanGlow, strokeWidth = 2.dp)
                            Text("Đang nhận diện mép giấy…", color = Color.White, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

private fun lerpOffset(a: Offset, b: Offset, t: Float): Offset =
    Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
