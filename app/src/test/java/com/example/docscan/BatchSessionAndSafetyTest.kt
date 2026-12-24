package com.example.docscan

import com.example.docscan.engine.BatchSessionRepository
import com.example.docscan.engine.PdfExportCoordinator
import com.example.docscan.engine.PdfExportOutcome
import com.example.docscan.engine.RecentPdfRepository
import com.example.docscan.model.BatchPage
import com.example.docscan.model.BatchPageStatus
import com.example.docscan.model.BatchSessionPhase
import com.example.docscan.model.RecentPdfItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BatchSessionAndSafetyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeValidJpeg(file: File, width: Int = 600, height: Int = 850) {
        file.parentFile?.mkdirs()
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8)
        out.write(0xFF); out.write(0xE0)
        out.write(0x00); out.write(0x10)
        out.write("JFIF\u0000".toByteArray(StandardCharsets.US_ASCII))
        out.write(byteArrayOf(1, 1, 0, 0, 1, 0, 1, 0, 0))
        out.write(0xFF); out.write(0xC0)
        out.write(0x00); out.write(0x11)
        out.write(8)
        out.write((height shr 8) and 0xFF); out.write(height and 0xFF)
        out.write((width shr 8) and 0xFF); out.write(width and 0xFF)
        out.write(3)
        for (c in 1..3) {
            out.write(c); out.write(0x11); out.write(0)
        }
        out.write(0xFF); out.write(0xD9)
        file.writeBytes(out.toByteArray())
    }

    @Test
    fun `recentPdfRepository never auto deletes older pdfs past 25 items`() {
        val repo = RecentPdfRepository(tempFolder.newFolder("recent_pdfs"))
        val total = 32
        for (i in 1..total) {
            val pdfFile = repo.targetPdfFile("doc_$i.pdf")
            pdfFile.writeText("%PDF-1.4\nfake-$i\n%%EOF\n")
            val result = repo.addOrUpdatePdf(
                RecentPdfItem(
                    id = "id_$i",
                    title = "Tài liệu $i",
                    filePath = pdfFile.absolutePath,
                    pageCount = 1,
                    fileSizeBytes = pdfFile.length(),
                    createdAtMs = 1000L + i
                )
            )
            assertTrue(result.isSuccess)
        }
        val listed = repo.listPdfs()
        assertEquals("Must keep ALL 32 PDFs without MAX_ITEMS=25 eviction", total, listed.size)
        // Explicit user deletion removes only the requested PDF
        assertTrue(repo.deletePdf("id_1"))
        assertEquals(total - 1, repo.listPdfs().size)
        assertFalse(repo.targetPdfFile("doc_1.pdf").exists())
        assertTrue(repo.targetPdfFile("doc_2.pdf").exists())
    }

    @Test
    fun `batchSessionRepository recovers stuck processing and interrupted export safely`() {
        val repo = BatchSessionRepository(tempFolder.newFolder("sessions"))
        val session = repo.createNewSession("RecoveryTest")
        val raw1 = repo.createRawFile(session.sessionId, "p1").also { writeValidJpeg(it) }
        val proc1 = repo.createProcessedFile(session.sessionId, "p1", 1).also { writeValidJpeg(it) }
        val raw2 = repo.createRawFile(session.sessionId, "p2").also { writeValidJpeg(it) }
        val missingRaw = repo.createRawFile(session.sessionId, "p3") // intentionally not created

        val saved = session.copy(
            phase = BatchSessionPhase.EXPORTING,
            pages = listOf(
                BatchPage("p1", 0, raw1.absolutePath, proc1.absolutePath, status = BatchPageStatus.PROCESSED),
                BatchPage("p2", 1, raw2.absolutePath, status = BatchPageStatus.PROCESSING),
                BatchPage("p3", 2, missingRaw.absolutePath, status = BatchPageStatus.PROCESSED)
            )
        )
        assertTrue(repo.saveSession(saved).isSuccess)

        val recovered = repo.recoverLatestSession()
        assertNotNull(recovered)
        recovered!!
        assertEquals(BatchSessionPhase.FAILED_EXPORT, recovered.phase)
        assertEquals(BatchPageStatus.PROCESSED, recovered.pages[0].status)
        assertEquals(BatchPageStatus.QUEUED, recovered.pages[1].status)
        assertEquals(BatchPageStatus.FAILED, recovered.pages[2].status)
        assertTrue(raw1.exists())
        assertTrue(raw2.exists())
    }

    @Test
    fun `exportCoordinator preserves all raw photos when export fails`() {
        val sessionRepo = BatchSessionRepository(tempFolder.newFolder("sess_fail"))
        val recentRepo = RecentPdfRepository(tempFolder.newFolder("pdf_fail"))
        val coordinator = PdfExportCoordinator(sessionRepo, recentRepo, usePdfRendererCheck = false)

        val session = sessionRepo.createNewSession("FailSafe")
        val raw1 = sessionRepo.createRawFile(session.sessionId, "p1").also { writeValidJpeg(it) }
        val proc1 = sessionRepo.createProcessedFile(session.sessionId, "p1", 1).also { writeValidJpeg(it) }
        val raw2 = sessionRepo.createRawFile(session.sessionId, "p2").also { writeValidJpeg(it) }
        val badProc2 = sessionRepo.createProcessedFile(session.sessionId, "p2", 1).apply {
            writeText("CORRUPT_NOT_JPEG")
        }

        val active = session.copy(
            pages = listOf(
                BatchPage("p1", 0, raw1.absolutePath, proc1.absolutePath, status = BatchPageStatus.PROCESSED),
                BatchPage("p2", 1, raw2.absolutePath, badProc2.absolutePath, status = BatchPageStatus.PROCESSED)
            )
        )
        sessionRepo.saveSession(active)

        val outcome = coordinator.export(active, "ShouldFail")
        assertTrue("Expected failure for corrupt JPEG", outcome is PdfExportOutcome.Failure)
        assertTrue("Raw page 1 must remain intact", raw1.exists())
        assertTrue("Raw page 2 must remain intact", raw2.exists())
        assertTrue("Processed page 1 must remain intact", proc1.exists())
        assertEquals(0, recentRepo.listPdfs().size)
    }

    @Test
    fun `exportCoordinator cleans session only after verified pdf and library commit`() {
        val sessionRepo = BatchSessionRepository(tempFolder.newFolder("sess_ok"))
        val recentRepo = RecentPdfRepository(tempFolder.newFolder("pdf_ok"))
        val coordinator = PdfExportCoordinator(sessionRepo, recentRepo, usePdfRendererCheck = false)

        val session = sessionRepo.createNewSession("SuccessSafe")
        val raw1 = sessionRepo.createRawFile(session.sessionId, "p1").also { writeValidJpeg(it) }
        val proc1 = sessionRepo.createProcessedFile(session.sessionId, "p1", 1).also { writeValidJpeg(it) }
        val raw2 = sessionRepo.createRawFile(session.sessionId, "p2").also { writeValidJpeg(it) }
        val proc2 = sessionRepo.createProcessedFile(session.sessionId, "p2", 1).also { writeValidJpeg(it) }

        val active = session.copy(
            pages = listOf(
                BatchPage("p1", 0, raw1.absolutePath, proc1.absolutePath, status = BatchPageStatus.PROCESSED),
                BatchPage("p2", 1, raw2.absolutePath, proc2.absolutePath, status = BatchPageStatus.PROCESSED)
            )
        )
        sessionRepo.saveSession(active)

        val outcome = coordinator.export(active, "BaoCao_Test")
        assertTrue("Expected success but got $outcome", outcome is PdfExportOutcome.Success)
        val item = (outcome as PdfExportOutcome.Success).item
        assertEquals(2, item.pageCount)
        assertTrue(File(item.filePath).exists())
        assertEquals(1, recentRepo.listPdfs().size)
        assertFalse("Temp session dir should be removed after commit", sessionRepo.sessionDir(session.sessionId).exists())
    }
}
