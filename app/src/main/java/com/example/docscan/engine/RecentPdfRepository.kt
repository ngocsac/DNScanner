package com.example.docscan.engine

import android.content.Context
import com.example.docscan.model.RecentPdfItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * Durable PDF library repository stored in internal filesDir/recent_pdfs/.
 *
 * CRITICAL SAFETY GUARANTEE:
 * - NO MAX_ITEMS limit.
 * - NEVER auto-deletes older PDFs regardless of library size.
 * - Only deletes a PDF file when the user explicitly calls deletePdf().
 * - Never records a broken or missing path in metadata.
 */
class RecentPdfRepository(val storageDir: File) {

    constructor(context: Context) : this(File(context.filesDir, "recent_pdfs"))

    private val lock = Any()
    private val indexFile = File(storageDir, "library.json")

    init {
        storageDir.mkdirs()
    }

    fun targetPdfFile(fileName: String): File = File(storageDir, fileName)

    fun listPdfs(): List<RecentPdfItem> = synchronized(lock) {
        if (!indexFile.exists()) return emptyList()
        val items = runCatching { decodeIndex(indexFile.readText(StandardCharsets.UTF_8)) }
            .getOrDefault(emptyList())
        items.filter { item ->
            val f = File(item.filePath)
            f.exists() && f.length() > 0L
        }.sortedByDescending { it.createdAtMs }
    }

    fun addOrUpdatePdf(item: RecentPdfItem): Result<RecentPdfItem> = synchronized(lock) {
        runCatching {
            val file = File(item.filePath)
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                throw IllegalStateException("Không thể thêm vào thư viện: tệp PDF không tồn tại hoặc rỗng.")
            }
            val current = if (indexFile.exists()) {
                runCatching { decodeIndex(indexFile.readText(StandardCharsets.UTF_8)) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            // Append/update WITHOUT truncating or deleting any older PDF!
            val updated = listOf(item) + current.filterNot { it.id == item.id || it.filePath == item.filePath }
            persistIndex(updated)
            item
        }
    }

    /**
     * Explicitly renames a PDF entry title in metadata while preserving the file safely.
     */
    fun renamePdf(id: String, newTitle: String): Result<Unit> = synchronized(lock) {
        runCatching {
            val clean = PdfNameFormatter.sanitizeTitle(newTitle)
            val current = if (indexFile.exists()) {
                runCatching { decodeIndex(indexFile.readText(StandardCharsets.UTF_8)) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val updated = current.map { if (it.id == id) it.copy(title = clean) else it }
            persistIndex(updated).getOrThrow()
        }
    }

    /**
     * ONLY called when the user explicitly confirms deletion of a specific PDF.
     */
    fun deletePdf(id: String): Boolean = synchronized(lock) {
        val current = if (indexFile.exists()) {
            runCatching { decodeIndex(indexFile.readText(StandardCharsets.UTF_8)) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val target = current.firstOrNull { it.id == id } ?: return false
        runCatching { File(target.filePath).delete() }
        runCatching { target.thumbnailPath?.let { File(it).delete() } }
        val updated = current.filterNot { it.id == id }
        persistIndex(updated).isSuccess
    }

    private fun persistIndex(items: List<RecentPdfItem>): Result<Unit> = runCatching {
        storageDir.mkdirs()
        val tmp = File(storageDir, "library.json.tmp")
        val json = encodeIndex(items)
        FileOutputStream(tmp).use { out ->
            out.write(json.toByteArray(StandardCharsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (indexFile.exists()) indexFile.delete()
        if (!tmp.renameTo(indexFile)) {
            tmp.copyTo(indexFile, overwrite = true)
            tmp.delete()
        }
        if (!indexFile.exists() || indexFile.length() <= 0L) {
            throw IllegalStateException("Không ghi được danh mục thư viện PDF.")
        }
    }

    private fun encodeIndex(items: List<RecentPdfItem>): String {
        val arr = JSONArray()
        for (item in items) {
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("title", item.title)
            obj.put("filePath", item.filePath)
            obj.put("pageCount", item.pageCount)
            obj.put("fileSizeBytes", item.fileSizeBytes)
            obj.put("createdAtMs", item.createdAtMs)
            obj.put("thumbnailPath", item.thumbnailPath ?: JSONObject.NULL)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun decodeIndex(json: String): List<RecentPdfItem> {
        val arr = JSONArray(json)
        val out = mutableListOf<RecentPdfItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out += RecentPdfItem(
                id = obj.getString("id"),
                title = obj.optString("title", "DocScan"),
                filePath = obj.getString("filePath"),
                pageCount = obj.optInt("pageCount", 0),
                fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                createdAtMs = obj.optLong("createdAtMs", 0L),
                thumbnailPath = if (obj.has("thumbnailPath") && !obj.isNull("thumbnailPath")) {
                    obj.optString("thumbnailPath").takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            )
        }
        return out
    }
}
