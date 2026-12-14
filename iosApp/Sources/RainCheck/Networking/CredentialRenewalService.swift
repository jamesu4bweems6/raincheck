import Foundation

/// 凭据过期时间解析器（支持 RFC 1123 / RFC 850 HTTP 日期与 JWT `exp` 声明，与 Kotlin `CredentialExpiryParser` 对齐）。
enum CredentialExpiryParser {
    private static let monthMap: [String: Int] = [
        "jan": 1, "feb": 2, "mar": 3, "apr": 4,
        "may": 5, "jun": 6, "jul": 7, "aug": 8,
        "sep": 9, "oct": 10, "nov": 11, "dec": 12
    ]

    /// 解析 `Set-Cookie` 中的 `Expires`（UTC/GMT）为 Epoch 毫秒。
    static func parseHttpDateMillis(_ raw: String) -> Int64? {
        let trimmed = raw
            .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\"")))
        guard !trimmed.isEmpty else { return nil }

        let pattern = #"^(?:[A-Za-z]{3,9},\s*)?(\d{1,2})[\s-]([A-Za-z]{3})[\s-](\d{2,4})\s+(\d{2}):(\d{2}):(\d{2})\s+(?:GMT|UTC)$"#
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else {
            return nil
        }
        let nsRange = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        guard let match = regex.firstMatch(in: trimmed, options: [], range: nsRange),
              match.numberOfRanges == 7 else {
            return nil
        }

        func group(_ idx: Int) -> String? {
            guard let r = Range(match.range(at: idx), in: trimmed) else { return nil }
            return String(trimmed[r])
        }

        guard let day = group(1).flatMap(Int.init),
              let monthName = group(2)?.lowercased(),
              let month = monthMap[monthName],
              let rawYear = group(3).flatMap(Int.init),
              let hour = group(4).flatMap(Int.init),
              let minute = group(5).flatMap(Int.init),
              let second = group(6).flatMap(Int.init) else {
            return nil
        }

        let year: Int
        if (0...69).contains(rawYear) {
            year = 2000 + rawYear
        } else if (70...99).contains(rawYear) {
            year = 1900 + rawYear
        } else {
            year = rawYear
        }

        guard year >= 1970,
              (1...31).contains(day),
              (0...23).contains(hour),
              (0...59).contains(minute),
              (0...60).contains(second) else {
            return nil
        }

        var components = DateComponents()
        components.calendar = Calendar(identifier: .gregorian)
        components.timeZone = TimeZone(secondsFromGMT: 0)
        components.year = year
        components.month = month
        components.day = day
        components.hour = hour
        components.minute = minute
        components.second = min(second, 59)

        guard let date = components.date else { return nil }
        let seconds = date.timeIntervalSince1970
        guard seconds >= 0 else { return nil }
        return Int64((seconds * 1000.0).rounded())
    }

    /// 若 `token` 为三段式 JWT，解析载荷中的 `exp` 字段并返回 Epoch 毫秒。
    static func parseJwtExpiryMillis(_ token: String?) -> Int64? {
        guard var cleaned = token?.trimmingCharacters(in: .whitespacesAndNewlines),
              !cleaned.isEmpty else {
            return nil
        }
        if cleaned.lowercased().hasPrefix("bearer ") {
            cleaned = String(cleaned.dropFirst(7)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let parts = cleaned.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3 else { return nil }
        guard let payloadData = decodeBase64Url(String(parts[1])),
              let json = try? JSONSerialization.jsonObject(with: payloadData) as? [String: Any],
              let rawExp = json["exp"] else {
            return nil
        }

        let expNum: Int64?
        if let num = rawExp as? NSNumber {
            expNum = num.int64Value
        } else if let str = rawExp as? String {
            expNum = Int64(str.trimmingCharacters(in: .whitespacesAndNewlines))
        } else {
            expNum = nil
        }

        guard let value = expNum, value > 0 else { return nil }
        return value > 10_000_000_000 ? value : value * 1000
    }

    static func inferExpiresAtMillis(cookieExpiresAt: Int64?, bearer: String?) -> Int64? {
        if let cookieExpiresAt, cookieExpiresAt > 0 {
            return cookieExpiresAt
        }
        return parseJwtExpiryMillis(bearer)
    }

    private static func decodeBase64Url(_ input: String) -> Data? {
        var base64 = input
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let remainder = base64.count % 4
        if remainder > 0 {
            base64 += String(repeating: "=", count: 4 - remainder)
        }
        return Data(base64Encoded: base64)
    }
}

/// 凭据自动续期策略（与 Kotlin `RenewalPolicy` 100% 对齐）。
struct RenewalPolicy: Codable, Equatable, Sendable {
    static let minIntervalMs: Int64 = 15 * 60 * 1000
    static let defaultIntervalMs: Int64 = 6 * 60 * 60 * 1000
    static let defaultRenewBeforeExpiryMs: Int64 = 24 * 60 * 60 * 1000
    static let presetIntervalHours: [Int] = [1, 6, 12, 24]

    let enabled: Bool
    let intervalMs: Int64
    let renewBeforeExpiryMs: Int64
    let concurrency: Int
    let staggerMs: Int64
    let maxAttempts: Int
    let baseBackoffMs: Int64
    let includeDisabled: Bool

    init(
        enabled: Bool = true,
        intervalMs: Int64 = Self.defaultIntervalMs,
        renewBeforeExpiryMs: Int64 = Self.defaultRenewBeforeExpiryMs,
        concurrency: Int = 3,
        staggerMs: Int64 = 150,
        maxAttempts: Int = 2,
        baseBackoffMs: Int64 = 600,
        includeDisabled: Bool = false
    ) {
        self.enabled = enabled
        self.intervalMs = max(Self.minIntervalMs, intervalMs)
        self.renewBeforeExpiryMs = max(0, renewBeforeExpiryMs)
        self.concurrency = min(max(1, concurrency), 16)
        self.staggerMs = min(max(0, staggerMs), 5000)
        self.maxAttempts = min(max(1, maxAttempts), 5)
        self.baseBackoffMs = min(max(0, baseBackoffMs), 10_000)
        self.includeDisabled = includeDisabled
    }
}

/// 单账号续期结果状态。
enum RenewalState: String, Codable, Equatable, Sendable {
    case renewed = "RENEWED"
    case skippedFresh = "SKIPPED_FRESH"
    case skippedDisabled = "SKIPPED_DISABLED"
    case noCredential = "NO_CREDENTIAL"
    case authExpired = "AUTH_EXPIRED"
    case networkError = "NETWORK_ERROR"

    var displayTitle: String {
        switch self {
        case .renewed:
            return "续期成功"
        case .skippedFresh:
            return "无需续期"
        case .skippedDisabled:
            return "已停用"
        case .noCredential:
            return "未配置凭据"
        case .authExpired:
            return "凭据已失效"
        case .networkError:
            return "网络异常"
        }
    }

    var isFailure: Bool {
        self == .authExpired || self == .networkError
    }
}

/// 单账号续期结果（`CodingKeys` 永久排除 `refreshedAccount` 与 `clearedStaleBearer`，确保零明文凭据导出）。
struct RenewalResult: Codable, Equatable, Sendable {
    let accountId: String
    let label: String
    let host: String
    let state: RenewalState
    let message: String
    let rotated: Bool
    let verifiedName: String?
    let expiresAt: Int64?
    let elapsedMs: Int64
    let timestampMs: Int64
    let refreshedAccount: Account?
    let clearedStaleBearer: String?

    enum CodingKeys: String, CodingKey {
        case accountId
        case label
        case host
        case state
        case message
        case rotated
        case verifiedName
        case expiresAt
        case elapsedMs
        case timestampMs
    }

    init(
        accountId: String,
        label: String,
        host: String,
        state: RenewalState,
        message: String,
        rotated: Bool = false,
        verifiedName: String? = nil,
        expiresAt: Int64? = nil,
        elapsedMs: Int64 = 0,
        timestampMs: Int64 = RainCheckTime.nowMillis(),
        refreshedAccount: Account? = nil,
        clearedStaleBearer: String? = nil
    ) {
        self.accountId = accountId
        self.label = label
        self.host = host
        self.state = state
        self.message = message
        self.rotated = rotated
        self.verifiedName = verifiedName
        self.expiresAt = expiresAt
        self.elapsedMs = elapsedMs
        self.timestampMs = timestampMs
        self.refreshedAccount = refreshedAccount
        self.clearedStaleBearer = clearedStaleBearer
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.accountId = try container.decode(String.self, forKey: .accountId)
        self.label = try container.decode(String.self, forKey: .label)
        self.host = try container.decode(String.self, forKey: .host)
        self.state = try container.decode(RenewalState.self, forKey: .state)
        self.message = try container.decode(String.self, forKey: .message)
        self.rotated = try container.decodeIfPresent(Bool.self, forKey: .rotated) ?? false
        self.verifiedName = try container.decodeIfPresent(String.self, forKey: .verifiedName)
        self.expiresAt = try container.decodeIfPresent(Int64.self, forKey: .expiresAt)
        self.elapsedMs = try container.decodeIfPresent(Int64.self, forKey: .elapsedMs) ?? 0
        self.timestampMs = try container.decodeIfPresent(Int64.self, forKey: .timestampMs) ?? 0
        self.refreshedAccount = nil
        self.clearedStaleBearer = nil
    }

    func withoutCredentials() -> RenewalResult {
        RenewalResult(
            accountId: accountId,
            label: label,
            host: host,
            state: state,
            message: CredentialSanitizer.sanitizeDiagnosticSnippet(message, maxLength: 240) ?? state.displayTitle,
            rotated: rotated,
            verifiedName: verifiedName,
            expiresAt: expiresAt,
            elapsedMs: elapsedMs,
            timestampMs: timestampMs,
            refreshedAccount: nil,
            clearedStaleBearer: nil
        )
    }
}

/// 批量续期汇总报告。
struct RenewalBatchReport: Codable, Equatable, Sendable {
    let startedAtMs: Int64
    let finishedAtMs: Int64
    let forced: Bool
    let results: [RenewalResult]

    var renewedCount: Int {
        results.filter { $0.state == .renewed }.count
    }

    var rotatedCount: Int {
        results.filter { $0.state == .renewed && $0.rotated }.count
    }

    var skippedCount: Int {
        results.filter { $0.state == .skippedFresh || $0.state == .skippedDisabled }.count
    }

    var authExpiredCount: Int {
        results.filter { $0.state == .authExpired }.count
    }

    var networkErrorCount: Int {
        results.filter { $0.state == .networkError }.count
    }
}

/// 自动续期用户偏好设置。
struct AutoRenewalSettings: Codable, Equatable, Sendable {
    static let minIntervalHours: Int = 1
    static let defaultIntervalHours: Int = 6
    static let maxIntervalHours: Int = 168

    var enabled: Bool
    var intervalHours: Int
    var lastRunAt: Int64?

    init(
        enabled: Bool = true,
        intervalHours: Int = Self.defaultIntervalHours,
        lastRunAt: Int64? = nil
    ) {
        self.enabled = enabled
        self.intervalHours = min(max(Self.minIntervalHours, intervalHours), Self.maxIntervalHours)
        self.lastRunAt = lastRunAt
    }

    var intervalMs: Int64 {
        Int64(min(max(Self.minIntervalHours, intervalHours), Self.maxIntervalHours)) * 3_600_000
    }

    func toPolicy(includeDisabled: Bool = false) -> RenewalPolicy {
        RenewalPolicy(
            enabled: enabled,
            intervalMs: intervalMs,
            includeDisabled: includeDisabled
        )
    }
}

protocol AutoRenewalSettingsStoring: Sendable {
    func load() -> AutoRenewalSettings
    func save(_ settings: AutoRenewalSettings)
}

final class UserDefaultsAutoRenewalSettingsStore: AutoRenewalSettingsStoring, @unchecked Sendable {
    private static let enabledKey = "raincheck.autoRenewal.enabled"
    private static let intervalHoursKey = "raincheck.autoRenewal.intervalHours"
    private static let lastRunAtKey = "raincheck.autoRenewal.lastRunAt"

    private let defaults: UserDefaults
    private let lock = NSLock()

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func load() -> AutoRenewalSettings {
        lock.lock()
        defer { lock.unlock() }
        let enabled = defaults.object(forKey: Self.enabledKey) as? Bool ?? true
        let rawHours = defaults.object(forKey: Self.intervalHoursKey) as? Int ?? AutoRenewalSettings.defaultIntervalHours
        let rawLastRun = defaults.object(forKey: Self.lastRunAtKey) as? Int64
        return AutoRenewalSettings(
            enabled: enabled,
            intervalHours: rawHours,
            lastRunAt: (rawLastRun ?? 0) > 0 ? rawLastRun : nil
        )
    }

    func save(_ settings: AutoRenewalSettings) {
        lock.lock()
        defer { lock.unlock() }
        defaults.set(settings.enabled, forKey: Self.enabledKey)
        defaults.set(settings.intervalHours, forKey: Self.intervalHoursKey)
        if let lastRunAt = settings.lastRunAt, lastRunAt > 0 {
            defaults.set(lastRunAt, forKey: Self.lastRunAtKey)
        } else {
            defaults.removeObject(forKey: Self.lastRunAtKey)
        }
    }
}

final class InMemoryAutoRenewalSettingsStore: AutoRenewalSettingsStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var settings: AutoRenewalSettings

    init(initial: AutoRenewalSettings = AutoRenewalSettings()) {
        self.settings = initial
    }

    func load() -> AutoRenewalSettings {
        lock.lock()
        defer { lock.unlock() }
        return settings
    }

    func save(_ settings: AutoRenewalSettings) {
        lock.lock()
        defer { lock.unlock() }
        self.settings = settings
    }
}

/// 并发控制辅助（严格支持任务取消）。
private actor RenewalSemaphore {
    private var permits: Int
    private var waiters: [(id: UUID, continuation: CheckedContinuation<Void, Error>)] = []

    init(value: Int) {
        self.permits = max(1, value)
    }

    func acquire() async throws {
        if Task.isCancelled {
            throw CancellationError()
        }
        if permits > 0 {
            permits -= 1
            return
        }
        let waiterId = UUID()
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                waiters.append((waiterId, continuation))
            }
        } onCancel: {
            Task { await self.cancelWaiter(id: waiterId) }
        }
    }

    func release() {
        if !waiters.isEmpty {
            let next = waiters.removeFirst()
            next.continuation.resume(returning: ())
        } else {
            permits += 1
        }
    }

    private func cancelWaiter(id: UUID) {
        if let idx = waiters.firstIndex(where: { $0.id == id }) {
            let waiter = waiters.remove(at: idx)
            waiter.continuation.resume(throwing: CancellationError())
        }
    }
}

/// 登录凭据自动续期引擎（与 Kotlin `core/CredentialRenewalService` 100% 行为对齐）。
final class CredentialRenewalService: Sendable {
    private let client: RainCheckClient
    private let clock: @Sendable () -> Int64

    init(
        client: RainCheckClient,
        clock: @escaping @Sendable () -> Int64 = { RainCheckTime.nowMillis() }
    ) {
        self.client = client
        self.clock = clock
    }

    func isExpiringSoon(
        _ account: Account,
        nowMs: Int64? = nil,
        renewBeforeExpiryMs: Int64 = RenewalPolicy.defaultRenewBeforeExpiryMs
    ) -> Bool {
        let now = nowMs ?? clock()
        guard let exp = account.credentialExpiresAt ?? CredentialExpiryParser.parseJwtExpiryMillis(account.bearer) else {
            return false
        }
        return (exp - now) <= renewBeforeExpiryMs
    }

    func needsRenewal(
        _ account: Account,
        policy: RenewalPolicy = RenewalPolicy(),
        nowMs: Int64? = nil,
        force: Bool = false
    ) -> Bool {
        let now = nowMs ?? clock()
        guard account.hasCredential else { return false }
        guard account.enabled || policy.includeDisabled else { return false }
        if force { return true }
        if account.isAuthInvalidated { return true }
        if isExpiringSoon(account, nowMs: now, renewBeforeExpiryMs: policy.renewBeforeExpiryMs) {
            return true
        }
        guard let lastAlive = account.effectiveLastAliveAt else {
            return true
        }
        return (now - lastAlive) >= policy.intervalMs
    }

    func renewOne(
        account: Account,
        policy: RenewalPolicy = RenewalPolicy(),
        force: Bool = false
    ) async -> RenewalResult {
        let startedMs = clock()
        if !account.enabled && !policy.includeDisabled {
            return RenewalResult(
                accountId: account.id,
                label: account.label,
                host: account.host,
                state: .skippedDisabled,
                message: "账号已停用，已跳过续期",
                expiresAt: account.credentialExpiresAt,
                elapsedMs: 0,
                timestampMs: startedMs
            )
        }
        if !account.hasCredential {
            return RenewalResult(
                accountId: account.id,
                label: account.label,
                host: account.host,
                state: .noCredential,
                message: "账号未配置登录凭据",
                elapsedMs: 0,
                timestampMs: startedMs
            )
        }
        if !needsRenewal(account, policy: policy, nowMs: startedMs, force: force) {
            return RenewalResult(
                accountId: account.id,
                label: account.label,
                host: account.host,
                state: .skippedFresh,
                message: "凭据仍在有效保活窗口内",
                expiresAt: account.credentialExpiresAt,
                elapsedMs: 0,
                timestampMs: startedMs
            )
        }

        let snapshotHadBearer = !(account.bearer?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
        var lastErrorMsg = "网络连接异常"

        for attempt in 1...policy.maxAttempts {
            if Task.isCancelled {
                break
            }
            do {
                let verified = try await client.fetchMe(account: account)
                let now = clock()
                var refreshed = verified.refreshedAccount ?? account
                refreshed.lastOkAt = max(now, refreshed.lastOkAt ?? 0)
                refreshed.lastRenewedAt = now
                refreshed.lastRenewalError = nil

                let refreshedHasBearer = !(refreshed.bearer?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
                let staleBearerToClear = (snapshotHadBearer && !refreshedHasBearer) ? account.bearer : nil
                let rotated = (refreshed.bearer != account.bearer)
                    || (refreshed.sessionId != account.sessionId)
                    || (refreshed.csrfToken != account.csrfToken)
                    || (staleBearerToClear != nil)

                let summaryMsg: String
                if staleBearerToClear != nil {
                    summaryMsg = "已清理失效 Bearer 并通过 Cookie 完成续期"
                } else if rotated {
                    summaryMsg = "已获取并更新服务端新凭据"
                } else if let newExp = refreshed.credentialExpiresAt,
                          newExp != account.credentialExpiresAt {
                    summaryMsg = "已延长会话有效期"
                } else {
                    summaryMsg = "会话保活成功"
                }

                return RenewalResult(
                    accountId: account.id,
                    label: refreshed.label,
                    host: account.host,
                    state: .renewed,
                    message: summaryMsg,
                    rotated: rotated,
                    verifiedName: verified.name,
                    expiresAt: refreshed.credentialExpiresAt,
                    elapsedMs: max(0, now - startedMs),
                    timestampMs: now,
                    refreshedAccount: refreshed,
                    clearedStaleBearer: staleBearerToClear
                )
            } catch let error as RainCheckClientError {
                switch error {
                case .authFailed(let detail):
                    let now = clock()
                    let safeMsg = CredentialSanitizer.sanitizeDiagnosticSnippet(detail, maxLength: 180)
                        ?? "登录凭据已失效，请重新登录"
                    return RenewalResult(
                        accountId: account.id,
                        label: account.label,
                        host: account.host,
                        state: .authExpired,
                        message: safeMsg,
                        expiresAt: account.credentialExpiresAt,
                        elapsedMs: max(0, now - startedMs),
                        timestampMs: now
                    )
                default:
                    lastErrorMsg = CredentialSanitizer.sanitizeDiagnosticSnippet(
                        error.localizedDescription,
                        maxLength: 180
                    ) ?? "网络请求失败"
                }
            } catch is CancellationError {
                break
            } catch {
                lastErrorMsg = CredentialSanitizer.sanitizeDiagnosticSnippet(
                    error.localizedDescription,
                    maxLength: 180
                ) ?? "网络请求失败"
            }

            if attempt < policy.maxAttempts && policy.baseBackoffMs > 0 {
                let shift = min(attempt - 1, 4)
                let waitMs = min(policy.baseBackoffMs * Int64(1 << shift), 5000)
                try? await Task.sleep(nanoseconds: UInt64(waitMs) * 1_000_000)
            }
        }

        let finished = clock()
        return RenewalResult(
            accountId: account.id,
            label: account.label,
            host: account.host,
            state: .networkError,
            message: lastErrorMsg,
            expiresAt: account.credentialExpiresAt,
            elapsedMs: max(0, finished - startedMs),
            timestampMs: finished
        )
    }

    func renewAll(
        accounts: [Account],
        policy: RenewalPolicy = RenewalPolicy(),
        force: Bool = false,
        onProgress: (@Sendable (RenewalResult) async -> Void)? = nil
    ) async -> RenewalBatchReport {
        let startedMs = clock()
        guard !accounts.isEmpty else {
            return RenewalBatchReport(
                startedAtMs: startedMs,
                finishedAtMs: clock(),
                forced: force,
                results: []
            )
        }

        let semaphore = RenewalSemaphore(value: policy.concurrency)
        var indexedResults: [(Int, RenewalResult)] = []
        indexedResults.reserveCapacity(accounts.count)

        await withTaskGroup(of: (Int, RenewalResult)?.self) { group in
            for (index, account) in accounts.enumerated() {
                group.addTask { [self] in
                    let due = self.needsRenewal(account, policy: policy, nowMs: startedMs, force: force)
                    if policy.staggerMs > 0 && index > 0 && due {
                        let stagger = min(Int64(index) * policy.staggerMs, 2000)
                        try? await Task.sleep(nanoseconds: UInt64(stagger) * 1_000_000)
                    }
                    if Task.isCancelled { return nil }

                    let result: RenewalResult
                    if due {
                        do {
                            try await semaphore.acquire()
                        } catch {
                            return nil
                        }
                        result = await self.renewOne(account: account, policy: policy, force: force)
                        await semaphore.release()
                    } else {
                        result = await self.renewOne(account: account, policy: policy, force: force)
                    }
                    if let onProgress {
                        await onProgress(result)
                    }
                    return (index, result)
                }
            }

            for await item in group {
                if let item {
                    indexedResults.append(item)
                }
            }
        }

        let ordered = indexedResults
            .sorted { $0.0 < $1.0 }
            .map(\.1)

        return RenewalBatchReport(
            startedAtMs: startedMs,
            finishedAtMs: clock(),
            forced: force,
            results: ordered
        )
    }
}
