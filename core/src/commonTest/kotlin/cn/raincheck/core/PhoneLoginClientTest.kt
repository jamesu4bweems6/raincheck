package cn.raincheck.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.Headers
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneLoginClientTest {

    private val profile: ProtocolProfile = ProtocolProfile.parse(readProtocolFile("profile.json"))
    private val json = Json { ignoreUnknownKeys = true }

    private data class MockReply(
        val status: Int,
        val body: String,
        val headers: List<Pair<String, String>> = emptyList(),
        val contentType: String = "application/json",
    )

    private fun makePhoneClient(
        customProfile: ProtocolProfile = profile,
        responder: (HttpRequestData) -> MockReply,
    ): PhoneLoginClient {
        val engine = MockEngine { request ->
            val reply = responder(request)
            val builtHeaders: Headers = HeadersBuilder().apply {
                append(HttpHeaders.ContentType, reply.contentType)
                reply.headers.forEach { (k, v) -> append(k, v) }
            }.build()
            respond(
                content = ByteReadChannel(reply.body),
                status = HttpStatusCode.fromValue(reply.status),
                headers = builtHeaders,
            )
        }
        return PhoneLoginClient(customProfile, HttpClient(engine) { expectSuccess = false })
    }

    private fun makeRainApi(
        customProfile: ProtocolProfile = profile,
        responder: (HttpRequestData) -> MockReply,
    ): RainCheckApi {
        val engine = MockEngine { request ->
            val reply = responder(request)
            val builtHeaders: Headers = HeadersBuilder().apply {
                append(HttpHeaders.ContentType, reply.contentType)
                reply.headers.forEach { (k, v) -> append(k, v) }
            }.build()
            respond(
                content = ByteReadChannel(reply.body),
                status = HttpStatusCode.fromValue(reply.status),
                headers = builtHeaders,
            )
        }
        return RainCheckApi(customProfile, HttpClient(engine) { expectSuccess = false })
    }

    private fun bodyJsonOf(request: HttpRequestData): JsonObject? {
        val text = (request.body as? TextContent)?.text ?: return null
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
    }

    private fun contentTypeOf(request: HttpRequestData): String? =
        request.body.contentType?.toString() ?: request.headers[HttpHeaders.ContentType]

    @Test
    fun `1_中国大陆手机号校验与人机验证策略`() {
        val validNumbers = listOf(
            "13800138000",
            "14512345678",
            "15912345678",
            "16612345678",
            "17712345678",
            "18812345678",
            "19912345678",
            " 138-0013-8000 ",
            "138 0013 8000",
        )
        validNumbers.forEach { phone ->
            assertTrue(PhoneLoginClient.isValidMainlandPhone(phone), "合法大陆手机号应校验通过: $phone")
        }

        val invalidNumbers = listOf(
            "",
            "   ",
            "10800138000",
            "11800138000",
            "12800138000",
            "23800138000",
            "1380013800",
            "138001380001",
            "1380013800a",
            "1380013800\uFF10",
            "+8613800138000",
            "abcdefg1234",
        )
        invalidNumbers.forEach { phone ->
            assertFalse(PhoneLoginClient.isValidMainlandPhone(phone), "非法手机号格式必须拒绝: $phone")
        }

        assertEquals("2091064951", PhoneLoginClient.TENCENT_CAPTCHA_APP_ID)

        listOf("www", "pro", "changjiang", "huanghe").forEach { editionId ->
            val edition = assertNotNull(profile.edition(editionId))
            assertTrue(PhoneLoginClient.requiresWebCaptcha(edition))
        }
        val mockEdition = assertNotNull(profile.edition("mock"))
        assertFalse(PhoneLoginClient.requiresWebCaptcha(mockEdition))
        assertFalse(
            PhoneLoginClient.requiresWebCaptcha(
                Edition(id = "local", label = "Local", host = "localhost:8787", scheme = "https"),
            ),
        )
        assertFalse(
            PhoneLoginClient.requiresWebCaptcha(
                Edition(id = "local6", label = "Local6", host = "[::1]:8787", scheme = "https"),
            ),
        )
    }

    @Test
    fun `2_sendSmsCode 请求结构保留末尾斜杠且严格校验布尔 success`() = runTest {
        val edition = assertNotNull(profile.edition("www"))

        var methodSeen: String? = null
        var urlSeen: String? = null
        var pathSeen: String? = null
        var originSeen: String? = null
        var refererSeen: String? = null
        var contentTypeSeen: String? = null
        var acceptSeen: String? = null
        var userAgentSeen: String? = null
        var bodySeen: JsonObject? = null

        val client = makePhoneClient { request ->
            methodSeen = request.method.value
            urlSeen = request.url.toString()
            pathSeen = request.url.encodedPath
            originSeen = request.headers[HttpHeaders.Origin]
            refererSeen = request.headers[HttpHeaders.Referrer]
            contentTypeSeen = contentTypeOf(request)
            acceptSeen = request.headers[HttpHeaders.Accept]
            userAgentSeen = request.headers[HttpHeaders.UserAgent]
            bodySeen = bodyJsonOf(request)
            MockReply(200, """{"success":true,"msg":""}""")
        }

        val captcha = CaptchaToken(ticket = "t03-ticket-value", randstr = "@rand123", hcaptchaToken = "")
        client.sendSmsCode(edition = edition, phone = "138-0013-8000", captcha = captcha)

        assertEquals("POST", methodSeen)
        assertEquals("https://www.yuketang.cn/pc/login/send_sms_login_code/", urlSeen)
        assertEquals("/pc/login/send_sms_login_code/", pathSeen)
        assertEquals("https://www.yuketang.cn", originSeen)
        assertNotEquals("file://", originSeen)
        assertEquals("https://www.yuketang.cn/web", refererSeen)
        assertEquals("application/json", contentTypeSeen)
        assertEquals("application/json, text/plain, */*", acceptSeen)
        assertEquals(profile.userAgent, userAgentSeen)

        val body = assertNotNull(bodySeen)
        assertEquals(setOf("mobile", "login", "ticket", "randstr", "hcaptcha_token"), body.keys)
        assertEquals("13800138000", body["mobile"]?.jsonPrimitive?.content)
        assertEquals(true, body["login"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("t03-ticket-value", body["ticket"]?.jsonPrimitive?.content)
        assertEquals("@rand123", body["randstr"]?.jsonPrimitive?.content)
        assertEquals("", body["hcaptcha_token"]?.jsonPrimitive?.content)

        // 严格布尔防护：success: 1 不可误判为 true
        val nonBoolClient = makePhoneClient {
            MockReply(200, """{"success":1,"status_code":300408,"msg":"invalid bool"}""")
        }
        val err = assertFailsWith<PhoneLoginException> {
            nonBoolClient.sendSmsCode(edition, "13800138000", captcha)
        }
        assertIs<PhoneLoginException.CaptchaRequired>(err)
    }

    @Test
    fun `3_sendSmsCode 错误码映射与本地校验拦截`() = runTest {
        val edition = assertNotNull(profile.edition("www"))
        val captcha = CaptchaToken(ticket = "t1", randstr = "@r1")

        // 300408 -> CaptchaRequired
        val c300408 = makePhoneClient {
            MockReply(200, """{"success":false,"status_code":300408,"msg":"发送短信验证码失败","data":{}}""")
        }
        val e300408 = assertFailsWith<PhoneLoginException.CaptchaRequired> {
            c300408.sendSmsCode(edition, "13800138000", captcha)
        }
        assertTrue(e300408.message.isNotEmpty())

        // 300415 -> ServerError
        val c300415 = makePhoneClient {
            MockReply(200, """{"success":false,"status_code":300415,"msg":"too frequent","data":{}}""")
        }
        val e300415 = assertFailsWith<PhoneLoginException.ServerError> {
            c300415.sendSmsCode(edition, "13800138000", captcha)
        }
        assertEquals(300415, e300415.code)
        assertTrue(e300415.message.contains("稍后再试"))

        // 300416 -> CaptchaRequired
        val c300416 = makePhoneClient {
            MockReply(200, """{"success":false,"status_code":300416,"msg":"腾讯防水墙校验失败","data":{}}""")
        }
        val e300416 = assertFailsWith<PhoneLoginException.CaptchaRequired> {
            c300416.sendSmsCode(edition, "13800138000", captcha)
        }
        assertTrue(e300416.message.contains("防水墙"))

        // 300402 -> ServerError
        val c300402 = makePhoneClient {
            MockReply(200, """{"success":false,"status_code":300402,"msg":"invalid mobile","data":{}}""")
        }
        val e300402 = assertFailsWith<PhoneLoginException.ServerError> {
            c300402.sendSmsCode(edition, "13800138000", captcha)
        }
        assertEquals(300402, e300402.code)
        assertTrue(e300402.message.contains("手机号"))

        // 学堂在线站点拦截（零网络请求）
        val xuetangx = assertNotNull(profile.edition("xuetangx"))
        var networkCalls = 0
        val guardClient = makePhoneClient {
            networkCalls++
            MockReply(200, """{"success":true}""")
        }
        val eXt = assertFailsWith<PhoneLoginException.UnsupportedEdition> {
            guardClient.sendSmsCode(xuetangx, "13800138000", captcha)
        }
        assertTrue(eXt.message.contains("学堂在线"))
        assertEquals(0, networkCalls)

        // 非法手机号本地拦截（零网络请求）
        assertFailsWith<PhoneLoginException.InvalidPhone> {
            guardClient.sendSmsCode(edition, "12345", captcha)
        }
        assertEquals(0, networkCalls)
    }

    @Test
    fun `4_loginWithSmsCode 成功提取逗号与分号 Set-Cookie 并调用 basic-info 丰富账号`() = runTest {
        val edition = assertNotNull(profile.edition("www"))

        var verifyMethod: String? = null
        var verifyUrl: String? = null
        var verifyOrigin: String? = null
        var verifyReferer: String? = null
        var verifyBody: JsonObject? = null
        var meCookie: String? = null
        var meCsrf: String? = null

        val client = makePhoneClient { request ->
            when (request.url.encodedPath) {
                "/pc/login/verify_pwd_login/" -> {
                    verifyMethod = request.method.value
                    verifyUrl = request.url.toString()
                    verifyOrigin = request.headers[HttpHeaders.Origin]
                    verifyReferer = request.headers[HttpHeaders.Referrer]
                    verifyBody = bodyJsonOf(request)
                    MockReply(
                        status = 200,
                        body = """{"success":true,"msg":"","data":{}}""",
                        headers = listOf(
                            "Set-Cookie" to "sessionid=sms-sid-1001; Path=/; HttpOnly, csrftoken=sms-csrf-1001; Path=/",
                        ),
                    )
                }
                "/api/v3/user/basic-info" -> {
                    meCookie = request.headers[HttpHeaders.Cookie]
                    meCsrf = request.headers["X-CSRFToken"]
                    MockReply(
                        status = 200,
                        body = """{"code":0,"msg":"","data":{"id":"u2026","name":"赵同学"}}""",
                        headers = listOf("set-auth" to "Bearer sms-refreshed-tok"),
                    )
                }
                else -> MockReply(404, """{"code":40400}""")
            }
        }

        val account = client.loginWithSmsCode(edition, "138-0013-8000", "654321")
        assertEquals("POST", verifyMethod)
        assertEquals("https://www.yuketang.cn/pc/login/verify_pwd_login/", verifyUrl)
        assertEquals("https://www.yuketang.cn", verifyOrigin)
        assertEquals("https://www.yuketang.cn/web", verifyReferer)
        val body = assertNotNull(verifyBody)
        assertEquals(setOf("type", "name", "pwd"), body.keys)
        assertEquals("PC", body["type"]?.jsonPrimitive?.content)
        assertEquals("13800138000", body["name"]?.jsonPrimitive?.content)
        assertEquals("654321", body["pwd"]?.jsonPrimitive?.content)

        assertTrue(meCookie?.contains("sessionid=sms-sid-1001") == true)
        assertTrue(meCookie?.contains("csrftoken=sms-csrf-1001") == true)
        assertEquals("sms-csrf-1001", meCsrf)

        assertEquals("sms-sid-1001", account.sessionId)
        assertEquals("sms-csrf-1001", account.csrfToken)
        assertEquals("sms-refreshed-tok", account.bearer)
        assertEquals("u2026", account.userId)
        assertEquals("赵同学", account.label)
        assertEquals("www.yuketang.cn", account.host)
        assertEquals("https", account.scheme)
        assertTrue(account.hasCredential)
        assertTrue(account.createdAt > 0L)
        assertNotNull(account.lastOkAt)

        // 兼容分号拼接 Set-Cookie: sessionid=...; csrftoken=...
        val semiClient = makePhoneClient { request ->
            when (request.url.encodedPath) {
                "/pc/login/verify_pwd_login/" -> MockReply(
                    200,
                    """{"success":true}""",
                    headers = listOf("Set-Cookie" to "sessionid=sms-sid-semi; csrftoken=sms-csrf-semi"),
                )
                "/api/v3/user/basic-info" -> MockReply(200, """{"code":0,"data":{"id":"u2027","name":"钱同学"}}""")
                else -> MockReply(404, """{"code":40400}""")
            }
        }
        val semiAcc = semiClient.loginWithSmsCode(edition, "13900139000", "123456")
        assertEquals("sms-sid-semi", semiAcc.sessionId)
        assertEquals("sms-csrf-semi", semiAcc.csrfToken)
        assertEquals("u2027", semiAcc.userId)
        assertEquals("钱同学", semiAcc.label)
    }

    @Test
    fun `5_basic-info 降级时保留有效 Cookie 与脱敏后四位标签`() = runTest {
        val edition = assertNotNull(profile.edition("www"))
        val client = makePhoneClient { request ->
            when (request.url.encodedPath) {
                "/pc/login/verify_pwd_login/" -> MockReply(
                    200,
                    """{"success":true,"msg":""}""",
                    headers = listOf("Set-Cookie" to "sessionid=sms-sid-deg; Path=/; HttpOnly, csrftoken=sms-csrf-deg; Path=/"),
                )
                "/api/v3/user/basic-info" -> MockReply(500, """{"code":50000,"msg":"用户信息接口暂时不可用"}""")
                else -> MockReply(404, """{"code":40400}""")
            }
        }

        val account = client.loginWithSmsCode(edition, "13800138000", "123456")
        assertEquals("sms-sid-deg", account.sessionId)
        assertEquals("sms-csrf-deg", account.csrfToken)
        assertNull(account.bearer)
        assertTrue(account.hasCredential)
        assertEquals("雨课堂用户(8000)", account.label)
        assertFalse(account.label.contains("13800138000"))
        assertNull(account.userId)
        assertTrue(account.createdAt > 0L)
        assertNull(account.lastOkAt)
    }

    @Test
    fun `6_loginWithSmsCode 拒绝空凭据与过期 Cookie 并映射业务错误码`() = runTest {
        val edition = assertNotNull(profile.edition("www"))

        val expectedCodeErrors = listOf(
            300404 to "过期",
            300405 to "错误",
            300409 to "不存在",
            300411 to "登录类型",
            300412 to "校验失败",
            300417 to "绑定",
        )
        expectedCodeErrors.forEach { (code, kw) ->
            val c = makePhoneClient {
                MockReply(200, """{"success":false,"status_code":$code,"msg":"server error","data":{}}""")
            }
            val err = assertFailsWith<PhoneLoginException.ServerError> {
                c.loginWithSmsCode(edition, "13800138000", "123456")
            }
            assertEquals(code, err.code)
            assertTrue(err.message.contains(kw), "预期包含 $kw，实际 ${err.message}")
        }

        var basicInfoCalls = 0
        val emptyCredClient = makePhoneClient { req ->
            if (req.url.encodedPath == "/api/v3/user/basic-info") basicInfoCalls++
            MockReply(200, """{"success":true,"msg":"ok","data":{}}""")
        }
        assertFailsWith<PhoneLoginException.MissingCredentials> {
            emptyCredClient.loginWithSmsCode(edition, "13800138000", "123456")
        }
        assertEquals(0, basicInfoCalls)

        val csrfOnlyClient = makePhoneClient { req ->
            if (req.url.encodedPath == "/api/v3/user/basic-info") basicInfoCalls++
            MockReply(
                200,
                """{"success":true}""",
                headers = listOf("Set-Cookie" to "csrftoken=only-csrf; Path=/, sessionid=; Max-Age=0; Path=/"),
            )
        }
        assertFailsWith<PhoneLoginException.MissingCredentials> {
            csrfOnlyClient.loginWithSmsCode(edition, "13800138000", "123456")
        }
        assertEquals(0, basicInfoCalls)

        var codeValidationCalls = 0
        val validationClient = makePhoneClient {
            codeValidationCalls++
            MockReply(200, """{"success":true}""")
        }
        listOf("", "123", "123456789", "12ab56").forEach { bad ->
            assertFailsWith<PhoneLoginException.InvalidCode> {
                validationClient.loginWithSmsCode(edition, "13800138000", bad)
            }
        }
        assertEquals(0, codeValidationCalls)
    }

    @Test
    fun `7_全站点 fetchMe 发送干净 Web 请求头并清洗历史桌面端配置`() = runTest {
        data class CapturedMe(
            val xClient: String?,
            val xtbz: String?,
            val origin: String?,
            val referer: String?,
            val desktopV: String?,
            val auth: String?,
            val cookie: String?,
            val csrf: String?,
        )

        listOf("www", "pro", "changjiang", "huanghe", "mock").forEach { editionId ->
            val edition = assertNotNull(profile.edition(editionId))
            val expectedOrigin = "${edition.scheme}://${edition.host}"
            val expectedReferer = "$expectedOrigin/v2/web/index"

            var loginDesktopV: String? = null
            var meCaptured: CapturedMe? = null

            val client = makePhoneClient { request ->
                when (request.url.encodedPath) {
                    "/pc/login/verify_pwd_login/" -> {
                        loginDesktopV = request.headers["desktop-v"]
                        MockReply(
                            200,
                            """{"success":true,"msg":"","data":{}}""",
                            headers = listOf("Set-Cookie" to "sessionid=web-sid-$editionId; HttpOnly; Path=/, csrftoken=web-csrf-$editionId; Path=/"),
                        )
                    }
                    "/api/v3/user/basic-info" -> {
                        val captured = CapturedMe(
                            xClient = request.headers["X-Client"],
                            xtbz = request.headers["xtbz"],
                            origin = request.headers[HttpHeaders.Origin],
                            referer = request.headers[HttpHeaders.Referrer],
                            desktopV = request.headers["desktop-v"],
                            auth = request.headers[HttpHeaders.Authorization],
                            cookie = request.headers[HttpHeaders.Cookie],
                            csrf = request.headers["X-CSRFToken"],
                        )
                        meCaptured = captured
                        if (captured.desktopV != null || captured.xClient != "web" || captured.origin == "file://") {
                            MockReply(401, """{"code":401,"msg":"登录失效，请重新登录"}""")
                        } else {
                            MockReply(200, """{"code":0,"msg":"","data":{"id":"uid-$editionId","name":"用户-$editionId"}}""")
                        }
                    }
                    else -> MockReply(404, """{"code":40400}""")
                }
            }

            val acc = client.loginWithSmsCode(edition, "13800138000", "654321")
            assertNull(loginDesktopV)
            val me = assertNotNull(meCaptured)
            assertEquals("web", me.xClient)
            assertEquals("ykt", me.xtbz)
            assertEquals(expectedOrigin, me.origin)
            assertEquals(expectedReferer, me.referer)
            assertNull(me.desktopV)
            assertNull(me.auth)
            assertTrue(me.cookie?.contains("sessionid=web-sid-$editionId") == true)
            assertTrue(me.cookie?.contains("csrftoken=web-csrf-$editionId") == true)
            assertEquals("web-csrf-$editionId", me.csrf)
            assertEquals("用户-$editionId", acc.label)
            assertNotNull(acc.lastOkAt)
        }

        // 防御性清洗历史 desktop headers
        val legacyProfile = profile.copy(
            headers = mapOf(
                "xtbz" to "ykt",
                "desktop-v" to "v2",
                "X-Client" to "desktop",
                "Origin" to "file://",
                "Accept" to "application/json, text/plain, */*",
            ),
        )
        var sanitized: CapturedMe? = null
        val legacyClient = makePhoneClient(legacyProfile) { request ->
            when (request.url.encodedPath) {
                "/pc/login/verify_pwd_login/" -> MockReply(
                    200,
                    """{"success":true,"msg":""}""",
                    headers = listOf("Set-Cookie" to "sessionid=legacy-sid; HttpOnly; Path=/"),
                )
                "/api/v3/user/basic-info" -> {
                    sanitized = CapturedMe(
                        xClient = request.headers["X-Client"],
                        xtbz = request.headers["xtbz"],
                        origin = request.headers[HttpHeaders.Origin],
                        referer = request.headers[HttpHeaders.Referrer],
                        desktopV = request.headers["desktop-v"],
                        auth = request.headers[HttpHeaders.Authorization],
                        cookie = request.headers[HttpHeaders.Cookie],
                        csrf = request.headers["X-CSRFToken"],
                    )
                    MockReply(200, """{"code":0,"data":{"id":"u-legacy","name":"老配置用户"}}""")
                }
                else -> MockReply(404, """{"code":40400}""")
            }
        }
        val legacyAcc = legacyClient.loginWithSmsCode(assertNotNull(legacyProfile.edition("www")), "13800138000", "123456")
        val cleaned = assertNotNull(sanitized)
        assertEquals("web", cleaned.xClient)
        assertEquals("ykt", cleaned.xtbz)
        assertEquals("https://www.yuketang.cn", cleaned.origin)
        assertEquals("https://www.yuketang.cn/v2/web/index", cleaned.referer)
        assertNull(cleaned.desktopV)
        assertEquals("老配置用户", legacyAcc.label)
    }

    @Test
    fun `8_Django 多 Cookie Set-Cookie 含 expires 日期逗号完整解析无属性泄漏`() = runTest {
        val djangoSetCookie =
            "csrftoken=csrf_django_2027_val; expires=Tue, 23-Nov-2027 11:52:14 GMT; Max-Age=31449600; Path=/, sessionid=real_sid_value; HttpOnly; Path=/"

        val entries = CredentialSanitizer.splitSetCookieHeader(djangoSetCookie)
        assertEquals(2, entries.size)
        assertTrue(entries[0].startsWith("csrftoken=csrf_django_2027_val"))
        assertTrue(entries[1].startsWith("sessionid=real_sid_value"))

        assertEquals("real_sid_value", CredentialSanitizer.cleanCookieValue(djangoSetCookie, "sessionid"))
        assertEquals("csrf_django_2027_val", CredentialSanitizer.cleanCookieValue(djangoSetCookie, "csrftoken"))

        val edition = assertNotNull(profile.edition("www"))
        var meCookie: String? = null
        var meCsrf: String? = null

        val client = makePhoneClient { request ->
            when (request.url.encodedPath) {
                "/pc/login/verify_pwd_login/" -> MockReply(
                    200,
                    """{"success":true,"msg":"","data":{}}""",
                    headers = listOf("Set-Cookie" to djangoSetCookie),
                )
                "/api/v3/user/basic-info" -> {
                    meCookie = request.headers[HttpHeaders.Cookie]
                    meCsrf = request.headers["X-CSRFToken"]
                    MockReply(200, """{"code":0,"msg":"","data":{"id":"u-django","name":"孙同学"}}""")
                }
                else -> MockReply(404, """{"code":40400}""")
            }
        }

        val account = client.loginWithSmsCode(edition, "13800138000", "654321")
        assertEquals("real_sid_value", account.sessionId)
        assertEquals("csrf_django_2027_val", account.csrfToken)
        assertEquals("u-django", account.userId)
        assertEquals("孙同学", account.label)
        assertNotNull(account.lastOkAt)

        val sentCookie = assertNotNull(meCookie)
        assertTrue(sentCookie.contains("sessionid=real_sid_value"))
        assertTrue(sentCookie.contains("csrftoken=csrf_django_2027_val"))
        listOf("expires", "Max-Age", "Path=", "HttpOnly", ",").forEach { attr ->
            assertFalse(sentCookie.contains(attr), "Cookie 请求头不得泄漏属性: $attr")
        }
        assertEquals("csrf_django_2027_val", meCsrf)
    }

    @Test
    fun `9_fetchMe 过期 Bearer 401 后纯 Cookie 重试成功并清理旧 Bearer 且保护自定义标签`() = runTest {
        val seenAuths = mutableListOf<String?>()
        val seenCookies = mutableListOf<String?>()
        val api = makeRainApi { request ->
            val auth = request.headers[HttpHeaders.Authorization]
            val cookie = request.headers[HttpHeaders.Cookie]
            seenAuths += auth
            seenCookies += cookie
            if (auth != null) {
                MockReply(401, """{"code":401,"msg":"登录失效，请重新登录"}""")
            } else if (cookie?.contains("sessionid=valid-web-sid-888") == true) {
                MockReply(200, """{"code":0,"msg":"","data":{"id":"u-5566","name":"陈同学"}}""")
            } else if (cookie?.contains("sessionid=custom-sid-999") == true) {
                MockReply(200, """{"code":0,"msg":"","data":{"id":"u-9999","name":"服务端真实姓名"}}""")
            } else {
                MockReply(401, """{"code":401,"msg":"缺少有效会话"}""")
            }
        }

        val stalePlaceholder = Account(
            id = "acc-stale-bearer",
            label = "雨课堂用户(8000)",
            host = "changjiang.yuketang.cn",
            scheme = "https",
            bearer = "stale-lesson-bearer-999",
            sessionId = "valid-web-sid-888",
            csrfToken = "valid-web-csrf-777",
        )
        val verified = api.fetchMe(stalePlaceholder)
        assertEquals(listOf("Bearer stale-lesson-bearer-999", null), seenAuths)
        assertTrue(seenCookies[1]?.contains("sessionid=valid-web-sid-888") == true)
        assertEquals("u-5566", verified.userId)
        assertEquals("陈同学", verified.name)
        val refreshed = assertNotNull(verified.refreshedAccount)
        assertNull(refreshed.bearer, "纯 Cookie 重试成功后必须清除过期旧 bearer")
        assertEquals("valid-web-sid-888", refreshed.sessionId)
        assertEquals("valid-web-csrf-777", refreshed.csrfToken)
        assertEquals("陈同学", refreshed.label, "占位标签应自动升级为真实用户名")
        assertNotNull(refreshed.lastOkAt)

        // 自定义标签绝不被覆盖
        val customAccount = Account(
            id = "acc-custom",
            label = "我的主号",
            host = "pro.yuketang.cn",
            scheme = "https",
            sessionId = "custom-sid-999",
            csrfToken = "custom-csrf-999",
        )
        val verifiedCustom = api.fetchMe(customAccount)
        assertEquals("我的主号", verifiedCustom.refreshedAccount?.label)
        assertEquals("u-9999", verifiedCustom.refreshedAccount?.userId)

        // 真正过期时抛出 ApiException.AuthFailed
        val expiredAcc = Account(id = "acc-exp", label = "过期号", sessionId = "bad-sid")
        assertFailsWith<ApiException.AuthFailed> {
            api.fetchMe(expiredAcc)
        }
    }

    @Test
    fun `10_无关 Set-Cookie lang=zh 隔离不生成虚假凭据且不污染既有账号`() = runTest {
        val edition = assertNotNull(profile.edition("www"))
        val unrelatedLoginClient = makePhoneClient {
            MockReply(200, """{"success":true,"msg":"","data":{}}""", headers = listOf("Set-Cookie" to "lang=zh"))
        }
        assertFailsWith<PhoneLoginException.MissingCredentials> {
            unrelatedLoginClient.loginWithSmsCode(edition, "13800138000", "654321")
        }

        val rainApi = makeRainApi {
            MockReply(
                200,
                """{"code":0,"msg":"","data":{"id":"u-keep","name":"吴同学"}}""",
                headers = listOf("Set-Cookie" to "lang=zh"),
            )
        }
        val original = Account(
            id = "acc-keep",
            label = "吴同学",
            sessionId = "original-valid-sid",
            csrfToken = "original-valid-csrf",
        )
        val verified = rainApi.fetchMe(original)
        assertEquals("original-valid-sid", verified.refreshedAccount?.sessionId)
        assertEquals("original-valid-csrf", verified.refreshedAccount?.csrfToken)
    }

    @Test
    fun `11_协议驱动 phoneSendSms 与 phoneVerifyLogin 支持自定义路径与缺失回退`() = runTest {
        val edition = assertNotNull(profile.edition("www"))
        assertEquals("/pc/login/send_sms_login_code/", profile.endpoint("phoneSendSms").path)
        assertEquals("/pc/login/verify_pwd_login/", profile.endpoint("phoneVerifyLogin").path)

        val customEndpoints = profile.endpoints.toMutableMap().apply {
            put(
                "phoneSendSms",
                profile.endpoint("phoneSendSms").copy(path = "/custom/login/send_sms/"),
            )
            put(
                "phoneVerifyLogin",
                profile.endpoint("phoneVerifyLogin").copy(path = "/custom/login/verify_sms/"),
            )
        }
        val customProfile = profile.copy(endpoints = customEndpoints)
        val seenPaths = mutableListOf<String>()
        val customClient = makePhoneClient(customProfile) { request ->
            seenPaths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/custom/login/send_sms/" -> MockReply(200, """{"success":true}""")
                "/custom/login/verify_sms/" -> MockReply(
                    200,
                    """{"success":true}""",
                    headers = listOf("Set-Cookie" to "sessionid=custom-sid; Path=/"),
                )
                "/api/v3/user/basic-info" -> MockReply(200, """{"code":0,"data":{"id":"u-custom","name":"郑同学"}}""")
                else -> MockReply(404, """{"code":40400}""")
            }
        }
        customClient.sendSmsCode(edition, "13800138000", CaptchaToken(ticket = "t", randstr = "r"))
        val customAcc = customClient.loginWithSmsCode(edition, "13800138000", "123456")
        assertEquals("custom-sid", customAcc.sessionId)
        assertTrue(seenPaths.contains("/custom/login/send_sms/"))
        assertTrue(seenPaths.contains("/custom/login/verify_sms/"))

        // 缺失 phoneSendSms 的旧 profile 无缝回退默认端点
        val strippedProfile = profile.copy(endpoints = mapOf("me" to profile.endpoint("me")))
        var fallbackPath: String? = null
        val fallbackClient = makePhoneClient(strippedProfile) { request ->
            fallbackPath = request.url.encodedPath
            MockReply(200, """{"success":true}""")
        }
        fallbackClient.sendSmsCode(edition, "13800138000", CaptchaToken(ticket = "t", randstr = "r"))
        assertEquals("/pc/login/send_sms_login_code/", fallbackPath)
    }

    @Test
    fun `12_学堂在线精确与后缀域名拦截且伪造域名不误判及 xtbz 区分`() = runTest {
        val captcha = CaptchaToken(ticket = "t", randstr = "r")
        val seenHosts = mutableListOf<String>()
        val phoneClient = makePhoneClient { request ->
            seenHosts += request.url.host.lowercase()
            MockReply(200, """{"success":true}""")
        }

        listOf("xuetangx.com", "www.xuetangx.com", "www.xuetangx.com:443").forEach { blockedHost ->
            val blockedEdition = Edition(id = "xt", label = "学堂在线", host = blockedHost, scheme = "https")
            assertFailsWith<PhoneLoginException.UnsupportedEdition> {
                phoneClient.sendSmsCode(blockedEdition, "13800138000", captcha)
            }
        }
        assertTrue(seenHosts.isEmpty())

        listOf("fakexuetangx.com", "xuetangx.com.evil.example").forEach { spoofedHost ->
            val spoofedEdition = Edition(id = "custom", label = "Custom", host = spoofedHost, scheme = "https")
            phoneClient.sendSmsCode(spoofedEdition, "13800138000", captcha)
        }
        assertEquals(listOf("fakexuetangx.com", "xuetangx.com.evil.example"), seenHosts)

        val capturedXtbz = linkedMapOf<String, String>()
        val rainApi = makeRainApi { request ->
            capturedXtbz[request.url.host.lowercase()] = request.headers["xtbz"].orEmpty()
            MockReply(200, """{"code":0,"data":{"id":"u1","name":"测试"}}""")
        }
        listOf("xuetangx.com", "www.xuetangx.com", "fakexuetangx.com", "xuetangx.com.evil.example").forEach { host ->
            val acc = Account(id = "acc-$host", label = host, host = host, scheme = "https", sessionId = "sid-1")
            rainApi.fetchMe(acc)
        }
        assertEquals("xt", capturedXtbz["xuetangx.com"])
        assertEquals("xt", capturedXtbz["www.xuetangx.com"])
        assertEquals("ykt", capturedXtbz["fakexuetangx.com"])
        assertEquals("ykt", capturedXtbz["xuetangx.com.evil.example"])
    }
}
