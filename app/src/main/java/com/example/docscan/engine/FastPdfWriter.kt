package com.example.docscan.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Streaming PDF 1.4 writer that embeds JPEG files directly using /DCTDecode.
 *
 * Key guarantees:
 * - Zero File.readBytes(): streams JPEG bytes in small buffered chunks directly to OutputStream.
 * - Zero Bitmap decoding: reads width, height, and color components from JPEG SOF header.
 * - Exact byte offsets for every PDF object and a strictly valid xref table + trailer + %%EOF.
 * - Fail-fast validation: rejects empty lists, missing files, or corrupt JPEGs; never silently skips pages.
 */
object FastPdfWriter {

    private const val STREAM_BUFFER_SIZE = 16 * 1024
    private const val A4_WIDTH_PT = 595.28f
    private const val A4_HEIGHT_PT = 841.89f

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var byteCount: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            byteCount++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            byteCount += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()

        fun writeAscii(text: String) {
            val bytes = text.toByteArray(StandardCharsets.US_ASCII)
            write(bytes, 0, bytes.size)
        }
    }

    private data class ValidatedJpeg(
        val file: File,
        val lengthBytes: Long,
        val header: JpegHeaderInfo
    )

    fun writeJpegFiles(
        jpegFiles: List<File>,
        outputFile: File,
        fitToA4: Boolean = true,
        onPageProgress: ((currentPage: Int, totalPages: Int) -> Unit)? = null
    ): Int {
        if (jpegFiles.isEmpty()) {
            throw IllegalArgumentException("Danh sách ảnh đầu vào rỗng. Không thể tạo PDF.")
        }

        // Pre-validate every single page before writing so no page is ever silently dropped.
        val validated = jpegFiles.mapIndexed { idx, file ->
            if (!file.exists() || !file.isFile) {
                throw IOException("Thiếu tệp ảnh trang ${idx + 1}: ${file.name}")
            }
            val length = file.length()
            if (length <= 0L) {
                throw IOException("Tệp ảnh trang ${idx + 1} bị rỗng: ${file.name}")
            }
            val header = try {
                ScanImageHelper.readJpegInfo(file)
            } catch (e: Exception) {
                throw IOException("Ảnh trang ${idx + 1} không hợp lệ (${file.name}): ${e.message}", e)
            }
            ValidatedJpeg(file = file, lengthBytes = length, header = header)
        }

        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            writeValidatedToStream(validated, fos, fitToA4, onPageProgress)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        return validated.size
    }

    fun writeJpegFilesToStream(
        jpegFiles: List<File>,
        outputStream: OutputStream,
        fitToA4: Boolean = true,
        onPageProgress: ((currentPage: Int, totalPages: Int) -> Unit)? = null
    ): Int {
        if (jpegFiles.isEmpty()) {
            throw IllegalArgumentException("Danh sách ảnh đầu vào rỗng. Không thể tạo PDF.")
        }
        val validated = jpegFiles.mapIndexed { idx, file ->
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                throw IOException("Tệp ảnh trang ${idx + 1} không tồn tại hoặc rỗng: ${file.name}")
            }
            val header = try {
                ScanImageHelper.readJpegInfo(file)
            } catch (e: Exception) {
                throw IOException("Ảnh trang ${idx + 1} không hợp lệ (${file.name}): ${e.message}", e)
            }
            ValidatedJpeg(file = file, lengthBytes = file.length(), header = header)
        }
        writeValidatedToStream(validated, outputStream, fitToA4, onPageProgress)
        return validated.size
    }

    private fun writeValidatedToStream(
        pages: List<ValidatedJpeg>,
        rawOutput: OutputStream,
        fitToA4: Boolean,
        onPageProgress: ((Int, Int) -> Unit)?
    ) {
        val buffered = BufferedOutputStream(rawOutput, STREAM_BUFFER_SIZE)
        val out = CountingOutputStream(buffered)
        // Object layout:
        // 1: Catalog
        // 2: Pages
        // For each page i (0 until n):
        //   imageObjId   = 3 + i * 3
        //   contentObjId = 4 + i * 3
        //   pageObjId    = 5 + i * 3
        val totalObjects = 2 + pages.size * 3
        val offsets = LongArray(totalObjects + 1)
        val pageObjectIds = IntArray(pages.size) { 5 + it * 3 }

        // PDF Header + binary marker bytes per PDF 1.4 spec
        out.writeAscii("%PDF-1.4\n")
        out.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

        // 1: Catalog
        offsets[1] = out.byteCount
        out.writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        // 2: Pages tree
        offsets[2] = out.byteCount
        val kids = pageObjectIds.joinToString(" ") { "$it 0 R" }
        out.writeAscii("2 0 obj\n<< /Type /Pages /Kids [ $kids ] /Count ${pages.size} >>\nendobj\n")

        val buffer = ByteArray(STREAM_BUFFER_SIZE)

        pages.forEachIndexed { idx, item ->
            val imageObjId = 3 + idx * 3
            val contentObjId = 4 + idx * 3
            val pageObjId = 5 + idx * 3
            val imgW = item.header.width
            val imgH = item.header.height
            val colorSpace = when (item.header.colorComponents) {
                1 -> "/DeviceGray"
                4 -> "/DeviceCMYK"
                else -> "/DeviceRGB"
            }

            // Image XObject (streamed directly from disk without readBytes())
            offsets[imageObjId] = out.byteCount
            out.writeAscii(
                "$imageObjId 0 obj\n" +
                    "<< /Type /XObject /Subtype /Image " +
                    "/Width $imgW /Height $imgH " +
                    "/ColorSpace $colorSpace /BitsPerComponent 8 " +
                    "/Filter /DCTDecode /Length ${item.lengthBytes} >>\n" +
                    "stream\n"
            )

            var streamedBytes = 0L
            FileInputStream(item.file).use { ins ->
                while (true) {
                    val read = ins.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    streamedBytes += read
                }
            }
            if (streamedBytes != item.lengthBytes) {
                throw IOException(
                    "Kích thước luồng JPEG trang ${idx + 1} không khớp (ghi $streamedBytes / mong đợi ${item.lengthBytes})."
                )
            }
            out.writeAscii("\nendstream\nendobj\n")

            // Compute page dimensions and image draw transform
            val geom = if (fitToA4) {
                val isLandscape = imgW > imgH
                val pw = if (isLandscape) A4_HEIGHT_PT else A4_WIDTH_PT
                val ph = if (isLandscape) A4_WIDTH_PT else A4_HEIGHT_PT
                val scale = minOf(pw / imgW.toFloat(), ph / imgH.toFloat())
                val dw = imgW * scale
                val dh = imgH * scale
                floatArrayOf(pw, ph, dw, dh, (pw - dw) * 0.5f, (ph - dh) * 0.5f)
            } else {
                val pw = imgW.toFloat()
                val ph = imgH.toFloat()
                floatArrayOf(pw, ph, pw, ph, 0f, 0f)
            }
            val pageW = geom[0]
            val pageH = geom[1]
            val drawW = geom[2]
            val drawH = geom[3]
            val drawX = geom[4]
            val drawY = geom[5]

            val contentStream = String.format(
                Locale.US,
                "q\n%.2f 0 0 %.2f %.2f %.2f cm\n/Im0 Do\nQ\n",
                drawW, drawH, drawX, drawY
            )
            val contentBytes = contentStream.toByteArray(StandardCharsets.US_ASCII)

            // Content Stream Object
            offsets[contentObjId] = out.byteCount
            out.writeAscii(
                "$contentObjId 0 obj\n" +
                    "<< /Length ${contentBytes.size} >>\n" +
                    "stream\n"
            )
            out.write(contentBytes, 0, contentBytes.size)
            out.writeAscii("endstream\nendobj\n")

            // Page Object
            offsets[pageObjId] = out.byteCount
            val mediaBox = String.format(Locale.US, "[0 0 %.2f %.2f]", pageW, pageH)
            out.writeAscii(
                "$pageObjId 0 obj\n" +
                    "<< /Type /Page /Parent 2 0 R " +
                    "/MediaBox $mediaBox " +
                    "/Resources << /XObject << /Im0 $imageObjId 0 R >> >> " +
                    "/Contents $contentObjId 0 R >>\n" +
                    "endobj\n"
            )

            onPageProgress?.invoke(idx + 1, pages.size)
        }

        // Cross-reference table
        val xrefOffset = out.byteCount
        out.writeAscii("xref\n0 ${totalObjects + 1}\n")
        out.writeAscii("0000000000 65535 f \n")
        for (id in 1..totalObjects) {
            out.writeAscii(String.format(Locale.US, "%010d 00000 n \n", offsets[id]))
        }

        // Trailer
        out.writeAscii(
            "trailer\n" +
                "<< /Size ${totalObjects + 1} /Root 1 0 R >>\n" +
                "startxref\n" +
                "$xrefOffset\n" +
                "%%EOF\n"
        )
        buffered.flush()
    }
}
