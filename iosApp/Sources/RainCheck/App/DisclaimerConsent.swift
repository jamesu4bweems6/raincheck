import Combine
import CryptoKit
import Foundation

/// 只有当前声明已获同意时才创建 AppStore，前台界面和后台任务共用这一入口。
@MainActor
final class DisclaimerConsent: ObservableObject {
    @Published private(set) var store: AppStore?
    let lines: [String]

    private static let key = "raincheck.disclaimer.acceptedRevision"
    private let defaults: UserDefaults
    private let revision: Data?
    private let makeStore: @MainActor () -> AppStore

    convenience init() {
        let markdown = Bundle.main.url(forResource: "DISCLAIMER", withExtension: "md")
            .flatMap { try? String(contentsOf: $0, encoding: .utf8) }
        self.init(markdown: markdown, defaults: .standard) { AppStore() }
    }

    init(markdown: String?, defaults: UserDefaults, makeStore: @escaping @MainActor () -> AppStore) {
        self.defaults = defaults
        self.makeStore = makeStore
        let paragraphs = (markdown ?? "").components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        guard paragraphs.count > 1, paragraphs[0].hasPrefix("# ") else {
            lines = []
            revision = nil
            return
        }
        lines = paragraphs
        let digest = Data(SHA256.hash(data: Data(paragraphs.joined(separator: "\n").utf8)))
        revision = digest
        if defaults.data(forKey: Self.key) == digest {
            store = makeStore()
        }
    }

    func accept() {
        guard store == nil, let revision else { return }
        defaults.set(revision, forKey: Self.key)
        store = makeStore()
    }
}
