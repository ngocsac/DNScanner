package com.example.docscan.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Normalized 2D point in [0f..1f] coordinate space.
 */
data class NormPoint(val x: Float, val y: Float) {
    fun distanceTo(other: NormPoint): Float = hypot(x - other.x, y - other.y)
    fun coerceInUnit(): NormPoint = NormPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    operator fun plus(other: NormPoint): NormPoint = NormPoint(x + other.x, y + other.y)
    operator fun minus(other: NormPoint): NormPoint = NormPoint(x - other.x, y - other.y)
    operator fun times(scalar: Float): NormPoint = NormPoint(x * scalar, y * scalar)
}

/**
 * Four corners of a document quadrilateral ordered clockwise:
 * topLeft -> topRight -> bottomRight -> bottomLeft.
 * Coordinates are normalized [0..1] relative to the upright image dimensions.
 */
data class DocumentQuad(
    val topLeft: NormPoint,
    val topRight: NormPoint,
    val bottomRight: NormPoint,
    val bottomLeft: NormPoint,
    val confidence: Float = 0f
) {
    fun asList(): List<NormPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    operator fun get(index: Int): NormPoint = when (index) {
        0 -> topLeft
        1 -> topRight
        2 -> bottomRight
        else -> bottomLeft
    }

    fun withCorner(index: Int, point: NormPoint): DocumentQuad {
        val c = point.coerceInUnit()
        return when (index) {
            0 -> copy(topLeft = c)
            1 -> copy(topRight = c)
            2 -> copy(bottomRight = c)
            3 -> copy(bottomLeft = c)
            else -> this
        }
    }

    fun center(): NormPoint = NormPoint(
        x = (topLeft.x + topRight.x + bottomRight.x + bottomLeft.x) * 0.25f,
        y = (topLeft.y + topRight.y + bottomRight.y + bottomLeft.y) * 0.25f
    )

    fun area(): Float {
        val p0 = topLeft; val p1 = topRight; val p2 = bottomRight; val p3 = bottomLeft
        val s = (p0.x * p1.y - p1.x * p0.y) +
            (p1.x * p2.y - p2.x * p1.y) +
            (p2.x * p3.y - p3.x * p2.y) +
            (p3.x * p0.y - p0.x * p3.y)
        return abs(s) * 0.5f
    }

    fun isConvex(): Boolean {
        val p = asList()
        var pos = false
        var neg = false
        for (i in 0..3) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross > 0.0004f) pos = true
            if (cross < -0.0004f) neg = true
            if (pos && neg) return false
        }
        return true
    }

    /**
     * Rotation-invariant clockwise sorting around centroid, rotated so TL (min x+y) is first.
     */
    fun orderedAndClamped(): DocumentQuad {
        val pts = asList().map { it.coerceInUnit() }
        val cx = (pts[0].x + pts[1].x + pts[2].x + pts[3].x) * 0.25f
        val cy = (pts[0].y + pts[1].y + pts[2].y + pts[3].y) * 0.25f
        val sortedCw = pts.sortedBy { pt -> atan2((pt.y - cy).toDouble(), (pt.x - cx).toDouble()) }
        var tlIdx = 0
        var minSum = Float.MAX_VALUE
        for (i in 0..3) {
            val s = sortedCw[i].x + sortedCw[i].y
            if (s < minSum) {
                minSum = s
                tlIdx = i
            }
        }
        val candidate = DocumentQuad(
            topLeft = sortedCw[tlIdx],
            topRight = sortedCw[(tlIdx + 1) % 4],
            bottomRight = sortedCw[(tlIdx + 2) % 4],
            bottomLeft = sortedCw[(tlIdx + 3) % 4],
            confidence = confidence.coerceIn(0f, 1f)
        )
        return if (candidate.area() < 0.02f) insetDefault(0.04f) else candidate
    }

    fun maxCornerDelta(other: DocumentQuad): Float = max(
        max(topLeft.distanceTo(other.topLeft), topRight.distanceTo(other.topRight)),
        max(bottomRight.distanceTo(other.bottomRight), bottomLeft.distanceTo(other.bottomLeft))
    )

    fun avgCornerDelta(other: DocumentQuad): Float = (
        topLeft.distanceTo(other.topLeft) +
            topRight.distanceTo(other.topRight) +
            bottomRight.distanceTo(other.bottomRight) +
            bottomLeft.distanceTo(other.bottomLeft)
        ) * 0.25f

    fun isDuplicateOf(other: DocumentQuad, tolerance: Float): Boolean =
        maxCornerDelta(other) <= tolerance

    fun translated(dx: Float, dy: Float): DocumentQuad = DocumentQuad(
        topLeft = NormPoint(topLeft.x + dx, topLeft.y + dy).coerceInUnit(),
        topRight = NormPoint(topRight.x + dx, topRight.y + dy).coerceInUnit(),
        bottomRight = NormPoint(bottomRight.x + dx, bottomRight.y + dy).coerceInUnit(),
        bottomLeft = NormPoint(bottomLeft.x + dx, bottomLeft.y + dy).coerceInUnit(),
        confidence = confidence
    )

    fun lerp(target: DocumentQuad, alpha: Float): DocumentQuad {
        val t = alpha.coerceIn(0f, 1f)
        fun mix(a: NormPoint, b: NormPoint) = NormPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        return DocumentQuad(
            topLeft = mix(topLeft, target.topLeft),
            topRight = mix(topRight, target.topRight),
            bottomRight = mix(bottomRight, target.bottomRight),
            bottomLeft = mix(bottomLeft, target.bottomLeft),
            confidence = confidence + (target.confidence - confidence) * t
        ).orderedAndClamped()
    }

    fun rotate90Clockwise(): DocumentQuad = DocumentQuad(
        topLeft = NormPoint(1f - bottomLeft.y, bottomLeft.x),
        topRight = NormPoint(1f - topLeft.y, topLeft.x),
        bottomRight = NormPoint(1f - topRight.y, topRight.x),
        bottomLeft = NormPoint(1f - bottomRight.y, bottomRight.x),
        confidence = confidence
    ).orderedAndClamped()

    fun clamped(): DocumentQuad = DocumentQuad(
        topLeft = topLeft.coerceInUnit(),
        topRight = topRight.coerceInUnit(),
        bottomRight = bottomRight.coerceInUnit(),
        bottomLeft = bottomLeft.coerceInUnit(),
        confidence = confidence.coerceIn(0f, 1f)
    )

    fun isReasonablePageShape(minSideLen: Float = 0.14f, minAngleCosLimit: Float = 0.72f): Boolean {
        if (!isConvex()) return false
        val p = asList()
        for (i in 0..3) {
            if (p[i].distanceTo(p[(i + 1) % 4]) < minSideLen) return false
        }
        for (i in 0..3) {
            val prev = p[(i + 3) % 4]
            val cur = p[i]
            val next = p[(i + 1) % 4]
            val vx1 = prev.x - cur.x
            val vy1 = prev.y - cur.y
            val vx2 = next.x - cur.x
            val vy2 = next.y - cur.y
            val denom = (hypot(vx1, vy1) * hypot(vx2, vy2)).coerceAtLeast(1e-5f)
            val cosTheta = (vx1 * vx2 + vy1 * vy2) / denom
            if (abs(cosTheta) > minAngleCosLimit) return false
        }
        val topW = topLeft.distanceTo(topRight)
        val botW = bottomLeft.distanceTo(bottomRight)
        val leftH = topLeft.distanceTo(bottomLeft)
        val rightH = topRight.distanceTo(bottomRight)
        val wRatio = max(topW, botW) / min(topW, botW).coerceAtLeast(1e-4f)
        val hRatio = max(leftH, rightH) / min(leftH, rightH).coerceAtLeast(1e-4f)
        return wRatio <= 2.4f && hRatio <= 2.4f
    }

    companion object {
        fun fullFrame(confidence: Float = 0f): DocumentQuad = DocumentQuad(
            topLeft = NormPoint(0f, 0f),
            topRight = NormPoint(1f, 0f),
            bottomRight = NormPoint(1f, 1f),
            bottomLeft = NormPoint(0f, 1f),
            confidence = confidence
        )

        fun insetDefault(margin: Float = 0.04f): DocumentQuad {
            val m = margin.coerceIn(0f, 0.25f)
            return DocumentQuad(
                topLeft = NormPoint(m, m),
                topRight = NormPoint(1f - m, m),
                bottomRight = NormPoint(1f - m, 1f - m),
                bottomLeft = NormPoint(m, 1f - m),
                confidence = 0f
            )
        }

        fun fromUnordered(points: List<NormPoint>, confidence: Float = 0f): DocumentQuad {
            require(points.size == 4) { "Expected exactly 4 points, got ${points.size}" }
            return DocumentQuad(points[0], points[1], points[2], points[3], confidence).orderedAndClamped()
        }
    }
}

enum class DetectionStrategy {
    CONNECTED_COMPONENTS,
    PAPER_COLOR_MODEL,
    ADAPTIVE_LOCAL_THRESHOLD,
    ORIENTATION_PROJECTION,
    QUADRANT_FITTING,
    CENTER_RAY_CAST,
    FALLBACK
}

data class DetectionCandidate(
    val quad: DocumentQuad,
    val confidence: Float,
    val strategy: DetectionStrategy
)

data class DetectionResult(
    val quad: DocumentQuad,
    val confidence: Float,
    val isConfident: Boolean,
    val strategy: DetectionStrategy,
    val shiftX: Float = 0f,
    val shiftY: Float = 0f,
    val lumaSignature: FloatArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DetectionResult) return false
        return quad == other.quad &&
            confidence == other.confidence &&
            isConfident == other.isConfident &&
            strategy == other.strategy
    }

    override fun hashCode(): Int {
        var result = quad.hashCode()
        result = 31 * result + confidence.hashCode()
        result = 31 * result + isConfident.hashCode()
        result = 31 * result + strategy.hashCode()
        return result
    }
}

/**
 * Pure Kotlin YUV_420_888 frame wrapper for direct CameraX zero-Bitmap analysis and JVM tests.
 */
class YuvFrame(
    val width: Int,
    val height: Int,
    val yPlane: ByteArray,
    val yRowStride: Int,
    val yPixelStride: Int = 1,
    val uPlane: ByteArray? = null,
    val vPlane: ByteArray? = null,
    val uvRowStride: Int = 0,
    val uvPixelStride: Int = 1,
    val rotationDegrees: Int = 0,
    val cropLeft: Int = 0,
    val cropTop: Int = 0,
    val cropWidth: Int = width,
    val cropHeight: Int = height
)

object QuadMetrics {
    fun estimateAspectRatio(quad: DocumentQuad, imageWidth: Int, imageHeight: Int): Float {
        if (imageWidth <= 0 || imageHeight <= 0) return 0.707f
        val w = imageWidth.toFloat()
        val h = imageHeight.toFloat()
        val top = hypot((quad.topRight.x - quad.topLeft.x) * w, (quad.topRight.y - quad.topLeft.y) * h)
        val bottom = hypot((quad.bottomRight.x - quad.bottomLeft.x) * w, (quad.bottomRight.y - quad.bottomLeft.y) * h)
        val left = hypot((quad.bottomLeft.x - quad.topLeft.x) * w, (quad.bottomLeft.y - quad.topLeft.y) * h)
        val right = hypot((quad.bottomRight.x - quad.topRight.x) * w, (quad.bottomRight.y - quad.topRight.y) * h)
        val avgW = max(1f, (top + bottom) * 0.5f)
        val avgH = max(1f, (left + right) * 0.5f)
        return (avgW / avgH).coerceIn(0.25f, 4.0f)
    }

    fun isReasonableDocument(quad: DocumentQuad, minArea: Float = 0.08f, maxArea: Float = 0.995f): Boolean {
        val area = quad.area()
        if (area < minArea || area > maxArea) return false
        return quad.isReasonablePageShape(minSideLen = 0.12f, minAngleCosLimit = 0.78f)
    }

    fun iouApprox(a: DocumentQuad, b: DocumentQuad): Float {
        val aMinX = a.asList().minOf { it.x }
        val aMaxX = a.asList().maxOf { it.x }
        val aMinY = a.asList().minOf { it.y }
        val aMaxY = a.asList().maxOf { it.y }
        val bMinX = b.asList().minOf { it.x }
        val bMaxX = b.asList().maxOf { it.x }
        val bMinY = b.asList().minOf { it.y }
        val bMaxY = b.asList().maxOf { it.y }
        val ix = max(0f, min(aMaxX, bMaxX) - max(aMinX, bMinX))
        val iy = max(0f, min(aMaxY, bMaxY) - max(aMinY, bMinY))
        val inter = ix * iy
        val union = max(1e-6f, (aMaxX - aMinX) * (aMaxY - aMinY) + (bMaxX - bMinX) * (bMaxY - bMinY) - inter)
        return inter / union
    }
}

object CoordinateMapper {
    fun toImagePixels(quad: DocumentQuad, width: Int, height: Int): FloatArray {
        val w = width.toFloat()
        val h = height.toFloat()
        return floatArrayOf(
            quad.topLeft.x * w, quad.topLeft.y * h,
            quad.topRight.x * w, quad.topRight.y * h,
            quad.bottomRight.x * w, quad.bottomRight.y * h,
            quad.bottomLeft.x * w, quad.bottomLeft.y * h
        )
    }

    fun toFitCenterQuad(
        quad: DocumentQuad,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Float,
        viewHeight: Float
    ): List<Pair<Float, Float>> {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return emptyList()
        }
        val scale = min(viewWidth / imageWidth, viewHeight / imageHeight)
        val drawW = imageWidth * scale
        val drawH = imageHeight * scale
        val offsetX = (viewWidth - drawW) * 0.5f
        val offsetY = (viewHeight - drawH) * 0.5f
        return quad.asList().map { pt -> Pair(offsetX + pt.x * drawW, offsetY + pt.y * drawH) }
    }

    fun fromFitCenterPoint(
        viewX: Float,
        viewY: Float,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Float,
        viewHeight: Float
    ): NormPoint {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return NormPoint(0f, 0f)
        }
        val scale = min(viewWidth / imageWidth, viewHeight / imageHeight)
        val drawW = imageWidth * scale
        val drawH = imageHeight * scale
        val offsetX = (viewWidth - drawW) * 0.5f
        val offsetY = (viewHeight - drawH) * 0.5f
        return NormPoint(
            ((viewX - offsetX) / max(1f, drawW)).coerceIn(0f, 1f),
            ((viewY - offsetY) / max(1f, drawH)).coerceIn(0f, 1f)
        )
    }

    fun rotateQuad(quad: DocumentQuad, degreesCw: Int): DocumentQuad {
        val norm = ((degreesCw % 360) + 360) % 360
        var q = quad
        repeat(norm / 90) {
            q = q.rotate90Clockwise()
        }
        return q
    }
}
