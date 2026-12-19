import SwiftUI

struct DisclaimerGate: View {
    let lines: [String]
    let onAccept: () -> Void
    @State private var showing: Bool
    @Environment(\.dynamicTypeSize) private var typeSize

    init(lines: [String], onAccept: @escaping () -> Void) {
        self.lines = lines
        self.onAccept = onAccept
        _showing = State(initialValue: !lines.isEmpty)
    }

    var body: some View {
        ZStack {
            LiquidCanvas()
            if lines.isEmpty || !showing {
                VStack(spacing: 16) {
                    Image(systemName: "lock.fill")
                        .font(.title2)
                        .foregroundStyle(LiquidPalette.accent)
                        .accessibilityHidden(true)
                    if lines.isEmpty {
                        Text("无法读取免责声明，请重新安装完整版本。")
                    } else {
                        Text("同意免责声明后才能使用 RainCheck")
                            .font(.headline)
                        Button("重新查看免责声明") { showing = true }
                            .liquidPrimaryButtonStyle()
                    }
                }
                .multilineTextAlignment(.center)
                .padding(24)
            }
        }
        .sheet(isPresented: $showing) {
            if let title = lines.first {
                VStack(spacing: 0) {
                    HStack(spacing: 10) {
                        Image(systemName: "doc.text")
                            .foregroundStyle(LiquidPalette.accent)
                            .accessibilityHidden(true)
                        Text(String(title.dropFirst(2)))
                            .accessibilityAddTraits(.isHeader)
                    }
                    .font(.title3.weight(.semibold))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(20)
                    Divider()
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            ForEach(lines.indices.dropFirst(), id: \.self) { index in
                                paragraph(lines[index])
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(20)
                    }
                    Divider()
                    let layout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(spacing: 10))
                        : AnyLayout(HStackLayout(spacing: 10))
                    layout {
                        Button("暂不同意") { showing = false }
                            .liquidSecondaryButtonStyle(minWidth: nil, horizontalPadding: 8, fullWidth: true)
                        Button("同意并继续", action: onAccept)
                            .liquidPrimaryButtonStyle(minWidth: nil, horizontalPadding: 8, fullWidth: true)
                    }
                    .padding(16)
                }
                .interactiveDismissDisabled()
            }
        }
    }

    @ViewBuilder
    private func paragraph(_ line: String) -> some View {
        if line.hasPrefix("## ") {
            Text(String(line.dropFirst(3)))
                .font(.headline)
                .padding(.top, 6)
                .accessibilityAddTraits(.isHeader)
        } else {
            let highlighted = line.hasPrefix("> ")
            let text = highlighted ? String(line.dropFirst(2)) : line
            let content = (try? AttributedString(markdown: text)) ?? AttributedString(text)
            Text(content)
                .font(.callout)
                .lineSpacing(5)
                .fixedSize(horizontal: false, vertical: true)
                .foregroundStyle(highlighted ? LiquidPalette.accent : LiquidPalette.primaryText)
                .padding(highlighted ? 12 : 0)
                .background(
                    LiquidPalette.accent.opacity(highlighted ? 0.09 : 0),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                )
        }
    }
}
