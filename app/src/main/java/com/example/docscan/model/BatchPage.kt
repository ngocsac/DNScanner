package com.example.docscan.model

/**
 * Independent lifecycle status for every page inside a Batch Session.
 * Persisted to disk so process death never loses pipeline state.
 */
enum class BatchPageStatus(val labelVi: String) {
    RECEIVING("Đang nhận"),
    QUEUED("Đang chờ"),
    PROCESSING("Đang xử lý"),
    PROCESSED("Sẵn sàng"),
    NEEDS_REVIEW("Cần xem lại"),
    FAILED("Lỗi"),
    EXPORTING("Đang xuất")
}

/**
 * 6 document scan filter modes with fixed-point Q8 unsharp gain & tuned JPEG quality.
 */
enum class ScanFilterMode(
    val labelVi: String,
    val unsharpGainQ8: Int,
    val jpegQuality: Int
) {
    ORIGINAL("Gốc", unsharpGainQ8 = 0, jpegQuality = 85),
    AUTO_CLEAN("Tiêu chuẩn", unsharpGainQ8 = 108, jpegQuality = 82),
    COLOR_MAGIC("Magic Color", unsharpGainQ8 = 164, jpegQuality = 80),
    SHARP_DOC("Siêu nét", unsharpGainQ8 = 236, jpegQuality = 80),
    GRAYSCALE("Thang xám", unsharpGainQ8 = 150, jpegQuality = 80),
    BLACK_WHITE("Đen trắng", unsharpGainQ8 = 180, jpegQuality = 76)
}

data class BatchPage(
    val id: String,
    val orderIndex: Int,
    val rawPath: String,
    val processedPath: String? = null,
    val thumbnailPath: String? = null,
    val status: BatchPageStatus = BatchPageStatus.QUEUED,
    val errorMessage: String? = null,
    val receivedAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val rotationDegrees: Int = 0,
    val filterMode: ScanFilterMode = ScanFilterMode.SHARP_DOC,
    val quad: DocumentQuad? = null,
    val quadAutoDetected: Boolean = false,
    val userConfirmedRaw: Boolean = false,
    val autoFlatten: Boolean = true,
    val forceA4: Boolean = true,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val fileSizeBytes: Long = 0L,
    val sourceUri: String? = null,
    val revision: Int = 1
) {
    val isReadyForExport: Boolean
        get() = (status == BatchPageStatus.PROCESSED && !processedPath.isNullOrBlank()) ||
            (status == BatchPageStatus.NEEDS_REVIEW && userConfirmedRaw && rawPath.isNotBlank())

    val displayPath: String?
        get() = thumbnailPath ?: processedPath ?: rawPath.takeIf { it.isNotBlank() }

    val fullPreviewPath: String?
        get() = processedPath ?: rawPath.takeIf { it.isNotBlank() }
}

enum class BatchSessionPhase {
    ACTIVE,
    EXPORTING,
    EXPORTED,
    FAILED_EXPORT
}

data class BatchSessionMetadata(
    val sessionId: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val phase: BatchSessionPhase = BatchSessionPhase.ACTIVE,
    val defaultPdfName: String = "",
    val lastExportTempPath: String? = null,
    val lastExportFinalPath: String? = null,
    val lastError: String? = null,
    val schemaVersion: Int = 1,
    val pages: List<BatchPage> = emptyList()
)

data class RecentPdfItem(
    val id: String,
    val title: String,
    val filePath: String,
    val pageCount: Int,
    val fileSizeBytes: Long,
    val createdAtMs: Long,
    val thumbnailPath: String? = null
)

data class ScanPreferences(
    val defaultFilter: ScanFilterMode = ScanFilterMode.SHARP_DOC,
    val defaultForceA4: Boolean = true,
    val defaultAutoFlatten: Boolean = true,
    val jpegQuality: Int = 80,
    val maxConcurrency: Int = 2,
    val autoCaptureEnabled: Boolean = false
)

enum class PdfExportStep(val labelVi: String) {
    VALIDATING_PAGES("Kiểm tra danh sách trang…"),
    WRITING_TEMP_PDF("Đang ghi PDF theo luồng…"),
    VERIFYING_STRUCTURE("Đang xác minh cấu trúc PDF…"),
    VERIFYING_PAGES("Đang kiểm tra số trang bằng PdfRenderer…"),
    COMMITTING_FILE("Đang lưu PDF chính thức…"),
    UPDATING_LIBRARY("Đang cập nhật thư viện PDF…"),
    CLEANING_TEMP("Đang dọn ảnh trung gian an toàn…"),
    DONE("Hoàn tất")
}
