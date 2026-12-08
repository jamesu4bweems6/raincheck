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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 一次签到所需的课堂上下文。 */
data class LessonContext(
    val lessonId: String,
    val classroomId: String? = null,
    val name: String? = null,
) {
    fun display(): String = buildString {
        name?.takeIf { it.isNotBlank() }?.let { append(it) } ?: append(lessonId)
        classroomId?.let { append(" / 课堂 ").append(it) }
    }
}

/**
 * 多账号签到引擎（与 iOS `CheckInOrchestrator` 100% 行为对齐，同时严格保持 CLI 与 `demo.py` 兼容）。
 *
 * 关键设计：
 *  - **官方两步扫码优先**：`APP_SCAN_CHECKIN`（`POST /api/v3/app/scan` -> `POST /api/v3/lesson/checkin source=21` +
 *    Web `50000` 自动切回 `X-Client: web` + v2 兼容 `checkinWeb`），节省动态码前置 RTT；
 *  - **策略链**：动态码 / 静态码 / 网页兜底 / 同源白名单 URL 依次尝试，命中即停；
 *  - **双载体降级**：`discover` / `appScan` / 策略链任一阶段遇旧 Bearer 鉴权失败自动回退纯 Cookie 重试并清理过期 Bearer；
 *  - **同源安全护栏**：`QR_URL_POST`/`QR_URL_GET` 严格校验 scheme 与域名白名单，Origin/Referer 强制对齐目标源；
 *  - **紧凑动态重试预算**：动态码限制最多 2 次、退避上限 500ms、仅对传输层/5xx 快速重试；
 *  - **实时进度回调**：`signInAll(..., onProgress = ...)` 每完成一个账号立即回调，同时保持结果顺序。
 */
class SignInEngine(
    private val api: RainCheckApi,
    private val profile: ProtocolProfile,
    private val onAccountUpdated: (Account) -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    private val updateMutex = Mutex()

    /** 从服务端推断当前进行中的课堂（找不到或失败返回 null）。 */
    suspend fun discover(account: Account, ticket: QrTicket? = null): LessonContext? {
        val ref = AccountRef(account)
        return when (val outcome = discoverDetailed(ref, ticket)) {
            is DiscoverOutcome.Found -> outcome.context
            else -> null
        }
    }

    fun strategiesFor(ticket: QrTicket): List<StrategySpec> {
        val ordered = profile.orderedStrategies(ticket.kind)
        return ordered.filter { spec ->
            spec.requires.all { key ->
                when (key) {
                    "lessonId" -> true // lessonId 可在运行期由 appScan 或 discover 注入
                    "c" -> !ticket.dynamicCode.isNullOrBlank()
                    "t" -> !ticket.timestamp.isNullOrBlank()
                    "s" -> !ticket.signature.isNullOrBlank()
                    else -> !ticket.params[key].isNullOrBlank()
                }
            }
        }.filter { spec ->
            if (isQrUrlStrategy(spec.id)) !ticket.url.isNullOrBlank() else spec.endpoint != null
        }
    }

    /** 单账号签到。 */
    suspend fun signIn(account: Account, ticket: QrTicket, options: SignOptions = SignOptions()): SignResult {
        val startedMs = nowMillis()
        val attempts = mutableListOf<StrategyAttempt>()
        val currentRef = AccountRef(account)

        if (!account.hasCredential) {
            return buildResult(
                currentRef = currentRef,
                state = SignState.AUTH_REQUIRED,
                message = "账号没有配置 token / sessionid",
                startedMs = startedMs,
                attempts = attempts,
            )
        }

        if (ticket.kind == TicketKind.LOGIN) {
            return buildResult(
                currentRef = currentRef,
                state = SignState.NO_CONTEXT,
                message = "这是登录二维码而非课堂签到码；如需添加账号请前往「账号」页使用手机号验证码登录或手动导入",
                startedMs = startedMs,
                attempts = attempts,
            )
        }

        val runQrVerifyFirst = shouldRunQrVerify(ticket, options)
        val runAppScanFirst = shouldRunAppScan(ticket, options)
        val allCandidates = strategiesFor(ticket).let { list ->
            val wanted = options.strategyIds?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            if (wanted == null) list else list.filter { wanted.contains(it.id) }
        }
        if (allCandidates.isEmpty() && !runQrVerifyFirst && !runAppScanFirst) {
            return buildResult(
                currentRef = currentRef,
                state = SignState.NO_CONTEXT,
                message = "profile 没有适用于 ${ticket.kind} 的策略",
                lessonId = ticket.lessonId,
                startedMs = startedMs,
                attempts = attempts,
            )
        }

        // 严格演练模式：绝对不发起任何网络请求（包括跳过 qrVerify、appScan 与 discover()）
        if (options.dryRun) {
            if (runQrVerifyFirst) {
                attempts += simulateQrVerifyDryRun(currentRef.account, ticket)
            }
            if (runAppScanFirst) {
                attempts += simulateAppScanDryRun(currentRef.account, ticket)
            }
            val dryContext = LessonContext(
                lessonId = ticket.lessonId ?: "<discover>",
                classroomId = ticket.classroomId,
            )
            for (spec in allCandidates) {
                val variables = buildVars(currentRef.account, dryContext, ticket, spec)
                attempts += simulateDryRun(currentRef.account, spec, variables, ticket)
            }
            return buildResult(
                currentRef = currentRef,
                state = SignState.DRY_RUN,
                message = "演练模式：已模拟 ${attempts.size} 条策略，未发起网络请求",
                strategy = attempts.firstOrNull()?.strategy ?: allCandidates.firstOrNull()?.id,
                lessonId = ticket.lessonId,
                startedMs = startedMs,
                attempts = attempts,
            )
        }

        var bestFailure: FailureCandidate? = null
        var context: LessonContext? = null

        // 优先级 #1（动态二维码 URL）：实网抓包实证两步动态码核验（POST /api/v3/mini-program/qr-code/verify ->
        // POST /api/v3/lesson/checkin source=1 + ticket），直接换取服务端短效 ticket 并兼容 Web/MiniProgram 鉴权。
        if (runQrVerifyFirst) {
            when (val qrVerifyOutcome = runQrVerifyCheckin(currentRef, ticket, options, startedMs, attempts)) {
                is AppScanOutcome.Terminal -> return qrVerifyOutcome.result
                is AppScanOutcome.Fallthrough -> {
                    if (qrVerifyOutcome.discoveredContext != null) {
                        context = qrVerifyOutcome.discoveredContext
                    }
                    if (qrVerifyOutcome.bestFailure != null) {
                        bestFailure = pickBetterFailure(bestFailure, qrVerifyOutcome.bestFailure)
                    }
                }
            }
        }

        // 优先级 #2（或非动态二维码 URL 的优先级 #1）：官方 IPA 1.3.6 两步扫码签到
        // POST /api/v3/app/scan -> POST /api/v3/lesson/checkin source=21
        if (runAppScanFirst) {
            when (val appScanOutcome = runAppScanCheckin(currentRef, ticket, options, startedMs, attempts)) {
                is AppScanOutcome.Terminal -> return appScanOutcome.result
                is AppScanOutcome.Fallthrough -> {
                    if (appScanOutcome.discoveredContext != null) {
                        context = appScanOutcome.discoveredContext
                    }
                    if (appScanOutcome.bestFailure != null) {
                        bestFailure = pickBetterFailure(bestFailure, appScanOutcome.bestFailure)
                    }
                }
            }
        }

        // 惰性课堂上下文发现：仅在未获得 lessonId 且存在依赖 lessonId 的后续策略时才调用 activeLesson
        var discoverFailure: DiscoverOutcome? = null
        var discoverSuccessAttempts: List<StrategyAttempt> = emptyList()
        var discoverInsertIndex = 0
        if (context == null) {
            if (!ticket.lessonId.isNullOrBlank()) {
                context = LessonContext(ticket.lessonId, ticket.classroomId)
            } else if (allCandidates.any { it.requires.contains("lessonId") }) {
                when (val outcome = discoverDetailed(currentRef, ticket)) {
                    is DiscoverOutcome.Found -> {
                        discoverInsertIndex = attempts.size
                        discoverSuccessAttempts = outcome.attempts
                        context = outcome.context
                    }
                    is DiscoverOutcome.AuthRequired -> {
                        attempts += outcome.attempts
                        val lastDiscover = outcome.attempts.lastOrNull()
                        return buildResult(
                            currentRef = currentRef,
                            state = SignState.AUTH_REQUIRED,
                            message = appendHostMismatchHintIfNeeded(outcome.message, currentRef.account, ticket),
                            strategy = lastDiscover?.strategy,
                            httpStatus = lastDiscover?.httpStatus,
                            businessCode = lastDiscover?.code,
                            startedMs = startedMs,
                            attempts = attempts,
                        )
                    }
                    is DiscoverOutcome.NetworkError -> {
                        attempts += outcome.attempts
                        discoverFailure = outcome
                        val lastDiscover = outcome.attempts.lastOrNull()
                        bestFailure = pickBetterFailure(
                            bestFailure,
                            FailureCandidate(
                                priority = 150,
                                state = SignState.ERROR,
                                strategyId = lastDiscover?.strategy ?: DISCOVER_STRATEGY_ID,
                                httpStatus = lastDiscover?.httpStatus,
                                businessCode = lastDiscover?.code,
                                message = outcome.message,
                            ),
                        )
                    }
                    is DiscoverOutcome.NotFound -> {
                        attempts += outcome.attempts
                        discoverFailure = outcome
                        val lastDiscover = outcome.attempts.lastOrNull()
                        bestFailure = pickBetterFailure(
                            bestFailure,
                            FailureCandidate(
                                priority = 150,
                                state = SignState.NO_CONTEXT,
                                strategyId = lastDiscover?.strategy ?: DISCOVER_STRATEGY_ID,
                                httpStatus = lastDiscover?.httpStatus,
                                businessCode = lastDiscover?.code,
                                message = outcome.message,
                            ),
                        )
                    }
                }
            }
        }

        fun attemptsWithDiscover(): List<StrategyAttempt> =
            if (discoverSuccessAttempts.isEmpty()) {
                attempts
            } else {
                attempts.subList(0, discoverInsertIndex) +
                    discoverSuccessAttempts +
                    attempts.subList(discoverInsertIndex, attempts.size)
            }

        // 当缺少 lessonId 时，仅保留不依赖 lessonId 且合法同源的策略（如白名单 QR_URL_*），避免误拦截
        val candidates = if (context != null) {
            allCandidates
        } else {
            allCandidates.filter { spec ->
                !spec.requires.contains("lessonId") &&
                    (!isQrUrlStrategy(spec.id) || (ticket.url != null && profile.isAllowedQrUrl(ticket.url, currentRef.account)))
            }
        }

        if (candidates.isEmpty()) {
            val allAttempts = attemptsWithDiscover()
            val chosen = bestFailure
            if (chosen != null) {
                val safeState = if (chosen.state.isSuccessLike) SignState.FAILED else chosen.state
                return buildResult(
                    currentRef = currentRef,
                    state = safeState,
                    message = appendHostMismatchHintIfNeeded(chosen.message, currentRef.account, ticket),
                    strategy = chosen.strategyId ?: allAttempts.lastOrNull()?.strategy,
                    lessonId = context?.lessonId ?: ticket.lessonId,
                    httpStatus = chosen.httpStatus,
                    businessCode = chosen.businessCode,
                    startedMs = startedMs,
                    attempts = allAttempts,
                )
            }
            return when (val fail = discoverFailure) {
                is DiscoverOutcome.NetworkError -> buildResult(
                    currentRef = currentRef,
                    state = SignState.ERROR,
                    message = appendHostMismatchHintIfNeeded(fail.message, currentRef.account, ticket),
                    strategy = allAttempts.lastOrNull()?.strategy,
                    httpStatus = fail.attempts.lastOrNull()?.httpStatus,
                    businessCode = fail.attempts.lastOrNull()?.code,
                    startedMs = startedMs,
                    attempts = allAttempts,
                )
                is DiscoverOutcome.NotFound -> buildResult(
                    currentRef = currentRef,
                    state = SignState.NO_CONTEXT,
                    message = appendHostMismatchHintIfNeeded(fail.message, currentRef.account, ticket),
                    strategy = allAttempts.lastOrNull()?.strategy,
                    httpStatus = fail.attempts.lastOrNull()?.httpStatus,
                    businessCode = fail.attempts.lastOrNull()?.code,
                    startedMs = startedMs,
                    attempts = allAttempts,
                )
                else -> buildResult(
                    currentRef = currentRef,
                    state = SignState.NO_CONTEXT,
                    message = appendHostMismatchHintIfNeeded(
                        "无法确定 lessonId，请确认二维码属于进行中的课堂",
                        currentRef.account,
                        ticket,
                    ),
                    strategy = allAttempts.lastOrNull()?.strategy,
                    startedMs = startedMs,
                    attempts = allAttempts,
                )
            }
        }

        for (spec in candidates) {
            val variables = buildVars(currentRef.account, context, ticket, spec)
            val outcome = runStrategy(currentRef, spec, variables, context, ticket, options)
            attempts += outcome.attempts
            val finalAttempt = outcome.attempts.lastOrNull() ?: continue
            val classified = outcome.finalState

            if (classified == SignState.SUCCESS || classified == SignState.ALREADY) {
                val defaultMsg = if (classified == SignState.ALREADY) "已签到" else "签到成功"
                val effectiveMsg = finalAttempt.message?.takeIf { it.isNotBlank() } ?: defaultMsg
                return buildResult(
                    currentRef = currentRef,
                    state = classified,
                    message = effectiveMsg,
                    strategy = spec.id,
                    lessonId = context?.lessonId,
                    httpStatus = finalAttempt.httpStatus,
                    businessCode = finalAttempt.code,
                    startedMs = startedMs,
                    attempts = attempts,
                )
            }

            val effectiveFailureMsg = finalAttempt.message?.takeIf { it.isNotBlank() }
                ?: finalAttempt.httpStatus?.let { "HTTP $it（空响应）" }
                ?: "策略执行失败"

            if (classified == SignState.AUTH_REQUIRED) {
                return buildResult(
                    currentRef = currentRef,
                    state = SignState.AUTH_REQUIRED,
                    message = appendHostMismatchHintIfNeeded(effectiveFailureMsg, currentRef.account, ticket),
                    strategy = spec.id,
                    lessonId = context?.lessonId,
                    httpStatus = finalAttempt.httpStatus,
                    businessCode = finalAttempt.code,
                    startedMs = startedMs,
                    attempts = attemptsWithDiscover(),
                )
            }

            if (classified == SignState.TICKET_EXPIRED && options.stopWhenTicketExpired) {
                return buildResult(
                    currentRef = currentRef,
                    state = SignState.TICKET_EXPIRED,
                    message = appendHostMismatchHintIfNeeded(effectiveFailureMsg, currentRef.account, ticket),
                    strategy = spec.id,
                    lessonId = context?.lessonId,
                    httpStatus = finalAttempt.httpStatus,
                    businessCode = finalAttempt.code,
                    startedMs = startedMs,
                    attempts = attemptsWithDiscover(),
                )
            }

            bestFailure = pickBetterFailure(
                bestFailure,
                FailureCandidate(
                    priority = failurePriority(
                        state = classified,
                        strategyId = spec.id,
                        httpStatus = finalAttempt.httpStatus,
                        businessCode = finalAttempt.code,
                        isHtmlBody = outcome.lastWasHtml,
                        hasJsonMessage = outcome.lastHadJsonMessage,
                    ),
                    state = classified,
                    strategyId = spec.id,
                    httpStatus = finalAttempt.httpStatus,
                    businessCode = finalAttempt.code,
                    message = effectiveFailureMsg,
                ),
            )
            log("${currentRef.account.label}: ${spec.id} 未通过 - $effectiveFailureMsg")
        }

        val networkAttempts = attempts.filter {
            it.httpStatus != null && it.strategy != DISCOVER_STRATEGY_ID
        }
        val allNetworkErrors = networkAttempts.isNotEmpty() && networkAttempts.all {
            classify(
                httpStatus = it.httpStatus,
                businessCode = it.code,
                message = it.message,
                bodyText = "",
            ) == SignState.ERROR
        }

        val chosen = bestFailure
        val resolvedState: SignState
        val resolvedStrategy: String?
        val resolvedHttpStatus: Int?
        val resolvedBusinessCode: Int?
        val resolvedMessage: String

        when {
            allNetworkErrors -> {
                resolvedState = SignState.ERROR
                resolvedStrategy = chosen?.strategyId ?: networkAttempts.lastOrNull()?.strategy
                resolvedHttpStatus = chosen?.httpStatus ?: networkAttempts.lastOrNull()?.httpStatus
                resolvedBusinessCode = chosen?.businessCode ?: networkAttempts.lastOrNull()?.code
                resolvedMessage = chosen?.message ?: networkAttempts.lastOrNull()?.message ?: "网络连接异常"
            }
            chosen != null -> {
                resolvedState = if (chosen.state.isSuccessLike) SignState.FAILED else chosen.state
                resolvedStrategy = chosen.strategyId ?: attempts.lastOrNull()?.strategy
                resolvedHttpStatus = chosen.httpStatus
                resolvedBusinessCode = chosen.businessCode
                resolvedMessage = chosen.message
            }
            else -> {
                resolvedState = SignState.FAILED
                resolvedStrategy = attempts.lastOrNull()?.strategy
                resolvedHttpStatus = attempts.lastOrNull()?.httpStatus
                resolvedBusinessCode = attempts.lastOrNull()?.code
                resolvedMessage = attempts.lastOrNull()?.message?.takeIf { it.isNotBlank() } ?: "所有策略均被拒绝"
            }
        }

        return buildResult(
            currentRef = currentRef,
            state = resolvedState,
            message = appendHostMismatchHintIfNeeded(resolvedMessage, currentRef.account, ticket),
            strategy = resolvedStrategy,
            lessonId = context?.lessonId,
            httpStatus = resolvedHttpStatus,
            businessCode = resolvedBusinessCode,
            startedMs = startedMs,
            attempts = attemptsWithDiscover(),
        )
    }

    /** 多账号并发签到（保持输入顺序，支持 [onProgress] 实时单账号回调）。 */
    suspend fun signInAll(
        accounts: List<Account>,
        ticket: QrTicket,
        options: SignOptions = SignOptions(),
        onProgress: ((SignResult) -> Unit)? = null,
    ): SignBatchReport {
        val started = nowMillis()
        val targets = accounts.filter { it.enabled }
        if (targets.isEmpty()) {
            return SignBatchReport(emptyList(), started, nowMillis(), ticket)
        }
        val semaphore = Semaphore(options.concurrency)
        val progressMutex = Mutex()
        val results = coroutineScope {
            targets.mapIndexed { index, account ->
                async {
                    if (!options.dryRun && options.staggerMs > 0 && index > 0) {
                        delay(index * options.staggerMs)
                    }
                    semaphore.withPermit {
                        val res = try {
                            signIn(account, ticket, options)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (error: Throwable) {
                            SignResult(
                                accountId = account.id,
                                label = account.label,
                                state = SignState.ERROR,
                                message = error.message ?: error::class.simpleName ?: "未知错误",
                                host = account.host,
                                elapsedMs = (nowMillis() - started).coerceAtLeast(0L),
                                timestampMs = nowMillis(),
                            )
                        }
                        if (onProgress != null) {
                            progressMutex.withLock { onProgress(res) }
                        }
                        res
                    }
                }
            }.awaitAll()
        }
        return SignBatchReport(results, started, nowMillis(), ticket)
    }

    // ---------------------------------------------------------------- 上下文发现

    private suspend fun discoverDetailed(currentRef: AccountRef, ticket: QrTicket?): DiscoverOutcome {
        val initialActive = api.call(currentRef.account, "activeLesson")
        val recorded = mutableListOf(makeDiscoverAttempt(initialActive, currentRef.account))
        var active = initialActive

        val hasBearer = !currentRef.account.bearer.isNullOrBlank()
        val hasSession = !currentRef.account.sessionId.isNullOrBlank()

        if (!initialActive.ok && hasBearer && hasSession && isDiscoverAuthFailure(initialActive)) {
            val cookieOnlyAccount = currentRef.account.copy(bearer = null)
            val retryActive = api.call(cookieOnlyAccount, "activeLesson")
            recorded += makeDiscoverAttempt(retryActive, cookieOnlyAccount)
            active = retryActive
            if (retryActive.ok) {
                applyCookieFallbackAccepted(currentRef, cookieOnlyAccount, retryActive.auth, markOk = true)
            }
        } else {
            applyAuthUpdateIfChanged(currentRef, initialActive.auth, markOk = initialActive.ok)
        }

        if (active.httpStatus == -1) {
            return DiscoverOutcome.NetworkError(
                message = "查询进行中课堂网络异常: ${active.body.take(120)}",
                attempts = recorded,
            )
        }
        if (isDiscoverAuthFailure(active)) {
            return DiscoverOutcome.AuthRequired(
                message = active.message?.takeIf { it.isNotBlank() } ?: mapServerDiagnosticMessage(active),
                attempts = recorded,
            )
        }
        if (!active.ok && (active.httpStatus >= 500 || profile.result.retryHttpStatus.contains(active.httpStatus))) {
            return DiscoverOutcome.NetworkError(
                message = active.message?.takeIf { it.isNotBlank() } ?: "查询进行中课堂服务端异常 (HTTP ${active.httpStatus})",
                attempts = recorded,
            )
        }

        if (active.ok) {
            val lessons = extractLessonsFromResponse(active)
            val matched = when {
                ticket?.classroomId != null ->
                    lessons.firstOrNull { it.classroomId == ticket.classroomId } ?: lessons.firstOrNull()
                else -> lessons.firstOrNull()
            }
            if (matched != null) return DiscoverOutcome.Found(matched, recorded)
        }

        return DiscoverOutcome.NotFound(
            message = "无法确定 lessonId，请确认二维码属于进行中的课堂",
            attempts = recorded,
        )
    }

    private fun isDiscoverAuthFailure(result: ApiResult): Boolean {
        if (result.httpStatus == 401) return true
        if (result.httpStatus == 403) {
            if (isCsrf403(result.httpStatus, result.message, result.body)) return true
            return matchesAnyKeyword(safeTextForKeywords(result), profile.result.authKeywords)
        }
        if (!result.ok && result.code == 401) return true
        if (!result.ok && matchesAnyKeyword(safeTextForKeywords(result), profile.result.authKeywords)) return true
        return false
    }

    private fun safeTextForKeywords(result: ApiResult): String {
        val trimmed = result.message?.trim().orEmpty()
        if (trimmed.isNotEmpty()) return trimmed
        if (result.isHtmlBody) return RainCheckApi.extractHtmlTitle(result.body).orEmpty()
        return result.body
    }

    private fun makeDiscoverAttempt(result: ApiResult, account: Account): StrategyAttempt {
        val endpointPath = runCatching { profile.endpoint("activeLesson").path }
            .getOrDefault("/api/v3/classroom/on-lesson-upcoming-exam")
        val url = result.requestUrl.ifBlank { "${account.scheme}://${account.host}$endpointPath" }
        return StrategyAttempt(
            strategy = DISCOVER_STRATEGY_ID,
            httpStatus = result.httpStatus,
            code = result.code,
            message = mapServerDiagnosticMessage(result),
            ok = result.ok,
            requestLine = "GET $url",
            responseBody = result.body.take(2000),
            elapsedMs = result.elapsedMs,
            method = "GET",
            url = url,
            rawSnippet = result.rawSnippet,
            finalUrl = result.finalUrl,
        )
    }

    // ---------------------------------------------------------------- 实网实证两步动态码核验签到（qr-code/verify）

    private fun shouldRunQrVerify(ticket: QrTicket, options: SignOptions): Boolean {
        if (!profile.endpoints.containsKey("qrVerify") || !profile.endpoints.containsKey("checkinVerifiedTicket")) {
            return false
        }
        if (ticket.kind != TicketKind.DYNAMIC_CHECKIN || ticket.raw.isBlank() || ticket.url.isNullOrBlank()) {
            return false
        }
        val wanted = options.strategyIds?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
        if (wanted != null) {
            return wanted.contains(QR_VERIFY_STRATEGY_ID) || wanted.contains(QR_VERIFY_WEB_STRATEGY_ID)
        }
        return true
    }

    private fun resolveQrVerifyTimeMs(ticket: QrTicket): Long {
        val now = nowMillis()
        val rawT = ticket.timestamp?.trim()
        if (rawT != null && rawT.length == 13 && rawT.all { it in '0'..'9' }) {
            val qrTs = rawT.toLongOrNull()
            if (qrTs != null && qrTs > now && (qrTs - now) <= 30_000L) {
                return qrTs
            }
        }
        return now
    }

    private fun simulateQrVerifyDryRun(account: Account, ticket: QrTicket): StrategyAttempt {
        val endpoint = profile.endpoint("qrVerify")
        val vars = Template.varsOf("qrRaw" to ticket.raw, "qrTime" to resolveQrVerifyTimeMs(ticket))
        val base = "${account.scheme}://${account.host}"
        val path = Template.renderPath(endpoint.path, vars)
        val url = api.buildUrl(base, path, Template.renderMap(endpoint.query, vars))
        val body = endpoint.body?.let { Template.renderBody(it, vars) }
        val method = endpoint.method.uppercase()
        return StrategyAttempt(
            strategy = QR_VERIFY_STRATEGY_ID,
            ok = false,
            message = "演练模式，未发送",
            requestLine = "$method $url",
            requestBody = body?.toString(),
            method = method,
            url = url,
        )
    }

    private suspend fun runQrVerifyCheckin(
        currentRef: AccountRef,
        ticket: QrTicket,
        options: SignOptions,
        startedMs: Long,
        attempts: MutableList<StrategyAttempt>,
    ): AppScanOutcome {
        var bestVerifyFailure: FailureCandidate? = null
        val verifyVars = Template.varsOf(
            "qrRaw" to ticket.raw,
            "qrTime" to resolveQrVerifyTimeMs(ticket),
        )
        val base = "${currentRef.account.scheme}://${currentRef.account.host}"

        val step1Call = callEndpointForAppScan(
            currentRef = currentRef,
            endpointKey = "qrVerify",
            vars = verifyVars,
            strategyId = QR_VERIFY_STRATEGY_ID,
            referer = null,
            extraHeaders = emptyMap(),
            markOkOnSuccess = false,
            options = options,
        )
        attempts += step1Call.attempts

        if (step1Call.result.httpStatus == 404 || step1Call.result.httpStatus == 405) {
            bestVerifyFailure = pickBetterFailure(
                bestVerifyFailure,
                FailureCandidate(
                    priority = 100,
                    state = SignState.FAILED,
                    strategyId = QR_VERIFY_STRATEGY_ID,
                    httpStatus = step1Call.result.httpStatus,
                    businessCode = step1Call.result.code,
                    message = mapServerDiagnosticMessage(step1Call.result),
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestVerifyFailure)
        }

        var effectiveStep1 = step1Call
        var effectiveStep1StrategyId = QR_VERIFY_STRATEGY_ID
        var step1UsedWebClient = false

        val shouldRetryStep1WithWeb = !step1Call.result.ok && (
            step1Call.state == SignState.AUTH_REQUIRED ||
                step1Call.result.httpStatus == 400 ||
                step1Call.result.httpStatus == 403
            )
        if (shouldRetryStep1WithWeb) {
            val webStep1Call = callEndpointForAppScan(
                currentRef = currentRef,
                endpointKey = "qrVerify",
                vars = verifyVars,
                strategyId = QR_VERIFY_WEB_STRATEGY_ID,
                referer = "$base/v2/web/index",
                extraHeaders = mapOf("X-Client" to "web"),
                markOkOnSuccess = false,
                options = options,
            )
            attempts += webStep1Call.attempts

            if (webStep1Call.result.ok) {
                effectiveStep1 = webStep1Call
                effectiveStep1StrategyId = QR_VERIFY_WEB_STRATEGY_ID
                step1UsedWebClient = true
            } else if (webStep1Call.result.httpStatus != 404 &&
                webStep1Call.result.httpStatus != 405 &&
                webStep1Call.result.httpStatus != 400
            ) {
                effectiveStep1 = webStep1Call
                effectiveStep1StrategyId = QR_VERIFY_WEB_STRATEGY_ID
            }
        }

        val verifyRes = effectiveStep1.result
        val verifyState = effectiveStep1.state
        val verifyDiagMsg = mapServerDiagnosticMessage(verifyRes)

        if (verifyState == SignState.AUTH_REQUIRED) {
            bestVerifyFailure = pickBetterFailure(
                bestVerifyFailure,
                FailureCandidate(
                    priority = 140,
                    state = SignState.AUTH_REQUIRED,
                    strategyId = effectiveStep1StrategyId,
                    httpStatus = verifyRes.httpStatus,
                    businessCode = verifyRes.code,
                    message = verifyDiagMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestVerifyFailure)
        }

        if (verifyRes.httpStatus == 404 || verifyRes.httpStatus == 405) {
            bestVerifyFailure = pickBetterFailure(
                bestVerifyFailure,
                FailureCandidate(
                    priority = 100,
                    state = SignState.FAILED,
                    strategyId = effectiveStep1StrategyId,
                    httpStatus = verifyRes.httpStatus,
                    businessCode = verifyRes.code,
                    message = verifyDiagMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestVerifyFailure)
        }

        if (verifyRes.code == 51203) {
            val exactMsg = verifyRes.message?.trim()?.takeIf { it.isNotEmpty() } ?: "二维码无效或已过期（51203）"
            val indicatesExpiry = matchesAnyKeyword(exactMsg, APP_SCAN_EXPIRED_KEYWORDS)
            if (indicatesExpiry && options.stopWhenTicketExpired) {
                return AppScanOutcome.Terminal(
                    buildResult(
                        currentRef = currentRef,
                        state = SignState.TICKET_EXPIRED,
                        message = appendHostMismatchHintIfNeeded(exactMsg, currentRef.account, ticket),
                        strategy = effectiveStep1StrategyId,
                        lessonId = ticket.lessonId,
                        httpStatus = verifyRes.httpStatus,
                        businessCode = 51203,
                        startedMs = startedMs,
                        attempts = attempts,
                    ),
                )
            }
            bestVerifyFailure = pickBetterFailure(
                bestVerifyFailure,
                FailureCandidate(
                    priority = 400,
                    state = if (indicatesExpiry) SignState.TICKET_EXPIRED else SignState.FAILED,
                    strategyId = effectiveStep1StrategyId,
                    httpStatus = verifyRes.httpStatus,
                    businessCode = 51203,
                    message = exactMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestVerifyFailure)
        }

        if (verifyRes.httpStatus == -1 || verifyRes.httpStatus in 500..599) {
            if (verifyState == SignState.TICKET_EXPIRED && options.stopWhenTicketExpired) {
                return AppScanOutcome.Terminal(
                    buildResult(
                        currentRef = currentRef,
                        state = SignState.TICKET_EXPIRED,
                        message = appendHostMismatchHintIfNeeded(verifyDiagMsg, currentRef.account, ticket),
                        strategy = effectiveStep1StrategyId,
                        lessonId = ticket.lessonId,
                        httpStatus = verifyRes.httpStatus,
                        businessCode = verifyRes.code,
                        startedMs = startedMs,
                        attempts = attempts,
                    ),
                )
            }
            bestVerifyFailure = pickBetterFailure(
                bestVerifyFailure,
                FailureCandidate(
                    priority = 200,
                    state = SignState.ERROR,
                    strategyId = effectiveStep1StrategyId,
                    httpStatus = verifyRes.httpStatus,
                    businessCode = verifyRes.code,
                    message = verifyDiagMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestVerifyFailure)
        }

        if (verifyRes.ok) {
            val data = verifyRes.data()
            val verifiedLessonId = data?.firstNonBlankString("lessonId", "lesson_id")
            val verifiedTicket = data?.firstNonBlankString("ticket")
            val verifiedClassroomId = data?.firstNonBlankString("classroomId", "classroom_id")
            val verifiedTitle = data?.firstNonBlankString("title", "classroom_name")

            if (!verifiedLessonId.isNullOrBlank() && !verifiedTicket.isNullOrBlank()) {
                val discoveredContext = LessonContext(
                    lessonId = verifiedLessonId,
                    classroomId = verifiedClassroomId ?: ticket.classroomId,
                    name = verifiedTitle,
                )
                val webReferer = discoveredContext.classroomId?.takeIf { it.isNotBlank() }
                    ?.let { "$base/v2/web/studentLog/$it" }
                    ?: "$base/v2/web/index"
                val checkinVars = Template.varsOf(
                    "lessonId" to verifiedLessonId,
                    "ticket" to verifiedTicket,
                )

                if (step1UsedWebClient) {
                    val webStep2Call = callEndpointForAppScan(
                        currentRef = currentRef,
                        endpointKey = "checkinVerifiedTicket",
                        vars = checkinVars,
                        strategyId = QR_VERIFY_WEB_STRATEGY_ID,
                        referer = webReferer,
                        extraHeaders = mapOf("X-Client" to "web"),
                        markOkOnSuccess = true,
                        options = options,
                    )
                    attempts += webStep2Call.attempts

                    val evaluated = evaluateAppScanStep2(
                        call = webStep2Call,
                        strategyId = QR_VERIFY_WEB_STRATEGY_ID,
                        lessonId = verifiedLessonId,
                        ticket = ticket,
                        options = options,
                        startedMs = startedMs,
                        currentRef = currentRef,
                        attempts = attempts,
                        abortOnAuthExpired = false,
                    )
                    if (evaluated.terminal != null) return AppScanOutcome.Terminal(evaluated.terminal)
                    if (evaluated.failure != null) bestVerifyFailure = pickBetterFailure(bestVerifyFailure, evaluated.failure)
                } else {
                    val step2Call = callEndpointForAppScan(
                        currentRef = currentRef,
                        endpointKey = "checkinVerifiedTicket",
                        vars = checkinVars,
                        strategyId = QR_VERIFY_STRATEGY_ID,
                        referer = null,
                        extraHeaders = emptyMap(),
                        markOkOnSuccess = true,
                        options = options,
                    )
                    attempts += step2Call.attempts

                    if (step2Call.state == SignState.AUTH_REQUIRED) {
                        val webRetryCall = callEndpointForAppScan(
                            currentRef = currentRef,
                            endpointKey = "checkinVerifiedTicket",
                            vars = checkinVars,
                            strategyId = QR_VERIFY_WEB_STRATEGY_ID,
                            referer = webReferer,
                            extraHeaders = mapOf("X-Client" to "web"),
                            markOkOnSuccess = true,
                            options = options,
                        )
                        attempts += webRetryCall.attempts

                        val evaluated = evaluateAppScanStep2(
                            call = webRetryCall,
                            strategyId = QR_VERIFY_WEB_STRATEGY_ID,
                            lessonId = verifiedLessonId,
                            ticket = ticket,
                            options = options,
                            startedMs = startedMs,
                            currentRef = currentRef,
                            attempts = attempts,
                            abortOnAuthExpired = false,
                        )
                        if (evaluated.terminal != null) return AppScanOutcome.Terminal(evaluated.terminal)
                        if (evaluated.failure != null) bestVerifyFailure = pickBetterFailure(bestVerifyFailure, evaluated.failure)
                    } else {
                        val evaluated = evaluateAppScanStep2(
                            call = step2Call,
                            strategyId = QR_VERIFY_STRATEGY_ID,
                            lessonId = verifiedLessonId,
                            ticket = ticket,
                            options = options,
                            startedMs = startedMs,
                            currentRef = currentRef,
                            attempts = attempts,
                            abortOnAuthExpired = true,
                        )
                        if (evaluated.terminal != null) return AppScanOutcome.Terminal(evaluated.terminal)
                        if (evaluated.failure != null) bestVerifyFailure = pickBetterFailure(bestVerifyFailure, evaluated.failure)
                    }
                }

                return AppScanOutcome.Fallthrough(
                    discoveredContext = discoveredContext,
                    bestFailure = bestVerifyFailure,
                )
            }

            if (!verifiedLessonId.isNullOrBlank()) {
                val discoveredContext = LessonContext(
                    lessonId = verifiedLessonId,
                    classroomId = verifiedClassroomId ?: ticket.classroomId,
                    name = verifiedTitle,
                )
                return AppScanOutcome.Fallthrough(discoveredContext = discoveredContext, bestFailure = null)
            }

            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = null)
        }

        if (verifyState == SignState.TICKET_EXPIRED && options.stopWhenTicketExpired) {
            return AppScanOutcome.Terminal(
                buildResult(
                    currentRef = currentRef,
                    state = SignState.TICKET_EXPIRED,
                    message = appendHostMismatchHintIfNeeded(verifyDiagMsg, currentRef.account, ticket),
                    strategy = effectiveStep1StrategyId,
                    lessonId = ticket.lessonId,
                    httpStatus = verifyRes.httpStatus,
                    businessCode = verifyRes.code,
                    startedMs = startedMs,
                    attempts = attempts,
                ),
            )
        }

        bestVerifyFailure = pickBetterFailure(
            bestVerifyFailure,
            FailureCandidate(
                priority = failurePriority(
                    state = verifyState,
                    strategyId = effectiveStep1StrategyId,
                    httpStatus = verifyRes.httpStatus,
                    businessCode = verifyRes.code,
                    isHtmlBody = verifyRes.isHtmlBody,
                    hasJsonMessage = !verifyRes.message.isNullOrBlank(),
                ),
                state = verifyState,
                strategyId = effectiveStep1StrategyId,
                httpStatus = verifyRes.httpStatus,
                businessCode = verifyRes.code,
                message = verifyDiagMsg,
            ),
        )
        return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestVerifyFailure)
    }

    // ---------------------------------------------------------------- 官方两步扫码签到（IPA 1.3.6）

    private fun shouldRunAppScan(ticket: QrTicket, options: SignOptions): Boolean {
        if (!profile.endpoints.containsKey("appScan") || !profile.endpoints.containsKey("checkinAppScan")) {
            return false
        }
        if (ticket.kind == TicketKind.LOGIN || ticket.raw.isBlank()) return false
        val wanted = options.strategyIds?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
        if (wanted != null) {
            return wanted.contains(APP_SCAN_STRATEGY_ID) || wanted.contains(APP_SCAN_WEB_STRATEGY_ID)
        }
        return !ticket.url.isNullOrBlank() || ticket.kind == TicketKind.UNKNOWN
    }

    private fun simulateAppScanDryRun(account: Account, ticket: QrTicket): StrategyAttempt {
        val endpoint = profile.endpoint("appScan")
        val vars = Template.varsOf("qrRaw" to ticket.raw)
        val base = "${account.scheme}://${account.host}"
        val path = Template.renderPath(endpoint.path, vars)
        val url = api.buildUrl(base, path, Template.renderMap(endpoint.query, vars))
        val body = endpoint.body?.let { Template.renderBody(it, vars) }
        val method = endpoint.method.uppercase()
        return StrategyAttempt(
            strategy = APP_SCAN_STRATEGY_ID,
            ok = false,
            message = "演练模式，未发送",
            requestLine = "$method $url",
            requestBody = body?.toString(),
            method = method,
            url = url,
        )
    }

    private suspend fun runAppScanCheckin(
        currentRef: AccountRef,
        ticket: QrTicket,
        options: SignOptions,
        startedMs: Long,
        attempts: MutableList<StrategyAttempt>,
    ): AppScanOutcome {
        var bestAppFailure: FailureCandidate? = null

        val step1Call = callEndpointForAppScan(
            currentRef = currentRef,
            endpointKey = "appScan",
            vars = Template.varsOf("qrRaw" to ticket.raw),
            strategyId = APP_SCAN_STRATEGY_ID,
            referer = null,
            extraHeaders = emptyMap(),
            markOkOnSuccess = false,
            options = options,
        )
        attempts += step1Call.attempts

        val scanRes = step1Call.result
        val scanState = step1Call.state
        val scanDiagMsg = mapServerDiagnosticMessage(scanRes)

        // 1) Step 1 在 x-client: app 下返回鉴权失败：不直接误杀仅持有 Web sessionid 的有效账号，交由后续 Web 链验证
        if (scanState == SignState.AUTH_REQUIRED) {
            bestAppFailure = pickBetterFailure(
                bestAppFailure,
                FailureCandidate(
                    priority = 140,
                    state = SignState.AUTH_REQUIRED,
                    strategyId = APP_SCAN_STRATEGY_ID,
                    httpStatus = scanRes.httpStatus,
                    businessCode = scanRes.code,
                    message = scanDiagMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestAppFailure)
        }

        // 2) 旧版服务/本地演练未实现 /api/v3/app/scan（404/405）：记录低优先级轨迹并无缝回退
        if (scanRes.httpStatus == 404 || scanRes.httpStatus == 405) {
            bestAppFailure = pickBetterFailure(
                bestAppFailure,
                FailureCandidate(
                    priority = 100,
                    state = SignState.FAILED,
                    strategyId = APP_SCAN_STRATEGY_ID,
                    httpStatus = scanRes.httpStatus,
                    businessCode = scanRes.code,
                    message = scanDiagMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestAppFailure)
        }

        // 3) 官方 51203：保留原消息；命中过期关键词且允许中止则直接终止
        if (scanRes.code == 51203) {
            val exactMsg = scanRes.message?.trim()?.takeIf { it.isNotEmpty() } ?: "二维码无效或已过期（51203）"
            val indicatesExpiry = matchesAnyKeyword(exactMsg, APP_SCAN_EXPIRED_KEYWORDS)
            if (indicatesExpiry && options.stopWhenTicketExpired) {
                return AppScanOutcome.Terminal(
                    buildResult(
                        currentRef = currentRef,
                        state = SignState.TICKET_EXPIRED,
                        message = appendHostMismatchHintIfNeeded(exactMsg, currentRef.account, ticket),
                        strategy = APP_SCAN_STRATEGY_ID,
                        lessonId = ticket.lessonId,
                        httpStatus = scanRes.httpStatus,
                        businessCode = 51203,
                        startedMs = startedMs,
                        attempts = attempts,
                    ),
                )
            }
            bestAppFailure = pickBetterFailure(
                bestAppFailure,
                FailureCandidate(
                    priority = 400,
                    state = if (indicatesExpiry) SignState.TICKET_EXPIRED else SignState.FAILED,
                    strategyId = APP_SCAN_STRATEGY_ID,
                    httpStatus = scanRes.httpStatus,
                    businessCode = 51203,
                    message = exactMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestAppFailure)
        }

        // 4) 传输异常或 5xx：若显式提示二维码过期则中止，否则无缝回退
        if (scanRes.httpStatus == -1 || scanRes.httpStatus in 500..599) {
            if (scanState == SignState.TICKET_EXPIRED && options.stopWhenTicketExpired) {
                return AppScanOutcome.Terminal(
                    buildResult(
                        currentRef = currentRef,
                        state = SignState.TICKET_EXPIRED,
                        message = appendHostMismatchHintIfNeeded(scanDiagMsg, currentRef.account, ticket),
                        strategy = APP_SCAN_STRATEGY_ID,
                        lessonId = ticket.lessonId,
                        httpStatus = scanRes.httpStatus,
                        businessCode = scanRes.code,
                        startedMs = startedMs,
                        attempts = attempts,
                    ),
                )
            }
            bestAppFailure = pickBetterFailure(
                bestAppFailure,
                FailureCandidate(
                    priority = 200,
                    state = SignState.ERROR,
                    strategyId = APP_SCAN_STRATEGY_ID,
                    httpStatus = scanRes.httpStatus,
                    businessCode = scanRes.code,
                    message = scanDiagMsg,
                ),
            )
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestAppFailure)
        }

        // 5) Step 1 成功：按官方 ScanBean.data.type 分发
        if (scanRes.ok) {
            val data = scanRes.data()
            val scanType = data?.firstNonBlankString("type")?.lowercase()
            val scanValue = data?.firstNonBlankString("value", "lesson_id", "lessonId")
            val scanClassroomId = data?.firstNonBlankString("classroom_id", "classroomId")
            val scanTitle = data?.firstNonBlankString("title", "classroom_name")

            if (scanType == "login" || scanType == "app_web_login") {
                return AppScanOutcome.Terminal(
                    buildResult(
                        currentRef = currentRef,
                        state = SignState.NO_CONTEXT,
                        message = "服务端识别为登录二维码而非课堂签到码",
                        strategy = APP_SCAN_STRATEGY_ID,
                        httpStatus = scanRes.httpStatus,
                        businessCode = scanRes.code,
                        startedMs = startedMs,
                        attempts = attempts,
                    ),
                )
            }
            if (scanType == "classroom") {
                val valueDesc = scanValue ?: "未知"
                return AppScanOutcome.Terminal(
                    buildResult(
                        currentRef = currentRef,
                        state = SignState.NO_CONTEXT,
                        message = "这是加班二维码而非签到码（classroomId=$valueDesc）",
                        strategy = APP_SCAN_STRATEGY_ID,
                        httpStatus = scanRes.httpStatus,
                        businessCode = scanRes.code,
                        startedMs = startedMs,
                        attempts = attempts,
                    ),
                )
            }
            if (scanType == "checkin" && !scanValue.isNullOrBlank()) {
                val discoveredContext = LessonContext(
                    lessonId = scanValue,
                    classroomId = scanClassroomId ?: ticket.classroomId,
                    name = scanTitle,
                )

                // Step 2a: 官方 POST /api/v3/lesson/checkin (source=21, joinIfNotIn=true, x-client: app)
                val step2Call = callEndpointForAppScan(
                    currentRef = currentRef,
                    endpointKey = "checkinAppScan",
                    vars = Template.varsOf("lessonId" to scanValue),
                    strategyId = APP_SCAN_STRATEGY_ID,
                    referer = null,
                    extraHeaders = emptyMap(),
                    markOkOnSuccess = true,
                    options = options,
                )
                attempts += step2Call.attempts

                if (step2Call.state == SignState.AUTH_REQUIRED) {
                    // 实网修复：Web sessionid 账号在 x-client: app 下可能收到 code 50000 UNAUTHENTICATED，
                    // 立即切回 X-Client: web 重试同载荷；若仍未通过则继续复用已发现的 lessonId 走 Web 兜底策略链。
                    val base = "${currentRef.account.scheme}://${currentRef.account.host}"
                    val webReferer = discoveredContext.classroomId?.takeIf { it.isNotBlank() }
                        ?.let { "$base/v2/web/studentLog/$it" }
                        ?: "$base/v2/web/index"
                    val webRetryCall = callEndpointForAppScan(
                        currentRef = currentRef,
                        endpointKey = "checkinAppScan",
                        vars = Template.varsOf("lessonId" to scanValue),
                        strategyId = APP_SCAN_WEB_STRATEGY_ID,
                        referer = webReferer,
                        extraHeaders = mapOf("X-Client" to "web"),
                        markOkOnSuccess = true,
                        options = options,
                    )
                    attempts += webRetryCall.attempts

                    val evaluated = evaluateAppScanStep2(
                        call = webRetryCall,
                        strategyId = APP_SCAN_WEB_STRATEGY_ID,
                        lessonId = scanValue,
                        ticket = ticket,
                        options = options,
                        startedMs = startedMs,
                        currentRef = currentRef,
                        attempts = attempts,
                        abortOnAuthExpired = false,
                    )
                    if (evaluated.terminal != null) return AppScanOutcome.Terminal(evaluated.terminal)
                    if (evaluated.failure != null) bestAppFailure = pickBetterFailure(bestAppFailure, evaluated.failure)
                } else {
                    val evaluated = evaluateAppScanStep2(
                        call = step2Call,
                        strategyId = APP_SCAN_STRATEGY_ID,
                        lessonId = scanValue,
                        ticket = ticket,
                        options = options,
                        startedMs = startedMs,
                        currentRef = currentRef,
                        attempts = attempts,
                        abortOnAuthExpired = true,
                    )
                    if (evaluated.terminal != null) return AppScanOutcome.Terminal(evaluated.terminal)
                    if (evaluated.failure != null) bestAppFailure = pickBetterFailure(bestAppFailure, evaluated.failure)
                }

                // Step 2b: 若 value.length <= 11（旧版 v2 lesson_id），补充尝试 checkinWeb 兜底
                if (scanValue.length <= 11 && profile.endpoints.containsKey("checkinWeb")) {
                    val webCall = callEndpointForAppScan(
                        currentRef = currentRef,
                        endpointKey = "checkinWeb",
                        vars = Template.varsOf("lessonId" to scanValue),
                        strategyId = APP_SCAN_STRATEGY_ID,
                        referer = null,
                        extraHeaders = emptyMap(),
                        markOkOnSuccess = true,
                        options = options,
                    )
                    attempts += webCall.attempts

                    val evaluated = evaluateAppScanStep2(
                        call = webCall,
                        strategyId = APP_SCAN_STRATEGY_ID,
                        lessonId = scanValue,
                        ticket = ticket,
                        options = options,
                        startedMs = startedMs,
                        currentRef = currentRef,
                        attempts = attempts,
                        abortOnAuthExpired = true,
                    )
                    if (evaluated.terminal != null) return AppScanOutcome.Terminal(evaluated.terminal)
                    if (evaluated.failure != null) bestAppFailure = pickBetterFailure(bestAppFailure, evaluated.failure)
                }

                return AppScanOutcome.Fallthrough(
                    discoveredContext = discoveredContext,
                    bestFailure = bestAppFailure,
                )
            }

            // 未携带可识别的 data.type：无缝回退后续策略
            return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = null)
        }

        // 6) Step 1 返回其他非 0 业务错误
        if (scanState == SignState.TICKET_EXPIRED && options.stopWhenTicketExpired) {
            return AppScanOutcome.Terminal(
                buildResult(
                    currentRef = currentRef,
                    state = SignState.TICKET_EXPIRED,
                    message = appendHostMismatchHintIfNeeded(scanDiagMsg, currentRef.account, ticket),
                    strategy = APP_SCAN_STRATEGY_ID,
                    lessonId = ticket.lessonId,
                    httpStatus = scanRes.httpStatus,
                    businessCode = scanRes.code,
                    startedMs = startedMs,
                    attempts = attempts,
                ),
            )
        }

        bestAppFailure = pickBetterFailure(
            bestAppFailure,
            FailureCandidate(
                priority = failurePriority(
                    state = scanState,
                    strategyId = APP_SCAN_STRATEGY_ID,
                    httpStatus = scanRes.httpStatus,
                    businessCode = scanRes.code,
                    isHtmlBody = scanRes.isHtmlBody,
                    hasJsonMessage = !scanRes.message.isNullOrBlank(),
                ),
                state = scanState,
                strategyId = APP_SCAN_STRATEGY_ID,
                httpStatus = scanRes.httpStatus,
                businessCode = scanRes.code,
                message = scanDiagMsg,
            ),
        )
        return AppScanOutcome.Fallthrough(discoveredContext = null, bestFailure = bestAppFailure)
    }

    private data class Step2Eval(
        val terminal: SignResult? = null,
        val failure: FailureCandidate? = null,
    )

    private fun evaluateAppScanStep2(
        call: AppScanCallResult,
        strategyId: String,
        lessonId: String,
        ticket: QrTicket,
        options: SignOptions,
        startedMs: Long,
        currentRef: AccountRef,
        attempts: List<StrategyAttempt>,
        abortOnAuthExpired: Boolean,
    ): Step2Eval {
        val res = call.result
        val state = call.state
        val diagMsg = mapServerDiagnosticMessage(res)

        if (state == SignState.SUCCESS || state == SignState.ALREADY) {
            val defaultMsg = if (state == SignState.ALREADY) "已签到" else "签到成功"
            val rawMsg = res.message?.trim().orEmpty()
            return Step2Eval(
                terminal = buildResult(
                    currentRef = currentRef,
                    state = state,
                    message = rawMsg.ifEmpty { defaultMsg },
                    strategy = strategyId,
                    lessonId = lessonId,
                    httpStatus = res.httpStatus,
                    businessCode = res.code,
                    startedMs = startedMs,
                    attempts = attempts,
                ),
            )
        }

        if (state == SignState.AUTH_REQUIRED && abortOnAuthExpired) {
            return Step2Eval(
                terminal = buildResult(
                    currentRef = currentRef,
                    state = SignState.AUTH_REQUIRED,
                    message = appendHostMismatchHintIfNeeded(diagMsg, currentRef.account, ticket),
                    strategy = strategyId,
                    lessonId = lessonId,
                    httpStatus = res.httpStatus,
                    businessCode = res.code,
                    startedMs = startedMs,
                    attempts = attempts,
                ),
            )
        }

        if (state == SignState.TICKET_EXPIRED && options.stopWhenTicketExpired) {
            return Step2Eval(
                terminal = buildResult(
                    currentRef = currentRef,
                    state = SignState.TICKET_EXPIRED,
                    message = appendHostMismatchHintIfNeeded(diagMsg, currentRef.account, ticket),
                    strategy = strategyId,
                    lessonId = lessonId,
                    httpStatus = res.httpStatus,
                    businessCode = res.code,
                    startedMs = startedMs,
                    attempts = attempts,
                ),
            )
        }

        return Step2Eval(
            failure = FailureCandidate(
                priority = failurePriority(
                    state = state,
                    strategyId = strategyId,
                    httpStatus = res.httpStatus,
                    businessCode = res.code,
                    isHtmlBody = res.isHtmlBody,
                    hasJsonMessage = !res.message.isNullOrBlank(),
                ),
                state = state,
                strategyId = strategyId,
                httpStatus = res.httpStatus,
                businessCode = res.code,
                message = diagMsg,
            ),
        )
    }

    private data class AppScanCallResult(
        val result: ApiResult,
        val state: SignState,
        val attempts: List<StrategyAttempt>,
    )

    private suspend fun callEndpointForAppScan(
        currentRef: AccountRef,
        endpointKey: String,
        vars: Map<String, JsonElement>,
        strategyId: String,
        referer: String?,
        extraHeaders: Map<String, String>,
        markOkOnSuccess: Boolean,
        options: SignOptions,
    ): AppScanCallResult {
        val endpoint = profile.endpoint(endpointKey)
        val reqBody = endpoint.body?.let { Template.renderBody(it, vars) }
        val recorded = mutableListOf<StrategyAttempt>()
        var triedCookieOnlyFallback = false
        val fastMaxAttempts = minOf(options.maxAttemptsPerStrategy, 2)
        val fastBackoffMs = minOf(options.baseBackoffMs, 250L)

        var lastResult: ApiResult? = null
        var lastState: SignState = SignState.FAILED

        for (attemptIndex in 0 until fastMaxAttempts) {
            val initialRes = api.call(
                account = currentRef.account,
                endpointName = endpointKey,
                vars = vars,
                referer = referer,
                extraHeaders = extraHeaders,
            )
            val initialState = classify(initialRes)
            val initialIsOk = initialState == SignState.SUCCESS || initialState == SignState.ALREADY
            recorded += makeAttempt(strategyId, initialRes, reqBody, initialIsOk)

            var effectiveRes = initialRes
            var effectiveState = initialState
            var effectiveIsOk = initialIsOk

            val hasBearer = !currentRef.account.bearer.isNullOrBlank()
            val hasSession = !currentRef.account.sessionId.isNullOrBlank()

            if (initialState == SignState.AUTH_REQUIRED && hasBearer && hasSession && !triedCookieOnlyFallback) {
                triedCookieOnlyFallback = true
                val cookieOnlyAccount = currentRef.account.copy(bearer = null)
                val retryRes = api.call(
                    account = cookieOnlyAccount,
                    endpointName = endpointKey,
                    vars = vars,
                    referer = referer,
                    extraHeaders = extraHeaders,
                )
                val retryState = classify(retryRes)
                val retryIsOk = retryState == SignState.SUCCESS || retryState == SignState.ALREADY
                recorded += makeAttempt(strategyId, retryRes, reqBody, retryIsOk)

                effectiveRes = retryRes
                effectiveState = retryState
                effectiveIsOk = retryIsOk

                val cookieAccepted = retryIsOk ||
                    (retryRes.httpStatus in 200..299 &&
                        retryState != SignState.AUTH_REQUIRED &&
                        retryState != SignState.ERROR)
                if (cookieAccepted) {
                    applyCookieFallbackAccepted(
                        currentRef = currentRef,
                        cookieOnlyAccount = cookieOnlyAccount,
                        auth = retryRes.auth,
                        markOk = markOkOnSuccess && retryIsOk,
                    )
                }
            } else {
                applyAuthUpdateIfChanged(currentRef, initialRes.auth, markOk = markOkOnSuccess && initialIsOk)
            }

            lastResult = effectiveRes
            lastState = effectiveState

            val transientRetryable = effectiveRes.httpStatus == -1 ||
                effectiveRes.httpStatus == 502 ||
                effectiveRes.httpStatus == 503 ||
                effectiveRes.httpStatus == 504
            val abortImmediately = effectiveState == SignState.TICKET_EXPIRED || effectiveState == SignState.AUTH_REQUIRED

            if (effectiveIsOk || abortImmediately || !transientRetryable || attemptIndex >= fastMaxAttempts - 1) {
                break
            }
            if (fastBackoffMs > 0L) {
                delay(fastBackoffMs)
            }
        }

        val finalRes = lastResult ?: ApiResult(
            httpStatus = -1,
            body = "签到任务已取消",
            message = "签到任务已取消",
            ok = false,
            requestMethod = endpoint.method.uppercase(),
            requestUrl = "",
        )
        return AppScanCallResult(finalRes, lastState, recorded)
    }

    // ---------------------------------------------------------------- 单策略执行

    private fun buildRequestPlan(
        account: Account,
        spec: StrategySpec,
        vars: Map<String, JsonElement>,
        ticket: QrTicket,
    ): PlanBuildResult {
        val base = "${account.scheme}://${account.host}"
        if (isQrUrlStrategy(spec.id)) {
            val method = if (spec.id == "QR_URL_GET") "GET" else "POST"
            val url = ticket.url?.takeIf { it.isNotBlank() }
                ?: return PlanBuildResult.Rejected(method, "", "二维码不是 URL，跳过")
            val securityError = profile.validateQrUrl(url, account)
            if (securityError != null) {
                return PlanBuildResult.Rejected(
                    method,
                    url,
                    "安全拦截：拒绝向非白名单地址发送凭据（$securityError）",
                )
            }
            return PlanBuildResult.Ready(
                RequestPlan(
                    method = method,
                    url = url,
                    body = if (method == "GET") null else qrBody(ticket),
                    isDirectQrUrl = true,
                ),
            )
        }
        val endpoint = spec.endpoint?.let { profile.endpoint(it) }
            ?: return PlanBuildResult.Rejected("POST", "", "profile 缺少 endpoint")
        val path = Template.renderPath(endpoint.path, vars)
        val url = api.buildUrl(base, path, Template.renderMap(endpoint.query, vars))
        val body = endpoint.body?.let { Template.renderBody(it, vars) }
        val headers = Template.renderMap(endpoint.headers, vars)
        return PlanBuildResult.Ready(RequestPlan(endpoint.method.uppercase(), url, body, headers, isDirectQrUrl = false))
    }

    private fun simulateDryRun(
        account: Account,
        spec: StrategySpec,
        vars: Map<String, JsonElement>,
        ticket: QrTicket,
    ): StrategyAttempt = when (val built = buildRequestPlan(account, spec, vars, ticket)) {
        is PlanBuildResult.Rejected -> StrategyAttempt(
            strategy = spec.id,
            ok = false,
            message = built.reason,
            method = built.method,
            url = built.url,
        )
        is PlanBuildResult.Ready -> StrategyAttempt(
            strategy = spec.id,
            ok = false,
            message = "演练模式，未发送",
            requestLine = "${built.plan.method} ${built.plan.url}",
            requestBody = built.plan.body?.toString(),
            method = built.plan.method,
            url = built.plan.url,
        )
    }

    private data class StrategyOutcome(
        val attempts: List<StrategyAttempt>,
        val finalState: SignState,
        val lastWasHtml: Boolean,
        val lastHadJsonMessage: Boolean,
    )

    private suspend fun runStrategy(
        currentRef: AccountRef,
        spec: StrategySpec,
        vars: Map<String, JsonElement>,
        context: LessonContext?,
        ticket: QrTicket,
        options: SignOptions,
    ): StrategyOutcome {
        val plan = when (val built = buildRequestPlan(currentRef.account, spec, vars, ticket)) {
            is PlanBuildResult.Rejected -> return StrategyOutcome(
                attempts = listOf(
                    StrategyAttempt(
                        strategy = spec.id,
                        ok = false,
                        message = built.reason,
                        method = built.method,
                        url = built.url,
                    ),
                ),
                finalState = SignState.FAILED,
                lastWasHtml = false,
                lastHadJsonMessage = false,
            )
            is PlanBuildResult.Ready -> built.plan
        }

        // 动态二维码采用紧凑重试预算（最多 2 次，退避上限 500ms），避免耗尽 5~8 秒有效窗口
        val isDynamic = ticket.kind == TicketKind.DYNAMIC_CHECKIN
        val effectiveMaxAttempts = if (isDynamic) minOf(options.maxAttemptsPerStrategy, 2) else options.maxAttemptsPerStrategy
        val effectiveBaseBackoffMs = if (isDynamic) minOf(options.baseBackoffMs, 250L) else options.baseBackoffMs

        val recorded = mutableListOf<StrategyAttempt>()
        var finalState = SignState.FAILED
        var lastWasHtml = false
        var lastHadJsonMessage = false
        var attemptIndex = 0
        var triedCookieOnlyFallback = false

        while (attemptIndex < effectiveMaxAttempts) {
            val activeAccount = currentRef.account
            val base = "${activeAccount.scheme}://${activeAccount.host}"
            val referer = if (plan.isDirectQrUrl) {
                null
            } else {
                context?.classroomId?.takeIf { it.isNotBlank() }?.let { "$base/v2/web/studentLog/$it" }
                    ?: "$base/v2/web/index"
            }

            val initialResult = api.raw(
                account = activeAccount,
                method = plan.method,
                url = plan.url,
                body = plan.body,
                referer = referer,
                extraHeaders = plan.headers,
                alignRefererToTargetOrigin = plan.isDirectQrUrl,
            )

            val initialState = classify(initialResult)
            val initialIsOk = initialState == SignState.SUCCESS || initialState == SignState.ALREADY
            recorded += makeAttempt(spec.id, initialResult, plan.body, initialIsOk)

            var effectiveResult = initialResult
            var effectiveState = initialState
            var effectiveIsOk = initialIsOk

            val hasBearer = !activeAccount.bearer.isNullOrBlank()
            val hasSession = !activeAccount.sessionId.isNullOrBlank()

            if (initialState == SignState.AUTH_REQUIRED && hasBearer && hasSession && !triedCookieOnlyFallback) {
                triedCookieOnlyFallback = true
                val cookieOnlyAccount = activeAccount.copy(bearer = null)
                val retryResult = api.raw(
                    account = cookieOnlyAccount,
                    method = plan.method,
                    url = plan.url,
                    body = plan.body,
                    referer = referer,
                    extraHeaders = plan.headers,
                    alignRefererToTargetOrigin = plan.isDirectQrUrl,
                )
                val retryState = classify(retryResult)
                val retryIsOk = retryState == SignState.SUCCESS || retryState == SignState.ALREADY
                recorded += makeAttempt(spec.id, retryResult, plan.body, retryIsOk)

                effectiveResult = retryResult
                effectiveState = retryState
                effectiveIsOk = retryIsOk

                val cookieAccepted = retryIsOk ||
                    (retryResult.httpStatus in 200..299 &&
                        retryState != SignState.AUTH_REQUIRED &&
                        retryState != SignState.ERROR)
                if (cookieAccepted) {
                    applyCookieFallbackAccepted(
                        currentRef = currentRef,
                        cookieOnlyAccount = cookieOnlyAccount,
                        auth = retryResult.auth,
                        markOk = retryIsOk,
                    )
                }
            } else {
                // 立即回填新凭据到 currentRef，后续重试与后续策略立刻使用新会话
                applyAuthUpdateIfChanged(currentRef, initialResult.auth, markOk = initialIsOk)
            }

            finalState = effectiveState
            lastWasHtml = effectiveResult.isHtmlBody
            lastHadJsonMessage = !effectiveResult.message.isNullOrBlank()

            val retryableStatus = if (isDynamic) {
                // 动态码不针对 4xx 做慢速重试，仅对传输层/5xx 做一次快速重试
                effectiveResult.httpStatus == -1 || effectiveResult.httpStatus in 500..599
            } else {
                effectiveResult.httpStatus == -1 || profile.result.retryHttpStatus.contains(effectiveResult.httpStatus)
            }
            val abortImmediately = effectiveState == SignState.TICKET_EXPIRED || effectiveState == SignState.AUTH_REQUIRED
            if (effectiveIsOk || abortImmediately || !retryableStatus || attemptIndex >= effectiveMaxAttempts - 1) {
                break
            }

            attemptIndex++
            val shift = (attemptIndex - 1).coerceIn(0, 10)
            val maxBackoff = if (isDynamic) 500L else 30_000L
            val backoffMs = (effectiveBaseBackoffMs * (1L shl shift)).coerceAtMost(maxBackoff)
            if (backoffMs > 0L) delay(backoffMs)
        }

        return StrategyOutcome(recorded, finalState, lastWasHtml, lastHadJsonMessage)
    }

    private suspend fun applyCookieFallbackAccepted(
        currentRef: AccountRef,
        cookieOnlyAccount: Account,
        auth: AuthUpdate?,
        markOk: Boolean,
    ) {
        val refreshed = auth?.applyTo(cookieOnlyAccount, markOk = markOk)
            ?: if (markOk) cookieOnlyAccount.copy(lastOkAt = nowMillis()) else cookieOnlyAccount
        currentRef.account = refreshed
        currentRef.credentialsRefreshed = true
        updateMutex.withLock {
            onAccountUpdated(refreshed)
        }
    }

    private suspend fun applyAuthUpdateIfChanged(
        currentRef: AccountRef,
        auth: AuthUpdate?,
        markOk: Boolean,
    ) {
        if (auth == null || auth.isEmpty) return
        val before = currentRef.account
        val updated = auth.applyTo(before, markOk = markOk)
        val credentialChanged = updated.bearer != before.bearer ||
            updated.sessionId != before.sessionId ||
            updated.csrfToken != before.csrfToken
        if (credentialChanged) {
            currentRef.account = updated
            currentRef.credentialsRefreshed = true
            updateMutex.withLock {
                onAccountUpdated(updated)
            }
        }
    }

    private fun makeAttempt(
        strategyId: String,
        result: ApiResult,
        requestBody: JsonObject?,
        isOk: Boolean,
    ): StrategyAttempt {
        val method = result.requestMethod.ifBlank { "POST" }
        val url = result.requestUrl
        return StrategyAttempt(
            strategy = strategyId,
            httpStatus = result.httpStatus,
            code = result.code,
            message = mapServerDiagnosticMessage(result),
            ok = isOk,
            requestLine = if (url.isNotBlank()) "$method $url" else method,
            requestBody = requestBody?.toString(),
            responseBody = result.body.take(2000),
            elapsedMs = result.elapsedMs,
            method = method,
            url = url,
            rawSnippet = result.rawSnippet,
            finalUrl = result.finalUrl,
        )
    }

    private fun buildResult(
        currentRef: AccountRef,
        state: SignState,
        message: String,
        strategy: String? = null,
        lessonId: String? = null,
        httpStatus: Int? = null,
        businessCode: Int? = null,
        startedMs: Long,
        attempts: List<StrategyAttempt>,
    ): SignResult = SignResult(
        accountId = currentRef.account.id,
        label = currentRef.account.label,
        state = state,
        message = message,
        strategy = strategy,
        lessonId = lessonId,
        attempts = attempts.toList(),
        host = currentRef.account.host,
        httpStatus = httpStatus,
        businessCode = businessCode,
        elapsedMs = (nowMillis() - startedMs).coerceAtLeast(0L),
        timestampMs = nowMillis(),
        refreshedAccount = if (currentRef.credentialsRefreshed) currentRef.account else null,
    )

    private fun qrBody(ticket: QrTicket): JsonObject = JsonObject(
        buildMap {
            ticket.params.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
        },
    )

    private fun buildVars(
        account: Account,
        context: LessonContext?,
        ticket: QrTicket,
        spec: StrategySpec,
    ): Map<String, JsonElement> = buildMap {
        ticket.params.forEach { (k, v) ->
            if (v.isNotBlank()) put(k, JsonPrimitive(v))
        }
        context?.lessonId?.takeIf { it.isNotBlank() }?.let { put("lessonId", JsonPrimitive(it)) }
        context?.classroomId?.takeIf { it.isNotBlank() }?.let { put("classroomId", JsonPrimitive(it)) }
        ticket.checkinId?.takeIf { it.isNotBlank() }?.let { put("checkinId", JsonPrimitive(it)) }
        if (ticket.raw.isNotBlank()) put("qrRaw", JsonPrimitive(ticket.raw))
        account.userId?.takeIf { it.isNotBlank() }?.let { put("userId", JsonPrimitive(it)) }
        spec.vars.forEach { (k, v) -> put(k, v) }
    }

    // ---------------------------------------------------------------- 状态分类与官方错误码映射

    private fun classify(result: ApiResult): SignState = classify(
        httpStatus = result.httpStatus,
        businessCode = result.code,
        message = result.message,
        bodyText = result.body,
        isHtmlBody = result.isHtmlBody,
        jsonSuccess = result.jsonSuccess,
    )

    internal fun classify(attempt: StrategyAttempt): SignState = classify(
        httpStatus = attempt.httpStatus,
        businessCode = attempt.code,
        message = attempt.message,
        bodyText = attempt.responseBody.orEmpty(),
        isHtmlBody = false,
        jsonSuccess = if (attempt.ok && attempt.code == null) true else null,
    )

    /**
     * 统一状态分类器（严格优先级，与 iOS `CheckInOrchestrator.classify` 100% 对齐）。
     */
    fun classify(
        httpStatus: Int?,
        businessCode: Int?,
        message: String?,
        bodyText: String,
        isHtmlBody: Boolean = false,
        jsonSuccess: Boolean? = null,
    ): SignState {
        if (httpStatus == -1) return SignState.ERROR
        if (httpStatus == 401) return SignState.AUTH_REQUIRED

        val trimmedMsg = message?.trim().orEmpty()
        val looksLikeHtml = isHtmlBody || (trimmedMsg.isEmpty() && RainCheckApi.looksLikeHtml(bodyText))
        val text = when {
            trimmedMsg.isNotEmpty() -> trimmedMsg
            looksLikeHtml -> RainCheckApi.extractHtmlTitle(bodyText).orEmpty()
            else -> bodyText
        }

        val isServerOrRetryableError = httpStatus != null &&
            (httpStatus >= 500 || profile.result.retryHttpStatus.contains(httpStatus))

        if (httpStatus != null &&
            !isServerOrRetryableError &&
            httpStatus != 403 &&
            httpStatus != 404 &&
            matchesAnyKeyword(text, profile.result.alreadyKeywords)
        ) {
            return SignState.ALREADY
        }
        if (httpStatus != null && httpStatus in 200..299) {
            if (profile.result.isOkCode(businessCode)) return SignState.SUCCESS
            if (jsonSuccess == true && businessCode == null) return SignState.SUCCESS
        }
        if (businessCode == 401) {
            return SignState.AUTH_REQUIRED
        }

        // 官方雨课堂 1.3.6 实证业务码优先归类（避免 50019「学校身份」被 authKeywords 误判为登录过期）
        when (businessCode) {
            50019, 50015, 50017, 50004, 50021, 50023, 50003 -> return SignState.NO_CONTEXT
            50070 -> return SignState.FAILED
            51203 -> {
                return if (matchesAnyKeyword(text, APP_SCAN_EXPIRED_KEYWORDS)) {
                    SignState.TICKET_EXPIRED
                } else {
                    SignState.FAILED
                }
            }
        }

        // HTTP 403 精细判断：仅在明确命中鉴权关键词或 CSRF 校验失败时归类 AUTH_REQUIRED
        if (httpStatus == 403) {
            if (isCsrf403(httpStatus, message, bodyText) ||
                matchesAnyKeyword(text, profile.result.authKeywords)
            ) {
                return SignState.AUTH_REQUIRED
            }
            if (matchesAnyKeyword(text, HTTP_403_EXPIRED_KEYWORDS)) {
                return SignState.TICKET_EXPIRED
            }
            return SignState.FAILED
        }

        if (matchesAnyKeyword(text, profile.result.authKeywords)) {
            return SignState.AUTH_REQUIRED
        }

        // HTTP 404 路由不存在守卫：绝不因 404 “接口不存在”/HTML 404/空体误判为 TICKET_EXPIRED
        if (isHttp404RouteNotFound(httpStatus, businessCode, text, looksLikeHtml)) {
            return SignState.FAILED
        }

        if (matchesAnyKeyword(text, profile.result.expiredKeywords) ||
            matchesAnyKeyword(text, EXTRA_EXPIRED_KEYWORDS)
        ) {
            return SignState.TICKET_EXPIRED
        }
        if (isServerOrRetryableError) {
            return SignState.ERROR
        }
        if (matchesAnyKeyword(text, NOT_IN_CLASS_KEYWORDS)) {
            return SignState.NO_CONTEXT
        }
        return SignState.FAILED
    }

    private fun mapServerDiagnosticMessage(result: ApiResult): String {
        val rawMsg = result.message?.trim().orEmpty()

        when (result.code) {
            51203 -> return rawMsg.ifEmpty { "二维码无效或已过期（51203）" }
            50070 -> return when {
                rawMsg.isEmpty() -> "动态二维码校验未通过或课堂已结束"
                rawMsg.contains("动态二维码") || rawMsg.contains("课堂已结束") -> rawMsg
                else -> "动态二维码校验未通过或课堂已结束（$rawMsg）"
            }
            50019, 50015 -> return when {
                rawMsg.isEmpty() -> "账号未绑定学校身份，请在官方雨课堂完成身份绑定"
                rawMsg.contains("绑定") -> rawMsg
                else -> "账号未绑定学校身份（$rawMsg）"
            }
            50017 -> return when {
                rawMsg.isEmpty() -> "教师已设置入班限制，无法自动加入课堂"
                rawMsg.contains("入班限制") -> rawMsg
                else -> "教师已设置入班限制（$rawMsg）"
            }
            50004 -> return when {
                rawMsg.isEmpty() -> "课堂已结束，无法签到"
                rawMsg.contains("课堂已结束") -> rawMsg
                else -> "课堂已结束，无法签到（$rawMsg）"
            }
            50021 -> return when {
                rawMsg.isEmpty() -> "课堂人数已达上限，无法加入"
                rawMsg.contains("上限") -> rawMsg
                else -> "课堂人数已达上限（$rawMsg）"
            }
            50023, 50003 -> return when {
                rawMsg.isEmpty() -> "课堂或签到码不存在"
                rawMsg.contains("不存在") -> rawMsg
                else -> "课堂或签到码不存在（$rawMsg）"
            }
        }

        if (rawMsg.isNotEmpty()) {
            val lower = rawMsg.lowercase()
            if (lower.contains("dynamic qr check in refused") || lower.contains("dynamic_qr_check_in_refused")) {
                return "动态二维码签到被拒绝（$rawMsg）"
            }
            if (lower.contains("qr code expired") || lower.contains("qrcode expired")) {
                return "二维码已过期（$rawMsg）"
            }
        }

        if (result.httpStatus == 403 && isCsrf403(result.httpStatus, result.message, result.body)) {
            return if (rawMsg.isNotEmpty()) {
                "CSRF 校验失败（HTTP 403：$rawMsg）"
            } else {
                "CSRF 校验失败（HTTP 403），请重新登录以刷新 csrftoken"
            }
        }

        return result.diagnosticSummary
    }

    private fun isCsrf403(httpStatus: Int?, message: String?, bodyText: String): Boolean {
        if (httpStatus != 403) return false
        if (message.orEmpty().contains("csrf", ignoreCase = true)) return true
        val bodyLower = bodyText.lowercase()
        return bodyLower.contains("csrf verification failed") ||
            bodyLower.contains("csrf cookie not set") ||
            bodyLower.contains("csrf token missing") ||
            bodyLower.contains("csrf_token") ||
            bodyLower.contains("csrftoken")
    }

    private fun isHttp404RouteNotFound(
        httpStatus: Int?,
        businessCode: Int?,
        text: String,
        looksLikeHtml: Boolean,
    ): Boolean {
        if (httpStatus != 404) return false
        val trimmed = text.trim()
        if (trimmed.isEmpty() || looksLikeHtml) return true
        if (businessCode == 404 || businessCode == 40400) return true
        val lower = trimmed.lowercase()
        if (HTTP_404_ROUTE_HINTS.any { lower.contains(it) }) return true
        if (lower.contains("不存在") &&
            !lower.contains("二维码") &&
            !lower.contains("签到码") &&
            !lower.contains("动态码") &&
            !lower.contains("过期") &&
            !lower.contains("失效")
        ) {
            return true
        }
        return false
    }

    private fun failurePriority(
        state: SignState,
        strategyId: String?,
        httpStatus: Int?,
        businessCode: Int?,
        isHtmlBody: Boolean,
        hasJsonMessage: Boolean,
    ): Int {
        if (businessCode != null && businessCode in OFFICIAL_NON_AUTH_CODES) return 400
        if (state == SignState.AUTH_REQUIRED) return 380
        if (httpStatus == null) return 50 // 本地安全拦截或跳过的策略，绝不能覆盖真实服务端错误
        if (httpStatus == 404 || httpStatus == 405) return 100
        if (isHtmlBody) return 100
        if (httpStatus == -1 || httpStatus in 500..599) return 200
        if (businessCode != null || hasJsonMessage || state == SignState.NO_CONTEXT) {
            val isPrimaryFlow = strategyId == QR_VERIFY_STRATEGY_ID ||
                strategyId == QR_VERIFY_WEB_STRATEGY_ID ||
                strategyId == APP_SCAN_STRATEGY_ID ||
                strategyId == APP_SCAN_WEB_STRATEGY_ID
            return if (isPrimaryFlow) 360 else 300
        }
        return 120
    }

    private fun pickBetterFailure(existing: FailureCandidate?, candidate: FailureCandidate): FailureCandidate? {
        if (candidate.message.isBlank()) return existing
        if (existing == null) return candidate
        return when {
            candidate.priority > existing.priority -> candidate
            candidate.priority == existing.priority && existing.message.isBlank() -> candidate
            else -> existing
        }
    }

    private fun appendHostMismatchHintIfNeeded(
        message: String,
        account: Account,
        ticket: QrTicket,
    ): String {
        val rawTicketHost = ticket.host?.trim()
        if (rawTicketHost.isNullOrEmpty()) return message
        val normalizedTicketHost = CredentialSanitizer.cleanHost(rawTicketHost).first
        val normalizedAccountHost = CredentialSanitizer.cleanHost(account.host).first
        if (normalizedTicketHost.isEmpty() ||
            normalizedAccountHost.isEmpty() ||
            normalizedTicketHost.equals(normalizedAccountHost, ignoreCase = true)
        ) {
            return message
        }
        if (message.contains(normalizedTicketHost) && message.contains(normalizedAccountHost)) {
            return message
        }
        return "$message；账号平台($normalizedAccountHost)与二维码域名($normalizedTicketHost)不一致，请确认账号所属雨课堂版本"
    }

    private fun matchesAnyKeyword(text: String, keywords: List<String>): Boolean {
        if (text.isBlank()) return false
        return keywords.any { kw -> kw.isNotBlank() && text.contains(kw, ignoreCase = true) }
    }

    private fun isQrUrlStrategy(id: String): Boolean =
        id == "QR_URL_POST" || id == "QR_URL_GET"

    // ---------------------------------------------------------------- 解析辅助

    private fun extractLessonsFromResponse(active: ApiResult): List<LessonContext> {
        val dataObj = active.data()
        if (dataObj != null) {
            val fromData = findLessonObjects(dataObj)
            if (fromData.isNotEmpty()) return fromData
            val singleLessonId = dataObj.firstNonBlankString("lessonId", "lesson_id")
            if (!singleLessonId.isNullOrBlank()) {
                return listOf(
                    LessonContext(
                        lessonId = singleLessonId,
                        classroomId = dataObj.firstNonBlankString("classroomId", "classroom_id"),
                        name = dataObj.firstNonBlankString("courseName", "lessonName", "name", "title"),
                    ),
                )
            }
        }
        val root = active.json
        if (root != null) {
            val dataArr = root["data"] as? JsonArray
            if (dataArr != null) {
                val fromArr = parseLessonArray(dataArr)
                if (fromArr.isNotEmpty()) return fromArr
            }
            val fromRoot = findLessonObjects(root)
            if (fromRoot.isNotEmpty()) return fromRoot
        }
        return emptyList()
    }

    private fun findLessonObjects(data: JsonObject): List<LessonContext> {
        val arrays = listOf("onLessonClassrooms", "classrooms", "lessonList", "lessons")
        for (key in arrays) {
            val array = data[key] as? JsonArray ?: continue
            val parsed = parseLessonArray(array)
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun parseLessonArray(array: JsonArray): List<LessonContext> =
        array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val lessonId = obj.firstNonBlankString("lessonId", "lesson_id", "id", "courseId")
            if (lessonId.isNullOrBlank()) return@mapNotNull null
            LessonContext(
                lessonId = lessonId,
                classroomId = obj.firstNonBlankString("classroomId", "classroom_id"),
                name = obj.firstNonBlankString("courseName", "lessonName", "name", "title"),
            )
        }

    private class AccountRef(
        var account: Account,
        var credentialsRefreshed: Boolean = false,
    )

    private data class FailureCandidate(
        val priority: Int,
        val state: SignState,
        val strategyId: String?,
        val httpStatus: Int?,
        val businessCode: Int?,
        val message: String,
    )

    private data class RequestPlan(
        val method: String,
        val url: String,
        val body: JsonObject?,
        val headers: Map<String, String> = emptyMap(),
        val isDirectQrUrl: Boolean = false,
    )

    private sealed class PlanBuildResult {
        data class Ready(val plan: RequestPlan) : PlanBuildResult()
        data class Rejected(val method: String, val url: String, val reason: String) : PlanBuildResult()
    }

    private sealed class AppScanOutcome {
        data class Terminal(val result: SignResult) : AppScanOutcome()
        data class Fallthrough(
            val discoveredContext: LessonContext?,
            val bestFailure: FailureCandidate?,
        ) : AppScanOutcome()
    }

    private sealed class DiscoverOutcome {
        data class Found(val context: LessonContext, val attempts: List<StrategyAttempt>) : DiscoverOutcome()
        data class AuthRequired(val message: String, val attempts: List<StrategyAttempt>) : DiscoverOutcome()
        data class NetworkError(val message: String, val attempts: List<StrategyAttempt>) : DiscoverOutcome()
        data class NotFound(val message: String, val attempts: List<StrategyAttempt>) : DiscoverOutcome()
    }

    companion object {
        const val QR_VERIFY_STRATEGY_ID = "QR_VERIFY_CHECKIN"
        const val QR_VERIFY_WEB_STRATEGY_ID = "QR_VERIFY_CHECKIN_WEB"
        const val APP_SCAN_STRATEGY_ID = "APP_SCAN_CHECKIN"
        const val APP_SCAN_WEB_STRATEGY_ID = "APP_SCAN_CHECKIN_WEB"
        const val DISCOVER_STRATEGY_ID = "DISCOVER_ACTIVE_LESSON"

        private val OFFICIAL_NON_AUTH_CODES = setOf(51203, 50070, 50019, 50015, 50017, 50004, 50021, 50023, 50003)
        private val APP_SCAN_EXPIRED_KEYWORDS = listOf("过期", "失效", "expired", "refused", "二维码已")
        private val HTTP_403_EXPIRED_KEYWORDS = listOf("过期", "失效", "qr code expired", "qrcode expired", "二维码已")
        private val EXTRA_EXPIRED_KEYWORDS = listOf("dynamic qr check in refused", "qr code expired", "qrcode expired")
        private val HTTP_404_ROUTE_HINTS = listOf(
            "接口不存在", "路径不存在", "路由不存在", "页面不存在",
            "not found", "404", "no such route", "method not allowed",
        )
        private val NOT_IN_CLASS_KEYWORDS = listOf(
            "未加入", "不在课堂", "不在该课", "非本班", "不在班级",
            "未绑定学校", "入班限制", "人数已达上限", "课堂已结束",
        )
    }
}
