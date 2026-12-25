package com.example.docscan.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class PdfHighlightColor(val label: String, val argb: Long) {
    YELLOW("Vàng", 0xFFFDE047L),
    GREEN("Xanh lá", 0xFF86EFACL),
    BLUE("Xanh dương", 0xFF7DD3FCL),
    PINK("Hồng", 0xFFFDA4AFL)
}

data class PdfStrokePoint(
    val x: Float,
    val y: Float
)

data class PdfHighlightStroke(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(10),
    val pageIndex: Int,
    val colorArgb: Long = PdfHighlightColor.YELLOW.argb,
    val widthNorm: Float = 0.026f,
    val points: List<PdfStrokePoint> = emptyList()
)

/**
 * Non-destructive page descriptor inside the PDF Page Manager / Editor.
 * Enables reorder, rotate, crop, delete, split, and merge before atomic verified PDF commit.
 */
data class PdfPageEdit(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(12),
    val sourcePdfPath: String,
    val sourcePageIndex: Int,
    val sourceLabel: String = "",
    val rotationDegrees: Int = 0,
    val cropQuad: DocumentQuad? = null,
    val hasHighlights: Boolean = false
)

/**
 * Pure-JVM parser for Vietnamese/standard PDF split page range expressions, e.g. "1-3, 5, 7".
 * Returns 0-based page indices preserving the user's requested order (deduplicated).
 */
object PdfPageRangeParser {
    fun parse(expression: String, totalPages: Int): Result<List<Int>> {
        if (totalPages <= 0) {
            return Result.failure(IllegalArgumentException("Tài liệu PDF không có trang hợp lệ."))
        }
        val clean = expression.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("Vui lòng nhập khoảng trang (ví dụ: 1-3, 5)."))
        }
        val result = mutableListOf<Int>()
        val seen = mutableSetOf<Int>()
        val parts = clean.split(',', ';')
        for (rawPart in parts) {
            val part = rawPart.trim()
            if (part.isEmpty()) continue
            if (part.contains('-')) {
                val bounds = part.split('-')
                if (bounds.size != 2) {
                    return Result.failure(IllegalArgumentException("Khoảng trang không hợp lệ: \"$part\"."))
                }
                val start = bounds[0].trim().toIntOrNull()
                val end = bounds[1].trim().toIntOrNull()
                if (start == null || end == null) {
                    return Result.failure(IllegalArgumentException("Số trang không hợp lệ: \"$part\"."))
                }
                if (start < 1 || end < 1 || start > totalPages || end > totalPages) {
                    return Result.failure(
                        IllegalArgumentException("Trang phải nằm trong khoảng 1–$totalPages (lỗi: \"$part\").")
                    )
                }
                val range = if (start <= end) start..end else start downTo end
                for (p in range) {
                    val idx = p - 1
                    if (seen.add(idx)) result += idx
                }
            } else {
                val num = part.toIntOrNull()
                    ?: return Result.failure(IllegalArgumentException("Số trang không hợp lệ: \"$part\"."))
                if (num < 1 || num > totalPages) {
                    return Result.failure(
                        IllegalArgumentException("Trang $num nằm ngoài phạm vi 1–$totalPages.")
                    )
                }
                val idx = num - 1
                if (seen.add(idx)) result += idx
            }
        }
        if (result.isEmpty()) {
            return Result.failure(IllegalArgumentException("Không có trang hợp lệ nào được chọn."))
        }
        return Result.success(result)
    }

    /**
     * Pure-JVM helper to move an item in a list of PDF pages cleanly.
     */
    fun movePage(pages: List<PdfPageEdit>, fromIndex: Int, toIndex: Int): List<PdfPageEdit> {
        if (fromIndex !in pages.indices || toIndex !in pages.indices || fromIndex == toIndex) {
            return pages
        }
        val mutable = pages.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    /**
     * Pure-JVM helper to rotate a specific PDF page by delta degrees (normalized to 0/90/180/270).
     */
    fun rotatePage(pages: List<PdfPageEdit>, pageId: String, deltaDegrees: Int): List<PdfPageEdit> {
        return pages.map { p ->
            if (p.id != pageId) p
            else {
                val nextRot = (((p.rotationDegrees + deltaDegrees) % 360) + 360) % 360
                val rotatedQuad = p.cropQuad?.let { quad ->
                    CoordinateMapper.rotateQuad(quad, deltaDegrees)
                }
                p.copy(rotationDegrees = nextRot, cropQuad = rotatedQuad)
            }
        }
    }
}

object PdfHighlightSerializer {
    fun encode(strokes: List<PdfHighlightStroke>): String {
        val arr = JSONArray()
        for (s in strokes) {
            val obj = JSONObject()
            obj.put("id", s.id)
            obj.put("pageIndex", s.pageIndex)
            obj.put("colorArgb", s.colorArgb)
            obj.put("widthNorm", s.widthNorm.toDouble())
            val pts = JSONArray()
            for (pt in s.points) {
                pts.put(
                    JSONObject()
                        .put("x", pt.x.toDouble())
                        .put("y", pt.y.toDouble())
                )
            }
            obj.put("points", pts)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decode(json: String): List<PdfHighlightStroke> {
        if (json.isBlank()) return emptyList()
        val arr = JSONArray(json)
        val out = mutableListOf<PdfHighlightStroke>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val ptsArr = obj.optJSONArray("points") ?: continue
            val pts = mutableListOf<PdfStrokePoint>()
            for (j in 0 until ptsArr.length()) {
                val ptObj = ptsArr.optJSONObject(j) ?: continue
                pts += PdfStrokePoint(
                    x = ptObj.optDouble("x", 0.0).toFloat().coerceIn(0f, 1f),
                    y = ptObj.optDouble("y", 0.0).toFloat().coerceIn(0f, 1f)
                )
            }
            if (pts.isEmpty()) continue
            out += PdfHighlightStroke(
                id = obj.optString("id", UUID.randomUUID().toString().replace("-", "").take(10)),
                pageIndex = obj.optInt("pageIndex", 0).coerceAtLeast(0),
                colorArgb = obj.optLong("colorArgb", PdfHighlightColor.YELLOW.argb),
                widthNorm = obj.optDouble("widthNorm", 0.026).toFloat().coerceIn(0.008f, 0.09f),
                points = pts
            )
        }
        return out
    }
}
