package cn.raincheck.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** 签到结果状态（保留枚举名与 CLI/demo 完全兼容）。 */
@Serializable
enum class SignState {
    /** 本次提交成功。 */
    SUCCESS,

    /** 服务端返回已签到/重复签到，按成功处理。 */
    ALREADY,

    /** 演练模式：仅模拟策略轨迹，未发起任何网络请求。 */
    DRY_RUN,

    /** 所有策略都被服务端拒绝。 */
    FAILED,

    /** 该账号会话失效，需要重新登录。 */
    AUTH_REQUIRED,

    /** 二维码已过期（动态码刷新或被老师结束）。 */
    TICKET_EXPIRED,

    /** 缺 lessonId / 未在课堂中 / 业务入班限制。 */
    NO_CONTEXT,

    /** 网络错误 / 5xx 或 429 重试耗尽。 */
    ERROR;

    val displayTitle: String
        get() = when (this) {
            SUCCESS -> "签到成功"
            ALREADY -> "已签到"
            DRY_RUN -> "模拟演练"
            FAILED -> "签到失败"
            AUTH_REQUIRED -> "登录过期"
            TICKET_EXPIRED -> "二维码失效"
            NO_CONTEXT -> "未在课堂中"
            ERROR -> "网络异常"
        }

    val isSuccessLike: Boolean
        get() = this == SUCCESS || this == ALREADY

    val isDryRun: Boolean
        get() = this == DRY_RUN

    val isFailureLike: Boolean
        get() = !isSuccessLike && this != DRY_RUN
}

/** 单次策略尝试的原始轨迹，用于「报文实验室」与诊断链路展示。 */
@Serializable
data class StrategyAttempt(
    val strategy: String,
    val httpStatus: Int? = null,
    val code: Int? = null,
    val message: String? = null,
    val ok: Boolean = false,
    val requestLine: String = "",
    val requestBody: String? = null,
    val responseBody: String? = null,
    val elapsedMs: Long = 0L,
    val method: String = "",
    val url: String = "",
    val rawSnippet: String? = null,
    val finalUrl: String? = null,
) {
    val effectiveMethod: String
        get() = method.ifBlank { requestLine.substringBefore(' ', "").trim() }

    val effectiveUrl: String
        get() = url.ifBlank { requestLine.substringAfter(' ', "").trim() }

    val id: String
        get() = "$strategy|$effectiveMethod|$effectiveUrl|${httpStatus ?: "none"}|${code ?: "none"}|$elapsedMs|${message.orEmpty().take(32)}"
}

/**
 * 单账号签到结果。
 * `@Transient` 显式排除 [refreshedAccount]，确保 JSON 序列化与导出报告零明文凭据泄漏。
 */
@Serializable
data class SignResult(
    val accountId: String,
    val label: String,
    val state: SignState,
    val message: String,
    val strategy: String? = null,
    val lessonId: String? = null,
    val attempts: List<StrategyAttempt> = emptyList(),
    val host: String = "",
    val httpStatus: Int? = null,
    val businessCode: Int? = null,
    val elapsedMs: Long = 0L,
    val timestampMs: Long = 0L,
    @Transient val refreshedAccount: Account? = null,
) {
    val ok: Boolean get() = state.isSuccessLike
    val accountLabel: String get() = label
    val strategyId: String? get() = strategy
    val id: String get() = "$accountId-$timestampMs"

    val effectiveHttpStatus: Int?
        get() {
            if (httpStatus != null) return httpStatus
            val sid = strategy
            if (sid != null) {
                val matched = attempts.lastOrNull { it.strategy == sid && it.httpStatus != null }?.httpStatus
                if (matched != null) return matched
            }
            return attempts.lastOrNull { it.httpStatus != null }?.httpStatus
        }

    val effectiveBusinessCode: Int?
        get() {
            if (businessCode != null) return businessCode
            val sid = strategy
            if (sid != null) {
                val matched = attempts.lastOrNull { it.strategy == sid && it.code != null }?.code
                if (matched != null) return matched
            }
            return attempts.lastOrNull { it.code != null }?.code
        }

    /** 始终非空的可读诊断原因（失败时附带 HTTP 状态码、业务码与命中策略，杜绝空白或裸“签到失败”）。 */
    val diagnosticReason: String
        get() {
            val trimmedMsg = message.trim()
            val attemptFallback: String? = run {
                val sid = strategy
                if (sid != null) {
                    val matched = attempts.lastOrNull { it.strategy == sid && !it.message.isNullOrBlank() }
                    if (matched != null) return@run matched.message?.trim()
                }
                val anyMsg = attempts.lastOrNull { !it.message.isNullOrBlank() }
                if (anyMsg != null) return@run anyMsg.message?.trim()
                val anySnippet = attempts.lastOrNull { !it.rawSnippet.isNullOrBlank() }?.rawSnippet
                anySnippet?.trim()
            }

            val coreReason = when {
                trimmedMsg.isNotEmpty() && trimmedMsg != state.displayTitle -> trimmedMsg
                !attemptFallback.isNullOrEmpty() && attemptFallback != state.displayTitle -> attemptFallback
                trimmedMsg.isNotEmpty() -> trimmedMsg
                else -> state.displayTitle
            }

            if (!state.isFailureLike) {
                return coreReason
            }

            val metaParts = mutableListOf<String>()
            val status = effectiveHttpStatus
            if (status != null) {
                if (status == -1) {
                    if (!coreReason.contains("网络") &&
                        !coreReason.lowercase().contains("network") &&
                        !coreReason.contains("超时")
                    ) {
                        metaParts.add("网络异常")
                    }
                } else if (!coreReason.contains("HTTP $status")) {
                    metaParts.add("HTTP $status")
                }
            }
            val code = effectiveBusinessCode
            if (code != null && !coreReason.contains(code.toString())) {
                metaParts.add("code $code")
            }
            val sid = strategy?.trim()
            if (!sid.isNullOrEmpty() && !coreReason.contains(sid)) {
                metaParts.add(sid)
            }

            return if (metaParts.isEmpty()) {
                coreReason
            } else {
                "$coreReason [${metaParts.joinToString(" · ")}]"
            }
        }

    /** 脱敏多行诊断文本（供一键复制排查，严格不含任何凭据或 Cookie）。 */
    val diagnosticReportText: String
        get() {
            val lines = mutableListOf<String>()
            lines.add("RainCheck 签到诊断（已脱敏）")
            lines.add("账号: $label ($host)")
            lines.add("状态: ${state.displayTitle} (${state.name})")
            val safeReason = CredentialSanitizer.sanitizeDiagnosticSnippet(diagnosticReason, maxLength = 320)
                ?: state.displayTitle
            lines.add("原因: $safeReason")

            val summaryMeta = mutableListOf("耗时: $elapsedMs ms")
            val sid = strategy
            if (!sid.isNullOrEmpty()) {
                summaryMeta.add("策略: $sid")
            }
            val status = effectiveHttpStatus
            if (status != null) {
                summaryMeta.add("HTTP: $status")
            }
            val code = effectiveBusinessCode
            if (code != null) {
                summaryMeta.add("业务码: $code")
            }
            lines.add(summaryMeta.joinToString(" | "))

            if (attempts.isEmpty()) {
                lines.add("请求链路: 无网络请求")
            } else {
                lines.add("请求链路 (${attempts.size}):")
                attempts.forEachIndexed { index, attempt ->
                    val meta = mutableListOf<String>()
                    attempt.httpStatus?.let { meta.add("HTTP $it") }
                    attempt.code?.let { meta.add("code $it") }
                    meta.add("${attempt.elapsedMs} ms")

                    val rawUrl = attempt.effectiveUrl
                    val safeUrl = CredentialSanitizer.sanitizeDiagnosticURL(rawUrl)
                    lines.add("${index + 1}. [${attempt.strategy}] ${attempt.effectiveMethod} $safeUrl (${meta.joinToString(", ")})")

                    val safeMsg = attempt.message?.let { CredentialSanitizer.sanitizeDiagnosticSnippet(it, maxLength = 240) }
                    if (!safeMsg.isNullOrEmpty()) {
                        lines.add("   消息: $safeMsg")
                    }
                    val finalUrl = attempt.finalUrl
                    if (!finalUrl.isNullOrEmpty() && finalUrl != rawUrl) {
                        lines.add("   跳转: ${CredentialSanitizer.sanitizeDiagnosticURL(finalUrl)}")
                    }
                    val snippet = attempt.rawSnippet
                    val safeSnippet = snippet?.let { CredentialSanitizer.sanitizeDiagnosticSnippet(it, maxLength = 200) }
                    if (!safeSnippet.isNullOrEmpty() && safeSnippet != safeMsg) {
                        lines.add("   片段: $safeSnippet")
                    }
                }
            }

            return lines.joinToString("\n")
        }

    /** 返回剥离 [refreshedAccount] 凭据引用并脱敏链路 URL / 消息 / 片段的副本（供历史持久化与内存保留）。 */
    fun withoutCredentials(): SignResult {
        val sanitizedMessage = CredentialSanitizer.sanitizeDiagnosticSnippet(message, maxLength = 400) ?: message
        val sanitizedAttempts = attempts.map { attempt ->
            val safeUrl = CredentialSanitizer.sanitizeDiagnosticURL(attempt.effectiveUrl)
            val safeMethod = attempt.effectiveMethod
            val safeRequestLine = when {
                safeMethod.isNotEmpty() && safeUrl.isNotEmpty() -> "$safeMethod $safeUrl"
                attempt.requestLine.isNotBlank() -> CredentialSanitizer.sanitizeDiagnosticURL(attempt.requestLine)
                else -> ""
            }
            val safeAttemptMsg = attempt.message?.let {
                CredentialSanitizer.sanitizeDiagnosticSnippet(it, maxLength = 400) ?: it
            }
            attempt.copy(
                message = safeAttemptMsg,
                requestLine = safeRequestLine,
                requestBody = attempt.requestBody?.let {
                    CredentialSanitizer.sanitizeDiagnosticSnippet(it, maxLength = 400)
                },
                responseBody = attempt.responseBody?.let {
                    CredentialSanitizer.sanitizeDiagnosticSnippet(it, maxLength = 320)
                },
                method = safeMethod,
                url = safeUrl,
                rawSnippet = attempt.rawSnippet?.let {
                    CredentialSanitizer.sanitizeDiagnosticSnippet(it, maxLength = 320)
                },
                finalUrl = attempt.finalUrl?.let { CredentialSanitizer.sanitizeDiagnosticURL(it) },
            )
        }
        return copy(
            message = sanitizedMessage,
            attempts = sanitizedAttempts,
            refreshedAccount = null,
        )
    }
}

data class SignOptions(
    val concurrency: Int = 4,
    val maxAttemptsPerStrategy: Int = 3,
    val baseBackoffMs: Long = 800,
    val stopWhenTicketExpired: Boolean = true,
    /** 只模拟策略轨迹，绝对不发起任何网络请求（含跳过 discover）。 */
    val dryRun: Boolean = false,
    /** 指定策略链（默认用 profile 里的顺序）。 */
    val strategyIds: List<String>? = null,
    /** 账号之间错开的毫秒数，缓解同 IP 并发特征。 */
    val staggerMs: Long = 60,
) {
    init {
        require(concurrency in 1..32) { "并发数需要在 1..32" }
        require(maxAttemptsPerStrategy in 1..10) { "单策略尝试次数需要在 1..10" }
        require(baseBackoffMs in 0..30_000) { "基础退避时间需要在 0..30000 ms" }
        require(staggerMs in 0..10_000) { "错开延迟需要在 0..10000 ms" }
    }
}

/** 批量签到汇总。 */
data class SignBatchReport(
    val results: List<SignResult>,
    val startedAt: Long,
    val finishedAt: Long,
    val ticket: QrTicket,
) {
    val successCount: Int get() = results.count { it.ok }
    val dryRunCount: Int get() = results.count { it.state == SignState.DRY_RUN }
    val failedCount: Int get() = results.count { !it.ok && it.state != SignState.DRY_RUN }
    val elapsedMs: Long get() = (finishedAt - startedAt).coerceAtLeast(0L)
}

/** 登录轮询状态。 */
enum class LoginState { PENDING, SCANNED, NEED_CODE, AUTHORIZED, EXPIRED, ERROR }

data class LoginPoll(
    val state: LoginState,
    val message: String,
    val loginToken: String? = null,
    val qrContent: String? = null,
    val account: Account? = null,
)

/** `/api/v3/user/basic-info` 验证通过后的用户画像。 */
data class VerifiedProfile(
    val userId: String?,
    val name: String?,
    val refreshedAccount: Account?,
)

/** `RainCheckApi.fetchMe` 等高层校验接口抛出的类型化错误。 */
sealed class ApiException(override val message: String) : Exception(message) {
    data class UnknownEndpoint(val endpointName: String) :
        ApiException("协议配置缺少接口定义: $endpointName")

    data class InvalidUrl(val url: String) :
        ApiException("无效的请求地址: $url")

    data class NetworkError(val detail: String) :
        ApiException("网络请求异常: $detail")

    data class AuthFailed(val detail: String) :
        ApiException(detail)

    data class InvalidResponse(val detail: String) :
        ApiException(detail)
}

/** 统一的服务端响应视图。 */
data class ApiResult(
    val httpStatus: Int,
    val body: String,
    val json: kotlinx.serialization.json.JsonObject? = null,
    val code: Int? = null,
    val message: String? = null,
    val elapsedMs: Long = 0L,
    val auth: AuthUpdate? = null,
    val ok: Boolean = (httpStatus in 200..299 && code == 0),
    val requestMethod: String = "",
    val requestUrl: String = "",
    val finalUrl: String? = null,
    val rawSnippet: String? = null,
    val isHtmlBody: Boolean = false,
    val jsonSuccess: Boolean? = null,
    val responseCookies: Map<String, String> = emptyMap(),
    val isTimeout: Boolean = false,
    val isCancelled: Boolean = false,
) {
    fun data(): kotlinx.serialization.json.JsonObject? =
        json?.get("data") as? kotlinx.serialization.json.JsonObject

    fun dataOf(key: String): kotlinx.serialization.json.JsonElement? = data()?.get(key)

    /** 面向诊断展示的可读摘要（绝不输出空白字符串或原始 HTML 源码）。 */
    val diagnosticSummary: String
        get() {
            if (httpStatus == -1) {
                val trimmed = body.trim()
                return if (trimmed.isEmpty()) {
                    "网络连接异常"
                } else {
                    CredentialSanitizer.sanitizeDiagnosticSnippet(trimmed, maxLength = 160) ?: "网络连接异常"
                }
            }
            val msg = message?.trim()
            if (!msg.isNullOrEmpty()) return msg
            if (isHtmlBody) {
                val title = RainCheckApi.extractHtmlTitle(body)
                return if (title != null) {
                    "服务器返回 HTML 页面：$title（HTTP $httpStatus）"
                } else {
                    "服务器返回 HTML 页面（HTTP $httpStatus）"
                }
            }
            val snippet = rawSnippet?.trim()
            if (!snippet.isNullOrEmpty()) return snippet
            val trimmedBody = body.trim()
            if (trimmedBody.isNotEmpty()) {
                return CredentialSanitizer.sanitizeDiagnosticSnippet(trimmedBody, maxLength = 160)
                    ?: "HTTP $httpStatus"
            }
            return "HTTP $httpStatus（空响应）"
        }
}
