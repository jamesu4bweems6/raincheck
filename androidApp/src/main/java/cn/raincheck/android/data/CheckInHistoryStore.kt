package cn.raincheck.android.data

import android.content.Context
import cn.raincheck.core.CheckInHistoryEntry
import cn.raincheck.core.CheckInHistoryStoring
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * 文件级扫码签到历史持久化仓库（与 iOS `FileCheckInHistoryStore` 100% 对齐）。
 *
 * 安全与一致性保证：
 * - 写入内部私有目录 `files/raincheck/checkin_history.json`（已被 `backup_rules.xml` 与
 *   `data_extraction_rules.xml` 排除在云备份与 D2D 设备迁移之外）；
 * - 所有写入均在同一把 `lock` 下通过临时文件 + `fsync` + 原子重命名完成；
 * - [CheckInHistoryEntry] 构造与序列化均强制脱敏 `ticketRaw` 与 `results`（零明文凭据落盘）；
 * - 最多保留最新 [maxEntries] 条（默认 200）；损坏文件优雅降级为空列表不崩溃。
 */
class FileCheckInHistoryStore(
    val storeFile: File,
    maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : CheckInHistoryStoring {

    constructor(
        context: Context,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ) : this(
        storeFile = File(File(context.applicationContext.filesDir, HISTORY_DIR), HISTORY_FILE_NAME),
        maxEntries = maxEntries,
    )

    val maxEntries: Int = maxOf(1, maxEntries)

    private val lock = Any()
    private val serializer = ListSerializer(CheckInHistoryEntry.serializer())
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        prettyPrint = true
        encodeDefaults = true
    }

    override fun load(): List<CheckInHistoryEntry> = synchronized(lock) {
        if (!storeFile.exists()) return emptyList()
        runCatching {
            val text = storeFile.readText(Charsets.UTF_8)
            if (text.isBlank()) return emptyList()
            json.decodeFromString(serializer, text).take(maxEntries)
        }.getOrElse { emptyList() }
    }

    override fun save(entries: List<CheckInHistoryEntry>) {
        synchronized(lock) {
            runCatching {
                val bounded = entries.take(maxEntries)
                val parent = storeFile.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw IllegalStateException("无法创建历史存储目录：${parent.absolutePath}")
                }
                val encoded = json.encodeToString(serializer, bounded).toByteArray(Charsets.UTF_8)
                val tmpFile = File(parent ?: storeFile.absoluteFile.parentFile, "${storeFile.name}.tmp")
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(encoded)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (!tmpFile.renameTo(storeFile)) {
                    if (storeFile.exists()) storeFile.delete()
                    if (!tmpFile.renameTo(storeFile)) {
                        tmpFile.copyTo(storeFile, overwrite = true)
                        tmpFile.delete()
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 200
        private const val HISTORY_DIR = "raincheck"
        private const val HISTORY_FILE_NAME = "checkin_history.json"
    }
}
