package com.example.docscan.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.PdfHighlightSerializer
import com.example.docscan.model.PdfHighlightStroke
import com.example.docscan.model.PdfPageEdit
import com.example.docscan.model.RecentPdfItem
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Handles all ad-free PDF Reader & Editor operations safely on Dispatchers.IO:
 * - Importing external PDFs via SAF / ACTION_VIEW / ACTION_SEND URI grants (zero broad storage permissions)
 * - Persistent normalized highlight annotation JSON storage
 * - Atomic save of edited PDFs (crop, rotate, reorder, delete, burned highlights)
 * - Splitting selected pages, custom ranges, or individual pages
 * - Merging multiple PDFs (library + device URIs) page-by-page without holding all Bitmaps in RAM
 *
 * SAFETY:
 * - Never deletes any existing saved PDF unless the user explicitly overwrites/deletes.
 * - Always verifies generated PDFs with PdfVerificationManager before committing to RecentPdfRepository.
 */
class PdfEditManager(private val context: Context) {

    private val highlightsDir = File(context.filesDir, "pdf_highlights").apply { mkdirs() }
    private val workRootDir = File(context.filesDir, "pdf_edit_work").apply { mkdirs() }

    private fun highlightFile(pdfId: String): File = File(highlightsDir, "${pdfId}.json")

    fun createWorkTempFile(prefix: String, ext: String): File {
        workRootDir.mkdirs()
        return File(workRootDir, "${prefix}_${UUID.randomUUID().toString().take(8)}.$ext")
    }

    fun loadHighlights(pdfId: String): List<PdfHighlightStroke> = runCatching {
        val f = highlightFile(pdfId)
        if (!f.exists() || f.length() <= 0L) return emptyList()
        PdfHighlightSerializer.decode(f.readText(StandardCharsets.UTF_8))
    }.getOrDefault(emptyList())

    fun saveHighlights(pdfId: String, strokes: List<PdfHighlightStroke>): Result<Unit> = runCatching {
        highlightsDir.mkdirs()
        val target = highlightFile(pdfId)
        if (strokes.isEmpty()) {
            if (target.exists()) target.delete()
            return@runCatching
        }
        val tmp = File(highlightsDir, "${pdfId}.json.tmp")
        val json = PdfHighlightSerializer.encode(strokes)
        FileOutputStream(tmp).use { out ->
            out.write(json.toByteArray(StandardCharsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun deleteHighlights(pdfId: String) {
        runCatching { highlightFile(pdfId).delete() }
    }

    fun readPageCount(pdfPath: String): Int {
        val file = File(pdfPath)
        if (!file.exists() || file.length() <= 0L) return 0
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { it.pageCount }
            }
        }.getOrDefault(0)
    }

    fun importExternalPdf(
        uri: Uri,
        recentPdfRepo: RecentPdfRepository
    ): Result<RecentPdfItem> = runCatching {
        val rawName = queryDisplayName(uri) ?: "Tai_lieu_PDF"
        val baseTitle = PdfNameFormatter.sanitizeTitle(rawName.removeSuffix(".pdf").removeSuffix(".PDF"))
        val pdfId = UUID.randomUUID().toString().replace("-", "").take(12)
        val destFile = recentPdfRepo.targetPdfFile("${baseTitle}_${pdfId.take(4)}.pdf")

        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Không thể đọc tệp PDF đã chọn.")
        input.use { ins ->
            FileOutputStream(destFile).use { out ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = ins.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
                if (total < 128L) {
                    throw IllegalStateException("Tệp PDF rỗng hoặc quá nhỏ.")
                }
                out.flush()
                runCatching { out.fd.sync() }
            }
        }

        // Verify valid PDF header and readable pages via PdfRenderer
        val headerOk = runCatching {
            destFile.inputStream().use { ins ->
                val hdr = ByteArray(5)
                ins.read(hdr) == 5 && String(hdr, StandardCharsets.US_ASCII) == "%PDF-"
            }
        }.getOrDefault(false)
        if (!headerOk) {
            runCatching { destFile.delete() }
            throw IllegalArgumentException("Tệp đã chọn không phải định dạng PDF hợp lệ.")
        }

        val pageCount = readPageCount(destFile.absolutePath)
        if (pageCount <= 0) {
            runCatching { destFile.delete() }
            throw IllegalStateException("Không thể đọc trang nào từ tệp PDF (tệp có thể bị hỏng hoặc khóa mật khẩu).")
        }

        val thumbFile = recentPdfRepo.targetPdfFile("thumb_${pdfId}.jpg")
        val thumbSaved = runCatching {
            renderSinglePageToFile(destFile.absolutePath, 0, thumbFile, maxLongEdge = 360, quality = 78)
        }.isSuccess

        val item = RecentPdfItem(
            id = pdfId,
            title = baseTitle,
            filePath = destFile.absolutePath,
            pageCount = pageCount,
            fileSizeBytes = destFile.length(),
            createdAtMs = System.currentTimeMillis(),
            thumbnailPath = if (thumbSaved && thumbFile.exists()) thumbFile.absolutePath else null
        )
        recentPdfRepo.addOrUpdatePdf(item).getOrThrow()
    }

    fun renderSinglePageToFile(
        pdfPath: String,
        pageIndex: Int,
        outputFile: File,
        maxLongEdge: Int = 1600,
        quality: Int = 90
    ): File {
        val file = File(pdfPath)
        if (!file.exists()) throw IllegalStateException("Không tìm thấy tệp PDF nguồn.")
        var bitmap: Bitmap? = null
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex !in 0 until renderer.pageCount) {
                        throw IndexOutOfBoundsException("Trang ${pageIndex + 1} không tồn tại.")
                    }
                    renderer.openPage(pageIndex).use { page ->
                        val srcW = page.width.coerceAtLeast(1)
                        val srcH = page.height.coerceAtLeast(1)
                        val scale = maxLongEdge.toFloat() / maxOf(srcW, srcH).toFloat()
                        val targetW = (srcW * scale).toInt().coerceIn(64, 2200)
                        val targetH = (srcH * scale).toInt().coerceIn(64, 2200)
                        bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(android.graphics.Color.WHITE)
                        }
                        page.render(bitmap!!, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
            outputFile.parentFile?.mkdirs()
            ScanImageHelper.saveJpegVerified(bitmap!!, outputFile, quality = quality).getOrThrow()
            return outputFile
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Builds a verified PDF from edited page descriptors + optional highlight strokes burned directly onto pages.
     * Processes one page at a time to keep RAM usage strictly bounded.
     */
    fun buildEditedPdf(
        pages: List<PdfPageEdit>,
        highlightsBySourcePath: Map<String, List<PdfHighlightStroke>>,
        outputTitle: String,
        recentPdfRepo: RecentPdfRepository,
        overwriteItem: RecentPdfItem? = null,
        onProgress: ((current: Int, total: Int) -> Unit)? = null
    ): Result<RecentPdfItem> = runCatching {
        if (pages.isEmpty()) {
            throw IllegalArgumentException("Không thể lưu PDF trống (cần ít nhất 1 trang).")
        }
        val jobDir = File(workRootDir, "job_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        val tempJpegs = mutableListOf<File>()
        val openFds = mutableMapOf<String, ParcelFileDescriptor>()
        val openRenderers = mutableMapOf<String, PdfRenderer>()
        val tempPdf = File(jobDir, "out.pdf")

        try {
            pages.forEachIndexed { idx, edit ->
                val srcFile = File(edit.sourcePdfPath)
                if (!srcFile.exists()) {
                    throw IllegalStateException("Thiếu tệp PDF nguồn cho trang ${idx + 1}.")
                }
                val renderer = openRenderers.getOrPut(edit.sourcePdfPath) {
                    val fd = ParcelFileDescriptor.open(srcFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    openFds[edit.sourcePdfPath] = fd
                    PdfRenderer(fd)
                }
                if (edit.sourcePageIndex !in 0 until renderer.pageCount) {
                    throw IndexOutOfBoundsException("Trang nguồn ${edit.sourcePageIndex + 1} không tồn tại.")
                }

                var baseBmp: Bitmap? = null
                var rotatedBmp: Bitmap? = null
                var finalBmp: Bitmap? = null
                try {
                    baseBmp = renderer.openPage(edit.sourcePageIndex).use { page ->
                        val srcW = page.width.coerceAtLeast(1)
                        val srcH = page.height.coerceAtLeast(1)
                        val scale = 1550f / maxOf(srcW, srcH).toFloat()
                        val w = (srcW * scale).toInt().coerceIn(120, 2000)
                        val h = (srcH * scale).toInt().coerceIn(120, 2000)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }

                    // Burn highlight strokes belonging to this source page BEFORE rotation/crop
                    val pageStrokes = highlightsBySourcePath[edit.sourcePdfPath]
                        ?.filter { it.pageIndex == edit.sourcePageIndex }
                        .orEmpty()
                    if (pageStrokes.isNotEmpty()) {
                        drawHighlightsOnBitmap(baseBmp, pageStrokes)
                    }

                    // Apply rotation if needed
                    val normRot = ((edit.rotationDegrees % 360) + 360) % 360
                    rotatedBmp = if (normRot != 0) {
                        val m = Matrix().apply { postRotate(normRot.toFloat()) }
                        Bitmap.createBitmap(baseBmp, 0, 0, baseBmp.width, baseBmp.height, m, true)
                    } else {
                        baseBmp
                    }

                    // Apply perspective crop quad if user cropped this page
                    val quad = edit.cropQuad
                    finalBmp = if (quad != null && quad.area() in 0.02f..0.992f) {
                        PerspectiveWarper.warp(rotatedBmp, quad.orderedAndClamped(), forceA4 = false, maxLongEdge = 1550)
                    } else {
                        rotatedBmp
                    }

                    val pageJpg = File(jobDir, "p_${idx.toString().padStart(4, '0')}.jpg")
                    ScanImageHelper.saveJpegVerified(finalBmp, pageJpg, quality = 88).getOrThrow()
                    tempJpegs += pageJpg
                    onProgress?.invoke(idx + 1, pages.size)
                } finally {
                    if (finalBmp != null && finalBmp !== rotatedBmp && finalBmp !== baseBmp && !finalBmp.isRecycled) {
                        finalBmp.recycle()
                    }
                    if (rotatedBmp != null && rotatedBmp !== baseBmp && !rotatedBmp.isRecycled) {
                        rotatedBmp.recycle()
                    }
                    if (baseBmp != null && !baseBmp.isRecycled) {
                        baseBmp.recycle()
                    }
                }
            }

            // Close all source renderers before potentially replacing the original file
            openRenderers.values.forEach { runCatching { it.close() } }
            openFds.values.forEach { runCatching { it.close() } }
            openRenderers.clear()
            openFds.clear()

            FastPdfWriter.writeJpegFiles(tempJpegs, tempPdf, fitToA4 = false)
            val check = PdfVerificationManager.verify(tempPdf, expectedPageCount = pages.size, usePdfRenderer = true)
            if (check is PdfVerificationResult.Invalid) {
                throw IllegalStateException(check.reason)
            }

            val safeTitle = PdfNameFormatter.sanitizeTitle(outputTitle)
            val targetId = overwriteItem?.id ?: UUID.randomUUID().toString().replace("-", "").take(12)
            val officialFile = overwriteItem?.filePath?.let { File(it) }
                ?: recentPdfRepo.targetPdfFile("${safeTitle}_${targetId.take(4)}.pdf")

            // Safe atomic replace via temp sibling file
            val stagedOfficial = File(officialFile.parentFile, "${officialFile.name}.new")
            tempPdf.copyTo(stagedOfficial, overwrite = true)
            val stagedCheck = PdfVerificationManager.verify(
                stagedOfficial,
                expectedPageCount = pages.size,
                usePdfRenderer = true
            )
            if (stagedCheck is PdfVerificationResult.Invalid) {
                runCatching { stagedOfficial.delete() }
                throw IllegalStateException(stagedCheck.reason)
            }
            if (officialFile.exists()) officialFile.delete()
            if (!stagedOfficial.renameTo(officialFile)) {
                stagedOfficial.copyTo(officialFile, overwrite = true)
                stagedOfficial.delete()
            }

            val thumbFile = recentPdfRepo.targetPdfFile("thumb_${targetId}.jpg")
            val thumbOk = runCatching {
                renderSinglePageToFile(officialFile.absolutePath, 0, thumbFile, maxLongEdge = 360, quality = 78)
            }.isSuccess

            val updatedItem = RecentPdfItem(
                id = targetId,
                title = safeTitle,
                filePath = officialFile.absolutePath,
                pageCount = pages.size,
                fileSizeBytes = officialFile.length(),
                createdAtMs = overwriteItem?.createdAtMs ?: System.currentTimeMillis(),
                thumbnailPath = if (thumbOk && thumbFile.exists()) thumbFile.absolutePath else overwriteItem?.thumbnailPath
            )
            recentPdfRepo.addOrUpdatePdf(updatedItem).getOrThrow()
            updatedItem
        } finally {
            openRenderers.values.forEach { runCatching { it.close() } }
            openFds.values.forEach { runCatching { it.close() } }
            runCatching { jobDir.deleteRecursively() }
        }
    }

    /**
     * Splits every page of a PDF into its own verified single-page PDF inside RecentPdfRepository.
     */
    fun splitEveryPage(
        sourceItem: RecentPdfItem,
        totalPages: Int,
        highlights: List<PdfHighlightStroke>,
        recentPdfRepo: RecentPdfRepository,
        onProgress: ((current: Int, total: Int) -> Unit)? = null
    ): Result<List<RecentPdfItem>> = runCatching {
        if (totalPages <= 0) throw IllegalArgumentException("PDF không có trang để tách.")
        val created = mutableListOf<RecentPdfItem>()
        val hlMap = if (highlights.isNotEmpty()) mapOf(sourceItem.filePath to highlights) else emptyMap()
        for (i in 0 until totalPages) {
            val edit = PdfPageEdit(
                sourcePdfPath = sourceItem.filePath,
                sourcePageIndex = i,
                sourceLabel = sourceItem.title
            )
            val partTitle = "${sourceItem.title}_Trang_${i + 1}"
            val item = buildEditedPdf(
                pages = listOf(edit),
                highlightsBySourcePath = hlMap,
                outputTitle = partTitle,
                recentPdfRepo = recentPdfRepo,
                overwriteItem = null
            ).getOrThrow()
            created += item
            onProgress?.invoke(i + 1, totalPages)
        }
        created
    }

    /**
     * Merges multiple PDF items (already stored locally) into one new verified PDF.
     */
    fun mergePdfs(
        sources: List<RecentPdfItem>,
        outputTitle: String,
        recentPdfRepo: RecentPdfRepository,
        onProgress: ((current: Int, total: Int) -> Unit)? = null
    ): Result<RecentPdfItem> = runCatching {
        if (sources.size < 2) {
            throw IllegalArgumentException("Cần chọn ít nhất 2 tệp PDF để ghép.")
        }
        val allPages = mutableListOf<PdfPageEdit>()
        for (src in sources) {
            val count = readPageCount(src.filePath)
            if (count <= 0) throw IllegalStateException("Không thể đọc trang từ \"${src.title}\".")
            for (i in 0 until count) {
                allPages += PdfPageEdit(
                    sourcePdfPath = src.filePath,
                    sourcePageIndex = i,
                    sourceLabel = src.title
                )
            }
        }
        buildEditedPdf(
            pages = allPages,
            highlightsBySourcePath = emptyMap(),
            outputTitle = outputTitle,
            recentPdfRepo = recentPdfRepo,
            overwriteItem = null,
            onProgress = onProgress
        ).getOrThrow()
    }

    private fun drawHighlightsOnBitmap(bitmap: Bitmap, strokes: List<PdfHighlightStroke>) {
        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val baseDim = minOf(w, h)
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                strokeWidth = (stroke.widthNorm * baseDim).coerceAtLeast(8f)
                color = (stroke.colorArgb and 0x00FFFFFFL or 0xA8000000L).toInt()
                xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            }
            if (stroke.points.size == 1) {
                val p = stroke.points.first()
                canvas.drawPoint(p.x * w, p.y * h, paint)
            } else {
                val path = Path()
                path.moveTo(stroke.points[0].x * w, stroke.points[0].y * h)
                for (i in 1 until stroke.points.size) {
                    val prev = stroke.points[i - 1]
                    val cur = stroke.points[i]
                    val midX = (prev.x + cur.x) * 0.5f * w
                    val midY = (prev.y + cur.y) * 0.5f * h
                    path.quadTo(prev.x * w, prev.y * h, midX, midY)
                }
                val last = stroke.points.last()
                path.lineTo(last.x * w, last.y * h)
                canvas.drawPath(path, paint)
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            if (uri.scheme == "content") {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } else {
                uri.lastPathSegment
            }
        }.getOrNull()
    }
}
