package com.example.docscan.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.example.docscan.model.ScanFilterMode
import java.io.File
import kotlin.math.min

/**
 * Filter options dedicated to CCCD / ID card enhancement.
 * Defaults to NATURAL_COLOR to preserve portrait skin tone and pastel security background while lifting shadows.
 */
enum class IdCardFilterMode(val labelVi: String) {
    NATURAL_COLOR("Màu thẻ"),
    ORIGINAL("Gốc"),
    AUTO_CLEAN("Tiêu chuẩn"),
    COLOR_MAGIC("Magic Color"),
    SHARP_DOC("Siêu nét"),
    GRAYSCALE("Thang xám"),
    BLACK_WHITE("Đen trắng");

    fun toScanFilterModeOrNull(): ScanFilterMode? = when (this) {
        NATURAL_COLOR -> null
        ORIGINAL -> ScanFilterMode.ORIGINAL
        AUTO_CLEAN -> ScanFilterMode.AUTO_CLEAN
        COLOR_MAGIC -> ScanFilterMode.COLOR_MAGIC
        SHARP_DOC -> ScanFilterMode.SHARP_DOC
        GRAYSCALE -> ScanFilterMode.GRAYSCALE
        BLACK_WHITE -> ScanFilterMode.BLACK_WHITE
    }
}

/**
 * Exact physical millimeter layout settings for composing 2 CCCD sides on an ISO 216 A4 sheet (210 x 297 mm).
 */
data class IdCardLayoutConfig(
    val scalePercent: Int = DEFAULT_SCALE_PERCENT,
    val gapMm: Float = DEFAULT_GAP_MM,
    val topMarginMm: Float = DEFAULT_TOP_MARGIN_MM,
    val filterMode: IdCardFilterMode = IdCardFilterMode.NATURAL_COLOR
) {
    val cardWidthMm: Float get() = IdCardComposer.CARD_WIDTH_MM * (scalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT) / 100f)
    val cardHeightMm: Float get() = IdCardComposer.CARD_HEIGHT_MM * (scalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT) / 100f)

    companion object {
        const val DEFAULT_SCALE_PERCENT = 100
        const val MIN_SCALE_PERCENT = 70
        const val MAX_SCALE_PERCENT = 140
        const val DEFAULT_GAP_MM = 10f
        const val MIN_GAP_MM = 0f
        const val MAX_GAP_MM = 40f
        const val DEFAULT_TOP_MARGIN_MM = 22f
        const val MIN_TOP_MARGIN_MM = 5f
        const val MAX_TOP_MARGIN_MM = 80f
    }
}

/**
 * Pure millimeter placement rectangle computed identically for both PDF rendering and live UI preview.
 */
data class IdCardPlacementMm(
    val frontLeftMm: Float,
    val frontTopMm: Float,
    val frontWidthMm: Float,
    val frontHeightMm: Float,
    val backLeftMm: Float,
    val backTopMm: Float,
    val backWidthMm: Float,
    val backHeightMm: Float
)

/**
 * Composes front and back CCCD / ID card images onto a physically accurate ISO 216 A4 page (210 x 297 mm).
 * At 100% scale, each card occupies exactly 85.6 x 54.0 mm when printed at 100% / Actual Size.
 */
object IdCardComposer {
    const val A4_WIDTH_MM = 210.0f
    const val A4_HEIGHT_MM = 297.0f
    const val CARD_WIDTH_MM = 85.6f
    const val CARD_HEIGHT_MM = 54.0f
    const val SAFE_BOTTOM_MARGIN_MM = 5.0f

    // 200 DPI A4 canvas: crisp print detail while keeping memory footprint light (~15 MB ARGB_8888)
    const val A4_WIDTH_PX = 1654
    const val A4_HEIGHT_PX = 2339

    val pxPerMm: Float get() = A4_WIDTH_PX / A4_WIDTH_MM

    /**
     * Computes exact millimeter placement rects on A4 for front and back cards.
     * Automatically clamps vertical position inside safe page margins so cards never clip off A4.
     */
    fun computePlacementMm(
        config: IdCardLayoutConfig,
        frontWidthPx: Int = 856,
        frontHeightPx: Int = 540,
        backWidthPx: Int = 856,
        backHeightPx: Int = 540
    ): IdCardPlacementMm {
        val baseW = config.cardWidthMm
        val baseH = config.cardHeightMm

        val (frontSlotW, frontSlotH) = if (frontHeightPx > frontWidthPx) baseH to baseW else baseW to baseH
        val (backSlotW, backSlotH) = if (backHeightPx > backWidthPx) baseH to baseW else baseW to baseH

        val frontFit = fitInsideMm(frontWidthPx, frontHeightPx, frontSlotW, frontSlotH)
        val backFit = fitInsideMm(backWidthPx, backHeightPx, backSlotW, backSlotH)

        val gap = config.gapMm.coerceIn(IdCardLayoutConfig.MIN_GAP_MM, IdCardLayoutConfig.MAX_GAP_MM)
        val totalH = frontFit.second + gap + backFit.second
        val maxTop = (A4_HEIGHT_MM - SAFE_BOTTOM_MARGIN_MM - totalH).coerceAtLeast(IdCardLayoutConfig.MIN_TOP_MARGIN_MM)
        val frontTop = config.topMarginMm.coerceIn(IdCardLayoutConfig.MIN_TOP_MARGIN_MM, maxTop)
        val backTop = frontTop + frontFit.second + gap

        return IdCardPlacementMm(
            frontLeftMm = (A4_WIDTH_MM - frontFit.first) * 0.5f,
            frontTopMm = frontTop,
            frontWidthMm = frontFit.first,
            frontHeightMm = frontFit.second,
            backLeftMm = (A4_WIDTH_MM - backFit.first) * 0.5f,
            backTopMm = backTop,
            backWidthMm = backFit.first,
            backHeightMm = backFit.second
        )
    }

    private fun fitInsideMm(srcW: Int, srcH: Int, slotW: Float, slotH: Float): Pair<Float, Float> {
        val w = srcW.coerceAtLeast(1).toFloat()
        val h = srcH.coerceAtLeast(1).toFloat()
        val s = min(slotW / w, slotH / h)
        return (w * s) to (h * s)
    }

    fun composeOnA4(
        frontBitmap: Bitmap,
        backBitmap: Bitmap,
        outputFile: File,
        config: IdCardLayoutConfig = IdCardLayoutConfig(),
        quality: Int = 92
    ): Result<File> {
        val canvasBitmap = Bitmap.createBitmap(A4_WIDTH_PX, A4_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(canvasBitmap)
            canvas.drawColor(Color.WHITE)

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(203, 213, 225)
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
            }
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            val placement = computePlacementMm(
                config = config,
                frontWidthPx = frontBitmap.width,
                frontHeightPx = frontBitmap.height,
                backWidthPx = backBitmap.width,
                backHeightPx = backBitmap.height
            )
            val scale = pxPerMm
            val frontRect = RectF(
                placement.frontLeftMm * scale,
                placement.frontTopMm * scale,
                (placement.frontLeftMm + placement.frontWidthMm) * scale,
                (placement.frontTopMm + placement.frontHeightMm) * scale
            )
            val backRect = RectF(
                placement.backLeftMm * scale,
                placement.backTopMm * scale,
                (placement.backLeftMm + placement.backWidthMm) * scale,
                (placement.backTopMm + placement.backHeightMm) * scale
            )
            val cornerRadiusPx = 3.18f * scale // ISO/IEC 7810 ID-1 standard corner radius (3.18mm)

            canvas.drawBitmap(frontBitmap, null, frontRect, imgPaint)
            canvas.drawRoundRect(frontRect, cornerRadiusPx, cornerRadiusPx, borderPaint)
            canvas.drawBitmap(backBitmap, null, backRect, imgPaint)
            canvas.drawRoundRect(backRect, cornerRadiusPx, cornerRadiusPx, borderPaint)

            val saved = ScanImageHelper.saveJpegVerified(canvasBitmap, outputFile, quality = quality)
            saved.map { outputFile }
        } finally {
            if (!canvasBitmap.isRecycled) canvasBitmap.recycle()
        }
    }
}
