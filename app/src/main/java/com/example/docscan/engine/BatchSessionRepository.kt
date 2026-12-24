package com.example.docscan.engine

import android.content.Context
import com.example.docscan.model.BatchPage
import com.example.docscan.model.BatchPageStatus
import com.example.docscan.model.BatchSessionMetadata
import com.example.docscan.model.BatchSessionPhase
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import com.example.docscan.model.ScanFilterMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Persistent, crash-safe Batch Session storage rooted in internal filesDir (NEVER cacheDir).
 *
 * Layout:
 *   filesDir/scan_sessions/session_<id>/
 *     session.json
 *     raw/
 *     processed/
 *     thumbnails/
 *     export/
 */
class BatchSessionRepository(private val rootDir: File) {

    constructor(context: Context) : this(File(context.filesDir, "scan_sessions"))

    private val lock = Any()

    init {
        rootDir.mkdirs()
    }

    fun sessionDir(sessionId: String): File = File(rootDir, "session_$sessionId")
    fun rawDir(sessionId: String): File = File(sessionDir(sessionId), "raw").apply { mkdirs() }
    fun processedDir(sessionId: String): File = File(sessionDir(sessionId), "processed").apply { mkdirs() }
    fun thumbnailsDir(sessionId: String): File = File(sessionDir(sessionId), "thumbnails").apply { mkdirs() }
    fun exportDir(sessionId: String): File = File(sessionDir(sessionId), "export").apply { mkdirs() }
    private fun metadataFile(sessionId: String): File = File(sessionDir(sessionId), "session.json")

    fun createRawFile(sessionId: String, pageId: String): File = File(rawDir(sessionId), "${pageId}_raw.jpg")
    fun createProcessedFile(sessionId: String, pageId: String, revision: Int): File =
        File(processedDir(sessionId), "${pageId}_r${revision}.jpg")
    fun createThumbnailFile(sessionId: String, pageId: String, revision: Int): File =
        File(thumbnailsDir(sessionId), "${pageId}_r${revision}_thumb.jpg")
    fun createTempExportFile(sessionId: String, baseName: String): File =
        File(exportDir(sessionId), "${baseName}.tmp.pdf")

    fun createNewSession(defaultPdfName: String = ""): BatchSessionMetadata = synchronized(lock) {
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val now = System.currentTimeMillis()
        sessionDir(id).mkdirs()
        rawDir(id); processedDir(id); thumbnailsDir(id); exportDir(id)
        val session = BatchSessionMetadata(
            sessionId = id,
            createdAtMs = now,
            updatedAtMs = now,
            phase = BatchSessionPhase.ACTIVE,
            defaultPdfName = defaultPdfName,
            pages = emptyList()
        )
        saveSession(session)
        session
    }

    fun saveSession(session: BatchSessionMetadata): Result<Unit> = synchronized(lock) {
        runCatching {
            val dir = sessionDir(session.sessionId)
            dir.mkdirs()
            val target = metadataFile(session.sessionId)
            val tmp = File(dir, "session.json.tmp")
            val payload = encodeSession(session.copy(updatedAtMs = System.currentTimeMillis()))
            FileOutputStream(tmp).use { out ->
                out.write(payload.toByteArray(StandardCharsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            if (!target.exists() || target.length() <= 0L) {
                throw IllegalStateException("Không thể ghi metadata phiên quét an toàn.")
            }
        }
    }

    /**
     * Loads and sanitizes the most recent recoverable session (ACTIVE, EXPORTING, or FAILED_EXPORT).
     * Never crashes on corrupted metadata or missing files; marks broken pages as FAILED.
     */
    fun recoverLatestSession(): BatchSessionMetadata? = synchronized(lock) {
        val dirs = rootDir.listFiles { f -> f.isDirectory && f.name.startsWith("session_") }
            ?: return null
        val candidates = dirs.mapNotNull { dir ->
            val metaFile = File(dir, "session.json")
            if (!metaFile.exists()) return@mapNotNull null
            runCatching {
                val json = metaFile.readText(StandardCharsets.UTF_8)
                decodeSession(json)
            }.getOrNull()
        }
        val latest = candidates
            .filter { it.phase != BatchSessionPhase.EXPORTED }
            .maxByOrNull { it.updatedAtMs }
            ?: return null

        val sanitizedPages = latest.pages
            .sortedBy { it.orderIndex }
            .mapIndexed { idx, page -> sanitizeRecoveredPage(page.copy(orderIndex = idx)) }

        val recoveredPhase = if (latest.phase == BatchSessionPhase.EXPORTING) {
            // App died mid-export: keep all images intact and let user verify/retry safely
            BatchSessionPhase.FAILED_EXPORT
        } else {
            latest.phase
        }

        val recovered = latest.copy(
            phase = recoveredPhase,
            lastError = if (latest.phase == BatchSessionPhase.EXPORTING) {
                "Quá trình xuất PDF trước đó bị gián đoạn. Ảnh gốc vẫn được giữ an toàn."
            } else {
                latest.lastError
            },
            pages = sanitizedPages
        )
        saveSession(recovered)
        recovered
    }

    fun loadSession(sessionId: String): BatchSessionMetadata? = synchronized(lock) {
        val file = metadataFile(sessionId)
        if (!file.exists()) return null
        runCatching { decodeSession(file.readText(StandardCharsets.UTF_8)) }.getOrNull()
    }

    /**
     * Cleans up a session directory ONLY when explicitly requested by user cancel
     * or AFTER verified PDF export and library update succeed.
     */
    fun clearSession(sessionId: String): Boolean = synchronized(lock) {
        val dir = sessionDir(sessionId)
        if (!dir.exists()) return true
        dir.deleteRecursively()
    }

    /**
     * Cleans up only sessions durably marked EXPORTED from previous runs.
     */
    fun pruneExportedSessions(): Int = synchronized(lock) {
        val dirs = rootDir.listFiles { f -> f.isDirectory && f.name.startsWith("session_") }
            ?: return 0
        var removed = 0
        for (dir in dirs) {
            val metaFile = File(dir, "session.json")
            val session = if (metaFile.exists()) {
                runCatching { decodeSession(metaFile.readText(StandardCharsets.UTF_8)) }.getOrNull()
            } else {
                null
            }
            if (session != null && session.phase == BatchSessionPhase.EXPORTED) {
                if (dir.deleteRecursively()) removed++
            }
        }
        removed
    }

    fun deletePageFiles(page: BatchPage) {
        runCatching { if (page.rawPath.isNotBlank()) File(page.rawPath).delete() }
        runCatching { page.processedPath?.let { File(it).delete() } }
        runCatching { page.thumbnailPath?.let { File(it).delete() } }
    }

    private fun sanitizeRecoveredPage(page: BatchPage): BatchPage {
        val rawExists = page.rawPath.isNotBlank() && File(page.rawPath).let { it.exists() && it.length() > 0L }
        val processedExists = !page.processedPath.isNullOrBlank() &&
            File(page.processedPath).let { it.exists() && it.length() > 0L }
        val thumbExists = !page.thumbnailPath.isNullOrBlank() &&
            File(page.thumbnailPath).let { it.exists() && it.length() > 0L }

        return when {
            !rawExists -> page.copy(
                status = BatchPageStatus.FAILED,
                processedPath = null,
                thumbnailPath = null,
                errorMessage = "Không tìm thấy ảnh gốc trên thiết bị."
            )
            page.status == BatchPageStatus.PROCESSING ||
                page.status == BatchPageStatus.RECEIVING ||
                page.status == BatchPageStatus.EXPORTING -> page.copy(
                status = BatchPageStatus.QUEUED,
                thumbnailPath = if (thumbExists) page.thumbnailPath else null,
                processedPath = if (processedExists) page.processedPath else null,
                errorMessage = null
            )
            page.status == BatchPageStatus.PROCESSED && !processedExists -> page.copy(
                status = BatchPageStatus.QUEUED,
                processedPath = null,
                thumbnailPath = if (thumbExists) page.thumbnailPath else null,
                errorMessage = null
            )
            else -> page.copy(
                thumbnailPath = if (thumbExists) page.thumbnailPath else null,
                processedPath = if (processedExists) page.processedPath else null
            )
        }
    }

    private fun encodeSession(session: BatchSessionMetadata): String {
        val obj = JSONObject()
        obj.put("schemaVersion", session.schemaVersion)
        obj.put("sessionId", session.sessionId)
        obj.put("createdAtMs", session.createdAtMs)
        obj.put("updatedAtMs", session.updatedAtMs)
        obj.put("phase", session.phase.name)
        obj.put("defaultPdfName", session.defaultPdfName)
        obj.put("lastExportTempPath", session.lastExportTempPath ?: JSONObject.NULL)
        obj.put("lastExportFinalPath", session.lastExportFinalPath ?: JSONObject.NULL)
        obj.put("lastError", session.lastError ?: JSONObject.NULL)

        val arr = JSONArray()
        for (p in session.pages) {
            val po = JSONObject()
            po.put("id", p.id)
            po.put("orderIndex", p.orderIndex)
            po.put("rawPath", p.rawPath)
            po.put("processedPath", p.processedPath ?: JSONObject.NULL)
            po.put("thumbnailPath", p.thumbnailPath ?: JSONObject.NULL)
            po.put("status", p.status.name)
            po.put("errorMessage", p.errorMessage ?: JSONObject.NULL)
            po.put("receivedAtMs", p.receivedAtMs)
            po.put("updatedAtMs", p.updatedAtMs)
            po.put("rotationDegrees", p.rotationDegrees)
            po.put("filterMode", p.filterMode.name)
            po.put("quadAutoDetected", p.quadAutoDetected)
            po.put("userConfirmedRaw", p.userConfirmedRaw)
            po.put("autoFlatten", p.autoFlatten)
            po.put("forceA4", p.forceA4)
            po.put("widthPx", p.widthPx)
            po.put("heightPx", p.heightPx)
            po.put("fileSizeBytes", p.fileSizeBytes)
            po.put("sourceUri", p.sourceUri ?: JSONObject.NULL)
            po.put("revision", p.revision)
            if (p.quad != null) {
                val qo = JSONObject()
                qo.put("tlx", p.quad.topLeft.x.toDouble())
                qo.put("tly", p.quad.topLeft.y.toDouble())
                qo.put("trx", p.quad.topRight.x.toDouble())
                qo.put("try", p.quad.topRight.y.toDouble())
                qo.put("brx", p.quad.bottomRight.x.toDouble())
                qo.put("bry", p.quad.bottomRight.y.toDouble())
                qo.put("blx", p.quad.bottomLeft.x.toDouble())
                qo.put("bly", p.quad.bottomLeft.y.toDouble())
                qo.put("conf", p.quad.confidence.toDouble())
                po.put("quad", qo)
            }
            arr.put(po)
        }
        obj.put("pages", arr)
        return obj.toString()
    }

    private fun decodeSession(json: String): BatchSessionMetadata {
        val obj = JSONObject(json)
        val arr = obj.optJSONArray("pages") ?: JSONArray()
        val pages = mutableListOf<BatchPage>()
        for (i in 0 until arr.length()) {
            val po = arr.optJSONObject(i) ?: continue
            val qo = po.optJSONObject("quad")
            val quad = qo?.let {
                DocumentQuad(
                    topLeft = NormPoint(it.getDouble("tlx").toFloat(), it.getDouble("tly").toFloat()),
                    topRight = NormPoint(it.getDouble("trx").toFloat(), it.getDouble("try").toFloat()),
                    bottomRight = NormPoint(it.getDouble("brx").toFloat(), it.getDouble("bry").toFloat()),
                    bottomLeft = NormPoint(it.getDouble("blx").toFloat(), it.getDouble("bly").toFloat()),
                    confidence = it.optDouble("conf", 0.0).toFloat()
                ).clamped()
            }
            pages += BatchPage(
                id = po.getString("id"),
                orderIndex = po.optInt("orderIndex", i),
                rawPath = po.optString("rawPath", ""),
                processedPath = po.optNullableString("processedPath"),
                thumbnailPath = po.optNullableString("thumbnailPath"),
                status = runCatching { BatchPageStatus.valueOf(po.optString("status")) }
                    .getOrDefault(BatchPageStatus.QUEUED),
                errorMessage = po.optNullableString("errorMessage"),
                receivedAtMs = po.optLong("receivedAtMs", 0L),
                updatedAtMs = po.optLong("updatedAtMs", 0L),
                rotationDegrees = po.optInt("rotationDegrees", 0),
                filterMode = runCatching { ScanFilterMode.valueOf(po.optString("filterMode")) }
                    .getOrDefault(ScanFilterMode.COLOR_MAGIC),
                quad = quad,
                quadAutoDetected = po.optBoolean("quadAutoDetected", false),
                userConfirmedRaw = po.optBoolean("userConfirmedRaw", false),
                autoFlatten = po.optBoolean("autoFlatten", true),
                forceA4 = po.optBoolean("forceA4", true),
                widthPx = po.optInt("widthPx", 0),
                heightPx = po.optInt("heightPx", 0),
                fileSizeBytes = po.optLong("fileSizeBytes", 0L),
                sourceUri = po.optNullableString("sourceUri"),
                revision = po.optInt("revision", 1)
            )
        }
        return BatchSessionMetadata(
            sessionId = obj.getString("sessionId"),
            createdAtMs = obj.optLong("createdAtMs", 0L),
            updatedAtMs = obj.optLong("updatedAtMs", 0L),
            phase = runCatching { BatchSessionPhase.valueOf(obj.optString("phase")) }
                .getOrDefault(BatchSessionPhase.ACTIVE),
            defaultPdfName = obj.optString("defaultPdfName", ""),
            lastExportTempPath = obj.optNullableString("lastExportTempPath"),
            lastExportFinalPath = obj.optNullableString("lastExportFinalPath"),
            lastError = obj.optNullableString("lastError"),
            schemaVersion = obj.optInt("schemaVersion", 1),
            pages = pages
        )
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val s = optString(key)
        return s.takeIf { it.isNotEmpty() }
    }
}
