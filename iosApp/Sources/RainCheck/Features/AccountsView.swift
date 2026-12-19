import SwiftUI

private enum AccountSheetRoute: Identifiable {
    case phoneLogin
    case manualCreate
    case manualEdit(Account)

    var id: String {
        switch self {
        case .phoneLogin: return "phone-login"
        case .manualCreate: return "manual-create"
        case .manualEdit(let account): return "manual-edit-\(account.id)"
        }
    }
}

struct AccountsView: View {
    @ObservedObject var store: AppStore
    @Environment(\.colorScheme) private var colorScheme

    @State private var activeSheet: AccountSheetRoute?

    private var enabledCount: Int {
        store.accounts.filter(\.enabled).count
    }

    var body: some View {
        NavigationStack {
            ZStack {
                LiquidCanvas()

                if store.accounts.isEmpty {
                    emptyView
                } else {
                    accountListView
                }
            }
            .navigationTitle("账号")
            .toolbar {
                if !store.accounts.isEmpty {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        verifyAllButton
                    }
                    #if compiler(>=6.2)
                    if #available(iOS 26.0, *) {
                        // Give verification and account creation separate Liquid Glass backgrounds.
                        ToolbarSpacer(.fixed, placement: .navigationBarTrailing)
                    }
                    #endif
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Menu {
                        Button {
                            activeSheet = .phoneLogin
                        } label: {
                            Label("手机号验证码登录", systemImage: "iphone")
                        }

                        Button {
                            activeSheet = .manualCreate
                        } label: {
                            Label("手动导入", systemImage: "key.horizontal")
                        }
                    } label: {
                        Image(systemName: "plus")
                            .font(.body.weight(.medium))
                            .accessibilityLabel("添加账号")
                    }
                }
            }
            .sheet(item: $activeSheet) { route in
                switch route {
                case .phoneLogin:
                    PhoneLoginSheet(store: store)
                case .manualCreate:
                    ManualImportSheet(store: store, editing: nil)
                case .manualEdit(let account):
                    ManualImportSheet(store: store, editing: account)
                }
            }
        }
    }

    private var emptyView: some View {
        VStack(spacing: 24) {
            LiquidEmptyState(
                symbol: "person.crop.circle.badge.plus",
                title: "还没有账号",
                message: "点击右上角 + 或下方按钮，通过手机号验证码登录或手动导入凭据，集中管理多个雨课堂账号。"
            )

            LiquidGlassGroup(spacing: 12) {
                VStack(spacing: 12) {
                    Button {
                        activeSheet = .phoneLogin
                    } label: {
                        Label("手机号验证码登录", systemImage: "iphone")
                    }
                    .liquidPrimaryButtonStyle(
                        minWidth: nil,
                        horizontalPadding: LiquidMetrics.buttonHorizontalPadding,
                        fullWidth: true
                    )

                    Button {
                        activeSheet = .manualCreate
                    } label: {
                        Label("手动导入", systemImage: "key.horizontal")
                    }
                    .liquidSecondaryButtonStyle(
                        minWidth: nil,
                        horizontalPadding: LiquidMetrics.buttonHorizontalPadding,
                        fullWidth: true
                    )
                }
            }
            .frame(maxWidth: 340)
        }
        .padding(.horizontal, LiquidMetrics.pageHorizontalPadding)
        .padding(.bottom, LiquidMetrics.scrollBottomPadding)
    }

    private var accountListView: some View {
        List {
            Section {
                autoRenewalCard
                    .listRowBackground(LiquidPalette.elevatedSurface(colorScheme))
            }

            Section {
                ForEach(store.accounts) { account in
                    accountRow(account)
                        .listRowBackground(LiquidPalette.elevatedSurface(colorScheme))
                        .listRowSeparatorTint(LiquidPalette.hairline(colorScheme))
                        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                            Button(role: .destructive) {
                                store.deleteAccount(id: account.id)
                            } label: {
                                Label("删除", systemImage: "trash")
                            }

                            Button {
                                activeSheet = .manualEdit(account)
                            } label: {
                                Label("编辑", systemImage: "pencil")
                            }
                        }
                        .swipeActions(edge: .leading, allowsFullSwipe: true) {
                            verifyButton(for: account)
                                .tint(LiquidPalette.accent)
                        }
                        .contextMenu {
                            verifyButton(for: account)

                            Button {
                                activeSheet = .manualEdit(account)
                            } label: {
                                Label("编辑", systemImage: "pencil")
                            }

                            Divider()

                            Button(role: .destructive) {
                                store.deleteAccount(id: account.id)
                            } label: {
                                Label("删除", systemImage: "trash")
                            }
                        }
                }
            } header: {
                Text("共 \(store.accounts.count) 个 · 已启用 \(enabledCount) 个")
                    .font(.footnote.weight(.medium))
                    .monospacedDigit()
                    .foregroundStyle(LiquidPalette.secondaryText)
                    .textCase(nil)
            }

            Section {
                LiquidGlassGroup(spacing: 12) {
                    HStack(spacing: 12) {
                        Button {
                            activeSheet = .phoneLogin
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: "iphone")
                                Text("验证码登录")
                            }
                        }
                        .liquidPrimaryButtonStyle(
                            minWidth: nil,
                            horizontalPadding: LiquidMetrics.buttonCompactHorizontalPadding,
                            fullWidth: true
                        )

                        Button {
                            activeSheet = .manualCreate
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: "key.horizontal")
                                Text("手动导入")
                            }
                        }
                        .liquidSecondaryButtonStyle(
                            minWidth: nil,
                            horizontalPadding: LiquidMetrics.buttonCompactHorizontalPadding,
                            fullWidth: true
                        )
                    }
                }
                .listRowBackground(Color.clear)
                .listRowInsets(
                    EdgeInsets(
                        top: 10,
                        leading: 0,
                        bottom: LiquidMetrics.scrollBottomPadding,
                        trailing: 0
                    )
                )
                .listRowSeparator(.hidden)
            }
            .listSectionSeparator(.hidden)
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
    }

    private var verifyAllButton: some View {
        Button {
            Task { await store.verifyAllAccounts() }
        } label: {
            HStack(spacing: 5) {
                if store.isVerifyingAllAccounts {
                    ProgressView().controlSize(.mini)
                    Text("验证中 \(store.verificationTotal - store.verifyingAccountIds.count)/\(store.verificationTotal)")
                        .monospacedDigit()
                } else {
                    Image(systemName: "checkmark.shield")
                    Text("验证全部凭据")
                }
            }
            .font(.subheadline.weight(.medium))
        }
        .disabled(!store.canStartCredentialBatch || store.isCheckingIn || !store.accounts.contains(where: \.hasCredential))
    }

    private func verifyButton(for account: Account) -> some View {
        Button {
            Task { await store.verifyAccount(id: account.id) }
        } label: {
            Label("验证凭据", systemImage: "checkmark.shield")
        }
        .disabled(store.isVerifyingAllAccounts || store.isRenewingAccounts || store.verifyingAccountIds.contains(account.id))
    }

    private var autoRenewalCard: some View {
        let expiredCount = store.accounts.filter { $0.enabled && $0.isAuthInvalidated }.count
        let hasRenewable = store.accounts.contains { $0.enabled && $0.hasCredential }

        return VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                Image(systemName: "arrow.triangle.2.circlepath")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(store.autoRenewalEnabled ? LiquidPalette.accent : LiquidPalette.secondaryText)
                    .frame(width: 34, height: 34)
                    .background(
                        store.autoRenewalEnabled
                            ? LiquidPalette.accent.opacity(colorScheme == .dark ? 0.16 : 0.10)
                            : LiquidPalette.subtleSurface(colorScheme),
                        in: Circle()
                    )

                VStack(alignment: .leading, spacing: 2) {
                    Text("凭据自动续期")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(LiquidPalette.primaryText)

                    Text(autoRenewalSubtitle(expiredCount: expiredCount))
                        .font(.caption2)
                        .foregroundStyle(expiredCount > 0 ? Color.red : LiquidPalette.secondaryText)
                        .lineLimit(1)
                }

                Spacer(minLength: 8)

                Toggle(
                    "",
                    isOn: Binding(
                        get: { store.autoRenewalEnabled },
                        set: { store.setAutoRenewalEnabled($0) }
                    )
                )
                .labelsHidden()
                .tint(LiquidPalette.accent)
                .accessibilityLabel("开启凭据自动续期")
            }

            HStack(spacing: 6) {
                ForEach(RenewalPolicy.presetIntervalHours, id: \.self) { preset in
                    let selected = store.autoRenewalIntervalHours == preset
                    Button {
                        store.setAutoRenewalIntervalHours(preset)
                    } label: {
                        Text("\(preset)h")
                            .font(.caption.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(selected ? LiquidPalette.accent : LiquidPalette.secondaryText)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(
                                selected
                                    ? LiquidPalette.accent.opacity(colorScheme == .dark ? 0.18 : 0.12)
                                    : LiquidPalette.subtleSurface(colorScheme),
                                in: Capsule()
                            )
                    }
                    .buttonStyle(.plain)
                }

                Spacer(minLength: 8)

                Button {
                    Task {
                        await store.renewAllAccounts(force: true)
                    }
                } label: {
                    HStack(spacing: 4) {
                        if store.isRenewingAccounts {
                            ProgressView()
                                .controlSize(.mini)
                        }
                        Text(store.isRenewingAccounts ? "续期中" : "立即续期")
                            .font(.caption.weight(.medium))
                    }
                    .foregroundStyle(LiquidPalette.accent)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 5)
                    .background(
                        LiquidPalette.accent.opacity(colorScheme == .dark ? 0.18 : 0.12),
                        in: Capsule()
                    )
                }
                .buttonStyle(.plain)
                .disabled(!store.canStartCredentialBatch || !hasRenewable)
            }
        }
        .padding(.vertical, 4)
    }

    private func autoRenewalSubtitle(expiredCount: Int) -> String {
        if expiredCount > 0 {
            return "有 \(expiredCount) 个账号凭据已失效，请重新登录"
        }
        if !store.autoRenewalEnabled {
            return "已暂停前台与后台周期保活"
        }
        if let lastRun = store.lastAutoRenewalAt {
            return "上次续期 \(formatRelativeMillis(lastRun)) · 每 \(store.autoRenewalIntervalHours) 小时保活"
        }
        return "启动与后台每 \(store.autoRenewalIntervalHours) 小时自动滑动保活"
    }

    private func formatRelativeMillis(_ timestampMs: Int64) -> String {
        let delta = max(0, RainCheckTime.nowMillis() - timestampMs)
        let minutes = delta / 60_000
        let hours = minutes / 60
        let days = hours / 24
        if minutes < 1 {
            return "刚刚"
        } else if minutes < 60 {
            return "\(minutes)分钟前"
        } else if hours < 24 {
            return "\(hours)小时前"
        } else {
            return "\(days)天前"
        }
    }

    private func isAccountExpiringSoon(_ account: Account) -> Bool {
        guard let exp = account.credentialExpiresAt
            ?? CredentialExpiryParser.parseJwtExpiryMillis(account.bearer) else {
            return false
        }
        return (exp - RainCheckTime.nowMillis()) <= RenewalPolicy.defaultRenewBeforeExpiryMs
    }

    private func accountRow(_ account: Account) -> some View {
        let isVerifying = store.verifyingAccountIds.contains(account.id)
        let verification = store.verificationResults[account.id]
        let networkError = verification == .networkError
        let isInvalidated = !networkError && (account.enabled || verification != nil) && account.isAuthInvalidated
        let hasActiveCredential = account.enabled && account.hasCredential && !networkError && !isInvalidated
        let isExpiringSoon = hasActiveCredential && isAccountExpiringSoon(account)
        let isReady = hasActiveCredential && account.effectiveLastAliveAt != nil && !isExpiringSoon

        return HStack(spacing: 12) {
            Image(systemName: account.enabled ? "person.crop.circle.fill" : "person.crop.circle")
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(isReady ? LiquidPalette.accent : LiquidPalette.secondaryText)
                .frame(width: 38, height: 38)
                .background(
                    isReady
                        ? LiquidPalette.accent.opacity(colorScheme == .dark ? 0.16 : 0.10)
                        : LiquidPalette.subtleSurface(colorScheme),
                    in: Circle()
                )
                .overlay {
                    Circle()
                        .strokeBorder(
                            isReady
                                ? LiquidPalette.accent.opacity(colorScheme == .dark ? 0.28 : 0.20)
                                : LiquidPalette.hairline(colorScheme),
                            lineWidth: 0.75
                        )
                        .allowsHitTesting(false)
                }

            VStack(alignment: .leading, spacing: 5) {
                Text(account.label)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(account.enabled ? LiquidPalette.primaryText : LiquidPalette.secondaryText)
                    .lineLimit(1)

                Text("\(LiquidPalette.editionDisplayName(forHost: account.host)) · \(account.host)")
                    .font(.caption)
                    .foregroundStyle(LiquidPalette.secondaryText)
                    .lineLimit(1)
                    .truncationMode(.middle)

                HStack(spacing: 6) {
                    accountStatusBadge(
                        caption: statusCaption(for: account, isInvalidated: isInvalidated, isExpiringSoon: isExpiringSoon),
                        isVerifying: isVerifying,
                        isReady: isReady,
                        isInvalidated: isInvalidated,
                        isWarning: isExpiringSoon || networkError
                    )

                    Text(account.authKindLabel)
                        .font(.caption2)
                        .foregroundStyle(LiquidPalette.tertiaryText)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: 8)

            Toggle(
                "",
                isOn: Binding(
                    get: { account.enabled },
                    set: { _ in store.toggleAccountEnabled(id: account.id) }
                )
            )
            .labelsHidden()
            .tint(LiquidPalette.accent)
            .accessibilityLabel("启用 \(account.label)")
        }
        .padding(.vertical, 6)
    }

    @ViewBuilder
    private func accountStatusBadge(
        caption: String,
        isVerifying: Bool,
        isReady: Bool,
        isInvalidated: Bool,
        isWarning: Bool
    ) -> some View {
        let fgColor: Color = {
            if isVerifying { return LiquidPalette.secondaryText }
            if isInvalidated { return Color.red }
            if isWarning { return Color.orange }
            if isReady { return LiquidPalette.accent }
            return LiquidPalette.secondaryText
        }()
        let bgColor: Color = {
            if isVerifying { return LiquidPalette.subtleSurface(colorScheme) }
            if isInvalidated { return Color.red.opacity(colorScheme == .dark ? 0.18 : 0.10) }
            if isWarning { return Color.orange.opacity(colorScheme == .dark ? 0.18 : 0.10) }
            if isReady { return LiquidPalette.accent.opacity(colorScheme == .dark ? 0.16 : 0.10) }
            return LiquidPalette.subtleSurface(colorScheme)
        }()
        let borderColor: Color = {
            if isVerifying { return LiquidPalette.hairline(colorScheme) }
            if isInvalidated { return Color.red.opacity(colorScheme == .dark ? 0.34 : 0.24) }
            if isWarning { return Color.orange.opacity(colorScheme == .dark ? 0.34 : 0.24) }
            if isReady { return LiquidPalette.accent.opacity(colorScheme == .dark ? 0.28 : 0.20) }
            return LiquidPalette.hairline(colorScheme)
        }()

        HStack(spacing: 4) {
            if isVerifying {
                ProgressView()
                    .controlSize(.mini)
                Text(store.isRenewingAccounts ? "续期中" : "验证中")
            } else {
                Text(caption)
            }
        }
        .font(.caption2.weight(.medium))
        .foregroundStyle(fgColor)
        .padding(.horizontal, 8)
        .padding(.vertical, 3)
        .background(bgColor, in: Capsule())
        .overlay {
            Capsule()
                .strokeBorder(borderColor, lineWidth: 0.5)
                .allowsHitTesting(false)
        }
    }

    private func statusCaption(for account: Account, isInvalidated: Bool, isExpiringSoon: Bool) -> String {
        let verification = store.verificationResults[account.id]
        if verification == .networkError {
            return "网络异常"
        }
        if !account.hasCredential {
            return "无凭据"
        }
        if isInvalidated {
            return "需重新登录"
        }
        if !account.enabled {
            return verification == .renewed ? "已停用 · 有效" : "已停用"
        }
        if isExpiringSoon {
            return "即将过期"
        }
        if account.effectiveLastAliveAt != nil {
            return "已就绪"
        }
        return "待验证"
    }
}
