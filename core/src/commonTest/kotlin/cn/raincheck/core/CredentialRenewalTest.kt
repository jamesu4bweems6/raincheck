package cn.raincheck.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CredentialRenewalTest {

    private val profile: ProtocolProfile = ProtocolProfile.parse(readProtocolFile("profile.json"))

    @Test
    fun `解析 HTTP Expires 日期与 JWT exp 时间戳`() {
        // RFC 1123 & RFC 850 GMT 日期
        val rfc1123 = CredentialExpiryParser.parseHttpDateMillis("Tue, 23 Nov 2027 11:52:14 GMT")
        val rfc850 = CredentialExpiryParser.parseHttpDateMillis("Tue, 23-Nov-2027 11:52:14 GMT")
        assertNotNull(rfc1123)
        assertEquals(rfc1123, rfc850)
        // 2027-11-23T11:52:14Z = 1826970734000 ms
        assertEquals(1_826_970_734_000L, rfc1123)

        assertNull(CredentialExpiryParser.parseHttpDateMillis("not-a-date"))

        // 标准 JWT payload: {"sub":"u1001","exp":1826970734} -> base64url: eyJzdWIiOiJ1MTAwMSIsImV4cCI6MTgyNjk3MDczNH0
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1MTAwMSIsImV4cCI6MTgyNjk3MDczNH0.sig"
        assertEquals(1_826_970_734_000L, CredentialExpiryParser.parseJwtExpiryMillis(jwt))
        assertEquals(1_826_970_734_000L, CredentialExpiryParser.parseJwtExpiryMillis("Bearer $jwt"))
        assertNull(CredentialExpiryParser.parseJwtExpiryMillis("opaque-non-jwt-token"))
    }

    @Test
    fun `needsRenewal 按保活间隔、临期窗口、停用态与强制标志精确判定`() {
        val now = 1_770_000_000_000L
        val api = RainCheckApi(profile, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }))
        val service = CredentialRenewalService(api = api, clock = { now })
        val policy = RenewalPolicy(
            intervalMs = 6L * 3_600_000L,
            renewBeforeExpiryMs = 24L * 3_600_000L,
        )

        // 刚续期且未临期 -> 跳过
        val fresh = Account(
            id = "a1",
            label = "新鲜",
            sessionId = "sid-1",
            lastRenewedAt = now - 3_600_000L,
            credentialExpiresAt = now + 72L * 3_600_000L,
        )
        assertFalse(service.needsRenewal(fresh, policy, nowMs = now, force = false))
        assertTrue(service.needsRenewal(fresh, policy, nowMs = now, force = true))

        // 虽刚保活 1 小时，但 Cookie 将在 12 小时内过期 -> 提前续期
        val expiringSoon = fresh.copy(credentialExpiresAt = now + 12L * 3_600_000L)
        assertTrue(service.needsRenewal(expiringSoon, policy, nowMs = now, force = false))

        // 超过 6 小时保活间隔 -> 触发滑动保活
        val stale = fresh.copy(lastRenewedAt = now - 7L * 3_600_000L)
        assertTrue(service.needsRenewal(stale, policy, nowMs = now, force = false))

        // 停用账号默认跳过，includeDisabled=true 时允许
        val disabled = stale.copy(enabled = false)
        assertFalse(service.needsRenewal(disabled, policy, nowMs = now, force = false))
        assertTrue(service.needsRenewal(disabled, policy.copy(includeDisabled = true), nowMs = now, force = false))

        api.close()
    }

    @Test
    fun `续期吸收 Set-Auth 与 Set-Cookie Max-Age 轮换新凭据并回写`() = runBlocking {
        val fixedNow = 1_770_000_000_000L
        var capturedUpdated: Account? = null
        var capturedName: String? = null

        val mockEngine = MockEngine { request ->
            assertEquals("/api/v3/user/basic-info", request.url.encodedPath)
            respond(
                content = """{"code":0,"msg":"ok","data":{"id":"u1001","name":"张三"}}""",
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("application/json"),
                    "set-auth" to listOf("Bearer rotated-bearer-999"),
                    HttpHeaders.SetCookie to listOf(
                        "sessionid=rotated-sid-999; Max-Age=604800; Path=/; HttpOnly",
                        "csrftoken=rotated-csrf-999; Path=/",
                    ),
                ),
            )
        }
        val api = RainCheckApi(profile, HttpClient(mockEngine) { expectSuccess = false })
        val service = CredentialRenewalService(
            api = api,
            onAccountUpdated = { acc, name, _ ->
                capturedUpdated = acc
                capturedName = name
            },
            clock = { fixedNow },
        )

        val account = Account(
            id = "acc-1",
            label = "雨课堂用户(1234)",
            sessionId = "old-sid",
            csrfToken = "old-csrf",
        )
        val result = service.renewOne(account)
        assertEquals(RenewalState.RENEWED, result.state)
        assertTrue(result.rotated)
        assertEquals("张三", result.verifiedName)
        assertEquals("张三", capturedName)
        assertNotNull(capturedUpdated)
        assertEquals("rotated-bearer-999", capturedUpdated!!.bearer)
        assertEquals("rotated-sid-999", capturedUpdated!!.sessionId)
        assertEquals("rotated-csrf-999", capturedUpdated!!.csrfToken)
        assertEquals("张三", capturedUpdated!!.label)
        assertEquals(fixedNow, capturedUpdated!!.lastRenewedAt)
        assertNotNull(capturedUpdated!!.credentialExpiresAt)
        assertTrue(capturedUpdated!!.credentialExpiresAt!! >= nowMillis() + 600_000_000L)
        assertNull(capturedUpdated!!.lastRenewalError)

        // 脱敏导出绝不泄露凭据或 refreshedAccount
        val reportJson = Json.encodeToString(
            RenewalBatchReport.serializer(),
            RenewalBatchReport(fixedNow, fixedNow, forced = false, results = listOf(result)).withoutCredentials(),
        )
        assertFalse(reportJson.contains("rotated-bearer-999"))
        assertFalse(reportJson.contains("rotated-sid-999"))
        assertFalse(reportJson.contains("rotated-csrf-999"))
        assertFalse(reportJson.contains("refreshedAccount"))
        api.close()
    }

    @Test
    fun `短期 Bearer 失效时自动回退 Cookie 完成续期并清理旧 Bearer`() = runBlocking {
        var clearedBearer: String? = null
        var updatedAccount: Account? = null

        val mockEngine = MockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization]
            if (!auth.isNullOrBlank()) {
                respond(
                    content = """{"code":50000,"msg":"UNAUTHENTICATED"}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            } else {
                respond(
                    content = """{"code":0,"msg":"ok","data":{"id":"u1002","name":"李四"}}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(
                        HttpHeaders.ContentType to listOf("application/json"),
                        HttpHeaders.SetCookie to listOf("sessionid=sid-u1002; Max-Age=86400; Path=/"),
                    ),
                )
            }
        }
        val api = RainCheckApi(profile, HttpClient(mockEngine) { expectSuccess = false })
        val service = CredentialRenewalService(
            api = api,
            onAccountUpdated = { acc, _, cleared ->
                updatedAccount = acc
                clearedBearer = cleared
            },
        )

        val account = Account(
            id = "acc-dual",
            label = "双载体账号",
            bearer = "stale-short-bearer",
            sessionId = "sid-u1002",
            csrfToken = "csrf-u1002",
        )
        val result = service.renewOne(account, force = true)
        assertEquals(RenewalState.RENEWED, result.state)
        assertTrue(result.rotated)
        assertEquals("stale-short-bearer", clearedBearer)
        assertNull(updatedAccount?.bearer)
        assertEquals("sid-u1002", updatedAccount?.sessionId)
        api.close()
    }

    @Test
    fun `401 鉴权失效立即标记 AUTH_EXPIRED 不重试，5xx 瞬态失败可重试恢复`() = runBlocking {
        var expiredCalls = 0
        var transientAttempts = 0
        var expiredCallbackId: String? = null

        val mockEngine = MockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            when {
                auth.contains("expired-tok") -> {
                    expiredCalls++
                    respond(
                        content = """{"code":40100,"msg":"登录态已失效"}""",
                        status = HttpStatusCode.Unauthorized,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                auth.contains("flaky-tok") -> {
                    transientAttempts++
                    if (transientAttempts == 1) {
                        respond("server busy", HttpStatusCode.ServiceUnavailable)
                    } else {
                        respond(
                            content = """{"code":0,"msg":"ok","data":{"id":"u3","name":"恢复用户"}}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
                else -> respond("""{"code":0,"data":{"id":"u0"}}""", HttpStatusCode.OK)
            }
        }
        val api = RainCheckApi(profile, HttpClient(mockEngine) { expectSuccess = false })
        val service = CredentialRenewalService(
            api = api,
            onAccountAuthExpired = { id, _ -> expiredCallbackId = id },
        )

        val policy = RenewalPolicy(maxAttempts = 2, baseBackoffMs = 10L, staggerMs = 0L)
        val report = service.renewAll(
            accounts = listOf(
                Account(id = "acc-exp", label = "过期账号", bearer = "expired-tok"),
                Account(id = "acc-flaky", label = "波动账号", bearer = "flaky-tok"),
            ),
            policy = policy,
            force = true,
        )

        assertEquals(2, report.results.size)
        assertEquals(RenewalState.AUTH_EXPIRED, report.results[0].state)
        assertEquals(1, expiredCalls, "鉴权失效绝不应无意义重试")
        assertEquals("acc-exp", expiredCallbackId)

        assertEquals(RenewalState.RENEWED, report.results[1].state)
        assertEquals(2, transientAttempts, "503 瞬态错误应自动重试并恢复")
        assertEquals(1, report.renewedCount)
        assertEquals(1, report.authExpiredCount)
        api.close()
    }
}
