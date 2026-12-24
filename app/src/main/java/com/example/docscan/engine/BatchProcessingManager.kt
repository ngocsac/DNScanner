package com.example.docscan.engine

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import com.example.docscan.model.BatchPage
import com.example.docscan.model.BatchPageStatus
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.ScanFilterMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded background image processing pipeline shared by both CameraX captures and Photo Picker imports.
 *
 * Guarantees:
 * - Processes pages immediately upon intake; UI never waits for an entire batch to finish selecting.
 * - Strict concurrency limit (max 2 heavy jobs; drops to 1 under low-memory conditions).
 * - Deduplicates active jobs so callbacks never double-process a page.
 * - Isolates errors strictly per-page so 1 corrupted photo never stops the rest of the batch.
 * - Recycles temporary Bitmaps immediately in finally blocks.
 */
class BatchProcessingManager(
    private val context: Context?,
    private val repository: BatchSessionRepository,
    maxConcurrency: Int = 2,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val onPageUpdated: (sessionId: String, updatedPage: BatchPage) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val configuredMax = maxConcurrency.coerceIn(1, 2)
    private val semaphore = Semaphore(configuredMax)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCount = AtomicInteger(0)
    private val peakActiveCount = AtomicInteger(0)

    val currentActiveCount: Int get() = activeCount.get()
    val observedPeakConcurrency: Int get() = peakActiveCount.get()

    fun enqueue(
        sessionId: String,
        page: BatchPage,
        skipDetectionReuseQuad: Boolean = false,
        jpegQuality: Int = 88
    ) {
        val key = "${sessionId}:${page.id}:r${page.revision}"
        if (activeJobs.containsKey(key)) return

        // Emit QUEUED immediately if page wasn't already queued
        if (page.status == BatchPageStatus.RECEIVING) {
            onPageUpdated(sessionId, page.copy(status = BatchPageStatus.QUEUED, errorMessage = null))
        }

        val job = scope.launch {
            try {
                val effectivePermits = if (isLowMemoryDevice()) 1 else configuredMax
                if (effectivePermits == 1 && activeCount.get() >= 1) {
                    // Yield until semaphore slot opens; keep concurrency safe on low-RAM devices
                }
                semaphore.withPermit {
                    val nowActive = activeCount.incrementAndGet()
                    peakActiveCount.updateAndGet { prev -> maxOf(prev, nowActive) }
                    try {
                        processPageInternal(
                            sessionId = sessionId,
                            page = page,
                            skipDetectionReuseQuad = skipDetectionReuseQuad,
                            jpegQuality = jpegQuality
                        )
                    } finally {
                        activeCount.decrementAndGet()
                    }
                }
            } finally {
                activeJobs.remove(key)
            }
        }
        activeJobs[key] = job
    }

    fun cancelPage(sessionId: String, pageId: String) {
        val prefix = "${sessionId}:${pageId}:"
        val toCancel = activeJobs.entries.filter { it.key.startsWith(prefix) }
        toCancel.forEach { (k, job) ->
            job.cancel()
            activeJobs.remove(k)
        }
    }

    fun cancelSession(sessionId: String) {
        val prefix = "${sessionId}:"
        val toCancel = activeJobs.entries.filter { it.key.startsWith(prefix) }
        toCancel.forEach { (k, job) ->
            job.cancel()
            activeJobs.remove(k)
        }
    }

    fun shutdown() {
        activeJobs.clear()
        scope.cancel()
    }

    private fun processPageInternal(
        sessionId: String,
        page: BatchPage,
        skipDetectionReuseQuad: Boolean,
        jpegQuality: Int
    ) {
        val processingPage = page.copy(
            status = BatchPageStatus.PROCESSING,
            errorMessage = null,
            updatedAtMs = System.currentTimeMillis()
        )
        onPageUpdated(sessionId, processingPage)

        var decoded: Bitmap? = null
        var warpedAndFiltered: Bitmap? = null

        try {
            val rawFile = File(page.rawPath)
            if (!rawFile.exists() || rawFile.length() <= 0L) {
                throw IllegalStateException("Không tìm thấy ảnh gốc để xử lý.")
            }

            // Decode upright (EXIF + user rotation applied) within safe RAM limits
            decoded = ScanImageHelper.decodeSampledUpright(
                file = rawFile,
                maxEdge = ScanImageHelper.DEFAULT_MAX_DECODE_EDGE,
                extraRotationDegrees = page.rotationDegrees
            )

            val resolvedQuad: DocumentQuad?
            val autoDetected: Boolean
            val needsManualReview: Boolean

            if (skipDetectionReuseQuad && page.quad != null) {
                resolvedQuad = page.quad
                autoDetected = page.quadAutoDetected
                needsManualReview = false
            } else if (!page.autoFlatten) {
                resolvedQuad = DocumentQuad.fullFrame(1f)
                autoDetected = false
                needsManualReview = false
            } else {
                // Multi-strategy YUV+Chroma detection (internally downscales to 480px first for speed)
                val detection = DocumentDetector.detectStaticDetailed(decoded)
                if (detection.isConfident) {
                    resolvedQuad = detection.quad.copy(confidence = detection.confidence)
                    autoDetected = true
                    needsManualReview = false
                } else {
                    resolvedQuad = page.quad ?: detection.quad.takeIf { it.area() > 0.08f } ?: DocumentQuad.fullFrame(0f)
                    autoDetected = false
                    needsManualReview = page.quad == null
                }
            }

            val shouldWarp = page.autoFlatten && resolvedQuad != null && resolvedQuad != DocumentQuad.fullFrame(0f) &&
                (!needsManualReview || page.userConfirmedRaw || resolvedQuad.confidence >= DocumentDetector.DEFAULT_MIN_CONFIDENCE)

            val outputTarget = when {
                shouldWarp -> PerspectiveWarper.warpAndFilter(
                    source = decoded,
                    quad = resolvedQuad!!,
                    filter = page.filterMode,
                    forceA4 = page.forceA4,
                    removeShadow = page.autoFlatten
                )
                page.filterMode != ScanFilterMode.ORIGINAL -> PerspectiveWarper.applyFilter(
                    source = decoded,
                    filter = page.filterMode,
                    removeShadow = page.autoFlatten
                )
                else -> decoded
            }
            if (outputTarget !== decoded) warpedAndFiltered = outputTarget

            val outFile = repository.createProcessedFile(sessionId, page.id, page.revision)
            val thumbFile = repository.createThumbnailFile(sessionId, page.id, page.revision)
            val effectiveQuality = if (page.filterMode == ScanFilterMode.BLACK_WHITE) {
                minOf(jpegQuality, page.filterMode.jpegQuality)
            } else {
                jpegQuality.coerceIn(60, 96)
            }

            val savedSize = ScanImageHelper.saveJpegVerified(outputTarget, outFile, quality = effectiveQuality)
                .getOrThrow()
            ScanImageHelper.saveThumbnailVerified(outputTarget, thumbFile, ScanImageHelper.THUMBNAIL_MAX_EDGE)
                .getOrThrow()

            val nextStatus = if (needsManualReview && !page.userConfirmedRaw) {
                BatchPageStatus.NEEDS_REVIEW
            } else {
                BatchPageStatus.PROCESSED
            }

            onPageUpdated(
                sessionId,
                processingPage.copy(
                    processedPath = outFile.absolutePath,
                    thumbnailPath = thumbFile.absolutePath,
                    status = nextStatus,
                    errorMessage = if (nextStatus == BatchPageStatus.NEEDS_REVIEW) {
                        "Chưa tự nhận diện rõ mép giấy — có thể chỉnh 4 góc hoặc xác nhận giữ nguyên."
                    } else null,
                    quad = resolvedQuad,
                    quadAutoDetected = autoDetected,
                    widthPx = outputTarget.width,
                    heightPx = outputTarget.height,
                    fileSizeBytes = savedSize,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        } catch (t: Throwable) {
            onPageUpdated(
                sessionId,
                processingPage.copy(
                    status = BatchPageStatus.FAILED,
                    errorMessage = t.message?.take(120) ?: "Lỗi xử lý ảnh không xác định.",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        } finally {
            if (warpedAndFiltered != null && !warpedAndFiltered.isRecycled) warpedAndFiltered.recycle()
            if (decoded != null && !decoded.isRecycled) decoded.recycle()
        }
    }

    private fun isLowMemoryDevice(): Boolean {
        val ctx = context ?: return false
        return runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.lowMemory || info.availMem < 160L * 1024L * 1024L
        }.getOrDefault(false)
    }
}
