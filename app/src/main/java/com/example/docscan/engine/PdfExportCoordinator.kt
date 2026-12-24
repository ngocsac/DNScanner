package com.example.docscan.engine

import com.example.docscan.model.BatchPage
import com.example.docscan.model.BatchSessionMetadata
import com.example.docscan.model.BatchSessionPhase
import com.example.docscan.model.PdfExportStep
import com.example.docscan.model.RecentPdfItem
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

sealed class PdfExportOutcome {
    data class Success(val item: RecentPdfItem) : PdfExportOutcome()
    data class Failure(val reason: String, val preservedSession: Boolean = true) : PdfExportOutcome()
}

/**
 * Transactional 11-step PDF export coordinator.
 *
 * CRITICAL DATA SAFETY GUARANTEE:
 * - Raw photos, processed photos, thumbnails, and session metadata are NEVER deleted
 *   until ALL of the following succeed:
 *   1. All pages validated.
 *   2. Streaming PDF written to session temp file & closed/synced.
 *   3. Temp PDF verified (header, xref, EOF, page count, PdfRenderer).
 *   4. Official PDF committed to recent_pdfs/.
 *   5. Official PDF re-verified.
 *   6. RecentPdfRepository metadata updated atomically.
 *   7. Session durably marked EXPORTED.
 * - If ANY step fails, ALL source images stay intact and session phase is FAILED_EXPORT.
 */
class PdfExportCoordinator(
    private val sessionRepository: BatchSessionRepository,
    private val recentPdfRepository: RecentPdfRepository,
    private val usePdfRendererCheck: Boolean = true
) {

    fun export(
        session: BatchSessionMetadata,
        requestedTitle: String,
        fitToA4: Boolean = true,
        onStep: (PdfExportStep, Float) -> Unit = { _, _ -> }
    ): PdfExportOutcome {
        val orderedPages = session.pages.sortedBy { it.orderIndex }

        // Step 1: Validate page list and eligible input files
        onStep(PdfExportStep.VALIDATING_PAGES, 0.05f)
        if (orderedPages.isEmpty()) {
            return PdfExportOutcome.Failure("Không có trang nào để xuất PDF.")
        }
        val ineligible = orderedPages.filterNot { it.isReadyForExport }
        if (ineligible.isNotEmpty()) {
            return PdfExportOutcome.Failure(
                "Còn ${ineligible.size} trang chưa sẵn sàng hoặc đang lỗi. Hãy thử lại, xác nhận giữ nguyên hoặc loại bỏ trang lỗi trước khi xuất."
            )
        }

        val inputFiles = orderedPages.mapIndexed { idx, page ->
            val path = when {
                !page.processedPath.isNullOrBlank() && File(page.processedPath).let { it.exists() && it.length() > 0L } ->
                    page.processedPath
                page.userConfirmedRaw && page.rawPath.isNotBlank() && File(page.rawPath).let { it.exists() && it.length() > 0L } ->
                    page.rawPath
                else -> null
            } ?: return PdfExportOutcome.Failure("Thiếu tệp ảnh hợp lệ ở trang ${idx + 1}. Không thể xuất PDF.")
            File(path)
        }

        val safeTitle = PdfNameFormatter.sanitizeTitle(requestedTitle)
        val pdfId = UUID.randomUUID().toString().replace("-", "").take(12)
        val officialFileName = "${safeTitle}_${pdfId.take(4)}.pdf"
        val tempPdf = sessionRepository.createTempExportFile(session.sessionId, "export_${pdfId}")
        val officialPdf = recentPdfRepository.targetPdfFile(officialFileName)
        val officialPart = File(officialPdf.parentFile, "${officialPdf.name}.part")

        // Persist EXPORTING state so crash recovery knows export was in flight
        val exportingSession = session.copy(
            phase = BatchSessionPhase.EXPORTING,
            defaultPdfName = safeTitle,
            lastExportTempPath = tempPdf.absolutePath,
            lastExportFinalPath = officialPdf.absolutePath,
            lastError = null
        )
        sessionRepository.saveSession(exportingSession)

        fun failKeepingSource(message: String): PdfExportOutcome.Failure {
            sessionRepository.saveSession(
                exportingSession.copy(
                    phase = BatchSessionPhase.FAILED_EXPORT,
                    lastError = message
                )
            )
            runCatching { officialPart.delete() }
            return PdfExportOutcome.Failure(message, preservedSession = true)
        }

        // Step 2 & 3: Write PDF via streaming to temp file (closes & fsyncs before continuing)
        onStep(PdfExportStep.WRITING_TEMP_PDF, 0.15f)
        val writtenCount = try {
            FastPdfWriter.writeJpegFiles(
                jpegFiles = inputFiles,
                outputFile = tempPdf,
                fitToA4 = fitToA4,
                onPageProgress = { cur, total ->
                    val frac = 0.15f + (cur.toFloat() / total.coerceAtLeast(1)) * 0.45f
                    onStep(PdfExportStep.WRITING_TEMP_PDF, frac)
                }
            )
        } catch (t: Throwable) {
            return failKeepingSource("Ghi PDF thất bại: ${t.message ?: "Lỗi I/O"}")
        }

        if (writtenCount != orderedPages.size) {
            return failKeepingSource("Số trang đã ghi ($writtenCount) không khớp (${orderedPages.size}).")
        }

        // Step 4, 5 & 6: Verify temp PDF structure and exact page count
        onStep(PdfExportStep.VERIFYING_STRUCTURE, 0.68f)
        val tempCheck = PdfVerificationManager.verify(
            file = tempPdf,
            expectedPageCount = orderedPages.size,
            usePdfRenderer = usePdfRendererCheck
        )
        if (tempCheck is PdfVerificationResult.Invalid) {
            return failKeepingSource("Xác minh PDF tạm thất bại: ${tempCheck.reason}")
        }

        // Step 7: Commit temp PDF to official recent_pdfs/ location via copy+sync+rename
        onStep(PdfExportStep.COMMITTING_FILE, 0.78f)
        try {
            officialPdf.parentFile?.mkdirs()
            streamCopyVerified(tempPdf, officialPart)
            if (officialPdf.exists()) officialPdf.delete()
            if (!officialPart.renameTo(officialPdf)) {
                streamCopyVerified(officialPart, officialPdf)
                officialPart.delete()
            }
        } catch (t: Throwable) {
            return failKeepingSource("Không thể lưu PDF chính thức: ${t.message ?: "Lỗi lưu trữ"}")
        }

        // Step 8: Re-verify official PDF file exists and opens cleanly
        onStep(PdfExportStep.VERIFYING_PAGES, 0.86f)
        val officialCheck = PdfVerificationManager.verify(
            file = officialPdf,
            expectedPageCount = orderedPages.size,
            usePdfRenderer = usePdfRendererCheck
        )
        if (officialCheck is PdfVerificationResult.Invalid) {
            runCatching { officialPdf.delete() }
            return failKeepingSource("Xác minh PDF chính thức thất bại: ${officialCheck.reason}")
        }

        // Persist a lightweight cover thumbnail alongside the PDF so library cards load instantly
        val coverThumbPath = runCatching {
            val firstThumb = orderedPages.firstNotNullOfOrNull { p ->
                p.thumbnailPath?.takeIf { File(it).exists() && File(it).length() > 0L }
            }
            if (firstThumb != null) {
                val destCover = File(recentPdfRepository.storageDir, "cover_${pdfId}.jpg")
                streamCopyVerified(File(firstThumb), destCover)
                destCover.absolutePath
            } else null
        }.getOrNull()

        // Step 9: Update RecentPdfRepository BEFORE deleting any source image!
        onStep(PdfExportStep.UPDATING_LIBRARY, 0.92f)
        val item = RecentPdfItem(
            id = pdfId,
            title = safeTitle,
            filePath = officialPdf.absolutePath,
            pageCount = orderedPages.size,
            fileSizeBytes = officialPdf.length(),
            createdAtMs = System.currentTimeMillis(),
            thumbnailPath = coverThumbPath
        )
        val libraryResult = recentPdfRepository.addOrUpdatePdf(item)
        if (libraryResult.isFailure) {
            return failKeepingSource(
                "Đã tạo PDF nhưng cập nhật thư viện thất bại: ${libraryResult.exceptionOrNull()?.message}. Ảnh gốc vẫn được giữ an toàn."
            )
        }

        // Step 10: Durably mark session EXPORTED before cleanup
        val committed = exportingSession.copy(
            phase = BatchSessionPhase.EXPORTED,
            lastExportFinalPath = officialPdf.absolutePath,
            lastError = null
        )
        sessionRepository.saveSession(committed)

        // Step 11: ONLY NOW clean up raw images, processed images, temp PDF, and session dir
        onStep(PdfExportStep.CLEANING_TEMP, 0.97f)
        runCatching { sessionRepository.clearSession(session.sessionId) }

        onStep(PdfExportStep.DONE, 1.0f)
        return PdfExportOutcome.Success(item)
    }

    private fun streamCopyVerified(src: File, dst: File) {
        if (!src.exists() || src.length() <= 0L) {
            throw IOException("Tệp nguồn rỗng hoặc không tồn tại: ${src.name}")
        }
        val expected = src.length()
        var copied = 0L
        FileInputStream(src).use { ins ->
            FileOutputStream(dst).use { outs ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    outs.write(buf, 0, r)
                    copied += r
                }
                outs.flush()
                runCatching { outs.fd.sync() }
            }
        }
        if (copied != expected || dst.length() != expected) {
            throw IOException("Sao chép tệp không đầy đủ ($copied/$expected bytes).")
        }
    }
}
