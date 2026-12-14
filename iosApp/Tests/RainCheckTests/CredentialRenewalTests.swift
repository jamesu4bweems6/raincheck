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
