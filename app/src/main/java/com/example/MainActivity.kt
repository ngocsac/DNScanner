package com.example

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.docscan.ui.BatchStudioScreen
import com.example.docscan.ui.CameraScanScreen
import com.example.docscan.ui.CropAdjustScreen
import com.example.docscan.ui.HomeDashboardScreen
import com.example.docscan.ui.IdCardA4Screen
import com.example.docscan.ui.PdfReaderScreen
import com.example.docscan.ui.SettingsSheet
import com.example.docscan.ui.theme.DocScanTheme
import com.example.docscan.viewmodel.DocScanScreen
import com.example.docscan.viewmodel.DocScanViewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: DocScanViewModel = viewModel()
            val state by vm.uiState.collectAsStateWithLifecycle()

            // Zero-permission Android Photo Picker for multi-image batch intake
            val pickBatchPhotos = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
            ) { uris ->
                if (uris.isNotEmpty()) {
                    vm.importBatchPhotos(uris, openBatchStudio = true)
                }
            }

            val pickIdFront = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia()
            ) { uri -> if (uri != null) vm.setIdCardUri(front = true, uri = uri) }

            val pickIdBack = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia()
            ) { uri -> if (uri != null) vm.setIdCardUri(front = false, uri = uri) }

            LaunchedEffect(state.toastMessage) {
                state.toastMessage?.let { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    vm.consumeToast()
                }
            }

            BackHandler(enabled = state.screen != DocScanScreen.Home || state.isMultiSelectMode) {
                vm.navigateBack()
            }

            DocScanTheme {
                when (val current = state.screen) {
                    DocScanScreen.Home -> {
                        HomeDashboardScreen(
                            recentPdfs = state.recentPdfs,
                            recoverableSession = state.recoverableSession,
                            activeSession = state.activeSession,
                            searchQuery = state.searchQuery,
                            onSearchChange = vm::setSearchQuery,
                            onOpenCamera = { vm.navigateTo(DocScanScreen.Camera) },
                            onPickPhotos = {
                                pickBatchPhotos.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onOpenIdCard = { vm.navigateTo(DocScanScreen.IdCardA4) },
                            onOpenSettings = { vm.toggleSettings(true) },
                            onResumeRecoverable = vm::resumeRecoverableSession,
                            onDiscardRecoverable = vm::discardRecoverableSession,
                            onOpenActiveSession = { vm.navigateTo(DocScanScreen.BatchStudio) },
                            onOpenPdf = { item -> vm.navigateTo(DocScanScreen.PdfReader(item)) },
                            onSharePdf = { item ->
                                val intent = vm.createShareIntent(item)
                                if (intent != null) {
                                    startActivity(Intent.createChooser(intent, "Chia sẻ PDF"))
                                } else {
                                    Toast.makeText(this@MainActivity, "Không tìm thấy tệp PDF để chia sẻ.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onRenamePdf = vm::renamePdf,
                            onDeletePdf = vm::deletePdfExplicitly
                        )
                    }

                    DocScanScreen.Camera -> {
                        val lastThumb = state.activeSession?.pages
                            ?.maxByOrNull { it.orderIndex }
                            ?.displayPath
                        CameraScanScreen(
                            batchPageCount = state.activeSession?.pages?.size ?: 0,
                            lastThumbnailPath = lastThumb,
                            autoCaptureEnabled = state.preferences.autoCaptureEnabled,
                            defaultForceA4 = state.preferences.defaultForceA4,
                            defaultAutoFlatten = state.preferences.defaultAutoFlatten,
                            defaultFilter = state.preferences.defaultFilter,
                            onToggleAutoCapture = { enabled ->
                                vm.updatePreferences(state.preferences.copy(autoCaptureEnabled = enabled))
                            },
                            onToggleForceA4 = { vm.toggleDefaultForceA4(applyToSession = false) },
                            onToggleAutoFlatten = { vm.toggleDefaultAutoFlatten(applyToSession = false) },
                            onCycleFilter = { vm.cycleDefaultFilter() },
                            onPhotoCaptured = vm::intakeCameraCaptureFile,
                            onPickPhotos = {
                                pickBatchPhotos.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onOpenBatchStudio = { vm.navigateTo(DocScanScreen.BatchStudio) },
                            onBack = { vm.navigateBack() }
                        )
                    }

                    DocScanScreen.BatchStudio -> {
                        BatchStudioScreen(
                            session = state.activeSession,
                            selectedPageIds = state.selectedPageIds,
                            isMultiSelectMode = state.isMultiSelectMode,
                            exportState = state.exportState,
                            canUndoDelete = state.lastDeletedPages.isNotEmpty(),
                            defaultForceA4 = state.preferences.defaultForceA4,
                            defaultAutoFlatten = state.preferences.defaultAutoFlatten,
                            defaultFilter = state.preferences.defaultFilter,
                            onToggleForceA4 = { vm.toggleDefaultForceA4(applyToSession = true) },
                            onToggleAutoFlatten = { vm.toggleDefaultAutoFlatten(applyToSession = true) },
                            onBack = { vm.navigateBack() },
                            onAddFromGallery = {
                                pickBatchPhotos.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onAddFromCamera = { vm.navigateTo(DocScanScreen.Camera) },
                            onToggleMultiSelect = vm::toggleMultiSelect,
                            onToggleSelectPage = vm::togglePageSelection,
                            onSelectAll = vm::selectAllPages,
                            onOpenCrop = { pageId -> vm.navigateTo(DocScanScreen.CropAdjust(pageId)) },
                            onRotatePage = { pageId -> vm.rotatePage(pageId, 90) },
                            onMovePage = vm::movePage,
                            onRetryPage = vm::retryPage,
                            onRetryAllFailed = vm::retryAllFailed,
                            onConfirmRawPage = vm::confirmRawPage,
                            onConfirmAllReview = vm::confirmAllNeedsReview,
                            onDeletePages = vm::deletePages,
                            onUndoDelete = vm::undoLastDelete,
                            onApplyBatchFilter = vm::applyFilterToSelectionOrAll,
                            onCancelSession = vm::cancelActiveSession,
                            onExportPdf = vm::exportBatchToPdf,
                            onClearExportError = vm::clearExportError
                        )
                    }

                    is DocScanScreen.CropAdjust -> {
                        val page = state.activeSession?.pages?.firstOrNull { it.id == current.pageId }
                        if (page != null) {
                            CropAdjustScreen(
                                page = page,
                                onBack = { vm.navigateBack() },
                                onApply = { quad, filter, rot, a4, removeShadow ->
                                    vm.applyManualCrop(page.id, quad, filter, rot, a4, removeShadow)
                                }
                            )
                        } else {
                            LaunchedEffect(Unit) { vm.navigateBack() }
                        }
                    }

                    is DocScanScreen.PdfReader -> {
                        PdfReaderScreen(
                            item = current.item,
                            onBack = { vm.navigateBack() },
                            onShare = {
                                val intent = vm.createShareIntent(current.item)
                                if (intent != null) {
                                    startActivity(Intent.createChooser(intent, "Chia sẻ PDF"))
                                }
                            },
                            onRename = { newTitle -> vm.renamePdf(current.item.id, newTitle) },
                            onDelete = { vm.deletePdfExplicitly(current.item.id) }
                        )
                    }

                    DocScanScreen.IdCardA4 -> {
                        IdCardA4Screen(
                            frontSlot = state.idCardFront,
                            backSlot = state.idCardBack,
                            layoutConfig = state.idCardLayout,
                            isComposing = state.isComposingIdCard,
                            onBack = { vm.navigateBack() },
                            onPickFront = {
                                pickIdFront.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onPickBack = {
                                pickIdBack.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onRotateFront = { vm.rotateIdCard(front = true, deltaDegrees = 90) },
                            onRotateBack = { vm.rotateIdCard(front = false, deltaDegrees = 90) },
                            onCropFront = { vm.navigateTo(DocScanScreen.IdCardCrop(front = true)) },
                            onCropBack = { vm.navigateTo(DocScanScreen.IdCardCrop(front = false)) },
                            onUpdateLayout = vm::updateIdCardLayout,
                            onExportA4 = vm::exportIdCardA4
                        )
                    }

                    is DocScanScreen.IdCardCrop -> {
                        val slot = if (current.front) state.idCardFront else state.idCardBack
                        val rawPath = slot.rawPath
                        if (!rawPath.isNullOrBlank()) {
                            val sideLabel = if (current.front) "Mặt trước" else "Mặt sau"
                            val adapterPage = com.example.docscan.model.BatchPage(
                                id = if (current.front) "idcard_front" else "idcard_back",
                                orderIndex = if (current.front) 0 else 1,
                                rawPath = rawPath,
                                rotationDegrees = slot.rotationDegrees,
                                filterMode = com.example.docscan.model.ScanFilterMode.ORIGINAL,
                                quad = slot.quad,
                                quadAutoDetected = slot.quadAutoDetected,
                                autoFlatten = slot.removeShadow,
                                forceA4 = false
                            )
                            CropAdjustScreen(
                                page = adapterPage,
                                titleOverride = "Cắt viền CCCD • $sideLabel",
                                showA4Toggle = false,
                                showFilterStrip = false,
                                isIdCardMode = true,
                                idCardFilterMode = state.idCardLayout.filterMode,
                                onBack = { vm.navigateBack() },
                                onApply = { quad, _, rot, _, removeShadow ->
                                    vm.applyIdCardManualCrop(
                                        front = current.front,
                                        quad = quad,
                                        rotationDegrees = rot,
                                        removeShadow = removeShadow
                                    )
                                }
                            )
                        } else {
                            LaunchedEffect(Unit) { vm.navigateBack() }
                        }
                    }
                }

                if (state.showSettings) {
                    SettingsSheet(
                        preferences = state.preferences,
                        onUpdate = vm::updatePreferences,
                        onDismiss = { vm.toggleSettings(false) }
                    )
                }
            }
        }
    }

    // CRITICAL SAFETY:
    // NEVER call BatchSessionRepository.clearSession() inside onDestroy()!
    // Configuration changes, navigation, and process death must preserve active sessions safely in filesDir.
}
