package com.example.docscan

import com.example.docscan.engine.FastPdfWriter
import com.example.docscan.engine.LiveQuadStabilizer
import com.example.docscan.engine.MotionEstimator
import com.example.docscan.engine.PdfNameFormatter
import com.example.docscan.engine.PdfVerificationManager
import com.example.docscan.engine.PdfVerificationResult
import com.example.docscan.engine.ScanImageHelper
import com.example.docscan.model.CoordinateMapper
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import com.example.docscan.model.QuadMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets

class FastPdfWriterAndGeometryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Generates a minimal syntactically valid baseline JPEG (SOI + SOF0 + EOI)
     * with the given dimensions and component count so pure JVM tests can run without Android Bitmap.
     */
    private fun createMinimalJpeg(name: String, width: Int, height: Int, components: Int = 3): File {
        val file = tempFolder.newFile(name)
        val out = ByteArrayOutputStream()
        // SOI
        out.write(0xFF); out.write(0xD8)
        // APP0 (JFIF)
        out.write(0xFF); out.write(0xE0)
        out.write(0x00); out.write(0x10)
        out.write("JFIF\u0000".toByteArray(StandardCharsets.US_ASCII))
        out.write(byteArrayOf(1, 1, 0, 0, 1, 0, 1, 0, 0))
        // SOF0
        val sofLen = 8 + components * 3
        out.write(0xFF); out.write(0xC0)
        out.write((sofLen shr 8) and 0xFF); out.write(sofLen and 0xFF)
        out.write(8) // precision
        out.write((height shr 8) and 0xFF); out.write(height and 0xFF)
        out.write((width shr 8) and 0xFF); out.write(width and 0xFF)
        out.write(components)
        for (c in 1..components) {
            out.write(c); out.write(0x11); out.write(0)
        }
        // EOI
        out.write(0xFF); out.write(0xD9)
        file.writeBytes(out.toByteArray())
        return file
    }

    @Test
    fun `readJpegInfo parses dimensions and components from header`() {
        val jpg = createMinimalJpeg("sample.jpg", width = 1240, height = 1754, components = 3)
        val info = ScanImageHelper.readJpegInfo(jpg)
        assertEquals(1240, info.width)
        assertEquals(1754, info.height)
        assertEquals(3, info.colorComponents)
    }

    @Test
    fun `writeJpegFiles creates valid single page PDF`() {
        val p1 = createMinimalJpeg("p1.jpg", 800, 1130)
        val pdf = File(tempFolder.root, "single.pdf")
        val count = FastPdfWriter.writeJpegFiles(listOf(p1), pdf, fitToA4 = true)
        assertEquals(1, count)
        val verify = PdfVerificationManager.verify(pdf, expectedPageCount = 1, usePdfRenderer = false)
        assertTrue("Expected valid PDF but got $verify", verify is PdfVerificationResult.Valid)
        assertEquals(1, (verify as PdfVerificationResult.Valid).pageCount)
    }

    @Test
    fun `writeJpegFiles creates valid 20 page PDF with exact count and xref`() {
        val pages = (1..20).map { i -> createMinimalJpeg("p_$i.jpg", 600 + i, 900 + i) }
        val pdf = File(tempFolder.root, "batch20.pdf")
        val progressHits = mutableListOf<Int>()
        val count = FastPdfWriter.writeJpegFiles(pages, pdf, fitToA4 = true) { cur, _ ->
            progressHits.add(cur)
        }
        assertEquals(20, count)
        assertEquals(20, progressHits.size)
        val verify = PdfVerificationManager.verify(pdf, expectedPageCount = 20, usePdfRenderer = false)
        assertTrue("Expected valid 20-page PDF but got $verify", verify is PdfVerificationResult.Valid)
        assertEquals(20, (verify as PdfVerificationResult.Valid).pageCount)
        val content = pdf.readBytes().toString(StandardCharsets.ISO_8859_1)
        assertTrue(content.contains("xref"))
        assertTrue(content.contains("%%EOF"))
        assertTrue(content.contains("/Count 20"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `writeJpegFiles rejects empty list`() {
        FastPdfWriter.writeJpegFiles(emptyList(), File(tempFolder.root, "empty.pdf"))
    }

    @Test(expected = IOException::class)
    fun `writeJpegFiles rejects missing page instead of silently skipping`() {
        val p1 = createMinimalJpeg("ok.jpg", 500, 700)
        val missing = File(tempFolder.root, "missing.jpg")
        FastPdfWriter.writeJpegFiles(listOf(p1, missing), File(tempFolder.root, "out.pdf"))
    }

    @Test(expected = IOException::class)
    fun `writeJpegFiles rejects corrupted jpeg instead of silently skipping`() {
        val p1 = createMinimalJpeg("ok2.jpg", 500, 700)
        val corrupt = tempFolder.newFile("bad.jpg").apply { writeText("NOT_A_JPEG_FILE") }
        FastPdfWriter.writeJpegFiles(listOf(p1, corrupt), File(tempFolder.root, "out2.pdf"))
    }

    @Test(expected = IOException::class)
    fun `writeJpegFilesToStream propagates output stream failure`() {
        val p1 = createMinimalJpeg("s1.jpg", 500, 700)
        val failingStream = object : OutputStream() {
            var written = 0
            override fun write(b: Int) {
                written++
                if (written > 40) throw IOException("Simulated disk full")
            }
        }
        FastPdfWriter.writeJpegFilesToStream(listOf(p1), failingStream)
    }

    @Test
    fun `quad geometry and live stabilizer behave consistently`() {
        val quad = DocumentQuad.fromUnordered(
            listOf(NormPoint(0.9f, 0.9f), NormPoint(0.1f, 0.1f), NormPoint(0.1f, 0.9f), NormPoint(0.9f, 0.1f)),
            confidence = 0.9f
        )
        assertTrue(quad.isConvex())
        assertTrue(QuadMetrics.isReasonableDocument(quad))
        assertEquals(0.1f, quad.topLeft.x, 0.001f)
        assertEquals(0.9f, quad.bottomRight.x, 0.001f)

        val rotated = CoordinateMapper.rotateQuad(quad, 90)
        assertTrue(rotated.isConvex())

        val stabilizer = LiveQuadStabilizer(targetSteadyMs = 650L, cooldownMs = 1_800L, requiredSwitchFrames = 3)
        val motion = MotionEstimator()
        assertEquals(0f, motion.estimateMotion(floatArrayOf(100f, 120f)), 0.001f)
        val det = com.example.docscan.model.DetectionResult(
            quad = quad,
            confidence = 0.88f,
            isConfident = true,
            strategy = com.example.docscan.model.DetectionStrategy.CONNECTED_COMPONENTS
        )
        stabilizer.updateDetection(det, nowMs = 1000L, autoCaptureEnabled = true)
        stabilizer.updateDetection(det, nowMs = 1200L, autoCaptureEnabled = true)
        val state = stabilizer.updateDetection(det, nowMs = 1400L, autoCaptureEnabled = true)
        assertTrue(state.phase == LiveQuadStabilizer.StabilizerPhase.LOCKED)
        assertNotNull(state.displayQuad)

        val sanitized = PdfNameFormatter.sanitizeTitle("Báo cáo: Q4/2026?.pdf")
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains(":"))
        assertFalse(sanitized.endsWith(".pdf"))
    }
}
