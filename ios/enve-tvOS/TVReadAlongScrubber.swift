import SwiftUI

struct TVReadAlongScrubber: View {
    @Environment(\.dismiss) private var dismiss
    @State private var time: TimeInterval
    @State private var step: Int
    let duration: TimeInterval
    let seek: (TimeInterval) -> Void

    init(time: TimeInterval, duration: TimeInterval, seek: @escaping (TimeInterval) -> Void) {
        _time = State(initialValue: time)
        _step = State(initialValue: duration < 90 ? 1 : 15)
        self.duration = duration
        self.seek = seek
    }

    var body: some View {
        VStack(spacing: 32) {
            Text("Seek in book").font(.headline)
            Button {
                seek(time)
                dismiss()
            } label: {
                VStack(spacing: 12) {
                    ProgressView(value: time, total: max(time, duration, 0.01))
                    HStack {
                        Text(clock(time))
                        Spacer()
                        Text(clock(duration))
                    }
                    .monospacedDigit()
                }
                .padding(20)
            }
            .accessibilityLabel("Playback position")
            .accessibilityValue(clock(time))
            .accessibilityIdentifier("readAlong.position")
            .accessibilityAdjustableAction {
                switch $0 {
                case .increment: move(1)
                case .decrement: move(-1)
                @unknown default: break
                }
            }
            .onMoveCommand {
                switch $0 {
                case .left: move(-1)
                case .right: move(1)
                default: break
                }
            }
            Text("← → Adjust   ·   Select to jump")
                .font(.callout).foregroundStyle(.secondary)
            Picker("Step", selection: $step) {
                Text("1s").tag(1)
                Text("15s").tag(15)
                Text("1m").tag(60)
                Text("5m").tag(300)
            }
            Button("Cancel") { dismiss() }
        }
        .padding(40)
    }

    private func move(_ direction: Int) {
        time = min(max(0, time + Double(direction * step)), duration)
    }

    private func clock(_ time: TimeInterval) -> String {
        Duration.seconds(time.rounded(.down)).formatted(.time(pattern: duration >= 3600 ? .hourMinuteSecond : .minuteSecond))
    }
}
