package cn.raincheck.android.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import cn.raincheck.android.RainCheckApp
import cn.raincheck.android.data.AccountStoring
import cn.raincheck.android.data.AutoRenewalScheduling
import cn.raincheck.android.data.AutoRenewalSettings
import cn.raincheck.android.data.AutoRenewalSettingsStoring
import cn.raincheck.android.data.InMemoryAutoRenewalSettingsStore
import cn.raincheck.android.data.NoOpAutoRenewalScheduler
import cn.raincheck.android.data.ReportExporter
import cn.raincheck.android.data.hasSameSessionAs
import cn.raincheck.core.Account
import cn.raincheck.core.CheckInHistoryEntry
import cn.raincheck.core.CheckInHistoryStoring
import cn.raincheck.core.CredentialRenewalService
import cn.raincheck.core.CredentialSanitizer
import cn.raincheck.core.Edition
import cn.raincheck.core.PhoneLoginClient
import cn.raincheck.core.ProtocolProfile
import cn.raincheck.core.QrParser
import cn.raincheck.core.QrTicket
import cn.raincheck.core.RainCheckApi
import cn.raincheck.core.RenewalPolicy
import cn.raincheck.core.RenewalResult
import cn.raincheck.core.RenewalState
import cn.raincheck.core.ScannerOverlayNotification
import cn.raincheck.core.SignInEngine
import cn.raincheck.core.SignOptions
import cn.raincheck.core.SignResult
import cn.raincheck.core.SignState
import cn.raincheck.core.TicketKind
import cn.raincheck.core.nowMillis
import cn.raincheck.core.randomId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

enum class NavTab(val key: String) {
    SIGN("sign"),
    ACCOUNTS("accounts"),
    RESULTS("results"),
}

data class RainCheckUiState(
    val selectedTab: NavTab = NavTab.SIGN,
    val accounts: List<Account> = emptyList(),
    val selectedAccountIds: Set<String> = emptySet(),
    val dryRun: Boolean = false,
    val concurrency: Int = 4,
    val staggerMs: Long = 60L,
    val retryCount: Int = 3,
    val currentTicket: QrTicket? = null,
    val lastBatchTicket: QrTicket? = null,
    val lastBatchWasDryRun: Boolean = false,
    val results: List<SignResult> = emptyList(),
    val history: List<CheckInHistoryEntry> = emptyList(),
    val isCheckingIn: Boolean = false,
    val checkInCompletedCount: Int = 0,
    val checkInTotalCount: Int = 0,
    val activeBatchSkippedCount: Int = 0,
    val verifyingAccountIds: Set<String> = emptySet(),
    val verificationTotal: Int = 0,
    val verificationResults: Map<String, RenewalState> = emptyMap(),
    val autoRenewalEnabled: Boolean = true,
    val autoRenewalIntervalHours: Int = AutoRenewalSettings.DEFAULT_INTERVAL_HOURS,
    val lastAutoRenewalAt: Long? = null,
    val isRenewingAccounts: Boolean = false,
    val showScanner: Boolean = false,
    val isScannerSessionActive: Boolean = false,
    val scannerSessionSucceededAccountIds: Set<String> = emptySet(),
    val scannerSessionTargetAccountIds: Set<String> = emptySet(),
    val scannerOverlayNotification: ScannerOverlayNotification? = null,
    val pendingOpenPasteAfterScanner: Boolean = false,
    val toastMessage: String? = null,
    val toastIsError: Boolean = false,
    val toastId: Long = 0L,
    val pendingShareFile: File? = null,
    val usedFallbackProfile: Boolean = false,
    val storageError: String? = null,
) {
    val isVerifyingAllAccounts: Boolean
        get() = verificationTotal > 0

    val canStartCredentialBatch: Boolean
        get() = !isRenewingAccounts && !isVerifyingAllAccounts && verifyingAccountIds.isEmpty()

    val enabledAccounts: List<Account>
        get() = accounts.filter { it.enabled }

    val selectedEnabledAccounts: List<Account>
        get() = accounts.filter { it.enabled && it.id in selectedAccountIds }

    val canStartCheckIn: Boolean
        get() {
            val ticket = currentTicket ?: return false
            if (ticket.kind == TicketKind.LOGIN) return false
            return selectedEnabledAccounts.isNotEmpty() && !isCheckingIn
        }

    val scannerSessionTotalCount: Int
        get() = selectedEnabledAccounts.size

    val scannerSessionSucceededCount: Int
        get() = selectedEnabledAccounts.count { it.id in scannerSessionSucceededAccountIds }

    val scannerSessionRemainingAccounts: List<Account>
        get() = selectedEnabledAccounts.filter { it.id !in scannerSessionSucceededAccountIds }

    val scannerSessionRemainingCount: Int
        get() = scannerSessionRemainingAccounts.size

    val scannerSessionSucceededLabels: List<String>
        get() = selectedEnabledAccounts
            .filter { it.id in scannerSessionSucceededAccountIds }
            .map { it.label }

    val allScannerSessionAccountsSucceeded: Boolean
        get() = scannerSessionTotalCount > 0 && scannerSessionRemainingCount == 0
}

/**
 * 全局统一应用状态机（与 iOS `AppStore.swift` 100% 行为对齐）。
 *
 * 支持纯依赖注入构造，可在 JVM 单元测试中直接配合 [cn.raincheck.android.data.InMemoryAccountStore]、
 * [cn.raincheck.core.InMemoryCheckInHistoryStore] 与 Ktor `MockEngine` 验证全部核心状态机与安全不变量。
 */
class RainCheckViewModel(
    val profile: ProtocolProfile,
    private val accountStore: AccountStoring,
    private val historyStore: CheckInHistoryStoring,
    private val api: RainCheckApi,
    val phoneLoginClient: PhoneLoginClient = PhoneLoginClient(api),
    private val engineFactory: (onAccountUpdated: (Account) -> Unit) -> SignInEngine = { onUpdated ->
        SignInEngine(api = api, profile = profile, onAccountUpdated = onUpdated)
    },
    private val reportsDirProvider: () -> File = {
        File(System.getProperty("java.io.tmpdir") ?: ".", "raincheck-reports")
    },
    usedFallbackProfile: Boolean = false,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val autoRenewalSettingsStore: AutoRenewalSettingsStoring = InMemoryAutoRenewalSettingsStore(),
    private val autoRenewalScheduler: AutoRenewalScheduling = NoOpAutoRenewalScheduler,
) : ViewModel() {

    /** 供 `viewModel<RainCheckViewModel>()` 默认自动实例化（从 [RainCheckApp] 获取进程级单例）。 */
    constructor() : this(app = RainCheckApp.get())

    /** 显式从 [RainCheckApp] 构造。 */
    constructor(app: RainCheckApp) : this(
        profile = app.profile,
        accountStore = app.accountStore,
        historyStore = app.historyStore,
        api = app.api,
        phoneLoginClient = app.phoneLoginClient,
        reportsDirProvider = { ReportExporter.reportsDir(app) },
        usedFallbackProfile = app.usedFallbackProfile,
        autoRenewalSettingsStore = app.autoRenewalSettingsStore,
        autoRenewalScheduler = app.autoRenewalScheduler,
    )

    private val runStateLock = Any()
    private val toastSeq = AtomicLong(0L)

    private var checkInJob: Job? = null
    private var renewalJob: Job? = null
    private var toastJob: Job? = null

    private var activeCheckInRunId: String? = null
    private var activeScannerSessionId: String? = null
    private var activeRunScannerSessionId: String? = null
    private var activeRunTicket: QrTicket? = null
    private var activeRunDryRun: Boolean = false
    private val activeRunPartialResults = mutableListOf<SignResult>()

    private val _uiState: MutableStateFlow<RainCheckUiState>
    val uiState: StateFlow<RainCheckUiState>

    val editions: List<Edition>
        get() = profile.editions.ifEmpty { Edition.presets }

    val defaultEdition: Edition
        get() = profile.defaultEditionSpec()

    init {
        val initialAccounts = accountStore.load()
        val initialHistory = historyStore.load().take(MAX_HISTORY_ENTRIES)
        val initialRenewalSettings = autoRenewalSettingsStore.load()
        _uiState = MutableStateFlow(
            RainCheckUiState(
                accounts = initialAccounts,
                selectedAccountIds = initialAccounts.filter { it.enabled }.mapTo(LinkedHashSet()) { it.id },
                history = initialHistory,
                autoRenewalEnabled = initialRenewalSettings.enabled,
                autoRenewalIntervalHours = initialRenewalSettings.intervalHours,
                lastAutoRenewalAt = initialRenewalSettings.lastRunAt,
                usedFallbackProfile = usedFallbackProfile,
                storageError = accountStore.storageError.value,
            ),
        )
        uiState = _uiState.asStateFlow()

        viewModelScope.launch {
            accountStore.accountsFlow.collect { latest ->
                applyAccountPoolSnapshot(latest)
            }
        }
        viewModelScope.launch {
            accountStore.storageError.collect { err ->
                _uiState.update { it.copy(storageError = err) }
            }
        }
        viewModelScope.launch {
            autoRenewalSettingsStore.settingsFlow.collect { settings ->
                _uiState.update {
                    it.copy(
                        autoRenewalEnabled = settings.enabled,
                        autoRenewalIntervalHours = settings.intervalHours,
                        lastAutoRenewalAt = settings.lastRunAt,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        synchronized(runStateLock) {
            checkInJob?.cancel()
            checkInJob = null
            activeCheckInRunId = null
            activeRunScannerSessionId = null
            activeRunTicket = null
            activeRunDryRun = false
            activeRunPartialResults.clear()
        }
        renewalJob?.cancel()
        renewalJob = null
        toastJob?.cancel()
        toastJob = null
        super.onCleared()
    }

    // ------------------------------------------------------------------ 导航与设置

    fun selectTab(tab: NavTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun setDryRun(enabled: Boolean) {
        _uiState.update { it.copy(dryRun = enabled) }
    }

    fun updateScheduleSettings(
        concurrency: Int = _uiState.value.concurrency,
        staggerMs: Long = _uiState.value.staggerMs,
        retryCount: Int = _uiState.value.retryCount,
    ) {
        _uiState.update {
            it.copy(
                concurrency = concurrency.coerceIn(1, 32),
                staggerMs = staggerMs.coerceIn(0L, 1000L),
                retryCount = retryCount.coerceIn(1, 5),
            )
        }
    }

    fun dismissStorageError() {
        accountStore.dismissStorageError()
        _uiState.update { it.copy(storageError = null) }
    }

    // ------------------------------------------------------------------ 账号多选（独立于 Account.enabled）

    fun toggleAccountSelection(accountId: String) {
        _uiState.update { state ->
            val next = state.selectedAccountIds.toMutableSet()
            if (accountId in next) {
                next.remove(accountId)
            } else {
                val target = state.accounts.firstOrNull { it.id == accountId }
                if (target != null && target.enabled) {
                    next.add(accountId)
                }
            }
            state.copy(selectedAccountIds = next)
        }
    }

    fun toggleSelectAllEnabled() {
        _uiState.update { state ->
            val enabledIds = state.accounts.filter { it.enabled }.mapTo(LinkedHashSet()) { it.id }
            val next = when {
                enabledIds.isEmpty() -> emptySet()
                enabledIds.all { it in state.selectedAccountIds } -> state.selectedAccountIds - enabledIds
                else -> enabledIds
            }
            state.copy(selectedAccountIds = next)
        }
    }

    // ------------------------------------------------------------------ 二维码解析与域名信任校验

    fun isCurrentTicketHostTrusted(): Boolean {
        val ticket = _uiState.value.currentTicket ?: return true
        return isTicketHostTrusted(ticket)
    }

    fun isTicketHostTrusted(ticket: QrTicket): Boolean {
        val url = ticket.url?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val lowerUrl = url.lowercase()
        if (lowerUrl.startsWith("app://yuketang/")) return true
        if (profile.isAllowedQrUrl(url, account = null)) return true
        return _uiState.value.accounts.any { account ->
            account.enabled && profile.isAllowedQrUrl(url, account = account)
        }
    }

    /**
     * 解析扫描或粘贴的二维码文本。
     * 当 [autoStartCheckIn] 为 `true` 时，对受信任的标准签到码（动态码或课堂码）在已选账号非空且无进行中批次时立即自动触发签到；
     * 登录码、未知码、非受信任域名或默认 `false` 调用仅更新当前票据并提示，不自动发起签到请求。
     */
    fun applyQrInput(raw: String, autoStartCheckIn: Boolean = false) {
        val ticket = QrParser.parse(raw, profile)
        if (ticket.raw.isEmpty()) {
            showToast("未检测到有效二维码内容", isError = true)
            return
        }
        _uiState.update { it.copy(currentTicket = ticket) }

        if (!autoStartCheckIn) {
            when (ticket.kind) {
                TicketKind.DYNAMIC_CHECKIN -> showToast("已识别动态签到码")
                TicketKind.LESSON_ONLY -> showToast("已识别课堂签到目标")
                TicketKind.LOGIN -> showToast(
                    "这是登录二维码而非课堂签到码；如需添加账号请前往「账号」页使用手机号验证码登录或手动导入",
                    isError = true,
                )
                TicketKind.UNKNOWN -> showToast("未识别为标准签到码")
            }
            return
        }

        when (ticket.kind) {
            TicketKind.LOGIN -> {
                showToast(
                    "这是登录二维码而非课堂签到码；如需添加账号请前往「账号」页使用手机号验证码登录或手动导入",
                    isError = true,
                )
            }
            TicketKind.UNKNOWN -> {
                showToast("未识别为标准签到码，已暂停自动签到", isError = true)
            }
            TicketKind.DYNAMIC_CHECKIN, TicketKind.LESSON_ONLY -> {
                val state = _uiState.value
                if (state.isCheckingIn) {
                    showToast("当前正在签到中，已更新二维码，请稍后或取消后重试")
                    return
                }
                val targets = state.selectedEnabledAccounts
                if (targets.isEmpty()) {
                    showToast("已识别签到码，请先选择至少一个已启用账号", isError = true)
                    return
                }
                if (!isTicketHostTrusted(ticket)) {
                    showToast("识别到非受信任域名，已暂停自动签到，请核对后再手动执行", isError = true)
                    return
                }
                startCheckIn()
                showToast(
                    if (state.dryRun) {
                        "已识别签到码，正在为 ${targets.size} 个账号演练签到"
                    } else {
                        "已识别签到码，正在为 ${targets.size} 个账号自动签到"
                    },
                )
            }
        }
    }

    fun clearCurrentTicket() {
        _uiState.update { it.copy(currentTicket = null) }
    }

    // ------------------------------------------------------------------ 持续扫码会话

    fun openScanner() {
        beginScannerSession()
        _uiState.update {
            it.copy(
                showScanner = true,
                pendingOpenPasteAfterScanner = false,
            )
        }
    }

    fun closeScanner(openManualPaste: Boolean = false) {
        endScannerSession()
        _uiState.update {
            it.copy(
                showScanner = false,
                pendingOpenPasteAfterScanner = openManualPaste,
            )
        }
    }

    fun consumePendingOpenPasteAfterScanner() {
        _uiState.update { it.copy(pendingOpenPasteAfterScanner = false) }
    }

    /** 进入持续扫码会话：重置本轮已成功自动禁用名单（绝不修改账号全局启停与勾选状态）。 */
    fun beginScannerSession() {
        synchronized(runStateLock) {
            activeScannerSessionId = randomId()
        }
        _uiState.update { state ->
            state.copy(
                isScannerSessionActive = true,
                scannerSessionSucceededAccountIds = emptySet(),
                scannerSessionTargetAccountIds = state.selectedEnabledAccounts.mapTo(LinkedHashSet()) { it.id },
                scannerOverlayNotification = null,
                activeBatchSkippedCount = 0,
            )
        }
    }

    /** 退出持续扫码会话：清空会话级已成功禁用名单与悬浮通知，下次进入扫码界面自动重新开始。 */
    fun endScannerSession() {
        synchronized(runStateLock) {
            activeScannerSessionId = null
        }
        _uiState.update {
            it.copy(
                isScannerSessionActive = false,
                scannerSessionSucceededAccountIds = emptySet(),
                scannerSessionTargetAccountIds = emptySet(),
                scannerOverlayNotification = null,
                activeBatchSkippedCount = 0,
            )
        }
    }

    fun dismissScannerOverlayNotification(expectedId: String? = null) {
        _uiState.update { state ->
            if (expectedId != null && state.scannerOverlayNotification?.id != expectedId) {
                state
            } else {
                state.copy(scannerOverlayNotification = null)
            }
        }
    }

    /** 在扫码页顶部点击状态胶囊时，按当前会话状态重新展示悬浮汇总。 */
    fun presentScannerSessionStatusNotification() {
        val state = _uiState.value
        if (!state.isScannerSessionActive || state.isCheckingIn) return
        val total = state.scannerSessionTotalCount
        if (total <= 0) return

        val succeeded = state.scannerSessionSucceededCount
        val remaining = state.scannerSessionRemainingCount
        val succeededNames = state.scannerSessionSucceededLabels

        val notification = when {
            remaining == 0 -> ScannerOverlayNotification(
                kind = ScannerOverlayNotification.Kind.SUCCESS,
                title = "本轮 $total 个账号已全部签到成功",
                detail = "已成功账号本轮已自动禁用提交，退出后下次进入扫码将重置",
                succeededLabels = succeededNames,
                failedSummaries = emptyList(),
                sessionSucceededCount = succeeded,
                sessionTotalCount = total,
            )
            succeeded > 0 -> ScannerOverlayNotification(
                kind = ScannerOverlayNotification.Kind.INFO,
                title = "本轮已成功 $succeeded/$total 个账号",
                detail = "以上账号本轮已自动禁用提交，继续扫码仅提交剩余 $remaining 个账号",
                succeededLabels = succeededNames,
                failedSummaries = emptyList(),
                sessionSucceededCount = succeeded,
                sessionTotalCount = total,
            )
            else -> ScannerOverlayNotification(
                kind = ScannerOverlayNotification.Kind.INFO,
                title = "本轮待签 $total 个账号",
                detail = "对准签到二维码即可自动提交，成功账号将在本轮自动禁用重复提交",
                succeededLabels = emptyList(),
                failedSummaries = emptyList(),
                sessionSucceededCount = 0,
                sessionTotalCount = total,
            )
        }
        _uiState.update { it.copy(scannerOverlayNotification = notification) }
    }

    /**
     * 持续扫码页回调：
     * - 留在扫码界面不退出；
     * - 进行中批次期间静默忽略重复帧；
     * - 严格拦截空码、登录码、未识别码与非受信任域名（零网络请求）；
     * - 仅向本轮尚未成功的已选账号发起签到；若全部已成功则零请求并弹出悬浮提示；
     * - 本轮已有成功批次时，拦截的无效码或全员已成功后的后续码不覆盖 `currentTicket`。
     */
    fun handleContinuousScannerQr(raw: String) {
        val initialState = _uiState.value
        if (initialState.isCheckingIn) return

        val ticket = QrParser.parse(raw, profile)
        val preserveExistingTicketOnNoOp =
            initialState.scannerSessionSucceededAccountIds.isNotEmpty() && initialState.lastBatchTicket != null

        if (ticket.raw.isEmpty()) {
            _uiState.update { state ->
                state.copy(
                    scannerOverlayNotification = ScannerOverlayNotification(
                        kind = ScannerOverlayNotification.Kind.WARNING,
                        title = "未检测到有效二维码内容",
                        detail = "请调整镜头距离或对准清晰完整的雨课堂签到二维码",
                        sessionSucceededCount = state.scannerSessionSucceededCount,
                        sessionTotalCount = state.scannerSessionTotalCount,
                    ),
                )
            }
            return
        }

        when (ticket.kind) {
            TicketKind.LOGIN -> {
                _uiState.update { state ->
                    state.copy(
                        currentTicket = if (preserveExistingTicketOnNoOp) state.currentTicket else ticket,
                        scannerOverlayNotification = ScannerOverlayNotification(
                            kind = ScannerOverlayNotification.Kind.WARNING,
                            title = "这是登录二维码，非课堂签到码",
                            detail = "未发起签到请求；如需添加账号请前往「账号」页登录",
                            sessionSucceededCount = state.scannerSessionSucceededCount,
                            sessionTotalCount = state.scannerSessionTotalCount,
                        ),
                    )
                }
                return
            }
            TicketKind.UNKNOWN -> {
                _uiState.update { state ->
                    state.copy(
                        currentTicket = if (preserveExistingTicketOnNoOp) state.currentTicket else ticket,
                        scannerOverlayNotification = ScannerOverlayNotification(
                            kind = ScannerOverlayNotification.Kind.WARNING,
                            title = "未识别为标准签到二维码",
                            detail = "未发起签到请求，请对准雨课堂动态签到码或课堂二维码",
                            sessionSucceededCount = state.scannerSessionSucceededCount,
                            sessionTotalCount = state.scannerSessionTotalCount,
                        ),
                    )
                }
                return
            }
            TicketKind.DYNAMIC_CHECKIN, TicketKind.LESSON_ONLY -> Unit
        }

        if (!isTicketHostTrusted(ticket)) {
            val hostText = ticket.host ?: "未知域名"
            _uiState.update { state ->
                state.copy(
                    currentTicket = if (preserveExistingTicketOnNoOp) state.currentTicket else ticket,
                    scannerOverlayNotification = ScannerOverlayNotification(
                        kind = ScannerOverlayNotification.Kind.WARNING,
                        title = "识别到非受信任域名",
                        detail = "已拦截 $hostText，未发起网络请求；请确认二维码来源",
                        sessionSucceededCount = state.scannerSessionSucceededCount,
                        sessionTotalCount = state.scannerSessionTotalCount,
                    ),
                )
            }
            return
        }

        val selected = initialState.selectedEnabledAccounts
        if (selected.isEmpty()) {
            _uiState.update { state ->
                state.copy(
                    currentTicket = if (preserveExistingTicketOnNoOp) state.currentTicket else ticket,
                    scannerOverlayNotification = ScannerOverlayNotification(
                        kind = ScannerOverlayNotification.Kind.WARNING,
                        title = "请先选择至少一个已启用账号",
                        detail = "关闭扫码页并在签到页勾选账号后再试",
                        sessionSucceededCount = 0,
                        sessionTotalCount = 0,
                    ),
                )
            }
            return
        }

        synchronized(runStateLock) {
            if (activeScannerSessionId == null) {
                activeScannerSessionId = randomId()
            }
        }
        _uiState.update { state ->
            state.copy(
                isScannerSessionActive = true,
                scannerSessionTargetAccountIds = state.scannerSessionTargetAccountIds.ifEmpty {
                    selected.mapTo(LinkedHashSet()) { it.id }
                },
            )
        }

        val currentState = _uiState.value
        val remaining = currentState.scannerSessionRemainingAccounts
        if (remaining.isEmpty()) {
            _uiState.update { state ->
                state.copy(
                    currentTicket = if (state.lastBatchTicket == null) ticket else state.currentTicket,
                    scannerOverlayNotification = ScannerOverlayNotification(
                        kind = ScannerOverlayNotification.Kind.SUCCESS,
                        title = "本轮所选账号已全部签到成功",
                        detail = "已成功账号本轮已自动禁用提交，重复扫码不会再发送请求",
                        succeededLabels = state.scannerSessionSucceededLabels,
                        failedSummaries = emptyList(),
                        sessionSucceededCount = state.scannerSessionSucceededCount,
                        sessionTotalCount = state.scannerSessionTotalCount,
                    ),
                )
            }
            return
        }

        val dryRun = currentState.dryRun
        val skippedBeforeRun = if (dryRun) 0 else maxOf(0, selected.size - remaining.size)
        _uiState.update {
            it.copy(
                currentTicket = ticket,
                lastBatchTicket = ticket,
                lastBatchWasDryRun = dryRun,
            )
        }
        runCheckIn(
            targets = remaining,
            ticket = ticket,
            dryRun = dryRun,
            replacingResults = currentState.scannerSessionSucceededAccountIds.isEmpty(),
            fromScannerSession = true,
            skippedCount = skippedBeforeRun,
        )
    }

    // ------------------------------------------------------------------ 批量签到执行、重试与取消

    fun startCheckIn() {
        val state = _uiState.value
        if (state.isCheckingIn) return
        val ticket = state.currentTicket ?: run {
            showToast("请先扫描或粘贴签到二维码", isError = true)
            return
        }
        if (ticket.kind == TicketKind.LOGIN) {
            showToast(
                "这是登录二维码而非课堂签到码；如需添加账号请前往「账号」页使用手机号验证码登录或手动导入",
                isError = true,
            )
            return
        }
        val targets = state.selectedEnabledAccounts
        if (targets.isEmpty()) {
            showToast("请至少选择一个已启用账号", isError = true)
            return
        }

        val dryRun = state.dryRun
        _uiState.update {
            it.copy(
                lastBatchTicket = ticket,
                lastBatchWasDryRun = dryRun,
            )
        }
        runCheckIn(
            targets = targets,
            ticket = ticket,
            dryRun = dryRun,
            replacingResults = true,
            fromScannerSession = false,
            skippedCount = 0,
        )
    }

    fun retryFailed() {
        val state = _uiState.value
        if (state.isCheckingIn) return
        val ticket = state.lastBatchTicket ?: run {
            showToast("当前没有可重试的签到目标", isError = true)
            return
        }
        val failedIds = state.results
            .filter { it.state.isFailureLike }
            .mapTo(HashSet()) { it.accountId }
        val targets = state.accounts.filter { it.enabled && it.id in failedIds }
        if (targets.isEmpty()) {
            showToast("没有可重试的失败账号")
            return
        }

        _uiState.update { it.copy(lastBatchWasDryRun = false) }
        runCheckIn(
            targets = targets,
            ticket = ticket,
            dryRun = false,
            replacingResults = false,
            fromScannerSession = false,
            skippedCount = 0,
        )
    }

    fun cancelCheckIn() {
        val partialResults: List<SignResult>
        val partialTicket: QrTicket?
        val partialDryRun: Boolean
        val wasActiveScannerRun: Boolean
        val wasCheckingIn: Boolean
        val jobToCancel: Job?

        synchronized(runStateLock) {
            partialResults = activeRunPartialResults.toList()
            partialTicket = activeRunTicket
            partialDryRun = activeRunDryRun
            wasActiveScannerRun = activeRunScannerSessionId != null &&
                activeRunScannerSessionId == activeScannerSessionId &&
                _uiState.value.isScannerSessionActive
            wasCheckingIn = _uiState.value.isCheckingIn
            jobToCancel = checkInJob

            checkInJob = null
            activeCheckInRunId = null
            activeRunScannerSessionId = null
            activeRunTicket = null
            activeRunDryRun = false
            activeRunPartialResults.clear()
        }

        jobToCancel?.cancel()

        if (!wasCheckingIn) {
            _uiState.update { it.copy(activeBatchSkippedCount = 0) }
            return
        }

        _uiState.update {
            it.copy(
                isCheckingIn = false,
                activeBatchSkippedCount = 0,
            )
        }

        if (partialTicket != null && partialResults.isNotEmpty()) {
            appendHistoryEntry(
                ticket = partialTicket,
                dryRun = partialDryRun,
                results = partialResults,
            )
        }

        val latestState = _uiState.value
        if (wasActiveScannerRun || latestState.isScannerSessionActive) {
            val completedSucceeded = partialResults
                .filter { it.state.isSuccessLike }
                .map { it.label }
            _uiState.update { state ->
                state.copy(
                    scannerOverlayNotification = ScannerOverlayNotification(
                        kind = ScannerOverlayNotification.Kind.INFO,
                        title = "已取消本次签到",
                        detail = if (partialResults.isEmpty()) {
                            "可继续对准二维码重新扫描"
                        } else {
                            "已保留已完成的 ${partialResults.size} 条结果至历史记录，可继续扫码"
                        },
                        succeededLabels = completedSucceeded,
                        sessionSucceededCount = state.scannerSessionSucceededCount,
                        sessionTotalCount = state.scannerSessionTotalCount,
                    ),
                )
            }
        } else {
            showToast("已取消签到")
        }
    }

    private fun runCheckIn(
        targets: List<Account>,
        ticket: QrTicket,
        dryRun: Boolean,
        replacingResults: Boolean,
        fromScannerSession: Boolean,
        skippedCount: Int,
    ) {
        val runId = randomId()
        val capturedScannerSessionId: String?
        val previousJob: Job?

        synchronized(runStateLock) {
            previousJob = checkInJob
            capturedScannerSessionId = if (fromScannerSession) activeScannerSessionId else null
            activeCheckInRunId = runId
            activeRunScannerSessionId = capturedScannerSessionId
            activeRunTicket = ticket
            activeRunDryRun = dryRun
            activeRunPartialResults.clear()
        }
        previousJob?.cancel()

        val stateSnapshot = _uiState.value
        val options = SignOptions(
            concurrency = stateSnapshot.concurrency.coerceIn(1, 32),
            maxAttemptsPerStrategy = stateSnapshot.retryCount.coerceIn(1, 5),
            baseBackoffMs = 800L,
            stopWhenTicketExpired = true,
            dryRun = dryRun,
            staggerMs = stateSnapshot.staggerMs.coerceIn(0L, 1000L),
        )
        val snapshotById = targets.associateBy { it.id }

        _uiState.update { state ->
            state.copy(
                isCheckingIn = true,
                verificationResults = if (dryRun) state.verificationResults else state.verificationResults - snapshotById.keys,
                checkInCompletedCount = 0,
                checkInTotalCount = targets.size,
                activeBatchSkippedCount = maxOf(0, skippedCount),
                results = if (replacingResults) emptyList() else state.results,
            )
        }

        val engine = engineFactory { updated ->
            val snapshot = snapshotById[updated.id]
            val staleBearerToClear = if (!snapshot?.bearer.isNullOrBlank() && updated.bearer.isNullOrBlank()) {
                snapshot?.bearer
            } else {
                null
            }
            accountStore.updateSessionPreservingEnabled(
                updated = updated,
                verifiedName = null,
                clearingStaleBearer = staleBearerToClear,
            )
        }

        val newJob = viewModelScope.launch {
            try {
                val report = withContext(ioDispatcher) {
                    engine.signInAll(
                        accounts = targets,
                        ticket = ticket,
                        options = options,
                        onProgress = { partial ->
                            handlePartialProgress(
                                runId = runId,
                                capturedScannerSessionId = capturedScannerSessionId,
                                capturedDryRun = dryRun,
                                partial = partial,
                                snapshot = snapshotById[partial.accountId],
                            )
                        },
                    )
                }

                if (!isActive) return@launch

                val batchResults = report.results
                val matchesCurrentScannerSession: Boolean
                synchronized(runStateLock) {
                    if (activeCheckInRunId != runId) return@synchronized
                    matchesCurrentScannerSession = capturedScannerSessionId != null &&
                        _uiState.value.isScannerSessionActive &&
                        activeScannerSessionId == capturedScannerSessionId

                    for (result in batchResults) {
                        mergeRefreshedAccountIfNeeded(
                            result = result,
                            snapshot = snapshotById[result.accountId],
                        )
                    }

                    val latestAccounts = accountStore.accountsFlow.value
                    _uiState.update { state ->
                        var mergedResults = state.results
                        var nextSucceededIds = state.scannerSessionSucceededAccountIds
                        for (result in batchResults) {
                            mergedResults = upsertResultInList(mergedResults, result)
                            if (matchesCurrentScannerSession && !dryRun && result.state.isSuccessLike) {
                                nextSucceededIds = nextSucceededIds + result.accountId
                            }
                        }
                        state.copy(
                            accounts = latestAccounts,
                            results = mergedResults,
                            checkInCompletedCount = batchResults.size,
                            scannerSessionSucceededAccountIds = nextSucceededIds,
                        )
                    }

                    if (batchResults.isNotEmpty()) {
                        appendHistoryEntry(
                            ticket = ticket,
                            dryRun = dryRun,
                            results = batchResults,
                        )
                    }

                    if (matchesCurrentScannerSession) {
                        val notification = makeScannerOverlayNotification(
                            batchResults = batchResults,
                            dryRun = dryRun,
                        )
                        _uiState.update { it.copy(scannerOverlayNotification = notification) }
                    } else {
                        val okCount = batchResults.count { it.state.isSuccessLike }
                        val firstFailed = batchResults.firstOrNull { it.state.isFailureLike }
                        when {
                            dryRun -> showToast("演练完成：已模拟 ${batchResults.size} 个账号，未发起网络请求")
                            okCount < batchResults.size && firstFailed != null -> showToast(
                                message = "签到失败（$okCount/${batchResults.size}）：${firstFailed.diagnosticReason}",
                                isError = true,
                                durationMs = TOAST_DURATION_ERROR_MS,
                            )
                            else -> showToast("签到完成：成功 $okCount / ${batchResults.size}")
                        }
                    }

                    _uiState.update {
                        it.copy(
                            isCheckingIn = false,
                            activeBatchSkippedCount = 0,
                        )
                    }
                    checkInJob = null
                    activeCheckInRunId = null
                    activeRunScannerSessionId = null
                    activeRunTicket = null
                    activeRunDryRun = false
                    activeRunPartialResults.clear()
                }
            } catch (ce: CancellationException) {
                synchronized(runStateLock) {
                    if (activeCheckInRunId == runId) {
                        checkInJob = null
                        activeCheckInRunId = null
                        activeRunScannerSessionId = null
                        activeRunTicket = null
                        activeRunDryRun = false
                        activeRunPartialResults.clear()
                        _uiState.update {
                            it.copy(
                                isCheckingIn = false,
                                activeBatchSkippedCount = 0,
                            )
                        }
                    }
                }
                throw ce
            } catch (t: Throwable) {
                var shouldToast = false
                synchronized(runStateLock) {
                    if (activeCheckInRunId == runId) {
                        shouldToast = true
                        checkInJob = null
                        activeCheckInRunId = null
                        activeRunScannerSessionId = null
                        activeRunTicket = null
                        activeRunDryRun = false
                        activeRunPartialResults.clear()
                        _uiState.update {
                            it.copy(
                                isCheckingIn = false,
                                activeBatchSkippedCount = 0,
                            )
                        }
                    }
                }
                if (shouldToast) {
                    val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                    showToast("签到执行失败：$detail", isError = true)
                }
            }
        }

        synchronized(runStateLock) {
            if (activeCheckInRunId == runId) {
                checkInJob = newJob
            }
        }
    }

    private fun handlePartialProgress(
        runId: String,
        capturedScannerSessionId: String?,
        capturedDryRun: Boolean,
        partial: SignResult,
        snapshot: Account?,
    ) {
        synchronized(runStateLock) {
            if (activeCheckInRunId != runId) return
            upsertPartialResultLocked(partial)
            mergeRefreshedAccountIfNeeded(partial, snapshot)

            val shouldMarkSucceeded = capturedScannerSessionId != null &&
                !capturedDryRun &&
                partial.state.isSuccessLike &&
                _uiState.value.isScannerSessionActive &&
                activeScannerSessionId == capturedScannerSessionId

            val latestAccounts = accountStore.accountsFlow.value
            _uiState.update { state ->
                state.copy(
                    accounts = latestAccounts,
                    checkInCompletedCount = state.checkInCompletedCount + 1,
                    results = upsertResultInList(state.results, partial),
                    scannerSessionSucceededAccountIds = if (shouldMarkSucceeded) {
                        state.scannerSessionSucceededAccountIds + partial.accountId
                    } else {
                        state.scannerSessionSucceededAccountIds
                    },
                )
            }
        }
    }

    private fun makeScannerOverlayNotification(
        batchResults: List<SignResult>,
        dryRun: Boolean,
    ): ScannerOverlayNotification {
        val state = _uiState.value
        val totalSession = state.scannerSessionTotalCount
        val succeededSession = state.scannerSessionSucceededCount
        val remainingCount = state.scannerSessionRemainingCount

        if (dryRun) {
            return ScannerOverlayNotification(
                kind = ScannerOverlayNotification.Kind.INFO,
                title = "演练完成（已模拟 ${batchResults.size} 个账号）",
                detail = "演练模式未发起网络请求，账号未计入本轮成功禁用名单",
                succeededLabels = batchResults.map { it.label },
                failedSummaries = emptyList(),
                sessionSucceededCount = succeededSession,
                sessionTotalCount = totalSession,
            )
        }

        val newlySucceeded = batchResults.filter { it.state.isSuccessLike }
        val failed = batchResults.filter { it.state.isFailureLike }
        val newlySucceededLabels = newlySucceeded.map { it.label }
        val failedSummaries = failed.map { "${it.label}：${it.diagnosticReason}" }

        if (newlySucceeded.isNotEmpty() && failed.isEmpty()) {
            val (title, detail) = if (remainingCount == 0 && totalSession > 0) {
                "本轮 $totalSession 个账号已全部签到成功" to "已成功账号本轮已自动禁用提交，继续扫码不会重复发送请求"
            } else {
                "本次 ${newlySucceeded.size} 个账号签到成功" to "已成功账号本轮已自动禁用提交，可继续扫描二维码"
            }
            return ScannerOverlayNotification(
                kind = ScannerOverlayNotification.Kind.SUCCESS,
                title = title,
                detail = detail,
                succeededLabels = newlySucceededLabels,
                failedSummaries = emptyList(),
                sessionSucceededCount = succeededSession,
                sessionTotalCount = totalSession,
            )
        }

        if (newlySucceeded.isNotEmpty() && failed.isNotEmpty()) {
            return ScannerOverlayNotification(
                kind = ScannerOverlayNotification.Kind.PARTIAL,
                title = "本次成功 ${newlySucceeded.size} 个 · 失败 ${failed.size} 个",
                detail = "已成功账号本轮已自动禁用提交，再次扫码仅提交剩余 $remainingCount 个失败账号",
                succeededLabels = newlySucceededLabels,
                failedSummaries = failedSummaries,
                sessionSucceededCount = succeededSession,
                sessionTotalCount = totalSession,
            )
        }

        val title = if (failed.isEmpty()) {
            "本次未产生新的签到结果"
        } else {
            "本次 ${failed.size} 个账号签到失败"
        }
        val detail = if (succeededSession > 0) {
            "本轮已有 $succeededSession/$totalSession 个成功账号已自动跳过，可继续扫码重试剩余 $remainingCount 个"
        } else {
            "请对准最新动态签到码重试，或关闭后在记录页查看完整日志"
        }
        return ScannerOverlayNotification(
            kind = ScannerOverlayNotification.Kind.FAILURE,
            title = title,
            detail = detail,
            succeededLabels = emptyList(),
            failedSummaries = failedSummaries,
            sessionSucceededCount = succeededSession,
            sessionTotalCount = totalSession,
        )
    }

    // ------------------------------------------------------------------ 账号管理与手机号登录保存

    fun addOrUpdateAccount(account: Account) {
        val sanitized = sanitizeAccount(account)
        val existed = _uiState.value.accounts.any { it.id == sanitized.id }

        accountStore.upsert(sanitized)
        val latestAccounts = accountStore.accountsFlow.value

        _uiState.update { state ->
            val enabledIds = latestAccounts.filter { it.enabled }.mapTo(HashSet()) { it.id }
            val nextSelected = state.selectedAccountIds
                .filterTo(LinkedHashSet()) { it in enabledIds }
            if (!sanitized.enabled) {
                nextSelected.remove(sanitized.id)
            } else if (!existed) {
                nextSelected.add(sanitized.id)
            }
            state.copy(
                accounts = latestAccounts,
                selectedAccountIds = nextSelected,
                verificationResults = state.verificationResults - sanitized.id,
                storageError = accountStore.storageError.value,
            )
        }
        showToast("已保存账号：${sanitized.label}")
    }

    fun savePhoneLoggedInAccount(account: Account) {
        val sanitized = sanitizeAccount(account)
        accountStore.upsert(sanitized)
        val latestAccounts = accountStore.accountsFlow.value

        _uiState.update { state ->
            val enabledIds = latestAccounts.filter { it.enabled }.mapTo(HashSet()) { it.id }
            val nextSelected = state.selectedAccountIds
                .filterTo(LinkedHashSet()) { it in enabledIds }
            if (sanitized.enabled) {
                nextSelected.add(sanitized.id)
            }
            state.copy(
                accounts = latestAccounts,
                selectedAccountIds = nextSelected,
                verificationResults = state.verificationResults - sanitized.id,
                storageError = accountStore.storageError.value,
            )
        }
        showToast("已保存账号：${sanitized.label}")
    }

    fun toggleAccountEnabled(id: String, enabled: Boolean) {
        val updated = accountStore.setEnabled(id, enabled) ?: return
        val latestAccounts = accountStore.accountsFlow.value
        _uiState.update { state ->
            val enabledIds = latestAccounts.filter { it.enabled }.mapTo(HashSet()) { it.id }
            val nextSelected = state.selectedAccountIds
                .filterTo(LinkedHashSet()) { it in enabledIds }
            if (updated.enabled) {
                nextSelected.add(id)
            } else {
                nextSelected.remove(id)
            }
            state.copy(
                accounts = latestAccounts,
                selectedAccountIds = nextSelected,
            )
        }
    }

    fun deleteAccount(id: String) {
        accountStore.remove(id)
        val latestAccounts = accountStore.accountsFlow.value
        _uiState.update { state ->
            state.copy(
                accounts = latestAccounts,
                selectedAccountIds = state.selectedAccountIds - id,
                verifyingAccountIds = state.verifyingAccountIds - id,
                verificationResults = state.verificationResults - id,
                scannerSessionSucceededAccountIds = state.scannerSessionSucceededAccountIds - id,
                scannerSessionTargetAccountIds = state.scannerSessionTargetAccountIds - id,
            )
        }
        showToast("已删除账号")
    }

    fun verifyAccount(id: String) {
        val state = _uiState.value
        val snapshot = state.accounts.firstOrNull { it.id == id } ?: return
        if (state.isVerifyingAllAccounts || state.isRenewingAccounts || id in state.verifyingAccountIds) return
        launchVerification(listOf(snapshot), verifyAll = false)
    }

    fun verifyAllAccounts() {
        val state = _uiState.value
        if (!state.canStartCredentialBatch || state.isCheckingIn) return
        launchVerification(state.accounts, verifyAll = true)
    }

    private fun launchVerification(accounts: List<Account>, verifyAll: Boolean) {
        val targets = accounts.filter { it.hasCredential }.associateBy { it.id }
        if (targets.isEmpty()) {
            showToast(if (verifyAll) "没有可验证的账号凭据" else "账号未配置凭据", isError = true)
            return
        }

        _uiState.update {
            it.copy(
                verifyingAccountIds = it.verifyingAccountIds + targets.keys,
                verificationTotal = if (verifyAll) targets.size else 0,
                verificationResults = if (verifyAll) emptyMap() else it.verificationResults - targets.keys,
            )
        }

        viewModelScope.launch {
            try {
                // 手动验证不受续期窗口、账号启停和签到选择限制，也不更新自动续期的运行时间。
                val report = withContext(ioDispatcher) {
                    CredentialRenewalService(api).renewAll(
                        accounts = targets.values.toList(),
                        policy = RenewalPolicy(maxAttempts = 1, includeDisabled = true),
                        force = true,
                    ) { result ->
                        applyVerificationResult(targets.getValue(result.accountId), result)
                    }
                }
                applyAccountPoolSnapshot(accountStore.accountsFlow.value)
                if (verifyAll) {
                    showVerificationSummary(targets.size, accounts.size - targets.size)
                } else {
                    val result = report.results.single()
                    if (result.accountId !in _uiState.value.verificationResults) return@launch
                    if (result.state == RenewalState.RENEWED) {
                        showToast("验证通过：${result.verifiedName ?: result.label}")
                    } else {
                        showToast("验证失败：${result.message}", isError = true)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                showToast("未能完成凭据验证，请稍后重试", isError = true)
            } finally {
                _uiState.update {
                    it.copy(
                        verifyingAccountIds = it.verifyingAccountIds - targets.keys,
                        verificationTotal = if (verifyAll) 0 else it.verificationTotal,
                    )
                }
            }
        }
    }

    private fun applyVerificationResult(snapshot: Account, result: RenewalResult) {
        val id = snapshot.id
        val current = when (result.state) {
            RenewalState.RENEWED -> result.refreshedAccount?.let {
                accountStore.updateSessionPreservingEnabled(it, result.verifiedName, result.clearedStaleBearer, expected = snapshot)
            }
            RenewalState.AUTH_EXPIRED -> accountStore.recordRenewalFailure(id, result.message, expected = snapshot)
            else -> accountStore.accountsFlow.value.firstOrNull { it.hasSameSessionAs(snapshot) }
        }
        _uiState.update { state ->
            // 只保留界面所需的状态，不把报告中的明文凭据存入结果。
            val results = if (current != null && id in state.verifyingAccountIds) {
                state.verificationResults + (id to result.state)
            } else state.verificationResults
            state.copy(
                verifyingAccountIds = if (state.isVerifyingAllAccounts) state.verifyingAccountIds - id else state.verifyingAccountIds,
                verificationResults = results,
            )
        }
    }

    private fun showVerificationSummary(total: Int, missing: Int) {
        val results = _uiState.value.verificationResults.values
        val valid = results.count { it == RenewalState.RENEWED }
        val expired = results.count { it == RenewalState.AUTH_EXPIRED }
        val errors = results.count { it == RenewalState.NETWORK_ERROR }
        val skipped = total - results.size
        val summary = buildList {
            add("有效 $valid")
            if (expired > 0) add("失效 $expired")
            if (errors > 0) add("网络异常 $errors")
            if (missing > 0) add("无凭据 $missing")
            if (skipped > 0) add("已跳过 $skipped")
        }.joinToString(" · ")
        showToast("验证完成，$summary", isError = valid < total || missing > 0)
    }

    // ------------------------------------------------------------------ 凭据自动续期

    fun setAutoRenewalEnabled(enabled: Boolean) {
        val updated = autoRenewalSettingsStore.setEnabled(enabled)
        autoRenewalScheduler.syncSchedule(updated)
        _uiState.update {
            it.copy(
                autoRenewalEnabled = updated.enabled,
                autoRenewalIntervalHours = updated.intervalHours,
                lastAutoRenewalAt = updated.lastRunAt,
            )
        }
        if (enabled) {
            showToast("已开启凭据自动续期（每 ${updated.intervalHours} 小时保活）")
            triggerAutoRenewalIfNeeded()
        } else {
            showToast("已暂停凭据自动续期")
        }
    }

    fun setAutoRenewalIntervalHours(hours: Int) {
        val updated = autoRenewalSettingsStore.setIntervalHours(hours)
        autoRenewalScheduler.syncSchedule(updated)
        _uiState.update {
            it.copy(
                autoRenewalEnabled = updated.enabled,
                autoRenewalIntervalHours = updated.intervalHours,
                lastAutoRenewalAt = updated.lastRunAt,
            )
        }
        showToast("自动续期间隔已设为每 ${updated.intervalHours} 小时")
    }

    /**
     * 前台静默自动续期：仅在已开启自动续期、当前无签到/续期任务、且存在到期/临期/超间隔账号时发起请求。
     */
    fun triggerAutoRenewalIfNeeded() {
        val state = _uiState.value
        if (!state.autoRenewalEnabled || !state.canStartCredentialBatch || state.isCheckingIn) return
        val settings = autoRenewalSettingsStore.load()
        if (!settings.enabled) return
        val policy = settings.toPolicy(includeDisabled = false)
        val probeService = CredentialRenewalService(api = api)
        val accounts = state.accounts
        val anyDue = accounts.any { probeService.needsRenewal(it, policy = policy, force = false) }
        if (!anyDue) return
        launchRenewalBatch(force = false, silentWhenAllFresh = true)
    }

    /** 手动触发全部已启用账号立即续期。 */
    fun renewAllAccounts(force: Boolean = true) {
        val state = _uiState.value
        if (!state.canStartCredentialBatch) return
        val targets = state.accounts.filter { it.enabled && it.hasCredential }
        if (targets.isEmpty()) {
            showToast("没有已启用且配置凭据的账号", isError = true)
            return
        }
        launchRenewalBatch(force = force, silentWhenAllFresh = false)
    }

    private fun launchRenewalBatch(force: Boolean, silentWhenAllFresh: Boolean) {
        if (!_uiState.value.canStartCredentialBatch) return
        val settings = autoRenewalSettingsStore.load()
        val policy = settings.toPolicy(includeDisabled = false)
        val accountsSnapshot = _uiState.value.accounts
        val dueIds = run {
            val checker = CredentialRenewalService(api = api)
            accountsSnapshot
                .filter { checker.needsRenewal(it, policy = policy, force = force) }
                .mapTo(LinkedHashSet()) { it.id }
        }
        if (dueIds.isEmpty()) {
            if (!silentWhenAllFresh) {
                showToast("全部账号凭据均在有效保活窗口内")
            }
            return
        }

        _uiState.update {
            it.copy(
                isRenewingAccounts = true,
                verifyingAccountIds = it.verifyingAccountIds + dueIds,
                verificationResults = it.verificationResults - dueIds,
            )
        }

        renewalJob?.cancel()
        renewalJob = viewModelScope.launch {
            try {
                val service = CredentialRenewalService(
                    api = api,
                    onAccountUpdated = { refreshed, verifiedName, clearedStaleBearer ->
                        accountStore.updateSessionPreservingEnabled(
                            updated = refreshed,
                            verifiedName = verifiedName,
                            clearingStaleBearer = clearedStaleBearer,
                        )
                    },
                    onAccountAuthExpired = { accountId, errorMessage ->
                        accountStore.recordRenewalFailure(accountId, errorMessage)
                    },
                )
                val report = withContext(ioDispatcher) {
                    service.renewAll(
                        accounts = accountsSnapshot,
                        policy = policy,
                        force = force,
                        onProgress = { partial ->
                            _uiState.update { state ->
                                state.copy(verifyingAccountIds = state.verifyingAccountIds - partial.accountId)
                            }
                        },
                    )
                }

                if (report.renewedCount > 0 || report.authExpiredCount > 0) {
                    val savedSettings = autoRenewalSettingsStore.recordLastRunAt(nowMillis())
                    _uiState.update { it.copy(lastAutoRenewalAt = savedSettings.lastRunAt) }
                }
                applyAccountPoolSnapshot(accountStore.accountsFlow.value)

                when {
                    report.authExpiredCount > 0 -> showToast(
                        message = if (report.renewedCount > 0) {
                            "续期完成：${report.renewedCount} 个有效，${report.authExpiredCount} 个凭据已失效需重新登录"
                        } else {
                            "有 ${report.authExpiredCount} 个账号凭据已失效，请重新登录"
                        },
                        isError = true,
                        durationMs = TOAST_DURATION_ERROR_MS,
                    )
                    report.networkErrorCount > 0 && !silentWhenAllFresh -> showToast(
                        message = "续期完成：${report.renewedCount} 个有效，${report.networkErrorCount} 个网络异常",
                        isError = true,
                    )
                    report.renewedCount > 0 && (!silentWhenAllFresh || report.rotatedCount > 0) -> {
                        val rotateSuffix = if (report.rotatedCount > 0) "（${report.rotatedCount} 个已轮换新凭据）" else ""
                        showToast("已续期 ${report.renewedCount} 个账号凭据$rotateSuffix")
                    }
                    !silentWhenAllFresh -> showToast("账号凭据已全部验证有效")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (!silentWhenAllFresh) {
                    val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                    showToast("凭据续期失败：$detail", isError = true)
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isRenewingAccounts = false,
                        verifyingAccountIds = it.verifyingAccountIds - dueIds,
                    )
                }
                renewalJob = null
            }
        }
    }

    // ------------------------------------------------------------------ 记录、历史管理与脱敏导出

    fun clearResults() {
        _uiState.update {
            it.copy(
                results = emptyList(),
                lastBatchTicket = null,
                lastBatchWasDryRun = false,
            )
        }
    }

    fun deleteResult(resultId: String) {
        val current = _uiState.value.results
        val next = current.filterNot { it.id == resultId }
        if (next.size == current.size) return
        _uiState.update { state ->
            state.copy(
                results = next,
                lastBatchTicket = if (next.isEmpty()) null else state.lastBatchTicket,
                lastBatchWasDryRun = if (next.isEmpty()) false else state.lastBatchWasDryRun,
            )
        }
        showToast("已删除该条记录")
    }

    fun deleteHistoryEntry(entryId: String) {
        val current = _uiState.value.history
        val next = current.filterNot { it.id == entryId }
        if (next.size == current.size) return
        _uiState.update { it.copy(history = next) }
        historyStore.save(next)
        showToast("已删除历史记录")
    }

    fun deleteHistoryEntries(entryIds: Set<String>) {
        if (entryIds.isEmpty()) return
        val current = _uiState.value.history
        val next = current.filterNot { it.id in entryIds }
        val removed = current.size - next.size
        if (removed == 0) return
        _uiState.update { it.copy(history = next) }
        historyStore.save(next)
        showToast("已删除 $removed 条历史记录")
    }

    fun clearHistory() {
        if (_uiState.value.history.isEmpty()) return
        _uiState.update { it.copy(history = emptyList()) }
        historyStore.save(emptyList())
        showToast("已清空历史记录")
    }

    fun exportCurrentBatch() {
        val state = _uiState.value
        if (state.results.isEmpty()) {
            showToast("还没有可导出的签到结果", isError = true)
            return
        }
        val ticketSummary = (state.lastBatchTicket ?: state.currentTicket)?.summary()
        val batchDryRun = if (state.lastBatchTicket != null) state.lastBatchWasDryRun else state.dryRun
        val batchResults = state.results

        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                runCatching {
                    ReportExporter.exportCurrentBatchToDir(
                        reportsDir = reportsDirProvider(),
                        ticketSummary = ticketSummary,
                        dryRun = batchDryRun,
                        results = batchResults,
                    )
                }
            }
            outcome.onSuccess { file ->
                _uiState.update { it.copy(pendingShareFile = file) }
            }.onFailure { err ->
                showToast("导出失败：${err.message ?: err.javaClass.simpleName}", isError = true)
            }
        }
    }

    fun exportHistoryEntry(entry: CheckInHistoryEntry) {
        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                runCatching {
                    ReportExporter.exportHistoryEntryToDir(
                        reportsDir = reportsDirProvider(),
                        entry = entry,
                    )
                }
            }
            outcome.onSuccess { file ->
                _uiState.update { it.copy(pendingShareFile = file) }
            }.onFailure { err ->
                showToast("导出失败：${err.message ?: err.javaClass.simpleName}", isError = true)
            }
        }
    }

    fun exportAllHistory() {
        val entries = _uiState.value.history
        if (entries.isEmpty()) {
            showToast("暂无可导出的历史记录", isError = true)
            return
        }
        viewModelScope.launch {
            val outcome = withContext(ioDispatcher) {
                runCatching {
                    ReportExporter.exportAllHistoryToDir(
                        reportsDir = reportsDirProvider(),
                        entries = entries,
                    )
                }
            }
            outcome.onSuccess { file ->
                _uiState.update { it.copy(pendingShareFile = file) }
            }.onFailure { err ->
                showToast("导出失败：${err.message ?: err.javaClass.simpleName}", isError = true)
            }
        }
    }

    fun consumePendingShareFile() {
        _uiState.update { it.copy(pendingShareFile = null) }
    }

    // ------------------------------------------------------------------ 全局顶部 Toast

    fun showToast(
        message: String,
        isError: Boolean = false,
        durationMs: Long? = null,
    ) {
        val effectiveDuration = (durationMs ?: if (isError) TOAST_DURATION_ERROR_MS else TOAST_DURATION_NORMAL_MS)
            .coerceAtLeast(1_000L)
        val id = toastSeq.incrementAndGet()
        toastJob?.cancel()
        _uiState.update {
            it.copy(
                toastMessage = message,
                toastIsError = isError,
                toastId = id,
            )
        }
        toastJob = viewModelScope.launch {
            delay(effectiveDuration)
            _uiState.update { state ->
                if (state.toastId == id) {
                    state.copy(toastMessage = null, toastIsError = false)
                } else {
                    state
                }
            }
        }
    }

    fun dismissToast() {
        toastJob?.cancel()
        toastJob = null
        _uiState.update { it.copy(toastMessage = null, toastIsError = false) }
    }

    // ------------------------------------------------------------------ 内部辅助

    private fun applyAccountPoolSnapshot(latest: List<Account>) {
        val enabledIds = latest.filter { it.enabled }.mapTo(HashSet()) { it.id }
        val existingIds = latest.mapTo(HashSet()) { it.id }
        _uiState.update { state ->
            state.copy(
                accounts = latest,
                selectedAccountIds = state.selectedAccountIds.filterTo(LinkedHashSet()) { it in enabledIds },
                verifyingAccountIds = state.verifyingAccountIds.filterTo(LinkedHashSet()) { it in existingIds },
                scannerSessionSucceededAccountIds = state.scannerSessionSucceededAccountIds
                    .filterTo(LinkedHashSet()) { it in existingIds },
                scannerSessionTargetAccountIds = state.scannerSessionTargetAccountIds
                    .filterTo(LinkedHashSet()) { it in existingIds },
            )
        }
    }

    private fun sanitizeAccount(account: Account): Account {
        val (cleanedHost, detectedScheme) = CredentialSanitizer.cleanHost(account.host)
        val effectiveHost = cleanedHost.ifEmpty { account.host.trim().lowercase() }
        val effectiveScheme = (detectedScheme ?: account.scheme.trim().lowercase()).ifEmpty { "https" }
        val cleanedBearer = account.bearer?.let { CredentialSanitizer.cleanBearer(it) }
        val rawSession = account.sessionId.orEmpty()
        val cleanedSession = rawSession.takeIf { it.isNotBlank() }?.let {
            CredentialSanitizer.cleanCookieValue(it, key = "sessionid", allowBareValue = true)
        }
        val rawCsrf = account.csrfToken.orEmpty()
        val cleanedCsrf = rawCsrf.takeIf { it.isNotBlank() }?.let {
            CredentialSanitizer.cleanCookieValue(it, key = "csrftoken", allowBareValue = true)
        } ?: rawSession.takeIf { it.isNotBlank() }?.let {
            CredentialSanitizer.cleanCookieValue(it, key = "csrftoken", allowBareValue = false)
        }
        val cleanedLabel = account.label.trim().ifEmpty {
            Edition.fromHost(effectiveHost, effectiveScheme).shortLabel
        }
        return account.copy(
            id = account.id.trim().ifEmpty { randomId() },
            label = cleanedLabel,
            host = effectiveHost,
            scheme = effectiveScheme,
            bearer = cleanedBearer,
            sessionId = cleanedSession,
            csrfToken = cleanedCsrf,
            createdAt = if (account.createdAt > 0L) account.createdAt else nowMillis(),
            lastRenewalError = null,
            note = account.note.trim(),
        )
    }

    private fun appendHistoryEntry(
        ticket: QrTicket,
        dryRun: Boolean,
        results: List<SignResult>,
    ) {
        if (results.isEmpty()) return
        val entry = CheckInHistoryEntry.from(
            ticket = ticket,
            dryRun = dryRun,
            results = results,
        )
        var updatedHistory: List<CheckInHistoryEntry> = emptyList()
        _uiState.update { state ->
            val next = (listOf(entry) + state.history).take(MAX_HISTORY_ENTRIES)
            updatedHistory = next
            state.copy(history = next)
        }
        historyStore.save(updatedHistory)
    }

    private fun mergeRefreshedAccountIfNeeded(result: SignResult, snapshot: Account? = null) {
        val refreshed = result.refreshedAccount
        if (refreshed != null) {
            val snapshotHadBearer = !snapshot?.bearer.isNullOrBlank()
            val refreshedHasBearer = !refreshed.bearer.isNullOrBlank()
            val staleBearerToClear = if (snapshotHadBearer && !refreshedHasBearer) snapshot?.bearer else null
            accountStore.updateSessionPreservingEnabled(
                updated = refreshed,
                verifiedName = null,
                clearingStaleBearer = staleBearerToClear,
            )
        }
        if (result.state.isSuccessLike) {
            val ts = if (result.timestampMs > 0L) result.timestampMs else nowMillis()
            accountStore.recordLastOkAt(result.accountId, ts)
        } else if (result.state == SignState.AUTH_REQUIRED) {
            accountStore.recordRenewalFailure(result.accountId, result.diagnosticReason)
        }
    }

    private fun upsertResultInList(list: List<SignResult>, result: SignResult): List<SignResult> {
        val index = list.indexOfFirst { it.accountId == result.accountId }
        return if (index >= 0) {
            list.toMutableList().also { it[index] = result }
        } else {
            list + result
        }
    }

    private fun upsertPartialResultLocked(result: SignResult) {
        val index = activeRunPartialResults.indexOfFirst { it.accountId == result.accountId }
        if (index >= 0) {
            activeRunPartialResults[index] = result
        } else {
            activeRunPartialResults.add(result)
        }
    }

    companion object {
        const val MAX_HISTORY_ENTRIES = 200
        const val TOAST_DURATION_NORMAL_MS = 2_800L
        const val TOAST_DURATION_ERROR_MS = 4_500L

        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(RainCheckViewModel::class.java)) {
                    "Unknown ViewModel class: ${modelClass.name}"
                }
                return RainCheckViewModel(RainCheckApp.get()) as T
            }
        }
    }
}
