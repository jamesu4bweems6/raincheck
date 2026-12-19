import SwiftUI
#if canImport(BackgroundTasks)
import BackgroundTasks
#endif

@main
@MainActor
struct RainCheckApp: App {
    static let backgroundRefreshTaskId = "cn.raincheck.ios.credential-refresh"

    @StateObject private var consent: DisclaimerConsent
    @Environment(\.scenePhase) private var scenePhase

    init() {
        let consent = DisclaimerConsent()
        _consent = StateObject(wrappedValue: consent)
        // 在启动时注册一次，即使旧版本留下的刷新请求在同意前唤醒应用也能安全结束。
        Self.registerBackgroundRefreshIfSupported(consent: consent)
        #if canImport(BackgroundTasks)
        if consent.store == nil {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.backgroundRefreshTaskId)
        }
        #endif
    }

    var body: some Scene {
        WindowGroup {
            if let store = consent.store {
                RootTabView(store: store)
                    .tint(LiquidPalette.accent)
                    .task { await store.performAutoRenewalIfNeeded() }
            } else {
                DisclaimerGate(lines: consent.lines, onAccept: consent.accept)
                    .tint(LiquidPalette.accent)
            }
        }
        .onChange(of: scenePhase) { newPhase in
            guard let store = consent.store else { return }
            switch newPhase {
            case .active:
                store.triggerAutoRenewalIfNeeded()
            case .background:
                Self.scheduleBackgroundRefresh(
                    enabled: store.autoRenewalEnabled,
                    intervalHours: store.autoRenewalIntervalHours
                )
            default:
                break
            }
        }
    }

    private static func registerBackgroundRefreshIfSupported(consent: DisclaimerConsent) {
        #if canImport(BackgroundTasks)
        BGTaskScheduler.shared.register(
            forTaskWithIdentifier: Self.backgroundRefreshTaskId,
            using: .main
        ) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            let worker = Task { @MainActor in
                guard let currentStore = consent.store else {
                    refreshTask.setTaskCompleted(success: false)
                    return
                }
                await currentStore.performAutoRenewalIfNeeded()
                Self.scheduleBackgroundRefresh(
                    enabled: currentStore.autoRenewalEnabled,
                    intervalHours: currentStore.autoRenewalIntervalHours
                )
                refreshTask.setTaskCompleted(success: true)
            }
            refreshTask.expirationHandler = {
                worker.cancel()
            }
        }
        #endif
    }

    private static func scheduleBackgroundRefresh(enabled: Bool, intervalHours: Int) {
        #if canImport(BackgroundTasks)
        if !enabled {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: backgroundRefreshTaskId)
            return
        }
        let request = BGAppRefreshTaskRequest(identifier: backgroundRefreshTaskId)
        let halfIntervalSeconds = max(1800.0, Double(intervalHours) * 1800.0)
        request.earliestBeginDate = Date(timeIntervalSinceNow: min(halfIntervalSeconds, 12 * 3600.0))
        try? BGTaskScheduler.shared.submit(request)
        #endif
    }
}
