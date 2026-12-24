package com.example.docscan.engine

import android.graphics.Bitmap
import com.example.docscan.model.DetectionCandidate
import com.example.docscan.model.DetectionResult
import com.example.docscan.model.DetectionStrategy
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import com.example.docscan.model.YuvFrame
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * High-accuracy multi-strategy pure-Kotlin document quadrilateral detector adapted from Memento Read.
 *
 * Features:
 * - Zero-allocation Workspace buffer reuse for smooth live CameraX frame rates.
 * - Combined Luma (Y) + Chroma (U/V) Sobel -> Non-Maximum Suppression -> Adaptive Hysteresis BFS.
 * - Center-seeded paper color likelihood model (separates paper from wood/colored desks & text).
 * - 6 complementary proposal strategies:
 *     P. Paper color model
 *     A. Connected Components -> Convex Hull -> iterative triangle-area 4-vertex simplification
 *     B. Step-filtered orientation projection pairing
 *     C. Quadrant half-plane robust line fitting (keystone tilt)
 *     D. Center-outward ray casting (48 rays; resists glare/fingers/broken edges)
 *     E. Adaptive local threshold via integral image (QR-code style; conquers strong diagonal shadows)
 * - 2-phase magnetic edge snapping (signed paper->bg transition pull + ±5px sub-pixel parabolic peak).
 * - Smart portrait A4 aspect bonus + interior texture false-lock penalty.
 * - Global 8x8 luma signature shift estimation (shiftX, shiftY) for LiveQuadStabilizer prediction.
 */
object DocumentDetector {

    const val ANALYSIS_MAX_DIM = 384
    const val STATIC_DETECT_MAX_DIM = 480
    const val DEFAULT_MIN_CONFIDENCE = 0.44f
    private const val CHROMA_EDGE_WEIGHT = 0.65f
    private const val DEDUP_TOLERANCE = 0.02f
    private const val SIG_W = 8
    private const val SIG_H = 8
    private const val SIG_GRID_SIZE = SIG_W * SIG_H

    class Workspace {
        var w: Int = 0
        var h: Int = 0
        var size: Int = 0

        var yRaw: IntArray = IntArray(0)
        var yBlur: IntArray = IntArray(0)
        var uRaw: IntArray = IntArray(0)
        var vRaw: IntArray = IntArray(0)
        var uBlur: IntArray = IntArray(0)
        var vBlur: IntArray = IntArray(0)

        var gx: FloatArray = FloatArray(0)
        var gy: FloatArray = FloatArray(0)
        var mag: FloatArray = FloatArray(0)
        var nms: FloatArray = FloatArray(0)
        var edges: ByteArray = ByteArray(0)
        var brightMask: BooleanArray = BooleanArray(0)
        var compLabels: IntArray = IntArray(0)
        var bfsQueue: IntArray = IntArray(0)
        var hist: IntArray = IntArray(256)

        var rowProjH: FloatArray = FloatArray(0)
        var colProjV: FloatArray = FloatArray(0)
        var paperProb: FloatArray = FloatArray(0)
        var integralY: IntArray = IntArray(0)
        var integralCap: Int = 0
        var lumaSig: FloatArray = FloatArray(SIG_GRID_SIZE)
        var prevLumaSig: FloatArray = FloatArray(SIG_GRID_SIZE)
        var hasPrevSig: Boolean = false

        fun ensureCapacity(width: Int, height: Int) {
            val needed = width * height
            val neededIntegral = (width + 1) * (height + 1)
            w = width
            h = height
            if (needed > size) {
                size = needed
                yRaw = IntArray(needed)
                yBlur = IntArray(needed)
                uRaw = IntArray(needed)
                vRaw = IntArray(needed)
                uBlur = IntArray(needed)
                vBlur = IntArray(needed)
                gx = FloatArray(needed)
                gy = FloatArray(needed)
                mag = FloatArray(needed)
                nms = FloatArray(needed)
                edges = ByteArray(needed)
                brightMask = BooleanArray(needed)
                compLabels = IntArray(needed)
                bfsQueue = IntArray(needed)
                paperProb = FloatArray(needed)
            }
            if (neededIntegral > integralCap) {
                integralCap = neededIntegral
                integralY = IntArray(neededIntegral)
            }
            if (rowProjH.size < height) rowProjH = FloatArray(height)
            if (colProjV.size < width) colProjV = FloatArray(width)
        }

        fun resetTemporal() {
            hasPrevSig = false
        }
    }

    /**
     * Convenience wrapper for static Bitmap detection (downscales FIRST to 480px then converts to YUV 4:2:0).
     */
    fun detect(bitmap: Bitmap): DocumentQuad? {
        val frame = bitmapToYuv420Scaled(bitmap, STATIC_DETECT_MAX_DIM)
        val result = detectYuv(frame, Workspace())
        return if (result.isConfident) result.quad.copy(confidence = result.confidence) else null
    }

    fun detectStaticDetailed(bitmap: Bitmap): DetectionResult {
        val frame = bitmapToYuv420Scaled(bitmap, STATIC_DETECT_MAX_DIM)
        return detectYuv(frame, Workspace())
    }

    /**
     * Converts a Bitmap to scaled YUV_420_888 for static detection (8-10x faster than full-res conversion).
     */
    fun bitmapToYuv420Scaled(source: Bitmap, maxDim: Int = STATIC_DETECT_MAX_DIM): YuvFrame {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = min(1f, maxDim.toFloat() / max(srcW, srcH).toFloat())
        val rawW = (srcW * scale).roundToInt().coerceAtLeast(32)
        val rawH = (srcH * scale).roundToInt().coerceAtLeast(32)
        val w = if (rawW % 2 == 0) rawW else rawW + 1
        val h = if (rawH % 2 == 0) rawH else rawH + 1

        val scaled = if (w != srcW || h != srcH) Bitmap.createScaledBitmap(source, w, h, true) else source
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== source && !scaled.isRecycled) scaled.recycle()

        val yPlane = ByteArray(w * h)
        val uvW = w / 2
        val uvH = h / 2
        val uPlane = ByteArray(uvW * uvH)
        val vPlane = ByteArray(uvW * uvH)

        for (y in 0 until h) {
            val rowOff = y * w
            val uvRowOff = (y / 2) * uvW
            for (x in 0 until w) {
                val c = pixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                yPlane[rowOff + x] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte()
                if ((x and 1) == 0 && (y and 1) == 0) {
                    val uvIdx = uvRowOff + (x shr 1)
                    uPlane[uvIdx] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    vPlane[uvIdx] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                }
            }
        }
        return YuvFrame(
            width = w, height = h,
            yPlane = yPlane, yRowStride = w, yPixelStride = 1,
            uPlane = uPlane, vPlane = vPlane, uvRowStride = uvW, uvPixelStride = 1
        )
    }

    /**
     * Full multi-strategy pure-Kotlin YUV_420_888 document detector.
     */
    fun detectYuv(
        frame: YuvFrame,
        workspace: Workspace = Workspace(),
        maxSide: Int = ANALYSIS_MAX_DIM,
        minConfidence: Float = DEFAULT_MIN_CONFIDENCE
    ): DetectionResult {
        val effW = frame.cropWidth.coerceIn(0, frame.width - frame.cropLeft.coerceAtLeast(0))
        val effH = frame.cropHeight.coerceIn(0, frame.height - frame.cropTop.coerceAtLeast(0))
        if (effW < 32 || effH < 32) {
            return DetectionResult(DocumentQuad.insetDefault(), 0f, false, DetectionStrategy.FALLBACK)
        }

        val hasChroma = frame.uPlane != null && frame.vPlane != null && frame.uvRowStride > 0
        downsampleAndRotate(frame, workspace, maxSide, hasChroma)

        val w = workspace.w
        val h = workspace.h
        val n = w * h

        gaussianBlur3x3(workspace.yRaw, workspace.yBlur, w, h)
        if (hasChroma) {
            gaussianBlur3x3(workspace.uRaw, workspace.uBlur, w, h)
            gaussianBlur3x3(workspace.vRaw, workspace.vBlur, w, h)
        }

        val (shiftX, shiftY) = computeGlobalShift(workspace, w, h)
        computeSobelAndNms(workspace, w, h, hasChroma)
        applyAdaptiveHysteresis(workspace, w, h, n)

        val paperModelValid = computePaperLikelihoodMap(workspace, w, h, hasChroma)
        val candidates = ArrayList<DetectionCandidate>(16)

        if (paperModelValid) proposePaperColorQuad(workspace, w, h, candidates)
        proposeConnectedComponentsQuad(workspace, w, h, hasChroma, candidates)
        proposeOrientationProjectionQuad(workspace, w, h, candidates)
        proposeQuadrantHalfPlaneQuad(workspace, w, h, candidates)
        proposeCenterRayCastQuad(workspace, w, h, hasChroma, candidates)
        proposeAdaptiveLocalThresholdQuad(workspace, w, h, hasChroma, candidates)

        val deduped = deduplicate(candidates, DEDUP_TOLERANCE)
        var bestQuad = DocumentQuad.insetDefault(0.04f)
        var bestScore = 0f
        var bestStrategy = DetectionStrategy.FALLBACK
        val textureDensity = computeInteriorEdgeDensity(workspace, w, h)

        for (cand in deduped) {
            val score = scoreCandidate(workspace, w, h, hasChroma, cand.quad, cand.strategy, textureDensity, paperModelValid)
            if (score > bestScore) {
                bestScore = score
                bestQuad = cand.quad
                bestStrategy = cand.strategy
            }
        }

        // 2-phase magnetic edge snapping
        if (bestScore >= minConfidence * 0.72f) {
            val snapped = refineQuadToEdges(workspace, w, h, bestQuad, paperModelValid)
            if (snapped != null) {
                val snappedScore = scoreCandidate(workspace, w, h, hasChroma, snapped, bestStrategy, textureDensity, paperModelValid)
                val oldTrans = if (paperModelValid) measurePaperBoundaryTransition(workspace, w, h, bestQuad) else 0f
                val newTrans = if (paperModelValid) measurePaperBoundaryTransition(workspace, w, h, snapped) else 0f
                val betterBoundary = newTrans >= oldTrans + 0.04f
                if (snappedScore >= bestScore - 0.025f || (betterBoundary && snappedScore >= bestScore - 0.06f)) {
                    bestQuad = snapped
                    bestScore = max(bestScore, snappedScore)
                }
            }
        }

        val finalConf = bestScore.coerceIn(0f, 1f)
        val confident = finalConf >= minConfidence
        return DetectionResult(
            quad = if (confident) bestQuad.orderedAndClamped().copy(confidence = finalConf) else DocumentQuad.insetDefault(0.04f),
            confidence = finalConf,
            isConfident = confident,
            strategy = if (confident) bestStrategy else DetectionStrategy.FALLBACK,
            shiftX = shiftX,
            shiftY = shiftY,
            lumaSignature = workspace.lumaSig.copyOf()
        )
    }

    private fun downsampleAndRotate(frame: YuvFrame, ws: Workspace, maxSide: Int, hasChroma: Boolean) {
        val cropX = frame.cropLeft.coerceIn(0, (frame.width - 1).coerceAtLeast(0))
        val cropY = frame.cropTop.coerceIn(0, (frame.height - 1).coerceAtLeast(0))
        val srcW = frame.cropWidth.coerceIn(1, (frame.width - cropX).coerceAtLeast(1))
        val srcH = frame.cropHeight.coerceIn(1, (frame.height - cropY).coerceAtLeast(1))
        val scale = min(1f, maxSide.toFloat() / max(srcW, srcH).toFloat())
        val unrotW = (srcW * scale).roundToInt().coerceAtLeast(32)
        val unrotH = (srcH * scale).roundToInt().coerceAtLeast(32)
        val rot = ((frame.rotationDegrees % 360) + 360) % 360
        val dstW = if (rot == 90 || rot == 270) unrotH else unrotW
        val dstH = if (rot == 90 || rot == 270) unrotW else unrotH

        ws.ensureCapacity(dstW, dstH)

        val yPlane = frame.yPlane
        val yRowStride = frame.yRowStride
        val yPixStride = frame.yPixelStride
        val uPlane = frame.uPlane
        val vPlane = frame.vPlane
        val uvRowStride = frame.uvRowStride
        val uvPixStride = frame.uvPixelStride
        val blockW = max(1f, srcW.toFloat() / unrotW.toFloat())
        val blockH = max(1f, srcH.toFloat() / unrotH.toFloat())
        val cropBottom = cropY + srcH
        val cropRight = cropX + srcW

        for (uy in 0 until unrotH) {
            val sy0 = (cropY + (uy * blockH).toInt()).coerceIn(cropY, cropBottom - 1)
            val sy1 = min(cropBottom, (cropY + ((uy + 1) * blockH).toInt()).coerceAtLeast(sy0 + 1))
            val syMid = (sy0 + sy1) shr 1
            val stepY = max(1, (sy1 - sy0) / 2)

            for (ux in 0 until unrotW) {
                val sx0 = (cropX + (ux * blockW).toInt()).coerceIn(cropX, cropRight - 1)
                val sx1 = min(cropRight, (cropX + ((ux + 1) * blockW).toInt()).coerceAtLeast(sx0 + 1))
                val sxMid = (sx0 + sx1) shr 1
                val stepX = max(1, (sx1 - sx0) / 2)

                var ySum = 0; var yCnt = 0
                var sy = sy0
                while (sy < sy1) {
                    val rOff = sy * yRowStride
                    var sx = sx0
                    while (sx < sx1) {
                        val idx = rOff + sx * yPixStride
                        if (idx in yPlane.indices) {
                            ySum += yPlane[idx].toInt() and 0xFF
                            yCnt++
                        }
                        sx += stepX
                    }
                    sy += stepY
                }
                val dstIdx = when (rot) {
                    90 -> ux * unrotH + (unrotH - 1 - uy)
                    180 -> (unrotH - 1 - uy) * unrotW + (unrotW - 1 - ux)
                    270 -> (unrotW - 1 - ux) * unrotH + uy
                    else -> uy * unrotW + ux
                }
                ws.yRaw[dstIdx] = if (yCnt > 0) ySum / yCnt else 0

                if (hasChroma && uPlane != null && vPlane != null) {
                    val cOff = (syMid shr 1) * uvRowStride + (sxMid shr 1) * uvPixStride
                    ws.uRaw[dstIdx] = if (cOff in uPlane.indices) uPlane[cOff].toInt() and 0xFF else 128
                    ws.vRaw[dstIdx] = if (cOff in vPlane.indices) vPlane[cOff].toInt() and 0xFF else 128
                }
            }
        }
    }

    private fun gaussianBlur3x3(src: IntArray, dst: IntArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val y0 = max(0, y - 1) * w
            val y1 = y * w
            val y2 = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val x0 = max(0, x - 1)
                val x2 = min(w - 1, x + 1)
                dst[y1 + x] = (src[y0 + x0] + (src[y0 + x] shl 1) + src[y0 + x2] +
                    (src[y1 + x0] shl 1) + (src[y1 + x] shl 2) + (src[y1 + x2] shl 1) +
                    src[y2 + x0] + (src[y2 + x] shl 1) + src[y2 + x2]) shr 4
            }
        }
    }

    private fun computeGlobalShift(ws: Workspace, w: Int, h: Int): Pair<Float, Float> {
        val cellW = w.toFloat() / SIG_W
        val cellH = h.toFloat() / SIG_H
        for (gy in 0 until SIG_H) {
            val y0 = (gy * cellH).toInt().coerceIn(0, h - 1)
            val y1 = ((gy + 1) * cellH).toInt().coerceIn(y0 + 1, h)
            for (gx in 0 until SIG_W) {
                val x0 = (gx * cellW).toInt().coerceIn(0, w - 1)
                val x1 = ((gx + 1) * cellW).toInt().coerceIn(x0 + 1, w)
                var sum = 0f; var cnt = 0
                var y = y0
                while (y < y1) {
                    val row = y * w
                    var x = x0
                    while (x < x1) { sum += ws.yBlur[row + x]; cnt++; x += 2 }
                    y += 2
                }
                ws.lumaSig[gy * SIG_W + gx] = if (cnt > 0) sum / cnt else 0f
            }
        }
        var bestDx = 0; var bestDy = 0
        if (ws.hasPrevSig) {
            var bestSad = Float.MAX_VALUE
            for (dy in -1..1) {
                for (dx in -1..1) {
                    var sad = 0f; var cnt = 0
                    for (gy in 1 until SIG_H - 1) {
                        val py = gy - dy
                        for (gx in 1 until SIG_W - 1) {
                            sad += abs(ws.lumaSig[gy * SIG_W + gx] - ws.prevLumaSig[py * SIG_W + (gx - dx)])
                            cnt++
                        }
                    }
                    val avg = sad / max(1, cnt) + if (dx == 0 && dy == 0) 0f else 1.5f
                    if (avg < bestSad) { bestSad = avg; bestDx = dx; bestDy = dy }
                }
            }
        }
        System.arraycopy(ws.lumaSig, 0, ws.prevLumaSig, 0, SIG_GRID_SIZE)
        ws.hasPrevSig = true
        return Pair(bestDx.toFloat() / SIG_W, bestDy.toFloat() / SIG_H)
    }

    private fun computeSobelAndNms(ws: Workspace, w: Int, h: Int, hasChroma: Boolean) {
        val y = ws.yBlur; val u = ws.uBlur; val v = ws.vBlur
        val gxArr = ws.gx; val gyArr = ws.gy; val mag = ws.mag; val nms = ws.nms
        val n = w * h
        for (i in 0 until n) { mag[i] = 0f; nms[i] = 0f; gxArr[i] = 0f; gyArr[i] = 0f }

        for (py in 1 until h - 1) {
            val r0 = (py - 1) * w; val r1 = py * w; val r2 = (py + 1) * w
            for (px in 1 until w - 1) {
                val i = r1 + px
                var totalGx = ((-y[r0 + px - 1] + y[r0 + px + 1]) + ((-y[r1 + px - 1] + y[r1 + px + 1]) shl 1) + (-y[r2 + px - 1] + y[r2 + px + 1])).toFloat()
                var totalGy = ((-y[r0 + px - 1] - (y[r0 + px] shl 1) - y[r0 + px + 1]) + (y[r2 + px - 1] + (y[r2 + px] shl 1) + y[r2 + px + 1])).toFloat()
                var m = hypot(totalGx, totalGy)
                if (hasChroma) {
                    val uGx = (u[r1 + px + 1] - u[r1 + px - 1]) * 2.2f
                    val uGy = (u[r2 + px] - u[r0 + px]) * 2.2f
                    val vGx = (v[r1 + px + 1] - v[r1 + px - 1]) * 2.2f
                    val vGy = (v[r2 + px] - v[r0 + px]) * 2.2f
                    val cMag = hypot(uGx, uGy) + hypot(vGx, vGy)
                    if (cMag > 0f) {
                        m += cMag * CHROMA_EDGE_WEIGHT
                        if (abs(totalGx) + abs(totalGy) < cMag * 0.6f) { totalGx = uGx + vGx; totalGy = uGy + vGy }
                    }
                }
                gxArr[i] = totalGx; gyArr[i] = totalGy; mag[i] = m
            }
        }

        for (py in 1 until h - 1) {
            val r = py * w
            for (px in 1 until w - 1) {
                val i = r + px
                val m = mag[i]
                if (m < 8f) continue
                val ax = abs(gxArr[i]); val ay = abs(gyArr[i])
                val (m1, m2) = when {
                    ax > ay * 2.414f -> mag[i - 1] to mag[i + 1]
                    ay > ax * 2.414f -> mag[i - w] to mag[i + w]
                    (gxArr[i] >= 0f) == (gyArr[i] >= 0f) -> mag[i - w - 1] to mag[i + w + 1]
                    else -> mag[i - w + 1] to mag[i + w - 1]
                }
                if (m >= m1 && m >= m2) nms[i] = m
            }
        }
    }

    private fun applyAdaptiveHysteresis(ws: Workspace, w: Int, h: Int, n: Int) {
        val nms = ws.nms; val edges = ws.edges; val hist = ws.hist
        hist.fill(0)
        var maxMag = 1f
        for (i in 0 until n) {
            val m = nms[i]
            if (m > maxMag) maxMag = m
            if (m > 0f) hist[(m * 0.25f).toInt().coerceIn(0, 255)]++
        }
        var nonZero = 0
        for (b in 2..255) nonZero += hist[b]
        var high = (maxMag * 0.28f).coerceIn(28f, 180f)
        if (nonZero > 40) {
            val target = (nonZero * 0.80f).toInt()
            var acc = 0
            for (b in 2..255) {
                acc += hist[b]
                if (acc >= target) { high = max(high * 0.65f, b * 4f).coerceIn(24f, 190f); break }
            }
        }
        val low = high * 0.42f
        val q = ws.bfsQueue
        var qHead = 0; var qTail = 0
        for (i in 0 until n) {
            val m = nms[i]
            when {
                m >= high -> { edges[i] = 2; if (qTail < q.size) q[qTail++] = i }
                m >= low -> edges[i] = 1
                else -> edges[i] = 0
            }
        }
        while (qHead < qTail) {
            val idx = q[qHead++]
            val x = idx % w; val y = idx / w
            if (x == 0 || x == w - 1 || y == 0 || y == h - 1) continue
            for (dy in -1..1) {
                val nr = (y + dy) * w
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val ni = nr + x + dx
                    if (edges[ni].toInt() == 1) { edges[ni] = 2; if (qTail < q.size) q[qTail++] = ni }
                }
            }
        }
    }

    private fun computePaperLikelihoodMap(ws: Workspace, w: Int, h: Int, hasChroma: Boolean): Boolean {
        val y = ws.yBlur; val u = ws.uBlur; val v = ws.vBlur
        val prob = ws.paperProb; val hist = ws.hist; val n = w * h

        val cx0 = (w * 0.28f).toInt().coerceIn(0, w - 1)
        val cx1 = (w * 0.72f).toInt().coerceIn(cx0 + 1, w)
        val cy0 = (h * 0.25f).toInt().coerceIn(0, h - 1)
        val cy1 = (h * 0.75f).toInt().coerceIn(cy0 + 1, h)
        hist.fill(0)
        var coreCnt = 0
        for (py in cy0 until cy1 step 2) {
            val r = py * w
            for (px in cx0 until cx1 step 2) { hist[y[r + px]]++; coreCnt++ }
        }
        if (coreCnt < 16) { for (i in 0 until n) prob[i] = 0f; return false }
        var acc = 0; var paperY = 200; val p72Target = (coreCnt * 0.72f).toInt().coerceAtLeast(1)
        for (bin in 0..255) { acc += hist[bin]; if (acc >= p72Target) { paperY = bin; break } }

        var pUSum = 0L; var pVSum = 0L; var pCnt = 0
        if (hasChroma) {
            for (py in cy0 until cy1 step 2) {
                val r = py * w
                for (px in cx0 until cx1 step 2) {
                    val idx = r + px
                    if (y[idx] in (paperY - 24)..(paperY + 28)) { pUSum += u[idx]; pVSum += v[idx]; pCnt++ }
                }
            }
        }
        val paperU = if (hasChroma && pCnt > 0) pUSum.toFloat() / pCnt else 128f
        val paperV = if (hasChroma && pCnt > 0) pVSum.toFloat() / pCnt else 128f

        val band = max(2, min(w, h) / 30)
        hist.fill(0)
        var bCnt = 0; var bUSum = 0L; var bVSum = 0L
        for (px in 0 until w step 2) {
            for (by in 0 until band) {
                val i1 = by * w + px; val i2 = (h - 1 - by) * w + px
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { bUSum += u[i1] + u[i2]; bVSum += v[i1] + v[i2] }
            }
        }
        for (py in 0 until h step 2) {
            for (bx in 0 until band) {
                val i1 = py * w + bx; val i2 = py * w + (w - 1 - bx)
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { bUSum += u[i1] + u[i2]; bVSum += v[i1] + v[i2] }
            }
        }
        var bAcc = 0; var borderY = 60
        for (bin in 0..255) { bAcc += hist[bin]; if (bAcc >= bCnt / 2) { borderY = bin; break } }
        val borderU = if (hasChroma && bCnt > 0) bUSum.toFloat() / bCnt else 128f
        val borderV = if (hasChroma && bCnt > 0) bVSum.toFloat() / bCnt else 128f

        val lumaSep = abs(paperY - borderY).toFloat()
        val chromaSep = if (hasChroma) (abs(paperU - borderU) + abs(paperV - borderV)) else 0f
        if (lumaSep < 18f && chromaSep < 18f) { for (i in 0 until n) prob[i] = 0f; return false }

        val chromaDominant = hasChroma && chromaSep >= 22f
        val paperDarkerThanBg = paperY < borderY - 22

        for (i in 0 until n) {
            val pyVal = y[i].toFloat()
            val lumProb = when {
                paperDarkerThanBg -> {
                    val mid = (paperY + borderY) * 0.5f
                    val span = max(18f, lumaSep * 0.45f)
                    ((mid + span * 0.4f - pyVal) / span).coerceIn(0f, 1f)
                }
                lumaSep >= 22f -> {
                    val lowCut = min(paperY - 46f, (borderY + paperY) * 0.5f - 8f)
                    val highCut = paperY + 20f
                    when {
                        pyVal >= highCut -> 1f
                        pyVal <= lowCut -> 0f
                        else -> ((pyVal - lowCut) / max(1f, highCut - lowCut)).coerceIn(0f, 1f)
                    }
                }
                else -> (1f - abs(pyVal - paperY) / 56f).coerceIn(0f, 1f)
            }
            prob[i] = if (hasChroma) {
                val cToPaper = abs(u[i] - paperU) + abs(v[i] - paperV)
                val cToBg = abs(u[i] - borderU) + abs(v[i] - borderV)
                val chromaProb = if (chromaDominant) {
                    val rel = cToBg / max(1f, cToPaper + cToBg)
                    val absMatch = (1f - cToPaper / max(32f, chromaSep * 1.15f)).coerceIn(0f, 1f)
                    (rel * 0.55f + absMatch * 0.45f).coerceIn(0f, 1f)
                } else {
                    (1f - cToPaper / 54f).coerceIn(0f, 1f)
                }
                when {
                    lumaSep < 22f && chromaDominant -> chromaProb * (0.45f + 0.55f * lumProb)
                    chromaDominant -> (lumProb * 0.58f + chromaProb * 0.42f).coerceIn(0f, 1f)
                    else -> (lumProb * 0.80f + chromaProb * 0.20f).coerceIn(0f, 1f)
                }
            } else lumProb
        }
        return true
    }

    private fun proposePaperColorQuad(ws: Workspace, w: Int, h: Int, out: MutableList<DetectionCandidate>) {
        val n = w * h; val prob = ws.paperProb; val mask = ws.brightMask; val labels = ws.compLabels
        var hitCnt = 0
        for (i in 0 until n) { labels[i] = 0; val hit = prob[i] >= 0.50f; mask[i] = hit; if (hit) hitCnt++ }
        val coverage = hitCnt.toFloat() / n
        if (coverage < 0.12f || coverage > 0.94f) return
        clearMaskBorder(mask, w, h)
        extractLargestCenteredComponentQuad(ws, w, h, n, minFrac = 0.10f, maxArea = 0.94f, strategy = DetectionStrategy.PAPER_COLOR_MODEL, out = out)
    }

    private fun proposeConnectedComponentsQuad(ws: Workspace, w: Int, h: Int, hasChroma: Boolean, out: MutableList<DetectionCandidate>) {
        val n = w * h; val y = ws.yBlur; val u = ws.uBlur; val v = ws.vBlur; val hist = ws.hist
        val band = max(2, min(w, h) / 36)
        hist.fill(0)
        var bCnt = 0; var uSum = 0L; var vSum = 0L
        for (x in 0 until w step 2) {
            for (yy in 0 until band) {
                val i1 = yy * w + x; val i2 = (h - 1 - yy) * w + x
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { uSum += u[i1] + u[i2]; vSum += v[i1] + v[i2] }
            }
        }
        for (yy in 0 until h step 2) {
            for (x in 0 until band) {
                val i1 = yy * w + x; val i2 = yy * w + (w - 1 - x)
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { uSum += u[i1] + u[i2]; vSum += v[i1] + v[i2] }
            }
        }
        var acc = 0; var borderMed = 60
        for (bin in 0..255) { acc += hist[bin]; if (acc >= bCnt / 2) { borderMed = bin; break } }
        val bgU = if (hasChroma && bCnt > 0) (uSum / bCnt).toInt() else 128
        val bgV = if (hasChroma && bCnt > 0) (vSum / bCnt).toInt() else 128

        hist.fill(0)
        for (i in 0 until n) hist[y[i]]++
        var pAcc = 0; var p85 = 210; val pTarget = (n * 0.85f).toInt()
        for (bin in 0..255) { pAcc += hist[bin]; if (pAcc >= pTarget) { p85 = bin; break } }
        val contrast = p85 - borderMed
        val thresh = (borderMed + contrast * 0.44f).toInt().coerceIn(50, 225)
        val useChromaMask = hasChroma && contrast < 42

        val mask = ws.brightMask; val labels = ws.compLabels
        var maskCnt = 0
        for (i in 0 until n) {
            labels[i] = 0
            val hit = (contrast >= 20 && y[i] >= thresh) || (useChromaMask && (abs(u[i] - bgU) + abs(v[i] - bgV) > 26))
            mask[i] = hit
            if (hit) maskCnt++
        }
        val coverage = maskCnt.toFloat() / n
        if (coverage < 0.08f || coverage > 0.96f) return
        extractLargestCenteredComponentQuad(ws, w, h, n, minFrac = 0.08f, maxArea = 0.94f, strategy = DetectionStrategy.CONNECTED_COMPONENTS, out = out)
    }

    private fun proposeAdaptiveLocalThresholdQuad(ws: Workspace, w: Int, h: Int, hasChroma: Boolean, out: MutableList<DetectionCandidate>) {
        val n = w * h; val y = ws.yBlur; val integral = ws.integralY; val iw = w + 1
        for (x in 0..w) integral[x] = 0
        for (py in 0 until h) {
            val srcOff = py * w; val curOff = (py + 1) * iw; val prevOff = py * iw
            var rowSum = 0; integral[curOff] = 0
            for (px in 0 until w) {
                rowSum += y[srcOff + px]
                integral[curOff + px + 1] = integral[prevOff + px + 1] + rowSum
            }
        }
        val winR = (min(w, h) / 7).coerceIn(10, 42)
        val mask = ws.brightMask; val labels = ws.compLabels
        var maskCnt = 0
        for (py in 0 until h) {
            val y0 = max(0, py - winR); val y1 = min(h, py + winR + 1)
            val r0 = y0 * iw; val r1 = y1 * iw; val rowOff = py * w; val bh = y1 - y0
            for (px in 0 until w) {
                val x0 = max(0, px - winR); val x1 = min(w, px + winR + 1)
                val localMean = (integral[r1 + x1] - integral[r0 + x1] - integral[r1 + x0] + integral[r0 + x0]) / (bh * (x1 - x0))
                val idx = rowOff + px
                labels[idx] = 0
                val hit = if (hasChroma) (y[idx] > localMean - 8 && y[idx] > 56) else (y[idx] > localMean - 6 && y[idx] > 52)
                mask[idx] = hit
                if (hit) maskCnt++
            }
        }
        val coverage = maskCnt.toFloat() / n
        if (coverage < 0.14f || coverage > 0.94f) return
        clearMaskBorder(mask, w, h)
        extractLargestCenteredComponentQuad(ws, w, h, n, minFrac = 0.12f, maxArea = 0.92f, strategy = DetectionStrategy.ADAPTIVE_LOCAL_THRESHOLD, out = out)
    }

    private fun clearMaskBorder(mask: BooleanArray, w: Int, h: Int) {
        for (px in 0 until w) { mask[px] = false; mask[(h - 1) * w + px] = false }
        for (py in 0 until h) { mask[py * w] = false; mask[py * w + (w - 1)] = false }
    }

    private fun extractLargestCenteredComponentQuad(
        ws: Workspace, w: Int, h: Int, n: Int,
        minFrac: Float, maxArea: Float,
        strategy: DetectionStrategy,
        out: MutableList<DetectionCandidate>
    ) {
        val mask = ws.brightMask; val labels = ws.compLabels; val q = ws.bfsQueue
        var bestLabel = 0; var bestScore = -1f; var curLabel = 0
        val minComp = (n * minFrac).toInt()
        val cx = w * 0.5f; val cy = h * 0.5f

        for (i in 0 until n) {
            if (!mask[i] || labels[i] != 0) continue
            curLabel++
            var head = 0; var tail = 0; var sumX = 0L; var sumY = 0L; var borderTouch = 0
            labels[i] = curLabel; q[tail++] = i
            while (head < tail) {
                val idx = q[head++]
                val px = idx % w; val py = idx / w
                sumX += px; sumY += py
                if (px <= 2 || px >= w - 3 || py <= 2 || py >= h - 3) borderTouch++
                if (px > 0) { val ni = idx - 1; if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni } }
                if (px < w - 1) { val ni = idx + 1; if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni } }
                if (py > 0) { val ni = idx - w; if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni } }
                if (py < h - 1) { val ni = idx + w; if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni } }
            }
            if (tail >= minComp) {
                val dist = hypot((sumX.toFloat() / tail - cx) / w, (sumY.toFloat() / tail - cy) / h)
                val borderPen = if (strategy == DetectionStrategy.ADAPTIVE_LOCAL_THRESHOLD) (borderTouch.toFloat() / tail) * 1.5f else 0f
                val compScore = (tail.toFloat() / n) * (1.25f - dist) - borderPen
                if (compScore > bestScore) { bestScore = compScore; bestLabel = curLabel }
            }
        }
        if (bestLabel == 0) return

        val borderPts = ArrayList<NormPoint>(min(w + h, 1024))
        for (py in 1 until h - 1) {
            val r = py * w
            for (px in 1 until w - 1) {
                val i = r + px
                if (labels[i] != bestLabel) continue
                if (labels[i - 1] != bestLabel || labels[i + 1] != bestLabel ||
                    labels[i - w] != bestLabel || labels[i + w] != bestLabel
                ) {
                    borderPts.add(NormPoint(px.toFloat() / w, py.toFloat() / h))
                }
            }
        }
        if (borderPts.size < 16) return
        val hull = convexHull(borderPts)
        val quad = simplifyHullToQuad(hull) ?: return
        if (quad.isReasonablePageShape() && quad.area() in 0.12f..maxArea) {
            out.add(DetectionCandidate(quad.orderedAndClamped(), 0f, strategy))
        }
    }

    private fun proposeOrientationProjectionQuad(ws: Workspace, w: Int, h: Int, out: MutableList<DetectionCandidate>) {
        val rowH = ws.rowProjH; val colV = ws.colProjV
        for (y in 0 until h) rowH[y] = 0f
        for (x in 0 until w) colV[x] = 0f
        for (py in 2 until h - 2) {
            val r = py * w
            for (px in 2 until w - 2) {
                val i = r + px
                if (ws.edges[i].toInt() != 2) continue
                val ax = abs(ws.gx[i]); val ay = abs(ws.gy[i])
                if (ay > ax * 1.45f) rowH[py] += ws.mag[i]
                if (ax > ay * 1.45f) colV[px] += ws.mag[i]
            }
        }
        val topIdx = pickOuterPeak(rowH, 2, (h * 0.36f).toInt(), true)
        val botIdx = pickOuterPeak(rowH, (h * 0.64f).toInt(), h - 2, false)
        val leftIdx = pickOuterPeak(colV, 2, (w * 0.36f).toInt(), true)
        val rightIdx = pickOuterPeak(colV, (w * 0.64f).toInt(), w - 2, false)
        if (topIdx < 0 || botIdx < 0 || leftIdx < 0 || rightIdx < 0) return

        val l = leftIdx.toFloat() / w; val r = rightIdx.toFloat() / w
        val t = topIdx.toFloat() / h; val b = botIdx.toFloat() / h
        val quad = DocumentQuad(NormPoint(l, t), NormPoint(r, t), NormPoint(r, b), NormPoint(l, b)).orderedAndClamped()
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad, 0f, DetectionStrategy.ORIENTATION_PROJECTION))
        }
    }

    private fun pickOuterPeak(profile: FloatArray, start: Int, end: Int, fromStart: Boolean): Int {
        if (end <= start + 2) return -1
        var maxVal = 0f
        for (i in start until end) {
            val s = profile[i] + (profile.getOrElse(i - 1) { 0f } + profile.getOrElse(i + 1) { 0f }) * 0.5f
            if (s > maxVal) maxVal = s
        }
        if (maxVal < 60f) return -1
        val thresh = maxVal * 0.58f
        val range = if (fromStart) start until end else (end - 1) downTo start
        for (i in range) {
            val s = profile[i] + (profile.getOrElse(i - 1) { 0f } + profile.getOrElse(i + 1) { 0f }) * 0.5f
            if (s >= thresh) return i
        }
        return -1
    }

    private fun proposeQuadrantHalfPlaneQuad(ws: Workspace, w: Int, h: Int, out: MutableList<DetectionCandidate>) {
        val topPts = ArrayList<NormPoint>(64); val botPts = ArrayList<NormPoint>(64)
        val leftPts = ArrayList<NormPoint>(64); val rightPts = ArrayList<NormPoint>(64)
        val edges = ws.edges; val gx = ws.gx; val gy = ws.gy

        val stepX = max(2, w / 36)
        for (px in (w / 10) until (w - w / 10) step stepX) {
            for (py in 2 until (h * 0.44f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gy[i]) > abs(gx[i]) * 0.85f) { topPts.add(NormPoint(px.toFloat() / w, py.toFloat() / h)); break }
            }
            for (py in (h - 3) downTo (h * 0.56f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gy[i]) > abs(gx[i]) * 0.85f) { botPts.add(NormPoint(px.toFloat() / w, py.toFloat() / h)); break }
            }
        }
        val stepY = max(2, h / 36)
        for (py in (h / 10) until (h - h / 10) step stepY) {
            for (px in 2 until (w * 0.44f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gx[i]) > abs(gy[i]) * 0.85f) { leftPts.add(NormPoint(px.toFloat() / w, py.toFloat() / h)); break }
            }
            for (px in (w - 3) downTo (w * 0.56f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gx[i]) > abs(gy[i]) * 0.85f) { rightPts.add(NormPoint(px.toFloat() / w, py.toFloat() / h)); break }
            }
        }
        if (topPts.size < 6 || botPts.size < 6 || leftPts.size < 6 || rightPts.size < 6) return
        val topLine = fitRobustLine(topPts, true) ?: return
        val botLine = fitRobustLine(botPts, true) ?: return
        val leftLine = fitRobustLine(leftPts, false) ?: return
        val rightLine = fitRobustLine(rightPts, false) ?: return
        val tl = intersectLines(topLine, leftLine) ?: return
        val tr = intersectLines(topLine, rightLine) ?: return
        val br = intersectLines(botLine, rightLine) ?: return
        val bl = intersectLines(botLine, leftLine) ?: return
        if (listOf(tl, tr, br, bl).any { it.x !in -0.15f..1.15f || it.y !in -0.15f..1.15f }) return
        if ((tl.x > 0.5f && tr.x > 0.5f) || (tl.y > 0.5f && bl.y > 0.5f)) return
        val quad = DocumentQuad(tl, tr, br, bl).orderedAndClamped()
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad, 0f, DetectionStrategy.QUADRANT_FITTING))
        }
    }

    private fun proposeCenterRayCastQuad(ws: Workspace, w: Int, h: Int, hasChroma: Boolean, out: MutableList<DetectionCandidate>) {
        val cx = w * 0.5f; val cy = h * 0.5f
        val y = ws.yBlur; val u = ws.uBlur; val v = ws.vBlur
        var refYSum = 0f; var refUSum = 0f; var refVSum = 0f; var refCnt = 0
        val rHalf = max(4, min(w, h) / 24)
        for (py in (cy.toInt() - rHalf)..(cy.toInt() + rHalf)) {
            if (py !in 0 until h) continue
            for (px in (cx.toInt() - rHalf)..(cx.toInt() + rHalf)) {
                if (px !in 0 until w) continue
                val i = py * w + px
                refYSum += y[i]; if (hasChroma) { refUSum += u[i]; refVSum += v[i] }; refCnt++
            }
        }
        if (refCnt == 0) return
        val refY = refYSum / refCnt; val refU = refUSum / refCnt; val refV = refVSum / refCnt

        val topPts = ArrayList<NormPoint>(16); val botPts = ArrayList<NormPoint>(16)
        val leftPts = ArrayList<NormPoint>(16); val rightPts = ArrayList<NormPoint>(16)
        val maxDist = hypot(cx, cy); val startR = min(w, h) * 0.14f

        for (ri in 0 until 48) {
            val angle = ri * 2.0 * PI / 48
            val cosA = cos(angle).toFloat(); val sinA = sin(angle).toFloat()
            var hitX = -1f; var hitY = -1f; var r = startR; var outRun = 0
            while (r < maxDist) {
                val px = (cx + cosA * r).toInt(); val py = (cy + sinA * r).toInt()
                if (px !in 2 until (w - 2) || py !in 2 until (h - 2)) break
                val i = py * w + px
                val diff = abs(y[i] - refY) + if (hasChroma) (abs(u[i] - refU) + abs(v[i] - refV)) * 0.9f else 0f
                if (diff > 46f || (ws.edges[i].toInt() == 2 && diff > 22f)) {
                    outRun++
                    if (outRun >= 2) {
                        hitX = (px - cosA).coerceIn(0f, w - 1f) / w
                        hitY = (py - sinA).coerceIn(0f, h - 1f) / h
                        break
                    }
                } else outRun = 0
                r += 2f
            }
            if (hitX < 0f) continue
            val pt = NormPoint(hitX, hitY)
            when {
                abs(cosA) >= abs(sinA) && cosA < 0f -> leftPts.add(pt)
                abs(cosA) >= abs(sinA) && cosA > 0f -> rightPts.add(pt)
                sinA < 0f -> topPts.add(pt)
                else -> botPts.add(pt)
            }
        }
        if (topPts.size < 4 || botPts.size < 4 || leftPts.size < 4 || rightPts.size < 4) return
        val topLine = fitRobustLine(topPts, true) ?: return
        val botLine = fitRobustLine(botPts, true) ?: return
        val leftLine = fitRobustLine(leftPts, false) ?: return
        val rightLine = fitRobustLine(rightPts, false) ?: return
        val tl = intersectLines(topLine, leftLine) ?: return
        val tr = intersectLines(topLine, rightLine) ?: return
        val br = intersectLines(botLine, rightLine) ?: return
        val bl = intersectLines(botLine, leftLine) ?: return
        if (listOf(tl, tr, br, bl).any { it.x !in -0.15f..1.15f || it.y !in -0.15f..1.15f }) return
        val quad = DocumentQuad(tl, tr, br, bl).orderedAndClamped()
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad, 0f, DetectionStrategy.CENTER_RAY_CAST))
        }
    }

    private fun refineQuadToEdges(ws: Workspace, w: Int, h: Int, initial: DocumentQuad, paperModelValid: Boolean): DocumentQuad? {
        val wideRadius = (min(w, h) * 0.14f).roundToInt().coerceIn(10, 38)
        val pass1 = runMagneticEdgePass(ws, w, h, initial, wideRadius, 28, paperModelValid, 0.16f, initial)
        val current = pass1 ?: initial
        val pass2 = runMagneticEdgePass(ws, w, h, current, 5, 30, paperModelValid, 0.08f, initial, maxTotalShift = 0.18f, subPixel = true)
        return pass2 ?: pass1
    }

    private fun runMagneticEdgePass(
        ws: Workspace, w: Int, h: Int, source: DocumentQuad,
        searchRadius: Int, samples: Int, usePaperTransition: Boolean,
        maxCornerShift: Float, minShiftFrom: DocumentQuad,
        maxTotalShift: Float = 0.20f, subPixel: Boolean = false
    ): DocumentQuad? {
        val center = source.center(); val p = source.asList(); val prob = ws.paperProb
        val fittedLines = ArrayList<Line2D>(4)

        fun samplePaper(fx: Float, fy: Float): Float =
            prob[fy.roundToInt().coerceIn(0, h - 1) * w + fx.roundToInt().coerceIn(0, w - 1)]

        fun edgeScoreAt(baseX: Float, baseY: Float, nx: Float, ny: Float, off: Int): Float {
            val px = (baseX + nx * off).roundToInt(); val py = (baseY + ny * off).roundToInt()
            if (px !in 2 until (w - 3) || py !in 2 until (h - 3)) return -1e6f
            val idx = py * w + px
            val gAlign = abs(ws.gx[idx] * nx + ws.gy[idx] * ny)
            val gradScore = (ws.nms[idx] * 0.55f + gAlign * 0.45f) / 180f
            if (!usePaperTransition) return gradScore - abs(off) * 0.002f
            val inAvg = (samplePaper(baseX + nx * (off - 2), baseY + ny * (off - 2)) +
                samplePaper(baseX + nx * (off - 4), baseY + ny * (off - 4)) +
                samplePaper(baseX + nx * (off - 6), baseY + ny * (off - 6))) / 3f
            val outAvg = (samplePaper(baseX + nx * (off + 2), baseY + ny * (off + 2)) +
                samplePaper(baseX + nx * (off + 4), baseY + ny * (off + 4)) +
                samplePaper(baseX + nx * (off + 6), baseY + ny * (off + 6))) / 3f
            val signedTrans = inAvg - outAvg
            val distPenalty = abs(off) * 0.0018f
            return if (subPixel) gradScore * 0.72f + signedTrans * 0.95f - distPenalty
            else signedTrans * 1.45f + gradScore.coerceAtMost(1.8f) * 0.35f - distPenalty
        }

        val minAcceptable = if (usePaperTransition) 0.22f else 0.08f
        for (side in 0..3) {
            val a = p[side]; val b = p[(side + 1) % 4]
            val dx = (b.x - a.x) * w; val dy = (b.y - a.y) * h
            val lenPx = hypot(dx, dy).coerceAtLeast(1f)
            var nx = -dy / lenPx; var ny = dx / lenPx
            if (nx * ((a.x + b.x) * 0.5f - center.x) + ny * ((a.y + b.y) * 0.5f - center.y) < 0f) { nx = -nx; ny = -ny }
            val isHorizontal = abs(dx) >= abs(dy)
            val snappedPts = ArrayList<NormPoint>(samples)
            for (k in 2 until samples - 1) {
                val t = k.toFloat() / samples
                val baseX = (a.x + (b.x - a.x) * t) * (w - 1)
                val baseY = (a.y + (b.y - a.y) * t) * (h - 1)
                var bestScore = minAcceptable; var bestOff = 0; var found = false
                for (off in -searchRadius..searchRadius) {
                    val s = edgeScoreAt(baseX, baseY, nx, ny, off)
                    if (s > bestScore) { bestScore = s; bestOff = off; found = true }
                }
                if (found) {
                    var refined = bestOff.toFloat()
                    if (subPixel && bestOff in (-searchRadius + 1) until searchRadius) {
                        val sL = edgeScoreAt(baseX, baseY, nx, ny, bestOff - 1)
                        val sR = edgeScoreAt(baseX, baseY, nx, ny, bestOff + 1)
                        val denom = sL - 2f * bestScore + sR
                        if (abs(denom) > 1e-4f && sL > -1e5f && sR > -1e5f) {
                            refined = (bestOff + 0.5f * (sL - sR) / denom).coerceIn(bestOff - 0.5f, bestOff + 0.5f)
                        }
                    }
                    snappedPts.add(NormPoint(
                        (baseX + nx * refined).coerceIn(0f, w - 1f) / (w - 1),
                        (baseY + ny * refined).coerceIn(0f, h - 1f) / (h - 1)
                    ))
                }
            }
            if (snappedPts.size < 8) return null
            fittedLines.add(fitRobustLine(snappedPts, isHorizontal) ?: return null)
        }
        val tl = intersectLines(fittedLines[3], fittedLines[0]) ?: return null
        val tr = intersectLines(fittedLines[0], fittedLines[1]) ?: return null
        val br = intersectLines(fittedLines[1], fittedLines[2]) ?: return null
        val bl = intersectLines(fittedLines[2], fittedLines[3]) ?: return null
        if (listOf(tl, tr, br, bl).any { it.x !in -0.06f..1.06f || it.y !in -0.06f..1.06f }) return null
        val cand = DocumentQuad(tl, tr, br, bl).orderedAndClamped()
        if (!cand.isReasonablePageShape() || cand.area() !in 0.14f..0.95f) return null
        if (cand.maxCornerDelta(source) > maxCornerShift || cand.maxCornerDelta(minShiftFrom) > maxTotalShift) return null
        return cand
    }

    private fun measurePaperBoundaryTransition(ws: Workspace, w: Int, h: Int, quad: DocumentQuad): Float {
        val center = quad.center(); val p = quad.asList(); val prob = ws.paperProb
        var sum = 0f; var cnt = 0
        for (s in 0..3) {
            val a = p[s]; val b = p[(s + 1) % 4]
            val dx = (b.x - a.x) * w; val dy = (b.y - a.y) * h
            val lenPx = hypot(dx, dy).coerceAtLeast(1f)
            var nx = -dy / lenPx; var ny = dx / lenPx
            if (nx * ((a.x + b.x) * 0.5f - center.x) + ny * ((a.y + b.y) * 0.5f - center.y) < 0f) { nx = -nx; ny = -ny }
            for (k in 1..7) {
                val t = k / 8f
                val mx = (a.x + (b.x - a.x) * t) * (w - 1)
                val my = (a.y + (b.y - a.y) * t) * (h - 1)
                val inX = (mx - nx * 4f).roundToInt().coerceIn(0, w - 1)
                val inY = (my - ny * 4f).roundToInt().coerceIn(0, h - 1)
                val outX = (mx + nx * 4f).roundToInt().coerceIn(0, w - 1)
                val outY = (my + ny * 4f).roundToInt().coerceIn(0, h - 1)
                sum += prob[inY * w + inX] - prob[outY * w + outX]
                cnt++
            }
        }
        return if (cnt > 0) (sum / cnt).coerceIn(0f, 1f) else 0f
    }

    private fun deduplicate(candidates: List<DetectionCandidate>, tol: Float): List<DetectionCandidate> {
        val unique = ArrayList<DetectionCandidate>(candidates.size)
        for (c in candidates) if (unique.none { it.quad.isDuplicateOf(c.quad, tol) }) unique.add(c)
        return unique
    }

    private fun computeInteriorEdgeDensity(ws: Workspace, w: Int, h: Int): Float {
        var edgeCnt = 0; var total = 0
        for (py in (h / 4) until (3 * h / 4) step 2) {
            val r = py * w
            for (px in (w / 4) until (3 * w / 4) step 2) { total++; if (ws.edges[r + px].toInt() == 2) edgeCnt++ }
        }
        return if (total > 0) edgeCnt.toFloat() / total else 0f
    }

    private fun scoreCandidate(
        ws: Workspace, w: Int, h: Int, hasChroma: Boolean,
        quad: DocumentQuad, strategy: DetectionStrategy,
        interiorTextureDensity: Float, paperModelValid: Boolean
    ): Float {
        val area = quad.area()
        if (area < 0.12f || area > 0.95f || !quad.isConvex()) return 0f
        val areaScore = when {
            area in 0.18f..0.72f -> 1f
            area in 0.14f..0.18f -> 0.55f + (area - 0.14f) / 0.04f * 0.45f
            area in 0.72f..0.90f -> 1f - (area - 0.72f) / 0.18f * 0.35f
            else -> 0.4f
        }
        val p = quad.asList()
        var supported = 0; var total = 0; var sideMin = 1f
        for (s in 0..3) {
            val a = p[s]; val b = p[(s + 1) % 4]; var sideHit = 0
            for (k in 1 until 20) {
                val t = k / 20f
                val px = ((a.x + (b.x - a.x) * t) * (w - 1)).roundToInt().coerceIn(2, w - 3)
                val py = ((a.y + (b.y - a.y) * t) * (h - 1)).roundToInt().coerceIn(2, h - 3)
                var hit = false
                for (dy in -2..2) {
                    val row = (py + dy) * w
                    for (dx in -2..2) if (ws.edges[row + px + dx].toInt() >= 1) { hit = true; break }
                    if (hit) break
                }
                if (hit) sideHit++
            }
            supported += sideHit; total += 19
            sideMin = min(sideMin, sideHit / 19f)
        }
        val edgeSupport = (supported.toFloat() / max(1, total)).coerceIn(0f, 1f)
        val contrastScore = measureBoundaryContrast(ws, w, h, hasChroma, quad)
        val boundaryQuality = if (paperModelValid) {
            (contrastScore * 0.52f + measurePaperBoundaryTransition(ws, w, h, quad) * 0.48f).coerceIn(0f, 1f)
        } else contrastScore
        val rectScore = measureRectangularity(quad)
        val texturePenalty = when {
            interiorTextureDensity > 0.18f && edgeSupport < 0.65f -> 0.40f
            interiorTextureDensity > 0.18f -> ((interiorTextureDensity - 0.14f) * 2.4f).coerceIn(0.20f, 0.48f)
            interiorTextureDensity > 0.12f && edgeSupport < 0.55f -> 0.18f
            else -> 0f
        }
        val avgW = (p[0].distanceTo(p[1]) + p[3].distanceTo(p[2])) * 0.5f
        val avgH = (p[0].distanceTo(p[3]) + p[1].distanceTo(p[2])) * 0.5f
        val aspect = avgW / avgH.coerceAtLeast(1e-4f)
        val bookAspectBonus = when {
            aspect in 0.63f..0.79f -> 0.065f
            aspect in 0.56f..0.86f -> 0.040f
            aspect in 1.20f..1.72f -> 0.025f
            else -> 0f
        }
        val strategyBonus = when (strategy) {
            DetectionStrategy.PAPER_COLOR_MODEL -> 0.055f
            DetectionStrategy.ADAPTIVE_LOCAL_THRESHOLD -> 0.045f
            DetectionStrategy.CONNECTED_COMPONENTS -> 0.04f
            DetectionStrategy.QUADRANT_FITTING -> 0.03f
            DetectionStrategy.CENTER_RAY_CAST -> 0.02f
            else -> 0f
        }
        return (0.21f * areaScore + 0.32f * edgeSupport + 0.26f * boundaryQuality + 0.12f * sideMin + 0.09f * rectScore + strategyBonus + bookAspectBonus - texturePenalty).coerceIn(0f, 1f)
    }

    private fun measureBoundaryContrast(ws: Workspace, w: Int, h: Int, hasChroma: Boolean, quad: DocumentQuad): Float {
        val c = quad.center(); val p = quad.asList(); var diffSum = 0f; var count = 0
        for (s in 0..3) {
            val a = p[s]; val b = p[(s + 1) % 4]
            for (k in listOf(0.25f, 0.5f, 0.75f)) {
                val mx = a.x + (b.x - a.x) * k; val my = a.y + (b.y - a.y) * k
                val vx = mx - c.x; val vy = my - c.y
                val vLen = hypot(vx, vy).coerceAtLeast(1e-4f)
                val nx = vx / vLen * 0.045f; val ny = vy / vLen * 0.045f
                val iIn = ((my - ny) * (h - 1)).roundToInt().coerceIn(0, h - 1) * w + ((mx - nx) * (w - 1)).roundToInt().coerceIn(0, w - 1)
                val iOut = ((my + ny) * (h - 1)).roundToInt().coerceIn(0, h - 1) * w + ((mx + nx) * (w - 1)).roundToInt().coerceIn(0, w - 1)
                var d = abs(ws.yBlur[iIn] - ws.yBlur[iOut]).toFloat()
                if (hasChroma) d += (abs(ws.uBlur[iIn] - ws.uBlur[iOut]) + abs(ws.vBlur[iIn] - ws.vBlur[iOut])) * 0.6f
                diffSum += d; count++
            }
        }
        return (((if (count > 0) diffSum / count else 0f) - 10f) / 70f).coerceIn(0f, 1f)
    }

    private fun measureRectangularity(quad: DocumentQuad): Float {
        val p = quad.asList(); var devSum = 0f
        for (i in 0..3) {
            val prev = p[(i + 3) % 4]; val cur = p[i]; val next = p[(i + 1) % 4]
            val vx1 = prev.x - cur.x; val vy1 = prev.y - cur.y
            val vx2 = next.x - cur.x; val vy2 = next.y - cur.y
            val d = (hypot(vx1, vy1) * hypot(vx2, vy2)).coerceAtLeast(1e-5f)
            devSum += abs((vx1 * vx2 + vy1 * vy2) / d)
        }
        return (1f - devSum * 0.35f).coerceIn(0f, 1f)
    }

    private data class Line2D(val a: Float, val b: Float, val c: Float)

    private fun fitRobustLine(points: List<NormPoint>, isHorizontal: Boolean): Line2D? {
        if (points.size < 4) return null
        val initial = fitLeastSquares(points, isHorizontal) ?: return null
        val denom = hypot(initial.a, initial.b).coerceAtLeast(1e-5f)
        val res = points.map { abs(initial.a * it.x + initial.b * it.y + initial.c) / denom }
        val med = res.sorted()[res.size / 2].coerceAtLeast(0.012f)
        val inliers = points.filterIndexed { idx, _ -> res[idx] <= med * 2.5f }
        return if (inliers.size >= 4) fitLeastSquares(inliers, isHorizontal) ?: initial else initial
    }

    private fun fitLeastSquares(points: List<NormPoint>, isHorizontal: Boolean): Line2D? {
        val n = points.size.toFloat()
        return if (isHorizontal) {
            var sx = 0f; var sy = 0f; var sxx = 0f; var sxy = 0f
            for (p in points) { sx += p.x; sy += p.y; sxx += p.x * p.x; sxy += p.x * p.y }
            val d = n * sxx - sx * sx; if (abs(d) < 1e-6f) return null
            val m = (n * sxy - sx * sy) / d
            Line2D(m, -1f, (sy - m * sx) / n)
        } else {
            var sy = 0f; var sx = 0f; var syy = 0f; var syx = 0f
            for (p in points) { sy += p.y; sx += p.x; syy += p.y * p.y; syx += p.y * p.x }
            val d = n * syy - sy * sy; if (abs(d) < 1e-6f) return null
            val m = (n * syx - sy * sx) / d
            Line2D(-1f, m, (sx - m * sy) / n)
        }
    }

    private fun intersectLines(l1: Line2D, l2: Line2D): NormPoint? {
        val det = l1.a * l2.b - l2.a * l1.b
        if (abs(det) < 1e-5f) return null
        return NormPoint((l1.b * l2.c - l2.b * l1.c) / det, (l2.a * l1.c - l1.a * l2.c) / det)
    }

    private fun convexHull(pts: List<NormPoint>): List<NormPoint> {
        val sorted = pts.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (sorted.size <= 3) return sorted
        fun cross(o: NormPoint, a: NormPoint, b: NormPoint) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<NormPoint>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) lower.removeAt(lower.lastIndex)
            lower.add(p)
        }
        val upper = ArrayList<NormPoint>()
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) upper.removeAt(upper.lastIndex)
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex); upper.removeAt(upper.lastIndex)
        lower.addAll(upper)
        return lower
    }

    private fun simplifyHullToQuad(hull: List<NormPoint>): DocumentQuad? {
        if (hull.size < 4) return null
        if (hull.size == 4) return DocumentQuad(hull[0], hull[1], hull[2], hull[3]).orderedAndClamped()
        val poly = hull.toMutableList()
        while (poly.size > 4) {
            var removeIdx = 0; var minArea = Float.MAX_VALUE; val sz = poly.size
            for (i in 0 until sz) {
                val a = poly[(i + sz - 1) % sz]; val b = poly[i]; val c = poly[(i + 1) % sz]
                val area = abs((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x))
                if (area < minArea) { minArea = area; removeIdx = i }
            }
            poly.removeAt(removeIdx)
        }
        return DocumentQuad(poly[0], poly[1], poly[2], poly[3]).orderedAndClamped()
    }
}
