package cn.raincheck.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * 纯 KMP 凭据过期时间解析器（支持 RFC 1123 / RFC 850 `Set-Cookie` `Expires` 日期与 JWT `exp` 声明）。
 */
object CredentialExpiryParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val monthMap: Map<String, Int> = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
        "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
        "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )

    // 兼容 RFC 1123 ("Tue, 23 Nov 2027 11:52:14 GMT") 与 RFC 850 ("Tue, 23-Nov-2027 11:52:14 GMT")
    private val httpDateRegex = Regex(
        """^(?:[A-Za-z]{3,9},\s*)?(\d{1,2})[\s-]([A-Za-z]{3})[\s-](\d{2,4})\s+(\d{2}):(\d{2}):(\d{2})\s+(?:GMT|UTC)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 解析 `Set-Cookie` 中的 HTTP 日期（UTC/GMT）为 Epoch 毫秒。无法识别时返回 `null`。
     */
    fun parseHttpDateMillis(raw: String): Long? {
        val trimmed = raw.trim().trim('"')
        if (trimmed.isEmpty()) return null
        val match = httpDateRegex.matchEntire(trimmed) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = monthMap[match.groupValues[2].lowercase()] ?: return null
        val rawYear = match.groupValues[3].toIntOrNull() ?: return null
        val year = when {
            rawYear in 0..69 -> 2000 + rawYear
            rawYear in 70..99 -> 1900 + rawYear
            else -> rawYear
        }
        val hour = match.groupValues[4].toIntOrNull() ?: return null
        val minute = match.groupValues[5].toIntOrNull() ?: return null
        val second = match.groupValues[6].toIntOrNull() ?: return null

        if (year < 1970 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..60) {
            return null
        }
        val days = daysFromCivil(year, month, day)
        val totalSeconds = days * 86_400L + hour * 3_600L + minute * 60L + second.coerceAtMost(59)
        if (totalSeconds < 0L) return null
        return totalSeconds * 1_000L
    }

    /**
     * 若 [token] 是标准三段式 JWT，解析载荷中的 `exp`（秒级或毫秒级时间戳）并返回 Epoch 毫秒；
     * 非 JWT 或不含合法 `exp` 时静默返回 `null`。
     */
    fun parseJwtExpiryMillis(token: String?): Long? {
        val cleaned = token?.trim()?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val parts = cleaned.split('.')
        if (parts.size != 3) return null
        val payloadBytes = decodeBase64Url(parts[1]) ?: return null
        val payloadText = payloadBytes.decodeToString()
        val obj: JsonObject = runCatching { json.parseToJsonElement(payloadText).jsonObject }.getOrNull()
            ?: return null
        val expPrim = obj["exp"] as? JsonPrimitive ?: return null
        val expNum = expPrim.content.trim().toLongOrNull() ?: return null
        if (expNum <= 0L) return null
        return if (expNum > 10_000_000_000L) expNum else expNum * 1_000L
    }

    /**
     * 综合 Cookie 过期时间与 Bearer JWT `exp` 推断凭据过期时间：
     * - 两者同时存在时优先使用 Cookie 长期会话过期时间（因短期课堂 Bearer 过期可自动回退 Cookie）；
     * - 仅存其一时返回该过期时间。
     */
    fun inferExpiresAtMillis(cookieExpiresAt: Long?, bearer: String?): Long? {
        if (cookieExpiresAt != null && cookieExpiresAt > 0L) {
            return cookieExpiresAt
        }
        return parseJwtExpiryMillis(bearer)
    }

    /** Howard Hinnant 算法：将公历 (year, month, day) 转换为自 1970-01-01 起的天数。 */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mAdj = month + (if (month > 2) -3 else 9)
        val doy = (153L * mAdj + 2L) / 5L + day - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        return era * 146_097L + doe - 719_468L
    }

    /** 纯 Kotlin Base64URL 解码器（零 JVM/平台实验 API 依赖）。 */
    private fun decodeBase64Url(input: String): ByteArray? {
        val stripped = input.trim().trimEnd('=')
        if (stripped.isEmpty()) return null
        val out = ByteArray((stripped.length * 3) / 4 + 2)
        var outLen = 0
        var buffer = 0
        var bitsCollected = 0
        for (ch in stripped) {
            val v = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '-', '+' -> 62
                '_', '/' -> 63
                else -> return null
            }
            buffer = (buffer shl 6) or v
            bitsCollected += 6
            if (bitsCollected >= 8) {
                bitsCollected -= 8
                out[outLen++] = ((buffer ushr bitsCollected) and 0xFF).toByte()
            }
        }
        return out.copyOf(outLen)
    }
}

/**
 * 凭据自动续期策略配置。
 *
 * 基于雨课堂 IPA 1.3.6 离线静态逆向实证（`BaseNet` / `PersistCookieJar` / `Set-Auth` / `Set-Cookie`）：
 * 雨课堂服务端无独立 `/refresh` 端点，而是通过定期访问轻量的 `GET /api/v3/user/basic-info`
 * 保持服务端会话滑动窗口活跃、吸收响应头轮换的新 `Set-Auth` / `sessionid` / `csrftoken` 及 `Max-Age`，
 * 并在短期 `bearer` 失效时自动回退 Cookie 自愈清理旧 Bearer。
 */
@Serializable
data class RenewalPolicy(
    val enabled: Boolean = true,
    /** 常规滑动保活间隔（默认 6 小时），避免频繁请求触发风控。 */
    val intervalMs: Long = DEFAULT_INTERVAL_MS,
    /** 若已知凭据过期时间，在到期前该窗口内主动触发续期（默认 24 小时）。 */
    val renewBeforeExpiryMs: Long = DEFAULT_RENEW_BEFORE_EXPIRY_MS,
    /** 并发续期账号数（1..16，默认 3）。 */
    val concurrency: Int = 3,
    /** 账号间起步错开毫秒数，降低突发并发特征。 */
    val staggerMs: Long = 150L,
    /** 瞬态网络/5xx 错误最大尝试次数（鉴权失败绝不重试）。 */
    val maxAttempts: Int = 2,
    /** 重试基础退避毫秒数。 */
    val baseBackoffMs: Long = 600L,
    /** 是否同时处理已停用账号（自动续期默认仅处理已启用账号）。 */
    val includeDisabled: Boolean = false,
) {
    init {
        require(intervalMs >= MIN_INTERVAL_MS) { "续期间隔不得小于 ${MIN_INTERVAL_MS / 60_000} 分钟" }
        require(renewBeforeExpiryMs >= 0L) { "到期前续期窗口不能为负数" }
        require(concurrency in 1..16) { "续期并发数需要在 1..16" }
        require(staggerMs in 0L..5_000L) { "错开延迟需要在 0..5000 ms" }
        require(maxAttempts in 1..5) { "单账号最大尝试次数需要在 1..5" }
        require(baseBackoffMs in 0L..10_000L) { "基础退避时间需要在 0..10000 ms" }
    }

    companion object {
        const val MIN_INTERVAL_MS: Long = 15L * 60L * 1_000L
        const val DEFAULT_INTERVAL_MS: Long = 6L * 60L * 60L * 1_000L
        const val DEFAULT_RENEW_BEFORE_EXPIRY_MS: Long = 24L * 60L * 60L * 1_000L
        val PRESET_INTERVAL_HOURS: List<Int> = listOf(1, 6, 12, 24)
    }
}

/** 单账号凭据续期结果状态。 */
@Serializable
enum class RenewalState {
    /** 续期成功（会话确认存活，且已回填服务端轮换的新凭据或顺延的过期时间）。 */
    RENEWED,

    /** 凭据仍在保鲜窗口内且未临期，自动跳过。 */
    SKIPPED_FRESH,

    /** 账号已停用，按策略跳过。 */
    SKIPPED_DISABLED,

    /** 账号尚未配置任何凭据。 */
    NO_CREDENTIAL,

    /** 服务端明确拒绝（401/403/50000，含 Cookie 回退失败），需用户重新登录。 */
    AUTH_EXPIRED,

    /** 网络异常或服务端临时不可用，已保留原凭据未做破坏。 */
    NETWORK_ERROR;

    val displayTitle: String
        get() = when (this) {
            RENEWED -> "续期成功"
            SKIPPED_FRESH -> "无需续期"
            SKIPPED_DISABLED -> "已停用"
            NO_CREDENTIAL -> "未配置凭据"
            AUTH_EXPIRED -> "凭据已失效"
            NETWORK_ERROR -> "网络异常"
        }

    val isFailure: Boolean
        get() = this == AUTH_EXPIRED || this == NETWORK_ERROR
}

/**
 * 单账号续期结果。
 * `@Transient` 显式排除 [refreshedAccount]，确保 JSON 序列化与报告导出零明文凭据泄漏。
 */
@Serializable
data class RenewalResult(
    val accountId: String,
    val label: String,
    val host: String,
    val state: RenewalState,
    val message: String,
    /** 是否实际发生了凭据轮换（新 Bearer / 新 sessionid / 新 csrftoken 或清理了过期 Bearer）。 */
    val rotated: Boolean = false,
    val verifiedName: String? = null,
    val expiresAt: Long? = null,
    val elapsedMs: Long = 0L,
    val timestampMs: Long = 0L,
    @Transient val refreshedAccount: Account? = null,
    @Transient val clearedStaleBearer: String? = null,
) {
    /** 返回剥离明文凭据引用并脱敏消息的副本，用于持久化或导出。 */
    fun withoutCredentials(): RenewalResult = copy(
        message = CredentialSanitizer.sanitizeDiagnosticSnippet(message, maxLength = 240) ?: state.displayTitle,
        refreshedAccount = null,
        clearedStaleBearer = null,
    )
}

/** 批量续期汇总报告（导出时自动脱敏且零明文凭据）。 */
@Serializable
data class RenewalBatchReport(
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val forced: Boolean,
    val results: List<RenewalResult>,
) {
    val renewedCount: Int get() = results.count { it.state == RenewalState.RENEWED }
    val rotatedCount: Int get() = results.count { it.state == RenewalState.RENEWED && it.rotated }
    val skippedCount: Int
        get() = results.count {
            it.state == RenewalState.SKIPPED_FRESH || it.state == RenewalState.SKIPPED_DISABLED
        }
    val authExpiredCount: Int get() = results.count { it.state == RenewalState.AUTH_EXPIRED }
    val networkErrorCount: Int get() = results.count { it.state == RenewalState.NETWORK_ERROR }

    fun withoutCredentials(): RenewalBatchReport = copy(
        results = results.map { it.withoutCredentials() },
    )
}

/**
 * 登录凭据自动续期服务（KMP `core` 共享实现，供 Android / CLI 复用，并与 iOS Swift 版 100% 行为对齐）。
 */
class CredentialRenewalService(
    private val api: RainCheckApi,
    private val onAccountUpdated: (updated: Account, verifiedName: String?, clearedStaleBearer: String?) -> Unit = { _, _, _ -> },
    private val onAccountAuthExpired: (accountId: String, errorMessage: String) -> Unit = { _, _ -> },
    private val clock: () -> Long = { nowMillis() },
) {
    private val callbackMutex = Mutex()

    /**
     * 判断账号当前是否临近过期（存在已知 `credentialExpiresAt` 且剩余时间不足 [renewBeforeExpiryMs]）。
     */
    fun isExpiringSoon(
        account: Account,
        nowMs: Long = clock(),
        renewBeforeExpiryMs: Long = RenewalPolicy.DEFAULT_RENEW_BEFORE_EXPIRY_MS,
    ): Boolean {
        val exp = account.credentialExpiresAt
            ?: CredentialExpiryParser.parseJwtExpiryMillis(account.bearer)
            ?: return false
        return (exp - nowMs) <= renewBeforeExpiryMs
    }

    /**
     * 判断单个账号在给定策略下是否需要执行续期。
     */
    fun needsRenewal(
        account: Account,
        policy: RenewalPolicy = RenewalPolicy(),
        nowMs: Long = clock(),
        force: Boolean = false,
    ): Boolean {
        if (!account.hasCredential) return false
        if (!account.enabled && !policy.includeDisabled) return false
        if (force) return true

        // 曾经验证/续期失败且标记为已失效的账号：允许随下次主动/周期检测再次确认是否已恢复或保持告警
        if (account.isAuthInvalidated) return true

        // 1) 若已知明确过期时间（Cookie Max-Age/Expires 或 JWT exp）且进入续期提前窗口，立即续期
        if (isExpiringSoon(account, nowMs, policy.renewBeforeExpiryMs)) {
            return true
        }

        // 2) 若从未验证/续期过，立即执行一次首次校验与保活
        val lastAlive = account.effectiveLastAliveAt ?: return true

        // 3) 距离上次保活已超过策略间隔 -> 触发滑动续期
        return (nowMs - lastAlive) >= policy.intervalMs
    }

    /**
     * 对单个账号执行凭据续期。
     */
    suspend fun renewOne(
        account: Account,
        policy: RenewalPolicy = RenewalPolicy(),
        force: Boolean = false,
    ): RenewalResult {
        val startedMs = clock()
        if (!account.enabled && !policy.includeDisabled) {
            return RenewalResult(
                accountId = account.id,
                label = account.label,
                host = account.host,
                state = RenewalState.SKIPPED_DISABLED,
                message = "账号已停用，已跳过续期",
                expiresAt = account.credentialExpiresAt,
                elapsedMs = 0L,
                timestampMs = startedMs,
            )
        }
        if (!account.hasCredential) {
            return RenewalResult(
                accountId = account.id,
                label = account.label,
                host = account.host,
                state = RenewalState.NO_CREDENTIAL,
                message = "账号未配置登录凭据",
                elapsedMs = 0L,
                timestampMs = startedMs,
            )
        }
        if (!needsRenewal(account, policy, nowMs = startedMs, force = force)) {
            return RenewalResult(
                accountId = account.id,
                label = account.label,
                host = account.host,
                state = RenewalState.SKIPPED_FRESH,
                message = "凭据仍在有效保活窗口内",
                expiresAt = account.credentialExpiresAt,
                elapsedMs = 0L,
                timestampMs = startedMs,
            )
        }

        val snapshotHadBearer = !account.bearer.isNullOrBlank()
        var lastErrorMsg = "网络连接异常"
        var attempt = 0

        while (attempt < policy.maxAttempts) {
            attempt++
            try {
                val verified = api.fetchMe(account)
                val now = clock()
                val refreshed = (verified.refreshedAccount ?: account).copy(
                    lastOkAt = maxOf(now, verified.refreshedAccount?.lastOkAt ?: 0L),
                    lastRenewedAt = now,
                    lastRenewalError = null,
                )
                val refreshedHasBearer = !refreshed.bearer.isNullOrBlank()
                val staleBearerToClear = if (snapshotHadBearer && !refreshedHasBearer) {
                    account.bearer
                } else {
                    null
                }
                val rotated = (refreshed.bearer != account.bearer) ||
                    (refreshed.sessionId != account.sessionId) ||
                    (refreshed.csrfToken != account.csrfToken) ||
                    (staleBearerToClear != null)

                callbackMutex.withLock {
                    onAccountUpdated(refreshed, verified.name, staleBearerToClear)
                }

                val summaryMsg = when {
                    staleBearerToClear != null -> "已清理失效 Bearer 并通过 Cookie 完成续期"
                    rotated -> "已获取并更新服务端新凭据"
                    refreshed.credentialExpiresAt != null &&
                        refreshed.credentialExpiresAt != account.credentialExpiresAt -> "已延长会话有效期"
                    else -> "会话保活成功"
                }
                return RenewalResult(
                    accountId = account.id,
                    label = refreshed.label,
                    host = account.host,
                    state = RenewalState.RENEWED,
                    message = summaryMsg,
                    rotated = rotated,
                    verifiedName = verified.name,
                    expiresAt = refreshed.credentialExpiresAt,
                    elapsedMs = (now - startedMs).coerceAtLeast(0L),
                    timestampMs = now,
                    refreshedAccount = refreshed,
                    clearedStaleBearer = staleBearerToClear,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (authErr: ApiException.AuthFailed) {
                val now = clock()
                val safeMsg = CredentialSanitizer.sanitizeDiagnosticSnippet(
                    authErr.message ?: "登录凭据已失效，请重新登录",
                    maxLength = 180,
                ) ?: "登录凭据已失效，请重新登录"
                callbackMutex.withLock {
                    onAccountAuthExpired(account.id, safeMsg)
                }
                return RenewalResult(
                    accountId = account.id,
                    label = account.label,
                    host = account.host,
                    state = RenewalState.AUTH_EXPIRED,
                    message = safeMsg,
                    expiresAt = account.credentialExpiresAt,
                    elapsedMs = (now - startedMs).coerceAtLeast(0L),
                    timestampMs = now,
                )
            } catch (err: Throwable) {
                lastErrorMsg = CredentialSanitizer.sanitizeDiagnosticSnippet(
                    err.message ?: err::class.simpleName ?: "网络请求失败",
                    maxLength = 180,
                ) ?: "网络请求失败"
                if (attempt < policy.maxAttempts && policy.baseBackoffMs > 0L) {
                    val shift = (attempt - 1).coerceAtMost(4)
                    val waitMs = (policy.baseBackoffMs * (1L shl shift)).coerceAtMost(5_000L)
                    delay(waitMs)
                }
            }
        }

        val finished = clock()
        return RenewalResult(
            accountId = account.id,
            label = account.label,
            host = account.host,
            state = RenewalState.NETWORK_ERROR,
            message = lastErrorMsg,
            expiresAt = account.credentialExpiresAt,
            elapsedMs = (finished - startedMs).coerceAtLeast(0L),
            timestampMs = finished,
        )
    }

    /**
     * 并发续期账号池，保持结果与输入顺序一致并支持逐账号进度回调。
     */
    suspend fun renewAll(
        accounts: List<Account>,
        policy: RenewalPolicy = RenewalPolicy(),
        force: Boolean = false,
        onProgress: (RenewalResult) -> Unit = {},
    ): RenewalBatchReport {
        val startedMs = clock()
        if (accounts.isEmpty()) {
            return RenewalBatchReport(
                startedAtMs = startedMs,
                finishedAtMs = clock(),
                forced = force,
                results = emptyList(),
            )
        }

        val semaphore = Semaphore(policy.concurrency)
        val progressMutex = Mutex()
        val results = coroutineScope {
            accounts.mapIndexed { index, account ->
                async {
                    if (policy.staggerMs > 0L && index > 0 && needsRenewal(account, policy, nowMs = startedMs, force = force)) {
                        delay((index.toLong() * policy.staggerMs).coerceAtMost(2_000L))
                    }
                    val result = if (needsRenewal(account, policy, nowMs = clock(), force = force)) {
                        semaphore.withPermit {
                            renewOne(account, policy, force = force)
                        }
                    } else {
                        renewOne(account, policy, force = force)
                    }
                    progressMutex.withLock {
                        onProgress(result)
                    }
                    result
                }
            }.awaitAll()
        }

        return RenewalBatchReport(
            startedAtMs = startedMs,
            finishedAtMs = clock(),
            forced = force,
            results = results,
        )
    }
}
