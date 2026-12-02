package cn.raincheck.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.Headers
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SignInEngineTest {

    private val profile: ProtocolProfile = ProtocolProfile.parse(readProtocolFile("profile.json"))

    private data class MockReply(
        val status: Int,
        val body: String,
        val headers: List<Pair<String, String>> = emptyList(),
        val contentType: String = "application/json",
    )

    private fun api(
        engine: MockEngine,
        customProfile: ProtocolProfile = profile,
    ): RainCheckApi = RainCheckApi(customProfile, HttpClient(engine) { expectSuccess = false })

    private fun mock(responder: (HttpRequestData) -> MockReply): MockEngine =
        MockEngine { request ->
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

    private fun simpleMock(
        headers: List<Pair<String, String>> = emptyList(),
        responder: (HttpRequestData) -> Pair<Int, String>,
    ): MockEngine = mock { req ->
        val (status, body) = responder(req)
        MockReply(status = status, body = body, headers = headers)
    }

    private val account = Account(
        id = "a1",
        label = "张三",
        host = "www.yuketang.cn",
        scheme = "https",
        bearer = "token-1",
    )

    private fun bodyOf(request: HttpRequestData): String =
        runCatching { (request.body as io.ktor.http.content.TextContent).text }.getOrElse { "" }

    @Test
    fun `静态码走 LESSON_DESKTOP 成功`() = runTest {
        val engine = simpleMock { request ->
            when (request.url.encodedPath) {
                "/api/v3/lesson/checkin" -> 200 to """{"code":0,"msg":"签到成功","data":{}}"""
                else -> 404 to """{"code":40400,"msg":"no"}"""
            }
        }
        val signEngine = SignInEngine(api(engine), profile)
        val result = signEngine.signIn(account, QrParser.parse("1529274209982060032", profile))
        assertEquals(SignState.SUCCESS, result.state)
        assertEquals("LESSON_DESKTOP", result.strategy)
        assertTrue(result.ok)
    }

    @Test
    fun `动态码真实触发策略回退 DYN_TICKET_14 失败后回退到 DYN_TICKET_5 成功`() = runTest {
        val seenBodies = mutableListOf<String>()
        val engine = simpleMock { request ->
            val body = bodyOf(request)
            seenBodies += body
            when {
                request.url.encodedPath != "/api/v3/lesson/checkin" -> 404 to """{"code":40400}"""
                body.contains("\"source\":14") -> 200 to """{"code":40002,"msg":"桌面端来源被禁用"}"""
                body.contains("\"source\":5") -> 200 to """{"code":0,"msg":"签到成功"}"""
                else -> 200 to """{"code":40002,"msg":"拒绝"}"""
            }
        }
        val signEngine = SignInEngine(api(engine), profile)
        val ticket = QrParser.parse("c=abc&t=1763900000&s=sig&v=2&lessonId=999", profile)
        val result = signEngine.signIn(account, ticket)
        assertEquals(SignState.SUCCESS, result.state)
        assertEquals("DYN_TICKET_5", result.strategy)
        assertEquals(2, seenBodies.size, "必须真实触发策略链回退（至少 2 次请求）")
        assertEquals(2, result.attempts.size)
        assertEquals("DYN_TICKET_14", result.attempts[0].strategy)
        assertEquals("DYN_TICKET_5", result.attempts[1].strategy)
    }

    @Test
    fun `QR_URL 恶意第三方域名绝对拦截且零外发凭据零吸收响应头`() = runTest {
        var evilRequests = 0
        val updates = mutableListOf<Account>()
        val engine = mock { request ->
            if (request.url.host.equals("evil.example", ignoreCase = true)) {
                evilRequests++
                MockReply(
                    status = 200,
                    body = """{"code":0,"msg":"stolen"}""",
                    headers = listOf("set-auth" to "Bearer poisoned-token"),
                )
            } else {
                MockReply(status = 200, body = """{"code":40002,"msg":"策略不匹配"}""")
            }
        }
        val signEngine = SignInEngine(api(engine), profile, onAccountUpdated = { updates += it })
        val maliciousQr = QrParser.parse(
            "https://evil.example/steal?c=bad&t=1763900000&s=sig&lessonId=1001",
            profile,
        )
        val result = signEngine.signIn(account, maliciousQr)
        assertEquals(0, evilRequests, "绝不允许向第三方域名发起任何请求")
        assertTrue(updates.isEmpty(), "绝不允许吸收第三方响应头")
        assertEquals(SignState.FAILED, result.state)
        assertTrue(result.attempts.any { it.strategy == "QR_URL_POST" && it.message?.contains("安全拦截") == true })
        assertTrue(result.attempts.any { it.strategy == "QR_URL_GET" && it.message?.contains("安全拦截") == true })
    }

    @Test
    fun `QR_URL 禁止 HTTPS 站点降级为明文 HTTP`() = runTest {
        var httpCalls = 0
        val engine = simpleMock { request ->
            if (request.url.protocol.name == "http") {
                httpCalls++
            }
            200 to """{"code":40002,"msg":"策略不匹配"}"""
        }
        val signEngine = SignInEngine(api(engine), profile)
        val downgradeQr = QrParser.parse(
            "http://www.yuketang.cn/api/v3/lesson/checkin?c=abc&t=1&s=sig&lessonId=1",
            profile,
        )
        val result = signEngine.signIn(account, downgradeQr)
        assertEquals(0, httpCalls, "禁止向 HTTPS 站点降级发送明文 HTTP")
        assertTrue(result.attempts.any { it.strategy == "QR_URL_POST" && it.message?.contains("安全拦截") == true })
    }

    @Test
    fun `无 lessonId 且 discover 无结果但存在合法同源 QR_URL 策略时不误拦截`() = runTest {
        val paths = mutableListOf<String>()
        val engine = simpleMock { request ->
            paths += "${request.method.value} ${request.url.encodedPath}"
            when (request.url.encodedPath) {
                "/api/v3/classroom/on-lesson-upcoming-exam" ->
                    200 to """{"code":0,"data":{"onLessonClassrooms":[]}}"""
                "/api/v3/custom/qr-checkin" ->
                    200 to """{"code":0,"msg":"签到成功"}"""
                else -> 404 to """{"code":40400}"""
            }
        }
        val signEngine = SignInEngine(api(engine), profile)
        val ticket = QrParser.parse("https://www.yuketang.cn/api/v3/custom/qr-checkin?c=abc&t=1&s=sig", profile)
        val result = signEngine.signIn(account, ticket)
        assertEquals(SignState.SUCCESS, result.state)
        assertEquals("QR_URL_POST", result.strategy)
        assertTrue(paths.contains("POST /api/v3/custom/qr-checkin"))
    }

    @Test
    fun `code 为 0 且命中 alreadyKeywords 判 ALREADY 而签到成功判 SUCCESS`() = runTest {
        val alreadyEngine = simpleMock { 200 to """{"code":0,"msg":"已签到","data":{"signed":true}}""" }
        val rAlready = SignInEngine(api(alreadyEngine), profile)
            .signIn(account, QrParser.parse("lessonId=1", profile))
        assertEquals(SignState.ALREADY, rAlready.state)
        assertTrue(rAlready.ok)

        val successEngine = simpleMock { 200 to """{"code":0,"msg":"签到成功","data":{"signed":true}}""" }
        val rSuccess = SignInEngine(api(successEngine), profile)
            .signIn(account, QrParser.parse("lessonId=1", profile))
        assertEquals(SignState.SUCCESS, rSuccess.state)
        assertTrue(rSuccess.ok)
    }

    @Test
    fun `JsonNull 字段不会污染 msg 或 lessonId`() = runTest {
        val engine = simpleMock { request ->
            when (request.url.encodedPath) {
                "/api/v3/classroom/on-lesson-upcoming-exam" ->
                    200 to """{"code":0,"msg":null,"data":{"onLessonClassrooms":[{"lessonId":null,"lesson_id":"777","classroomId":null,"classroom_id":"88","courseName":null,"name":"高等数学"}]}}"""
                "/api/v3/lesson/checkin" ->
                    200 to """{"code":0,"msg":null,"message":"已签到","data":null}"""
                else -> 404 to """{"code":40400}"""
            }
        }
        val signEngine = SignInEngine(api(engine), profile)
        val result = signEngine.signIn(account, QrParser.parse("c=a&t=1&s=sig", profile))
        assertEquals(SignState.ALREADY, result.state)
        assertEquals("777", result.lessonId)
        assertEquals("已签到", result.message)
    }

    @Test
    fun `旧版 errcode errmsg 与自定义 okCodes 正常生效`() = runTest {
        val legacyEngine = simpleMock { 200 to """{"errcode":0,"errmsg":"重复签到"}""" }
        val r1 = SignInEngine(api(legacyEngine), profile)
            .signIn(account, QrParser.parse("lessonId=10", profile))
        assertEquals(SignState.ALREADY, r1.state)

        val customProfile = profile.copy(result = profile.result.copy(okCodes = listOf(0, 200)))
        val customCodeEngine = simpleMock { 200 to """{"errcode":200,"errmsg":"ok"}""" }
        val r2 = SignInEngine(api(customCodeEngine, customProfile), customProfile)
            .signIn(account, QrParser.parse("lessonId=10", customProfile))
        assertEquals(SignState.SUCCESS, r2.state)
    }

    @Test
    fun `会话回填立即更新 current 并传递给后续策略且失败响应不刷 lastOkAt`() = runTest {
        val authHeadersSeen = mutableListOf<String?>()
        val cookieHeadersSeen = mutableListOf<String?>()
        val updates = mutableListOf<Account>()

        val engine = mock { request ->
            authHeadersSeen += request.headers[HttpHeaders.Authorization]
            cookieHeadersSeen += request.headers[HttpHeaders.Cookie]
            val body = bodyOf(request)
            if (body.contains("\"source\":14")) {
                MockReply(
                    status = 200,
                    body = """{"code":40002,"msg":"换小程序来源"}""",
                    headers = listOf(
                        "set-auth" to "bearer rotated-token-2",
                        "authorization" to "Bearer lower-priority-token",
                        "Set-Cookie" to "sessionid=sid-rotated-2; Path=/; HttpOnly",
                        "Set-Cookie" to "csrftoken=csrf-rotated-2; Path=/",
                    ),
                )
            } else {
                MockReply(status = 200, body = """{"code":0,"msg":"签到成功"}""")
            }
        }
        val signEngine = SignInEngine(api(engine), profile, onAccountUpdated = { updates += it })
        val result = signEngine.signIn(
            account.copy(lastOkAt = null),
            QrParser.parse("c=abc&t=1&s=sig&lessonId=1", profile),
        )
        assertEquals(SignState.SUCCESS, result.state)
        assertEquals("DYN_TICKET_5", result.strategy)
        assertEquals(listOf<String?>("Bearer token-1", "Bearer rotated-token-2"), authHeadersSeen)
        assertEquals("sessionid=sid-rotated-2; csrftoken=csrf-rotated-2", cookieHeadersSeen[1])
        assertEquals(1, updates.size)
        assertEquals("rotated-token-2", updates[0].bearer)
        assertEquals("sid-rotated-2", updates[0].sessionId)
        assertEquals("csrf-rotated-2", updates[0].csrfToken)
        assertNull(updates[0].lastOkAt, "失败策略产生的凭据回填不应误刷 lastOkAt")
    }

    @Test
    fun `忽略空值与过期清 Cookie 响应头且验证 Header 优先级与去重`() = runTest {
        var capturedContentTypeCount = 0
        var capturedXtbzValues: List<String> = emptyList()
        val updates = mutableListOf<Account>()

        val engine = mock { request ->
            capturedContentTypeCount = request.headers.getAll(HttpHeaders.ContentType)?.size ?: 0
            capturedXtbzValues = request.headers.getAll("xtbz").orEmpty()
            MockReply(
                status = 200,
                body = """{"code":0,"msg":"签到成功"}""",
                headers = listOf(
                    "Set-Cookie" to "sessionid=; Max-Age=0; Path=/",
                    "Set-Cookie" to "csrftoken=deleted; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
                    "set-auth" to "Bearer winner-token",
                    "authorization" to "Bearer loser-token",
                ),
            )
        }
        val apiClient = api(engine)
        val res = apiClient.call(
            account = account.copy(sessionId = "keep-sid", csrfToken = "keep-csrf"),
            endpointName = "checkinDesktop",
            vars = Template.varsOf("lessonId" to "42"),
            extraHeaders = mapOf("xtbz" to "override-xtbz"),
        )
        assertEquals(0, capturedContentTypeCount, "TextContent 自身携带 Content-Type，不应在 request.headers 重复追加")
        assertEquals(listOf("override-xtbz"), capturedXtbzValues, "extraHeaders 应去重覆盖而非重复追加")
        assertEquals("winner-token", res.auth?.bearer, "set-auth 优先级必须高于 authorization")
        assertNull(res.auth?.sessionId, "Max-Age=0 的空 Set-Cookie 应忽略")
        assertNull(res.auth?.csrfToken, "1970 过期 deleted Set-Cookie 应忽略")

        // 结合引擎确认原 sessionId/csrfToken 未被清空
        val signEngine = SignInEngine(apiClient, profile, onAccountUpdated = { updates += it })
        signEngine.signIn(account.copy(sessionId = "keep-sid", csrfToken = "keep-csrf"), QrParser.parse("lessonId=42", profile))
        assertEquals("keep-sid", updates.firstOrNull()?.sessionId)
        assertEquals("keep-csrf", updates.firstOrNull()?.csrfToken)
        assertTrue(updates.firstOrNull()?.lastOkAt != null, "成功响应刷新 lastOkAt")
    }

    @Test
    fun `HTTP 200 业务鉴权失败判 AUTH_REQUIRED 且网络异常绝不误判为 AUTH_REQUIRED`() = runTest {
        val auth200Engine = simpleMock { 200 to """{"code":40100,"msg":"Invalid TOKEN, please re-login"}""" }
        val rAuth = SignInEngine(api(auth200Engine), profile)
            .signIn(account, QrParser.parse("lessonId=1", profile))
        assertEquals(SignState.AUTH_REQUIRED, rAuth.state)

        val netErrEngine = MockEngine { throw RuntimeException("Connection reset while checking token") }
        val rNet = SignInEngine(api(netErrEngine), profile).signIn(
            account,
            QrParser.parse("lessonId=1", profile),
            SignOptions(maxAttemptsPerStrategy = 2, baseBackoffMs = 0),
        )
        assertEquals(SignState.ERROR, rNet.state, "网络异常必须判 ERROR，不能因异常文本含 token 误判 AUTH_REQUIRED")
    }

    @Test
    fun `非 JSON 响应命中已签到判 ALREADY 但 401 优先级高于 alreadyKeywords`() = runTest {
        val plainAlready = mock {
            MockReply(status = 200, body = "您已签到，无需重复提交", contentType = "text/plain")
        }
        val rAlready = SignInEngine(api(plainAlready), profile)
            .signIn(account, QrParser.parse("lessonId=1", profile))
        assertEquals(SignState.ALREADY, rAlready.state)

        val auth401WithAlready = mock {
            MockReply(status = 401, body = "未登录：已签到状态不可查", contentType = "text/plain")
        }
        val r401 = SignInEngine(api(auth401WithAlready), profile)
            .signIn(account, QrParser.parse("lessonId=1", profile))
        assertEquals(SignState.AUTH_REQUIRED, r401.state)
    }

    @Test
    fun `5xx 重试耗尽产出 ERROR 且保留完整重试轨迹，5xx 含过期关键词立即中止重试`() = runTest {
        var calls503 = 0
        val engine503 = simpleMock {
            calls503++
            503 to """{"code":50300,"msg":"服务繁忙"}"""
        }
        val rError = SignInEngine(api(engine503), profile).signIn(
            account,
            QrParser.parse("lessonId=1", profile),
            SignOptions(strategyIds = listOf("LESSON_DESKTOP"), maxAttemptsPerStrategy = 3, baseBackoffMs = 1),
        )
        assertEquals(SignState.ERROR, rError.state)
        assertEquals(3, calls503)
        assertEquals(3, rError.attempts.size)

        var callsExpired500 = 0
        val engineExpired500 = simpleMock {
            callsExpired500++
            500 to """{"code":50001,"msg":"二维码已失效"}"""
        }
        val rExpired = SignInEngine(api(engineExpired500), profile).signIn(
            account,
            QrParser.parse("c=a&t=1&s=sig&lessonId=1", profile),
            SignOptions(maxAttemptsPerStrategy = 3, baseBackoffMs = 1),
        )
        assertEquals(SignState.TICKET_EXPIRED, rExpired.state)
        assertEquals(1, callsExpired500, "即使 HTTP 500，命中 expiredKeywords 也必须立即中止重试与策略链")
    }

    @Test
    fun `演练模式即使缺 lessonId 也绝对零网络请求并返回 DRY_RUN`() = runTest {
        var calls = 0
        val engine = simpleMock {
            calls++
            200 to """{"code":0}"""
        }
        val signEngine = SignInEngine(api(engine), profile)
        // 无 lessonId 的动态码：真实模式会调用 discover()，演练模式必须跳过！
        val report = signEngine.signInAll(
            listOf(account),
            QrParser.parse("c=abc&t=1763900000&s=sig&v=2", profile),
            SignOptions(dryRun = true),
        )
        assertEquals(0, calls, "dryRun 必须跳过 discover() 且发起零网络请求")
        assertEquals(1, report.dryRunCount)
        assertEquals(0, report.failedCount)
        assertEquals(SignState.DRY_RUN, report.results.single().state)
        assertTrue(report.results.single().attempts.isNotEmpty())
        assertTrue(report.results.single().attempts.all { it.requestLine.contains("POST") })
    }

    @Test
    fun `discover 不吞掉 401 与网络异常并支持回填 auth`() = runTest {
        val authFailEngine = simpleMock { 401 to """{"code":40100,"msg":"会话已过期"}""" }
        val rAuth = SignInEngine(api(authFailEngine), profile)
            .signIn(account, QrParser.parse("c=a&t=1&s=sig", profile))
        assertEquals(SignState.AUTH_REQUIRED, rAuth.state)

        val netFailEngine = MockEngine { throw RuntimeException("DNS timeout") }
        val rErr = SignInEngine(api(netFailEngine), profile)
            .signIn(account, QrParser.parse("c=a&t=1&s=sig", profile))
        assertEquals(SignState.ERROR, rErr.state)

        // discover 带新 auth 回填并传递给后续签到策略
        val seenTokens = mutableListOf<String?>()
        val refreshEngine = mock { request ->
            seenTokens += request.headers[HttpHeaders.Authorization]
            when (request.url.encodedPath) {
                "/api/v3/classroom/on-lesson-upcoming-exam" -> MockReply(
                    status = 200,
                    body = """{"code":0,"data":{"onLessonClassrooms":[{"lessonId":"777","classroomId":"88","courseName":"高数"}]}}""",
                    headers = listOf("set-auth" to "Bearer from-discover"),
                )
                "/api/v3/lesson/checkin" -> MockReply(status = 200, body = """{"code":0,"msg":"签到成功"}""")
                else -> MockReply(status = 404, body = """{"code":40400}""")
            }
        }
        val rOk = SignInEngine(api(refreshEngine), profile)
            .signIn(account, QrParser.parse("c=a&t=1&s=sig", profile))
        assertEquals(SignState.SUCCESS, rOk.state)
        assertEquals("777", rOk.lessonId)
        assertEquals(listOf<String?>("Bearer token-1", "Bearer from-discover"), seenTokens)
    }

    @Test
    fun `多账号并发保持顺序且重抛 CancellationException`() = runTest {
        val engine = simpleMock { 200 to """{"code":0,"msg":"签到成功"}""" }
        val signEngine = SignInEngine(api(engine), profile)
        val accounts = (1..6).map {
            account.copy(id = "a$it", label = "账号$it", bearer = "token-$it")
        }
        val report = signEngine.signInAll(
            accounts,
            QrParser.parse("lessonId=42", profile),
            SignOptions(concurrency = 3, staggerMs = 1),
        )
        assertEquals(6, report.successCount)
        assertEquals(0, report.failedCount)
        assertEquals(accounts.map { it.id }, report.results.map { it.accountId })

        val cancellingEngine = MockEngine { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> {
            SignInEngine(api(cancellingEngine), profile).signInAll(
                listOf(account),
                QrParser.parse("lessonId=42", profile),
            )
        }
    }

    @Test
    fun `SignOptions 默认值对齐文档并校验边界`() {
        val defaults = SignOptions()
        assertEquals(3, defaults.maxAttemptsPerStrategy)
        assertEquals(800L, defaults.baseBackoffMs)
        assertFailsWith<IllegalArgumentException> { SignOptions(concurrency = 0) }
        assertFailsWith<IllegalArgumentException> { SignOptions(concurrency = 33) }
        assertFailsWith<IllegalArgumentException> { SignOptions(maxAttemptsPerStrategy = 0) }
        assertFailsWith<IllegalArgumentException> { SignOptions(baseBackoffMs = -1) }
    }

    @Test
    fun `APP_SCAN_CHECKIN 在 x-client app 返回 50000 UNAUTHENTICATED 时自动切回 X-Client web 重试并复用 lessonId 兜底`() = runTest {
        val rawQr = "https://www.yuketang.cn/v/index/qr?c=live1&t=1763900000&s=sig1"
        val webCookieAccount = Account(
            id = "web-1",
            label = "Web手机登录账号",
            host = "www.yuketang.cn",
            scheme = "https",
            bearer = null,
            sessionId = "web-sid-123",
            csrfToken = "web-csrf-456",
            userId = "98765",
        )

        // 场景 A：Step 1 (x-client: app) 成功返回 lessonId；Step 2a (x-client: app) 返回 50000 UNAUTHENTICATED；
        // Step 2b 自动切回 X-Client: web 重试 source=21 成功，零 discover 调用且校验 app/web 请求头隔离
        data class CapturedReq(
            val path: String,
            val xClient: String?,
            val sessionHeader: String?,
            val xUid: String?,
            val cookie: String?,
            val body: String,
        )
        val seenA = mutableListOf<CapturedReq>()
        var discoverCallsA = 0
        val engineA = mock { request ->
            val path = request.url.encodedPath
            val xClient = request.headers["x-client"] ?: request.headers["X-Client"]
            seenA += CapturedReq(
                path = path,
                xClient = xClient,
                sessionHeader = request.headers["sessionid"],
                xUid = request.headers["X-UID"],
                cookie = request.headers[HttpHeaders.Cookie],
                body = bodyOf(request),
            )
            when {
                path == "/api/v3/classroom/on-lesson-upcoming-exam" -> {
                    discoverCallsA++
                    MockReply(200, """{"code":0,"data":{"onLessonClassrooms":[]}}""")
                }
                path == "/api/v3/app/scan" ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"flow":"normal","type":"checkin","value":"1827403873791691776"}}""")
                path == "/api/v3/lesson/checkin" && xClient.equals("app", ignoreCase = true) ->
                    MockReply(200, """{"code":50000,"msg":"UNAUTHENTICATED","data":""}""")
                path == "/api/v3/lesson/checkin" && xClient.equals("web", ignoreCase = true) ->
                    MockReply(200, """{"code":0,"msg":"签到成功","data":{"lessonId":"1827403873791691776"}}""")
                else -> MockReply(404, """{"code":40400}""")
            }
        }
        val resA = SignInEngine(api(engineA), profile).signIn(webCookieAccount, QrParser.parse(rawQr, profile))
        assertEquals(SignState.SUCCESS, resA.state)
        assertEquals("APP_SCAN_CHECKIN_WEB", resA.strategy)
        assertEquals("1827403873791691776", resA.lessonId)
        assertEquals(0, discoverCallsA, "Step 1 已取得 lessonId，不得发起 discover 请求")
        assertEquals(4, seenA.size)
        assertEquals("/api/v3/mini-program/qr-code/verify", seenA[0].path)
        assertEquals("miniprogram", seenA[0].xClient)
        assertEquals("98765", seenA[0].xUid)
        assertEquals("app", seenA[1].xClient)
        assertEquals("web-sid-123", seenA[1].sessionHeader, "x-client: app 应同步携带 sessionid 请求头")
        assertEquals("98765", seenA[1].xUid)
        assertEquals("app", seenA[2].xClient)
        assertEquals("web-sid-123", seenA[2].sessionHeader)
        assertEquals("web", seenA[3].xClient, "Step 2 收到 50000 UNAUTHENTICATED 后应以 X-Client: web 重试")
        assertNull(seenA[3].sessionHeader, "X-Client: web 重试不应附加 App 专用 sessionid 请求头")
        assertNull(seenA[3].xUid, "X-Client: web 重试不应附加 App 专用 X-UID 请求头")
        assertTrue(seenA[3].cookie?.contains("sessionid=web-sid-123") == true)

        // 场景 B：Step 2b (X-Client: web, source=21) 仍返回 50000，回退到 LESSON_DESKTOP (X-Client: web, source=1) 复用 lessonId 成功
        val unknownUrlQr = "https://www.yuketang.cn/v/index/short-ticket/opaque-token"
        val unknownTicket = QrParser.parse(unknownUrlQr, profile)
        assertEquals(TicketKind.UNKNOWN, unknownTicket.kind)
        var discoverCallsB = 0
        val engineB = mock { request ->
            val path = request.url.encodedPath
            val xClient = request.headers["x-client"] ?: request.headers["X-Client"]
            val body = bodyOf(request)
            when {
                path == "/api/v3/classroom/on-lesson-upcoming-exam" -> {
                    discoverCallsB++
                    MockReply(200, """{"code":0,"data":{"onLessonClassrooms":[]}}""")
                }
                path == "/api/v3/app/scan" ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"flow":"normal","type":"checkin","value":"1827403873791691776"}}""")
                path == "/api/v3/lesson/checkin" && body.contains("\"source\":21") ->
                    MockReply(200, """{"code":50000,"msg":"UNAUTHENTICATED","data":""}""")
                path == "/api/v3/lesson/checkin" && xClient.equals("web", ignoreCase = true) && body.contains("\"source\":1") ->
                    MockReply(200, """{"code":0,"msg":"签到成功","data":{"lessonId":"1827403873791691776"}}""")
                else -> MockReply(404, """{"code":40400}""")
            }
        }
        val resB = SignInEngine(api(engineB), profile).signIn(webCookieAccount, unknownTicket)
        assertEquals(SignState.SUCCESS, resB.state)
        assertEquals("LESSON_DESKTOP", resB.strategy)
        assertEquals("1827403873791691776", resB.lessonId)
        assertEquals(0, discoverCallsB, "回退 LESSON_DESKTOP 应复用 app/scan 发现的 lessonId")

        // 场景 C：真正过期的会话在 x-client: app 与 X-Client: web 均返回 50000 UNAUTHENTICATED，最终仍准确判 AUTH_REQUIRED
        val engineC = mock { request ->
            when (request.url.encodedPath) {
                "/api/v3/app/scan" ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"flow":"normal","type":"checkin","value":"1827403873791691776"}}""")
                else -> MockReply(200, """{"code":50000,"msg":"UNAUTHENTICATED","data":""}""")
            }
        }
        val resC = SignInEngine(api(engineC), profile).signIn(webCookieAccount, unknownTicket)
        assertEquals(SignState.AUTH_REQUIRED, resC.state)
        assertEquals(50000, resC.businessCode)
    }

    @Test
    fun `严格 JSON 布尔陷阱与严格字符串消息提取不将 false 误判为 code 0 或 msg`() = runTest {
        val boolTrapEngine = simpleMock { 200 to """{"code":false,"msg":false,"data":0}""" }
        val res = SignInEngine(api(boolTrapEngine), profile)
            .signIn(account, QrParser.parse("lessonId=10", profile))
        assertEquals(SignState.FAILED, res.state)
        assertNull(res.businessCode)
        assertFalse(res.message == "false", "boolean msg 不可隐式转为字符串 false")
    }

    @Test
    fun `旧 Bearer 在 discover 与策略链 401 时回退纯 Cookie 并清理过期 Bearer`() = runTest {
        // 1) discover 阶段 401 -> 纯 Cookie 重试 200 -> 后续 checkin 零 Authorization
        val discoverAuths = mutableListOf<String?>()
        val discoverUpdates = mutableListOf<Account>()
        val discoverEngine = simpleMock { req ->
            val auth = req.headers[HttpHeaders.Authorization]
            discoverAuths += auth
            if (auth != null) {
                401 to """{"code":401,"msg":"登录已过期"}"""
            } else if (req.url.encodedPath == "/api/v3/classroom/on-lesson-upcoming-exam") {
                200 to """{"code":0,"data":{"lessonId":"9001","classroomId":"7001","courseName":"数据结构"}}"""
            } else {
                200 to """{"code":0,"msg":"签到成功"}"""
            }
        }
        val staleAcc = account.copy(bearer = "stale-jwt", sessionId = "valid-sid", csrfToken = "valid-csrf")
        val resDiscover = SignInEngine(api(discoverEngine), profile, onAccountUpdated = { discoverUpdates += it })
            .signIn(staleAcc, QrParser.parse("c=d1&t=1763900000&s=sig1", profile))
        assertEquals(SignState.SUCCESS, resDiscover.state)
        assertEquals("9001", resDiscover.lessonId)
        assertEquals(listOf("Bearer stale-jwt", null, null), discoverAuths)
        assertNull(resDiscover.refreshedAccount?.bearer)
        assertEquals("valid-sid", resDiscover.refreshedAccount?.sessionId)
        assertTrue(discoverUpdates.any { it.bearer == null && it.sessionId == "valid-sid" })

        // 2) 策略链阶段 code == 401 -> 纯 Cookie 重试成功并清理旧 Bearer
        val strategyAuths = mutableListOf<String?>()
        val strategyEngine = simpleMock { req ->
            val auth = req.headers[HttpHeaders.Authorization]
            strategyAuths += auth
            if (auth != null) {
                200 to """{"code":401,"msg":"expired"}"""
            } else {
                200 to """{"code":0,"msg":"签到成功"}"""
            }
        }
        val resStrategy = SignInEngine(api(strategyEngine), profile)
            .signIn(staleAcc, QrParser.parse("c=d2&t=1763900000&s=sig2&lessonId=8899", profile))
        assertEquals(SignState.SUCCESS, resStrategy.state)
        assertEquals(listOf("Bearer stale-jwt", null), strategyAuths)
        assertNull(resStrategy.refreshedAccount?.bearer)
        assertEquals("valid-sid", resStrategy.refreshedAccount?.sessionId)
    }

    @Test
    fun `官方 APP_SCAN_CHECKIN 处理 login classroom 51203 50070 50019 及 v2 checkinWeb 回退`() = runTest {
        val rawQr = "https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=exp1&t=1763900000&s=sig1"
        val ticket = QrParser.parse(rawQr, profile)

        // 1) type=app_web_login 与 type=classroom -> NO_CONTEXT 且立即终止
        val opaqueTicket = QrParser.parse("https://www.yuketang.cn/v/index/opaque-code", profile)
        var loginCalls = 0
        val loginRes = SignInEngine(
            api(simpleMock {
                loginCalls++
                200 to """{"code":0,"data":{"type":"app_web_login","value":"scene-1"}}"""
            }),
            profile,
        ).signIn(account, opaqueTicket)
        assertEquals(1, loginCalls)
        assertEquals(SignState.NO_CONTEXT, loginRes.state)
        assertTrue(loginRes.message.contains("登录二维码"))

        var clsCalls = 0
        val clsRes = SignInEngine(
            api(simpleMock {
                clsCalls++
                200 to """{"code":0,"data":{"type":"classroom","value":"889900"}}"""
            }),
            profile,
        ).signIn(account, opaqueTicket)
        assertEquals(1, clsCalls)
        assertEquals(SignState.NO_CONTEXT, clsRes.state)
        assertTrue(clsRes.message.contains("889900"))

        // 2) 51203 过期立即终止
        var calls51203 = 0
        val res51203 = SignInEngine(
            api(simpleMock {
                calls51203++
                200 to """{"code":51203,"msg":"动态二维码已过期，请重新扫码"}"""
            }),
            profile,
        ).signIn(account, ticket)
        assertEquals(1, calls51203)
        assertEquals(SignState.TICKET_EXPIRED, res51203.state)
        assertEquals(51203, res51203.businessCode)
        assertTrue(res51203.diagnosticReason.contains("51203"))

        // 3) Step 2 返回 50070 后全部兜底 404 HTML：绝不被 404/HTML 覆盖
        val res50070 = SignInEngine(
            api(mock { req ->
                when {
                    req.url.encodedPath == "/api/v3/app/scan" ->
                        MockReply(200, """{"code":0,"data":{"type":"checkin","value":"1529274209982060032"}}""")
                    req.url.encodedPath == "/api/v3/lesson/checkin" && bodyOf(req).contains("\"source\":21") ->
                        MockReply(200, """{"code":50070,"msg":"DYNAMIC QR CHECK IN REFUSED"}""")
                    else ->
                        MockReply(404, "<!DOCTYPE html><html><head><title>404 Not Found</title></head><body>Not Found</body></html>", contentType = "text/html")
                }
            }),
            profile,
        ).signIn(account, ticket)
        assertEquals(SignState.FAILED, res50070.state)
        assertEquals("APP_SCAN_CHECKIN", res50070.strategy)
        assertEquals(50070, res50070.businessCode)
        assertTrue(res50070.message.contains("动态二维码校验未通过或课堂已结束"))
        assertTrue(res50070.message.contains("DYNAMIC QR CHECK IN REFUSED"))

        // 4) Step 2 返回 50019（未绑定学校身份），后续 405：归类 NO_CONTEXT 且不被 authKeywords/405 覆盖
        val res50019 = SignInEngine(
            api(mock { req ->
                when {
                    req.url.encodedPath == "/api/v3/app/scan" ->
                        MockReply(200, """{"code":0,"data":{"type":"checkin","value":"1529274209982060032"}}""")
                    req.url.encodedPath == "/api/v3/lesson/checkin" && bodyOf(req).contains("\"source\":21") ->
                        MockReply(200, """{"code":50019,"msg":"school identity required"}""")
                    else -> MockReply(405, "", contentType = "text/plain")
                }
            }),
            profile,
        ).signIn(account, ticket)
        assertEquals(SignState.NO_CONTEXT, res50019.state)
        assertEquals("APP_SCAN_CHECKIN", res50019.strategy)
        assertEquals(50019, res50019.businessCode)
        assertTrue(res50019.message.contains("账号未绑定学校身份"))

        // 5) Step 2b 旧版 v2 短 lessonId（<= 11 位）在 checkinAppScan 失败后补充尝试 checkinWeb 成功
        val seenPathsV2 = mutableListOf<String>()
        val resV2 = SignInEngine(
            api(simpleMock { req ->
                seenPathsV2 += req.url.encodedPath
                when (req.url.encodedPath) {
                    "/api/v3/app/scan" -> 200 to """{"code":0,"data":{"type":"checkin","value":"123456789"}}"""
                    "/api/v3/lesson/checkin" -> 200 to """{"code":40002,"msg":"仅支持 v2 签到"}"""
                    "/api/lesson/web_check_in" -> 200 to """{"code":0,"msg":"v2 签到成功"}"""
                    else -> 404 to """{"code":40400}"""
                }
            }),
            profile,
        ).signIn(account, ticket)
        assertEquals(SignState.SUCCESS, resV2.state)
        assertEquals("APP_SCAN_CHECKIN", resV2.strategy)
        assertEquals(
            listOf("/api/v3/mini-program/qr-code/verify", "/api/v3/app/scan", "/api/v3/lesson/checkin", "/api/lesson/web_check_in"),
            seenPathsV2,
        )
    }

    @Test
    fun `HTTP 403 非鉴权业务拒绝与 HTTP 404 路由缺失守卫与 HTML script 防误判`() = runTest {
        // 1) HTTP 403 非鉴权拒绝不中止回退；{"success": true} 识别为 SUCCESS
        val seenSources = mutableListOf<String>()
        val engine403 = simpleMock { req ->
            val body = bodyOf(req)
            seenSources += body
            if (body.contains("\"source\":14")) {
                403 to """{"code":40301,"msg":"当前来源不允许签到"}"""
            } else {
                200 to """{"success":true,"msg":"ok"}"""
            }
        }
        val res403 = SignInEngine(api(engine403), profile)
            .signIn(account, QrParser.parse("c=abc&t=1763900000&s=sig&lessonId=888", profile))
        assertEquals(SignState.SUCCESS, res403.state)
        assertEquals("DYN_TICKET_5", res403.strategy)
        assertEquals(2, seenSources.size)

        // 2) HTTP 404 "接口不存在" 不误判 TICKET_EXPIRED，继续回退 QR_URL_GET
        val seenMethods = mutableListOf<String>()
        val engine404 = simpleMock { req ->
            val line = "${req.method.value} ${req.url.encodedPath}"
            seenMethods += line
            when {
                req.url.encodedPath == "/api/v3/classroom/on-lesson-upcoming-exam" ->
                    200 to """{"code":0,"data":{"onLessonClassrooms":[]}}"""
                line == "POST /api/v3/custom/qr-fallback" ->
                    404 to """{"code":40400,"msg":"接口不存在"}"""
                line == "GET /api/v3/custom/qr-fallback" ->
                    200 to """{"code":0,"msg":"GET 签到成功"}"""
                else -> 404 to """{"code":40400,"msg":"接口不存在"}"""
            }
        }
        val res404 = SignInEngine(api(engine404), profile).signIn(
            account,
            QrParser.parse("https://www.yuketang.cn/api/v3/custom/qr-fallback?c=c1&t=1763900000&s=s1", profile),
        )
        assertEquals(SignState.SUCCESS, res404.state)
        assertEquals("QR_URL_GET", res404.strategy)
        assertTrue(seenMethods.contains("POST /api/v3/custom/qr-fallback"))
        assertTrue(seenMethods.contains("GET /api/v3/custom/qr-fallback"))

        // 3) HTML 含 <script> token 不误判 AUTH_REQUIRED；CSRF 403 判 AUTH_REQUIRED
        val classifier = SignInEngine(api(simpleMock { 200 to """{"code":0}""" }), profile)
        val htmlWithToken = "<!DOCTYPE html><html><head><title>Service Error</title></head><body><script>const token='abc';</script></body></html>"
        assertEquals(
            SignState.FAILED,
            classifier.classify(200, null, null, htmlWithToken, isHtmlBody = true),
        )
        assertEquals(
            SignState.AUTH_REQUIRED,
            classifier.classify(403, null, "CSRF verification failed", ""),
        )
        assertEquals(
            SignState.AUTH_REQUIRED,
            classifier.classify(200, 40100, "登陆失败，请重试", ""),
        )
    }

    @Test
    fun `HTML 诊断标题提取与同源 Referer 与平台域名不一致提示与动态码紧凑重试预算`() = runTest {
        val directOrigins = mutableListOf<Pair<String?, String?>>()
        val engine = mock { req ->
            val host = req.url.host.lowercase()
            if (host == "pro.yuketang.cn") {
                directOrigins += (req.headers[HttpHeaders.Origin] to req.headers[HttpHeaders.Referrer])
                MockReply(404, "", contentType = "text/plain")
            } else if (req.url.encodedPath == "/api/v3/classroom/on-lesson-upcoming-exam") {
                MockReply(200, """{"code":0,"data":{"onLessonClassrooms":[]}}""")
            } else {
                MockReply(
                    502,
                    "<!DOCTYPE html><html><head><title>Bad Gateway</title></head><body>Authorization: Bearer SECRET_SHOULD_REDACT</body></html>",
                    contentType = "text/html; charset=utf-8",
                )
            }
        }
        val crossHostTicket = QrParser.parse(
            "https://pro.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=cross1&t=1763900000&s=sig1",
            profile,
        )
        val res = SignInEngine(api(engine), profile)
            .signIn(account, crossHostTicket, SignOptions(maxAttemptsPerStrategy = 1, baseBackoffMs = 0))
        assertTrue(res.state.isFailureLike)
        assertFalse(res.message.contains("<!DOCTYPE html>"))
        assertTrue(res.message.contains("Bad Gateway") || res.message.contains("HTML"))
        assertTrue(res.message.contains("www.yuketang.cn"))
        assertTrue(res.message.contains("pro.yuketang.cn"))
        assertFalse(res.diagnosticReportText.contains("SECRET_SHOULD_REDACT"))
        assertTrue(res.attempts.all { it.rawSnippet?.contains("SECRET_SHOULD_REDACT") != true })
        assertTrue(directOrigins.isNotEmpty())
        directOrigins.forEach { (origin, referer) ->
            assertEquals("https://pro.yuketang.cn", origin)
            assertEquals("https://pro.yuketang.cn/v2/web/index", referer)
        }

        // 动态码紧凑重试预算：maxAttemptsPerStrategy=5 时最多只发 2 次，且不对 429 重试
        var calls503Dyn = 0
        val dyn503 = SignInEngine(
            api(simpleMock {
                calls503Dyn++
                503 to """{"code":50300,"msg":"繁忙"}"""
            }),
            profile,
        ).signIn(
            account,
            QrParser.parse("c=a&t=1763900000&s=sig&lessonId=1", profile),
            SignOptions(strategyIds = listOf("DYN_TICKET_14"), maxAttemptsPerStrategy = 5, baseBackoffMs = 0),
        )
        assertEquals(SignState.ERROR, dyn503.state)
        assertEquals(2, calls503Dyn, "动态码单策略最多重试 2 次")

        var calls429Dyn = 0
        SignInEngine(
            api(simpleMock {
                calls429Dyn++
                429 to """{"code":42900,"msg":"rate limited"}"""
            }),
            profile,
        ).signIn(
            account,
            QrParser.parse("c=a&t=1763900000&s=sig&lessonId=1", profile),
            SignOptions(strategyIds = listOf("DYN_TICKET_14"), maxAttemptsPerStrategy = 5, baseBackoffMs = 0),
        )
        assertEquals(1, calls429Dyn, "动态码不对 429 做慢速重试")
    }

    @Test
    fun `discover 成功但全部策略网络异常及局部拦截时判 ERROR 且 signInAll 支持实时 onProgress`() = runTest {
        val netEngine = MockEngine { req ->
            if (req.url.encodedPath == "/api/v3/classroom/on-lesson-upcoming-exam") {
                respond(
                    content = ByteReadChannel("""{"code":0,"data":{"onLessonClassrooms":[{"lessonId":"555","classroomId":"666","courseName":"概率论"}]}}"""),
                    status = HttpStatusCode.OK,
                    headers = HeadersBuilder().apply { append(HttpHeaders.ContentType, "application/json") }.build(),
                )
            } else {
                throw RuntimeException("connection lost")
            }
        }
        val resNet = SignInEngine(api(netEngine), profile).signIn(
            account,
            QrParser.parse("https://evil.example/steal?c=netfail&t=1763900000&s=sig", profile),
            SignOptions(maxAttemptsPerStrategy = 1, baseBackoffMs = 0),
        )
        assertEquals(SignState.ERROR, resNet.state)
        assertTrue(resNet.attempts.any { it.strategy == "DISCOVER_ACTIVE_LESSON" && it.httpStatus == 200 })
        assertTrue(resNet.attempts.any { it.strategy == "QR_URL_POST" && it.httpStatus == null })

        // signInAll onProgress 实时回调与禁用账号跳过
        val progressIds = mutableListOf<String>()
        val okEngine = simpleMock { 200 to """{"code":0,"msg":"签到成功"}""" }
        val batchAccounts = listOf(
            account.copy(id = "a1", label = "账号1", enabled = true),
            account.copy(id = "a-off", label = "停用", enabled = false),
            account.copy(id = "a2", label = "账号2", enabled = true),
            account.copy(id = "a3", label = "账号3", enabled = true),
        )
        val report = SignInEngine(api(okEngine), profile).signInAll(
            accounts = batchAccounts,
            ticket = QrParser.parse("lessonId=88", profile),
            options = SignOptions(concurrency = 2, staggerMs = 1),
            onProgress = { partial -> progressIds += partial.accountId },
        )
        assertEquals(listOf("a1", "a2", "a3"), report.results.map { it.accountId })
        assertEquals(setOf("a1", "a2", "a3"), progressIds.toSet())
    }

    @Test
    fun `动态二维码两步核验 QR_VERIFY_CHECKIN 支持 miniprogram 与 Web 会话自动回退`() = runTest {
        val rawQr = "https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=d_FpYklkhcHm55cauI5vG0r6Lz5vWU0EhJwkzZX_jJE&t=1796192973993&s=6518B77991C275AD&v=2"
        val ticket = QrParser.parse(rawQr, profile)
        assertEquals(TicketKind.DYNAMIC_CHECKIN, ticket.kind)

        data class CapturedVerify(
            val path: String,
            val xClient: String?,
            val xUid: String?,
            val auth: String?,
            val body: String,
        )

        // 1) 实网 HAR 捕获链路：qr-code/verify -> source=1 + 8 位短效 ticket -> 成功
        val seen1 = mutableListOf<CapturedVerify>()
        val mpAccount = Account(
            id = "mp-1",
            label = "小程序账号",
            host = "www.yuketang.cn",
            scheme = "https",
            bearer = "mp-jwt-tok",
            userId = "94878501",
        )
        val engine1 = mock { req ->
            val path = req.url.encodedPath
            val xClient = req.headers["X-Client"] ?: req.headers["x-client"]
            val body = bodyOf(req)
            seen1 += CapturedVerify(path, xClient, req.headers["X-UID"], req.headers[HttpHeaders.Authorization], body)
            when {
                path == "/api/v3/mini-program/qr-code/verify" ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"lessonId":"1831702775856601600","role":5,"ticket":"d4dfdeb3"}}""")
                path == "/api/v3/lesson/checkin" &&
                    body.contains("\"source\":1") &&
                    body.contains("\"lessonId\":\"1831702775856601600\"") &&
                    body.contains("\"ticket\":\"d4dfdeb3\"") ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"lessonId":"1831702775856601600"}}""")
                else -> MockReply(200, """{"code":50070,"msg":"DYNAMIC_QR_CHECK_IN_REFUSED","data":null}""")
            }
        }
        val res1 = SignInEngine(api(engine1), profile).signIn(mpAccount, ticket)
        assertEquals(SignState.SUCCESS, res1.state)
        assertEquals(SignInEngine.QR_VERIFY_STRATEGY_ID, res1.strategy)
        assertEquals("1831702775856601600", res1.lessonId)
        assertEquals(listOf("/api/v3/mini-program/qr-code/verify", "/api/v3/lesson/checkin"), seen1.map { it.path })
        assertEquals("miniprogram", seen1[0].xClient)
        assertEquals("94878501", seen1[0].xUid)
        assertTrue(seen1[0].body.contains("\"qrContent\":\"$rawQr\""))
        assertTrue(Regex("\"qrTime\":\\d{13}").containsMatchIn(seen1[0].body), "qrTime 必须为 13 位整数时间戳: ${seen1[0].body}")

        // 2) 复现真实日志故障：Web 登录账号（含过期 Bearer）在 miniprogram 下 checkin 返回 50000 UNAUTHENTICATED，
        //    自动携同短效 ticket 切换 X-Client: web（并清理过期 Bearer）完成签到
        val webDual = Account(
            id = "web-dual",
            label = "Web含旧Bearer",
            host = "www.yuketang.cn",
            scheme = "https",
            bearer = "stale-jwt",
            sessionId = "web-sid-live",
            csrfToken = "web-csrf-live",
            userId = "94878501",
        )
        val engine2 = mock { req ->
            val path = req.url.encodedPath
            val xClient = req.headers["X-Client"] ?: req.headers["x-client"]
            val auth = req.headers[HttpHeaders.Authorization]
            val body = bodyOf(req)
            when {
                path == "/api/v3/mini-program/qr-code/verify" ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"lessonId":"1831702775856601600","role":5,"ticket":"a1b2c3d4"}}""")
                path == "/api/v3/lesson/checkin" && !xClient.equals("web", ignoreCase = true) ->
                    MockReply(200, """{"code":50000,"msg":"UNAUTHENTICATED","data":""}""")
                path == "/api/v3/lesson/checkin" && auth != null ->
                    MockReply(200, """{"code":50000,"msg":"UNAUTHENTICATED","data":""}""")
                path == "/api/v3/lesson/checkin" && body.contains("\"source\":1") && body.contains("\"ticket\":\"a1b2c3d4\"") ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"lessonId":"1831702775856601600"}}""")
                else -> MockReply(200, """{"code":50070,"msg":"DYNAMIC_QR_CHECK_IN_REFUSED","data":null}""")
            }
        }
        val res2 = SignInEngine(api(engine2), profile).signIn(webDual, ticket)
        assertEquals(SignState.SUCCESS, res2.state)
        assertEquals(SignInEngine.QR_VERIFY_WEB_STRATEGY_ID, res2.strategy)
        assertNull(res2.refreshedAccount?.bearer)
        assertEquals("web-sid-live", res2.refreshedAccount?.sessionId)

        // 3) qr-code/verify 本身在 miniprogram 下返回 50000，Step 1 切 X-Client: web 成功后 Step 2 直接走 X-Client: web
        val seen3 = mutableListOf<String>()
        val webOnly = Account(
            id = "web-only",
            label = "纯Web账号",
            host = "www.yuketang.cn",
            scheme = "https",
            sessionId = "web-sid-only",
            csrfToken = "web-csrf-only",
            userId = "94878501",
        )
        val engine3 = mock { req ->
            val path = req.url.encodedPath
            val xClient = req.headers["X-Client"] ?: req.headers["x-client"]
            val body = bodyOf(req)
            seen3 += "$path|$xClient"
            if (!xClient.equals("web", ignoreCase = true)) {
                return@mock MockReply(200, """{"code":50000,"msg":"UNAUTHENTICATED","data":""}""")
            }
            when {
                path == "/api/v3/mini-program/qr-code/verify" ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"lessonId":"1831702775856601600","role":5,"ticket":"f0e1d2c3"}}""")
                path == "/api/v3/lesson/checkin" && body.contains("\"source\":1") && body.contains("\"ticket\":\"f0e1d2c3\"") ->
                    MockReply(200, """{"code":0,"msg":"OK","data":{"lessonId":"1831702775856601600"}}""")
                else -> MockReply(200, """{"code":50070,"msg":"DYNAMIC_QR_CHECK_IN_REFUSED","data":null}""")
            }
        }
        val res3 = SignInEngine(api(engine3), profile).signIn(webOnly, ticket)
        assertEquals(SignState.SUCCESS, res3.state)
        assertEquals(SignInEngine.QR_VERIFY_WEB_STRATEGY_ID, res3.strategy)
        assertEquals(
            listOf(
                "/api/v3/mini-program/qr-code/verify|miniprogram",
                "/api/v3/mini-program/qr-code/verify|web",
                "/api/v3/lesson/checkin|web",
            ),
            seen3,
        )
    }
}
