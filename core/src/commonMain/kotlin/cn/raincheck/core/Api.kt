package cn.raincheck.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLParameter
import io.ktor.http.withCharset
import io.ktor.utils.io.charsets.Charsets
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * 平台托管引擎工厂：由 `HttpClient(OkHttp)` / `HttpClient(Darwin)` 构造，
 * 保持 `manageEngine = true`，确保 `api.close()` 完整关闭底层线程池与连接池无泄漏。
 */
internal expect fun createPlatformHttpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient

internal fun createHttpClient(): HttpClient = createPlatformHttpClient {
    expectSuccess = false
    followRedirects = true
    install(HttpTimeout) {
        requestTimeoutMillis = RainCheckApi.DEFAULT_TIMEOUT_MS
        connectTimeoutMillis = 8_000
        socketTimeoutMillis = RainCheckApi.DEFAULT_TIMEOUT_MS
    }
}

/** 服务端回填的会话材料（`set-auth` 头、Set-Cookie 及其过期时间）。 */
data class AuthUpdate(
    val bearer: String? = null,
    val sessionId: String? = null,
    val csrfToken: String? = null,
    val expiresAt: Long? = null,
) {
    val isEmpty: Boolean
        get() = bearer.isNullOrBlank() && sessionId.isNullOrBlank() && csrfToken.isNullOrBlank() && expiresAt == null

    /**
     * 将新会话材料合入账号；仅在 [markOk] 为 true（成功响应）时刷新 [Account.lastOkAt] 并清除过期错误标记，
     * 避免失败响应误刷活跃时间戳。
     */
    fun applyTo(account: Account, markOk: Boolean = false): Account {
        val nextBearer = bearer?.takeIf { it.isNotBlank() } ?: account.bearer
        val nextSession = sessionId?.takeIf { it.isNotBlank() } ?: account.sessionId
        val nextCsrf = csrfToken?.takeIf { it.isNotBlank() } ?: account.csrfToken
        val inferredExpiresAt = expiresAt
            ?: CredentialExpiryParser.parseJwtExpiryMillis(bearer?.takeIf { it.isNotBlank() })
            ?: account.credentialExpiresAt
        val now = if (markOk) nowMillis() else null
        return account.copy(
            bearer = nextBearer,
            sessionId = nextSession,
            csrfToken = nextCsrf,
            lastOkAt = now ?: account.lastOkAt,
            credentialExpiresAt = inferredExpiresAt,
            lastRenewalError = if (markOk) null else account.lastRenewalError,
        )
    }
}

internal data class ExtractedResponseAuth(
    val bearer: String?,
    val sessionId: String?,
    val csrfToken: String?,
    val expiresAt: Long?,
    val responseCookies: Map<String, String>,
)

/**
 * 雨课堂 HTTP 客户端。
 *
 * 只做三件事：拼 URL、拼 Header（含双载体鉴权）、把响应归一成 [ApiResult]（并支持 [fetchMe] 账号验证）。
 * 业务语义全部交给 [SignInEngine] / [LoginService] / [PhoneLoginClient]，方便单测替换 engine。
 */
class RainCheckApi(
    val profile: ProtocolProfile,
    private val client: HttpClient = createHttpClient(),
) {
    internal val httpClient: HttpClient get() = client

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    fun close() = client.close()

    // ---------------------------------------------------------------- 业务入口

    /**
     * 校验账号会话并拉取用户基本信息（`me` 接口）。
     * 当账号同时持有短期 `bearer`（如课堂 `set-auth`）与长期 `sessionId` 且首次鉴权失败时，
     * 自动回退为纯 Cookie 重试一次；若回退成功则清空已过期的旧 `bearer`。
     * 仅在标签为空或占位名（[Account.isPlaceholderLabel]）时自动升级为服务端真实姓名，绝不覆盖用户自定义标签。
     */
    suspend fun fetchMe(account: Account): VerifiedProfile {
        val initialResult = call(account, "me")
        if (initialResult.isCancelled) {
            throw CancellationException("fetchMe cancelled")
        }

        val hasBearer = !account.bearer.isNullOrBlank()
        val hasSession = !account.sessionId.isNullOrBlank()

        var activeAccount = account
        var finalResult = initialResult

        if (!initialResult.ok && hasBearer && hasSession && isAuthFailure(initialResult)) {
            val cookieOnlyAccount = account.copy(bearer = null)
            val retryResult = call(cookieOnlyAccount, "me")
            if (retryResult.isCancelled) {
                throw CancellationException("fetchMe cancelled")
            }
            if (retryResult.ok) {
                activeAccount = cookieOnlyAccount
            }
            finalResult = retryResult
        }

        if (finalResult.httpStatus == -1) {
            throw ApiException.NetworkError(finalResult.body)
        }
        if (!finalResult.ok) {
            val msg = finalResult.message?.takeIf { it.isNotBlank() }
                ?: "验证账号失败（${finalResult.diagnosticSummary}）"
            if (isAuthFailure(finalResult)) {
                throw ApiException.AuthFailed(msg)
            }
            throw ApiException.InvalidResponse(msg)
        }

        val data = finalResult.data()
        val name = data?.firstNonBlankString("name", "userName", "nickname", "username")
        val userId = data?.firstNonBlankString("id", "userId", "user_id")

        val now = nowMillis()
        val baseRefreshed = finalResult.auth?.applyTo(activeAccount, markOk = true) ?: activeAccount
        val resolvedExpiresAt = finalResult.auth?.expiresAt
            ?: CredentialExpiryParser.inferExpiresAtMillis(
                cookieExpiresAt = baseRefreshed.credentialExpiresAt,
                bearer = baseRefreshed.bearer,
            )
        val refreshed = baseRefreshed.copy(
            lastOkAt = now,
            lastRenewedAt = now,
            credentialExpiresAt = resolvedExpiresAt,
            lastRenewalError = null,
            userId = userId ?: baseRefreshed.userId,
            label = if (name != null && Account.isPlaceholderLabel(baseRefreshed.label)) {
                name
            } else {
                baseRefreshed.label
            },
        )

        return VerifiedProfile(
            userId = userId,
            name = name,
            refreshedAccount = refreshed,
        )
    }

    suspend fun call(
        account: Account,
        endpointName: String,
        vars: Map<String, JsonElement> = emptyMap(),
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ApiResult {
        val endpoint = profile.endpoint(endpointName)
        val base = baseUrl(account)
        val path = Template.renderPath(endpoint.path, vars)
        val query = Template.renderMap(endpoint.query, vars)
        val url = buildUrl(base, path, query)
        val body = endpoint.body?.let { Template.renderBody(it, vars) }
        val mergedHeaders = linkedMapOf<String, String>()
        endpoint.headers.forEach { (k, v) -> mergedHeaders[k] = Template.render(v, vars) }
        extraHeaders.forEach { (k, v) ->
            // 大小写不敏感去重覆盖 endpoint.headers（如 X-Client: web 覆盖 x-client: app）
            val existingKeys = mergedHeaders.keys.filter { it.equals(k, ignoreCase = true) }
            existingKeys.forEach { mergedHeaders.remove(it) }
            mergedHeaders[k] = v
        }
        return execute(
            account = if (endpoint.auth) account else null,
            method = endpoint.method,
            url = url,
            body = body,
            referer = referer,
            extraHeaders = mergedHeaders,
            alignRefererToTargetOrigin = false,
        )
    }

    suspend fun raw(
        account: Account?,
        method: String,
        url: String,
        body: JsonObject? = null,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        alignRefererToTargetOrigin: Boolean = false,
    ): ApiResult = execute(
        account = account,
        method = method,
        url = url,
        body = body,
        referer = referer,
        extraHeaders = extraHeaders,
        alignRefererToTargetOrigin = alignRefererToTargetOrigin,
    )

    // ---------------------------------------------------------------- 内部实现

    private fun baseUrl(account: Account): String = "${account.scheme}://${account.host}"

    fun baseUrl(edition: Edition): String = "${edition.scheme}://${edition.host}"

    fun buildUrl(base: String, path: String, query: Map<String, String>): String {
        val normalizedBase = base.trimEnd('/')
        val normalizedPath = when {
            path.isEmpty() -> ""
            path.startsWith("/") -> path
            else -> "/$path"
        }
        val queryString = query.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .joinToString("&") { (k, v) -> "${k.encodeURLParameter()}=${v.encodeURLParameter()}" }
        if (queryString.isEmpty()) return "$normalizedBase$normalizedPath"
        val sep = when {
            !normalizedPath.contains('?') -> "?"
            normalizedPath.endsWith('?') || normalizedPath.endsWith('&') -> ""
            else -> "&"
        }
        return "$normalizedBase$normalizedPath$sep$queryString"
    }

    private suspend fun execute(
        account: Account?,
        method: String,
        url: String,
        body: JsonObject?,
        referer: String?,
        extraHeaders: Map<String, String>,
        alignRefererToTargetOrigin: Boolean,
    ): ApiResult {
        val normalizedMethod = method.uppercase()
        val started = nowMillis()
        val origin = extractOrigin(url)
        val rawHostPort = QrParser.extractHost(url)
        val host = rawHostPort?.let { hp ->
            if (hp.startsWith("[")) hp.substringBefore(']') + "]" else hp.substringBefore(':')
        }?.lowercase()
        val isXuetangX = host == "xuetangx.com" || host?.endsWith(".xuetangx.com") == true
        val defaultXtbz = if (isXuetangX) "xt" else "ykt"

        val response: HttpResponse = try {
            client.request(url) {
                this.method = HttpMethod.parse(normalizedMethod)
                setUniqueHeader(HttpHeaders.CacheControl, "no-cache")
                profile.userAgent.takeIf { it.isNotBlank() }?.let { setUniqueHeader(HttpHeaders.UserAgent, it) }
                // 默认采用官方 Web 端请求头，避免旧 Electron desktop-v / X-Client: desktop / Origin: file:// 导致 Web sessionid 401
                setUniqueHeader("xtbz", defaultXtbz)
                setUniqueHeader("X-Client", "web")
                if (origin != null) {
                    setUniqueHeader(HttpHeaders.Origin, origin)
                    setUniqueHeader(HttpHeaders.Referrer, "$origin/v2/web/index")
                }
                profile.headers.forEach { (k, v) ->
                    if (body != null && k.equals(HttpHeaders.ContentType, ignoreCase = true)) return@forEach
                    if (k.equals("desktop-v", ignoreCase = true)) return@forEach
                    val trimmed = v.trim()
                    when {
                        k.equals("X-Client", ignoreCase = true) -> {
                            val normalizedClient = if (trimmed.isEmpty() || trimmed.equals("desktop", ignoreCase = true)) {
                                "web"
                            } else {
                                trimmed
                            }
                            setUniqueHeader("X-Client", normalizedClient)
                        }
                        k.equals(HttpHeaders.Origin, ignoreCase = true) -> {
                            if (trimmed.isEmpty() || trimmed.startsWith("file://", ignoreCase = true)) {
                                if (origin != null) setUniqueHeader(HttpHeaders.Origin, origin)
                            } else {
                                setUniqueHeader(HttpHeaders.Origin, trimmed)
                            }
                        }
                        k.equals(HttpHeaders.Referrer, ignoreCase = true) -> {
                            if (trimmed.isNotEmpty()) setUniqueHeader(HttpHeaders.Referrer, trimmed)
                        }
                        k.equals("xtbz", ignoreCase = true) -> {
                            val normalizedXtbz = if (isXuetangX) "xt" else trimmed.ifEmpty { "ykt" }
                            setUniqueHeader("xtbz", normalizedXtbz)
                        }
                        else -> setUniqueHeader(k, v)
                    }
                }
                if (account != null) applyAuth(this, account)
                // 若为直接二维码 URL 请求（QR_URL_POST / QR_URL_GET），确保 Origin 与 Referer 严格来自目标 URL 同源
                if (!referer.isNullOrBlank()) {
                    val refOrigin = extractOrigin(referer)
                    if (alignRefererToTargetOrigin &&
                        origin != null &&
                        refOrigin != null &&
                        !refOrigin.equals(origin, ignoreCase = true)
                    ) {
                        setUniqueHeader(HttpHeaders.Referrer, "$origin/v2/web/index")
                    } else {
                        setUniqueHeader(HttpHeaders.Referrer, referer)
                    }
                } else if (alignRefererToTargetOrigin && origin != null) {
                    setUniqueHeader(HttpHeaders.Referrer, "$origin/v2/web/index")
                }
                var isAppClientOverride = false
                var isMiniProgramClientOverride = false
                extraHeaders.forEach { (k, v) ->
                    if (body != null && k.equals(HttpHeaders.ContentType, ignoreCase = true)) return@forEach
                    if (k.equals("desktop-v", ignoreCase = true)) return@forEach
                    val trimmed = v.trim()
                    when {
                        k.equals("X-Client", ignoreCase = true) -> {
                            val normalizedClient = if (trimmed.isEmpty() || trimmed.equals("desktop", ignoreCase = true)) {
                                "web"
                            } else {
                                trimmed
                            }
                            isAppClientOverride = normalizedClient.equals("app", ignoreCase = true)
                            isMiniProgramClientOverride = normalizedClient.equals("miniprogram", ignoreCase = true)
                            headers.remove("X-Client")
                            headers.remove("x-client")
                            setUniqueHeader(k, normalizedClient)
                        }
                        k.equals(HttpHeaders.Origin, ignoreCase = true) && trimmed.startsWith("file://", ignoreCase = true) -> {
                            if (origin != null) setUniqueHeader(HttpHeaders.Origin, origin)
                        }
                        else -> setUniqueHeader(k, v)
                    }
                }
                if ((isAppClientOverride || isMiniProgramClientOverride) && account != null) {
                    account.userId?.trim()?.takeIf { it.isNotEmpty() }?.let { setUniqueHeader("X-UID", it) }
                }
                if (isAppClientOverride && account != null) {
                    // IPA 1.3.6 func #50105 实证：官方 App 在 x-client: app 模式下会同步将 sessionid 写入请求头
                    account.sessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { setUniqueHeader("sessionid", it) }
                }
                if (body != null) {
                    headers.remove(HttpHeaders.ContentType)
                    setBody(TextContent(body.toString(), ContentType.Application.Json.withCharset(Charsets.UTF_8)))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val errMsg = t.message ?: t::class.simpleName ?: "network error"
            return ApiResult(
                httpStatus = -1,
                body = errMsg,
                elapsedMs = (nowMillis() - started).coerceAtLeast(0L),
                ok = false,
                requestMethod = normalizedMethod,
                requestUrl = url,
                rawSnippet = CredentialSanitizer.sanitizeDiagnosticSnippet(errMsg, maxLength = 200),
                isTimeout = isTimeoutThrowable(t),
                isCancelled = false,
            )
        }

        val text = try {
            response.bodyAsText()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ""
        }

        val httpStatus = response.status.value
        val finalUrl = runCatching { response.request.url.toString() }.getOrNull()
        val contentType = response.headers[HttpHeaders.ContentType]
        val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val isHtml = (parsed == null) && looksLikeHtml(text, contentType)

        val codeKeys = (profile.result.allCodeKeys() + listOf("error_code", "status_code", "statusCode", "errno")).distinct()
        val code = parsed?.let { obj ->
            codeKeys.firstNotNullOfOrNull { key -> obj[key].asNonNullIntOrNull() }
        }
        val msgKeys = (profile.result.allMessageKeys() + listOf("errormsg", "detail", "error", "err", "info", "reason", "status_msg", "statusMsg")).distinct()
        val nestedMsgKeys = listOf("msg", "message", "errmsg", "errormsg", "detail", "error", "reason")
        val message = parsed?.let { obj ->
            msgKeys.firstNotNullOfOrNull { key -> obj[key].asStrictNonBlankStringOrNull() }
                ?: (obj["data"] as? JsonObject)?.let { dataObj ->
                    nestedMsgKeys.firstNotNullOfOrNull { key -> dataObj[key].asStrictNonBlankStringOrNull() }
                }
                ?: obj["data"].asStrictNonBlankStringOrNull()
        }
        val jsonSuccess = parsed?.get("success").asStrictBoolOrNull()

        val rawSnippet = if (isHtml) {
            val title = extractHtmlTitle(text)
            if (title != null) {
                CredentialSanitizer.sanitizeDiagnosticSnippet("HTML <title>: $title", maxLength = 200)
            } else {
                CredentialSanitizer.sanitizeDiagnosticSnippet(text, maxLength = 200)
            }
        } else {
            CredentialSanitizer.sanitizeDiagnosticSnippet(text, maxLength = 200)
        }

        val extracted = if (httpStatus in 200..399 || httpStatus == 403) {
            extractRawAuthAndCookies(response)
        } else {
            null
        }
        val auth = extracted?.let { toAuthUpdate(it, account) }
        val responseCookies = extracted?.responseCookies.orEmpty()

        val hasExplicitOkCode = profile.result.isOkCode(code)
        val isSuccessFlagOk = (jsonSuccess == true) && (code == null || hasExplicitOkCode)
        val businessOk = (httpStatus in 200..299) && (hasExplicitOkCode || isSuccessFlagOk)

        return ApiResult(
            httpStatus = httpStatus,
            body = text,
            json = parsed,
            code = code,
            message = message,
            elapsedMs = (nowMillis() - started).coerceAtLeast(0L),
            auth = auth,
            ok = businessOk,
            requestMethod = normalizedMethod,
            requestUrl = url,
            finalUrl = finalUrl,
            rawSnippet = rawSnippet,
            isHtmlBody = isHtml,
            jsonSuccess = jsonSuccess,
            responseCookies = responseCookies,
        )
    }

    private fun HttpRequestBuilder.setUniqueHeader(name: String, value: String) {
        headers.remove(name)
        headers.append(name, value)
    }

    private fun applyAuth(builder: HttpRequestBuilder, account: Account) {
        val rawBearer = account.bearer?.takeIf { it.isNotBlank() }
        if (rawBearer != null) {
            val bareToken = stripBearerPrefix(rawBearer)
            if (bareToken.isNotBlank()) {
                builder.setUniqueHeader(profile.auth.bearerHeader, profile.auth.bearerPrefix + bareToken)
            }
        }
        val sessionCookieName = profile.auth.primarySessionCookie()
        val csrfCookieName = profile.auth.effectiveCsrfCookie()
        val cookies = buildList {
            account.sessionId?.takeIf { it.isNotBlank() }?.let { add("$sessionCookieName=$it") }
            account.csrfToken?.takeIf { it.isNotBlank() }?.let { add("$csrfCookieName=$it") }
        }
        if (cookies.isNotEmpty()) {
            builder.setUniqueHeader(HttpHeaders.Cookie, cookies.joinToString("; "))
        }
        account.csrfToken?.takeIf { it.isNotBlank() }?.let {
            builder.setUniqueHeader(profile.auth.csrfHeader, it)
        }
    }

    internal fun extractRawAuthAndCookies(response: HttpResponse): ExtractedResponseAuth {
        // 按配置顺序取第一个非空响应头（确保 set-auth 优先于 authorization）
        val bearer = profile.auth.tokenResponseHeaders.firstNotNullOfOrNull { name ->
            response.headers.getAll(name)
                ?.firstOrNull { it.isNotBlank() }
                ?.let { raw ->
                    val stripped = stripBearerPrefix(raw)
                    CredentialSanitizer.cleanBearer(stripped) ?: stripped.takeIf { it.isNotBlank() }
                }
        }

        val csrfCookieName = profile.auth.effectiveCsrfCookie()
        val sessionCookieNames = profile.auth.acceptedSessionCookies()
        val responseCookies = linkedMapOf<String, String>()
        val rejectedCookieNames = mutableSetOf<String>()
        var sessionId: String? = null
        var sessionExpiresAt: Long? = null
        var csrf: String? = null
        val extractionNow = nowMillis()

        val setCookieHeaders = response.headers.getAll(HttpHeaders.SetCookie).orEmpty()
        setCookieHeaders.forEach { rawHeader ->
            CredentialSanitizer.splitSetCookieHeader(rawHeader).forEach { entry ->
                val segments = entry.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                val pair = segments.firstOrNull().orEmpty()
                val idx = pair.indexOf('=')
                if (idx <= 0) return@forEach
                val name = pair.substring(0, idx).trim()
                val lowerName = name.lowercase()
                val value = pair.substring(idx + 1).trim().trim('"')

                // 忽略 Max-Age<=0 或明确过期的清 Cookie 响应头，同时提取正向 Max-Age / Expires
                var isDeletion = false
                var entryMaxAgeExpiresAt: Long? = null
                var entryHeaderExpiresAt: Long? = null
                for (attr in segments.drop(1)) {
                    val eq = attr.indexOf('=')
                    if (eq <= 0) continue
                    val attrName = attr.substring(0, eq).trim().lowercase()
                    val attrVal = attr.substring(eq + 1).trim().trim('"')
                    when (attrName) {
                        "max-age" -> {
                            val seconds = attrVal.toLongOrNull()
                            if (seconds != null) {
                                if (seconds <= 0L) {
                                    isDeletion = true
                                } else {
                                    entryMaxAgeExpiresAt = extractionNow + seconds * 1000L
                                }
                            }
                        }
                        "expires" -> {
                            if (attrVal.contains("1970") || attrVal.contains("1969")) {
                                isDeletion = true
                            } else {
                                val parsedExp = CredentialExpiryParser.parseHttpDateMillis(attrVal)
                                if (parsedExp != null) {
                                    if (parsedExp <= extractionNow) {
                                        isDeletion = true
                                    } else {
                                        entryHeaderExpiresAt = parsedExp
                                    }
                                }
                            }
                        }
                    }
                }
                if (isDeletion || value.isEmpty() || value.equals("deleted", ignoreCase = true)) {
                    rejectedCookieNames.add(lowerName)
                    return@forEach
                }

                rejectedCookieNames.remove(lowerName)
                responseCookies[name] = value

                when {
                    name.equals(csrfCookieName, ignoreCase = true) -> csrf = value
                    sessionCookieNames.any { it.equals(name, ignoreCase = true) } -> {
                        sessionId = value
                        // RFC 6265: Max-Age 优先于 Expires
                        val cookieExp = entryMaxAgeExpiresAt ?: entryHeaderExpiresAt
                        if (cookieExp != null) {
                            sessionExpiresAt = cookieExp
                        }
                    }
                }
            }
        }

        // 兜底兼容逗号或分号拼接多条 Cookie 的 Set-Cookie 响应头（绝不误切 expires 日期中的逗号）
        if (setCookieHeaders.isNotEmpty()) {
            val combined = setCookieHeaders.joinToString("\n")
            if (sessionId == null) {
                for (candidate in sessionCookieNames) {
                    if (candidate.lowercase() in rejectedCookieNames) continue
                    val cleaned = CredentialSanitizer.cleanCookieValue(combined, key = candidate, allowBareValue = false)
                    if (cleaned != null) {
                        sessionId = cleaned
                        responseCookies[candidate] = cleaned
                        break
                    }
                }
            }
            if (csrf == null && csrfCookieName.lowercase() !in rejectedCookieNames) {
                val cleaned = CredentialSanitizer.cleanCookieValue(combined, key = csrfCookieName, allowBareValue = false)
                if (cleaned != null) {
                    csrf = cleaned
                    responseCookies[csrfCookieName] = cleaned
                }
            }
        }

        val effectiveExpiresAt = CredentialExpiryParser.inferExpiresAtMillis(
            cookieExpiresAt = sessionExpiresAt,
            bearer = bearer,
        )

        return ExtractedResponseAuth(
            bearer = bearer,
            sessionId = sessionId,
            csrfToken = csrf,
            expiresAt = effectiveExpiresAt,
            responseCookies = responseCookies,
        )
    }

    private fun toAuthUpdate(extracted: ExtractedResponseAuth, account: Account?): AuthUpdate? {
        // 只在确实产生非空变更（或服务端显式顺延过期时间）时返回，避免无意义地反复写存储
        val effectiveBearer = extracted.bearer?.takeIf { it != account?.bearer }
        val effectiveSession = extracted.sessionId?.takeIf { it != account?.sessionId }
        val effectiveCsrf = extracted.csrfToken?.takeIf { it != account?.csrfToken }
        val effectiveExpires = extracted.expiresAt?.takeIf { newExp ->
            val currentExp = account?.credentialExpiresAt
            currentExp == null || newExp > currentExp
        }
        return if (effectiveBearer != null || effectiveSession != null || effectiveCsrf != null || effectiveExpires != null) {
            AuthUpdate(effectiveBearer, effectiveSession, effectiveCsrf, effectiveExpires)
        } else {
            null
        }
    }

    private fun stripBearerPrefix(raw: String): String {
        val trimmed = raw.trim()
        val prefix = profile.auth.bearerPrefix
        if (prefix.isNotEmpty() && trimmed.startsWith(prefix, ignoreCase = true)) {
            return trimmed.substring(prefix.length).trim()
        }
        val trimmedPrefix = prefix.trim()
        if (trimmedPrefix.isNotEmpty() && trimmed.startsWith("$trimmedPrefix ", ignoreCase = true)) {
            return trimmed.substring(trimmedPrefix.length + 1).trim()
        }
        return trimmed
    }

    private fun isAuthFailure(result: ApiResult): Boolean {
        if (result.httpStatus == 401 || result.httpStatus == 403) return true
        if (result.code == 401) return true
        if (result.code == 50000 && result.httpStatus !in 500..599) return true
        val trimmedMessage = result.message?.trim().orEmpty()
        val text = when {
            trimmedMessage.isNotEmpty() -> trimmedMessage
            result.isHtmlBody -> extractHtmlTitle(result.body).orEmpty()
            else -> result.body
        }
        if (text.isBlank()) return false
        return profile.result.authKeywords.any { kw -> kw.isNotBlank() && text.contains(kw, ignoreCase = true) }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 25_000L

        private val htmlTitleRegex = Regex("""<title\b[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)

        fun looksLikeHtml(text: String, contentType: String? = null): Boolean {
            val ct = contentType?.lowercase()
            if (ct != null && (ct.contains("text/html") || ct.contains("application/xhtml"))) {
                return true
            }
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return false
            val lowerPrefix = trimmed.take(256).lowercase()
            return lowerPrefix.startsWith("<!doctype html") ||
                lowerPrefix.startsWith("<html") ||
                lowerPrefix.startsWith("<head") ||
                lowerPrefix.startsWith("<body") ||
                lowerPrefix.contains("<html") ||
                lowerPrefix.contains("<!doctype html")
        }

        fun extractHtmlTitle(html: String): String? {
            val match = htmlTitleRegex.find(html) ?: return null
            val rawTitle = match.groupValues.getOrNull(1).orEmpty()
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
            return CredentialSanitizer.sanitizeDiagnosticSnippet(rawTitle, maxLength = 80)
        }

        internal fun extractOrigin(url: String): String? {
            val scheme = QrParser.extractScheme(url) ?: return null
            val rawHostPort = QrParser.extractHost(url) ?: return null
            val normalizedHostPort = when {
                scheme == "https" && rawHostPort.endsWith(":443") -> rawHostPort.removeSuffix(":443")
                scheme == "http" && rawHostPort.endsWith(":80") -> rawHostPort.removeSuffix(":80")
                else -> rawHostPort
            }
            return "$scheme://$normalizedHostPort"
        }

        internal fun isTimeoutThrowable(t: Throwable): Boolean {
            if (t is HttpRequestTimeoutException || t is ConnectTimeoutException || t is SocketTimeoutException) {
                return true
            }
            val msg = t.message.orEmpty()
            return msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true)
        }
    }
}
