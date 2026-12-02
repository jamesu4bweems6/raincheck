package cn.raincheck.android.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import cn.raincheck.core.CheckInHistoryEntry
import cn.raincheck.core.CredentialSanitizer
import cn.raincheck.core.ExportReport
import cn.raincheck.core.HistoryEntryExportReport
import cn.raincheck.core.HistoryExportReport
import cn.raincheck.core.SignResult
import cn.raincheck.core.formatIso8601Utc
import cn.raincheck.core.nowMillis
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * 脱敏安全报告导出器（与 iOS 3 套 JSON 导出格式 100% 对齐）。
 *
 * 支持：
 * 1. 当前批次脱敏导出：[ExportReport] -> `raincheck-report-<ms>.json`
 * 2. 单条历史脱敏导出：[HistoryEntryExportReport] -> `raincheck-history-<createdAtMs>-<safeIdPrefix8>.json`
 * 3. 全量历史脱敏导出：[HistoryExportReport] -> `raincheck-history-all-<ms>.json`
 *
 * 安全约束：
 * - 严格写入内部 `cacheDir/reports/`，绝不落盘到外部公共存储；
 * - 强制剥离 `refreshedAccount` 并将所有消息、URL、片段经 [CredentialSanitizer] 脱敏；
 * - 每次导出后自动清理旧缓存文件（最多保留 [MAX_CACHED_REPORTS] = 20 份）；
 * - 通过 `FileProvider` 临时授权 URI 调用系统分享面板。
 */
object ReportExporter {

    const val REPORTS_SUBDIR = "reports"
    const val MAX_CACHED_REPORTS = 20

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    // ------------------------------------------------------------------ 纯 JVM JSON 序列化

    fun encodeCurrentBatchReport(
        ticketSummary: String?,
        dryRun: Boolean,
        results: List<SignResult>,
        exportedAtMs: Long = nowMillis(),
    ): String {
        val safeSummary = ticketSummary?.let { raw ->
            val urlSafe = if (raw.contains("://")) {
                CredentialSanitizer.sanitizeDiagnosticURL(raw)
            } else {
                raw
            }
            CredentialSanitizer.sanitizeDiagnosticSnippet(urlSafe, maxLength = 240)
        }
        val report = ExportReport(
            exportedAt = formatIso8601Utc(exportedAtMs),
            ticketSummary = safeSummary,
            dryRun = dryRun,
            results = results.map { it.withoutCredentials() },
        )
        return json.encodeToString(ExportReport.serializer(), report)
    }

    fun encodeHistoryEntryReport(
        entry: CheckInHistoryEntry,
        exportedAtMs: Long = nowMillis(),
    ): String {
        val report = HistoryEntryExportReport(
            exportedAt = formatIso8601Utc(exportedAtMs),
            entry = entry,
        )
        return json.encodeToString(HistoryEntryExportReport.serializer(), report)
    }

    fun encodeAllHistoryReport(
        entries: List<CheckInHistoryEntry>,
        exportedAtMs: Long = nowMillis(),
    ): String {
        val report = HistoryExportReport(
            exportedAt = formatIso8601Utc(exportedAtMs),
            totalEntries = entries.size,
            entries = entries,
        )
        return json.encodeToString(HistoryExportReport.serializer(), report)
    }

    // ------------------------------------------------------------------ 目录落盘（JVM 可直接单测）

    fun exportCurrentBatchToDir(
        reportsDir: File,
        ticketSummary: String?,
        dryRun: Boolean,
        results: List<SignResult>,
        exportedAtMs: Long = nowMillis(),
    ): File {
        val text = encodeCurrentBatchReport(
            ticketSummary = ticketSummary,
            dryRun = dryRun,
            results = results,
            exportedAtMs = exportedAtMs,
        )
        val filename = "raincheck-report-$exportedAtMs.json"
        return writeReportFile(reportsDir, filename, text)
    }

    fun exportHistoryEntryToDir(
        reportsDir: File,
        entry: CheckInHistoryEntry,
        exportedAtMs: Long = nowMillis(),
    ): File {
        val text = encodeHistoryEntryReport(entry = entry, exportedAtMs = exportedAtMs)
        val filteredId = entry.id.filter { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-'
        }.take(8)
        val safeIdPrefix = filteredId.ifEmpty { "entry" }
        val filename = "raincheck-history-${entry.createdAtMs}-$safeIdPrefix.json"
        return writeReportFile(reportsDir, filename, text)
    }

    fun exportAllHistoryToDir(
        reportsDir: File,
        entries: List<CheckInHistoryEntry>,
        exportedAtMs: Long = nowMillis(),
    ): File {
        val text = encodeAllHistoryReport(entries = entries, exportedAtMs = exportedAtMs)
        val filename = "raincheck-history-all-$exportedAtMs.json"
        return writeReportFile(reportsDir, filename, text)
    }

    // ------------------------------------------------------------------ Android Context 便捷入口

    fun reportsDir(context: Context): File =
        File(context.applicationContext.cacheDir, REPORTS_SUBDIR)

    fun exportCurrentBatch(
        context: Context,
        ticketSummary: String?,
        dryRun: Boolean,
        results: List<SignResult>,
    ): File = exportCurrentBatchToDir(
        reportsDir = reportsDir(context),
        ticketSummary = ticketSummary,
        dryRun = dryRun,
        results = results,
    )

    fun exportHistoryEntry(
        context: Context,
        entry: CheckInHistoryEntry,
    ): File = exportHistoryEntryToDir(
        reportsDir = reportsDir(context),
        entry = entry,
    )

    fun exportAllHistory(
        context: Context,
        entries: List<CheckInHistoryEntry>,
    ): File = exportAllHistoryToDir(
        reportsDir = reportsDir(context),
        entries = entries,
    )

    fun createShareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "RainCheck 脱敏签到报告 (${file.name})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "分享脱敏签到报告")
    }

    fun pruneOldReports(
        dir: File,
        maxReports: Int = MAX_CACHED_REPORTS,
        keepFile: File? = null,
    ) {
        val cap = maxOf(1, maxReports)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= cap) return
        val keepPath = keepFile?.absolutePath
        val others = files
            .filter { it.absolutePath != keepPath }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
        val allowedOthers = if (keepPath != null && files.any { it.absolutePath == keepPath }) cap - 1 else cap
        others.drop(maxOf(0, allowedOthers)).forEach { runCatching { it.delete() } }
    }

    private fun writeReportFile(reportsDir: File, filename: String, content: String): File {
        if (!reportsDir.exists() && !reportsDir.mkdirs()) {
            throw IllegalStateException("无法创建报告缓存目录：${reportsDir.absolutePath}")
        }
        val target = File(reportsDir, filename)
        val tmpFile = File(reportsDir, "$filename.tmp")
        FileOutputStream(tmpFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmpFile.renameTo(target)) {
            if (target.exists()) target.delete()
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
        }
        pruneOldReports(reportsDir, MAX_CACHED_REPORTS, keepFile = target)
        return target
    }
}
