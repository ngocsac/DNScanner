package com.example.docscan.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class JpegHeaderInfo(
    val width: Int,
    val height: Int,
    val colorComponents: Int
)

/**
 * Low-memory image I/O helper: EXIF orientation normalization, bounded decoding,
 * safe JPEG writing with post-write verification, thumbnails, and zero-Bitmap JPEG header parsing.
 */
object ScanImageHelper {

    const val DEFAULT_MAX_DECODE_EDGE = 2400
    const val THUMBNAIL_MAX_EDGE = 420
    private const val COPY_BUFFER_SIZE = 16 * 1024

    /**
     * Copies content from a Uri directly to a persistent destination file using streaming.
     * Verifies the destination file is non-empty and readable as an image.
     */
    fun copyUriToFile(context: Context, uri: Uri, destFile: File): Result<Long> {
        return runCatching {
            destFile.parentFile?.mkdirs()
            val tempFile = File(destFile.parentFile, "${destFile.name}.part")
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Không mở được ảnh nguồn từ URI.")
            var bytesWritten = 0L
            try {
                input.use { ins ->
                    FileOutputStream(tempFile).use { outs ->
                        val buffer = ByteArray(COPY_BUFFER_SIZE)
                        while (true) {
                            val read = ins.read(buffer)
                            if (read <= 0) break
                            outs.write(buffer, 0, read)
                            bytesWritten += read
                        }
                        outs.flush()
                        runCatching { outs.fd.sync() }
                    }
                }
                if (bytesWritten <= 0L || !tempFile.exists() || tempFile.length() <= 0L) {
                    throw IllegalStateException("Tệp ảnh sao chép bị rỗng.")
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(tempFile.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    throw IllegalStateException("Định dạng ảnh không hợp lệ hoặc bị hỏng.")
                }
                if (destFile.exists()) destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
                if (!destFile.exists() || destFile.length() <= 0L) {
                    throw IllegalStateException("Không xác minh được ảnh gốc sau khi lưu.")
                }
                destFile.length()
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }
        }
    }

    /**
     * Reads EXIF orientation degrees (0, 90, 180, 270) from a local file safely.
     */
    fun readExifRotationDegrees(file: File): Int {
        return runCatching {
            FileInputStream(file).use { readExifRotationDegrees(it) }
        }.getOrDefault(0)
    }

    fun readExifRotationDegrees(stream: InputStream): Int {
        return runCatching {
            val exif = ExifInterface(stream)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_TRANSPOSE -> 90
                ExifInterface.ORIENTATION_ROTATE_180,
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
                ExifInterface.ORIENTATION_ROTATE_270,
                ExifInterface.ORIENTATION_TRANSVERSE -> 270
                else -> 0
            }
        }.getOrDefault(0)
    }

    /**
     * Decodes a local image file upright (EXIF applied) with strict max-edge memory bounds.
     */
    fun decodeSampledUpright(
        file: File,
        maxEdge: Int = DEFAULT_MAX_DECODE_EDGE,
        extraRotationDegrees: Int = 0
    ): Bitmap {
        if (!file.exists() || file.length() <= 0L) {
            throw IllegalStateException("Không tìm thấy tệp ảnh: ${file.name}")
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Không đọc được kích thước ảnh: ${file.name}")
        }

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = BitmapFactory.decodeFile(file.absolutePath, opts)
            ?: throw IllegalStateException("Không giải mã được ảnh: ${file.name}")

        val exifDeg = readExifRotationDegrees(file)
        val totalDeg = ((exifDeg + extraRotationDegrees) % 360 + 360) % 360
        if (totalDeg != 0) {
            val matrix = Matrix().apply { postRotate(totalDeg.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
                bitmap = rotated
            }
        }

        val longest = max(bitmap.width, bitmap.height)
        if (longest > maxEdge) {
            val scale = maxEdge.toFloat() / longest
            val newW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val newH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, newW, newH, true)
            if (scaled !== bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }
        return bitmap
    }

    /**
     * Scales a bitmap down for fast edge detection without mutating or recycling the source.
     */
    fun createDetectionCopy(source: Bitmap, maxDim: Int = DocumentDetector.ANALYSIS_MAX_DIM): Bitmap {
        val longest = max(source.width, source.height)
        if (longest <= maxDim) return source
        val scale = maxDim.toFloat() / longest
        val w = (source.width * scale).roundToInt().coerceAtLeast(32)
        val h = (source.height * scale).roundToInt().coerceAtLeast(32)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    /**
     * Safely writes a JPEG to disk via temp file + sync + atomic rename and verifies JPEG SOI marker.
     */
    fun saveJpegVerified(bitmap: Bitmap, destFile: File, quality: Int = 88): Result<Long> {
        return runCatching {
            destFile.parentFile?.mkdirs()
            val tempFile = File(destFile.parentFile, "${destFile.name}.tmp")
            try {
                FileOutputStream(tempFile).use { outs ->
                    val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 100), outs)
                    if (!ok) {
                        throw IllegalStateException("Nén JPEG thất bại cho ${destFile.name}")
                    }
                    outs.flush()
                    runCatching { outs.fd.sync() }
                }
                if (!isValidJpegFile(tempFile)) {
                    throw IllegalStateException("Ảnh JPEG sau khi lưu không hợp lệ: ${destFile.name}")
                }
                if (destFile.exists()) destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
                if (!isValidJpegFile(destFile)) {
                    throw IllegalStateException("Xác minh tệp JPEG thất bại: ${destFile.name}")
                }
                destFile.length()
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }
        }
    }

    fun saveThumbnailVerified(source: Bitmap, destFile: File, maxEdge: Int = THUMBNAIL_MAX_EDGE): Result<Long> {
        val longest = max(source.width, source.height)
        val thumb = if (longest > maxEdge) {
            val scale = maxEdge.toFloat() / longest
            val w = (source.width * scale).roundToInt().coerceAtLeast(1)
            val h = (source.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, w, h, true)
        } else {
            source
        }
        return try {
            saveJpegVerified(thumb, destFile, quality = 80)
        } finally {
            if (thumb !== source && !thumb.isRecycled) {
                thumb.recycle()
            }
        }
    }

    fun calculateInSampleSize(srcW: Int, srcH: Int, maxEdge: Int): Int {
        var inSampleSize = 1
        val longest = max(srcW, srcH)
        while ((longest / inSampleSize) > maxEdge * 1.6f) {
            inSampleSize *= 2
        }
        return max(1, inSampleSize)
    }

    /**
     * Checks SOI (FF D8) and minimum size without decoding pixel buffers.
     */
    fun isValidJpegFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 4L) return false
        return runCatching {
            FileInputStream(file).use { ins ->
                val b0 = ins.read()
                val b1 = ins.read()
                b0 == 0xFF && b1 == 0xD8
            }
        }.getOrDefault(false)
    }

    /**
     * Reads JPEG width, height, and color components directly from SOF markers in streaming fashion.
     * NEVER loads the full JPEG into RAM or decodes it into a Bitmap.
     */
    fun readJpegInfo(file: File): JpegHeaderInfo {
        if (!file.exists() || file.length() < 4L) {
            throw IllegalArgumentException("Tệp JPEG không tồn tại hoặc quá nhỏ: ${file.name}")
        }
        BufferedInputStream(FileInputStream(file), 8192).use { ins ->
            val b0 = ins.read()
            val b1 = ins.read()
            if (b0 != 0xFF || b1 != 0xD8) {
                throw IllegalArgumentException("Tệp không có header JPEG hợp lệ: ${file.name}")
            }
            while (true) {
                var markerPrefix = ins.read()
                if (markerPrefix == -1) break
                if (markerPrefix != 0xFF) continue
                var marker = ins.read()
                while (marker == 0xFF) {
                    marker = ins.read()
                }
                if (marker == -1 || marker == 0xD9 || marker == 0xDA) break
                // Standalone markers without length
                if (marker == 0x01 || marker in 0xD0..0xD7) continue

                val lenHi = ins.read()
                val lenLo = ins.read()
                if (lenHi == -1 || lenLo == -1) break
                val segLen = (lenHi shl 8) or lenLo
                if (segLen < 2) break

                // SOF0..SOF3, SOF5..SOF7, SOF9..SOF11, SOF13..SOF15 contain dimensions
                if (marker in listOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)) {
                    val precision = ins.read()
                    val hHi = ins.read(); val hLo = ins.read()
                    val wHi = ins.read(); val wLo = ins.read()
                    val components = ins.read()
                    if (precision == -1 || hHi == -1 || hLo == -1 || wHi == -1 || wLo == -1 || components == -1) {
                        throw IllegalArgumentException("Header SOF bị cắt cụt trong ${file.name}")
                    }
                    val height = (hHi shl 8) or hLo
                    val width = (wHi shl 8) or wLo
                    if (width <= 0 || height <= 0 || components !in listOf(1, 3, 4)) {
                        throw IllegalArgumentException("Thông số JPEG không hợp lệ (${width}x$height, $components kênh) trong ${file.name}")
                    }
                    return JpegHeaderInfo(width = width, height = height, colorComponents = components)
                } else {
                    var toSkip = (segLen - 2).toLong()
                    while (toSkip > 0L) {
                        val skipped = ins.skip(toSkip)
                        if (skipped <= 0L) {
                            if (ins.read() == -1) {
                                throw IllegalArgumentException("Tệp JPEG bị cắt cụt: ${file.name}")
                            }
                            toSkip -= 1L
                        } else {
                            toSkip -= skipped
                        }
                    }
                }
            }
            throw IllegalArgumentException("Không tìm thấy thông tin kích thước JPEG (SOF) trong ${file.name}")
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.0f KB", kb)
        val mb = kb / 1024.0
        return String.format("%.2f MB", mb)
    }

    fun computeA4FitSize(imgW: Int, imgH: Int): Pair<Float, Float> {
        val a4W = 595.28f
        val a4H = 841.89f
        val landscape = imgW > imgH
        val pageW = if (landscape) a4H else a4W
        val pageH = if (landscape) a4W else a4H
        val scale = min(pageW / max(1, imgW), pageH / max(1, imgH))
        return Pair(imgW * scale, imgH * scale)
    }
}
