package cn.raincheck.android

import cn.raincheck.android.data.FallbackProfile
import cn.raincheck.android.data.FileCheckInHistoryStore
import cn.raincheck.android.data.AutoRenewalScheduling
import cn.raincheck.android.data.AutoRenewalSettings
import cn.raincheck.android.data.InMemoryAccountStore
import cn.raincheck.android.data.InMemoryAutoRenewalSettingsStore
import cn.raincheck.android.data.ReportExporter
import cn.raincheck.android.viewmodel.NavTab
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.Account
import cn.raincheck.core.CheckInHistoryEntry
import cn.raincheck.core.CheckInHistoryStoring
import cn.raincheck.core.ContinuousScanDeduplicator
import cn.raincheck.core.ExportReport
import cn.raincheck.core.HistoryEntryExportReport
import cn.raincheck.core.HistoryExportReport
import cn.raincheck.core.InMemoryCheckInHistoryStore
import cn.raincheck.core.ProtocolProfile
import cn.raincheck.core.RainCheckApi
import cn.raincheck.core.RenewalState
import cn.raincheck.core.ScannerOverlayNotification
import cn.raincheck.core.SignResult
import cn.raincheck.core.SignState
import cn.raincheck.core.StrategyAttempt
import cn.raincheck.core.TicketKind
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class RainCheckStateParityTest {

    private lateinit var mainThreadDispatcher: ExecutorCoroutineDispatcher
    private lateinit var tempDir: File

    private val profile: ProtocolProfile by lazy {
        val assetFile = File("src/main/assets/protocol_profile.json")
        if (assetFile.isFile) {
            ProtocolProfile.parse(assetFile.readText(Charsets.UTF_8))
        } else {
            FallbackProfile.build()
        }
    }

    private val strictJson = Json {
        ignoreUnknownKeys = false
        explicitNulls = false
    }

    @Before
    fun setUp() {
        mainThreadDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "raincheck-test-main").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        Dispatchers.setMain(mainThreadDispatcher)
        tempDir = Files.createTempDirectory("raincheck-android-state-test").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        mainThreadDispatcher.close()
        tempDir.deleteRecursively()
    }

    private data class MockReply(
        val status: Int,
        val body: String,
        val headers: List<Pair<String, String>> = emptyList(),
        val contentType: String = "application/json",
    )

    private fun makeMockEngine(
        responder: suspend (HttpRequestData) -> MockReply,
    ): MockEngine = MockEngine { request ->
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

    private fun makeViewModel(
        engine: MockEngine,
        accountStore: InMemoryAccountStore = InMemoryAccountStore(),
        historyStore: CheckInHistoryStoring = InMemoryCheckInHistoryStore(),
        reportsDir: File = File(tempDir, "reports"),
    ): RainCheckViewModel {
        val client = HttpClient(engine) { expectSuccess = false }
        val api = RainCheckApi(profile, client)
        return RainCheckViewModel(
            profile = profile,
            accountStore = accountStore,
            historyStore = historyStore,
            api = api,
            reportsDirProvider = { reportsDir },
            ioDispatcher = Dispatchers.Default,
        ).also { vm ->
            vm.updateScheduleSettings(concurrency = 4, staggerMs = 0L, retryCount = 2)
        }
    }

    private fun makeAccount(
        id: String = "acc-1",
        label: String = "测试账号",
        host: String = "www.yuketang.cn",
        scheme: String = "https",
        bearer: String? = "tok-default",
        sessionId: String? = null,
        csrfToken: String? = null,
        enabled: Boolean = true,
        lastOkAt: Long? = null,
        userId: String? = null,
        note: String = "",
    ): Account = Account(
        id = id,
        label = label,
        host = host,
        scheme = scheme,
        bearer = bearer,
        sessionId = sessionId,
        csrfToken = csrfToken,
        enabled = enabled,
        createdAt = 1_760_000_000_000L,
        lastOkAt = lastOkAt,
        userId = userId,
        note = note,
    )

    private fun bodyOf(request: HttpRequestData): String =
        runCatching { (request.body as TextContent).text }.getOrElse { "" }

    private suspend fun waitUntil(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            delay(10L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", condition())
    }

    // ------------------------------------------------------------------ 1. 持续扫码会话与去重

    @Test
    fun continuousScannerSessionAutoDisablesSucceededAccountsAndSkipsOnRepeatScan(): Unit = runBlocking {
        val authCalls = ConcurrentHashMap<String, AtomicInteger>()
        val allowBToSucceed = AtomicBoolean(false)

        val engine = makeMockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            authCalls.computeIfAbsent(auth) { AtomicInteger(0) }.incrementAndGet()

            when (request.url.encodedPath) {
                "/api/v3/mini-program/qr-code/verify" -> {
                    if (auth == "Bearer tok-b" && !allowBToSucceed.get()) {
                        MockReply(200, """{"code":51203,"msg":"动态二维码已过期，请重扫"}""")
                    } else {
                        MockReply(200, """{"code":0,"data":{"lessonId":"900001","role":5,"ticket":"d4dfdeb3"}}""")
                    }
                }
                "/api/v3/app/scan" -> {
                    if (auth == "Bearer tok-b" && !allowBToSucceed.get()) {
                        MockReply(200, """{"code":51203,"msg":"动态二维码已过期，请重扫"}""")
                    } else {
                        MockReply(200, """{"code":0,"data":{"type":"checkin","value":"900001"}}""")
                    }
                }
                "/api/v3/lesson/checkin" -> MockReply(200, """{"code":0,"msg":"签到成功"}""")
                else -> MockReply(404, """{"code":40400,"msg":"接口不存在"}""")
            }
        }

        val vm = makeViewModel(engine)
        vm.addOrUpdateAccount(makeAccount(id = "acc-a", label = "张三", bearer = "tok-a"))
        vm.addOrUpdateAccount(makeAccount(id = "acc-b", label = "李四", bearer = "tok-b"))

        val qr1 = "https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=scan1&t=1763900000&s=sig1"
        vm.openScanner()
        assertTrue(vm.uiState.value.showScanner)
        assertTrue(vm.uiState.value.isScannerSessionActive)
        assertEquals(2, vm.uiState.value.scannerSessionTotalCount)
        assertEquals(0, vm.uiState.value.scannerSessionSucceededCount)
        assertEquals(listOf("acc-a", "acc-b"), vm.uiState.value.scannerSessionRemainingAccounts.map { it.id })

        // 第 1 次扫码：张三成功、李四失败
        vm.handleContinuousScannerQr(qr1)
        waitUntil { !vm.uiState.value.isCheckingIn }

        val state1 = vm.uiState.value
        assertEquals(setOf("acc-a"), state1.scannerSessionSucceededAccountIds)
        assertEquals(1, state1.scannerSessionSucceededCount)
        assertEquals(2, state1.scannerSessionTotalCount)
        assertEquals(1, state1.scannerSessionRemainingCount)
        assertEquals(listOf("张三"), state1.scannerSessionSucceededLabels)
        assertFalse(state1.allScannerSessionAccountsSucceeded)

        val note1 = state1.scannerOverlayNotification
        assertNotNull(note1)
        assertEquals(ScannerOverlayNotification.Kind.PARTIAL, note1!!.kind)
        assertEquals(listOf("张三"), note1.succeededLabels)
        assertEquals(1, note1.failedSummaries.size)
        assertTrue(note1.failedSummaries[0].contains("李四"))
        assertTrue(note1.failedSummaries[0].contains("51203") || note1.failedSummaries[0].contains("过期"))
        assertEquals(1, note1.sessionSucceededCount)
        assertEquals(2, note1.sessionTotalCount)

        // 点击顶部状态胶囊可随时回看本轮已成功名单
        vm.dismissScannerOverlayNotification()
        assertNull(vm.uiState.value.scannerOverlayNotification)
        vm.presentScannerSessionStatusNotification()
        val statusNote = vm.uiState.value.scannerOverlayNotification
        assertNotNull(statusNote)
        assertEquals(ScannerOverlayNotification.Kind.INFO, statusNote!!.kind)
        assertEquals(listOf("张三"), statusNote.succeededLabels)

        val aCallsAfterScan1 = authCalls["Bearer tok-a"]?.get() ?: 0
        val bCallsAfterScan1 = authCalls["Bearer tok-b"]?.get() ?: 0
        assertEquals(2, aCallsAfterScan1)
        assertEquals(1, bCallsAfterScan1)

        // 第 2 次再扫同一码：张三零请求，仅提交李四
        allowBToSucceed.set(true)
        vm.handleContinuousScannerQr(qr1)
        waitUntil { !vm.uiState.value.isCheckingIn }

        assertEquals(aCallsAfterScan1, authCalls["Bearer tok-a"]?.get() ?: 0)
        assertEquals(bCallsAfterScan1 + 2, authCalls["Bearer tok-b"]?.get() ?: 0)

        val state2 = vm.uiState.value
        assertEquals(setOf("acc-a", "acc-b"), state2.scannerSessionSucceededAccountIds)
        assertEquals(2, state2.scannerSessionSucceededCount)
        assertEquals(0, state2.scannerSessionRemainingCount)
        assertTrue(state2.allScannerSessionAccountsSucceeded)
        assertEquals(2, state2.results.size)
        assertTrue(state2.results.all { it.state.isSuccessLike })

        val note2 = state2.scannerOverlayNotification
        assertNotNull(note2)
        assertEquals(ScannerOverlayNotification.Kind.SUCCESS, note2!!.kind)
        assertEquals(listOf("李四"), note2.succeededLabels)
        assertTrue(note2.failedSummaries.isEmpty())

        // 第 3 次（全员已成功）：扫同码与刷新码均零请求
        val aCallsBeforeScan3 = authCalls["Bearer tok-a"]?.get() ?: 0
        val bCallsBeforeScan3 = authCalls["Bearer tok-b"]?.get() ?: 0
        vm.handleContinuousScannerQr(qr1)
        assertFalse(vm.uiState.value.isCheckingIn)
        assertEquals(aCallsBeforeScan3, authCalls["Bearer tok-a"]?.get() ?: 0)
        assertEquals(bCallsBeforeScan3, authCalls["Bearer tok-b"]?.get() ?: 0)

        val note3 = vm.uiState.value.scannerOverlayNotification
        assertNotNull(note3)
        assertEquals(ScannerOverlayNotification.Kind.SUCCESS, note3!!.kind)
        assertEquals("本轮所选账号已全部签到成功", note3.title)
        assertEquals(listOf("张三", "李四"), note3.succeededLabels)

        vm.handleContinuousScannerQr("https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=scan2&t=1763900010&s=sig2")
        assertFalse(vm.uiState.value.isCheckingIn)
        assertEquals(aCallsBeforeScan3, authCalls["Bearer tok-a"]?.get() ?: 0)
        assertEquals(bCallsBeforeScan3, authCalls["Bearer tok-b"]?.get() ?: 0)

        assertEquals(2, vm.uiState.value.history.size)
    }

    @Test
    fun continuousScanDeduplicatorSuppressesSteadySameCodeAndAllowsRotationOrReEntry() {
        val sec = 1_000_000_000L
        val dedup = ContinuousScanDeduplicator(
            absenceResetNanoseconds = 1_200_000_000L,
            minRetriggerNanoseconds = 2_000_000_000L,
        )

        assertTrue(dedup.shouldDeliverLiveScan("qr1", now = 0L, isBusy = false))
        assertFalse(dedup.shouldDeliverLiveScan("qr1", now = 200_000_000L, isBusy = true))
        assertFalse(dedup.shouldDeliverLiveScan("qr2", now = 700_000_000L, isBusy = true))
        assertEquals("qr1", dedup.lastDeliveredCode)

        var t = 800_000_000L
        repeat(40) {
            assertFalse(dedup.shouldDeliverLiveScan("qr1", now = t, isBusy = false))
            t += 150_000_000L
        }

        val rotateAt = t + 100_000_000L
        assertTrue(dedup.shouldDeliverLiveScan("qr2", now = rotateAt, isBusy = false))
        assertFalse(dedup.shouldDeliverLiveScan("qr2", now = rotateAt + 400_000_000L, isBusy = false))

        val reenterAt = rotateAt + 2_500_000_000L
        assertTrue(dedup.shouldDeliverLiveScan("qr2", now = reenterAt, isBusy = false))
        assertFalse(dedup.shouldDeliverLiveScan("qr2", now = reenterAt + 150_000_000L, isBusy = false))

        dedup.recordManualDelivery("qr-photo", now = reenterAt + sec)
        assertEquals("qr-photo", dedup.lastDeliveredCode)
        assertFalse(dedup.shouldDeliverLiveScan("qr-photo", now = reenterAt + sec + 200_000_000L, isBusy = false))

        dedup.reset()
        assertNull(dedup.lastDeliveredCode)
        assertTrue(dedup.shouldDeliverLiveScan("qr-photo", now = reenterAt + 2 * sec, isBusy = false))
    }

    // ------------------------------------------------------------------ 2. 会话关闭重开隔离与账号池不变性

    @Test
    fun endAndBeginScannerSessionResetsWithoutMutatingAccountPoolAndIsolatesInFlightSession(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val useGate = AtomicBoolean(false)
        val authCalls = ConcurrentHashMap<String, AtomicInteger>()

        val engine = makeMockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            authCalls.computeIfAbsent(auth) { AtomicInteger(0) }.incrementAndGet()
            if (useGate.get()) {
                gate.await()
            }
            MockReply(200, """{"code":0,"msg":"签到成功"}""")
        }

        val vm = makeViewModel(engine)
        vm.addOrUpdateAccount(makeAccount(id = "acc-a", label = "甲同学", bearer = "tok-a"))
        vm.addOrUpdateAccount(makeAccount(id = "acc-b", label = "乙同学", bearer = "tok-b"))

        // 会话 1 成功
        vm.openScanner()
        vm.handleContinuousScannerQr("lessonId=3030")
        waitUntil { !vm.uiState.value.isCheckingIn }
        assertEquals(setOf("acc-a", "acc-b"), vm.uiState.value.scannerSessionSucceededAccountIds)
        assertTrue(vm.uiState.value.accounts.all { it.enabled })
        assertEquals(setOf("acc-a", "acc-b"), vm.uiState.value.selectedAccountIds)

        // 关闭并携带打开手动粘贴标志
        vm.closeScanner(openManualPaste = true)
        assertFalse(vm.uiState.value.showScanner)
        assertFalse(vm.uiState.value.isScannerSessionActive)
        assertTrue(vm.uiState.value.pendingOpenPasteAfterScanner)
        assertTrue(vm.uiState.value.scannerSessionSucceededAccountIds.isEmpty())
        vm.consumePendingOpenPasteAfterScanner()
        assertFalse(vm.uiState.value.pendingOpenPasteAfterScanner)

        // 会话 2 在进行中时立即关闭并重开会话 3 -> 会话 2 延迟完成不得污染会话 3
        useGate.set(true)
        vm.beginScannerSession()
        vm.handleContinuousScannerQr("lessonId=8201")
        assertTrue(vm.uiState.value.isCheckingIn)

        vm.endScannerSession()
        vm.beginScannerSession()
        gate.complete(Unit)
        waitUntil { !vm.uiState.value.isCheckingIn }

        assertTrue(vm.uiState.value.isScannerSessionActive)
        assertTrue(
            "旧扫码会话延迟完成绝不能污染新扫码会话已成功禁用名单",
            vm.uiState.value.scannerSessionSucceededAccountIds.isEmpty(),
        )
        assertNull(
            "旧扫码会话延迟完成绝不能覆盖新扫码会话悬浮通知",
            vm.uiState.value.scannerOverlayNotification,
        )
    }

    // ------------------------------------------------------------------ 3. 无效码拦截与 currentTicket 保留 + 演练不禁用

    @Test
    fun continuousScannerPreservesCurrentTicketOnNoOpAndDryRunDoesNotDisableAccounts(): Unit = runBlocking {
        val requestCount = AtomicInteger(0)
        val engine = makeMockEngine { _ ->
            requestCount.incrementAndGet()
            MockReply(200, """{"code":0,"msg":"签到成功"}""")
        }

        val vm = makeViewModel(engine)
        vm.addOrUpdateAccount(makeAccount(id = "acc-1", label = "账号1", bearer = "tok-1"))
        vm.beginScannerSession()

        // 1) 初始空态下各类非法码拦截：零请求 + WARNING
        vm.handleContinuousScannerQr("   \n\t ")
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals(0, requestCount.get())

        vm.handleContinuousScannerQr("https://www.yuketang.cn/v2/web/login?scene=xyz999")
        assertEquals(TicketKind.LOGIN, vm.uiState.value.currentTicket?.kind)
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals(0, requestCount.get())

        vm.handleContinuousScannerQr("random-non-checkin-qr-payload")
        assertEquals(TicketKind.UNKNOWN, vm.uiState.value.currentTicket?.kind)
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals(0, requestCount.get())

        vm.handleContinuousScannerQr("https://evil.example/api/v3/lesson/check-in/dynamic-qr-code?c=abc&t=1763900000&s=sig")
        assertFalse(vm.isCurrentTicketHostTrusted())
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals(0, requestCount.get())

        // 2) 演练模式：零请求、INFO 通知、绝不加入本轮成功禁用名单、写入 dryRun 历史
        vm.setDryRun(true)
        vm.handleContinuousScannerQr("https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=dry1&t=1763900000&s=sig1")
        waitUntil { !vm.uiState.value.isCheckingIn }
        assertEquals(0, requestCount.get())
        assertEquals(ScannerOverlayNotification.Kind.INFO, vm.uiState.value.scannerOverlayNotification?.kind)
        assertTrue(vm.uiState.value.scannerSessionSucceededAccountIds.isEmpty())
        assertEquals(1, vm.uiState.value.history.size)
        assertTrue(vm.uiState.value.history.first().dryRun)

        // 3) 关闭演练执行一次真实签到成功（lessonId=8102）
        vm.setDryRun(false)
        vm.handleContinuousScannerQr("lessonId=8102")
        waitUntil { !vm.uiState.value.isCheckingIn }
        assertEquals(1, requestCount.get())
        assertEquals("8102", vm.uiState.value.currentTicket?.lessonId)
        assertEquals("8102", vm.uiState.value.lastBatchTicket?.lessonId)
        assertTrue(vm.uiState.value.allScannerSessionAccountsSucceeded)

        // 4) 全员成功后扫新码 / 无关码 / 登录码 / 非受信任码：零请求且严格保留 currentTicket(8102)
        val reqsBeforeNoOp = requestCount.get()
        vm.handleContinuousScannerQr("lessonId=8103")
        assertEquals("8102", vm.uiState.value.currentTicket?.lessonId)

        vm.handleContinuousScannerQr("random-poster-qr")
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals("8102", vm.uiState.value.currentTicket?.lessonId)

        vm.handleContinuousScannerQr("https://www.yuketang.cn/v2/web/login?scene=abc")
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals("8102", vm.uiState.value.currentTicket?.lessonId)

        vm.handleContinuousScannerQr("https://evil.example/api/v3/lesson/checkin?c=x&t=1763900000&s=y")
        assertEquals(ScannerOverlayNotification.Kind.WARNING, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals("8102", vm.uiState.value.currentTicket?.lessonId)
        assertEquals(reqsBeforeNoOp, requestCount.get())
    }

    // ------------------------------------------------------------------ 4. 取消签到持久化已完成部分结果

    @Test
    fun cancelCheckInPersistsPartialResultsInScannerAndNormalModes(): Unit = runBlocking {
        val slowGate = CompletableDeferred<Unit>()
        val engine = makeMockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            if (auth == "Bearer tok-slow") {
                slowGate.await()
            }
            MockReply(200, """{"code":0,"msg":"签到成功"}""")
        }

        val vm = makeViewModel(engine)
        vm.addOrUpdateAccount(makeAccount(id = "acc-fast", label = "先完成账号", bearer = "tok-fast"))
        vm.addOrUpdateAccount(makeAccount(id = "acc-slow", label = "后完成账号", bearer = "tok-slow"))

        // 扫码会话中途取消
        vm.beginScannerSession()
        vm.handleContinuousScannerQr("lessonId=9020")
        waitUntil { vm.uiState.value.checkInCompletedCount >= 1 }
        assertTrue(vm.uiState.value.isCheckingIn)

        vm.cancelCheckIn()
        assertFalse(vm.uiState.value.isCheckingIn)
        assertEquals(1, vm.uiState.value.history.size)
        assertEquals(listOf("acc-fast"), vm.uiState.value.history.first().results.map { it.accountId })
        assertEquals(1, vm.uiState.value.history.first().succeededCount)
        assertEquals(ScannerOverlayNotification.Kind.INFO, vm.uiState.value.scannerOverlayNotification?.kind)
        assertEquals(listOf("先完成账号"), vm.uiState.value.scannerOverlayNotification?.succeededLabels)

        // 普通模式中途取消
        vm.endScannerSession()
        vm.applyQrInput("lessonId=9021")
        vm.startCheckIn()
        waitUntil { vm.uiState.value.checkInCompletedCount >= 1 }
        assertTrue(vm.uiState.value.isCheckingIn)

        vm.cancelCheckIn()
        assertFalse(vm.uiState.value.isCheckingIn)
        assertEquals("已取消签到", vm.uiState.value.toastMessage)
        assertEquals(2, vm.uiState.value.history.size)
        assertEquals("9021", vm.uiState.value.history.first().ticketLessonId)
        assertEquals(listOf("acc-fast"), vm.uiState.value.history.first().results.map { it.accountId })
        slowGate.complete(Unit)
    }

    // ------------------------------------------------------------------ 5. Stale Bearer 清理与自定义标签保护

    @Test
    fun staleBearerClearedOnCookieFallbackAndCustomLabelPreservedOnFetchMe(): Unit = runBlocking {
        val seenAuths = CopyOnWriteArrayList<String?>()
        val engine = makeMockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization]
            seenAuths.add(auth)
            if (auth != null) {
                return@makeMockEngine MockReply(401, """{"code":401,"msg":"登录已过期"}""")
            }
            when (request.url.encodedPath) {
                "/api/v3/classroom/on-lesson-upcoming-exam" -> MockReply(
                    200,
                    """{"code":0,"msg":"","data":{"onLessonClassrooms":[{"lessonId":"9001","classroomId":"7001","courseName":"数据结构"}]}}""",
                )
                "/api/v3/lesson/checkin" -> MockReply(200, """{"code":0,"msg":"签到成功"}""")
                "/api/v3/user/basic-info" -> MockReply(
                    200,
                    """{"code":0,"msg":"OK","data":{"id":"u-999","name":"服务端实名"}}""",
                )
                else -> MockReply(404, """{"code":40400}""")
            }
        }

        val store = InMemoryAccountStore()
        val vm = makeViewModel(engine, accountStore = store)

        // A) 签到 discover 遇过期 Bearer -> 自动纯 Cookie 回退并真正清空持久化 bearer
        vm.addOrUpdateAccount(
            makeAccount(
                id = "acc-stale-discover",
                label = "自定义备注A",
                bearer = "stale-jwt-1",
                sessionId = "valid-web-sid-1",
                csrfToken = "valid-web-csrf-1",
            ),
        )
        vm.applyQrInput("c=dyn1&t=1763900000&s=sig1")
        vm.startCheckIn()
        waitUntil { !vm.uiState.value.isCheckingIn }

        assertEquals(SignState.SUCCESS, vm.uiState.value.results.first().state)
        val afterCheckIn = vm.uiState.value.accounts.first { it.id == "acc-stale-discover" }
        assertNull("签到纯 Cookie 回退成功后必须清空过期 bearer", afterCheckIn.bearer)
        assertEquals("valid-web-sid-1", afterCheckIn.sessionId)
        assertNotNull(afterCheckIn.lastOkAt)
        assertNull(store.load().first { it.id == "acc-stale-discover" }.bearer)

        // B) verifyAccount (fetchMe)：自定义标签保持不变，占位标签升级为真实姓名，且清空过期 bearer
        vm.addOrUpdateAccount(
            makeAccount(
                id = "acc-custom",
                label = "我的主力号",
                bearer = "stale-verify-jwt",
                sessionId = "valid-verify-sid",
                lastOkAt = 5_000_000_000_000L, // 极大时间戳用于验证单调不回退
            ),
        )
        vm.addOrUpdateAccount(
            makeAccount(
                id = "acc-placeholder",
                label = "雨课堂用户(1234)",
                bearer = null,
                sessionId = "valid-placeholder-sid",
            ),
        )

        vm.verifyAccount("acc-custom")
        waitUntil { "acc-custom" !in vm.uiState.value.verifyingAccountIds }
        val verifiedCustom = vm.uiState.value.accounts.first { it.id == "acc-custom" }
        assertEquals("自定义标签绝不能被 fetchMe 覆盖", "我的主力号", verifiedCustom.label)
        assertNull("fetchMe 纯 Cookie 回退成功后必须清空过期 bearer", verifiedCustom.bearer)
        assertEquals("u-999", verifiedCustom.userId)
        assertEquals(5_000_000_000_000L, verifiedCustom.lastOkAt)
        assertEquals("验证通过：服务端实名", vm.uiState.value.toastMessage)

        vm.verifyAccount("acc-placeholder")
        waitUntil { "acc-placeholder" !in vm.uiState.value.verifyingAccountIds }
        val verifiedPlaceholder = vm.uiState.value.accounts.first { it.id == "acc-placeholder" }
        assertEquals("占位标签应升级为服务端实名", "服务端实名", verifiedPlaceholder.label)
        assertEquals("u-999", verifiedPlaceholder.userId)
        assertNotNull(verifiedPlaceholder.lastOkAt)

        // C) updateSessionPreservingEnabled 绝不复活已删除账号、绝不修改 enabled
        vm.toggleAccountEnabled("acc-placeholder", false)
        store.updateSessionPreservingEnabled(
            updated = verifiedPlaceholder.copy(enabled = true, userId = "u-1000"),
            verifiedName = "另一名字",
        )
        val disabledAfterMerge = store.load().first { it.id == "acc-placeholder" }
        assertFalse(disabledAfterMerge.enabled)
        assertEquals("u-1000", disabledAfterMerge.userId)

        vm.deleteAccount("acc-placeholder")
        assertNull(store.updateSessionPreservingEnabled(verifiedPlaceholder))
        assertTrue(store.load().none { it.id == "acc-placeholder" })
    }

    // ------------------------------------------------------------------ 6. 账号多选与 enabled 独立性、凭据清洗、自动签到与重试

    @Test
    fun accountSelectionIndependenceSanitizationApplyQrInputAndRetryFailed(): Unit = runBlocking {
        val shouldFailAcc2 = AtomicBoolean(true)
        val capturedCalls = CopyOnWriteArrayList<Pair<String, String>>()

        val engine = makeMockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            val body = bodyOf(request)
            capturedCalls.add(auth to body)
            if (auth == "Bearer tok-2" && shouldFailAcc2.get()) {
                MockReply(200, """{"code":40002,"msg":"临时拒绝"}""")
            } else {
                MockReply(200, """{"code":0,"msg":"签到成功"}""")
            }
        }

        val vm = makeViewModel(engine)

        // 1) addOrUpdateAccount 自动运行 CredentialSanitizer
        vm.addOrUpdateAccount(
            makeAccount(
                id = "acc-1",
                label = "账号1",
                host = "https://WWW.YUKETANG.CN/v2/web/index",
                bearer = "Authorization: Bearer tok-1",
                sessionId = "sessionid=sid-clean-1; csrftoken=csrf-clean-1; Path=/",
                csrfToken = null,
            ),
        )
        val sanitized1 = vm.uiState.value.accounts.first { it.id == "acc-1" }
        assertEquals("www.yuketang.cn", sanitized1.host)
        assertEquals("https", sanitized1.scheme)
        assertEquals("tok-1", sanitized1.bearer)
        assertEquals("sid-clean-1", sanitized1.sessionId)
        assertEquals("csrf-clean-1", sanitized1.csrfToken)

        vm.savePhoneLoggedInAccount(makeAccount(id = "acc-2", label = "账号2", bearer = "tok-2"))
        vm.addOrUpdateAccount(makeAccount(id = "acc-disabled", label = "停用账号", bearer = "tok-disabled", enabled = false))

        // 2) 多选与 enabled 严格独立
        assertEquals(setOf("acc-1", "acc-2"), vm.uiState.value.selectedAccountIds)
        vm.toggleAccountSelection("acc-disabled")
        assertFalse("停用账号不能被勾选", "acc-disabled" in vm.uiState.value.selectedAccountIds)

        vm.toggleAccountSelection("acc-1")
        assertEquals(setOf("acc-2"), vm.uiState.value.selectedAccountIds)
        assertTrue("取消勾选绝不得修改 Account.enabled", vm.uiState.value.accounts.first { it.id == "acc-1" }.enabled)

        vm.toggleSelectAllEnabled()
        assertEquals(setOf("acc-1", "acc-2"), vm.uiState.value.selectedAccountIds)
        vm.toggleSelectAllEnabled()
        assertTrue(vm.uiState.value.selectedAccountIds.isEmpty())
        vm.toggleSelectAllEnabled()
        assertEquals(setOf("acc-1", "acc-2"), vm.uiState.value.selectedAccountIds)

        // 3) applyQrInput(autoStartCheckIn = true) 拦截非受信任/登录/未知码
        vm.applyQrInput("https://www.yuketang.cn/v/index/qrconnect?qrContent=login-demo", autoStartCheckIn = true)
        assertFalse(vm.uiState.value.isCheckingIn)
        assertTrue(capturedCalls.isEmpty())

        vm.applyQrInput("https://evil.example/steal?c=x&t=1763900000&s=y&lessonId=7070", autoStartCheckIn = true)
        assertFalse(vm.isCurrentTicketHostTrusted())
        assertFalse(vm.uiState.value.isCheckingIn)
        assertTrue(capturedCalls.isEmpty())

        vm.applyQrInput("http://www.yuketang.cn/api/v3/lesson/checkin?c=x&t=1763900000&s=y&lessonId=7071", autoStartCheckIn = true)
        assertFalse(vm.isCurrentTicketHostTrusted())
        assertFalse(vm.uiState.value.isCheckingIn)
        assertTrue(capturedCalls.isEmpty())

        // 4) Ticket A(1111) 自动签到：acc-1 成功、acc-2 失败 -> 失败 Toast 含具体诊断原因
        vm.applyQrInput("lessonId=1111", autoStartCheckIn = true)
        waitUntil { !vm.uiState.value.isCheckingIn }
        assertEquals(SignState.SUCCESS, vm.uiState.value.results.first { it.accountId == "acc-1" }.state)
        assertEquals(SignState.FAILED, vm.uiState.value.results.first { it.accountId == "acc-2" }.state)
        assertTrue(vm.uiState.value.toastIsError)
        assertTrue(vm.uiState.value.toastMessage.orEmpty().contains("签到失败（1/2）"))
        assertTrue(vm.uiState.value.toastMessage.orEmpty().contains("临时拒绝"))

        // 5) 切换 Ticket B(2222) 并打开 dryRun -> retryFailed 严格绑定 Ticket A(1111) 且强制真实提交
        vm.applyQrInput("lessonId=2222", autoStartCheckIn = false)
        vm.setDryRun(true)
        shouldFailAcc2.set(false)
        capturedCalls.clear()

        vm.retryFailed()
        waitUntil { !vm.uiState.value.isCheckingIn }

        assertEquals("2222", vm.uiState.value.currentTicket?.lessonId)
        assertTrue("retryFailed 不得修改全局 dryRun", vm.uiState.value.dryRun)
        assertEquals(SignState.SUCCESS, vm.uiState.value.results.first { it.accountId == "acc-2" }.state)
        assertEquals(1, capturedCalls.size)
        assertEquals("Bearer tok-2", capturedCalls.first().first)
        assertTrue(capturedCalls.first().second.contains("1111"))

        // Tab 切换与 clearCurrentTicket
        vm.selectTab(NavTab.RESULTS)
        assertEquals(NavTab.RESULTS, vm.uiState.value.selectedTab)
        vm.clearCurrentTicket()
        assertNull(vm.uiState.value.currentTicket)
    }

    // ------------------------------------------------------------------ 7. 历史持久化、上限、损坏恢复、脱敏与 3 种 JSON 导出

    @Test
    fun fileHistoryStoreCrudCapCorruptFallbackRedactionAndAllThreeSanitizedExports(): Unit = runBlocking {
        val historyFile = File(tempDir, "raincheck/checkin_history.json")
        val reportsDir = File(tempDir, "reports")

        val engine = makeMockEngine { request ->
            if (request.url.encodedPath == "/api/v3/app/scan") {
                MockReply(
                    200,
                    """{"code":51203,"msg":"动态二维码已过期","debug":"sessionid=SECRET_SNIPPET_SID_333"}""",
                )
            } else {
                MockReply(
                    200,
                    """{"code":0,"msg":"签到成功","note":"Bearer SECRET_SNIPPET_BEARER_888"}""",
                    headers = listOf("set-auth" to "Bearer SECRET_ROTATED_HIST_999"),
                )
            }
        }

        val accountStore = InMemoryAccountStore()
        val vm = makeViewModel(
            engine = engine,
            accountStore = accountStore,
            historyStore = FileCheckInHistoryStore(historyFile),
            reportsDir = reportsDir,
        )
        vm.addOrUpdateAccount(
            makeAccount(
                id = "hist-acc-1",
                label = "测试同学",
                bearer = "SECRET_ACC_BEARER_111",
                sessionId = "SECRET_ACC_SID_222",
                csrfToken = "SECRET_ACC_CSRF_333",
            ),
        )

        // 批次 1：课堂码成功
        vm.applyQrInput("lessonId=7001")
        vm.startCheckIn()
        waitUntil { !vm.uiState.value.isCheckingIn }

        // 批次 2：带敏感 URL 参数的动态码失败
        vm.applyQrInput("https://www.yuketang.cn/api/v3/lesson/check-in/dynamic-qr-code?c=dyn2&t=1763900000&s=sig2&lessonId=7002&token=SECRET_URL_TOK_555")
        vm.startCheckIn()
        waitUntil { !vm.uiState.value.isCheckingIn }

        assertEquals(2, vm.uiState.value.history.size)
        val latest = vm.uiState.value.history[0]
        val older = vm.uiState.value.history[1]
        assertEquals("7002", latest.ticketLessonId)
        assertEquals("7001", older.ticketLessonId)
        assertTrue(latest.ticketRaw.contains("token=[REDACTED]"))
        assertFalse(latest.ticketRaw.contains("SECRET_URL_TOK_555"))

        // 验证落盘 JSON 零凭据泄露
        val diskText = historyFile.readText(Charsets.UTF_8)
        val forbiddenSecrets = listOf(
            "SECRET_ACC_BEARER_111",
            "SECRET_ACC_SID_222",
            "SECRET_ACC_CSRF_333",
            "SECRET_ROTATED_HIST_999",
            "SECRET_SNIPPET_BEARER_888",
            "SECRET_SNIPPET_SID_333",
            "SECRET_URL_TOK_555",
        )
        for (secret in forbiddenSecrets) {
            assertFalse("历史文件绝不能包含明文凭据 $secret", diskText.contains(secret))
        }
        val parsedDiskArray = Json.parseToJsonElement(diskText).jsonArray
        assertEquals(2, parsedDiskArray.size)
        for (entryEl in parsedDiskArray) {
            val resArr = entryEl.jsonObject["results"]!!.jsonArray
            for (resEl in resArr) {
                val obj: JsonObject = resEl.jsonObject
                for (forbiddenKey in listOf("refreshedAccount", "bearer", "sessionId", "csrfToken")) {
                    assertFalse("SignResult JSON 绝不能包含键 $forbiddenKey", forbiddenKey in obj)
                }
            }
        }

        // 冷启动重载
        val reloadedVm = makeViewModel(
            engine = engine,
            accountStore = accountStore,
            historyStore = FileCheckInHistoryStore(historyFile),
            reportsDir = reportsDir,
        )
        assertEquals(listOf(latest.id, older.id), reloadedVm.uiState.value.history.map { it.id })

        // 3 种脱敏 JSON 导出格式校验（通过 ViewModel + ReportExporter）
        val isoRegex = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$""")

        // 导出 1：当前批次 ExportReport
        vm.exportCurrentBatch()
        waitUntil { vm.uiState.value.pendingShareFile != null }
        val batchFile = vm.uiState.value.pendingShareFile!!
        vm.consumePendingShareFile()
        assertNull(vm.uiState.value.pendingShareFile)
        assertTrue(batchFile.name.startsWith("raincheck-report-"))
        val batchText = batchFile.readText(Charsets.UTF_8)
        for (secret in forbiddenSecrets) assertFalse(batchText.contains(secret))
        val decodedBatch = strictJson.decodeFromString(ExportReport.serializer(), batchText)
        assertTrue("exportedAt 应为 ISO-8601 UTC: ${decodedBatch.exportedAt}", isoRegex.matches(decodedBatch.exportedAt))
        assertEquals(false, decodedBatch.dryRun)
        assertEquals(1, decodedBatch.results.size)

        // 导出 2：单条历史 HistoryEntryExportReport
        reloadedVm.exportHistoryEntry(latest)
        waitUntil { reloadedVm.uiState.value.pendingShareFile != null }
        val singleFile = reloadedVm.uiState.value.pendingShareFile!!
        reloadedVm.consumePendingShareFile()
        assertTrue(singleFile.name.startsWith("raincheck-history-${latest.createdAtMs}-"))
        val singleText = singleFile.readText(Charsets.UTF_8)
        for (secret in forbiddenSecrets) assertFalse(singleText.contains(secret))
        val decodedSingle = strictJson.decodeFromString(HistoryEntryExportReport.serializer(), singleText)
        assertTrue(isoRegex.matches(decodedSingle.exportedAt))
        assertEquals(latest.id, decodedSingle.entry.id)

        // 导出 3：全量历史 HistoryExportReport
        reloadedVm.exportAllHistory()
        waitUntil { reloadedVm.uiState.value.pendingShareFile != null }
        val allFile = reloadedVm.uiState.value.pendingShareFile!!
        reloadedVm.consumePendingShareFile()
        assertTrue(allFile.name.startsWith("raincheck-history-all-"))
        val allText = allFile.readText(Charsets.UTF_8)
        for (secret in forbiddenSecrets) assertFalse(allText.contains(secret))
        val decodedAll = strictJson.decodeFromString(HistoryExportReport.serializer(), allText)
        assertTrue(isoRegex.matches(decodedAll.exportedAt))
        assertEquals(2, decodedAll.totalEntries)
        assertEquals(listOf(latest.id, older.id), decodedAll.entries.map { it.id })

        // ReportExporter 缓存上限清理（最多保留 20 份）
        val pruneDir = File(tempDir, "prune-reports")
        repeat(25) { idx ->
            ReportExporter.exportCurrentBatchToDir(
                reportsDir = pruneDir,
                ticketSummary = "batch-$idx",
                dryRun = true,
                results = emptyList(),
                exportedAtMs = 1_760_000_000_000L + idx,
            )
        }
        val remainingReports = pruneDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
        assertEquals(ReportExporter.MAX_CACHED_REPORTS, remainingReports.size)

        // 删除当前单条结果 + 单条/全量删除历史 + 持久化校验
        val currentResultId = vm.uiState.value.results.first().id
        vm.deleteResult(currentResultId)
        assertTrue(vm.uiState.value.results.isEmpty())
        assertNull(vm.uiState.value.lastBatchTicket)

        reloadedVm.deleteHistoryEntry(latest.id)
        assertEquals(listOf(older.id), reloadedVm.uiState.value.history.map { it.id })
        assertEquals(listOf(older.id), FileCheckInHistoryStore(historyFile).load().map { it.id })

        reloadedVm.clearHistory()
        assertTrue(reloadedVm.uiState.value.history.isEmpty())
        assertTrue(FileCheckInHistoryStore(historyFile).load().isEmpty())

        // 文件存储上限（cap = 3）与损坏 JSON 优雅降级
        val cappedFile = File(tempDir, "raincheck/capped_history.json")
        val cappedStore = FileCheckInHistoryStore(cappedFile, maxEntries = 3)
        val entries = (1..5).map { idx ->
            CheckInHistoryEntry(
                id = "entry-$idx",
                createdAtMs = 1_700_000_000_000L + idx,
                ticketRaw = "lessonId=$idx",
                ticketKind = TicketKind.LESSON_ONLY,
                ticketSummary = "课堂签到 · $idx",
                ticketLessonId = "$idx",
                dryRun = false,
                results = emptyList(),
            )
        }
        cappedStore.save(entries)
        assertEquals(listOf("entry-1", "entry-2", "entry-3"), cappedStore.load().map { it.id })

        val corruptFile = File(tempDir, "raincheck/corrupt_history.json")
        corruptFile.parentFile?.mkdirs()
        corruptFile.writeText("{not-valid-json", Charsets.UTF_8)
        assertTrue(FileCheckInHistoryStore(corruptFile).load().isEmpty())
    }

    @Test
    fun toastAutoDismissRespectsNormalAndErrorDurations(): Unit = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        val engine = makeMockEngine { _ -> MockReply(200, """{"code":0}""") }
        val client = HttpClient(engine) { expectSuccess = false }
        val vm = RainCheckViewModel(
            profile = profile,
            accountStore = InMemoryAccountStore(),
            historyStore = InMemoryCheckInHistoryStore(),
            api = RainCheckApi(profile, client),
            ioDispatcher = testDispatcher,
        )

        // 普通 Toast 2.8s 自动消失
        vm.showToast("普通提示", isError = false)
        assertEquals("普通提示", vm.uiState.value.toastMessage)
        advanceTimeBy(2_700L)
        runCurrent()
        assertEquals("普通提示", vm.uiState.value.toastMessage)
        advanceTimeBy(200L)
        runCurrent()
        assertNull(vm.uiState.value.toastMessage)

        // 错误 Toast 4.5s 自动消失
        vm.showToast("错误提示", isError = true)
        assertEquals("错误提示", vm.uiState.value.toastMessage)
        assertTrue(vm.uiState.value.toastIsError)
        advanceTimeBy(4_400L)
        runCurrent()
        assertEquals("错误提示", vm.uiState.value.toastMessage)
        advanceTimeBy(200L)
        runCurrent()
        assertNull(vm.uiState.value.toastMessage)
        assertFalse(vm.uiState.value.toastIsError)
    }

    @Test
    fun exportCurrentBatchStripsEmbeddedRefreshedAccountAndDirtyAttempts() {
        val dirtyResult = SignResult(
            accountId = "acc-dirty",
            label = "脱敏账号",
            state = SignState.FAILED,
            message = "Authorization: Bearer LEAK_MSG_1 sessionid=LEAK_SID_2",
            strategy = "APP_SCAN_CHECKIN",
            host = "www.yuketang.cn",
            httpStatus = 401,
            businessCode = 401,
            elapsedMs = 25L,
            timestampMs = 1_763_900_000_000L,
            attempts = listOf(
                StrategyAttempt(
                    strategy = "APP_SCAN_CHECKIN",
                    httpStatus = 401,
                    code = 401,
                    message = "Bearer LEAK_ATTEMPT_3 csrftoken=LEAK_CSRF_4",
                    ok = false,
                    method = "POST",
                    url = "https://www.yuketang.cn/api/v3/app/scan?token=LEAK_URL_5",
                    rawSnippet = """{"bearer":"LEAK_JSON_6"}""",
                ),
            ),
            refreshedAccount = makeAccount(
                id = "acc-dirty",
                bearer = "LEAK_REFRESHED_BEARER_7",
                sessionId = "LEAK_REFRESHED_SID_8",
                csrfToken = "LEAK_REFRESHED_CSRF_9",
            ),
        )
        val encoded = ReportExporter.encodeCurrentBatchReport(
            ticketSummary = "https://www.yuketang.cn/sign?token=LEAK_SUM_10 sessionid=LEAK_SUM_11",
            dryRun = false,
            results = listOf(dirtyResult),
            exportedAtMs = 1_763_900_000_000L,
        )
        for (secret in listOf(
            "LEAK_MSG_1",
            "LEAK_SID_2",
            "LEAK_ATTEMPT_3",
            "LEAK_CSRF_4",
            "LEAK_URL_5",
            "LEAK_JSON_6",
            "LEAK_REFRESHED_BEARER_7",
            "LEAK_REFRESHED_SID_8",
            "LEAK_REFRESHED_CSRF_9",
            "LEAK_SUM_10",
            "LEAK_SUM_11",
            "refreshedAccount",
        )) {
            assertFalse("导出 JSON 绝不能包含敏感信息 $secret", encoded.contains(secret))
        }
        val decoded = strictJson.decodeFromString(ExportReport.serializer(), encoded)
        assertEquals("2025-11-23T12:13:20Z", decoded.exportedAt)
        assertEquals(1, decoded.results.size)
        assertNull(decoded.results.first().refreshedAccount)
    }

    @Test
    fun defaultRetryCountMatchesIosAndDismissOverlayGuardsStaleId(): Unit = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        val engine = makeMockEngine { _ -> MockReply(200, """{"code":0}""") }
        val client = HttpClient(engine) { expectSuccess = false }
        val account = makeAccount(id = "acc-retry", label = "对齐测试")
        val vm = RainCheckViewModel(
            profile = profile,
            accountStore = InMemoryAccountStore(listOf(account)),
            historyStore = InMemoryCheckInHistoryStore(),
            api = RainCheckApi(profile, client),
            ioDispatcher = testDispatcher,
        )

        // 默认重试次数与 iOS CheckInOptions.maxAttemptsPerStrategy = 3 对齐
        assertEquals(3, vm.uiState.value.retryCount)

        // 扫码页浮层按 ID 精确防竞态关闭：旧 ID 不可误关新浮层，匹配 ID 或 null 可正常关闭
        vm.openScanner()
        vm.presentScannerSessionStatusNotification()
        val firstNote = vm.uiState.value.scannerOverlayNotification
        assertNotNull(firstNote)

        vm.presentScannerSessionStatusNotification()
        val secondNote = vm.uiState.value.scannerOverlayNotification
        assertNotNull(secondNote)
        assertTrue(firstNote!!.id != secondNote!!.id)

        vm.dismissScannerOverlayNotification(expectedId = firstNote.id)
        assertEquals(secondNote.id, vm.uiState.value.scannerOverlayNotification?.id)

        vm.dismissScannerOverlayNotification(expectedId = secondNote.id)
        assertNull(vm.uiState.value.scannerOverlayNotification)
    }

    @Test
    fun verifyAllIncludesDisabledAndUnselectedAccountsAndSeparatesFailures(): Unit = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val release = CompletableDeferred<Unit>()
        val engine = makeMockEngine { request ->
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            requests.add(auth)
            when (auth) {
                "Bearer fresh" -> {
                    release.await()
                    MockReply(200, """{"code":0,"data":{"id":"user-1","name":"服务端姓名"}}""",
                        headers = listOf("set-auth" to "Bearer rotated"))
                }
                "Bearer disabled" -> MockReply(401, """{"code":40100,"msg":"登录态已失效"}""")
                else -> MockReply(503, """{"code":503,"msg":"服务暂不可用"}""")
            }
        }
        val store = InMemoryAccountStore(listOf(
            makeAccount("fresh", label = "主账号", bearer = "fresh", lastOkAt = System.currentTimeMillis()),
            makeAccount("disabled", bearer = "disabled", enabled = false),
            makeAccount("offline", bearer = "offline", lastOkAt = 123L),
            makeAccount("empty", bearer = null),
        ))
        val vm = makeViewModel(engine, store)
        vm.setAutoRenewalEnabled(false)
        vm.toggleAccountSelection("fresh")
        val selected = vm.uiState.value.selectedAccountIds
        vm.verifyAllAccounts()
        try {
            waitUntil { vm.uiState.value.verificationResults.size == 2 }
            val running = vm.uiState.value
            assertTrue(running.isVerifyingAllAccounts)
            assertFalse(running.isRenewingAccounts)
            assertEquals(3, running.verificationTotal)
            assertEquals(setOf("fresh"), running.verifyingAccountIds)
            vm.verifyAllAccounts()
            vm.verifyAccount("disabled")
            vm.renewAllAccounts()
            assertFalse(vm.uiState.value.isRenewingAccounts)
        } finally {
            release.complete(Unit)
        }
        waitUntil { !vm.uiState.value.isVerifyingAllAccounts }
        val state = vm.uiState.value
        assertEquals(listOf("Bearer disabled", "Bearer fresh", "Bearer offline"), requests.sorted())
        assertTrue(state.verifyingAccountIds.isEmpty())
        assertTrue(state.canStartCredentialBatch)
        assertEquals(selected, state.selectedAccountIds)
        assertNull(state.lastAutoRenewalAt)
        assertFalse(state.autoRenewalEnabled)
        assertEquals("验证完成，有效 1 · 失效 1 · 网络异常 1 · 无凭据 1", state.toastMessage)
        assertEquals(RenewalState.NETWORK_ERROR, state.verificationResults["offline"])
        val saved = store.load().associateBy { it.id }
        assertEquals("主账号", saved.getValue("fresh").label)
        assertEquals("rotated", saved.getValue("fresh").bearer)
        assertEquals("user-1", saved.getValue("fresh").userId)
        assertFalse(saved.getValue("disabled").enabled)
        assertTrue(saved.getValue("disabled").isAuthInvalidated)
        assertFalse(saved.getValue("offline").isAuthInvalidated)
        assertEquals(123L, saved.getValue("offline").lastOkAt)
        assertEquals("offline", saved.getValue("offline").bearer)
        assertTrue(state.history.isEmpty())
    }

    @Test
    fun verifyAllDiscardsResponsesForRemovedOrReplacedSessions(): Unit = runBlocking {
        val release = CompletableDeferred<Unit>()
        val started = AtomicInteger()
        val engine = makeMockEngine { request ->
            started.incrementAndGet()
            release.await()
            if (request.headers[HttpHeaders.Authorization] == "Bearer old-invalid") {
                MockReply(401, """{"code":40100,"msg":"登录态已失效"}""")
            } else {
                MockReply(200, """{"code":0,"data":{"id":"old-user"}}""",
                    headers = listOf("set-auth" to "Bearer old-response"))
            }
        }
        val store = InMemoryAccountStore(listOf(
            makeAccount("replaced", bearer = "old"),
            makeAccount("removed"),
            makeAccount("changed", bearer = "old-invalid"),
        ))
        val vm = makeViewModel(engine, store)
        vm.verifyAllAccounts()
        try {
            waitUntil { started.get() == 3 }
            vm.deleteAccount("removed")
            vm.addOrUpdateAccount(makeAccount("replaced", bearer = "new"))
            vm.addOrUpdateAccount(makeAccount("changed", bearer = "new-valid"))
        } finally {
            release.complete(Unit)
        }
        waitUntil { !vm.uiState.value.isVerifyingAllAccounts }
        assertEquals(listOf("new", "new-valid"), store.load().map { it.bearer })
        assertTrue(store.load().all { it.userId == null && !it.isAuthInvalidated })
        assertTrue(vm.uiState.value.verificationResults.isEmpty())
        assertTrue(vm.uiState.value.verifyingAccountIds.isEmpty())
        assertTrue(vm.uiState.value.toastMessage.orEmpty().contains("已跳过 3"))
    }

    @Test
    fun verifyAllCanRecoverADisabledAccountWithoutEnablingIt(): Unit = runBlocking {
        val requests = AtomicInteger()
        val engine = makeMockEngine {
            if (requests.incrementAndGet() == 1) {
                MockReply(503, """{"code":503,"msg":"服务暂不可用"}""")
            } else {
                MockReply(200, """{"code":0,"data":{"id":"user-2"}}""")
            }
        }
        val disabled = makeAccount("disabled", enabled = false, bearer = null, sessionId = "saved-session")
            .copy(lastRenewalError = "上次登录失效")
        val store = InMemoryAccountStore(listOf(disabled))
        val vm = makeViewModel(engine, store)
        vm.verifyAllAccounts()
        waitUntil { !vm.uiState.value.isVerifyingAllAccounts }
        assertEquals(disabled, store.load().single())
        assertEquals(RenewalState.NETWORK_ERROR, vm.uiState.value.verificationResults["disabled"])

        vm.verifyAllAccounts()
        waitUntil { !vm.uiState.value.isVerifyingAllAccounts }
        assertEquals(2, requests.get())
        assertEquals("验证完成，有效 1", vm.uiState.value.toastMessage)
        assertEquals(RenewalState.RENEWED, vm.uiState.value.verificationResults["disabled"])
        assertTrue(vm.uiState.value.selectedAccountIds.isEmpty())
        val saved = store.load().single()
        assertFalse(saved.enabled)
        assertFalse(saved.isAuthInvalidated)
        assertNotNull(saved.lastOkAt)
    }

    @Test
    fun verifyAllWithoutCredentialsMakesNoRequests() {
        val engine = makeMockEngine { error("不应发起网络请求") }
        val vm = makeViewModel(engine)
        vm.verifyAllAccounts()
        assertTrue(vm.uiState.value.canStartCredentialBatch)
        vm.addOrUpdateAccount(makeAccount("empty", bearer = null))
        vm.verifyAllAccounts()
        assertEquals("没有可验证的账号凭据", vm.uiState.value.toastMessage)
        assertTrue(vm.uiState.value.canStartCredentialBatch)
        assertTrue(engine.requestHistory.isEmpty())
    }

    @Test
    fun autoRenewalRotatesCredentialsMarksExpiredSyncsSchedulerAndRespectsPause(): Unit = runBlocking {
        val requests = AtomicInteger(0)
        val engine = makeMockEngine { request ->
            requests.incrementAndGet()
            val auth = request.headers[HttpHeaders.Authorization].orEmpty()
            if (auth.contains("tok-expired")) {
                MockReply(401, """{"code":40100,"msg":"登录态已失效"}""")
            } else {
                MockReply(
                    status = 200,
                    body = """{"code":0,"msg":"ok","data":{"id":"u1001","name":"张三"}}""",
                    headers = listOf(
                        "set-auth" to "Bearer tok-rotated-android",
                        HttpHeaders.SetCookie to "sessionid=sid-rotated-android; Max-Age=604800; Path=/",
                    ),
                )
            }
        }

        val settingsStore = InMemoryAutoRenewalSettingsStore(
            AutoRenewalSettings(enabled = true, intervalHours = 6),
        )
        var lastScheduled: AutoRenewalSettings? = null
        val scheduler = AutoRenewalScheduling { lastScheduled = it }
        val accountStore = InMemoryAccountStore(
            listOf(
                makeAccount(id = "acc-ok", label = "账号1", bearer = "tok-old"),
                makeAccount(id = "acc-bad", label = "账号2", bearer = "tok-expired"),
            ),
        )
        val client = HttpClient(engine) { expectSuccess = false }
        val vm = RainCheckViewModel(
            profile = profile,
            accountStore = accountStore,
            historyStore = InMemoryCheckInHistoryStore(),
            api = RainCheckApi(profile, client),
            ioDispatcher = Dispatchers.Unconfined,
            autoRenewalSettingsStore = settingsStore,
            autoRenewalScheduler = scheduler,
        )

        // 1) 前台自动续期：两个首次未续期账号均执行一次请求
        vm.triggerAutoRenewalIfNeeded()
        waitUntil { !vm.uiState.value.isRenewingAccounts && vm.uiState.value.lastAutoRenewalAt != null }
        assertEquals(2, requests.get())

        val refreshedOk = vm.uiState.value.accounts.first { it.id == "acc-ok" }
        assertEquals("tok-rotated-android", refreshedOk.bearer)
        assertEquals("sid-rotated-android", refreshedOk.sessionId)
        assertNotNull(refreshedOk.lastRenewedAt)
        assertNotNull(refreshedOk.credentialExpiresAt)
        assertFalse(refreshedOk.isAuthInvalidated)

        val expiredAcc = vm.uiState.value.accounts.first { it.id == "acc-bad" }
        assertTrue(expiredAcc.isAuthInvalidated)

        // 2) 调整间隔与暂停开关均会持久化并通知 JobScheduler
        vm.setAutoRenewalIntervalHours(12)
        assertEquals(12, settingsStore.load().intervalHours)
        assertEquals(12, lastScheduled?.intervalHours)

        vm.setAutoRenewalEnabled(false)
        assertFalse(settingsStore.load().enabled)
        assertEquals(false, lastScheduled?.enabled)

        // 暂停后 triggerAutoRenewalIfNeeded 不发任何请求
        val beforePaused = requests.get()
        vm.triggerAutoRenewalIfNeeded()
        assertEquals(beforePaused, requests.get())
    }
}
