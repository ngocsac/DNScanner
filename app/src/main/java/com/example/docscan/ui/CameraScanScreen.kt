package com.example.docscan.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FilterBAndW
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Tonality
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.docscan.engine.DocumentDetector
import com.example.docscan.engine.LiveQuadStabilizer
import com.example.docscan.engine.LiveQuadStabilizer.StabilizerPhase
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.ScanFilterMode
import com.example.docscan.model.YuvFrame
import com.example.docscan.ui.theme.CyanGlow
import com.example.docscan.ui.theme.SlateNight
import com.example.docscan.ui.theme.StatusProcessed
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot

@Composable
fun CameraScanScreen(
    batchPageCount: Int,
    lastThumbnailPath: String? = null,
    autoCaptureEnabled: Boolean,
    defaultForceA4: Boolean = true,
    defaultAutoFlatten: Boolean = true,
    defaultFilter: ScanFilterMode = ScanFilterMode.SHARP_DOC,
    onToggleAutoCapture: (Boolean) -> Unit,
    onToggleForceA4: () -> Unit = {},
    onToggleAutoFlatten: () -> Unit = {},
    onCycleFilter: () -> Unit = {},
    onPhotoCaptured: (File) -> Unit,
    onPickPhotos: () -> Unit,
    onOpenBatchStudio: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current

    // Keep screen awake while scanning multi-page batches
    DisposableEffect(view) {
        val prev = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = prev }
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var isCapturing by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }

    var stabilizedState by remember {
        mutableStateOf(
            LiveQuadStabilizer.StabilizedState(
                phase = StabilizerPhase.SEARCHING,
                displayQuad = null,
                confidence = 0f,
                stabilityScore = 0f,
                shouldAutoCapture = false,
                isInCooldown = false
            )
        )
    }

    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val stabilizer = remember { LiveQuadStabilizer() }
    val autoCaptureFlag = remember { AtomicBoolean(autoCaptureEnabled) }
    val isCapturingFlag = remember { AtomicBoolean(false) }
    val workspace = remember { DocumentDetector.Workspace() }
    val yuvBuffers = remember { ReusableYuvBuffers() }

    LaunchedEffect(autoCaptureEnabled) {
        autoCaptureFlag.set(autoCaptureEnabled)
    }

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(110L)
            showShutterFlash = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
        }
    }

    fun triggerCapture(isAuto: Boolean = false) {
        val capture = imageCaptureRef ?: return
        if (!isCapturingFlag.compareAndSet(false, true)) return
        isCapturing = true
        showShutterFlash = true
        view.performHapticFeedback(
            if (isAuto) HapticFeedbackConstants.CLOCK_TICK else HapticFeedbackConstants.KEYBOARD_TAP
        )
        stabilizer.markManualCapture(System.currentTimeMillis())

        val tmpDir = File(context.cacheDir, "cam_intake").apply { mkdirs() }
        val outFile = File(tmpDir, "cap_${UUID.randomUUID()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturingFlag.set(false)
                    isCapturing = false
                    onPhotoCaptured(outFile)
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturingFlag.set(false)
                    isCapturing = false
                    runCatching { outFile.delete() }
                    cameraError = "Không chụp được ảnh: ${exception.message}"
                }
            }
        )
    }

    val scanPulse by rememberInfiniteTransition(label = "scanPulse").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "scanLinePos"
    )

    val displayQuad = stabilizedState.displayQuad
    val phase = stabilizedState.phase
    val isLocked = phase == StabilizerPhase.LOCKED || phase == StabilizerPhase.HOLDING
    val smoothStability by animateFloatAsState(
        targetValue = if (autoCaptureEnabled) stabilizedState.stabilityScore else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "autoCaptureArc"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateNight)
    ) {
        if (hasCameraPermission && cameraError == null) {
            // Synchronized 4:3 viewfinder matches ImageCapture & ImageAnalysis framing 1:1
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(8.dp))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val previewView = PreviewView(ctx).apply {
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                        }
                        val providerFuture = ProcessCameraProvider.getInstance(ctx)
                        providerFuture.addListener({
                            runCatching {
                                val provider = providerFuture.get()
                                val aspect4by3 = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY

                                val previewSelector = ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(aspect4by3)
                                    .build()
                                val captureSelector = ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(aspect4by3)
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            android.util.Size(2448, 3264),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                        )
                                    )
                                    .build()
                                val analysisSelector = ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(aspect4by3)
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            android.util.Size(640, 480),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                                        )
                                    )
                                    .build()

                                val preview = Preview.Builder()
                                    .setResolutionSelector(previewSelector)
                                    .build().also {
                                        it.setSurfaceProvider(previewView.surfaceProvider)
                                    }
                                val capture = ImageCapture.Builder()
                                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                                    .setResolutionSelector(captureSelector)
                                    .setFlashMode(flashMode)
                                    .build()
                                imageCaptureRef = capture

                                val analysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(analysisSelector)
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                                    .build()

                                var lastFrameMs = 0L
                                analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                                    try {
                                        val now = System.currentTimeMillis()
                                        if (now - lastFrameMs < 95L || isCapturingFlag.get()) {
                                            return@setAnalyzer
                                        }
                                        lastFrameMs = now

                                        val yuvFrame = imageProxy.toReusableYuvFrame(yuvBuffers) ?: return@setAnalyzer
                                        val detection = DocumentDetector.detectYuv(
                                            frame = yuvFrame,
                                            workspace = workspace,
                                            maxSide = DocumentDetector.ANALYSIS_MAX_DIM,
                                            minConfidence = DocumentDetector.DEFAULT_MIN_CONFIDENCE
                                        )
                                        val state = stabilizer.updateDetection(
                                            detection = detection,
                                            nowMs = now,
                                            autoCaptureEnabled = autoCaptureFlag.get()
                                        )
                                        ContextCompat.getMainExecutor(ctx).execute {
                                            stabilizedState = state
                                            if (state.shouldAutoCapture && autoCaptureFlag.get() && !isCapturingFlag.get()) {
                                                triggerCapture(isAuto = true)
                                            }
                                        }
                                    } finally {
                                        imageProxy.close()
                                    }
                                }

                                provider.unbindAll()
                                val cam = provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    capture,
                                    analysis
                                )
                                cameraRef = cam
                            }.onFailure { err ->
                                cameraError = "Thiết bị hiện không khả dụng camera: ${err.message}"
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                        previewView
                    }
                )

                // QR-style L-bracket document boundary overlay + pulsing scan line
                val overlayColor = if (isLocked) StatusProcessed else CyanGlow
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val q = displayQuad
                    if (q == null) {
                        // Subtle idle guide frame corners when searching
                        drawIdleCornerGuides(
                            size = size,
                            color = Color.White.copy(alpha = 0.42f),
                            cornerLen = 28.dp.toPx(),
                            strokeW = 3.dp.toPx()
                        )
                        return@Canvas
                    }

                    val pts = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
                        .map { Offset(it.x * size.width, it.y * size.height) }

                    val polyPath = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        lineTo(pts[1].x, pts[1].y)
                        lineTo(pts[2].x, pts[2].y)
                        lineTo(pts[3].x, pts[3].y)
                        close()
                    }
                    // Subtle outside dim mask using even-odd fill or translucent quad tint
                    drawPath(polyPath, color = overlayColor.copy(alpha = if (isLocked) 0.14f else 0.08f))
                    drawPath(polyPath, color = overlayColor.copy(alpha = 0.55f), style = Stroke(width = 1.6.dp.toPx()))

                    // Animated scan beam inside the detected page
                    val pLeftTop = pts[0]
                    val pRightTop = pts[1]
                    val pRightBot = pts[2]
                    val pLeftBot = pts[3]
                    val lx = pLeftTop.x + (pLeftBot.x - pLeftTop.x) * scanPulse
                    val ly = pLeftTop.y + (pLeftBot.y - pLeftTop.y) * scanPulse
                    val rx = pRightTop.x + (pRightBot.x - pRightTop.x) * scanPulse
                    val ry = pRightTop.y + (pRightBot.y - pRightTop.y) * scanPulse
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                overlayColor.copy(alpha = if (isLocked) 0.85f else 0.55f),
                                Color.Transparent
                            ),
                            startX = minOf(lx, rx),
                            endX = maxOf(lx, rx) + 1f
                        ),
                        start = Offset(lx, ly),
                        end = Offset(rx, ry),
                        strokeWidth = 2.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )

                    // Crisp L-brackets along actual perspective edges
                    val bracketStroke = 4.dp.toPx()
                    val bracketLen = 28.dp.toPx()
                    for (i in 0..3) {
                        val cur = pts[i]
                        val prev = pts[(i + 3) % 4]
                        val next = pts[(i + 1) % 4]
                        val dPrev = hypot(prev.x - cur.x, prev.y - cur.y).coerceAtLeast(1f)
                        val dNext = hypot(next.x - cur.x, next.y - cur.y).coerceAtLeast(1f)
                        val lenA = minOf(bracketLen, dPrev * 0.34f)
                        val lenB = minOf(bracketLen, dNext * 0.34f)
                        val endA = Offset(
                            cur.x + (prev.x - cur.x) * (lenA / dPrev),
                            cur.y + (prev.y - cur.y) * (lenA / dPrev)
                        )
                        val endB = Offset(
                            cur.x + (next.x - cur.x) * (lenB / dNext),
                            cur.y + (next.y - cur.y) * (lenB / dNext)
                        )
                        drawLine(overlayColor, start = endA, end = cur, strokeWidth = bracketStroke, cap = StrokeCap.Round)
                        drawLine(overlayColor, start = cur, end = endB, strokeWidth = bracketStroke, cap = StrokeCap.Round)
                    }
                }

                // Shutter flash pulse
                if (showShutterFlash) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White.copy(alpha = 0.65f))
                    )
                }
            }
        } else {
            // Permission denied or camera unavailable fallback
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = null,
                    tint = CyanGlow,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = if (!hasCameraPermission) "Cần quyền Camera để quét tài liệu" else "Camera không khả dụng",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = cameraError ?: "Bạn có thể cấp quyền camera hoặc nhập trực tiếp nhiều ảnh từ thư viện.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!hasCameraPermission) {
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Cấp quyền Camera")
                        }
                    }
                    Button(onClick = onPickPhotos) {
                        Text("Chọn ảnh từ thư viện")
                    }
                }
            }
        }

        // Top Bar Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = Color.White
                )
            }

            Surface(
                shape = RoundedCornerShape(99.dp),
                color = Color.Black.copy(alpha = 0.60f)
            ) {
                Text(
                    text = when {
                        stabilizedState.isInCooldown -> "Đã chụp! Đưa trang tiếp theo…"
                        phase == StabilizerPhase.LOCKED && autoCaptureEnabled && smoothStability > 0.1f ->
                            "Giữ yên… ${(smoothStability * 100).toInt()}%"
                        phase == StabilizerPhase.LOCKED -> "Đã khóa khổ tài liệu"
                        phase == StabilizerPhase.HOLDING -> "Đang giữ khung trang…"
                        phase == StabilizerPhase.ACQUIRING -> "Đã thấy giấy — giữ yên chút…"
                        else -> "Hướng camera vào tài liệu"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        phase == StabilizerPhase.LOCKED -> StatusProcessed
                        displayQuad != null -> CyanGlow
                        else -> Color.White
                    },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(
                    onClick = { onToggleAutoCapture(!autoCaptureEnabled) },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (autoCaptureEnabled) CyanGlow.copy(alpha = 0.35f)
                            else Color.Black.copy(alpha = 0.45f)
                        )
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = "Tự động chụp khi khóa nét",
                        tint = if (autoCaptureEnabled) CyanGlow else Color.White
                    )
                }
                IconButton(
                    onClick = {
                        flashMode = when (flashMode) {
                            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                            else -> ImageCapture.FLASH_MODE_OFF
                        }
                        imageCaptureRef?.flashMode = flashMode
                        cameraRef?.cameraControl?.enableTorch(flashMode == ImageCapture.FLASH_MODE_ON)
                    },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                ) {
                    Icon(
                        imageVector = when (flashMode) {
                            ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn
                            ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto
                            else -> Icons.Rounded.FlashOff
                        },
                        contentDescription = stringResource(R.string.cd_flash_toggle),
                        tint = when (flashMode) {
                            ImageCapture.FLASH_MODE_ON -> Color(0xFFFDE047)
                            ImageCapture.FLASH_MODE_AUTO -> CyanGlow
                            else -> Color.White
                        }
                    )
                }
            }
        }

        // Bottom Quick Presets + Capture Controls
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.62f))
                .navigationBarsPadding()
                .padding(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Quick preset chips strip (Chuẩn A4 / Bộ lọc / Khử bóng)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CameraPresetChip(
                    label = if (defaultForceA4) "Chuẩn A4" else "Tự do",
                    active = defaultForceA4,
                    icon = Icons.Rounded.Description,
                    onClick = onToggleForceA4,
                    testTag = "camera_preset_a4"
                )
                CameraPresetChip(
                    label = defaultFilter.labelVi,
                    active = defaultFilter != ScanFilterMode.ORIGINAL,
                    icon = Icons.Rounded.FilterBAndW,
                    onClick = onCycleFilter,
                    testTag = "camera_preset_filter"
                )
                CameraPresetChip(
                    label = if (defaultAutoFlatten) "Phẳng & khử bóng" else "Giữ gốc",
                    active = defaultAutoFlatten,
                    icon = Icons.Rounded.Tonality,
                    onClick = onToggleAutoFlatten,
                    testTag = "camera_preset_flatten"
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Gallery Import
                IconButton(
                    onClick = onPickPhotos,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .testTag("camera_gallery_button")
                ) {
                    Icon(
                        Icons.Outlined.PhotoLibrary,
                        contentDescription = stringResource(R.string.cd_gallery),
                        tint = Color.White
                    )
                }

                // Shutter Button with 650ms auto-capture circular progress ring
                val shutterScale by animateFloatAsState(if (isCapturing) 0.88f else 1f, label = "shutter")
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .scale(shutterScale),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokeW = 4.dp.toPx()
                        val inset = strokeW * 0.5f
                        drawArc(
                            color = Color.White.copy(alpha = 0.35f),
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - strokeW, size.height - strokeW),
                            style = Stroke(width = strokeW)
                        )
                        if (smoothStability > 0.01f) {
                            drawArc(
                                color = StatusProcessed,
                                startAngle = -90f,
                                sweepAngle = 360f * smoothStability.coerceIn(0f, 1f),
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - strokeW, size.height - strokeW),
                                style = Stroke(width = strokeW + 1.dp.toPx(), cap = StrokeCap.Round)
                            )
                        } else if (isLocked) {
                            drawArc(
                                color = StatusProcessed,
                                startAngle = -90f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - strokeW, size.height - strokeW),
                                style = Stroke(width = strokeW)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(if (isLocked) StatusProcessed else Color.White)
                            .clickable(enabled = hasCameraPermission && cameraError == null && !isCapturing) {
                                triggerCapture(isAuto = false)
                            }
                            .testTag("camera_shutter_button")
                    )
                }

                // Thumbnail Stack / Batch Studio Shortcut Badge
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (batchPageCount > 0) CyanGlow.copy(alpha = 0.28f)
                            else Color.White.copy(alpha = 0.14f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (batchPageCount > 0) CyanGlow.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable(enabled = batchPageCount > 0, onClick = onOpenBatchStudio)
                        .testTag("camera_batch_badge"),
                    contentAlignment = Alignment.Center
                ) {
                    if (!lastThumbnailPath.isNullOrBlank() && File(lastThumbnailPath).exists() && batchPageCount > 0) {
                        Box(modifier = Modifier.size(52.dp)) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(File(lastThumbnailPath))
                                    .size(160)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = "Mở Batch Studio ($batchPageCount trang)",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(14.dp))
                            )
                            Surface(
                                shape = CircleShape,
                                color = StatusProcessed,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                            ) {
                                Text(
                                    text = "$batchPageCount",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Layers,
                                contentDescription = "Mở Batch Studio",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "$batchPageCount",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraPresetChip(
    label: String,
    active: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(99.dp),
        color = if (active) CyanGlow.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.12f),
        border = androidx.compose.foundation.BorderStroke(
            width = 1.dp,
            color = if (active) CyanGlow.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.24f)
        ),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(99.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) CyanGlow else Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) Color.White else Color.White.copy(alpha = 0.85f),
                maxLines = 1
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawIdleCornerGuides(
    size: Size,
    color: Color,
    cornerLen: Float,
    strokeW: Float
) {
    val mx = size.width * 0.10f
    val my = size.height * 0.12f
    val l = mx
    val r = size.width - mx
    val t = my
    val b = size.height - my
    drawLine(color, Offset(l, t + cornerLen), Offset(l, t), strokeW, StrokeCap.Round)
    drawLine(color, Offset(l, t), Offset(l + cornerLen, t), strokeW, StrokeCap.Round)
    drawLine(color, Offset(r - cornerLen, t), Offset(r, t), strokeW, StrokeCap.Round)
    drawLine(color, Offset(r, t), Offset(r, t + cornerLen), strokeW, StrokeCap.Round)
    drawLine(color, Offset(r, b - cornerLen), Offset(r, b), strokeW, StrokeCap.Round)
    drawLine(color, Offset(r, b), Offset(r - cornerLen, b), strokeW, StrokeCap.Round)
    drawLine(color, Offset(l + cornerLen, b), Offset(l, b), strokeW, StrokeCap.Round)
    drawLine(color, Offset(l, b), Offset(l, b - cornerLen), strokeW, StrokeCap.Round)
}

/**
 * Reusable zero-Bitmap YUV_420_888 plane copy cache to avoid GC churn on every live CameraX frame.
 */
private class ReusableYuvBuffers {
    var y: ByteArray = ByteArray(0)
    var u: ByteArray = ByteArray(0)
    var v: ByteArray = ByteArray(0)

    fun copyInto(plane: ImageProxy.PlaneProxy, target: ByteArray): ByteArray {
        val buf = plane.buffer
        val needed = buf.remaining()
        val dst = if (target.size < needed) ByteArray(needed) else target
        buf.rewind()
        buf.get(dst, 0, needed)
        return dst
    }
}

private fun ImageProxy.toReusableYuvFrame(buffers: ReusableYuvBuffers): YuvFrame? {
    if (format != ImageFormat.YUV_420_888 || planes.size < 3) return null
    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]
    buffers.y = buffers.copyInto(yPlane, buffers.y)
    buffers.u = buffers.copyInto(uPlane, buffers.u)
    buffers.v = buffers.copyInto(vPlane, buffers.v)
    val cr = cropRect
    val cropW = cr.width().takeIf { it > 0 } ?: width
    val cropH = cr.height().takeIf { it > 0 } ?: height
    return YuvFrame(
        width = width,
        height = height,
        yPlane = buffers.y,
        yRowStride = yPlane.rowStride,
        yPixelStride = yPlane.pixelStride,
        uPlane = buffers.u,
        vPlane = buffers.v,
        uvRowStride = uPlane.rowStride,
        uvPixelStride = uPlane.pixelStride,
        rotationDegrees = imageInfo.rotationDegrees,
        cropLeft = cr.left.coerceAtLeast(0),
        cropTop = cr.top.coerceAtLeast(0),
        cropWidth = cropW,
        cropHeight = cropH
    )
}
