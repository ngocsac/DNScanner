package com.example.docscan.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.docscan.engine.IdCardComposer
import com.example.docscan.engine.IdCardFilterMode
import com.example.docscan.engine.IdCardLayoutConfig
import com.example.docscan.ui.theme.StatusProcessed
import com.example.docscan.viewmodel.IdCardSlotState
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdCardA4Screen(
    frontSlot: IdCardSlotState,
    backSlot: IdCardSlotState,
    layoutConfig: IdCardLayoutConfig = IdCardLayoutConfig(),
    isComposing: Boolean,
    onBack: () -> Unit,
    onPickFront: () -> Unit,
    onPickBack: () -> Unit,
    onRotateFront: () -> Unit,
    onRotateBack: () -> Unit,
    onCropFront: () -> Unit,
    onCropBack: () -> Unit,
    onUpdateLayout: (IdCardLayoutConfig) -> Unit = {},
    onExportA4: (String) -> Unit
) {
    var title by remember { mutableStateOf("CCCD_A4") }
    val canExport = frontSlot.hasImage && backSlot.hasImage &&
        !frontSlot.isProcessing && !backSlot.isProcessing && !isComposing
    val isModifiedLayout = layoutConfig.scalePercent != IdCardLayoutConfig.DEFAULT_SCALE_PERCENT ||
        layoutConfig.gapMm.roundToInt() != IdCardLayoutConfig.DEFAULT_GAP_MM.roundToInt() ||
        layoutConfig.topMarginMm.roundToInt() != IdCardLayoutConfig.DEFAULT_TOP_MARGIN_MM.roundToInt()

    val formattedW = String.format(Locale.US, "%.1f", layoutConfig.cardWidthMm)
    val formattedH = String.format(Locale.US, "%.1f", layoutConfig.cardHeightMm)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                title = { Text("Ghép CCCD lên A4") }
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .navigationBarsPadding()
                    .padding(16.dp)
            ) {
                Button(
                    onClick = { onExportA4(title) },
                    enabled = canExport,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("idcard_export_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (isComposing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Đang ghép & xác minh PDF…")
                    } else {
                        Icon(Icons.Outlined.PictureAsPdf, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Xuất 1 trang A4 chuẩn in")
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Chuẩn thẻ CCCD 85.6 × 54.0 mm (100%) trên giấy A4 (210 × 297 mm). In chế độ 100% / Kích thước thật.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            IdCardSlotCard(
                label = "Mặt trước CCCD / Thẻ",
                slot = frontSlot,
                onPick = onPickFront,
                onRotate = onRotateFront,
                onCrop = onCropFront,
                tag = "idcard_front_slot",
                rotateTag = "idcard_front_rotate",
                cropTag = "idcard_front_crop"
            )
            IdCardSlotCard(
                label = "Mặt sau CCCD / Thẻ",
                slot = backSlot,
                onPick = onPickBack,
                onRotate = onRotateBack,
                onCrop = onCropBack,
                tag = "idcard_back_slot",
                rotateTag = "idcard_back_rotate",
                cropTag = "idcard_back_crop"
            )

            // Filter selector
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Bộ lọc thẻ", style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IdCardFilterMode.entries.forEach { mode ->
                            FilterChip(
                                selected = layoutConfig.filterMode == mode,
                                onClick = { onUpdateLayout(layoutConfig.copy(filterMode = mode)) },
                                label = { Text(mode.labelVi) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ),
                                modifier = Modifier.testTag("idcard_filter_${mode.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            // Print layout controls + live proportional A4 preview
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Căn chỉnh trang in A4", style = MaterialTheme.typography.titleSmall)
                        if (isModifiedLayout) {
                            TextButton(
                                onClick = {
                                    onUpdateLayout(
                                        layoutConfig.copy(
                                            scalePercent = IdCardLayoutConfig.DEFAULT_SCALE_PERCENT,
                                            gapMm = IdCardLayoutConfig.DEFAULT_GAP_MM,
                                            topMarginMm = IdCardLayoutConfig.DEFAULT_TOP_MARGIN_MM
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("idcard_reset_layout")
                            ) {
                                Icon(Icons.Outlined.RestartAlt, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Mặc định")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Miniature proportional A4 preview (210 x 297 mm)
                        IdCardA4MiniPreview(
                            config = layoutConfig,
                            hasFront = frontSlot.hasImage,
                            hasBack = backSlot.hasImage,
                            modifier = Modifier.width(86.dp)
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            // 1. Scale %
                            LayoutSliderRow(
                                label = "Kích thước",
                                valueLabel = "${layoutConfig.scalePercent}% ($formattedW×$formattedH mm)",
                                value = layoutConfig.scalePercent.toFloat(),
                                valueRange = IdCardLayoutConfig.MIN_SCALE_PERCENT.toFloat()..IdCardLayoutConfig.MAX_SCALE_PERCENT.toFloat(),
                                onValueChange = { v ->
                                    onUpdateLayout(layoutConfig.copy(scalePercent = v.roundToInt()))
                                },
                                tag = "idcard_scale_slider"
                            )

                            // 2. Gap between cards (default 10 mm)
                            LayoutSliderRow(
                                label = "Khoảng cách 2 mặt",
                                valueLabel = "${layoutConfig.gapMm.roundToInt()} mm",
                                value = layoutConfig.gapMm,
                                valueRange = IdCardLayoutConfig.MIN_GAP_MM..IdCardLayoutConfig.MAX_GAP_MM,
                                onValueChange = { v ->
                                    onUpdateLayout(layoutConfig.copy(gapMm = v.roundToInt().toFloat()))
                                },
                                tag = "idcard_gap_slider"
                            )

                            // 3. Top margin (default 22 mm)
                            LayoutSliderRow(
                                label = "Lề trên",
                                valueLabel = "${layoutConfig.topMarginMm.roundToInt()} mm",
                                value = layoutConfig.topMarginMm,
                                valueRange = IdCardLayoutConfig.MIN_TOP_MARGIN_MM..IdCardLayoutConfig.MAX_TOP_MARGIN_MM,
                                onValueChange = { v ->
                                    onUpdateLayout(layoutConfig.copy(topMarginMm = v.roundToInt().toFloat()))
                                },
                                tag = "idcard_top_margin_slider"
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Tên tệp PDF") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LayoutSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    tag: String
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(tag)
        )
    }
}

@Composable
private fun IdCardA4MiniPreview(
    config: IdCardLayoutConfig,
    hasFront: Boolean,
    hasBack: Boolean,
    modifier: Modifier = Modifier
) {
    val placement = remember(config) { IdCardComposer.computePlacementMm(config) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outline

    Box(
        modifier = modifier
            .aspectRatio(IdCardComposer.A4_WIDTH_MM / IdCardComposer.A4_HEIGHT_MM)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White)
            .border(1.dp, outlineColor.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val scaleX = size.width / IdCardComposer.A4_WIDTH_MM
            val scaleY = size.height / IdCardComposer.A4_HEIGHT_MM
            val radius = CornerRadius(3.18f * scaleX, 3.18f * scaleY)

            // Front card preview rect
            val fOffset = Offset(placement.frontLeftMm * scaleX, placement.frontTopMm * scaleY)
            val fSize = Size(placement.frontWidthMm * scaleX, placement.frontHeightMm * scaleY)
            drawRoundRect(
                color = if (hasFront) primaryColor.copy(alpha = 0.22f) else surfaceVariant,
                topLeft = fOffset,
                size = fSize,
                cornerRadius = radius
            )
            drawRoundRect(
                color = if (hasFront) primaryColor else outlineColor.copy(alpha = 0.5f),
                topLeft = fOffset,
                size = fSize,
                cornerRadius = radius,
                style = Stroke(width = 1.dp.toPx())
            )

            // Back card preview rect
            val bOffset = Offset(placement.backLeftMm * scaleX, placement.backTopMm * scaleY)
            val bSize = Size(placement.backWidthMm * scaleX, placement.backHeightMm * scaleY)
            drawRoundRect(
                color = if (hasBack) primaryColor.copy(alpha = 0.16f) else surfaceVariant,
                topLeft = bOffset,
                size = bSize,
                cornerRadius = radius
            )
            drawRoundRect(
                color = if (hasBack) primaryColor else outlineColor.copy(alpha = 0.5f),
                topLeft = bOffset,
                size = bSize,
                cornerRadius = radius,
                style = Stroke(width = 1.dp.toPx())
            )
        }
    }
}

@Composable
private fun IdCardSlotCard(
    label: String,
    slot: IdCardSlotState,
    onPick: () -> Unit,
    onRotate: () -> Unit,
    onCrop: () -> Unit,
    tag: String,
    rotateTag: String,
    cropTag: String
) {
    val ctx = LocalContext.current
    val previewFile = slot.displayPath?.let { File(it) }?.takeIf { it.exists() }
    val statusText = when {
        slot.isProcessing -> "Đang cắt viền & khử bóng…"
        slot.error != null -> slot.error
        previewFile != null && slot.quadAutoDetected -> "Đã tự cắt sát mép & khử bóng"
        previewFile != null -> "Đã căn chỉnh thẻ"
        else -> null
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            width = if (slot.hasImage) 2.dp else 1.dp,
            color = if (slot.hasImage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Badge, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, style = MaterialTheme.typography.titleSmall)
                }
                if (statusText != null) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            slot.error != null -> MaterialTheme.colorScheme.error
                            slot.isProcessing -> MaterialTheme.colorScheme.primary
                            else -> StatusProcessed
                        },
                        maxLines = 1
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(IdCardComposer.CARD_WIDTH_MM / IdCardComposer.CARD_HEIGHT_MM)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onPick),
                contentAlignment = Alignment.Center
            ) {
                when {
                    previewFile != null -> {
                        AsyncImage(
                            model = ImageRequest.Builder(ctx)
                                .data(previewFile)
                                .memoryCacheKey("${previewFile.absolutePath}_r${slot.revision}")
                                .diskCacheKey("${previewFile.absolutePath}_r${slot.revision}")
                                .crossfade(true)
                                .build(),
                            contentDescription = label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    slot.sourceUri != null -> {
                        AsyncImage(
                            model = slot.sourceUri,
                            contentDescription = label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    else -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Outlined.AddPhotoAlternate,
                                null,
                                modifier = Modifier.size(32.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Chạm để chọn ảnh",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (slot.isProcessing) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            color = Color.White,
                            strokeWidth = 3.dp
                        )
                    }
                }
            }

            // Action row directly under each card image: Xoay & Cắt
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRotate,
                    enabled = slot.hasImage && !slot.isProcessing,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag(rotateTag),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = stringResource(R.string.cd_rotate_right), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Xoay")
                }
                OutlinedButton(
                    onClick = onCrop,
                    enabled = !slot.rawPath.isNullOrBlank() && !slot.isProcessing,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag(cropTag),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Outlined.Crop, contentDescription = "Cắt viền CCCD", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Cắt")
                }
            }
        }
    }
}
