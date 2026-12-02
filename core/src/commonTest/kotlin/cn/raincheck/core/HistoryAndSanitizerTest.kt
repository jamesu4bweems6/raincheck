package cn.raincheck.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryAndSanitizerTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `CredentialSanitizer 清洗 Bearer 与 Cookie 与 Host 完整对齐`() {
        // Bearer
        assertEquals("abc.def.ghi", CredentialSanitizer.cleanBearer("Bearer abc.def.ghi"))
        assertEquals("tok-123", CredentialSanitizer.cleanBearer("""Authorization: Bearer   "tok-123" """))
        assertEquals("tok-456", CredentialSanitizer.cleanBearer("set-auth: bearer bearer tok-456\r\n"))
        assertNull(CredentialSanitizer.cleanBearer("   \n\t "))
        assertNull(CredentialSanitizer.cleanBearer("Bearer   "))

        // Cookie
        val cookieHeader = "Cookie: csrftoken=csrf123; sessionid=sid987; Path=/"
        assertEquals("sid987", CredentialSanitizer.cleanCookieValue(cookieHeader, "sessionid"))
        assertEquals("csrf123", CredentialSanitizer.cleanCookieValue(cookieHeader, "csrftoken"))
        assertEquals("alt-sid-1", CredentialSanitizer.cleanCookieValue("Set-Cookie: sid=alt-sid-1; HttpOnly; Path=/", "sessionid"))
        assertNull(CredentialSanitizer.cleanCookieValue("Set-Cookie: sessionid=deleted; Path=/", "sessionid"))
        assertEquals("raw-sid-value", CredentialSanitizer.cleanCookieValue("raw-sid-value", "sessionid"))
        assertNull(CredentialSanitizer.cleanCookieValue("csrftoken=only-csrf", "sessionid"))
        assertNull(CredentialSanitizer.cleanCookieValue("   ", "sessionid"))

        // Strict allowBareValue=false prevents cross-field & unrelated cookie poisoning
        assertEquals("raw_sid_token_123", CredentialSanitizer.cleanCookieValue("raw_sid_token_123", "sessionid", allowBareValue = true))
        assertNull(CredentialSanitizer.cleanCookieValue("raw_sid_token_123", "sessionid", allowBareValue = false))
        assertNull(CredentialSanitizer.cleanCookieValue("raw_sid_token_123", "csrftoken", allowBareValue = false))
        listOf("lang=zh", "route=node1", "lang=zh; Path=/", "Set-Cookie: lang=zh", "Set-Cookie: foo; Path=/", "foo; Path=/").forEach { unrelated ->
            assertNull(CredentialSanitizer.cleanCookieValue(unrelated, "sessionid", allowBareValue = false))
            assertNull(CredentialSanitizer.cleanCookieValue(unrelated, "csrftoken", allowBareValue = false))
            assertNull(CredentialSanitizer.cleanCookieValue(unrelated, "sessionid", allowBareValue = true))
            assertNull(CredentialSanitizer.cleanCookieValue(unrelated, "csrftoken", allowBareValue = true))
        }

        // Prefixed multi-cookie Set-Cookie with expires comma
        val prefixedReversed =
            "Set-Cookie: sessionid=real_sid_value; expires=Tue, 23-Nov-2027 11:52:14 GMT; HttpOnly; Path=/, csrftoken=csrf_django_2027_val; Max-Age=31449600; Path=/"
        assertEquals("real_sid_value", CredentialSanitizer.cleanCookieValue(prefixedReversed, "sessionid"))
        assertEquals("csrf_django_2027_val", CredentialSanitizer.cleanCookieValue(prefixedReversed, "csrftoken"))

        // Host
        assertEquals("pro.yuketang.cn" to "https", CredentialSanitizer.cleanHost("https://Pro.YuKeTang.CN/v2/web/index?foo=1#top"))
        assertEquals("127.0.0.1:8787" to "http", CredentialSanitizer.cleanHost("http://127.0.0.1:8787/api/v3/lesson/checkin"))
        assertEquals("changjiang.yuketang.cn" to null, CredentialSanitizer.cleanHost("  changjiang.yuketang.cn/v2/web/studentLog/1 "))
        assertEquals("evil.example" to "https", CredentialSanitizer.cleanHost("https://user:pass@EVIL.EXAMPLE/path"))
        assertEquals("" to null, CredentialSanitizer.cleanHost("   "))
    }

    @Test
    fun `Edition shortLabel 与 Account 属性和占位标签判断`() {
        assertEquals("雨课堂", Edition.WWW.shortLabel)
        assertEquals("雨课堂 Pro", Edition.PRO.shortLabel)
        assertEquals("荷塘雨课堂", Edition.TSINGHUA.shortLabel)
        assertEquals("长江雨课堂", Edition.CHANGJIANG.shortLabel)
        assertEquals("黄河雨课堂", Edition.HUANGHE.shortLabel)
        assertEquals("学堂在线", Edition.XUETANGX.shortLabel)
        assertEquals("本地演练", Edition.MOCK.shortLabel)
        assertEquals("定制校", Edition("custom", "定制校（私有）", "custom.edu.cn").shortLabel)

        val accDual = Account(id = "1", label = "主号", host = "pro.yuketang.cn", bearer = "b", sessionId = "s")
        assertEquals("pro", accDual.edition.id)
        assertEquals("雨课堂 Pro", accDual.edition.shortLabel)
        assertEquals("Bearer + Cookie", accDual.authKindLabel)

        assertEquals("Bearer Token", Account(id = "2", label = "b", bearer = "b").authKindLabel)
        assertEquals("Cookie 会话", Account(id = "3", label = "c", sessionId = "s").authKindLabel)
        assertEquals("未配置", Account(id = "4", label = "n").authKindLabel)

        assertTrue(Account.isPlaceholderLabel("雨课堂用户(8000)"))
        assertTrue(Account.isPlaceholderLabel("账号 1"))
        assertTrue(Account.isPlaceholderLabel("   "))
        assertFalse(Account.isPlaceholderLabel("周同学"))
        assertFalse(Account.isPlaceholderLabel("我的主号"))
    }

    @Test
    fun `SignResult JSON 序列化严格排除 refreshedAccount 并完整脱敏历史与导出`() {
        val secretBearer = "SECRET_BEARER_DO_NOT_LEAK_999"
        val secretSession = "SECRET_SESSION_DO_NOT_LEAK_888"
        val secretCsrf = "SECRET_CSRF_DO_NOT_LEAK_777"

        val refreshed = Account(
            id = "acc-secret",
            label = "安全测试账号",
            host = "www.yuketang.cn",
            scheme = "https",
            bearer = secretBearer,
            sessionId = secretSession,
            csrfToken = secretCsrf,
        )
        val dirtyResult = SignResult(
            accountId = "acc-secret",
            label = "安全测试账号",
            state = SignState.FAILED,
            message = "upstream echoed Authorization: Bearer LEAKED_MSG_BEARER_777 and sessionid=LEAKED_MSG_SID_888",
            strategy = "APP_SCAN_CHECKIN",
            attempts = listOf(
                StrategyAttempt(
                    strategy = "APP_SCAN_CHECKIN",
                    httpStatus = 401,
                    code = 401,
                    message = "trace error Bearer LEAKED_TRACE_BEARER_555 csrftoken=LEAKED_TRACE_CSRF_666",
                    requestLine = "POST https://www.yuketang.cn/api/v3/app/scan?token=LEAKED_URL_TOK_999",
                    method = "POST",
                    url = "https://www.yuketang.cn/api/v3/app/scan?token=LEAKED_URL_TOK_999",
                    rawSnippet = """{"sessionid":"LEAKED_RAW_SID_444"}""",
                    finalUrl = "https://www.yuketang.cn/login?auth=LEAKED_FINAL_AUTH_111",
                    elapsedMs = 42,
                ),
            ),
            host = "www.yuketang.cn",
            httpStatus = 401,
            businessCode = 401,
            elapsedMs = 42,
            timestampMs = 1_763_900_000_000L,
            refreshedAccount = refreshed,
        )

        // 直接序列化 SignResult 不得含 refreshedAccount
        val rawEncoded = json.encodeToString(dirtyResult)
        listOf("refreshedAccount", secretBearer, secretSession, secretCsrf).forEach { forbidden ->
            assertFalse(rawEncoded.contains(forbidden), "SignResult JSON 绝不可包含 $forbidden")
        }
        val decodedResult = json.decodeFromString<SignResult>(rawEncoded)
        assertNull(decodedResult.refreshedAccount)

        // CheckInHistoryEntry 自动脱敏票据、消息、URL、片段、诊断报告与导出载体
        val ticket = QrTicket(
            raw = "https://www.yuketang.cn/api/v3/lesson/checkin?lessonId=9010&checkinId=CHK-2026-01&token=SECRET_TICKET_TOK",
            kind = TicketKind.LESSON_ONLY,
            url = "https://www.yuketang.cn/api/v3/lesson/checkin?lessonId=9010&checkinId=CHK-2026-01&token=SECRET_TICKET_TOK",
            host = "www.yuketang.cn",
            lessonId = "9010",
            checkinId = "CHK-2026-01",
        )
        val entry = CheckInHistoryEntry.from(
            ticket = ticket,
            dryRun = false,
            results = listOf(dirtyResult),
            id = "entry-sec-1",
            createdAtMs = 1_763_900_000_000L,
        )
        assertEquals("CHK-2026-01", entry.ticketCheckinId)
        assertTrue(entry.ticketRaw.contains("token=[REDACTED]"))
        assertTrue(entry.diagnosticReportText.contains("签到ID: CHK-2026-01"))
        assertTrue(entry.diagnosticReportText.contains("RainCheck 扫码签到历史（已脱敏）"))
        assertTrue(entry.diagnosticReportText.contains("RainCheck 签到诊断（已脱敏）"))

        val entryJson = json.encodeToString(entry)
        val allLeaks = listOf(
            "refreshedAccount",
            secretBearer,
            secretSession,
            secretCsrf,
            "LEAKED_MSG_BEARER_777",
            "LEAKED_MSG_SID_888",
            "LEAKED_URL_TOK_999",
            "LEAKED_TRACE_BEARER_555",
            "LEAKED_TRACE_CSRF_666",
            "LEAKED_RAW_SID_444",
            "LEAKED_FINAL_AUTH_111",
            "SECRET_TICKET_TOK",
        )
        allLeaks.forEach { secret ->
            assertFalse(entryJson.contains(secret), "历史序列化不得泄露 $secret")
            assertFalse(entry.diagnosticReportText.contains(secret), "诊断文本不得泄露 $secret")
        }

        // 向后兼容：缺少 ticketCheckinId 的旧版历史 JSON 正常解码
        val legacyJson = """
        {
          "id": "legacy-entry-1",
          "createdAtMs": 1763900000000,
          "ticketRaw": "lessonId=1234",
          "ticketKind": "LESSON_ONLY",
          "ticketSummary": "课堂签到 · 1234",
          "ticketHost": "www.yuketang.cn",
          "ticketLessonId": "1234",
          "dryRun": false,
          "results": []
        }
        """.trimIndent()
        val decodedLegacy = json.decodeFromString<CheckInHistoryEntry>(legacyJson)
        assertEquals("legacy-entry-1", decodedLegacy.id)
        assertNull(decodedLegacy.ticketCheckinId)

        // 3 种导出 Schema JSON 往返 + InMemoryCheckInHistoryStore 上限截断
        val batchExport = ExportReport(formatIso8601Utc(1_763_900_000_000L), entry.ticketSummary, false, entry.results)
        val singleExport = HistoryEntryExportReport(formatIso8601Utc(1_763_900_000_000L), entry)
        val allExport = HistoryExportReport(formatIso8601Utc(1_763_900_000_000L), 1, listOf(entry))
        assertEquals(1, json.decodeFromString<HistoryExportReport>(json.encodeToString(allExport)).totalEntries)
        assertEquals(entry.id, json.decodeFromString<HistoryEntryExportReport>(json.encodeToString(singleExport)).entry.id)
        assertEquals(1, json.decodeFromString<ExportReport>(json.encodeToString(batchExport)).results.size)

        val memStore = InMemoryCheckInHistoryStore(maxEntries = 3)
        val five = (1..5).map { idx ->
            CheckInHistoryEntry(
                id = "e-$idx",
                createdAtMs = 1_700_000_000_000L + idx,
                ticketRaw = "lessonId=$idx",
                ticketKind = TicketKind.LESSON_ONLY,
                ticketSummary = "课堂签到 · $idx",
                dryRun = false,
                results = emptyList(),
            )
        }
        memStore.save(five)
        assertEquals(listOf("e-1", "e-2", "e-3"), memStore.load().map { it.id })
    }

    @Test
    fun `formatIso8601Utc 准确格式化基准与闰年时间戳`() {
        assertEquals("1970-01-01T00:00:00Z", formatIso8601Utc(0L))
        assertEquals("2024-02-29T23:59:59Z", formatIso8601Utc(1_709_251_199_000L))
        assertEquals("2025-11-23T12:13:20Z", formatIso8601Utc(1_763_900_000_000L))
    }

    @Test
    fun `ContinuousScanDeduplicator 抑制同码连续帧并支持动态码轮换与移开重扫`() {
        val sec = 1_000_000_000L
        val dedup = ContinuousScanDeduplicator(
            absenceResetNanoseconds = 1_200_000_000L,
            minRetriggerNanoseconds = 2_000_000_000L,
        )

        // 1) 首次扫到 qr1 立即触发
        assertTrue(dedup.shouldDeliverLiveScan("qr1", now = 0L, isBusy = false))

        // 2) 忙碌期：同码刷新时间戳返回 false；新码也返回 false 且不覆盖 lastDeliveredCode
        assertFalse(dedup.shouldDeliverLiveScan("qr1", now = 200_000_000L, isBusy = true))
        assertFalse(dedup.shouldDeliverLiveScan("qr1", now = 500_000_000L, isBusy = true))
        assertFalse(dedup.shouldDeliverLiveScan("qr2", now = 700_000_000L, isBusy = true))
        assertEquals("qr1", dedup.lastDeliveredCode)

        // 3) 持续对准同码 10 秒保持静默
        var t = 800_000_000L
        repeat(70) {
            assertFalse(dedup.shouldDeliverLiveScan("qr1", now = t, isBusy = false))
            t += 150_000_000L
        }

        // 4) 动态码刷新为 qr2 零延迟触发
        val rotateAt = t + 100_000_000L
        assertTrue(dedup.shouldDeliverLiveScan("qr2", now = rotateAt, isBusy = false))
        assertEquals("qr2", dedup.lastDeliveredCode)

        // 5) 短暂失焦 0.4s 不误重扫
        assertFalse(dedup.shouldDeliverLiveScan("qr2", now = rotateAt + 400_000_000L, isBusy = false))

        // 6) 移开镜头 >= 1.2s 且距上次触发 >= 2.0s 后允许重扫一次，随后静默
        val reenterAt = rotateAt + 2_500_000_000L
        assertTrue(dedup.shouldDeliverLiveScan("qr2", now = reenterAt, isBusy = false))
        assertFalse(dedup.shouldDeliverLiveScan("qr2", now = reenterAt + 150_000_000L, isBusy = false))

        // 7) 相册手动选图记录与 reset()
        dedup.recordManualDelivery("qr-photo", now = reenterAt + sec)
        assertEquals("qr-photo", dedup.lastDeliveredCode)
        assertFalse(dedup.shouldDeliverLiveScan("qr-photo", now = reenterAt + sec + 200_000_000L, isBusy = false))

        dedup.reset()
        assertNull(dedup.lastDeliveredCode)
        assertTrue(dedup.shouldDeliverLiveScan("qr-photo", now = reenterAt + 2 * sec, isBusy = false))

        // ScannerOverlayNotification 构造校验
        val note = ScannerOverlayNotification(
            kind = ScannerOverlayNotification.Kind.PARTIAL,
            title = "部分成功",
            succeededLabels = listOf("张三"),
            failedSummaries = listOf("李四: 二维码过期"),
            sessionSucceededCount = 1,
            sessionTotalCount = 2,
        )
        assertNotNull(note.id)
        assertEquals(ScannerOverlayNotification.Kind.PARTIAL, note.kind)
    }

    @Test
    fun `sanitizeDiagnosticSnippet 与 withoutCredentials 彻底脱敏 JSON 内嵌 URL 查询凭据且保持幂等`() {
        val jsonBody =
            """{"qrCode":"https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=dyn2&t=1763900000&s=sig2&lessonId=7002&token=SECRET_URL_TOK_555&sessionid=SECRET_URL_SID_666"}"""

        val once = CredentialSanitizer.sanitizeDiagnosticSnippet(jsonBody, maxLength = 400)
        assertNotNull(once)
        assertFalse(once.contains("SECRET_URL_TOK_555"))
        assertFalse(once.contains("SECRET_URL_SID_666"))
        assertTrue(once.contains("&lessonId=7002"))
        assertTrue(once.contains("&token=[REDACTED]&sessionid=[REDACTED]\""))
        assertTrue(once.endsWith("\"}"))

        // 幂等性：再次脱敏不产生 [REDACTED]]
        val twice = CredentialSanitizer.sanitizeDiagnosticSnippet(once, maxLength = 400)
        assertNotNull(twice)
        assertEquals(once, twice)
        assertFalse(twice.contains("[REDACTED]]"))

        // SignResult.withoutCredentials 覆盖 StrategyAttempt.requestBody 中的内嵌 URL 凭据
        val dirty = SignResult(
            accountId = "acc-1",
            label = "测试账号",
            state = SignState.FAILED,
            message = "失败",
            attempts = listOf(
                StrategyAttempt(
                    strategy = "APP_SCAN_CHECKIN",
                    httpStatus = 200,
                    code = 51203,
                    message = "动态码过期",
                    method = "POST",
                    url = "https://www.yuketang.cn/api/v3/app/scan",
                    requestBody = jsonBody,
                    elapsedMs = 15,
                ),
            ),
        )
        val clean = dirty.withoutCredentials()
        val cleanBody = clean.attempts.single().requestBody
        assertNotNull(cleanBody)
        assertFalse(cleanBody.contains("SECRET_URL_TOK_555"))
        assertFalse(cleanBody.contains("SECRET_URL_SID_666"))
        assertTrue(cleanBody.contains("token=[REDACTED]"))
    }
}
