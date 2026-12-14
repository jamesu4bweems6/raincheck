import SwiftUI
#if canImport(BackgroundTasks)
import BackgroundTasks
#endif

@main
struct RainCheckApp: App {
    static let backgroundRefreshTaskId = "cn.raincheck.ios.credential-refresh"

    @StateObject private var store = AppStore()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootTabView(store: store)
                .tint(LiquidPalette.accent)
                .task {
                    registerBackgroundRefreshIfSupported()
                    await store.performAutoRenewalIfNeeded()
                }
        }
        .onChange(of: scenePhase) { newPhase in
            switch newPhase {
            case .active:
                store.triggerAutoRenewalIfNeeded()
            case .background:
                scheduleBackgroundRefreshIfNeeded()
            default:
                break
            }
        }
    }

    private func registerBackgroundRefreshIfSupported() {
        #if canImport(BackgroundTasks)
        let currentStore = store
        BGTaskScheduler.shared.register(
            forTaskWithIdentifier: Self.backgroundRefreshTaskId,
            using: nil
        ) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            let worker = Task { @MainActor in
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

    private func scheduleBackgroundRefreshIfNeeded() {
        Self.scheduleBackgroundRefresh(
            enabled: store.autoRenewalEnabled,
            intervalHours: store.autoRenewalIntervalHours
        )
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
