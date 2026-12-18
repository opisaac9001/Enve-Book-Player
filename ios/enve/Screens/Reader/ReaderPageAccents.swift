#if os(iOS)
import Combine
import SwiftUI

struct ReaderPageAccents: View {
    @ObservedObject var model: ClassicReaderModel
    let layout: ReaderToolbarOptions.Layout
    let toolsVisible: Bool
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.hearth) private var hearth

    var body: some View {
        ZStack {
            if layout.edgeShadow && contrast != .increased && !model.appearance.flatReferenceMode {
                HStack(spacing: 0) {
                    LinearGradient(colors: [.black.opacity(0.13), .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: 9)
                    Spacer()
                    LinearGradient(colors: [.clear, .black.opacity(0.13)], startPoint: .leading, endPoint: .trailing)
                        .frame(width: 9)
                }
            }
            if !toolsVisible {
                VStack(spacing: 0) {
                    indicator
                        .font(.hearthCaption.monospacedDigit())
                        .foregroundStyle(model.effectiveAppearance.secondaryTextColor)
                        .padding(.trailing, 16)
                        .frame(maxWidth: .infinity, alignment: .trailing)
                    Spacer(minLength: 0)
                    if layout.minimalProgress, let progress = model.currentProgress {
                        GeometryReader { proxy in
                            Rectangle()
                                .fill(hearth.ember)
                                .frame(width: proxy.size.width * min(max(progress, 0), 1))
                                .frame(maxWidth: .infinity, alignment: model.stripReversed ? .trailing : .leading)
                        }
                        .frame(height: 2)
                        .accessibilityHidden(true)
                    }
                }
            }
        }
        .allowsHitTesting(false)
    }

    @ViewBuilder
    private var indicator: some View {
        switch layout.indicator {
        case .off: EmptyView()
        case .clock:
            TimelineView(.everyMinute) { Text($0.date, style: .time) }
        case .battery: ReaderBatteryIndicator()
        case .chapter:
            if let progress = model.chapterFraction {
                Text("\(progress, format: .percent.precision(.fractionLength(0))) of chapter")
            }
        case .remaining:
            if let minutes = model.minutesLeftInChapter { Text("\(max(1, minutes)) min left") }
        case .page:
            if let label = model.printPageLabel { Text("p. \(label)") }
        }
    }
}

private struct ReaderBatteryIndicator: View {
    @State private var level: Float = -1
    @State private var enabledMonitoring = false

    var body: some View {
        Group {
            if level >= 0 {
                Label(level.formatted(.percent.precision(.fractionLength(0))), systemImage: "battery.100")
                    .accessibilityLabel("Battery \(level.formatted(.percent.precision(.fractionLength(0))))")
            } else {
                Color.clear.frame(width: 1, height: 1)
            }
        }
        .onAppear {
            let device = UIDevice.current
            enabledMonitoring = !device.isBatteryMonitoringEnabled
            if enabledMonitoring { device.isBatteryMonitoringEnabled = true }
            level = device.batteryLevel
        }
        .onReceive(NotificationCenter.default.publisher(for: UIDevice.batteryLevelDidChangeNotification)) { _ in
            level = UIDevice.current.batteryLevel
        }
        .onDisappear {
            if enabledMonitoring { UIDevice.current.isBatteryMonitoringEnabled = false }
        }
    }
}
#endif
