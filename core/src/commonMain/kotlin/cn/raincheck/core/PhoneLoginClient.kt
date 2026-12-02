package cn.raincheck.core

import io.ktor.client.HttpClient
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** 人机安全验证凭据（腾讯防水墙 `ticket` / `randstr` 或降级 `hcaptcha_token`）。 */
data class CaptchaToken(
    val ticket: String = "",
    val randstr: String = "",
    val hcaptchaToken: String = "",
)

/** 手机号短信验证码登录类型化错误（与 iOS `PhoneLoginError` 100% 对齐）。 */
sealed class PhoneLoginException(override val message: String) : Exception(message) {
    data object InvalidPhone : PhoneLoginException("请输入正确的 11 位中国大陆手机号")
    data object InvalidCode : PhoneLoginException("请输入有效的数字短信验证码（4–8 位）")
    data class UnsupportedEdition(override val message: String) : PhoneLoginException(message)
    data class CaptchaRequired(override val message: String) : PhoneLoginException(message)
    data class ServerError(val code: Int?, override val message: String) : PhoneLoginException(message)
    data class NetworkError(override val message: String) : PhoneLoginException(message)
    data object MissingCredentials : PhoneLoginException("登录成功但服务端未返回有效会话凭据（sessionid / set-auth）")
}

/**
 * 雨课堂官方 Web `/pc/login/` 手机号 + 短信验证码登录客户端（与 iOS `PhoneLoginClient.swift` 100% 对齐）。
 */
class PhoneLoginClient(
    val profile: ProtocolProfile,
    private val client: HttpClient = createHttpClient(),
    val api: RainCheckApi = RainCheckApi(profile, client),
) {
    constructor(api: RainCheckApi) : this(api.profile, api.httpClient, api)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    fun close() = client.close()

    /** 1. 请求下发登录短信验证码（`POST /pc/login/send_sms_login_code/`，严格保留末尾斜杠）。 */
    suspend fun sendSmsCode(
        edition: Edition,
        phone: String,
        captcha: CaptchaToken = CaptchaToken(),
    ) {
        if (isUnsupportedEdition(edition)) {
            throw PhoneLoginException.UnsupportedEdition("学堂在线暂不支持手机号验证码登录，请切换雨课堂各站点或手动导入")
        }

        val cleanedPhone = cleanPhone(phone)
        if (!isValidMainlandPhone(cleanedPhone)) {
            throw PhoneLoginException.InvalidPhone
        }

        val endpoint = profile.endpoints["phoneSendSms"] ?: fallbackSendSmsEndpoint
        val vars = Template.varsOf(
            "mobile" to cleanedPhone,
            "ticket" to captcha.ticket.trim(),
            "randstr" to captcha.randstr.trim(),
            "hcaptchaToken" to captcha.hcaptchaToken.trim(),
        )
        val bodyTemplate = endpoint.body ?: fallbackSendSmsEndpoint.body!!

        val response = performRequest(edition, endpoint, vars, bodyTemplate)
        val text = readBodySafely(response)
        val parsed = parsePcLoginResponse(text)
        val status = response.status.value

        if (status !in 200..299 || parsed?.success != true) {
            throw mapFailureError(
                httpStatus = status,
                response = parsed,
                defaultMessage = "发送短信验证码失败 (HTTP $status)",
            )
        }
    }

    /**
     * 2. 使用手机号 + 短信验证码登录（`POST /pc/login/verify_pwd_login/`，严格保留末尾斜杠），
     * 提取 `Set-Cookie`（`sessionid` / `csrftoken`）与可选 `set-auth`，并尝试拉取 `basic-info` 丰富用户信息。
     */
    suspend fun loginWithSmsCode(
        edition: Edition,
        phone: String,
        code: String,
    ): Account {
        if (isUnsupportedEdition(edition)) {
            throw PhoneLoginException.UnsupportedEdition("学堂在线暂不支持手机号验证码登录，请切换雨课堂各站点或手动导入")
        }

        val cleanedPhone = cleanPhone(phone)
        if (!isValidMainlandPhone(cleanedPhone)) {
            throw PhoneLoginException.InvalidPhone
        }

        val cleanedCode = code.trim()
        if (cleanedCode.length !in 4..8 || !cleanedCode.all { it in '0'..'9' }) {
            throw PhoneLoginException.InvalidCode
        }

        val endpoint = profile.endpoints["phoneVerifyLogin"] ?: fallbackVerifyLoginEndpoint
        val vars = Template.varsOf(
            "mobile" to cleanedPhone,
            "code" to cleanedCode,
        )
        val bodyTemplate = endpoint.body ?: fallbackVerifyLoginEndpoint.body!!

        val response = performRequest(edition, endpoint, vars, bodyTemplate)
        val text = readBodySafely(response)
        val parsed = parsePcLoginResponse(text)
        val status = response.status.value

        if (status !in 200..299 || parsed?.success != true) {
            throw mapFailureError(
                httpStatus = status,
                response = parsed,
                defaultMessage = "手机号登录失败 (HTTP $status)",
            )
        }

        val credentials = api.extractRawAuthAndCookies(response)
        if (credentials.bearer == null && credentials.sessionId == null) {
            throw PhoneLoginException.MissingCredentials
        }

        val suffix4 = cleanedPhone.takeLast(4)
        val fallbackLabel = "雨课堂用户($suffix4)"
        val candidate = Account(
            id = randomId(),
            label = fallbackLabel,
            host = edition.host,
            scheme = edition.scheme,
            bearer = credentials.bearer,
            sessionId = credentials.sessionId,
            csrfToken = credentials.csrfToken,
            enabled = true,
            createdAt = nowMillis(),
            lastOkAt = null,
            userId = null,
            note = "",
        )

        return try {
            val verified = api.fetchMe(candidate)
            val base = verified.refreshedAccount ?: candidate
            base.copy(
                label = verified.name?.trim()?.takeIf { it.isNotEmpty() } ?: base.label,
                userId = verified.userId?.trim()?.takeIf { it.isNotEmpty() } ?: base.userId,
                lastOkAt = nowMillis(),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // basic-info 临时降级时仍保留有效会话凭据与脱敏后四位标签
            candidate
        }
    }

    private data class PcLoginResponse(
        val success: Boolean?,
        val statusCode: Int?,
        val message: String?,
    )

    private suspend fun performRequest(
        edition: Edition,
        endpoint: EndpointSpec,
        vars: Map<String, JsonElement>,
        bodyTemplate: JsonObject,
    ): HttpResponse {
        val scheme = edition.scheme.trim().lowercase().ifEmpty { "https" }
        val host = edition.host.trim()
        val origin = "$scheme://$host"
        val renderedPath = Template.renderPath(endpoint.path, vars)
        val renderedQuery = Template.renderMap(endpoint.query, vars)
        val url = api.buildUrl(origin, renderedPath, renderedQuery)
        val methodName = endpoint.method.trim().uppercase().ifEmpty { "POST" }
        val renderedBody = Template.renderBody(bodyTemplate, vars)

        return try {
            client.request(url) {
                this.method = HttpMethod.parse(methodName)
                headers.remove(HttpHeaders.ContentType)
                headers.remove(HttpHeaders.Accept)
                headers.append(HttpHeaders.Accept, "application/json, text/plain, */*")
                headers.remove(HttpHeaders.Origin)
                headers.append(HttpHeaders.Origin, origin)
                headers.remove(HttpHeaders.Referrer)
                headers.append(HttpHeaders.Referrer, "$origin/web")
                val ua = profile.userAgent.trim()
                if (ua.isNotEmpty()) {
                    headers.remove(HttpHeaders.UserAgent)
                    headers.append(HttpHeaders.UserAgent, ua)
                }
                setBody(TextContent(renderedBody.toString(), ContentType.Application.Json))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (RainCheckApi.isTimeoutThrowable(t)) {
                throw PhoneLoginException.NetworkError("网络请求超时，请检查网络后重试")
            }
            val detail = t.message ?: t::class.simpleName ?: "未知网络错误"
            throw PhoneLoginException.NetworkError("网络请求异常：$detail")
        }
    }

    private suspend fun readBodySafely(response: HttpResponse): String = try {
        response.bodyAsText()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        ""
    }

    private fun parsePcLoginResponse(text: String): PcLoginResponse? {
        if (text.isBlank()) return null
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val success = obj["success"].asStrictBoolOrNull()
        val statusCode = listOf("status_code", "statusCode", "code")
            .firstNotNullOfOrNull { key -> obj[key].asNonNullIntOrNull() }
        val message = listOf("msg", "message", "detail")
            .firstNotNullOfOrNull { key -> obj[key].asStrictNonBlankStringOrNull() }
        return PcLoginResponse(success = success, statusCode = statusCode, message = message)
    }

    companion object {
        const val TENCENT_CAPTCHA_APP_ID = "2091064951"

        private val fallbackSendSmsEndpoint = EndpointSpec(
            method = "POST",
            path = "/pc/login/send_sms_login_code/",
            body = JsonObject(
                mapOf(
                    "mobile" to JsonPrimitive("{mobile}"),
                    "login" to JsonPrimitive(true),
                    "ticket" to JsonPrimitive("{ticket}"),
                    "randstr" to JsonPrimitive("{randstr}"),
                    "hcaptcha_token" to JsonPrimitive("{hcaptchaToken}"),
                ),
            ),
            auth = false,
        )

        private val fallbackVerifyLoginEndpoint = EndpointSpec(
            method = "POST",
            path = "/pc/login/verify_pwd_login/",
            body = JsonObject(
                mapOf(
                    "type" to JsonPrimitive("PC"),
                    "name" to JsonPrimitive("{mobile}"),
                    "pwd" to JsonPrimitive("{code}"),
                ),
            ),
            auth = false,
        )

        fun cleanPhone(raw: String): String =
            raw.trim()
                .replace("-", "")
                .replace(" ", "")
                .replace("\u00A0", "")

        /** 清理空格与连字符后校验中国大陆 11 位手机号（`^1[3456789]\d{9}$`）。 */
        fun isValidMainlandPhone(raw: String): Boolean {
            val cleaned = cleanPhone(raw)
            if (cleaned.length != 11) return false
            if (cleaned[0] != '1') return false
            if (cleaned[1] !in "3456789") return false
            return cleaned.all { it in '0'..'9' }
        }

        /** 学堂在线（精确 `xuetangx.com` 或 `*.xuetangx.com`）不支持 `/pc/login/` 手机号验证码登录。 */
        fun isUnsupportedEdition(edition: Edition): Boolean {
            val effectiveScheme = edition.scheme.trim().lowercase().ifEmpty { "https" }
            val rawHost = edition.host.trim().lowercase()
            val parsedHostPort = QrParser.extractHost("$effectiveScheme://$rawHost") ?: rawHost
            val host = if (parsedHostPort.startsWith("[")) {
                parsedHostPort.substringBefore(']') + "]"
            } else {
                parsedHostPort.substringBefore(':')
            }
            return host == "xuetangx.com" || host.endsWith(".xuetangx.com")
        }

        /** 远端 HTTPS 站点发送短信前需通过腾讯防水墙人机验证；本地 `mock` / `127.0.0.1` / `localhost` 直接放行。 */
        fun requiresWebCaptcha(edition: Edition): Boolean {
            val scheme = edition.scheme.trim().lowercase()
            if (scheme != "https") return false
            if (edition.id.trim().equals("mock", ignoreCase = true)) return false
            val rawHost = edition.host.trim().lowercase()
            val parsedHostPort = QrParser.extractHost("$scheme://$rawHost") ?: rawHost
            val parsedHost = if (parsedHostPort.startsWith("[")) {
                parsedHostPort.substringAfter('[').substringBefore(']')
            } else {
                parsedHostPort.substringBefore(':')
            }
            if (parsedHost.isEmpty() ||
                parsedHost == "127.0.0.1" ||
                parsedHost == "localhost" ||
                parsedHost == "::1" ||
                parsedHost.endsWith(".local")
            ) {
                return false
            }
            return true
        }

        private fun mapFailureError(
            httpStatus: Int,
            response: PcLoginResponse?,
            defaultMessage: String,
        ): PhoneLoginException {
            val code = response?.statusCode
            val serverMessage = response?.message
            return when (code) {
                300402 -> PhoneLoginException.ServerError(300402, "无效的手机号格式")
                300404 -> PhoneLoginException.ServerError(300404, "验证码已过期或已被使用，请重新获取")
                300405 -> PhoneLoginException.ServerError(300405, "验证码错误，请核对后重试")
                300408 -> PhoneLoginException.CaptchaRequired("发送短信验证码失败，请完成安全验证后重试")
                300409 -> PhoneLoginException.ServerError(300409, "该手机号账号不存在或未绑定")
                300411 -> PhoneLoginException.ServerError(300411, "错误的登录类型")
                300412 -> PhoneLoginException.ServerError(300412, "校验失败或账号错误")
                300415 -> PhoneLoginException.ServerError(300415, "验证码已发送，请稍后再试")
                300416 -> PhoneLoginException.CaptchaRequired("腾讯防水墙校验失败，请重新验证")
                300417 -> PhoneLoginException.ServerError(
                    300417,
                    "登录成功但尚未完成高校身份绑定，请先前往雨课堂网页端完成绑定",
                )
                else -> PhoneLoginException.ServerError(code, serverMessage ?: defaultMessage)
            }
        }
    }
}
