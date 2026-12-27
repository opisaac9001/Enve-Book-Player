import SwiftUI

enum TVHighlightUnit: String { case sentence, paragraph, off }
enum TVHighlightStyle: String, CaseIterable {
    case focus = "Dim text"
    case accent = "Accent"
    case underline = "Underline"
    case fill = "Background"
}

enum TVReadingPage: String, CaseIterable {
    case book = "Book colors"
    case black = "Black"
    case blue = "Night blue"
    case paper = "Paper"
    case sepia = "Sepia"

    var light: Bool { self == .paper || self == .sepia }

    var background: Color {
        switch self {
        case .book: .clear
        case .black: .black
        case .blue: Color(red: 0.06, green: 0.11, blue: 0.19)
        case .paper: Color(white: 0.95)
        case .sepia: Color(red: 0.94, green: 0.87, blue: 0.74)
        }
    }
}

enum TVReadingInk: String, CaseIterable {
    case amber = "Amber"
    case sky = "Sky"
    case mint = "Mint"
    case rose = "Rose"

    func tint(on page: TVReadingPage) -> Color {
        switch self {
        case .amber: page.light ? Color(red: 0.55, green: 0.2, blue: 0) : Color(red: 1, green: 0.68, blue: 0.24)
        case .sky: page.light ? Color(red: 0, green: 0.27, blue: 0.6) : Color(red: 0.46, green: 0.78, blue: 1)
        case .mint: page.light ? Color(red: 0, green: 0.34, blue: 0.22) : Color(red: 0.54, green: 0.95, blue: 0.75)
        case .rose: page.light ? Color(red: 0.6, green: 0.1, blue: 0.22) : Color(red: 1, green: 0.63, blue: 0.73)
        }
    }
}

enum TVReadingFace: String, CaseIterable {
    case serif = "Serif"
    case system = "System"
    case mono = "Monospace"

    var design: Font.Design {
        switch self {
        case .serif: .serif
        case .system: .default
        case .mono: .monospaced
        }
    }
}

struct TVReaderPreferences: DynamicProperty {
    @AppStorage("storyteller.tv.rate") var rate = 1.0
    @AppStorage("storyteller.tv.skip") var skip = 15
    @AppStorage("storyteller.tv.hideControls") var hideControls = true
    @AppStorage("storyteller.tv.readAlongFontSize") var size: Double = 40
    @AppStorage("storyteller.tv.highlightUnit") var unit = TVHighlightUnit.sentence
    @AppStorage("storyteller.tv.highlightStyle") var style = TVHighlightStyle.focus
    @AppStorage("storyteller.tv.page") var page = TVReadingPage.book
    @AppStorage("storyteller.tv.ink") var ink = TVReadingInk.amber
    @AppStorage("storyteller.tv.face") var face = TVReadingFace.serif
    @AppStorage("storyteller.tv.wideSpacing") var wideSpacing = false
    @AppStorage("storyteller.tv.narrow") var narrow = false
}

struct TVReaderAppearance: View {
    @Environment(\.dismiss) private var dismiss
    private var preferences = TVReaderPreferences()

    var body: some View {
        NavigationStack {
            List {
                Section("Follow narration") {
                    Picker("Highlight", selection: preferences.$unit) {
                        Text("Sentence").tag(TVHighlightUnit.sentence)
                        Text("Paragraph").tag(TVHighlightUnit.paragraph)
                        Text("Off").tag(TVHighlightUnit.off)
                    }
                    if preferences.unit != .off {
                        setting("Emphasis", preferences.$style)
                        if preferences.style != .focus { setting("Color", preferences.$ink) }
                    }
                }
                Section("Text") {
                    setting("Page", preferences.$page)
                    setting("Typeface", preferences.$face)
                    Menu {
                        ForEach(Array(stride(from: 28, through: 64, by: 4)), id: \.self) { size in
                            Button { preferences.size = Double(size) } label: {
                                option(String(size), selected: Int(preferences.size) == size)
                            }
                        }
                    } label: {
                        row("Text size", value: String(Int(preferences.size)))
                    }
                    Toggle("Wide line spacing", isOn: preferences.$wideSpacing)
                    Toggle("Narrow column", isOn: preferences.$narrow)
                }
                Section("Playback") {
                    Menu {
                        ForEach([5, 10, 15, 30, 60], id: \.self) { seconds in
                            Button { preferences.skip = seconds } label: {
                                option("\(seconds) seconds", selected: seconds == preferences.skip)
                            }
                        }
                    } label: {
                        row("Skip", value: "\(preferences.skip) seconds")
                    }
                    Toggle("Auto-hide controls", isOn: preferences.$hideControls)
                }
                Button("Done") { dismiss() }
            }
            .navigationTitle("Appearance")
        }
    }

    private func setting<T>(_ label: String, _ value: Binding<T>) -> some View
        where T: RawRepresentable & CaseIterable & Hashable, T.RawValue == String {
        Menu {
            ForEach(Array(T.allCases), id: \.self) { item in
                Button { value.wrappedValue = item } label: {
                    option(item.rawValue, selected: item == value.wrappedValue)
                }
            }
        } label: {
            row(label, value: value.wrappedValue.rawValue)
        }
    }

    @ViewBuilder
    private func option(_ name: String, selected: Bool) -> some View {
        if selected { Label(name, systemImage: "checkmark") }
        else { Text(name) }
    }

    private func row(_ label: String, value: String) -> some View {
        HStack {
            Text(label)
            Spacer()
            Text(value)
        }
    }
}
