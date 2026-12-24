package com.example.docscan

import com.example.docscan.engine.DocumentDetector
import com.example.docscan.engine.LiveQuadStabilizer
import com.example.docscan.engine.LiveQuadStabilizer.StabilizerPhase
import com.example.docscan.engine.PerspectiveWarper
import com.example.docscan.engine.PerspectiveWarper.PixelImage
import com.example.docscan.model.DetectionResult
import com.example.docscan.model.DetectionStrategy
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import com.example.docscan.model.ScanFilterMode
import com.example.docscan.model.YuvFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MementoUpgradeEngineTest {

    private fun makeSyntheticYuvScene(
        width: Int = 320,
        height: Int = 240,
        docLeft: Float = 0.18f,
        docTop: Float = 0.12f,
        docRight: Float = 0.82f,
        docBottom: Float = 0.88f,
        bgY: Int = 55,
        bgU: Int = 128,
        bgV: Int = 128,
        pageY: Int = 232,
        pageU: Int = 128,
        pageV: Int = 128,
        shadowGradient: Boolean = false,
        addTextLines: Boolean = true,
        rotationDegrees: Int = 0,
        cropLeft: Int = 0,
        cropTop: Int = 0,
        cropWidth: Int = width,
        cropHeight: Int = height
    ): YuvFrame {
        val y = ByteArray(width * height)
        val uvW = width / 2
        val uvH = height / 2
        val u = ByteArray(uvW * uvH)
        val v = ByteArray(uvW * uvH)

        for (py in 0 until height) {
            for (px in 0 until width) {
                val nx = px.toFloat() / width
                val ny = py.toFloat() / height
                val insideDoc = nx in docLeft..docRight && ny in docTop..docBottom
                var luma = if (insideDoc) pageY else bgY
                if (shadowGradient && insideDoc) {
                    val t = ((nx - docLeft) / (docRight - docLeft)).coerceIn(0f, 1f)
                    luma = (luma - (t * 95f).toInt()).coerceIn(40, 255)
                }
                if (insideDoc && addTextLines) {
                    val relY = (ny - docTop) / (docBottom - docTop)
                    val relX = (nx - docLeft) / (docRight - docLeft)
                    val isLineBand = ((relY * 14f).toInt() % 2 == 1) && relY in 0.15f..0.85f && relX in 0.12f..0.84f
                    if (isLineBand && (px % 7 < 4) && (py % 10 < 3)) {
                        luma = (luma - 120).coerceAtLeast(18)
                    }
                }
                y[py * width + px] = luma.toByte()
                if ((px and 1) == 0 && (py and 1) == 0) {
                    val uvIdx = (py / 2) * uvW + (px / 2)
                    u[uvIdx] = (if (insideDoc) pageU else bgU).toByte()
                    v[uvIdx] = (if (insideDoc) pageV else bgV).toByte()
                }
            }
        }
        return YuvFrame(
            width = width,
            height = height,
            yPlane = y,
            yRowStride = width,
            yPixelStride = 1,
            uPlane = u,
            vPlane = v,
            uvRowStride = uvW,
            uvPixelStride = 1,
            rotationDegrees = rotationDegrees,
            cropLeft = cropLeft,
            cropTop = cropTop,
            cropWidth = cropWidth,
            cropHeight = cropHeight
        )
    }

    @Test
    fun `detectYuv accurately finds clear white document on dark desk`() {
        val frame = makeSyntheticYuvScene()
        val result = DocumentDetector.detectYuv(frame, DocumentDetector.Workspace())
        assertTrue("Expected confident detection, got $result", result.isConfident)
        assertTrue("Expected good area, got ${result.quad.area()}", result.quad.area() in 0.35f..0.65f)
        assertEquals(0.18f, result.quad.topLeft.x, 0.06f)
        assertEquals(0.12f, result.quad.topLeft.y, 0.06f)
        assertEquals(0.82f, result.quad.bottomRight.x, 0.06f)
        assertEquals(0.88f, result.quad.bottomRight.y, 0.06f)
    }

    @Test
    fun `detectYuv handles equal-luma chroma-only boundary`() {
        // Paper and desk have identical brightness (Y=160) but distinct chroma (cream vs blue-teal)
        val frame = makeSyntheticYuvScene(
            bgY = 160, bgU = 175, bgV = 95,
            pageY = 160, pageU = 110, pageV = 148,
            addTextLines = true
        )
        val result = DocumentDetector.detectYuv(frame, DocumentDetector.Workspace())
        assertTrue("Expected chroma detector to lock onto equal-luma sheet, got $result", result.isConfident)
        assertTrue(result.quad.area() in 0.25f..0.75f)
    }

    @Test
    fun `detectYuv handles shadowed gradient page`() {
        val frame = makeSyntheticYuvScene(
            bgY = 48,
            pageY = 235,
            shadowGradient = true,
            addTextLines = true
        )
        val result = DocumentDetector.detectYuv(frame, DocumentDetector.Workspace())
        assertTrue("Expected shadowed page detection to succeed, got $result", result.isConfident)
        assertTrue(result.quad.isConvex())
    }

    @Test
    fun `detectYuv maps coordinates properly with cropRect and rotation`() {
        val frame = makeSyntheticYuvScene(
            width = 360,
            height = 240,
            docLeft = 0.22f,
            docTop = 0.14f,
            docRight = 0.78f,
            docBottom = 0.86f,
            cropLeft = 20,
            cropTop = 0,
            cropWidth = 320,
            cropHeight = 240,
            rotationDegrees = 90
        )
        val result = DocumentDetector.detectYuv(frame, DocumentDetector.Workspace())
        assertTrue("Expected rotated cropRect frame to be detected, got $result", result.isConfident)
        assertTrue(result.quad.isConvex())
    }

    @Test
    fun `detectYuv rejects uniform blank frame`() {
        val frame = makeSyntheticYuvScene(bgY = 128, pageY = 128, addTextLines = false)
        val result = DocumentDetector.detectYuv(frame, DocumentDetector.Workspace())
        assertFalse("Uniform blank frame should not lock confidently", result.isConfident)
    }

    @Test
    fun `liveQuadStabilizer steady hold is frame-rate independent and respects cooldown`() {
        val quad = DocumentQuad(
            NormPoint(0.15f, 0.15f),
            NormPoint(0.85f, 0.15f),
            NormPoint(0.85f, 0.85f),
            NormPoint(0.15f, 0.85f),
            confidence = 0.9f
        )
        val det = DetectionResult(quad, 0.9f, true, DetectionStrategy.CONNECTED_COMPONENTS)

        // 15fps simulation (~67ms steps)
        val stab15 = LiveQuadStabilizer(targetSteadyMs = 650L, cooldownMs = 1_800L)
        var t = 1_000L
        var triggeredAt15 = -1L
        repeat(20) {
            val s = stab15.updateDetection(det, t, autoCaptureEnabled = true)
            if (s.shouldAutoCapture && triggeredAt15 < 0) triggeredAt15 = t - 1_000L
            t += 67L
        }
        assertTrue("Expected auto-capture around ~650ms at 15fps, got $triggeredAt15", triggeredAt15 in 600L..800L)

        // 30fps simulation (~33ms steps)
        val stab30 = LiveQuadStabilizer(targetSteadyMs = 650L, cooldownMs = 1_800L)
        t = 1_000L
        var triggeredAt30 = -1L
        var secondTrigger = false
        repeat(35) {
            val s = stab30.updateDetection(det, t, autoCaptureEnabled = true)
            if (s.shouldAutoCapture) {
                if (triggeredAt30 < 0) triggeredAt30 = t - 1_000L else secondTrigger = true
            }
            t += 33L
        }
        assertTrue("Expected auto-capture around ~650ms at 30fps, got $triggeredAt30", triggeredAt30 in 600L..760L)
        assertFalse("Cooldown must block duplicate auto-captures inside 1800ms", secondTrigger)
    }

    @Test
    fun `liveQuadStabilizer confirms target switch and clamps outliers`() {
        val q1 = DocumentQuad(
            NormPoint(0.1f, 0.1f), NormPoint(0.6f, 0.1f),
            NormPoint(0.6f, 0.8f), NormPoint(0.1f, 0.8f), 0.85f
        )
        val q2 = DocumentQuad(
            NormPoint(0.35f, 0.15f), NormPoint(0.9f, 0.15f),
            NormPoint(0.9f, 0.9f), NormPoint(0.35f, 0.9f), 0.82f
        )
        val stabilizer = LiveQuadStabilizer(requiredSwitchFrames = 3)
        stabilizer.updateDetection(DetectionResult(q1, 0.85f, true, DetectionStrategy.PAPER_COLOR_MODEL), 100L, false)

        // Single stray switch frame must hold q1 instead of jumping immediately
        val s1 = stabilizer.updateDetection(DetectionResult(q2, 0.82f, true, DetectionStrategy.PAPER_COLOR_MODEL), 200L, false)
        assertEquals(StabilizerPhase.HOLDING, s1.phase)
        assertTrue(s1.displayQuad!!.avgCornerDelta(q1) < 0.05f)

        // Two more consistent switch frames confirm the new page target
        stabilizer.updateDetection(DetectionResult(q2, 0.82f, true, DetectionStrategy.PAPER_COLOR_MODEL), 300L, false)
        val s3 = stabilizer.updateDetection(DetectionResult(q2, 0.82f, true, DetectionStrategy.PAPER_COLOR_MODEL), 400L, false)
        assertEquals(StabilizerPhase.ACQUIRING, s3.phase)
        assertTrue(s3.displayQuad!!.avgCornerDelta(q2) < 0.02f)
    }

    @Test
    fun `perspectiveWarper homography, A4 ratios, and all 6 filters work on pure JVM`() {
        val w = 320
        val h = 240
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Warm shadowed paper with a crisp dark ink stripe in the center
                val shade = (225 - (x * 80 / w)).coerceIn(110, 235)
                val isInk = (x in 135..185 && y in 105..135)
                val c = if (isInk) 28 else shade
                val r = if (isInk) 28 else minOf(255, c + 12)
                val g = c
                val b = if (isInk) 28 else maxOf(0, c - 14)
                pixels[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val img = PixelImage(w, h, pixels)
        val quad = DocumentQuad(
            NormPoint(0.1f, 0.1f), NormPoint(0.9f, 0.1f),
            NormPoint(0.9f, 0.9f), NormPoint(0.1f, 0.9f), 0.95f
        )

        val (outW, outH) = PerspectiveWarper.computeOutputSize(w, h, quad, normalizeA4 = true, maxOutputSide = 1414)
        assertEquals(1414, maxOf(outW, outH))
        val ratio = maxOf(outW, outH).toFloat() / minOf(outW, outH).toFloat()
        assertEquals(PerspectiveWarper.A4_RATIO, ratio, 0.01f)

        val hMat = PerspectiveWarper.solveHomography(outW, outH, quad, w, h)
        assertNotNull("Expected invertible 3x3 homography", hMat)

        val warped = PerspectiveWarper.warpQuad(img, quad, normalizeA4 = true, maxOutputSide = 400)
        assertEquals(400, maxOf(warped.width, warped.height))

        ScanFilterMode.entries.forEach { mode ->
            val filtered = PerspectiveWarper.applyFilterPixels(warped, mode, removeShadow = true)
            assertEquals(warped.width, filtered.width)
            assertEquals(warped.height, filtered.height)
            // Corner pixel (shadowed paper) vs center pixel (dark ink)
            val cornerPx = filtered.pixels[5 * filtered.width + 5]
            val centerPx = filtered.pixels[(filtered.height / 2) * filtered.width + (filtered.width / 2)]
            val cornerLuma = (((cornerPx shr 16) and 0xFF) + ((cornerPx shr 8) and 0xFF) + (cornerPx and 0xFF)) / 3
            val centerLuma = (((centerPx shr 16) and 0xFF) + ((centerPx shr 8) and 0xFF) + (centerPx and 0xFF)) / 3
            assertTrue("Filter $mode should keep paper brighter than ink ($cornerLuma vs $centerLuma)", cornerLuma > centerLuma + 50)
            if (mode == ScanFilterMode.BLACK_WHITE) {
                assertTrue("B/W corner should be pure white, got $cornerLuma", cornerLuma == 255)
                assertTrue("B/W ink should be pure black, got $centerLuma", centerLuma == 0)
            }
            if (mode == ScanFilterMode.SHARP_DOC) {
                assertTrue("SHARP_DOC should whiten shadowed paper background (>=235), got $cornerLuma", cornerLuma >= 235)
            }
        }
    }

    @Test
    fun `cccd card detection preserves card aspect ratio, removes shadow, and keeps natural color`() {
        val w = 360
        val h = 240
        // Landscape ID-1 card (1.586 ratio) centered on dark wood desk with shadow gradient across right side
        val cardFrame = makeSyntheticYuvScene(
            width = w,
            height = h,
            docLeft = 0.14f,
            docTop = 0.22f,
            docRight = 0.86f,
            docBottom = 0.78f,
            bgY = 62, bgU = 112, bgV = 142,
            pageY = 216, pageU = 142, pageV = 116,
            shadowGradient = true,
            addTextLines = true
        )
        val det = DocumentDetector.detectYuv(cardFrame, DocumentDetector.Workspace())
        assertTrue("Expected confident CCCD detection, got $det", det.isConfident)
        val (outW, outH) = PerspectiveWarper.computeOutputSize(w, h, det.quad, normalizeA4 = false, maxOutputSide = 800)
        val cardRatio = outW.toFloat() / outH.toFloat()
        assertTrue("Expected landscape card ratio ~1.5-2.0, got $cardRatio", cardRatio in 1.35f..2.2f)

        // Synthetic shadowed cyan-tinted Vietnamese CCCD RGB image
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val shadowFactor = 1f - 0.35f * (x.toFloat() / w)
                val isInk = (x in 150..210 && y in 110..130)
                val r = if (isInk) 24 else (188 * shadowFactor).toInt().coerceIn(0, 255)
                val g = if (isInk) 26 else (218 * shadowFactor).toInt().coerceIn(0, 255)
                val b = if (isInk) 30 else (232 * shadowFactor).toInt().coerceIn(0, 255)
                pixels[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val rawCard = PixelImage(w, h, pixels)
        val enhanced = PerspectiveWarper.enhanceIdCardPixels(rawCard, removeShadow = true)

        val leftPx = enhanced.pixels[20 * w + 24]
        val rightPx = enhanced.pixels[20 * w + (w - 24)]
        val inkPx = enhanced.pixels[(h / 2) * w + (w / 2)]

        val leftLuma = (((leftPx shr 16) and 0xFF) + ((leftPx shr 8) and 0xFF) + (leftPx and 0xFF)) / 3
        val rightLuma = (((rightPx shr 16) and 0xFF) + ((rightPx shr 8) and 0xFF) + (rightPx and 0xFF)) / 3
        val inkLuma = (((inkPx shr 16) and 0xFF) + ((inkPx shr 8) and 0xFF) + (inkPx and 0xFF)) / 3

        assertTrue("Shadow removal should equalize left/right sides ($leftLuma vs $rightLuma)", abs(leftLuma - rightLuma) < 35)
        assertTrue("Ink must stay crisp and dark ($inkLuma vs $leftLuma)", inkLuma + 100 < leftLuma)
        // Cyan tint (B > R) must be preserved naturally instead of bleached to neutral white
        val rightR = (rightPx shr 16) and 0xFF
        val rightB = rightPx and 0xFF
        assertTrue("ID card natural cyan tint must remain (B=$rightB > R=$rightR)", rightB > rightR + 10)
    }

    @Test
    fun `idCardComposer uses exact 85_6x54mm card size, 10mm gap, and 22mm top margin on A4`() {
        val defaultCfg = com.example.docscan.engine.IdCardLayoutConfig()
        assertEquals(100, defaultCfg.scalePercent)
        assertEquals(85.6f, defaultCfg.cardWidthMm, 0.01f)
        assertEquals(54.0f, defaultCfg.cardHeightMm, 0.01f)
        assertEquals(10f, defaultCfg.gapMm, 0.01f)
        assertEquals(22f, defaultCfg.topMarginMm, 0.01f)
        assertEquals(com.example.docscan.engine.IdCardFilterMode.NATURAL_COLOR, defaultCfg.filterMode)

        val placement = com.example.docscan.engine.IdCardComposer.computePlacementMm(
            config = defaultCfg,
            frontWidthPx = 856,
            frontHeightPx = 540,
            backWidthPx = 856,
            backHeightPx = 540
        )
        assertEquals(62.2f, placement.frontLeftMm, 0.05f)
        assertEquals(22.0f, placement.frontTopMm, 0.05f)
        assertEquals(85.6f, placement.frontWidthMm, 0.05f)
        assertEquals(54.0f, placement.frontHeightMm, 0.05f)
        assertEquals(86.0f, placement.backTopMm, 0.05f) // 22 + 54 + 10 = 86mm
        assertEquals(85.6f, placement.backWidthMm, 0.05f)
        assertEquals(54.0f, placement.backHeightMm, 0.05f)

        // Custom scale 120%
        val scaled = com.example.docscan.engine.IdCardComposer.computePlacementMm(
            config = defaultCfg.copy(scalePercent = 120, gapMm = 15f, topMarginMm = 30f),
            frontWidthPx = 856,
            frontHeightPx = 540,
            backWidthPx = 856,
            backHeightPx = 540
        )
        assertEquals(102.72f, scaled.frontWidthMm, 0.1f)
        assertEquals(64.8f, scaled.frontHeightMm, 0.1f)
        assertEquals(30.0f, scaled.frontTopMm, 0.05f)
        assertEquals(30.0f + 64.8f + 15.0f, scaled.backTopMm, 0.1f)

        // Extreme values clamp safely inside A4 bottom edge
        val clamped = com.example.docscan.engine.IdCardComposer.computePlacementMm(
            config = defaultCfg.copy(scalePercent = 140, gapMm = 40f, topMarginMm = 80f),
            frontWidthPx = 540,
            frontHeightPx = 856,
            backWidthPx = 540,
            backHeightPx = 856
        )
        assertTrue(
            "Back card must stay inside A4 safe margin (got ${clamped.backTopMm + clamped.backHeightMm})",
            clamped.backTopMm + clamped.backHeightMm <= com.example.docscan.engine.IdCardComposer.A4_HEIGHT_MM - 4.9f
        )

        // A4 pixel canvas matches ISO 210x297 ratio accurately
        val pxRatio = com.example.docscan.engine.IdCardComposer.A4_WIDTH_PX.toFloat() /
            com.example.docscan.engine.IdCardComposer.A4_HEIGHT_PX.toFloat()
        val mmRatio = 210f / 297f
        assertEquals(mmRatio, pxRatio, 0.001f)
    }
}
