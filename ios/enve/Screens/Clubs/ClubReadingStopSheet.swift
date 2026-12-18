import SwiftUI

struct ClubReadingStopSheet: View {
    let marks: [ClubReadingStopMark]
    let currentFraction: Double
    let initial: ClubReadingStop?
    let onSave: (ClubReadingStop?) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @State private var pausesPlayback = true
    @State private var customPercent = 50

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Toggle("Stop automatically", isOn: $pausesPlayback)
                } footer: {
                    Text("Private to this profile. Nothing is shared with your club, and titles past the stop stay hidden on the ribbon.")
                }
                Section("Agreed percentage") {
                    ForEach([25, 50, 75, 100], id: \.self) { percent in
                        row("\(percent)%", fraction: Double(percent) / 100)
                    }
                    Stepper("\(customPercent)%", value: $customPercent, in: 1...100)
                        .monospacedDigit()
                        .accessibilityLabel("Custom percentage")
                        .accessibilityValue("\(customPercent) percent")
                    row("Stop at \(customPercent)%", fraction: Double(customPercent) / 100, label: "\(customPercent)%")
                    row("Where I am now", fraction: currentFraction)
                }
                if !marks.isEmpty {
                    Section {
                        ForEach(Array(marks.enumerated()), id: \.element.id) { index, mark in
                            let label = ClubReadingStopSheet.markLabel(
                                mark,
                                number: index + 1,
                                startFraction: index == 0 ? 0 : marks[index - 1].fraction,
                                currentFraction: currentFraction
                            )
                            row(label, fraction: mark.fraction)
                        }
                    } header: {
                        Text("End of chapter")
                    } footer: {
                        Text("Chapter titles ahead of your place stay hidden.")
                    }
                }
                if initial != nil {
                    Section {
                        Button("Remove stopping point", role: .destructive) { finish(nil) }
                    }
                }
            }
            .font(.hearthUI(16))
            .foregroundStyle(hearth.text)
            .navigationTitle("Club stopping point")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
        }
        .onAppear {
            pausesPlayback = initial?.pausesPlayback ?? true
            if let initial { customPercent = min(max(Int((initial.fraction * 100).rounded()), 1), 100) }
        }
    }

    static func markLabel(_ mark: ClubReadingStopMark, number: Int, startFraction: Double, currentFraction: Double) -> String {
        let title = mark.title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, startFraction <= currentFraction + 0.0005 else { return "Chapter \(number)" }
        return title
    }

    private func row(_ title: String, fraction: Double, label: String? = nil) -> some View {
        Button { finish(ClubReadingStop(fraction: fraction, label: label ?? title, pausesPlayback: pausesPlayback)) } label: {
            HStack {
                Text(title).lineLimit(2)
                Spacer()
                if let initial, abs(initial.fraction - fraction) < 0.0005 {
                    Image(systemName: "checkmark").foregroundStyle(hearth.ember).accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(initial.map { abs($0.fraction - fraction) < 0.0005 } == true ? .isSelected : [])
    }

    private func finish(_ stop: ClubReadingStop?) {
        onSave(stop)
        dismiss()
    }
}
