import Foundation
import XCTest
@testable import RainCheck

final class DisclaimerConsentTests: XCTestCase {
    @MainActor
    func testOnlyAcceptedRevisionOpensStore() async throws {
        let suite = "raincheck.tests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let notice = "# RainCheck 免责声明\n\n## 作者免责声明\n正文"
        var creations = 0
        let makeStore: @MainActor () -> AppStore = {
            creations += 1
            return AppStore(vault: InMemoryAccountVault())
        }
        let first = DisclaimerConsent(markdown: notice, defaults: defaults, makeStore: makeStore)
        XCTAssertNil(first.store)
        XCTAssertEqual(creations, 0)
        let reopened = DisclaimerConsent(markdown: notice, defaults: defaults, makeStore: makeStore)
        XCTAssertNil(reopened.store)
        reopened.accept()
        reopened.accept()
        XCTAssertNotNil(reopened.store)
        XCTAssertEqual(creations, 1)

        let restart = DisclaimerConsent(
            markdown: notice.replacingOccurrences(of: "\n", with: "\r\n"),
            defaults: defaults, makeStore: makeStore
        )
        XCTAssertNotNil(restart.store)
        let updated = DisclaimerConsent(markdown: notice + "已更新", defaults: defaults, makeStore: makeStore)
        XCTAssertNil(updated.store)
        let missing = DisclaimerConsent(markdown: nil, defaults: defaults, makeStore: makeStore)
        missing.accept()
        XCTAssertNil(missing.store)
        XCTAssertEqual(creations, 2)
    }

    func testDisclaimerBundledWithApp() throws {
        let url = try XCTUnwrap(Bundle.main.url(forResource: "DISCLAIMER", withExtension: "md"))
        let notice = try String(contentsOf: url, encoding: .utf8)
        XCTAssertTrue(notice.contains("## 作者免责声明"))
        XCTAssertNotNil(Bundle.main.url(forResource: "LICENSE", withExtension: nil))
    }
}
