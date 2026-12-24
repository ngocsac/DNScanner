package com.example.docscan.engine

import com.example.docscan.model.ScanFilterMode
import com.example.docscan.model.ScanPreferences
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object PdfNameFormatter {
    fun generateDefaultName(nowMs: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "DocScan_${fmt.format(Date(nowMs))}"
    }

    fun sanitizeTitle(raw: String): String {
        val cleaned = raw
            .removeSuffix(".pdf")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .take(80)
        return cleaned.ifBlank { generateDefaultName() }
    }

    fun toFileName(title: String): String = "${sanitizeTitle(title)}.pdf"
}

class ScanPreferencesRepository(private val file: File) {
    private val lock = Any()

    fun load(): ScanPreferences = synchronized(lock) {
        if (!file.exists()) return ScanPreferences()
        runCatching {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            ScanPreferences(
                defaultFilter = runCatching { ScanFilterMode.valueOf(obj.optString("defaultFilter")) }
                    .getOrDefault(ScanFilterMode.COLOR_MAGIC),
                defaultForceA4 = obj.optBoolean("defaultForceA4", true),
                defaultAutoFlatten = obj.optBoolean("defaultAutoFlatten", true),
                jpegQuality = obj.optInt("jpegQuality", 88).coerceIn(65, 96),
                maxConcurrency = obj.optInt("maxConcurrency", 2).coerceIn(1, 2),
                autoCaptureEnabled = obj.optBoolean("autoCaptureEnabled", false)
            )
        }.getOrDefault(ScanPreferences())
    }

    fun save(prefs: ScanPreferences): Result<Unit> = synchronized(lock) {
        runCatching {
            file.parentFile?.mkdirs()
            val obj = JSONObject().apply {
                put("defaultFilter", prefs.defaultFilter.name)
                put("defaultForceA4", prefs.defaultForceA4)
                put("defaultAutoFlatten", prefs.defaultAutoFlatten)
                put("jpegQuality", prefs.jpegQuality.coerceIn(65, 96))
                put("maxConcurrency", prefs.maxConcurrency.coerceIn(1, 2))
                put("autoCaptureEnabled", prefs.autoCaptureEnabled)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(obj.toString().toByteArray(StandardCharsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }
}
