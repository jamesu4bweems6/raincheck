package cn.raincheck.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** KMP-safe UTC ISO-8601 时间戳格式化（`YYYY-MM-DDTHH:MM:SSZ`），无需 `java.time` 或 `kotlinx-datetime`。 */
fun formatIso8601Utc(epochMillis: Long): String {
    val totalSeconds = floorDivLong(epochMillis, 1000L)
    val days = floorDivLong(totalSeconds, 86_400L)
    val secOfDay = (totalSeconds - days * 86_400L).toInt()
    val hour = secOfDay / 3600
    val minute = (secOfDay % 3600) / 60
    val second = secOfDay % 60

    // Howard Hinnant civil_from_days (days since 1970-01-01)
    val z = days + 719_468L
    val era = (if (z >= 0L) z else z - 146_096L) / 146_097L
    val doe = z - era * 146_097L
    val yoe = (doe - doe / 1460L + doe / 36_524L - doe / 146_096L) / 365L
    val y = yoe + era * 400L
    val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
    val mp = (5L * doy + 2L) / 153L
    val day = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
    val month = (mp + if (mp < 10L) 3L else -9L).toInt()
    val year = (y + if (month <= 2) 1L else 0L).toInt()

    return "${year.toString().padStart(4, '0')}-" +
        "${month.toString().padStart(2, '0')}-" +
        "${day.toString().padStart(2, '0')}T" +
        "${hour.toString().padStart(2, '0')}:" +
        "${minute.toString().padStart(2, '0')}:" +
        "${second.toString().padStart(2, '0')}Z"
}

private fun floorDivLong(x: Long, y: Long): Long {
    var r = x / y
    if ((x xor y) < 0L && r * y != x) {
        r--
    }
    return r
}

@Serializable
private data class CheckInHistoryEntrySurrogate(
    val id: String,
    val createdAtMs: Long,
    val ticketRaw: String,
    val ticketKind: TicketKind,
    val ticketSummary: String,
    val ticketHost: String? = null,
    val ticketLessonId: String? = null,
    val ticketCheckinId: String? = null,
    val dryRun: Boolean,
    val results: List<SignResult> = emptyList(),
)

private object CheckInHistoryEntrySerializer : KSerializer<CheckInHistoryEntry> {
    override val descriptor: SerialDescriptor = CheckInHistoryEntrySurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: CheckInHistoryEntry) {
        val surrogate = CheckInHistoryEntrySurrogate(
            id = value.id,
            createdAtMs = value.createdAtMs,
            ticketRaw = value.ticketRaw,
            ticketKind = value.ticketKind,
            ticketSummary = value.ticketSummary,
            ticketHost = value.ticketHost,
            ticketLessonId = value.ticketLessonId,
            ticketCheckinId = value.ticketCheckinId,
            dryRun = value.dryRun,
            results = value.results.map { it.withoutCredentials() },
        )
        encoder.encodeSerializableValue(CheckInHistoryEntrySurrogate.serializer(), surrogate)
    }

    override fun deserialize(decoder: Decoder): CheckInHistoryEntry {
        val surrogate = decoder.decodeSerializableValue(CheckInHistoryEntrySurrogate.serializer())
        return CheckInHistoryEntry(
            id = surrogate.id,
            createdAtMs = surrogate.createdAtMs,
            ticketRaw = surrogate.ticketRaw,
            ticketKind = surrogate.ticketKind,
            ticketSummary = surrogate.ticketSummary,
            ticketHost = surrogate.ticketHost,
            ticketLessonId = surrogate.ticketLessonId,
            ticketCheckinId = surrogate.ticketCheckinId,
            dryRun = surrogate.dryRun,
            results = surrogate.results,
        )
    }
}

/**
 * 持久化扫码签到历史批次记录（保留完整脱敏结果、错误原因与 `StrategyAttempt` 请求日志，零明文凭据）。
 * 构造与反序列化均强制脱敏 `ticketRaw` 与 `results`。
 */
@Serializable(with = CheckInHistoryEntrySerializer::class)
class CheckInHistoryEntry(
    val id: String = randomId(),
    val createdAtMs: Long = nowMillis(),
    ticketRaw: String,
    val ticketKind: TicketKind,
    ticketSummary: String,
    ticketHost: String? = null,
    ticketLessonId: String? = null,
    ticketCheckinId: String? = null,
    val dryRun: Boolean,
    results: List<SignResult>,
) {
    val ticketRaw: String = sanitizeTicketRaw(ticketRaw)
    val ticketSummary: String = ticketSummary.trim().ifEmpty { ticketKind.displayTitle }
    val ticketHost: String? = ticketHost?.trim()?.takeIf { it.isNotEmpty() }
    val ticketLessonId: String? = ticketLessonId?.trim()?.takeIf { it.isNotEmpty() }
    val ticketCheckinId: String? = ticketCheckinId?.trim()?.takeIf { it.isNotEmpty() }
    val results: List<SignResult> = results.map { it.withoutCredentials() }

    val succeededCount: Int get() = results.count { it.state.isSuccessLike }
    val failedCount: Int get() = results.count { it.state.isFailureLike }
    val dryRunCount: Int get() = results.count { it.state.isDryRun }
    val totalCount: Int get() = results.size
    val succeededLabels: List<String> get() = results.filter { it.state.isSuccessLike }.map { it.label }

    /** 脱敏多行批次诊断报告（汇总信息 + 逐账号 `diagnosticReportText` 及完整链路）。 */
    val diagnosticReportText: String
        get() {
            val lines = mutableListOf<String>()
            lines.add("RainCheck 扫码签到历史（已脱敏）")
            lines.add("时间: ${formatIso8601Utc(createdAtMs)}")
            lines.add("票据: $ticketSummary [${ticketKind.displayTitle}]")
            if (!ticketHost.isNullOrEmpty()) {
                lines.add("站点: $ticketHost")
            }
            if (!ticketLessonId.isNullOrEmpty()) {
                lines.add("课堂ID: $ticketLessonId")
            }
            if (!ticketCheckinId.isNullOrEmpty()) {
                lines.add("签到ID: $ticketCheckinId")
            }
            if (ticketRaw.isNotEmpty()) {
                lines.add("二维码: ${sanitizeTicketRaw(ticketRaw)}")
            }
            if (dryRun) {
                lines.add("模式: 模拟演练（未发起网络请求）")
                lines.add("汇总: 演练 $dryRunCount / $totalCount")
            } else {
                lines.add("汇总: 成功 $succeededCount · 失败 $failedCount · 共 $totalCount")
            }
            if (succeededLabels.isNotEmpty()) {
                lines.add("成功账号: ${succeededLabels.joinToString("、")}")
            }

            results.forEachIndexed { index, result ->
                lines.add("")
                lines.add("--- 账号 #${index + 1}: ${result.label} ---")
                lines.add(result.diagnosticReportText)
            }

            return lines.joinToString("\n")
        }

    fun copy(
        id: String = this.id,
        createdAtMs: Long = this.createdAtMs,
        ticketRaw: String = this.ticketRaw,
        ticketKind: TicketKind = this.ticketKind,
        ticketSummary: String = this.ticketSummary,
        ticketHost: String? = this.ticketHost,
        ticketLessonId: String? = this.ticketLessonId,
        ticketCheckinId: String? = this.ticketCheckinId,
        dryRun: Boolean = this.dryRun,
        results: List<SignResult> = this.results,
    ): CheckInHistoryEntry = CheckInHistoryEntry(
        id = id,
        createdAtMs = createdAtMs,
        ticketRaw = ticketRaw,
        ticketKind = ticketKind,
        ticketSummary = ticketSummary,
        ticketHost = ticketHost,
        ticketLessonId = ticketLessonId,
        ticketCheckinId = ticketCheckinId,
        dryRun = dryRun,
        results = results,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CheckInHistoryEntry) return false
        return id == other.id &&
            createdAtMs == other.createdAtMs &&
            ticketRaw == other.ticketRaw &&
            ticketKind == other.ticketKind &&
            ticketSummary == other.ticketSummary &&
            ticketHost == other.ticketHost &&
            ticketLessonId == other.ticketLessonId &&
            ticketCheckinId == other.ticketCheckinId &&
            dryRun == other.dryRun &&
            results == other.results
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + createdAtMs.hashCode()
        result = 31 * result + ticketRaw.hashCode()
        result = 31 * result + ticketKind.hashCode()
        result = 31 * result + ticketSummary.hashCode()
        result = 31 * result + (ticketHost?.hashCode() ?: 0)
        result = 31 * result + (ticketLessonId?.hashCode() ?: 0)
        result = 31 * result + (ticketCheckinId?.hashCode() ?: 0)
        result = 31 * result + dryRun.hashCode()
        result = 31 * result + results.hashCode()
        return result
    }

    override fun toString(): String =
        "CheckInHistoryEntry(id=$id, createdAtMs=$createdAtMs, ticketKind=$ticketKind, ticketSummary=$ticketSummary, dryRun=$dryRun, results=${results.size})"

    companion object {
        fun from(
            ticket: QrTicket,
            dryRun: Boolean,
            results: List<SignResult>,
            id: String = randomId(),
            createdAtMs: Long = nowMillis(),
        ): CheckInHistoryEntry = CheckInHistoryEntry(
            id = id,
            createdAtMs = createdAtMs,
            ticketRaw = ticket.raw,
            ticketKind = ticket.kind,
            ticketSummary = makeTicketSummary(ticket),
            ticketHost = ticket.host,
            ticketLessonId = ticket.lessonId,
            ticketCheckinId = ticket.checkinId,
            dryRun = dryRun,
            results = results,
        )

        fun sanitizeTicketRaw(raw: String, maxLength: Int = 300): String {
            val collapsed = raw
                .replace("\r\n", " ")
                .replace("\n", " ")
                .replace("\r", " ")
                .replace("\t", " ")
                .trim()
            if (collapsed.isEmpty()) return ""

            val sanitized = if (collapsed.contains("://")) {
                CredentialSanitizer.sanitizeDiagnosticURL(collapsed)
            } else {
                CredentialSanitizer.sanitizeDiagnosticSnippet(collapsed, maxLength = maxLength) ?: collapsed
            }

            val safeMax = maxOf(16, maxLength)
            return if (sanitized.length <= safeMax) {
                sanitized
            } else {
                sanitized.take(safeMax - 1) + "…"
            }
        }

        fun makeTicketSummary(ticket: QrTicket): String {
            val trimmedLesson = ticket.lessonId?.trim()
            val trimmedHost = ticket.host?.trim()

            return when (ticket.kind) {
                TicketKind.DYNAMIC_CHECKIN -> when {
                    !trimmedLesson.isNullOrEmpty() -> "动态签到 · 课堂 $trimmedLesson"
                    !trimmedHost.isNullOrEmpty() -> "${Edition.fromHost(trimmedHost).shortLabel} · 动态签到码"
                    else -> "动态签到码"
                }
                TicketKind.LESSON_ONLY -> when {
                    !trimmedLesson.isNullOrEmpty() -> "课堂签到 · $trimmedLesson"
                    !trimmedHost.isNullOrEmpty() -> "${Edition.fromHost(trimmedHost).shortLabel} · 课堂签到"
                    else -> "课堂签到"
                }
                TicketKind.LOGIN -> "登录二维码"
                TicketKind.UNKNOWN -> if (!trimmedHost.isNullOrEmpty()) trimmedHost else "未识别内容"
            }
        }
    }
}

/** 扫码签到历史持久化协议（生产实现应保证线程安全与原子写盘）。 */
interface CheckInHistoryStoring {
    fun load(): List<CheckInHistoryEntry>
    fun save(entries: List<CheckInHistoryEntry>)
}

/** 纯内存扫码签到历史存储实现（用于单测与预览）。 */
class InMemoryCheckInHistoryStore(
    initial: List<CheckInHistoryEntry> = emptyList(),
    maxEntries: Int = 200,
) : CheckInHistoryStoring {
    val maxEntries: Int = maxOf(1, maxEntries)
    private var storage: List<CheckInHistoryEntry> = initial.take(this.maxEntries)

    override fun load(): List<CheckInHistoryEntry> = storage

    override fun save(entries: List<CheckInHistoryEntry>) {
        storage = entries.take(maxEntries)
    }
}

/** 脱敏签到报告导出载体（当前批次）。 */
@Serializable
data class ExportReport(
    val exportedAt: String,
    val ticketSummary: String?,
    val dryRun: Boolean,
    val results: List<SignResult>,
)

/** 单条历史记录脱敏 JSON 导出载体。 */
@Serializable
data class HistoryEntryExportReport(
    val exportedAt: String,
    val entry: CheckInHistoryEntry,
)

/** 全量历史记录脱敏 JSON 导出载体。 */
@Serializable
data class HistoryExportReport(
    val exportedAt: String,
    val totalEntries: Int,
    val entries: List<CheckInHistoryEntry>,
)

/** 扫码页悬浮窗实时通知模型（用于展示成功账号名单、失败摘要与本轮进度）。 */
data class ScannerOverlayNotification(
    val id: String = randomId(),
    val kind: Kind,
    val title: String,
    val detail: String? = null,
    val succeededLabels: List<String> = emptyList(),
    val failedSummaries: List<String> = emptyList(),
    val sessionSucceededCount: Int = 0,
    val sessionTotalCount: Int = 0,
    val timestampMs: Long = nowMillis(),
) {
    enum class Kind {
        SUCCESS,
        PARTIAL,
        FAILURE,
        INFO,
        WARNING,
    }
}

/**
 * 连续扫码存在性去重器：
 * - 镜头持续对准同一个二维码时保持静默（杜绝周期性重复震动、重复请求或重复历史）；
 * - 二维码内容变化（如动态码刷新）时零等待立即触发；
 * - 移开镜头超过 [absenceResetNanoseconds] 后再次对准同一码，且距上次触发超过 [minRetriggerNanoseconds] 时允许重扫一次。
 */
class ContinuousScanDeduplicator(
    val absenceResetNanoseconds: Long = 1_200_000_000L,
    val minRetriggerNanoseconds: Long = 2_000_000_000L,
) {
    var lastDeliveredCode: String? = null
        private set
    var lastDeliveredUptime: Long = 0L
        private set
    var lastSeenUptime: Long = 0L
        private set

    fun reset() {
        lastDeliveredCode = null
        lastDeliveredUptime = 0L
        lastSeenUptime = 0L
    }

    fun recordManualDelivery(code: String, now: Long) {
        lastDeliveredCode = code
        lastDeliveredUptime = now
        lastSeenUptime = now
    }

    fun shouldDeliverLiveScan(code: String, now: Long, isBusy: Boolean): Boolean {
        if (isBusy) {
            if (lastDeliveredCode == code) {
                lastSeenUptime = now
                lastDeliveredUptime = now
            }
            return false
        }

        val lastCode = lastDeliveredCode
        if (lastCode != null && lastCode == code) {
            val gapSinceLastSeen = if (now >= lastSeenUptime) now - lastSeenUptime else 0L
            val elapsedSinceDelivery = if (now >= lastDeliveredUptime) now - lastDeliveredUptime else 0L
            lastSeenUptime = now
            if (gapSinceLastSeen < absenceResetNanoseconds || elapsedSinceDelivery < minRetriggerNanoseconds) {
                return false
            }
        }

        lastDeliveredCode = code
        lastDeliveredUptime = now
        lastSeenUptime = now
        return true
    }
}
