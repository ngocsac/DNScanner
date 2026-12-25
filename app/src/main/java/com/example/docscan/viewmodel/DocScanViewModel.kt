package com.example.docscan.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.docscan.engine.BatchProcessingManager
import com.example.docscan.engine.BatchSessionRepository
import com.example.docscan.engine.DocumentDetector
import com.example.docscan.engine.FastPdfWriter
import com.example.docscan.engine.IdCardComposer
import com.example.docscan.engine.IdCardFilterMode
import com.example.docscan.engine.IdCardLayoutConfig
import com.example.docscan.engine.PdfEditManager
import com.example.docscan.engine.PdfExportCoordinator
import com.example.docscan.engine.PdfExportOutcome
import com.example.docscan.engine.PdfNameFormatter
import com.example.docscan.engine.PdfVerificationManager
import com.example.docscan.engine.PdfVerificationResult
import com.example.docscan.engine.PerspectiveWarper
import com.example.docscan.engine.RecentPdfRepository
import com.example.docscan.engine.ScanImageHelper
import com.example.docscan.engine.ScanPreferencesRepository
import com.example.docscan.model.BatchPage
import com.example.docscan.model.BatchPageStatus
import com.example.docscan.model.BatchSessionMetadata
import com.example.docscan.model.BatchSessionPhase
import com.example.docscan.model.CoordinateMapper
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.PdfExportStep
import com.example.docscan.model.PdfHighlightStroke
import com.example.docscan.model.PdfPageEdit
import com.example.docscan.model.PdfPageRangeParser
import com.example.docscan.model.RecentPdfItem
import com.example.docscan.model.ScanFilterMode
import com.example.docscan.model.ScanPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed class DocScanScreen {
    data object Home : DocScanScreen()
    data object Camera : DocScanScreen()
    data object BatchStudio : DocScanScreen()
    data class CropAdjust(val pageId: String) : DocScanScreen()
    data class PdfReader(val item: RecentPdfItem) : DocScanScreen()
    data class PdfPageManager(val item: RecentPdfItem) : DocScanScreen()
    data class PdfPageCrop(val item: RecentPdfItem, val pageEditId: String, val tempImagePath: String) : DocScanScreen()
    data object IdCardA4 : DocScanScreen()
    data class IdCardCrop(val front: Boolean) : DocScanScreen()
}

data class IdCardSlotState(
    val sourceUri: Uri? = null,
    val rawPath: String? = null,
    val processedPath: String? = null,
    val quad: DocumentQuad? = null,
    val quadAutoDetected: Boolean = false,
    val rotationDegrees: Int = 0,
    val removeShadow: Boolean = true,
    val isProcessing: Boolean = false,
    val revision: Int = 0,
    val error: String? = null
) {
    val hasImage: Boolean get() = !rawPath.isNullOrBlank() || sourceUri != null
    val displayPath: String? get() = processedPath?.takeIf { it.isNotBlank() } ?: rawPath?.takeIf { it.isNotBlank() }
}

data class ExportUiState(
    val isExporting: Boolean = false,
    val step: PdfExportStep = PdfExportStep.VALIDATING_PAGES,
    val progress: Float = 0f,
    val error: String? = null
)

data class DocScanUiState(
    val screen: DocScanScreen = DocScanScreen.Home,
    val backStack: List<DocScanScreen> = emptyList(),
    val activeSession: BatchSessionMetadata? = null,
    val recoverableSession: BatchSessionMetadata? = null,
    val recentPdfs: List<RecentPdfItem> = emptyList(),
    val searchQuery: String = "",
    val preferences: ScanPreferences = ScanPreferences(),
    val exportState: ExportUiState = ExportUiState(),
    val selectedPageIds: Set<String> = emptySet(),
    val isMultiSelectMode: Boolean = false,
    val lastDeletedPages: List<BatchPage> = emptyList(),
    val toastMessage: String? = null,
    val showSettings: Boolean = false,
    val idCardFront: IdCardSlotState = IdCardSlotState(),
    val idCardBack: IdCardSlotState = IdCardSlotState(),
    val idCardLayout: IdCardLayoutConfig = IdCardLayoutConfig(),
    val isComposingIdCard: Boolean = false,
    val pdfHighlights: Map<String, List<PdfHighlightStroke>> = emptyMap(),
    val pdfEditPages: List<PdfPageEdit> = emptyList(),
    val pdfEditDirty: Boolean = false,
    val isPdfBusy: Boolean = false,
    val pdfBusyMessage: String? = null,
    val pdfBusyProgress: Float = 0f
)

class DocScanViewModel(application: Application) : AndroidViewModel(application) {

    private val sessionRepo = BatchSessionRepository(application)
    private val recentPdfRepo = RecentPdfRepository(application)
    private val pdfEditManager = PdfEditManager(application)
    private val prefsRepo = ScanPreferencesRepository(File(application.filesDir, "scan_prefs.json"))
    private val exportCoordinator = PdfExportCoordinator(sessionRepo, recentPdfRepo, usePdfRendererCheck = true)

    private val _uiState = MutableStateFlow(DocScanUiState(preferences = prefsRepo.load()))
    val uiState: StateFlow<DocScanUiState> = _uiState.asStateFlow()

    private val sessionLock = Any()

    private val processingManager = BatchProcessingManager(
        context = application,
        repository = sessionRepo,
        maxConcurrency = _uiState.value.preferences.maxConcurrency,
        dispatcher = Dispatchers.Default,
        onPageUpdated = { sessionId, updatedPage ->
            applyPageUpdate(sessionId, updatedPage)
        }
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // Only prune sessions already durably marked EXPORTED from previous runs.
            sessionRepo.pruneExportedSessions()
            val pdfs = recentPdfRepo.listPdfs()
            val recoverable = sessionRepo.recoverLatestSession()
                ?.takeIf { it.pages.isNotEmpty() }
            _uiState.update { state ->
                state.copy(
                    recentPdfs = pdfs,
                    recoverableSession = recoverable
                )
            }
        }
    }

    fun navigateTo(target: DocScanScreen, clearBackStack: Boolean = false) {
        _uiState.update { state ->
            val nextStack = if (clearBackStack) {
                emptyList()
            } else if (state.screen != target) {
                state.backStack + state.screen
            } else {
                state.backStack
            }
            state.copy(
                screen = target,
                backStack = nextStack,
                isMultiSelectMode = if (target != DocScanScreen.BatchStudio) false else state.isMultiSelectMode,
                selectedPageIds = if (target != DocScanScreen.BatchStudio) emptySet() else state.selectedPageIds
            )
        }
    }

    fun navigateBack(): Boolean {
        val state = _uiState.value
        if (state.isMultiSelectMode && state.screen == DocScanScreen.BatchStudio) {
            _uiState.update { it.copy(isMultiSelectMode = false, selectedPageIds = emptySet()) }
            return true
        }
        if (state.backStack.isEmpty()) {
            if (state.screen != DocScanScreen.Home) {
                _uiState.update { it.copy(screen = DocScanScreen.Home) }
                return true
            }
            return false
        }
        val prev = state.backStack.last()
        _uiState.update {
            it.copy(
                screen = prev,
                backStack = it.backStack.dropLast(1)
            )
        }
        return true
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleSettings(show: Boolean) {
        _uiState.update { it.copy(showSettings = show) }
    }

    fun updatePreferences(updated: ScanPreferences) {
        prefsRepo.save(updated)
        _uiState.update { it.copy(preferences = updated) }
    }

    fun toggleDefaultForceA4(applyToSession: Boolean = true) {
        val next = !_uiState.value.preferences.defaultForceA4
        val updatedPrefs = _uiState.value.preferences.copy(defaultForceA4 = next)
        updatePreferences(updatedPrefs)
        if (!applyToSession) return
        val session = _uiState.value.activeSession ?: return
        val targets = if (_uiState.value.selectedPageIds.isNotEmpty()) {
            session.pages.filter { it.id in _uiState.value.selectedPageIds }
        } else {
            session.pages
        }
        targets.forEach { page ->
            val updatedPage = page.copy(
                forceA4 = next,
                status = BatchPageStatus.QUEUED,
                revision = page.revision + 1,
                updatedAtMs = System.currentTimeMillis()
            )
            addOrReplacePage(session.sessionId, updatedPage)
            processingManager.enqueue(
                sessionId = session.sessionId,
                page = updatedPage,
                skipDetectionReuseQuad = page.quad != null,
                jpegQuality = updatedPrefs.jpegQuality
            )
        }
    }

    fun toggleDefaultAutoFlatten(applyToSession: Boolean = true) {
        val next = !_uiState.value.preferences.defaultAutoFlatten
        val updatedPrefs = _uiState.value.preferences.copy(defaultAutoFlatten = next)
        updatePreferences(updatedPrefs)
        if (!applyToSession) return
        val session = _uiState.value.activeSession ?: return
        val targets = if (_uiState.value.selectedPageIds.isNotEmpty()) {
            session.pages.filter { it.id in _uiState.value.selectedPageIds }
        } else {
            session.pages
        }
        targets.forEach { page ->
            val updatedPage = page.copy(
                autoFlatten = next,
                status = BatchPageStatus.QUEUED,
                revision = page.revision + 1,
                updatedAtMs = System.currentTimeMillis()
            )
            addOrReplacePage(session.sessionId, updatedPage)
            processingManager.enqueue(
                sessionId = session.sessionId,
                page = updatedPage,
                skipDetectionReuseQuad = next && page.quad != null && page.quad != DocumentQuad.fullFrame(1f),
                jpegQuality = updatedPrefs.jpegQuality
            )
        }
    }

    fun cycleDefaultFilter(): ScanFilterMode {
        val entries = ScanFilterMode.entries
        val cur = _uiState.value.preferences.defaultFilter
        val next = entries[(entries.indexOf(cur) + 1) % entries.size]
        updatePreferences(_uiState.value.preferences.copy(defaultFilter = next, jpegQuality = next.jpegQuality))
        return next
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun clearExportError() {
        _uiState.update { it.copy(exportState = it.exportState.copy(error = null)) }
    }

    fun resumeRecoverableSession() {
        val session = _uiState.value.recoverableSession ?: return
        _uiState.update {
            it.copy(
                activeSession = session,
                recoverableSession = null,
                screen = DocScanScreen.BatchStudio,
                backStack = listOf(DocScanScreen.Home)
            )
        }
        // Resume any pages left queued after process death without re-processing completed pages.
        val quality = _uiState.value.preferences.jpegQuality
        session.pages
            .filter { it.status == BatchPageStatus.QUEUED }
            .forEach { page ->
                processingManager.enqueue(
                    sessionId = session.sessionId,
                    page = page,
                    skipDetectionReuseQuad = page.quad != null,
                    jpegQuality = quality
                )
            }
    }

    fun discardRecoverableSession() {
        val session = _uiState.value.recoverableSession ?: return
        processingManager.cancelSession(session.sessionId)
        viewModelScope.launch(Dispatchers.IO) {
            sessionRepo.clearSession(session.sessionId)
        }
        _uiState.update {
            it.copy(
                recoverableSession = null,
                toastMessage = "Đã hủy phiên quét chưa hoàn tất."
            )
        }
    }

    fun cancelActiveSession() {
        val session = _uiState.value.activeSession ?: return
        processingManager.cancelSession(session.sessionId)
        viewModelScope.launch(Dispatchers.IO) {
            sessionRepo.clearSession(session.sessionId)
        }
        _uiState.update {
            it.copy(
                activeSession = null,
                selectedPageIds = emptySet(),
                isMultiSelectMode = false,
                lastDeletedPages = emptyList(),
                screen = DocScanScreen.Home,
                backStack = emptyList(),
                toastMessage = "Đã hủy phiên quét."
            )
        }
    }

    fun ensureActiveSession(): BatchSessionMetadata = synchronized(sessionLock) {
        val existing = _uiState.value.activeSession
        if (existing != null && existing.phase != BatchSessionPhase.EXPORTED) {
            return existing
        }
        val created = sessionRepo.createNewSession(defaultPdfName = PdfNameFormatter.generateDefaultName())
        _uiState.update { it.copy(activeSession = created, recoverableSession = null) }
        created
    }

    /**
     * Imports multiple images from Android Photo Picker.
     * Each photo is immediately copied into persistent filesDir storage and queued for background processing
     * BEFORE the rest of the batch finishes copying.
     */
    fun importBatchPhotos(uris: List<Uri>, openBatchStudio: Boolean = true) {
        if (uris.isEmpty()) return
        val session = ensureActiveSession()
        val prefs = _uiState.value.preferences
        if (openBatchStudio) {
            navigateTo(DocScanScreen.BatchStudio)
        }

        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            var okCount = 0
            var failCount = 0
            for (uri in uris) {
                val pageId = UUID.randomUUID().toString().replace("-", "").take(10)
                val rawFile = sessionRepo.createRawFile(session.sessionId, pageId)
                val nextIndex = synchronized(sessionLock) {
                    (_uiState.value.activeSession?.pages?.maxOfOrNull { it.orderIndex } ?: -1) + 1
                }

                // Step 1: Register RECEIVING immediately so page order matches selection order.
                val placeholder = BatchPage(
                    id = pageId,
                    orderIndex = nextIndex,
                    rawPath = rawFile.absolutePath,
                    status = BatchPageStatus.RECEIVING,
                    filterMode = prefs.defaultFilter,
                    autoFlatten = prefs.defaultAutoFlatten,
                    forceA4 = prefs.defaultForceA4,
                    sourceUri = uri.toString()
                )
                addOrReplacePage(session.sessionId, placeholder)

                // Step 2: Copy URI stream into persistent internal storage with verification.
                val copyResult = ScanImageHelper.copyUriToFile(app, uri, rawFile)
                if (copyResult.isSuccess) {
                    val queued = placeholder.copy(
                        status = BatchPageStatus.QUEUED,
                        fileSizeBytes = copyResult.getOrDefault(0L),
                        updatedAtMs = System.currentTimeMillis()
                    )
                    addOrReplacePage(session.sessionId, queued)
                    processingManager.enqueue(
                        sessionId = session.sessionId,
                        page = queued,
                        skipDetectionReuseQuad = false,
                        jpegQuality = prefs.jpegQuality
                    )
                    okCount++
                } else {
                    val reason = copyResult.exceptionOrNull()?.message ?: "Không đọc được ảnh từ URI."
                    addOrReplacePage(
                        session.sessionId,
                        placeholder.copy(
                            status = BatchPageStatus.FAILED,
                            errorMessage = reason,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    failCount++
                }
            }
            if (failCount > 0) {
                _uiState.update {
                    it.copy(toastMessage = "Đã nhận $okCount ảnh, $failCount ảnh lỗi (có thể thử lại hoặc xóa).")
                }
            }
        }
    }

    /**
     * Intakes a JPEG captured by CameraX directly into the unified persistent background pipeline.
     */
    fun intakeCameraCaptureFile(capturedFile: File) {
        val session = ensureActiveSession()
        val prefs = _uiState.value.preferences
        viewModelScope.launch(Dispatchers.IO) {
            val pageId = UUID.randomUUID().toString().replace("-", "").take(10)
            val rawFile = sessionRepo.createRawFile(session.sessionId, pageId)
            val nextIndex = synchronized(sessionLock) {
                (_uiState.value.activeSession?.pages?.maxOfOrNull { it.orderIndex } ?: -1) + 1
            }
            val copyResult = runCatching {
                if (!capturedFile.exists() || capturedFile.length() <= 0L) {
                    throw IllegalStateException("Ảnh chụp bị rỗng.")
                }
                capturedFile.copyTo(rawFile, overwrite = true)
                if (!ScanImageHelper.isValidJpegFile(rawFile)) {
                    throw IllegalStateException("Tệp JPEG chụp không hợp lệ.")
                }
                capturedFile.delete()
                rawFile.length()
            }
            if (copyResult.isSuccess) {
                val page = BatchPage(
                    id = pageId,
                    orderIndex = nextIndex,
                    rawPath = rawFile.absolutePath,
                    status = BatchPageStatus.QUEUED,
                    filterMode = prefs.defaultFilter,
                    autoFlatten = prefs.defaultAutoFlatten,
                    forceA4 = prefs.defaultForceA4,
                    fileSizeBytes = copyResult.getOrDefault(0L)
                )
                addOrReplacePage(session.sessionId, page)
                processingManager.enqueue(
                    sessionId = session.sessionId,
                    page = page,
                    skipDetectionReuseQuad = false,
                    jpegQuality = prefs.jpegQuality
                )
            } else {
                _uiState.update {
                    it.copy(toastMessage = "Lỗi lưu ảnh chụp: ${copyResult.exceptionOrNull()?.message}")
                }
            }
        }
    }

    fun retryPage(pageId: String) {
        val session = _uiState.value.activeSession ?: return
        val page = session.pages.firstOrNull { it.id == pageId } ?: return
        if (!File(page.rawPath).exists()) {
            val sourceUriStr = page.sourceUri
            if (!sourceUriStr.isNullOrBlank()) {
                viewModelScope.launch(Dispatchers.IO) {
                    val uri = Uri.parse(sourceUriStr)
                    val res = ScanImageHelper.copyUriToFile(getApplication(), uri, File(page.rawPath))
                    if (res.isSuccess) {
                        val next = page.copy(
                            status = BatchPageStatus.QUEUED,
                            errorMessage = null,
                            revision = page.revision + 1,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        addOrReplacePage(session.sessionId, next)
                        processingManager.enqueue(session.sessionId, next, jpegQuality = _uiState.value.preferences.jpegQuality)
                    } else {
                        addOrReplacePage(
                            session.sessionId,
                            page.copy(
                                status = BatchPageStatus.FAILED,
                                errorMessage = "Ảnh gốc không còn truy cập được. Hãy xóa và chọn lại."
                            )
                        )
                    }
                }
            } else {
                applyPageUpdate(
                    session.sessionId,
                    page.copy(
                        status = BatchPageStatus.FAILED,
                        errorMessage = "Ảnh gốc không còn trên thiết bị."
                    )
                )
            }
            return
        }
        val queued = page.copy(
            status = BatchPageStatus.QUEUED,
            errorMessage = null,
            revision = page.revision + 1,
            updatedAtMs = System.currentTimeMillis()
        )
        addOrReplacePage(session.sessionId, queued)
        processingManager.enqueue(
            sessionId = session.sessionId,
            page = queued,
            skipDetectionReuseQuad = false,
            jpegQuality = _uiState.value.preferences.jpegQuality
        )
    }

    fun retryAllFailed() {
        val session = _uiState.value.activeSession ?: return
        session.pages
            .filter { it.status == BatchPageStatus.FAILED }
            .forEach { retryPage(it.id) }
    }

    fun confirmRawPage(pageId: String) {
        val session = _uiState.value.activeSession ?: return
        val page = session.pages.firstOrNull { it.id == pageId } ?: return
        val updated = page.copy(
            userConfirmedRaw = true,
            status = if (!page.processedPath.isNullOrBlank() && File(page.processedPath).exists()) {
                BatchPageStatus.PROCESSED
            } else {
                BatchPageStatus.NEEDS_REVIEW
            },
            errorMessage = null,
            updatedAtMs = System.currentTimeMillis()
        )
        addOrReplacePage(session.sessionId, updated)
    }

    fun confirmAllNeedsReview() {
        val session = _uiState.value.activeSession ?: return
        session.pages
            .filter { it.status == BatchPageStatus.NEEDS_REVIEW && !it.userConfirmedRaw }
            .forEach { confirmRawPage(it.id) }
    }

    fun rotatePage(pageId: String, deltaDegrees: Int = 90) {
        val session = _uiState.value.activeSession ?: return
        val page = session.pages.firstOrNull { it.id == pageId } ?: return
        val nextRot = ((page.rotationDegrees + deltaDegrees) % 360 + 360) % 360
        val nextQuad = page.quad?.let { CoordinateMapper.rotateQuad(it, deltaDegrees) }
        val updated = page.copy(
            rotationDegrees = nextRot,
            quad = nextQuad,
            status = BatchPageStatus.QUEUED,
            revision = page.revision + 1,
            updatedAtMs = System.currentTimeMillis()
        )
        addOrReplacePage(session.sessionId, updated)
        processingManager.enqueue(
            sessionId = session.sessionId,
            page = updated,
            skipDetectionReuseQuad = nextQuad != null,
            jpegQuality = _uiState.value.preferences.jpegQuality
        )
    }

    fun applyFilterToPage(pageId: String, filter: ScanFilterMode) {
        val session = _uiState.value.activeSession ?: return
        val page = session.pages.firstOrNull { it.id == pageId } ?: return
        val updated = page.copy(
            filterMode = filter,
            status = BatchPageStatus.QUEUED,
            revision = page.revision + 1,
            updatedAtMs = System.currentTimeMillis()
        )
        addOrReplacePage(session.sessionId, updated)
        // Reuse existing quad so changing filter does NOT unnecessarily re-run edge detection.
        processingManager.enqueue(
            sessionId = session.sessionId,
            page = updated,
            skipDetectionReuseQuad = page.quad != null,
            jpegQuality = _uiState.value.preferences.jpegQuality
        )
    }

    fun applyFilterToSelectionOrAll(filter: ScanFilterMode) {
        val updatedPrefs = _uiState.value.preferences.copy(defaultFilter = filter)
        updatePreferences(updatedPrefs)
        val session = _uiState.value.activeSession ?: return
        val targets = if (_uiState.value.selectedPageIds.isNotEmpty()) {
            _uiState.value.selectedPageIds
        } else {
            session.pages.map { it.id }.toSet()
        }
        targets.forEach { applyFilterToPage(it, filter) }
        _uiState.update {
            it.copy(
                toastMessage = "Đang áp dụng bộ lọc \"${filter.labelVi}\" cho ${targets.size} trang."
            )
        }
    }

    fun applyManualCrop(
        pageId: String,
        quad: DocumentQuad,
        filter: ScanFilterMode,
        rotationDegrees: Int,
        forceA4: Boolean,
        removeShadow: Boolean = true
    ) {
        val session = _uiState.value.activeSession ?: return
        val page = session.pages.firstOrNull { it.id == pageId } ?: return
        val updated = page.copy(
            quad = quad.clamped(),
            quadAutoDetected = false,
            filterMode = filter,
            rotationDegrees = ((rotationDegrees % 360) + 360) % 360,
            forceA4 = forceA4,
            autoFlatten = removeShadow,
            userConfirmedRaw = false,
            status = BatchPageStatus.QUEUED,
            errorMessage = null,
            revision = page.revision + 1,
            updatedAtMs = System.currentTimeMillis()
        )
        addOrReplacePage(session.sessionId, updated)
        processingManager.enqueue(
            sessionId = session.sessionId,
            page = updated,
            skipDetectionReuseQuad = true,
            jpegQuality = _uiState.value.preferences.jpegQuality
        )
        navigateBack()
    }

    fun toggleMultiSelect() {
        _uiState.update { state ->
            val next = !state.isMultiSelectMode
            state.copy(
                isMultiSelectMode = next,
                selectedPageIds = if (!next) emptySet() else state.selectedPageIds
            )
        }
    }

    fun togglePageSelection(pageId: String) {
        _uiState.update { state ->
            val next = if (state.selectedPageIds.contains(pageId)) {
                state.selectedPageIds - pageId
            } else {
                state.selectedPageIds + pageId
            }
            state.copy(selectedPageIds = next, isMultiSelectMode = true)
        }
    }

    fun selectAllPages() {
        val session = _uiState.value.activeSession ?: return
        _uiState.update { state ->
            val all = session.pages.map { it.id }.toSet()
            state.copy(selectedPageIds = if (state.selectedPageIds.size == all.size) emptySet() else all)
        }
    }

    fun deletePages(pageIds: Set<String>) {
        if (pageIds.isEmpty()) return
        synchronized(sessionLock) {
            val session = _uiState.value.activeSession ?: return
            val removed = session.pages.filter { it.id in pageIds }
            if (removed.isEmpty()) return
            removed.forEach { processingManager.cancelPage(session.sessionId, it.id) }
            val remaining = session.pages
                .filterNot { it.id in pageIds }
                .sortedBy { it.orderIndex }
                .mapIndexed { idx, p -> p.copy(orderIndex = idx) }
            val updated = session.copy(pages = remaining, updatedAtMs = System.currentTimeMillis())
            sessionRepo.saveSession(updated)
            // Keep files temporarily for instant Undo; only clean them on session finish or new deletion.
            _uiState.update {
                it.copy(
                    activeSession = updated,
                    selectedPageIds = it.selectedPageIds - pageIds,
                    isMultiSelectMode = false,
                    lastDeletedPages = removed,
                    toastMessage = "Đã xóa ${removed.size} trang."
                )
            }
        }
    }

    fun undoLastDelete() {
        val removed = _uiState.value.lastDeletedPages
        if (removed.isEmpty()) return
        synchronized(sessionLock) {
            val session = _uiState.value.activeSession ?: return
            val restored = (session.pages + removed)
                .distinctBy { it.id }
                .sortedBy { it.orderIndex }
                .mapIndexed { idx, p -> p.copy(orderIndex = idx) }
            val updated = session.copy(pages = restored, updatedAtMs = System.currentTimeMillis())
            sessionRepo.saveSession(updated)
            _uiState.update {
                it.copy(
                    activeSession = updated,
                    lastDeletedPages = emptyList(),
                    toastMessage = "Đã hoàn tác xóa ${removed.size} trang."
                )
            }
        }
    }

    fun movePage(pageId: String, direction: Int) {
        synchronized(sessionLock) {
            val session = _uiState.value.activeSession ?: return
            val sorted = session.pages.sortedBy { it.orderIndex }.toMutableList()
            val idx = sorted.indexOfFirst { it.id == pageId }
            if (idx == -1) return
            val targetIdx = (idx + direction).coerceIn(0, sorted.lastIndex)
            if (idx == targetIdx) return
            val moved = sorted.removeAt(idx)
            sorted.add(targetIdx, moved)
            val reindexed = sorted.mapIndexed { i, p -> p.copy(orderIndex = i) }
            val updated = session.copy(pages = reindexed, updatedAtMs = System.currentTimeMillis())
            sessionRepo.saveSession(updated)
            _uiState.update { it.copy(activeSession = updated) }
        }
    }

    fun exportBatchToPdf(requestedTitle: String) {
        val session = _uiState.value.activeSession ?: return
        if (_uiState.value.exportState.isExporting) return

        val fitA4 = _uiState.value.preferences.defaultForceA4
        _uiState.update {
            it.copy(
                exportState = ExportUiState(
                    isExporting = true,
                    step = PdfExportStep.VALIDATING_PAGES,
                    progress = 0.05f,
                    error = null
                )
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val outcome = exportCoordinator.export(
                session = session,
                requestedTitle = requestedTitle,
                fitToA4 = fitA4,
                onStep = { step, progress ->
                    _uiState.update {
                        it.copy(exportState = it.exportState.copy(step = step, progress = progress))
                    }
                }
            )
            when (outcome) {
                is PdfExportOutcome.Success -> {
                    val pdfs = recentPdfRepo.listPdfs()
                    _uiState.update {
                        it.copy(
                            activeSession = null,
                            recoverableSession = null,
                            lastDeletedPages = emptyList(),
                            selectedPageIds = emptySet(),
                            isMultiSelectMode = false,
                            recentPdfs = pdfs,
                            exportState = ExportUiState(isExporting = false),
                            screen = DocScanScreen.PdfReader(outcome.item),
                            backStack = listOf(DocScanScreen.Home),
                            toastMessage = "Đã xuất & xác minh \"${outcome.item.title}\" (${outcome.item.pageCount} trang)."
                        )
                    }
                }
                is PdfExportOutcome.Failure -> {
                    val refreshed = sessionRepo.loadSession(session.sessionId) ?: session
                    _uiState.update {
                        it.copy(
                            activeSession = refreshed,
                            exportState = ExportUiState(
                                isExporting = false,
                                error = outcome.reason
                            )
                        )
                    }
                }
            }
        }
    }

    private fun idCardWorkDir(): File = File(getApplication<Application>().filesDir, "id_card_work").apply { mkdirs() }

    private fun updateIdCardSlot(front: Boolean, transform: (IdCardSlotState) -> IdCardSlotState) {
        _uiState.update { state ->
            if (front) state.copy(idCardFront = transform(state.idCardFront))
            else state.copy(idCardBack = transform(state.idCardBack))
        }
    }

    fun updateIdCardLayout(updated: IdCardLayoutConfig) {
        val prev = _uiState.value.idCardLayout
        val filterChanged = prev.filterMode != updated.filterMode
        _uiState.update { it.copy(idCardLayout = updated) }
        if (!filterChanged) return

        listOf(true, false).forEach { front ->
            val slot = if (front) _uiState.value.idCardFront else _uiState.value.idCardBack
            val rawPath = slot.rawPath ?: return@forEach
            val nextRev = slot.revision + 1
            updateIdCardSlot(front) {
                it.copy(isProcessing = true, revision = nextRev, error = null)
            }
            reprocessIdCard(
                front = front,
                rawPath = rawPath,
                quad = slot.quad ?: DocumentQuad.fullFrame(0f),
                rotationDegrees = slot.rotationDegrees,
                removeShadow = slot.removeShadow,
                filterMode = updated.filterMode,
                autoDetected = slot.quadAutoDetected,
                expectedRev = nextRev
            )
        }
    }

    /**
     * Imports an ID card / CCCD side, immediately auto-detects its 4 corners,
     * crops tightly, straightens perspective, and applies the selected ID card filter while keeping the raw copy intact.
     */
    fun setIdCardUri(front: Boolean, uri: Uri?) {
        if (uri == null) {
            updateIdCardSlot(front) { IdCardSlotState() }
            return
        }
        val slotKey = if (front) "front" else "back"
        val activeFilter = _uiState.value.idCardLayout.filterMode
        val nextRev = (if (front) _uiState.value.idCardFront.revision else _uiState.value.idCardBack.revision) + 1
        updateIdCardSlot(front) {
            IdCardSlotState(
                sourceUri = uri,
                isProcessing = true,
                removeShadow = true,
                rotationDegrees = 0,
                revision = nextRev
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val workDir = idCardWorkDir()
            val rawFile = File(workDir, "${slotKey}_raw_${UUID.randomUUID()}.jpg")
            val procFile = File(workDir, "${slotKey}_proc_${UUID.randomUUID()}_r$nextRev.jpg")
            var decoded: android.graphics.Bitmap? = null
            var enhanced: android.graphics.Bitmap? = null
            try {
                ScanImageHelper.copyUriToFile(app, uri, rawFile).getOrThrow()
                decoded = ScanImageHelper.decodeSampledUpright(rawFile, maxEdge = 1600, extraRotationDegrees = 0)
                val detection = DocumentDetector.detectStaticDetailed(decoded)
                val resolvedQuad = if (detection.isConfident) {
                    detection.quad.copy(confidence = detection.confidence)
                } else {
                    DocumentQuad.fullFrame(0f)
                }
                enhanced = PerspectiveWarper.warpAndEnhanceIdCard(
                    source = decoded,
                    quad = if (detection.isConfident) resolvedQuad else DocumentQuad.fullFrame(1f),
                    removeShadow = true,
                    filterMode = activeFilter,
                    maxLongEdge = 1400
                )
                ScanImageHelper.saveJpegVerified(enhanced, procFile, quality = 90).getOrThrow()
                updateIdCardSlot(front) { cur ->
                    if (cur.revision != nextRev) cur
                    else cur.copy(
                        rawPath = rawFile.absolutePath,
                        processedPath = procFile.absolutePath,
                        quad = resolvedQuad,
                        quadAutoDetected = detection.isConfident,
                        isProcessing = false,
                        error = null
                    )
                }
            } catch (t: Throwable) {
                runCatching { procFile.delete() }
                updateIdCardSlot(front) { cur ->
                    if (cur.revision != nextRev) cur
                    else cur.copy(
                        rawPath = rawFile.takeIf { it.exists() && it.length() > 0L }?.absolutePath,
                        isProcessing = false,
                        error = t.message?.take(100) ?: "Không xử lý được ảnh thẻ."
                    )
                }
                _uiState.update {
                    it.copy(toastMessage = "Lỗi nhận diện CCCD: ${t.message?.take(80) ?: "Thử lại"}")
                }
            } finally {
                if (enhanced != null && enhanced !== decoded && !enhanced.isRecycled) enhanced.recycle()
                if (decoded != null && !decoded.isRecycled) decoded.recycle()
            }
        }
    }

    fun rotateIdCard(front: Boolean, deltaDegrees: Int = 90) {
        val current = if (front) _uiState.value.idCardFront else _uiState.value.idCardBack
        val rawPath = current.rawPath ?: return
        if (current.isProcessing) return
        val nextRot = ((current.rotationDegrees + deltaDegrees) % 360 + 360) % 360
        val nextQuad = current.quad?.let { CoordinateMapper.rotateQuad(it, deltaDegrees) } ?: DocumentQuad.fullFrame(0f)
        val nextRev = current.revision + 1
        updateIdCardSlot(front) {
            it.copy(
                rotationDegrees = nextRot,
                quad = nextQuad,
                isProcessing = true,
                revision = nextRev,
                error = null
            )
        }
        reprocessIdCard(
            front = front,
            rawPath = rawPath,
            quad = nextQuad,
            rotationDegrees = nextRot,
            removeShadow = current.removeShadow,
            filterMode = _uiState.value.idCardLayout.filterMode,
            autoDetected = current.quadAutoDetected,
            expectedRev = nextRev
        )
    }

    fun applyIdCardManualCrop(
        front: Boolean,
        quad: DocumentQuad,
        rotationDegrees: Int,
        removeShadow: Boolean
    ) {
        val current = if (front) _uiState.value.idCardFront else _uiState.value.idCardBack
        val rawPath = current.rawPath ?: run {
            navigateBack()
            return
        }
        val normRot = ((rotationDegrees % 360) + 360) % 360
        val cleanQuad = quad.orderedAndClamped()
        val nextRev = current.revision + 1
        updateIdCardSlot(front) {
            it.copy(
                quad = cleanQuad,
                quadAutoDetected = false,
                rotationDegrees = normRot,
                removeShadow = removeShadow,
                isProcessing = true,
                revision = nextRev,
                error = null
            )
        }
        navigateBack()
        reprocessIdCard(
            front = front,
            rawPath = rawPath,
            quad = cleanQuad,
            rotationDegrees = normRot,
            removeShadow = removeShadow,
            filterMode = _uiState.value.idCardLayout.filterMode,
            autoDetected = false,
            expectedRev = nextRev
        )
    }

    private fun reprocessIdCard(
        front: Boolean,
        rawPath: String,
        quad: DocumentQuad,
        rotationDegrees: Int,
        removeShadow: Boolean,
        filterMode: IdCardFilterMode,
        autoDetected: Boolean,
        expectedRev: Int
    ) {
        val slotKey = if (front) "front" else "back"
        viewModelScope.launch(Dispatchers.IO) {
            val workDir = idCardWorkDir()
            val procFile = File(workDir, "${slotKey}_proc_${UUID.randomUUID()}_r$expectedRev.jpg")
            var decoded: android.graphics.Bitmap? = null
            var enhanced: android.graphics.Bitmap? = null
            try {
                decoded = ScanImageHelper.decodeSampledUpright(
                    file = File(rawPath),
                    maxEdge = 1600,
                    extraRotationDegrees = rotationDegrees
                )
                val useQuad = if (quad.area() > 0.04f) quad else DocumentQuad.fullFrame(1f)
                enhanced = PerspectiveWarper.warpAndEnhanceIdCard(
                    source = decoded,
                    quad = useQuad,
                    removeShadow = removeShadow,
                    filterMode = filterMode,
                    maxLongEdge = 1400
                )
                ScanImageHelper.saveJpegVerified(enhanced, procFile, quality = 90).getOrThrow()
                updateIdCardSlot(front) { cur ->
                    if (cur.revision != expectedRev) cur
                    else cur.copy(
                        processedPath = procFile.absolutePath,
                        quadAutoDetected = autoDetected,
                        isProcessing = false,
                        error = null
                    )
                }
            } catch (t: Throwable) {
                runCatching { procFile.delete() }
                updateIdCardSlot(front) { cur ->
                    if (cur.revision != expectedRev) cur
                    else cur.copy(isProcessing = false, error = t.message?.take(100))
                }
                _uiState.update { it.copy(toastMessage = "Lỗi xử lý thẻ CCCD: ${t.message?.take(80)}") }
            } finally {
                if (enhanced != null && enhanced !== decoded && !enhanced.isRecycled) enhanced.recycle()
                if (decoded != null && !decoded.isRecycled) decoded.recycle()
            }
        }
    }

    fun exportIdCardA4(title: String) {
        val front = _uiState.value.idCardFront
        val back = _uiState.value.idCardBack
        val layoutConfig = _uiState.value.idCardLayout
        val frontPath = front.displayPath
        val backPath = back.displayPath
        if (frontPath.isNullOrBlank() || backPath.isNullOrBlank()) {
            _uiState.update { it.copy(toastMessage = "Vui lòng chọn đủ cả mặt trước và mặt sau CCCD.") }
            return
        }
        if (front.isProcessing || back.isProcessing) {
            _uiState.update { it.copy(toastMessage = "Vui lòng đợi hoàn tất căn chỉnh ảnh thẻ.") }
            return
        }
        _uiState.update { it.copy(isComposingIdCard = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val workDir = idCardWorkDir()
            val composedJpg = File(workDir, "a4_${UUID.randomUUID()}.jpg")
            val tempPdf = File(workDir, "a4_${UUID.randomUUID()}.pdf")
            var frontBmp: android.graphics.Bitmap? = null
            var backBmp: android.graphics.Bitmap? = null
            var exportSucceeded = false
            try {
                frontBmp = ScanImageHelper.decodeSampledUpright(File(frontPath), maxEdge = 1400)
                backBmp = ScanImageHelper.decodeSampledUpright(File(backPath), maxEdge = 1400)
                IdCardComposer.composeOnA4(
                    frontBitmap = frontBmp,
                    backBitmap = backBmp,
                    outputFile = composedJpg,
                    config = layoutConfig,
                    quality = 92
                ).getOrThrow()
                FastPdfWriter.writeJpegFiles(listOf(composedJpg), tempPdf, fitToA4 = true)
                val check = PdfVerificationManager.verify(tempPdf, expectedPageCount = 1, usePdfRenderer = true)
                if (check is PdfVerificationResult.Invalid) {
                    throw IllegalStateException(check.reason)
                }
                val safeTitle = PdfNameFormatter.sanitizeTitle(title)
                val pdfId = UUID.randomUUID().toString().replace("-", "").take(12)
                val officialPdf = recentPdfRepo.targetPdfFile("${safeTitle}_${pdfId.take(4)}.pdf")
                tempPdf.copyTo(officialPdf, overwrite = true)
                val officialCheck = PdfVerificationManager.verify(officialPdf, expectedPageCount = 1, usePdfRenderer = true)
                if (officialCheck is PdfVerificationResult.Invalid) {
                    throw IllegalStateException(officialCheck.reason)
                }
                val item = RecentPdfItem(
                    id = pdfId,
                    title = safeTitle,
                    filePath = officialPdf.absolutePath,
                    pageCount = 1,
                    fileSizeBytes = officialPdf.length(),
                    createdAtMs = System.currentTimeMillis()
                )
                recentPdfRepo.addOrUpdatePdf(item).getOrThrow()
                exportSucceeded = true
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        isComposingIdCard = false,
                        idCardFront = IdCardSlotState(),
                        idCardBack = IdCardSlotState(),
                        recentPdfs = pdfs,
                        screen = DocScanScreen.PdfReader(item),
                        backStack = listOf(DocScanScreen.Home),
                        toastMessage = "Đã ghép CCCD vào trang A4 và xác minh PDF."
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isComposingIdCard = false,
                        toastMessage = "Lỗi ghép CCCD A4: ${t.message}"
                    )
                }
            } finally {
                if (frontBmp != null && !frontBmp.isRecycled) frontBmp.recycle()
                if (backBmp != null && !backBmp.isRecycled) backBmp.recycle()
                runCatching { composedJpg.delete(); tempPdf.delete() }
                if (exportSucceeded) {
                    // Only delete raw/processed card images AFTER verified PDF & library commit succeeded
                    runCatching {
                        front.rawPath?.let { File(it).delete() }
                        front.processedPath?.let { File(it).delete() }
                        back.rawPath?.let { File(it).delete() }
                        back.processedPath?.let { File(it).delete() }
                    }
                }
            }
        }
    }

    fun renamePdf(id: String, newTitle: String) {
        viewModelScope.launch(Dispatchers.IO) {
            recentPdfRepo.renamePdf(id, newTitle)
            val pdfs = recentPdfRepo.listPdfs()
            _uiState.update { state ->
                val updatedReader = (state.screen as? DocScanScreen.PdfReader)?.let { r ->
                    pdfs.firstOrNull { it.id == r.item.id }?.let { DocScanScreen.PdfReader(it) } ?: r
                }
                state.copy(
                    recentPdfs = pdfs,
                    screen = updatedReader ?: state.screen,
                    toastMessage = "Đã đổi tên PDF."
                )
            }
        }
    }

    fun deletePdfExplicitly(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            recentPdfRepo.deletePdf(id)
            pdfEditManager.deleteHighlights(id)
            val pdfs = recentPdfRepo.listPdfs()
            _uiState.update { state ->
                val activePdfId = when (val s = state.screen) {
                    is DocScanScreen.PdfReader -> s.item.id
                    is DocScanScreen.PdfPageManager -> s.item.id
                    is DocScanScreen.PdfPageCrop -> s.item.id
                    else -> null
                }
                val nextScreen = if (activePdfId == id) DocScanScreen.Home else state.screen
                state.copy(
                    recentPdfs = pdfs,
                    pdfHighlights = state.pdfHighlights - id,
                    screen = nextScreen,
                    backStack = if (nextScreen == DocScanScreen.Home) emptyList() else state.backStack,
                    toastMessage = "Đã xóa tài liệu PDF."
                )
            }
        }
    }

    // ==================== PDF READER & EDITOR (AD-FREE) ====================

    fun openPdfReader(item: RecentPdfItem) {
        navigateTo(DocScanScreen.PdfReader(item))
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = pdfEditManager.loadHighlights(item.id)
            _uiState.update { state ->
                state.copy(pdfHighlights = state.pdfHighlights + (item.id to loaded))
            }
        }
    }

    fun importExternalPdf(uri: Uri) {
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang mở tệp PDF…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = pdfEditManager.importExternalPdf(uri, recentPdfRepo)
            result.onSuccess { imported ->
                val pdfs = recentPdfRepo.listPdfs()
                val hl = pdfEditManager.loadHighlights(imported.id)
                _uiState.update { state ->
                    state.copy(
                        recentPdfs = pdfs,
                        pdfHighlights = state.pdfHighlights + (imported.id to hl),
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        screen = DocScanScreen.PdfReader(imported),
                        backStack = listOf(DocScanScreen.Home),
                        toastMessage = "Đã mở \"${imported.title}\" (${imported.pageCount} trang)."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        toastMessage = "Không mở được PDF: ${err.message}"
                    )
                }
            }
        }
    }

    fun addPdfHighlight(item: RecentPdfItem, stroke: PdfHighlightStroke) {
        val nextList = _uiState.value.pdfHighlights[item.id].orEmpty() + stroke
        _uiState.update { it.copy(pdfHighlights = it.pdfHighlights + (item.id to nextList)) }
        viewModelScope.launch(Dispatchers.IO) {
            pdfEditManager.saveHighlights(item.id, nextList)
        }
    }

    fun undoPdfHighlight(item: RecentPdfItem) {
        val cur = _uiState.value.pdfHighlights[item.id].orEmpty()
        if (cur.isEmpty()) return
        val nextList = cur.dropLast(1)
        _uiState.update { it.copy(pdfHighlights = it.pdfHighlights + (item.id to nextList)) }
        viewModelScope.launch(Dispatchers.IO) {
            pdfEditManager.saveHighlights(item.id, nextList)
        }
    }

    fun clearPdfHighlights(item: RecentPdfItem) {
        _uiState.update { it.copy(pdfHighlights = it.pdfHighlights - item.id) }
        viewModelScope.launch(Dispatchers.IO) {
            pdfEditManager.saveHighlights(item.id, emptyList())
        }
    }

    fun burnHighlightsToPdf(item: RecentPdfItem) {
        val strokes = _uiState.value.pdfHighlights[item.id].orEmpty()
        if (strokes.isEmpty()) return
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang lưu nét tô sáng vào PDF…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val count = pdfEditManager.readPageCount(item.filePath)
            val edits = (0 until count).map { idx ->
                PdfPageEdit(sourcePdfPath = item.filePath, sourcePageIndex = idx, sourceLabel = item.title)
            }
            val res = pdfEditManager.buildEditedPdf(
                pages = edits,
                highlightsBySourcePath = mapOf(item.filePath to strokes),
                outputTitle = item.title,
                recentPdfRepo = recentPdfRepo,
                overwriteItem = item,
                onProgress = { cur, total ->
                    _uiState.update {
                        it.copy(
                            pdfBusyMessage = "Đang lưu trang $cur/$total…",
                            pdfBusyProgress = cur.toFloat() / total.coerceAtLeast(1)
                        )
                    }
                }
            )
            res.onSuccess { updated ->
                pdfEditManager.saveHighlights(updated.id, emptyList())
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        pdfHighlights = it.pdfHighlights - updated.id,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        screen = DocScanScreen.PdfReader(updated),
                        toastMessage = "Đã lưu nét tô sáng vào PDF."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        toastMessage = "Lỗi lưu PDF: ${err.message}"
                    )
                }
            }
        }
    }

    fun openPdfPageManager(item: RecentPdfItem) {
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang tải danh sách trang…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val count = pdfEditManager.readPageCount(item.filePath)
            val strokes = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val highlightedPages = strokes.map { it.pageIndex }.toSet()
            val edits = (0 until count).map { idx ->
                PdfPageEdit(
                    sourcePdfPath = item.filePath,
                    sourcePageIndex = idx,
                    sourceLabel = item.title,
                    hasHighlights = idx in highlightedPages
                )
            }
            _uiState.update { state ->
                state.copy(
                    pdfHighlights = state.pdfHighlights + (item.id to strokes),
                    pdfEditPages = edits,
                    pdfEditDirty = false,
                    isPdfBusy = false,
                    pdfBusyMessage = null,
                    screen = DocScanScreen.PdfPageManager(item),
                    backStack = if (state.screen != DocScanScreen.PdfPageManager(item)) {
                        state.backStack + state.screen
                    } else state.backStack
                )
            }
        }
    }

    fun movePdfEditPage(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val moved = PdfPageRangeParser.movePage(state.pdfEditPages, fromIndex, toIndex)
            state.copy(pdfEditPages = moved, pdfEditDirty = moved != state.pdfEditPages || state.pdfEditDirty)
        }
    }

    fun rotatePdfEditPage(pageId: String) {
        _uiState.update { state ->
            state.copy(
                pdfEditPages = PdfPageRangeParser.rotatePage(state.pdfEditPages, pageId, 90),
                pdfEditDirty = true
            )
        }
    }

    fun deletePdfEditPage(pageId: String) {
        _uiState.update { state ->
            if (state.pdfEditPages.size <= 1) return@update state
            state.copy(
                pdfEditPages = state.pdfEditPages.filterNot { it.id == pageId },
                pdfEditDirty = true
            )
        }
    }

    fun openPdfPageCrop(item: RecentPdfItem, pageEdit: PdfPageEdit) {
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang chuẩn bị trang để cắt…") }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val tempImg = pdfEditManager.createWorkTempFile("pdf_crop", "jpg")
                pdfEditManager.renderSinglePageToFile(
                    pdfPath = pageEdit.sourcePdfPath,
                    pageIndex = pageEdit.sourcePageIndex,
                    outputFile = tempImg,
                    maxLongEdge = 1600,
                    quality = 92
                )
                tempImg
            }.onSuccess { tempImg ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        screen = DocScanScreen.PdfPageCrop(item, pageEdit.id, tempImg.absolutePath),
                        backStack = it.backStack + it.screen
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        toastMessage = "Không mở được công cụ cắt: ${err.message}"
                    )
                }
            }
        }
    }

    fun applyPdfPageCrop(
        item: RecentPdfItem,
        pageEditId: String,
        tempImagePath: String,
        quad: DocumentQuad,
        rotationDegrees: Int
    ) {
        runCatching { File(tempImagePath).delete() }
        val cleanQuad = quad.orderedAndClamped()
        val normRot = ((rotationDegrees % 360) + 360) % 360
        _uiState.update { state ->
            val updated = state.pdfEditPages.map { p ->
                if (p.id == pageEditId) p.copy(cropQuad = cleanQuad, rotationDegrees = normRot) else p
            }
            state.copy(
                pdfEditPages = updated,
                pdfEditDirty = true,
                screen = DocScanScreen.PdfPageManager(item),
                backStack = state.backStack.dropLastWhile { it is DocScanScreen.PdfPageCrop }
            )
        }
    }

    fun quickRotatePdfPage(item: RecentPdfItem, pageIndex: Int) {
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang xoay trang ${pageIndex + 1}…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val count = pdfEditManager.readPageCount(item.filePath)
            val hl = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val edits = (0 until count).map { idx ->
                PdfPageEdit(
                    sourcePdfPath = item.filePath,
                    sourcePageIndex = idx,
                    sourceLabel = item.title,
                    rotationDegrees = if (idx == pageIndex) 90 else 0
                )
            }
            val res = pdfEditManager.buildEditedPdf(
                pages = edits,
                highlightsBySourcePath = if (hl.isNotEmpty()) mapOf(item.filePath to hl) else emptyMap(),
                outputTitle = item.title,
                recentPdfRepo = recentPdfRepo,
                overwriteItem = item
            )
            res.onSuccess { updated ->
                pdfEditManager.saveHighlights(updated.id, emptyList())
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        pdfHighlights = it.pdfHighlights - updated.id,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        screen = DocScanScreen.PdfReader(updated),
                        toastMessage = "Đã xoay trang ${pageIndex + 1} sang phải 90°."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        toastMessage = "Lỗi xoay trang: ${err.message}"
                    )
                }
            }
        }
    }

    fun quickCropPdfPage(item: RecentPdfItem, pageIndex: Int) {
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang tải trang ${pageIndex + 1}…") }
        viewModelScope.launch(Dispatchers.IO) {
            val count = pdfEditManager.readPageCount(item.filePath)
            val strokes = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val edits = (0 until count).map { idx ->
                PdfPageEdit(
                    sourcePdfPath = item.filePath,
                    sourcePageIndex = idx,
                    sourceLabel = item.title,
                    hasHighlights = strokes.any { it.pageIndex == idx }
                )
            }
            val target = edits.getOrNull(pageIndex) ?: edits.firstOrNull()
            if (target == null) {
                _uiState.update { it.copy(isPdfBusy = false, pdfBusyMessage = null, toastMessage = "Không có trang để cắt.") }
                return@launch
            }
            runCatching {
                val tempImg = pdfEditManager.createWorkTempFile("pdf_crop", "jpg")
                pdfEditManager.renderSinglePageToFile(target.sourcePdfPath, target.sourcePageIndex, tempImg, maxLongEdge = 1600, quality = 92)
                tempImg
            }.onSuccess { tempImg ->
                _uiState.update { state ->
                    state.copy(
                        pdfEditPages = edits,
                        pdfEditDirty = false,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        screen = DocScanScreen.PdfPageCrop(item, target.id, tempImg.absolutePath),
                        backStack = state.backStack + listOf(state.screen, DocScanScreen.PdfPageManager(item))
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        toastMessage = "Lỗi mở cắt trang: ${err.message}"
                    )
                }
            }
        }
    }

    fun savePdfPageEdits(item: RecentPdfItem, outputTitle: String, overwriteOriginal: Boolean) {
        val pages = _uiState.value.pdfEditPages
        if (pages.isEmpty()) return
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang xuất PDF…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val hl = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val hlMap = if (hl.isNotEmpty()) mapOf(item.filePath to hl) else emptyMap()
            val res = pdfEditManager.buildEditedPdf(
                pages = pages,
                highlightsBySourcePath = hlMap,
                outputTitle = outputTitle,
                recentPdfRepo = recentPdfRepo,
                overwriteItem = if (overwriteOriginal) item else null,
                onProgress = { cur, total ->
                    _uiState.update {
                        it.copy(
                            pdfBusyMessage = "Đang xuất trang $cur/$total…",
                            pdfBusyProgress = cur.toFloat() / total.coerceAtLeast(1)
                        )
                    }
                }
            )
            res.onSuccess { saved ->
                if (overwriteOriginal) {
                    pdfEditManager.saveHighlights(saved.id, emptyList())
                }
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        pdfHighlights = if (overwriteOriginal) it.pdfHighlights - saved.id else it.pdfHighlights,
                        pdfEditDirty = false,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        screen = DocScanScreen.PdfReader(saved),
                        backStack = listOf(DocScanScreen.Home),
                        toastMessage = "Đã lưu \"${saved.title}\" (${saved.pageCount} trang)."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        toastMessage = "Lỗi lưu PDF: ${err.message}"
                    )
                }
            }
        }
    }

    fun splitPdfSelectedPages(item: RecentPdfItem, pageIds: List<String>, outputTitle: String) {
        val selected = _uiState.value.pdfEditPages.filter { it.id in pageIds }
        if (selected.isEmpty()) {
            _uiState.update { it.copy(toastMessage = "Chưa chọn trang nào để tách.") }
            return
        }
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang tách ${selected.size} trang…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val hl = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val res = pdfEditManager.buildEditedPdf(
                pages = selected,
                highlightsBySourcePath = if (hl.isNotEmpty()) mapOf(item.filePath to hl) else emptyMap(),
                outputTitle = outputTitle,
                recentPdfRepo = recentPdfRepo,
                overwriteItem = null,
                onProgress = { cur, total ->
                    _uiState.update {
                        it.copy(
                            pdfBusyMessage = "Đang tách trang $cur/$total…",
                            pdfBusyProgress = cur.toFloat() / total.coerceAtLeast(1)
                        )
                    }
                }
            )
            res.onSuccess { splitItem ->
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        screen = DocScanScreen.PdfReader(splitItem),
                        backStack = listOf(DocScanScreen.Home),
                        toastMessage = "Đã tách thành \"${splitItem.title}\" (${splitItem.pageCount} trang)."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isPdfBusy = false, pdfBusyMessage = null, pdfBusyProgress = 0f, toastMessage = "Lỗi tách PDF: ${err.message}")
                }
            }
        }
    }

    fun splitPdfByRange(item: RecentPdfItem, expression: String, outputTitle: String) {
        val currentPages = _uiState.value.pdfEditPages
        val parsed = PdfPageRangeParser.parse(expression, currentPages.size)
        val indices = parsed.getOrElse { err ->
            _uiState.update { it.copy(toastMessage = err.message) }
            return
        }
        val chosenIds = indices.map { currentPages[it].id }
        val ordered = indices.map { currentPages[it] }
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang tách ${chosenIds.size} trang…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val hl = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val res = pdfEditManager.buildEditedPdf(
                pages = ordered,
                highlightsBySourcePath = if (hl.isNotEmpty()) mapOf(item.filePath to hl) else emptyMap(),
                outputTitle = outputTitle,
                recentPdfRepo = recentPdfRepo,
                overwriteItem = null,
                onProgress = { cur, total ->
                    _uiState.update {
                        it.copy(
                            pdfBusyMessage = "Đang tách trang $cur/$total…",
                            pdfBusyProgress = cur.toFloat() / total.coerceAtLeast(1)
                        )
                    }
                }
            )
            res.onSuccess { splitItem ->
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        screen = DocScanScreen.PdfReader(splitItem),
                        backStack = listOf(DocScanScreen.Home),
                        toastMessage = "Đã tách \"${splitItem.title}\" (${splitItem.pageCount} trang)."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isPdfBusy = false, pdfBusyMessage = null, pdfBusyProgress = 0f, toastMessage = "Lỗi tách PDF: ${err.message}")
                }
            }
        }
    }

    fun splitPdfEveryPage(item: RecentPdfItem) {
        val total = _uiState.value.pdfEditPages.size
        if (total <= 0) return
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang tách từng trang…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val hl = _uiState.value.pdfHighlights[item.id] ?: pdfEditManager.loadHighlights(item.id)
            val res = pdfEditManager.splitEveryPage(
                sourceItem = item,
                totalPages = total,
                highlights = hl,
                recentPdfRepo = recentPdfRepo,
                onProgress = { cur, count ->
                    _uiState.update {
                        it.copy(
                            pdfBusyMessage = "Đang tách trang $cur/$count…",
                            pdfBusyProgress = cur.toFloat() / count.coerceAtLeast(1)
                        )
                    }
                }
            )
            res.onSuccess { created ->
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        screen = DocScanScreen.Home,
                        backStack = emptyList(),
                        toastMessage = "Đã tách thành ${created.size} tệp PDF trong thư viện."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isPdfBusy = false, pdfBusyMessage = null, pdfBusyProgress = 0f, toastMessage = "Lỗi tách từng trang: ${err.message}")
                }
            }
        }
    }

    fun mergePdfWithLibrary(item: RecentPdfItem, selectedPdfIds: List<String>, outputTitle: String) {
        val targets = listOf(item) + _uiState.value.recentPdfs.filter { it.id in selectedPdfIds }
        if (targets.size < 2) return
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang ghép ${targets.size} tệp PDF…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val res = pdfEditManager.mergePdfs(
                sources = targets,
                outputTitle = outputTitle,
                recentPdfRepo = recentPdfRepo,
                onProgress = { cur, total ->
                    _uiState.update {
                        it.copy(
                            pdfBusyMessage = "Đang ghép trang $cur/$total…",
                            pdfBusyProgress = cur.toFloat() / total.coerceAtLeast(1)
                        )
                    }
                }
            )
            res.onSuccess { merged ->
                val pdfs = recentPdfRepo.listPdfs()
                _uiState.update {
                    it.copy(
                        recentPdfs = pdfs,
                        isPdfBusy = false,
                        pdfBusyMessage = null,
                        pdfBusyProgress = 0f,
                        screen = DocScanScreen.PdfReader(merged),
                        backStack = listOf(DocScanScreen.Home),
                        toastMessage = "Đã ghép thành \"${merged.title}\" (${merged.pageCount} trang)."
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isPdfBusy = false, pdfBusyMessage = null, pdfBusyProgress = 0f, toastMessage = "Lỗi ghép PDF: ${err.message}")
                }
            }
        }
    }

    fun appendExternalPdfsToManager(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _uiState.update { it.copy(isPdfBusy = true, pdfBusyMessage = "Đang nhập PDF để ghép…", pdfBusyProgress = 0f) }
        viewModelScope.launch(Dispatchers.IO) {
            val appendedPages = mutableListOf<PdfPageEdit>()
            var importedCount = 0
            for (uri in uris) {
                val imported = pdfEditManager.importExternalPdf(uri, recentPdfRepo).getOrNull() ?: continue
                importedCount++
                for (i in 0 until imported.pageCount) {
                    appendedPages += PdfPageEdit(
                        sourcePdfPath = imported.filePath,
                        sourcePageIndex = i,
                        sourceLabel = imported.title
                    )
                }
            }
            val pdfs = recentPdfRepo.listPdfs()
            _uiState.update { state ->
                state.copy(
                    recentPdfs = pdfs,
                    pdfEditPages = state.pdfEditPages + appendedPages,
                    pdfEditDirty = state.pdfEditDirty || appendedPages.isNotEmpty(),
                    isPdfBusy = false,
                    pdfBusyMessage = null,
                    toastMessage = if (appendedPages.isNotEmpty()) {
                        "Đã nối thêm ${appendedPages.size} trang từ $importedCount tệp PDF. Nhấn \"Lưu PDF\" để hoàn tất."
                    } else {
                        "Không nhập được tệp PDF nào hợp lệ."
                    }
                )
            }
        }
    }

    fun createShareIntent(item: RecentPdfItem): Intent? {
        val file = File(item.filePath)
        if (!file.exists()) return null
        val app = getApplication<Application>()
        return runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, item.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }.getOrNull()
    }

    private fun addOrReplacePage(sessionId: String, page: BatchPage) = synchronized(sessionLock) {
        val current = _uiState.value.activeSession?.takeIf { it.sessionId == sessionId }
            ?: sessionRepo.loadSession(sessionId) ?: return
        val pages = current.pages.toMutableList()
        val idx = pages.indexOfFirst { it.id == page.id }
        if (idx >= 0) {
            pages[idx] = page
        } else {
            pages += page
        }
        val ordered = pages.sortedBy { it.orderIndex }.mapIndexed { i, p -> p.copy(orderIndex = i) }
        val updated = current.copy(pages = ordered, updatedAtMs = System.currentTimeMillis())
        sessionRepo.saveSession(updated)
        _uiState.update { state ->
            if (state.activeSession?.sessionId == sessionId) {
                state.copy(activeSession = updated)
            } else state
        }
    }

    private fun applyPageUpdate(sessionId: String, updatedPage: BatchPage) = synchronized(sessionLock) {
        val current = _uiState.value.activeSession?.takeIf { it.sessionId == sessionId }
            ?: sessionRepo.loadSession(sessionId) ?: return
        val idx = current.pages.indexOfFirst { it.id == updatedPage.id }
        if (idx < 0) return // Page was deleted by user while job ran; ignore cleanly.
        val existing = current.pages[idx]
        if (updatedPage.revision < existing.revision) return // Stale revision; never overwrite newer edit.
        val nextPages = current.pages.toMutableList().apply {
            this[idx] = updatedPage.copy(orderIndex = existing.orderIndex)
        }
        val updated = current.copy(pages = nextPages, updatedAtMs = System.currentTimeMillis())
        sessionRepo.saveSession(updated)
        _uiState.update { state ->
            if (state.activeSession?.sessionId == sessionId) {
                state.copy(activeSession = updated)
            } else state
        }
    }

    override fun onCleared() {
        super.onCleared()
        // IMPORTANT: NEVER call sessionRepo.clearSession() here!
        // Only stop in-flight coroutine workers cleanly so the persistent session stays intact.
        processingManager.shutdown()
    }
}
