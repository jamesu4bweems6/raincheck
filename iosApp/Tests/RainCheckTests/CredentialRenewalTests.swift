import Foundation
import XCTest
@testable import RainCheck

final class CredentialRenewalTests: XCTestCase {

    override func tearDown() {
        MockURLProtocol.reset()
        super.tearDown()
    }

    func testExpiryParserParsesHttpDatesAndJwtExp() {
        let rfc1123 = CredentialExpiryParser.parseHttpDateMillis("Tue, 23 Nov 2027 11:52:14 GMT")
        let rfc850 = CredentialExpiryParser.parseHttpDateMillis("Tue, 23-Nov-2027 11:52:14 GMT")
        XCTAssertEqual(rfc1123, 1_826_970_734_000)
        XCTAssertEqual(rfc850, 1_826_970_734_000)
        XCTAssertNil(CredentialExpiryParser.parseHttpDateMillis("not-a-date"))

        let jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1MTAwMSIsImV4cCI6MTgyNjk3MDczNH0.sig"
        XCTAssertEqual(CredentialExpiryParser.parseJwtExpiryMillis(jwt), 1_826_970_734_000)
        XCTAssertEqual(CredentialExpiryParser.parseJwtExpiryMillis("Bearer \(jwt)"), 1_826_970_734_000)
        XCTAssertNil(CredentialExpiryParser.parseJwtExpiryMillis("opaque-non-jwt"))
    }

    func testNeedsRenewalEvaluatesFreshnessExpiryWindowAndDisabled() {
        let now: Int64 = 1_770_000_000_000
        let session = MockNetworkSupport.makeSession { _ in
            MockHTTPResponse.json(200, #"{"code":0,"data":{}}"#)
        }
        let client = RainCheckClient(session: session, profile: ProtocolCatalog.loadBundled())
        let service = CredentialRenewalService(client: client, clock: { now })
        let policy = RenewalPolicy(
            intervalMs: 6 * 3_600_000,
            renewBeforeExpiryMs: 24 * 3_600_000
        )

        let fresh = Account(
            id: "a1",
            label: "新鲜账号",
            sessionId: "sid-1",
            lastRenewedAt: now - 3_600_000,
            credentialExpiresAt: now + 72 * 3_600_000
        )
        XCTAssertFalse(service.needsRenewal(fresh, policy: policy, nowMs: now, force: false))
        XCTAssertTrue(service.needsRenewal(fresh, policy: policy, nowMs: now, force: true))

        var expiringSoon = fresh
        expiringSoon.credentialExpiresAt = now + 12 * 3_600_000
        XCTAssertTrue(service.needsRenewal(expiringSoon, policy: policy, nowMs: now, force: false))

        var stale = fresh
        stale.lastRenewedAt = now - 7 * 3_600_000
        XCTAssertTrue(service.needsRenewal(stale, policy: policy, nowMs: now, force: false))

        var disabled = stale
        disabled.enabled = false
        XCTAssertFalse(service.needsRenewal(disabled, policy: policy, nowMs: now, force: false))
    }

    func testRenewOneRotatesCredentialsAndExcludesSecretsFromEncodedJson() async throws {
        let fixedNow: Int64 = 1_770_000_000_000
        let session = MockNetworkSupport.makeSession { request in
            XCTAssertEqual(request.url?.path, "/api/v3/user/basic-info")
            return MockHTTPResponse.json(
                200,
                #"{"code":0,"msg":"ok","data":{"id":"u1001","name":"张三"}}"#,
                headers: [
                    "set-auth": "Bearer rotated-ios-bearer-999",
                    "Set-Cookie": "sessionid=rotated-ios-sid-999; Max-Age=604800; Path=/; HttpOnly, csrftoken=rotated-ios-csrf-999; Path=/"
                ]
            )
        }
        let client = RainCheckClient(session: session, profile: ProtocolCatalog.loadBundled())
        let service = CredentialRenewalService(client: client, clock: { fixedNow })

        let account = Account(
            id: "ios-acc-1",
            label: "雨课堂用户(1234)",
            sessionId: "old-sid",
            csrfToken: "old-csrf"
        )
        let result = await service.renewOne(account: account)
        XCTAssertEqual(result.state, .renewed)
        XCTAssertTrue(result.rotated)
        XCTAssertEqual(result.verifiedName, "张三")
        XCTAssertEqual(result.refreshedAccount?.bearer, "rotated-ios-bearer-999")
        XCTAssertEqual(result.refreshedAccount?.sessionId, "rotated-ios-sid-999")
        XCTAssertEqual(result.refreshedAccount?.csrfToken, "rotated-ios-csrf-999")
        XCTAssertEqual(result.refreshedAccount?.lastRenewedAt, fixedNow)
        XCTAssertNotNil(result.expiresAt)

        // 确认 RenewalResult.CodingKeys 永久排除明文凭据
        let encoded = try JSONEncoder().encode(result)
        let encodedText = String(data: encoded, encoding: .utf8) ?? ""
        XCTAssertFalse(encodedText.contains("rotated-ios-bearer-999"))
        XCTAssertFalse(encodedText.contains("rotated-ios-sid-999"))
        XCTAssertFalse(encodedText.contains("rotated-ios-csrf-999"))
        XCTAssertFalse(encodedText.contains("refreshedAccount"))
    }

    @MainActor
    func testVerifyAllIncludesDisabledAndUnselectedAccountsAndSeparatesFailures() async throws {
        let requests = LockedBox<[String]>([])
        let session = MockNetworkSupport.makeSession { request in
            XCTAssertEqual(request.url?.path, "/api/v3/user/basic-info")
            let auth = MockNetworkSupport.headerValue("Authorization", in: request) ?? ""
            requests.withLock { $0.append(auth) }
            switch auth {
            case "Bearer fresh":
                return .json(
                    200, #"{"code":0,"data":{"id":"user-1","name":"服务端姓名"}}"#,
                    headers: ["set-auth": "Bearer rotated"]
                )
            case "Bearer disabled":
                return .json(401, #"{"code":40100,"msg":"登录态已失效"}"#)
            default:
                return .json(503, #"{"code":503,"msg":"服务暂不可用"}"#)
            }
        }
        let vault = InMemoryAccountVault(initial: [
            Account(id: "fresh", label: "主账号", bearer: "fresh", lastOkAt: RainCheckTime.nowMillis()),
            Account(id: "disabled", label: "已停用", bearer: "disabled", enabled: false),
            Account(id: "offline", label: "离线", bearer: "offline", lastOkAt: 123),
            Account(id: "empty", label: "无凭据")
        ])
        let store = AppStore(vault: vault, session: session)
        store.setAutoRenewalEnabled(false)
        store.selectedAccountIds.remove("fresh")
        let selected = store.selectedAccountIds
        await store.verifyAllAccounts()

        XCTAssertEqual(requests.get().sorted(), ["Bearer disabled", "Bearer fresh", "Bearer offline"])
        XCTAssertTrue(store.canStartCredentialBatch)
        XCTAssertFalse(store.isVerifyingAllAccounts)
        XCTAssertTrue(store.verifyingAccountIds.isEmpty)
        XCTAssertEqual(store.selectedAccountIds, selected)
        XCTAssertNil(store.lastAutoRenewalAt)
        XCTAssertFalse(store.autoRenewalEnabled)
        XCTAssertEqual(store.toastMessage, "验证完成，有效 1 · 失效 1 · 网络异常 1 · 无凭据 1")
        XCTAssertEqual(store.verificationResults["offline"], .networkError)
        let saved = vault.load()
        let fresh = try XCTUnwrap(saved.first { $0.id == "fresh" })
        XCTAssertEqual(fresh.label, "主账号")
        XCTAssertEqual(fresh.bearer, "rotated")
        XCTAssertEqual(fresh.userId, "user-1")
        let disabled = try XCTUnwrap(saved.first { $0.id == "disabled" })
        XCTAssertFalse(disabled.enabled)
        XCTAssertTrue(disabled.isAuthInvalidated)
        let offline = try XCTUnwrap(saved.first { $0.id == "offline" })
        XCTAssertFalse(offline.isAuthInvalidated)
        XCTAssertEqual(offline.lastOkAt, 123)
        XCTAssertEqual(offline.bearer, "offline")
        XCTAssertTrue(store.history.isEmpty)
    }

    @MainActor
    func testVerifyAllCanRecoverADisabledAccountWithoutEnablingIt() async throws {
        let attempts = LockedBox(0)
        let session = MockNetworkSupport.makeSession { _ in
            let attempt = attempts.withLock { count in
                count += 1
                return count
            }
            if attempt == 1 {
                return .json(503, #"{"code":503,"msg":"服务暂不可用"}"#)
            }
            return .json(200, #"{"code":0,"data":{"id":"user-2"}}"#)
        }
        let disabled = Account(
            id: "disabled", label: "已停用", sessionId: "saved-session",
            enabled: false, lastRenewalError: "上次登录失效"
        )
        let vault = InMemoryAccountVault(initial: [disabled])
        let store = AppStore(vault: vault, session: session)
        await store.verifyAllAccounts()
        XCTAssertEqual(vault.load(), [disabled])
        XCTAssertEqual(store.verificationResults["disabled"], .networkError)

        await store.verifyAllAccounts()
        XCTAssertEqual(attempts.get(), 2)
        XCTAssertEqual(store.toastMessage, "验证完成，有效 1")
        XCTAssertEqual(store.verificationResults["disabled"], .renewed)
        XCTAssertTrue(store.selectedAccountIds.isEmpty)
        let saved = try XCTUnwrap(vault.load().first)
        XCTAssertFalse(saved.enabled)
        XCTAssertFalse(saved.isAuthInvalidated)
        XCTAssertNotNil(saved.lastOkAt)
    }

    @MainActor
    func testVerifyAllWithoutCredentialsMakesNoRequests() async throws {
        let session = MockNetworkSupport.makeSession { _ in
            XCTFail("无凭据时不应发起网络请求")
            return .json(500, "{}")
        }
        let store = AppStore(vault: InMemoryAccountVault(), session: session)
        await store.verifyAllAccounts()
        XCTAssertTrue(store.canStartCredentialBatch)
        try store.addOrUpdateAccount(Account(id: "empty", label: "无凭据"))
        await store.verifyAllAccounts()
        XCTAssertEqual(store.toastMessage, "没有可验证的账号凭据")
        XCTAssertTrue(store.canStartCredentialBatch)
    }

    @MainActor
    func testAppStoreAutoRenewalUpdatesVaultMarksExpiredAndPersistsSettings() async {
        let hitCount = LockedBox(0)
        let session = MockNetworkSupport.makeSession { request in
            hitCount.withLock { $0 += 1 }
            let auth = MockNetworkSupport.headerValue("Authorization", in: request) ?? ""
            if auth.contains("tok-expired") {
                return MockHTTPResponse.json(401, #"{"code":40100,"msg":"登录态已失效"}"#)
            }
            return MockHTTPResponse.json(
                200,
                #"{"code":0,"msg":"ok","data":{"id":"u1001","name":"张三"}}"#,
                headers: [
                    "set-auth": "Bearer tok-fresh-new",
                    "Set-Cookie": "sessionid=sid-fresh-new; Max-Age=604800; Path=/"
                ]
            )
        }

        let vault = InMemoryAccountVault(initial: [
            Account(id: "acc-ok", label: "账号1", bearer: "tok-old"),
            Account(id: "acc-bad", label: "账号2", bearer: "tok-expired")
        ])
        let settingsStore = InMemoryAutoRenewalSettingsStore(initial: AutoRenewalSettings(enabled: true, intervalHours: 6))
        let store = AppStore(
            vault: vault,
            profile: ProtocolCatalog.loadBundled(),
            session: session,
            autoRenewalSettingsStore: settingsStore
        )

        await store.performAutoRenewalIfNeeded()
        XCTAssertEqual(hitCount.get(), 2)
        XCTAssertNotNil(store.lastAutoRenewalAt)

        let refreshedOk = store.accounts.first { $0.id == "acc-ok" }
        XCTAssertEqual(refreshedOk?.bearer, "tok-fresh-new")
        XCTAssertEqual(refreshedOk?.sessionId, "sid-fresh-new")
        XCTAssertNil(refreshedOk?.lastRenewalError)

        let expiredAcc = store.accounts.first { $0.id == "acc-bad" }
        XCTAssertTrue(expiredAcc?.isAuthInvalidated == true)

        // 暂停自动续期后不会再触发
        store.setAutoRenewalEnabled(false)
        XCTAssertFalse(settingsStore.load().enabled)
        let beforePaused = hitCount.get()
        await store.performAutoRenewalIfNeeded()
        XCTAssertEqual(hitCount.get(), beforePaused)
    }
}
